//! RemotePad PC server: pairs with phones, and turns their input into a real
//! mouse, keyboard and game controllers (uinput on Linux, SendInput and
//! ViGEm on Windows).

mod active_app;
mod autostart;
mod input;
mod pairing;
mod session;
mod store;
mod tray;

use anyhow::{Context, Result};
use clap::{Args, Parser, Subcommand, ValueEnum};
use input::{InputCmd, InputHandle, InputThread};
use pairing::PairingWindow;
use remotepad_protocol::crypto::{Id, format_pairing_code, hex};
use remotepad_protocol::{
    ClientMsg, DEFAULT_PORT, DISCOVERY_QUERY, DiscoveryReply, PROTOCOL_VERSION, UdpHeader, open_datagram,
};
use session::SessionEntry;
use std::collections::HashMap;
use std::io::IsTerminal;
use std::net::{IpAddr, SocketAddr};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use store::Store;
use tokio::net::{TcpListener, UdpSocket};
use tokio::sync::mpsc::{UnboundedSender, unbounded_channel};

#[derive(Parser)]
#[command(version, about = "RemotePad PC server")]
struct Cli {
    #[command(subcommand)]
    command: Option<Command>,
    #[command(flatten)]
    run: RunArgs,
    /// Where the server keeps its id and paired phones
    /// (default: ~/.config/remotepad, or %APPDATA%\remotepad).
    #[arg(long, global = true)]
    config_dir: Option<PathBuf>,
}

#[derive(Subcommand)]
enum Command {
    /// List paired phones.
    Devices,
    /// Forget a paired phone (by name, or the start of its id).
    Unpair { who: String },
    /// Start the server automatically when you log in.
    Autostart {
        #[arg(value_enum)]
        action: AutostartAction,
    },
}

#[derive(Clone, Copy, ValueEnum)]
enum AutostartAction {
    On,
    Off,
    Status,
}

#[derive(Args)]
struct RunArgs {
    /// Port for both TCP and UDP.
    #[arg(long, default_value_t = DEFAULT_PORT)]
    port: u16,
    /// Address to listen on.
    #[arg(long, default_value = "0.0.0.0")]
    bind: IpAddr,
    /// Name shown to phones. Defaults to the computer's hostname.
    #[arg(long)]
    name: Option<String>,
    /// Log input instead of injecting it.
    #[arg(long)]
    dry_run: bool,
    /// Open pairing right away (it opens by itself while no phone is paired).
    #[arg(long)]
    pair: bool,
    /// Don't show a tray icon.
    #[arg(long)]
    no_tray: bool,
    /// Started at login: no console window (Windows), pairing shown as a web page.
    #[arg(long, hide = true)]
    background: bool,
}

/// Things the terminal and tray can ask for.
pub enum UiCommand {
    Pair { show_page: bool },
    Devices,
    ToggleAutostart,
    Quit,
}

/// Things sessions report back to the main loop.
pub enum ServerEvent {
    Paired(String),
    SessionsChanged,
}

/// State shared by the TCP sessions and the UDP task.
pub struct Shared {
    pub server_name: String,
    pub server_id: Id,
    pub udp_port: u16,
    pub store: Mutex<Store>,
    pub pairing: Mutex<Option<PairingWindow>>,
    pub sessions: Mutex<HashMap<u64, SessionEntry>>,
    pub input: InputHandle,
    pub events: UnboundedSender<ServerEvent>,
}

#[tokio::main]
async fn main() -> Result<()> {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info"))
        .format_timestamp_millis()
        .init();
    let cli = Cli::parse();
    let dir = match cli.config_dir {
        Some(d) => d,
        None => store::default_dir()?,
    };

    match cli.command {
        Some(Command::Devices) => {
            let mut store = Store::open(dir)?;
            print_devices(&mut store);
            Ok(())
        }
        Some(Command::Unpair { who }) => {
            let mut store = Store::open(dir)?;
            let gone = store.remove(&who)?;
            if gone.is_empty() {
                println!("No paired phone matches \"{who}\". See `remotepad-server devices`.");
            }
            for d in gone {
                println!("Unpaired \"{}\" ({}). It has to pair again to connect.", d.name, &d.id[..8]);
            }
            Ok(())
        }
        Some(Command::Autostart { action }) => {
            match action {
                AutostartAction::On => {
                    autostart::set(true)?;
                    println!("RemotePad server will start when you log in.");
                }
                AutostartAction::Off => {
                    autostart::set(false)?;
                    println!("RemotePad server won't start at login any more.");
                }
                AutostartAction::Status => {
                    let on = autostart::is_enabled();
                    println!("Start at login: {}", if on { "on" } else { "off" });
                }
            }
            Ok(())
        }
        None => run(cli.run, dir).await,
    }
}

fn print_devices(store: &mut Store) {
    let devices = store.devices();
    if devices.is_empty() {
        println!("No phones paired yet. Start the server; it shows a pairing code.");
        return;
    }
    println!("Paired phones:");
    for d in devices {
        println!("  {}  {}", &d.id[..8], d.name);
    }
}

async fn run(args: RunArgs, dir: PathBuf) -> Result<()> {
    #[cfg(windows)]
    if args.background {
        // Autostarted: don't keep a console window open.
        unsafe { windows_sys::Win32::System::Console::FreeConsole() };
    }
    let interactive = std::io::stdin().is_terminal() && !args.background;

    let store = Store::open(dir)?;
    let backend = input::create_backend(args.dry_run)?;
    let backend_desc = backend.describe();
    let (rumble_tx, mut rumble) = unbounded_channel();
    let input_thread = InputThread::spawn(backend, rumble_tx);

    let addr = SocketAddr::new(args.bind, args.port);
    let tcp = TcpListener::bind(addr)
        .await
        .with_context(|| format!("couldn't listen on TCP {addr} (is another RemotePad server running?)"))?;
    let udp = Arc::new(
        UdpSocket::bind(addr)
            .await
            .with_context(|| format!("couldn't listen on UDP {addr}"))?,
    );

    let (events_tx, mut events) = unbounded_channel();
    let (cmds_tx, mut cmds) = unbounded_channel();
    let shared = Arc::new(Shared {
        server_name: args.name.unwrap_or_else(hostname),
        server_id: store.server_id,
        udp_port: udp.local_addr()?.port(),
        store: Mutex::new(store),
        pairing: Mutex::new(None),
        sessions: Mutex::new(HashMap::new()),
        input: input_thread.handle(),
        events: events_tx,
    });

    print_banner(&shared, addr, &backend_desc);
    tokio::spawn(udp_loop(udp, shared.clone(), args.port));
    {
        let shared = shared.clone();
        tokio::spawn(async move {
            loop {
                match tcp.accept().await {
                    Ok((stream, peer)) => {
                        tokio::spawn(session::handle(stream, peer, shared.clone()));
                    }
                    Err(e) => log::warn!("accept failed: {e}"),
                }
            }
        });
    }

    if interactive {
        let cmds = cmds_tx.clone();
        std::thread::spawn(move || read_terminal_commands(cmds));
        println!("  Type  p  + Enter to pair another phone,  d  to list paired phones,  q  to quit.\n");
    }
    // Which app is in front, for phones' per-app layouts.
    let (app_tx, mut active_apps) = unbounded_channel::<String>();
    let config_dir = shared.store.lock().unwrap().dir().to_path_buf();
    let app_watcher = active_app::watch(app_tx, &config_dir).await;
    let mut active_app: Option<String> = None;

    let tray = if args.no_tray {
        None
    } else {
        tray::start(cmds_tx.clone(), shared.server_name.clone(), autostart::is_enabled()).await
    };

    let no_phones = shared.store.lock().unwrap().devices().is_empty();
    if args.pair || no_phones {
        if no_phones {
            println!("  No phone is paired yet, so pairing is open:");
        }
        // No terminal: show the QR as a web page, but only on a desktop
        // (tray present); headless, the code goes to the log.
        open_pairing(&shared, args.port, interactive, !interactive && tray.is_some())?;
    }

    let mut tick = tokio::time::interval(Duration::from_secs(2));
    loop {
        tokio::select! {
            _ = tokio::signal::ctrl_c() => break,
            Some(cmd) = cmds.recv() => match cmd {
                UiCommand::Pair { show_page } => {
                    if let Err(e) = open_pairing(&shared, args.port, interactive, show_page) {
                        log::warn!("couldn't start pairing: {e:#}");
                    }
                }
                UiCommand::Devices => print_devices(&mut shared.store.lock().unwrap()),
                UiCommand::ToggleAutostart => {
                    let on = !autostart::is_enabled();
                    match autostart::set(on) {
                        Ok(()) => log::info!("start at login: {}", if on { "on" } else { "off" }),
                        Err(e) => log::warn!("couldn't change start at login: {e:#}"),
                    }
                    update_tray(&tray, &shared).await;
                }
                UiCommand::Quit => break,
            },
            Some(app) = active_apps.recv() => {
                if active_app.as_deref() != Some(app.as_str()) {
                    log::debug!("active app: {app}");
                    send_to_all(&shared, &remotepad_protocol::ServerMsg::ActiveApp { name: app.clone() });
                    active_app = Some(app);
                }
            }
            Some((session, strong, weak)) = rumble.recv() => {
                // A game rumbled this session's controller: tell its phone.
                if let Some(s) = shared.sessions.lock().unwrap().get(&session) {
                    let _ = s.outbox.send(remotepad_protocol::ServerMsg::Rumble { strong, weak });
                }
            }
            Some(event) = events.recv() => match event {
                ServerEvent::Paired(name) => {
                    remove_pairing_page(&shared);
                    println!("\n  ✓ Paired \"{name}\". It will connect by itself from now on.\n");
                    update_tray(&tray, &shared).await;
                }
                ServerEvent::SessionsChanged => {
                    // Newly connected phones learn which app is in front.
                    if let Some(app) = &active_app {
                        send_to_all(&shared, &remotepad_protocol::ServerMsg::ActiveApp { name: app.clone() });
                    }
                    update_tray(&tray, &shared).await;
                }
            },
            _ = tick.tick() => {
                let expired = {
                    let mut window = shared.pairing.lock().unwrap();
                    let expired = window.as_ref().is_some_and(|w| !w.is_open());
                    if expired {
                        *window = None;
                    }
                    expired
                };
                if expired {
                    remove_pairing_page(&shared);
                    println!("  Pairing code expired. Type p (or use the tray) for a new one.");
                }
            }
        }
    }

    log::info!("shutting down");
    if let Some(w) = app_watcher {
        w.stop().await;
    }
    remove_pairing_page(&shared);
    drop(shared);
    tokio::task::spawn_blocking(move || input_thread.shutdown()).await?;
    Ok(())
}

fn send_to_all(shared: &Shared, msg: &remotepad_protocol::ServerMsg) {
    for s in shared.sessions.lock().unwrap().values() {
        let _ = s.outbox.send(msg.clone());
    }
}

async fn update_tray(tray: &Option<tray::TrayHandle>, shared: &Shared) {
    if let Some(t) = tray {
        let mut names: Vec<String> = shared.sessions.lock().unwrap().values().map(|s| s.device_name.clone()).collect();
        names.sort();
        t.update(names, autostart::is_enabled()).await;
    }
}

/// Opens a 5-minute pairing window and shows its QR code: in the terminal,
/// and as a web page if asked (tray, or no terminal).
fn open_pairing(shared: &Shared, port: u16, in_terminal: bool, show_page: bool) -> Result<()> {
    let window = PairingWindow::new()?;
    let hosts = pairing::lan_addresses();
    let uri = pairing::pairing_uri(&window.code, &shared.server_id, port, &shared.server_name, &hosts);
    if in_terminal {
        println!("{}", pairing::terminal_qr(&uri)?);
        println!("  Scan this in the RemotePad app (Pair new PC → Scan QR code),");
        println!("  or choose Enter code and type:  {}", format_pairing_code(&window.code));
        let addrs: Vec<String> = hosts.iter().map(|h| format!("{h}:{port}")).collect();
        println!("  PC address: {}", addrs.join(" or "));
        println!("  The code works once, for 5 minutes.\n");
    }
    if !in_terminal && !show_page {
        log::info!(
            "pairing code {} (PC address {})",
            format_pairing_code(&window.code),
            hosts.iter().map(|h| format!("{h}:{port}")).collect::<Vec<_>>().join(" or ")
        );
    }
    if show_page {
        let dir = shared.store.lock().unwrap().dir().to_path_buf();
        let page = pairing::write_page(&dir, &uri, &window.code, &shared.server_name, &hosts, port)?;
        if let Err(e) = open::that_detached(&page) {
            log::warn!("couldn't open {}: {e}", page.display());
        }
    }
    *shared.pairing.lock().unwrap() = Some(window);
    log::info!("pairing open for 5 minutes");
    Ok(())
}

/// The page holds a live pairing code; don't leave it lying around.
fn remove_pairing_page(shared: &Shared) {
    let path = shared.store.lock().unwrap().dir().join("pair.html");
    let _ = std::fs::remove_file(path);
}

fn read_terminal_commands(cmds: UnboundedSender<UiCommand>) {
    let mut line = String::new();
    loop {
        line.clear();
        match std::io::stdin().read_line(&mut line) {
            Ok(0) | Err(_) => return,
            Ok(_) => {}
        }
        let cmd = match line.trim().to_ascii_lowercase().as_str() {
            "p" | "pair" => UiCommand::Pair { show_page: false },
            "d" | "devices" => UiCommand::Devices,
            "q" | "quit" | "exit" => UiCommand::Quit,
            "" => continue,
            other => {
                println!("  Unknown command \"{other}\". p = pair a phone, d = list phones, q = quit.");
                continue;
            }
        };
        if cmds.send(cmd).is_err() {
            return;
        }
    }
}

/// Answers discovery broadcasts and receives encrypted movement / scroll /
/// gamepad datagrams for live sessions.
async fn udp_loop(sock: Arc<UdpSocket>, shared: Arc<Shared>, tcp_port: u16) {
    let mut buf = [0u8; 512];
    let reply = DiscoveryReply {
        version: PROTOCOL_VERSION,
        server_id: shared.server_id,
        tcp_port,
        name: shared.server_name.clone(),
    }
    .encode();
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
        let data = &buf[..len];
        if data.starts_with(&DISCOVERY_QUERY) {
            log::debug!("discovery query from {from}");
            let _ = sock.send_to(&reply, from).await;
            continue;
        }
        let Ok(header) = UdpHeader::decode(data) else {
            log::debug!("udp from {from}: not a RemotePad datagram");
            continue;
        };
        let msg = {
            let mut sessions = shared.sessions.lock().unwrap();
            let Some(session) = sessions.get_mut(&header.session_id) else {
                continue; // unknown or ended session
            };
            if session.peer_ip != from.ip().to_canonical() {
                log::debug!("udp from {from}: wrong address for session");
                continue;
            }
            // Decrypt first: only authentic packets may move the replay window.
            let msg = match open_datagram(&session.cipher, data) {
                Ok((_, msg)) => msg,
                Err(e) => {
                    log::debug!("udp from {from}: {e}");
                    continue;
                }
            };
            if !msg.allowed_over_udp() || !session.replay.accept(header.counter) {
                continue;
            }
            if let Some(last) = session.last_counter
                && header.counter > last + 1
            {
                log::debug!("udp from {from}: {} packet(s) lost", header.counter - last - 1);
            }
            session.last_counter = Some(session.last_counter.map_or(header.counter, |l| l.max(header.counter)));
            // Gamepad messages are snapshots: one that arrives after a newer
            // one would undo newer input, so drop it.
            if matches!(msg, ClientMsg::Gamepad(_)) {
                if session.last_pad_counter.is_some_and(|last| header.counter <= last) {
                    continue;
                }
                session.last_pad_counter = Some(header.counter);
            }
            msg
        };
        if let Some(cmd) = InputCmd::from_msg(msg, header.session_id) {
            shared.input.send(cmd);
        }
    }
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

fn print_banner(shared: &Shared, addr: SocketAddr, backend: &str) {
    let hosts: Vec<String> = pairing::lan_addresses().iter().map(|h| format!("{h}:{}", addr.port())).collect();
    let phones = shared.store.lock().unwrap().devices().len();
    println!();
    println!("  RemotePad server \"{}\"  (id {})", shared.server_name, &hex(&shared.server_id)[..8]);
    println!("  Listening on  {addr} (TCP + UDP)");
    println!("  Reachable at  {}", if hosts.is_empty() { "no network found".into() } else { hosts.join(", ") });
    println!("  Input         {backend}");
    println!("  Paired phones {phones} (they find this PC by themselves on the network)");
    println!();
}
