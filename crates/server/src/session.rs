//! One TCP connection from a phone: handshake, then input and heartbeats
//! until it disconnects or goes quiet.

use crate::Shared;
use crate::input::{Held, InputCmd};
use anyhow::{Context, Result, bail};
use remotepad_protocol::io::{read_frame, write_frame};
use remotepad_protocol::{
    ClientMsg, HEARTBEAT_TIMEOUT_MS, PROTOCOL_VERSION, RejectReason, ServerMsg,
};
use std::collections::HashSet;
use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;
use std::time::Duration;
use tokio::io::AsyncWrite;
use tokio::net::TcpStream;
use tokio::time::timeout;

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(5);

/// What the UDP task needs to know about a live session.
pub struct SessionEntry {
    /// Datagrams for this session are only accepted from this address.
    pub peer_ip: IpAddr,
    /// Last UDP sequence number seen, for spotting packet loss.
    pub last_seq: Option<u32>,
    /// Sequence number of the last gamepad snapshot applied; older ones are dropped.
    pub last_pad_seq: Option<u32>,
}

pub async fn handle(stream: TcpStream, peer: SocketAddr, shared: Arc<Shared>) {
    match run(stream, peer, &shared).await {
        Ok(()) => {}
        Err(e) => log::info!("{peer}: {e:#}"),
    }
}

async fn send<W: AsyncWrite + Unpin>(w: &mut W, msg: &ServerMsg) -> Result<()> {
    write_frame(w, &msg.encode()).await?;
    Ok(())
}

async fn reject<W: AsyncWrite + Unpin>(w: &mut W, reason: RejectReason) -> Result<()> {
    // Best effort: the connection is closed right after either way.
    let _ = send(w, &ServerMsg::Reject { reason }).await;
    bail!("rejected: {reason:?}")
}

/// Compares without stopping at the first difference, so response timing
/// doesn't reveal how much of a guessed token was right.
fn token_matches(given: &str, expected: &str) -> bool {
    given.len() == expected.len()
        && given
            .bytes()
            .zip(expected.bytes())
            .fold(0u8, |acc, (a, b)| acc | (a ^ b))
            == 0
}

async fn run(stream: TcpStream, peer: SocketAddr, shared: &Arc<Shared>) -> Result<()> {
    stream.set_nodelay(true)?;
    let (mut rd, mut wr) = stream.into_split();

    // --- Handshake --------------------------------------------------------
    let body = timeout(HANDSHAKE_TIMEOUT, read_frame(&mut rd))
        .await
        .context("no Hello within 5 s")??
        .context("closed before Hello")?;
    let device_name = match ClientMsg::decode(&body) {
        Ok(ClientMsg::Hello {
            version,
            token,
            device_name,
        }) => {
            if version != PROTOCOL_VERSION {
                log::warn!(
                    "{peer}: protocol version {version}, server speaks {PROTOCOL_VERSION}"
                );
                return reject(&mut wr, RejectReason::VersionMismatch).await;
            }
            if !token_matches(&token, &shared.token) {
                log::warn!("{peer}: wrong token");
                return reject(&mut wr, RejectReason::BadToken).await;
            }
            device_name
        }
        _ => return reject(&mut wr, RejectReason::Protocol).await,
    };

    // From here on, the guard removes the session and releases its buttons
    // however this function exits.
    let mut session = SessionGuard::register(shared.clone(), peer.ip().to_canonical())?;
    send(
        &mut wr,
        &ServerMsg::Welcome {
            version: PROTOCOL_VERSION,
            session_id: session.id,
            udp_port: shared.udp_port,
            server_name: shared.server_name.clone(),
        },
    )
    .await?;
    log::info!("{peer}: \"{device_name}\" connected (session {:016x})", session.id);

    // --- Main loop --------------------------------------------------------
    let heartbeat_timeout = Duration::from_millis(HEARTBEAT_TIMEOUT_MS);
    loop {
        let body = match timeout(heartbeat_timeout, read_frame(&mut rd)).await {
            Err(_) => bail!("\"{device_name}\" timed out (no heartbeat), released its input"),
            Ok(Ok(None)) => {
                log::info!("{peer}: \"{device_name}\" disconnected");
                return Ok(());
            }
            Ok(Err(e)) => return Err(e).context("connection error"),
            Ok(Ok(Some(body))) => body,
        };
        let msg = ClientMsg::decode(&body).context("bad message")?;
        match msg {
            ClientMsg::Ping { nonce } => send(&mut wr, &ServerMsg::Pong { nonce }).await?,
            ClientMsg::Hello { .. } => bail!("unexpected second Hello"),
            other => {
                match other {
                    ClientMsg::MouseButton { button, pressed } => {
                        session.track(Held::Button(button), pressed)
                    }
                    ClientMsg::Key { usage, pressed } => session.track(Held::Key(usage), pressed),
                    _ => {}
                }
                if let Some(cmd) = InputCmd::from_msg(other, session.id) {
                    shared.input.send(cmd);
                }
            }
        }
    }
}

/// A registered session. Dropping it unregisters the session and releases
/// every button and key it still holds, so a dropped Wi-Fi connection can't
/// leave anything stuck down.
struct SessionGuard {
    shared: Arc<Shared>,
    id: u64,
    held: HashSet<Held>,
}

impl SessionGuard {
    fn register(shared: Arc<Shared>, peer_ip: IpAddr) -> Result<Self> {
        let mut sessions = shared.sessions.lock().unwrap();
        let id = loop {
            let id = getrandom::u64().context("no randomness for session id")?;
            if id != 0 && !sessions.contains_key(&id) {
                break id;
            }
        };
        sessions.insert(
            id,
            SessionEntry {
                peer_ip,
                last_seq: None,
                last_pad_seq: None,
            },
        );
        drop(sessions);
        Ok(SessionGuard {
            shared,
            id,
            held: HashSet::new(),
        })
    }

    fn track(&mut self, item: Held, pressed: bool) {
        if pressed {
            self.held.insert(item);
        } else {
            self.held.remove(&item);
        }
    }
}

impl Drop for SessionGuard {
    fn drop(&mut self) {
        self.shared.sessions.lock().unwrap().remove(&self.id);
        self.shared.input.send(InputCmd::GamepadRemove { session: self.id });
        for item in self.held.drain() {
            log::info!("session {:016x}: releasing {item:?}", self.id);
            self.shared.input.release(item);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::token_matches;

    #[test]
    fn token_comparison() {
        assert!(token_matches("abcd", "abcd"));
        assert!(!token_matches("abce", "abcd"));
        assert!(!token_matches("abc", "abcd"));
        assert!(!token_matches("", "abcd"));
    }
}
