//! Stand-in for the phone: connects to the server and sends test input.
//!
//!   remotepad-test --token <T> circle      # mouse draws a circle (UDP)
//!   remotepad-test --token <T> ping        # measure round-trip latency
//!   remotepad-test --token <T> click left  # press and release a button
//!   remotepad-test --token <T> scroll -3   # scroll 3 notches down, smoothly
//!   remotepad-test --token <T> type "Hello!"   # type text
//!   remotepad-test --token <T> key ctrl+shift+t # press a key combination
//!   remotepad-test --token <T> stuck-test  # hold a button and a key, then vanish
//!   remotepad-test --token <T> gamepad     # exercise the virtual controller

use anyhow::{Context, Result, bail};
use clap::{Parser, Subcommand, ValueEnum};
use remotepad_protocol::io::{read_frame, write_frame};
use remotepad_protocol::keys;
use remotepad_protocol::{GamepadState, pad};
use remotepad_protocol::{
    ClientMsg, DEFAULT_PORT, HEARTBEAT_INTERVAL_MS, MouseButton, PROTOCOL_VERSION,
    SCROLL_UNITS_PER_NOTCH, ServerMsg, UdpHeader, encode_datagram,
};
use std::f64::consts::TAU;
use std::time::{Duration, Instant};
use tokio::net::tcp::{OwnedReadHalf, OwnedWriteHalf};
use tokio::net::{TcpStream, UdpSocket};

#[derive(Parser)]
#[command(about = "RemotePad test client (pretends to be the phone)")]
struct Args {
    /// Server address.
    #[arg(long, default_value = "127.0.0.1")]
    host: String,
    #[arg(long, default_value_t = DEFAULT_PORT)]
    port: u16,
    /// Token printed by the server at startup.
    #[arg(long, env = "REMOTEPAD_TOKEN")]
    token: String,
    #[command(subcommand)]
    cmd: Cmd,
}

#[derive(Subcommand)]
enum Cmd {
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
    udp: UdpSocket,
    session_id: u64,
    seq: u32,
    nonce: u32,
}

impl Client {
    async fn connect(host: &str, port: u16, token: &str) -> Result<Self> {
        let stream = TcpStream::connect((host, port))
            .await
            .with_context(|| format!("couldn't connect to {host}:{port}"))?;
        stream.set_nodelay(true)?;
        let server_addr = stream.peer_addr()?;
        let (mut rd, mut wr) = stream.into_split();

        let hello = ClientMsg::Hello {
            version: PROTOCOL_VERSION,
            token: token.to_string(),
            device_name: "remotepad-test".into(),
        };
        write_frame(&mut wr, &hello.encode()).await?;
        let body = read_frame(&mut rd).await?.context("server closed the connection")?;
        let (session_id, udp_port, server_name) = match ServerMsg::decode(&body)? {
            ServerMsg::Welcome {
                session_id,
                udp_port,
                server_name,
                ..
            } => (session_id, udp_port, server_name),
            ServerMsg::Reject { reason } => bail!("server rejected us: {reason:?}"),
            other => bail!("unexpected reply {other:?}"),
        };

        let udp = UdpSocket::bind(if server_addr.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" }).await?;
        udp.connect((server_addr.ip(), udp_port)).await?;
        println!("connected to \"{server_name}\" (session {session_id:016x})");
        Ok(Client {
            rd,
            wr,
            udp,
            session_id,
            seq: 0,
            nonce: 0,
        })
    }

    async fn tcp(&mut self, msg: ClientMsg) -> Result<()> {
        write_frame(&mut self.wr, &msg.encode()).await?;
        Ok(())
    }

    async fn udp(&mut self, msg: ClientMsg) -> Result<()> {
        self.seq = self.seq.wrapping_add(1);
        let header = UdpHeader {
            session_id: self.session_id,
            seq: self.seq,
        };
        self.udp.send(&encode_datagram(header, &msg)).await?;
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
            if let ServerMsg::Pong { nonce } = ServerMsg::decode(&body)?
                && nonce == want
            {
                return Ok(start.elapsed());
            }
        }
    }
}

#[tokio::main]
async fn main() -> Result<()> {
    let args = Args::parse();
    let mut c = Client::connect(&args.host, args.port, &args.token).await?;

    match args.cmd {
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
