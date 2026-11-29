//! System tray icon: shows who's connected, and offers "Pair new phone",
//! "Start at login" and "Quit".
//! Linux: StatusNotifierItem over D-Bus (KDE natively; GNOME with the
//! AppIndicator extension). Windows: the notification area.

use crate::UiCommand;
use tokio::sync::mpsc::UnboundedSender;

/// The icon: a touchpad with two buttons, as RGBA pixels.
fn icon_rgba(size: u32) -> Vec<u8> {
    let s = size as f32;
    let mut px = vec![0u8; (size * size * 4) as usize];
    let in_round_rect = |x: f32, y: f32, x0: f32, y0: f32, x1: f32, y1: f32, r: f32| {
        let cx = x.clamp(x0 + r, x1 - r);
        let cy = y.clamp(y0 + r, y1 - r);
        x >= x0 && x <= x1 && y >= y0 && y <= y1 && (x - cx).powi(2) + (y - cy).powi(2) <= r * r
    };
    for y in 0..size {
        for x in 0..size {
            let (fx, fy) = (x as f32 + 0.5, y as f32 + 0.5);
            let color: Option<[u8; 3]> = if in_round_rect(fx, fy, s * 0.12, s * 0.12, s * 0.88, s * 0.62, s * 0.08) {
                Some([0xEE, 0xF1, 0xF5])
            } else if in_round_rect(fx, fy, s * 0.12, s * 0.70, s * 0.47, s * 0.88, s * 0.05)
                || in_round_rect(fx, fy, s * 0.53, s * 0.70, s * 0.88, s * 0.88, s * 0.05)
            {
                Some([0x6F, 0x9C, 0xFF])
            } else {
                None
            };
            if let Some([r, g, b]) = color {
                let i = ((y * size + x) * 4) as usize;
                px[i..i + 4].copy_from_slice(&[r, g, b, 0xFF]);
            }
        }
    }
    px
}

fn status_line(connected: &[String]) -> String {
    match connected.len() {
        0 => "No phone connected".into(),
        1 => format!("Connected: {}", connected[0]),
        n => format!("{n} phones connected"),
    }
}

pub use imp::{TrayHandle, start};

#[cfg(target_os = "linux")]
mod imp {
    use super::*;
    use ksni::TrayMethods;
    use ksni::menu::{CheckmarkItem, StandardItem};

    struct RemotePadTray {
        server_name: String,
        connected: Vec<String>,
        autostart: bool,
        cmds: UnboundedSender<UiCommand>,
    }

    impl ksni::Tray for RemotePadTray {
        fn id(&self) -> String {
            "remotepad-server".into()
        }

        fn title(&self) -> String {
            "RemotePad".into()
        }

        fn icon_name(&self) -> String {
            "input-touchpad".into()
        }

        fn icon_pixmap(&self) -> Vec<ksni::Icon> {
            // StatusNotifierItem wants ARGB in network byte order.
            let size = 32;
            let data = icon_rgba(size)
                .chunks(4)
                .flat_map(|p| [p[3], p[0], p[1], p[2]])
                .collect();
            vec![ksni::Icon { width: size as i32, height: size as i32, data }]
        }

        fn tool_tip(&self) -> ksni::ToolTip {
            ksni::ToolTip {
                title: format!("RemotePad · {}", self.server_name),
                description: status_line(&self.connected),
                ..Default::default()
            }
        }

        fn menu(&self) -> Vec<ksni::MenuItem<Self>> {
            vec![
                StandardItem {
                    label: status_line(&self.connected),
                    enabled: false,
                    ..Default::default()
                }
                .into(),
                ksni::MenuItem::Separator,
                StandardItem {
                    label: "Pair new phone…".into(),
                    icon_name: "list-add".into(),
                    activate: Box::new(|t: &mut Self| {
                        let _ = t.cmds.send(UiCommand::Pair { show_page: true });
                    }),
                    ..Default::default()
                }
                .into(),
                CheckmarkItem {
                    label: "Start at login".into(),
                    checked: self.autostart,
                    activate: Box::new(|t: &mut Self| {
                        let _ = t.cmds.send(UiCommand::ToggleAutostart);
                    }),
                    ..Default::default()
                }
                .into(),
                ksni::MenuItem::Separator,
                StandardItem {
                    label: "Quit".into(),
                    icon_name: "application-exit".into(),
                    activate: Box::new(|t: &mut Self| {
                        let _ = t.cmds.send(UiCommand::Quit);
                    }),
                    ..Default::default()
                }
                .into(),
            ]
        }
    }

    pub struct TrayHandle(ksni::Handle<RemotePadTray>);

    impl TrayHandle {
        pub async fn update(&self, connected: Vec<String>, autostart: bool) {
            self.0
                .update(|t| {
                    t.connected = connected;
                    t.autostart = autostart;
                })
                .await;
        }
    }

    /// Shows the tray icon, or returns `None` if there's no tray to show it in.
    pub async fn start(cmds: UnboundedSender<UiCommand>, server_name: String, autostart: bool) -> Option<TrayHandle> {
        let tray = RemotePadTray { server_name, connected: Vec::new(), autostart, cmds };
        match tray.spawn().await {
            Ok(handle) => Some(TrayHandle(handle)),
            Err(e) => {
                log::info!("no tray icon ({e}); use the terminal instead");
                None
            }
        }
    }
}

#[cfg(windows)]
mod imp {
    use super::*;
    use std::sync::Arc;
    use std::sync::mpsc;
    use std::time::Duration;
    use tray_icon::menu::{CheckMenuItem, Menu, MenuEvent, MenuItem, PredefinedMenuItem};
    use tray_icon::{Icon, TrayIconBuilder};
    use windows_sys::Win32::UI::WindowsAndMessaging::{DispatchMessageW, MSG, PM_REMOVE, PeekMessageW, TranslateMessage};

    struct Update {
        connected: Vec<String>,
        autostart: bool,
    }

    pub struct TrayHandle(mpsc::Sender<Update>);

    impl TrayHandle {
        pub async fn update(&self, connected: Vec<String>, autostart: bool) {
            let _ = self.0.send(Update { connected, autostart });
        }
    }

    /// The tray icon and its menu must live on one thread that pumps window
    /// messages, so it gets a thread of its own.
    pub async fn start(cmds: UnboundedSender<UiCommand>, server_name: String, autostart: bool) -> Option<TrayHandle> {
        let (tx, rx) = mpsc::channel::<Update>();
        let (ready_tx, ready_rx) = tokio::sync::oneshot::channel::<bool>();
        std::thread::Builder::new()
            .name("tray".into())
            .spawn(move || {
                let status = MenuItem::new(status_line(&[]), false, None);
                let pair = MenuItem::new("Pair new phone…", true, None);
                let auto = CheckMenuItem::new("Start at login", true, autostart, None);
                let quit = MenuItem::new("Quit", true, None);
                let menu = Menu::new();
                let built = menu
                    .append_items(&[
                        &status,
                        &PredefinedMenuItem::separator(),
                        &pair,
                        &auto,
                        &PredefinedMenuItem::separator(),
                        &quit,
                    ])
                    .ok()
                    .and_then(|_| Icon::from_rgba(icon_rgba(32), 32, 32).ok())
                    .and_then(|icon| {
                        TrayIconBuilder::new()
                            .with_menu(Box::new(menu))
                            .with_tooltip(format!("RemotePad · {server_name}"))
                            .with_icon(icon)
                            .build()
                            .ok()
                    });
                let Some(tray) = built else {
                    let _ = ready_tx.send(false);
                    return;
                };
                let (pair_id, auto_id, quit_id) = (pair.id().clone(), auto.id().clone(), quit.id().clone());
                MenuEvent::set_event_handler(Some(Arc::new(move |e: MenuEvent| {
                    let cmd = if e.id == pair_id {
                        UiCommand::Pair { show_page: true }
                    } else if e.id == auto_id {
                        UiCommand::ToggleAutostart
                    } else if e.id == quit_id {
                        UiCommand::Quit
                    } else {
                        return;
                    };
                    let _ = cmds.send(cmd);
                })));
                let _ = ready_tx.send(true);
                loop {
                    unsafe {
                        let mut msg: MSG = std::mem::zeroed();
                        while PeekMessageW(&mut msg, std::ptr::null_mut(), 0, 0, PM_REMOVE) != 0 {
                            TranslateMessage(&msg);
                            DispatchMessageW(&msg);
                        }
                    }
                    loop {
                        match rx.try_recv() {
                            Ok(u) => {
                                let line = status_line(&u.connected);
                                status.set_text(&line);
                                auto.set_checked(u.autostart);
                                let _ = tray.set_tooltip(Some(format!("RemotePad · {server_name}\n{line}")));
                            }
                            Err(mpsc::TryRecvError::Empty) => break,
                            Err(mpsc::TryRecvError::Disconnected) => return,
                        }
                    }
                    std::thread::sleep(Duration::from_millis(30));
                }
            })
            .ok()?;
        match ready_rx.await {
            Ok(true) => Some(TrayHandle(tx)),
            _ => {
                log::info!("no tray icon; use the terminal instead");
                None
            }
        }
    }
}

#[cfg(not(any(target_os = "linux", windows)))]
mod imp {
    use super::*;

    pub struct TrayHandle;

    impl TrayHandle {
        pub async fn update(&self, _connected: Vec<String>, _autostart: bool) {}
    }

    pub async fn start(_cmds: UnboundedSender<UiCommand>, _server_name: String, _autostart: bool) -> Option<TrayHandle> {
        let _ = (icon_rgba, status_line);
        None
    }
}
