//! One TCP connection from a phone: the encrypted handshake (connect or
//! pair), then input and heartbeats until it disconnects or goes quiet.

use crate::input::{Held, InputCmd};
use crate::{ServerEvent, Shared};
use anyhow::{Context, Result, bail};
use remotepad_protocol::crypto::{
    DatagramCipher, FrameCipher, KeyPurpose, ReplayWindow, derive_session_keys, hex,
};
use remotepad_protocol::io::{read_frame, write_frame};
use remotepad_protocol::{
    ClientMsg, HEARTBEAT_TIMEOUT_MS, HelloMode, PROTOCOL_VERSION, RejectReason, ServerMsg,
};
use std::collections::HashSet;
use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;
use std::time::Duration;
use tokio::io::AsyncWrite;
use tokio::net::TcpStream;
use tokio::sync::mpsc::{UnboundedSender, unbounded_channel};
use tokio::time::timeout;

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(5);

/// What the UDP task needs to know about a live session.
pub struct SessionEntry {
    /// Datagrams for this session are only accepted from this address.
    pub peer_ip: IpAddr,
    pub device_name: String,
    pub cipher: DatagramCipher,
    pub replay: ReplayWindow,
    /// Counter of the last datagram, for spotting packet loss.
    pub last_counter: Option<u64>,
    /// Counter of the last gamepad snapshot applied; older ones are dropped.
    pub last_pad_counter: Option<u64>,
    /// Messages to send to this phone (rumble, active app).
    pub outbox: UnboundedSender<ServerMsg>,
}

pub async fn handle(stream: TcpStream, peer: SocketAddr, shared: Arc<Shared>) {
    if let Err(e) = run(stream, peer, &shared).await {
        log::info!("{peer}: {e:#}");
    }
}

async fn send_plain<W: AsyncWrite + Unpin>(w: &mut W, msg: &ServerMsg) -> Result<()> {
    write_frame(w, &msg.encode()).await?;
    Ok(())
}

async fn send_sealed<W: AsyncWrite + Unpin>(w: &mut W, tx: &mut FrameCipher, msg: &ServerMsg) -> Result<()> {
    write_frame(w, &tx.seal(&msg.encode())).await?;
    Ok(())
}

async fn reject<W: AsyncWrite + Unpin>(w: &mut W, reason: RejectReason) -> Result<()> {
    // Best effort: the connection is closed right after either way.
    let _ = send_plain(w, &ServerMsg::Reject { reason }).await;
    bail!("rejected: {reason:?}")
}

fn random<const N: usize>() -> Result<[u8; N]> {
    let mut b = [0u8; N];
    getrandom::fill(&mut b).map_err(|e| anyhow::anyhow!("no randomness: {e}"))?;
    Ok(b)
}

async fn run(stream: TcpStream, peer: SocketAddr, shared: &Arc<Shared>) -> Result<()> {
    stream.set_nodelay(true)?;
    let (mut rd, mut wr) = stream.into_split();

    // --- Hello (plaintext) ------------------------------------------------
    let body = timeout(HANDSHAKE_TIMEOUT, read_frame(&mut rd))
        .await
        .context("no Hello within 5 s")??
        .context("closed before Hello")?;
    let (mode, device_id, client_nonce, hello_name) = match ClientMsg::decode(&body) {
        Ok(ClientMsg::Hello { version, mode, device_id, nonce, device_name }) => {
            if version != PROTOCOL_VERSION {
                log::warn!("{peer}: app speaks protocol {version}, server speaks {PROTOCOL_VERSION}; update both");
                return reject(&mut wr, RejectReason::VersionMismatch).await;
            }
            (mode, device_id, nonce, device_name)
        }
        _ => return reject(&mut wr, RejectReason::Protocol).await,
    };

    // --- Key material: the device's secret, or the pairing code -------------
    let (purpose, ikm, name) = match mode {
        HelloMode::Connect => {
            let found = shared.store.lock().unwrap().find(&device_id);
            match found {
                Some((name, secret)) => (KeyPurpose::Connect, secret.to_vec(), name),
                None => {
                    log::warn!(
                        "{peer}: unknown phone {} (not paired here, or unpaired); pair it again",
                        &hex(&device_id)[..8]
                    );
                    return reject(&mut wr, RejectReason::UnknownDevice).await;
                }
            }
        }
        HelloMode::Pair => {
            let code = shared
                .pairing
                .lock()
                .unwrap()
                .as_ref()
                .filter(|w| w.is_open())
                .map(|w| w.code.clone());
            match code {
                Some(code) => (KeyPurpose::Pair, code.into_bytes(), hello_name.clone()),
                None => {
                    log::warn!("{peer}: \"{hello_name}\" tried to pair, but pairing isn't open (type p, or use the tray)");
                    return reject(&mut wr, RejectReason::NotPairing).await;
                }
            }
        }
    };

    // --- Challenge, key derivation -----------------------------------------
    let server_nonce = random::<16>()?;
    send_plain(&mut wr, &ServerMsg::Challenge { server_id: shared.server_id, nonce: server_nonce }).await?;
    let keys = derive_session_keys(purpose, &ikm, &client_nonce, &server_nonce, &shared.server_id);
    let mut rx = FrameCipher::client_to_server(&keys);
    let mut tx = FrameCipher::server_to_client(&keys);

    // --- Ready: the client's first encrypted frame proves it has the key ----
    let body = timeout(HANDSHAKE_TIMEOUT, read_frame(&mut rd))
        .await
        .context("no Ready within 5 s")??
        .context("closed during handshake")?;
    let ready = rx.open(&body).ok().and_then(|pt| ClientMsg::decode(&pt).ok());
    if ready != Some(ClientMsg::Ready) {
        if mode == HelloMode::Pair {
            let mut window = shared.pairing.lock().unwrap();
            if let Some(w) = window.as_mut() {
                w.failures += 1;
                if !w.is_open() {
                    log::warn!("too many wrong pairing codes: pairing closed");
                    *window = None;
                }
            }
            bail!("\"{hello_name}\" used a wrong pairing code");
        }
        bail!("\"{name}\" failed authentication (its pairing may be stale: pair again)");
    }

    // --- Pairing: hand out the device's id and secret ------------------------
    if mode == HelloMode::Pair {
        // The code works once: whoever takes it first wins.
        let taken = shared.pairing.lock().unwrap().take().filter(|w| w.is_open()).is_some();
        if !taken {
            bail!("pairing closed while \"{name}\" was connecting");
        }
        let (device_id, secret) = shared.store.lock().unwrap().add(&name)?;
        send_sealed(&mut wr, &mut tx, &ServerMsg::Paired { device_id, secret }).await?;
        log::info!("{peer}: paired \"{name}\"");
        let _ = shared.events.send(ServerEvent::Paired(name.clone()));
    }

    // --- Session ---------------------------------------------------------
    // One task writes everything sent to the phone, so replies and pushed
    // messages (rumble, active app) never interleave mid-frame.
    let (outbox, mut out_rx) = unbounded_channel::<ServerMsg>();
    // From here on, the guard removes the session and releases its input
    // however this function exits.
    let mut session = SessionGuard::register(
        shared.clone(),
        peer.ip().to_canonical(),
        name.clone(),
        DatagramCipher::new(&keys),
        outbox.clone(),
    )?;
    send_sealed(
        &mut wr,
        &mut tx,
        &ServerMsg::Welcome {
            version: PROTOCOL_VERSION,
            session_id: session.id,
            udp_port: shared.udp_port,
            server_name: shared.server_name.clone(),
        },
    )
    .await?;
    log::info!("{peer}: \"{name}\" connected (session {:016x})", session.id);
    let _ = shared.events.send(ServerEvent::SessionsChanged);
    let writer = tokio::spawn(async move {
        while let Some(msg) = out_rx.recv().await {
            if send_sealed(&mut wr, &mut tx, &msg).await.is_err() {
                break;
            }
        }
    });
    let _stop_writer = AbortOnDrop(writer);

    let heartbeat_timeout = Duration::from_millis(HEARTBEAT_TIMEOUT_MS);
    loop {
        let body = match timeout(heartbeat_timeout, read_frame(&mut rd)).await {
            Err(_) => bail!("\"{name}\" timed out (no heartbeat), released its input"),
            Ok(Ok(None)) => {
                log::info!("{peer}: \"{name}\" disconnected");
                return Ok(());
            }
            Ok(Err(e)) => return Err(e).context("connection error"),
            Ok(Ok(Some(body))) => body,
        };
        let plain = rx.open(&body).context("frame failed to decrypt")?;
        let msg = ClientMsg::decode(&plain).context("bad message")?;
        match msg {
            ClientMsg::Ping { nonce } => {
                let _ = outbox.send(ServerMsg::Pong { nonce });
            }
            ClientMsg::Hello { .. } | ClientMsg::Ready => bail!("unexpected handshake message"),
            other => {
                match other {
                    ClientMsg::MouseButton { button, pressed } => session.track(Held::Button(button), pressed),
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

struct AbortOnDrop(tokio::task::JoinHandle<()>);

impl Drop for AbortOnDrop {
    fn drop(&mut self) {
        self.0.abort();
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
    fn register(
        shared: Arc<Shared>,
        peer_ip: IpAddr,
        device_name: String,
        cipher: DatagramCipher,
        outbox: UnboundedSender<ServerMsg>,
    ) -> Result<Self> {
        let mut sessions = shared.sessions.lock().unwrap();
        let id = loop {
            let id = u64::from_be_bytes(random::<8>()?);
            if id != 0 && !sessions.contains_key(&id) {
                break id;
            }
        };
        sessions.insert(
            id,
            SessionEntry {
                peer_ip,
                device_name,
                cipher,
                replay: ReplayWindow::default(),
                last_counter: None,
                last_pad_counter: None,
                outbox,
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
        let _ = self.shared.events.send(ServerEvent::SessionsChanged);
    }
}
