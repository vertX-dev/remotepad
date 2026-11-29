//! Stand-in for the phone: pairs with the server, then sends test input.
//!
//!   remotepad-test discover                  # find servers on the network
//!   remotepad-test --host <IP> pair <CODE>   # pair once (saves credentials)
//!   remotepad-test circle                    # mouse draws a circle (UDP)
//!   remotepad-test ping                      # measure round-trip latency
//!   remotepad-test click left                # press and release a button
//!   remotepad-test scroll -3                 # scroll 3 notches down, smoothly
//!   remotepad-test type "Hello!"             # type text
//!   remotepad-test key ctrl+shift+t          # press a key combination
//!   remotepad-test stuck-test                # hold a button and a key, then vanish
//!   remotepad-test gamepad                   # exercise the virtual controller

use anyhow::{Context, Result, bail};
use clap::{Parser, Subcommand, ValueEnum};
use remotepad_protocol::crypto::{
    DatagramCipher, FrameCipher, Id, KeyPurpose, Secret, derive_session_keys, from_hex, hex,
    normalize_pairing_code,
};
use remotepad_protocol::io::{read_frame, write_frame};
use remotepad_protocol::keys;
use remotepad_protocol::{
    ClientMsg, DEFAULT_PORT, DISCOVERY_QUERY, DiscoveryReply, HEARTBEAT_INTERVAL_MS, HelloMode,
    MouseButton, PROTOCOL_VERSION, SCROLL_UNITS_PER_NOTCH, ServerMsg, UdpHeader, seal_datagram,
};
use remotepad_protocol::{GamepadState, pad};
use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::f64::consts::TAU;
use std::time::{Duration, Instant};
use tokio::net::tcp::{OwnedReadHalf, OwnedWriteHalf};
use tokio::net::{TcpStream, UdpSocket};

#[derive(Parser)]
#[command(about = "RemotePad test client (pretends to be the phone)")]
struct Args {
    /// Server address (default: where we paired).
    #[arg(long)]
    host: Option<String>,
    #[arg(long, default_value_t = DEFAULT_PORT)]
    port: u16,
    /// Where pairing credentials are kept.
    #[arg(long, default_value = "remotepad-test-creds.json")]
    creds: PathBuf,
    #[command(subcommand)]
    cmd: Cmd,
}

/// What pairing gives us; the phone app keeps the same.
#[derive(Serialize, Deserialize)]
struct Creds {
    host: String,
    port: u16,
    server_id: String,
    server_name: String,
    device_id: String,
    secret: String,
}

#[derive(Subcommand)]
enum Cmd {
    /// Broadcast a discovery query and list the servers that answer.
    Discover,
    /// Plug in a controller and print what the server sends (rumble, active app).
    Listen {
        #[arg(long, default_value_t = 10.0)]
        seconds: f64,
    },
    /// Pair with the code the server shows (saves credentials to --creds).
    Pair { code: String },
    /// Move the mouse in a circle, over UDP at 125 Hz.
    Circle {
        #[arg(long, default_value_t = 150.0)]
        radius: f64,
        #[arg(long, default_value_t = 2.0)]
        seconds: f64,
    },
    /// Measure TCP round-trip time.
    Ping {
        #[arg(long, default_value_t = 20)]
        count: u32,
    },
    /// Press and release a mouse button.
    Click {
        #[arg(value_enum, default_value_t = Button::Left)]
        button: Button,
    },
    /// Scroll by whole notches (positive = up), sent as small UDP steps.
    Scroll {
        #[arg(allow_negative_numbers = true)]
        notches: i16,
    },
    /// Type text, as the phone keyboard would.
    Type { text: String },
    /// Press a key or combination, e.g. `enter`, `ctrl+c`, `alt+f4`.
    Key { combo: String },
    /// Run through the virtual controller: buttons, sticks, triggers, D-pad.
    Gamepad {
        /// Wait this long (sending neutral) before starting, e.g. to attach a reader.
        #[arg(long, default_value_t = 0.0)]
        wait: f64,
        /// Also check that a late (older) packet is ignored, and that holding A
        /// then going quiet gets the controller centered by the server.
        #[arg(long)]
        edge_cases: bool,
    },
    /// Press a button and a key and disconnect without releasing them. The
    /// server should release them on its own.
    StuckTest {
        /// Stop sending heartbeats but keep the connection open, instead of closing it.
        #[arg(long)]
        go_silent: bool,
    },
}

#[derive(Clone, Copy, ValueEnum)]
enum Button {
    Left,
    Right,
    Middle,
    Back,
    Forward,
}

impl From<Button> for MouseButton {
    fn from(b: Button) -> Self {
        match b {
            Button::Left => MouseButton::Left,
            Button::Right => MouseButton::Right,
            Button::Middle => MouseButton::Middle,
            Button::Back => MouseButton::Back,
            Button::Forward => MouseButton::Forward,
        }
    }
}

struct Client {
    rd: OwnedReadHalf,
    wr: OwnedWriteHalf,
    tx: FrameCipher,
    rx: FrameCipher,
    udp: UdpSocket,
    udp_cipher: DatagramCipher,
    session_id: u64,
    seq: u64,
    nonce: u32,
}

fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    getrandom::fill(&mut b).expect("randomness");
    b
}

/// Result of a successful handshake.
struct Connected {
    client: Client,
    server_id: Id,
    server_name: String,
    paired: Option<(Id, Secret)>,
}

impl Client {
    /// Does the encrypted handshake. `ikm` is the device secret (connect)
    /// or the pairing code (pair).
    async fn handshake(
        host: &str,
        port: u16,
        mode: HelloMode,
        device_id: Id,
        ikm: &[u8],
        expected_server: Option<Id>,
    ) -> Result<Connected> {
        let stream = TcpStream::connect((host, port))
            .await
            .with_context(|| format!("couldn't connect to {host}:{port}"))?;
        stream.set_nodelay(true)?;
        let server_addr = stream.peer_addr()?;
        let (mut rd, mut wr) = stream.into_split();

        let client_nonce = random::<16>();
        let hello = ClientMsg::Hello {
            version: PROTOCOL_VERSION,
            mode,
            device_id,
            nonce: client_nonce,
            device_name: "remotepad-test".into(),
        };
        write_frame(&mut wr, &hello.encode()).await?;
        let body = read_frame(&mut rd).await?.context("server closed the connection")?;
        let (server_id, server_nonce) = match ServerMsg::decode(&body)? {
            ServerMsg::Challenge { server_id, nonce } => (server_id, nonce),
            ServerMsg::Reject { reason } => bail!("server rejected us: {reason:?}"),
            other => bail!("unexpected reply {other:?}"),
        };
        if let Some(expected) = expected_server
            && expected != server_id
        {
            bail!("that's a different RemotePad server than the one we paired with");
        }
        let purpose = if mode == HelloMode::Pair { KeyPurpose::Pair } else { KeyPurpose::Connect };
        let keys = derive_session_keys(purpose, ikm, &client_nonce, &server_nonce, &server_id);
        let mut tx = FrameCipher::client_to_server(&keys);
        let mut rx = FrameCipher::server_to_client(&keys);
        write_frame(&mut wr, &tx.seal(&ClientMsg::Ready.encode())).await?;

        let mut paired = None;
        let welcome = loop {
            let body = read_frame(&mut rd)
                .await?
                .context("server closed the connection (wrong pairing code, or pairing not open?)")?;
            let msg = ServerMsg::decode(&rx.open(&body).context("server reply didn't decrypt")?)?;
            match msg {
                ServerMsg::Paired { device_id, secret } => paired = Some((device_id, secret)),
                w @ ServerMsg::Welcome { .. } => break w,
                other => bail!("unexpected message {other:?}"),
            }
        };
        let ServerMsg::Welcome { session_id, udp_port, server_name, .. } = welcome else { unreachable!() };

        let udp = UdpSocket::bind(if server_addr.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" }).await?;
        udp.connect((server_addr.ip(), udp_port)).await?;
        println!("connected to \"{server_name}\" (session {session_id:016x}, encrypted)");
        Ok(Connected {
            client: Client {
                rd,
                wr,
                tx,
                rx,
                udp,
                udp_cipher: DatagramCipher::new(&keys),
                session_id,
                seq: 0,
                nonce: 0,
            },
            server_id,
            server_name,
            paired,
        })
    }

    async fn tcp(&mut self, msg: ClientMsg) -> Result<()> {
        write_frame(&mut self.wr, &self.tx.seal(&msg.encode())).await?;
        Ok(())
    }

    async fn udp(&mut self, msg: ClientMsg) -> Result<()> {
        self.seq += 1;
        let header = UdpHeader {
            session_id: self.session_id,
            counter: self.seq,
        };
        self.udp.send(&seal_datagram(&self.udp_cipher, header, &msg)).await?;
        Ok(())
    }

    /// Sends a Ping without waiting for the Pong (keeps the session alive).
    async fn heartbeat(&mut self) -> Result<()> {
        self.nonce = self.nonce.wrapping_add(1);
        self.tcp(ClientMsg::Ping { nonce: self.nonce }).await
    }

    /// Sends a Ping and waits for its Pong, skipping any older Pongs.
    async fn ping(&mut self) -> Result<Duration> {
        self.heartbeat().await?;
        let want = self.nonce;
        let start = Instant::now();
        loop {
            let body = read_frame(&mut self.rd).await?.context("server closed")?;
            if let ServerMsg::Pong { nonce } = ServerMsg::decode(&self.rx.open(&body)?)?
                && nonce == want
            {
                return Ok(start.elapsed());
            }
        }
    }
}

async fn discover(port: u16) -> Result<()> {
    let sock = UdpSocket::bind("0.0.0.0:0").await?;
    sock.set_broadcast(true)?;
    for target in ["255.255.255.255", "127.0.0.1"] {
        let _ = sock.send_to(&DISCOVERY_QUERY, (target, port)).await;
    }
    let mut buf = [0u8; 512];
    let deadline = Instant::now() + Duration::from_millis(1500);
    let mut seen = std::collections::HashSet::new();
    while let Ok(Ok((len, from))) = tokio::time::timeout_at(deadline.into(), sock.recv_from(&mut buf)).await {
        if let Ok(r) = DiscoveryReply::decode(&buf[..len])
            && seen.insert((from.ip(), r.server_id))
        {
            println!("found \"{}\" at {}:{} (id {}, protocol {})", r.name, from.ip(), r.tcp_port, &hex(&r.server_id)[..8], r.version);
        }
    }
    if seen.is_empty() {
        println!("no servers answered");
    }
    Ok(())
}

#[tokio::main]
async fn main() -> Result<()> {
    let args = Args::parse();
    match &args.cmd {
        Cmd::Discover => return discover(args.port).await,
        Cmd::Pair { code } => {
            let code = normalize_pairing_code(code).context("that doesn't look like a pairing code")?;
            let host = args.host.clone().context("--host is needed for pairing")?;
            let c = Client::handshake(&host, args.port, HelloMode::Pair, [0; 16], code.as_bytes(), None).await?;
            let (device_id, secret) = c.paired.context("server didn't hand out credentials")?;
            let creds = Creds {
                host,
                port: args.port,
                server_id: hex(&c.server_id),
                server_name: c.server_name.clone(),
                device_id: hex(&device_id),
                secret: hex(&secret),
            };
            std::fs::write(&args.creds, serde_json::to_string_pretty(&creds)?)?;
            println!("paired with \"{}\"; credentials saved to {}", c.server_name, args.creds.display());
            return Ok(());
        }
        _ => {}
    }
    let creds: Creds = serde_json::from_str(
        &std::fs::read_to_string(&args.creds)
            .with_context(|| format!("no credentials in {} (pair first)", args.creds.display()))?,
    )?;
    let host = args.host.clone().unwrap_or_else(|| creds.host.clone());
    let device_id: Id = from_hex(&creds.device_id).context("bad device_id")?;
    let secret: Secret = from_hex(&creds.secret).context("bad secret")?;
    let server_id: Id = from_hex(&creds.server_id).context("bad server_id")?;
    let mut c = Client::handshake(&host, creds.port, HelloMode::Connect, device_id, &secret, Some(server_id))
        .await?
        .client;

    match args.cmd {
        Cmd::Discover | Cmd::Pair { .. } => unreachable!(),
        Cmd::Listen { seconds } => {
            // A neutral state plugs in this session's controller.
            c.udp(ClientMsg::Gamepad(GamepadState::NEUTRAL)).await?;
            println!("listening for {seconds} s");
            let end = Instant::now() + Duration::from_secs_f64(seconds);
            let mut last_beat = Instant::now();
            while Instant::now() < end {
                if last_beat.elapsed() >= Duration::from_millis(HEARTBEAT_INTERVAL_MS) {
                    c.heartbeat().await?;
                    c.udp(ClientMsg::Gamepad(GamepadState::NEUTRAL)).await?; // keep the controller alive
                    last_beat = Instant::now();
                }
                match tokio::time::timeout(Duration::from_millis(100), read_frame(&mut c.rd)).await {
                    Ok(Ok(Some(body))) => match ServerMsg::decode(&c.rx.open(&body)?)? {
                        ServerMsg::Pong { .. } => {}
                        other => println!("server: {other:?}"),
                    },
                    Ok(Ok(None)) => bail!("server closed the connection"),
                    Ok(Err(e)) => return Err(e.into()),
                    Err(_) => {}
                }
            }
        }
        Cmd::Circle { radius, seconds } => {
            let hz = 125.0;
            let steps = (seconds * hz) as u32;
            let mut tick = tokio::time::interval(Duration::from_secs_f64(1.0 / hz));
            let mut last_beat = Instant::now();
            // Track the exact position and send whole-pixel differences, so
            // rounding never builds up and the cursor ends where it started.
            let (mut sent_x, mut sent_y) = (0i32, 0i32);
            for i in 1..=steps {
                tick.tick().await;
                let angle = TAU * i as f64 / steps as f64;
                let x = (radius * angle.cos() - radius).round() as i32;
                let y = (radius * angle.sin()).round() as i32;
                let (dx, dy) = (x - sent_x, y - sent_y);
                if dx != 0 || dy != 0 {
                    c.udp(ClientMsg::MouseMove { dx: dx as i16, dy: dy as i16 }).await?;
                    (sent_x, sent_y) = (x, y);
                }
                if last_beat.elapsed() >= Duration::from_millis(HEARTBEAT_INTERVAL_MS) {
                    c.heartbeat().await?;
                    last_beat = Instant::now();
                }
            }
            println!("sent {} datagrams; net movement ({sent_x}, {sent_y})", c.seq);
        }
        Cmd::Ping { count } => {
            let mut times = Vec::new();
            for _ in 0..count {
                times.push(c.ping().await?);
                tokio::time::sleep(Duration::from_millis(50)).await;
            }
            times.sort();
            let ms = |d: Duration| d.as_secs_f64() * 1000.0;
            println!(
                "{count} pings: min {:.2} ms, median {:.2} ms, max {:.2} ms",
                ms(times[0]),
                ms(times[times.len() / 2]),
                ms(times[times.len() - 1])
            );
        }
        Cmd::Click { button } => {
            let button = MouseButton::from(button);
            c.tcp(ClientMsg::MouseButton { button, pressed: true }).await?;
            tokio::time::sleep(Duration::from_millis(60)).await;
            c.tcp(ClientMsg::MouseButton { button, pressed: false }).await?;
            c.ping().await?; // make sure both arrived before we disconnect
            println!("clicked {button:?}");
        }
        Cmd::Scroll { notches } => {
            // Quarter-notch steps, like a phone sending smooth scroll.
            let step = SCROLL_UNITS_PER_NOTCH / 4 * notches.signum();
            for _ in 0..(notches.unsigned_abs() * 4) {
                c.udp(ClientMsg::Scroll { dx: 0, dy: step }).await?;
                tokio::time::sleep(Duration::from_millis(15)).await;
            }
            c.ping().await?;
            println!("scrolled {notches} notch(es) in {} datagrams", c.seq);
        }
        Cmd::Type { text } => {
            // Split at char boundaries into messages of at most 255 bytes.
            let mut chunk = String::new();
            for ch in text.chars() {
                if chunk.len() + ch.len_utf8() > 255 {
                    c.tcp(ClientMsg::Text { text: std::mem::take(&mut chunk) }).await?;
                }
                chunk.push(ch);
            }
            if !chunk.is_empty() {
                c.tcp(ClientMsg::Text { text: chunk }).await?;
            }
            c.ping().await?;
            println!("typed {:?}", text);
        }
        Cmd::Key { combo } => {
            let usages = combo
                .split('+')
                .map(|name| keys::from_name(name.trim()).with_context(|| format!("unknown key {name:?}")))
                .collect::<Result<Vec<_>>>()?;
            for &usage in &usages {
                c.tcp(ClientMsg::Key { usage, pressed: true }).await?;
            }
            for &usage in usages.iter().rev() {
                c.tcp(ClientMsg::Key { usage, pressed: false }).await?;
            }
            c.ping().await?;
            println!("pressed {combo}");
        }
        Cmd::Gamepad { wait, edge_cases } => {
            let mut last_beat = Instant::now();
            // Sends `state` every 10 ms for `ms`, with heartbeats.
            async fn hold(c: &mut Client, state: GamepadState, ms: u64, last_beat: &mut Instant) -> Result<()> {
                let end = Instant::now() + Duration::from_millis(ms);
                while Instant::now() < end {
                    c.udp(ClientMsg::Gamepad(state)).await?;
                    if last_beat.elapsed() >= Duration::from_millis(HEARTBEAT_INTERVAL_MS) {
                        c.heartbeat().await?;
                        *last_beat = Instant::now();
                    }
                    tokio::time::sleep(Duration::from_millis(10)).await;
                }
                Ok(())
            }
            let n = GamepadState::NEUTRAL;
            hold(&mut c, n, (wait * 1000.0) as u64 + 50, &mut last_beat).await?;
            println!("A, then B");
            hold(&mut c, GamepadState { buttons: pad::A, ..n }, 200, &mut last_beat).await?;
            hold(&mut c, GamepadState { buttons: pad::B, ..n }, 200, &mut last_beat).await?;
            println!("left stick: full right, full up");
            hold(&mut c, GamepadState { lx: i16::MAX, ..n }, 200, &mut last_beat).await?;
            hold(&mut c, GamepadState { ly: i16::MAX, ..n }, 200, &mut last_beat).await?;
            println!("right stick left + right trigger, D-pad up-right + LB");
            hold(&mut c, GamepadState { rx: i16::MIN, rt: 255, ..n }, 200, &mut last_beat).await?;
            hold(&mut c, GamepadState { buttons: pad::DPAD_UP | pad::DPAD_RIGHT | pad::LB, ..n }, 200, &mut last_beat).await?;
            hold(&mut c, n, 200, &mut last_beat).await?;

            if edge_cases {
                println!("late packet: X at seq N, then Y with an older seq (must be ignored)");
                c.udp(ClientMsg::Gamepad(GamepadState { buttons: pad::X, ..n })).await?;
                let newest = c.seq;
                c.seq = newest - 5; // next datagram goes out as newest-4
                c.udp(ClientMsg::Gamepad(GamepadState { buttons: pad::Y, ..n })).await?;
                c.seq = newest;
                tokio::time::sleep(Duration::from_millis(200)).await;
                hold(&mut c, n, 100, &mut last_beat).await?;

                println!("holding A, then going quiet (heartbeats only): server should center it after 1 s");
                hold(&mut c, GamepadState { buttons: pad::A, ..n }, 100, &mut last_beat).await?;
                for _ in 0..3 {
                    tokio::time::sleep(Duration::from_millis(600)).await;
                    c.heartbeat().await?;
                }
            }
            // Leave neutral over TCP, the way the app does when closing the controller.
            c.tcp(ClientMsg::Gamepad(n)).await?;
            c.ping().await?;
            println!("done");
        }
        Cmd::StuckTest { go_silent } => {
            c.tcp(ClientMsg::MouseButton {
                button: MouseButton::Middle,
                pressed: true,
            })
            .await?;
            c.tcp(ClientMsg::Key {
                usage: keys::usage::LEFT_SHIFT,
                pressed: true,
            })
            .await?;
            c.ping().await?;
            if go_silent {
                println!("holding middle button + shift and going silent; server should release them within 3 s");
                tokio::time::sleep(Duration::from_secs(5)).await;
            } else {
                println!("holding middle button + shift and disconnecting; server should release them now");
            }
        }
    }
    Ok(())
}
