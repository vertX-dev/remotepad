//! RemotePad PC server: receives touchpad input from the phone and injects it
//! as a real mouse (uinput on Linux, SendInput on Windows).

mod input;
mod session;

use anyhow::{Context, Result};
use clap::Parser;
use input::{InputCmd, InputHandle, InputThread};
use remotepad_protocol::{ClientMsg, DEFAULT_PORT, decode_datagram};
use session::SessionEntry;
use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr, UdpSocket as StdUdpSocket};
use std::sync::{Arc, Mutex};
use tokio::net::{TcpListener, UdpSocket};

#[derive(Parser, Debug)]
#[command(version, about = "RemotePad PC server")]
struct Args {
    /// Port for both TCP and UDP.
    #[arg(long, default_value_t = DEFAULT_PORT)]
    port: u16,

    /// Address to listen on.
    #[arg(long, default_value = "0.0.0.0")]
    bind: IpAddr,

    /// Token clients must send. A random one is generated if not set.
    #[arg(long, env = "REMOTEPAD_TOKEN")]
    token: Option<String>,

    /// Name shown to the phone. Defaults to the computer's hostname.
    #[arg(long)]
    name: Option<String>,

    /// Log input instead of injecting it.
    #[arg(long)]
    dry_run: bool,
}

/// State shared by the TCP sessions and the UDP task.
pub struct Shared {
    pub token: String,
    pub server_name: String,
    pub udp_port: u16,
    pub sessions: Mutex<HashMap<u64, SessionEntry>>,
    pub input: InputHandle,
}

#[tokio::main]
async fn main() -> Result<()> {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info"))
        .format_timestamp_millis()
        .init();
    let args = Args::parse();

    let backend = input::create_backend(args.dry_run)?;
    let backend_desc = backend.describe();
    let input_thread = InputThread::spawn(backend);

    let addr = SocketAddr::new(args.bind, args.port);
    let tcp = TcpListener::bind(addr)
        .await
        .with_context(|| format!("couldn't listen on TCP {addr}"))?;
    let udp = UdpSocket::bind(addr)
        .await
        .with_context(|| format!("couldn't listen on UDP {addr}"))?;

    let token = match args.token {
        Some(t) if !t.is_empty() => t,
        _ => random_token()?,
    };
    let shared = Arc::new(Shared {
        token,
        server_name: args.name.unwrap_or_else(hostname),
        udp_port: udp.local_addr()?.port(),
        sessions: Mutex::new(HashMap::new()),
        input: input_thread.handle(),
    });

    print_banner(&shared, addr, &backend_desc);

    tokio::spawn(udp_loop(udp, shared.clone()));
    let accept_loop = async {
        loop {
            match tcp.accept().await {
                Ok((stream, peer)) => {
                    tokio::spawn(session::handle(stream, peer, shared.clone()));
                }
                Err(e) => log::warn!("accept failed: {e}"),
            }
        }
    };
    tokio::select! {
        _ = accept_loop => {}
        _ = tokio::signal::ctrl_c() => log::info!("shutting down"),
    }

    // Release anything still held before the process exits.
    drop(shared);
    tokio::task::spawn_blocking(move || input_thread.shutdown()).await?;
    Ok(())
}

/// Receives mouse movement and scroll datagrams for live sessions.
async fn udp_loop(sock: UdpSocket, shared: Arc<Shared>) {
    let mut buf = [0u8; 512];
    loop {
        let (len, from) = match sock.recv_from(&mut buf).await {
            Ok(r) => r,
            // Windows reports ICMP "port unreachable" as an error on the next
            // recv. Harmless; keep going.
            Err(e) => {
                log::debug!("udp recv: {e}");
                continue;
            }
        };
        let (header, msg) = match decode_datagram(&buf[..len]) {
            Ok(r) => r,
            Err(e) => {
                log::debug!("udp from {from}: {e}");
                continue;
            }
        };
        if !msg.allowed_over_udp() {
            log::debug!("udp from {from}: {msg:?} must be sent over TCP");
            continue;
        }
        {
            let mut sessions = shared.sessions.lock().unwrap();
            let Some(session) = sessions.get_mut(&header.session_id) else {
                continue; // unknown or ended session
            };
            if session.peer_ip != from.ip().to_canonical() {
                log::debug!("udp from {from}: wrong address for session");
                continue;
            }
            if let Some(last) = session.last_seq {
                let gap = header.seq.wrapping_sub(last);
                if gap > 1 && gap < u32::MAX / 2 {
                    log::debug!("udp from {from}: {} packet(s) lost", gap - 1);
                }
            }
            session.last_seq = Some(header.seq);
            // Gamepad messages are snapshots: one that arrives after a newer
            // one would undo newer input, so drop it.
            if matches!(msg, ClientMsg::Gamepad(_)) {
                if let Some(last) = session.last_pad_seq
                    && (header.seq.wrapping_sub(last) as i32) <= 0
                {
                    continue;
                }
                session.last_pad_seq = Some(header.seq);
            }
        }
        if let Some(cmd) = InputCmd::from_msg(msg, header.session_id) {
            shared.input.send(cmd);
        }
    }
}

fn random_token() -> Result<String> {
    let mut bytes = [0u8; 8];
    getrandom::fill(&mut bytes).map_err(|e| anyhow::anyhow!("no randomness for token: {e}"))?;
    Ok(bytes.iter().map(|b| format!("{b:02x}")).collect())
}

fn hostname() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .ok()
        .or_else(|| std::fs::read_to_string("/etc/hostname").ok())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "RemotePad PC".into())
}

/// The address other devices on the LAN most likely reach us at: the source
/// address of the default route. Connecting a UDP socket sends no packets.
fn lan_ip() -> Option<IpAddr> {
    let sock = StdUdpSocket::bind("0.0.0.0:0").ok()?;
    sock.connect("8.8.8.8:80").ok()?;
    Some(sock.local_addr().ok()?.ip())
}

fn print_banner(shared: &Shared, addr: SocketAddr, backend: &str) {
    let connect = if addr.ip().is_unspecified() {
        lan_ip()
            .map(|ip| format!("{ip}:{}", addr.port()))
            .unwrap_or_else(|| format!("<this PC's IP>:{}", addr.port()))
    } else {
        addr.to_string()
    };
    println!();
    println!("  RemotePad server \"{}\"", shared.server_name);
    println!("  Listening on  {addr} (TCP + UDP)");
    println!("  Connect to    {connect}");
    println!("  Token         {}", shared.token);
    println!("  Input         {backend}");
    println!();
}
