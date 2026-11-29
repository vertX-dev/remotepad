//! Which app is in front on the PC, so phones can switch layouts per app.
//!
//! - KDE (Wayland or X11): a tiny KWin script reports each newly activated
//!   window's app id (e.g. "firefox", "steam_app_1245620") to a D-Bus method
//!   this server provides. KWin has no other way to read the active window
//!   on Wayland. The script is unloaded when the server stops.
//! - Windows: the foreground window's program name, checked every second.

use std::path::Path;
use tokio::sync::mpsc::UnboundedSender;

pub use imp::watch;

#[cfg(target_os = "linux")]
mod imp {
    use super::*;

    const BUS_NAME: &str = "dev.remotepad.Server";
    const OBJECT_PATH: &str = "/dev/remotepad/Server";
    const SCRIPT_NAME: &str = "remotepad-active-window";
    const SCRIPT: &str = r#"// RemotePad: tells the RemotePad server which app is in front (per-app layouts).
function report(w) {
    if (!w) return;
    callDBus("dev.remotepad.Server", "/dev/remotepad/Server", "dev.remotepad.Server", "ActiveWindow",
             String(w.resourceClass || w.resourceName || ""));
}
if (workspace.windowActivated) {
    workspace.windowActivated.connect(report);
    report(workspace.activeWindow);
} else {
    workspace.clientActivated.connect(report);
    report(workspace.activeClient);
}
"#;

    struct Reporter {
        tx: UnboundedSender<String>,
    }

    #[zbus::interface(name = "dev.remotepad.Server")]
    impl Reporter {
        /// Called by the KWin script.
        fn active_window(&self, app: String) {
            if !app.is_empty() {
                let _ = self.tx.send(app);
            }
        }
    }

    pub struct Watcher {
        conn: zbus::Connection,
    }

    impl Watcher {
        pub async fn stop(self) {
            let _ = unload(&self.conn).await;
        }
    }

    async fn kwin(conn: &zbus::Connection, path: &str, iface: &str, method: &str, body: &(impl serde::Serialize + zbus::zvariant::DynamicType)) -> zbus::Result<zbus::Message> {
        conn.call_method(Some("org.kde.KWin"), path, Some(iface), method, body).await
    }

    async fn unload(conn: &zbus::Connection) -> zbus::Result<zbus::Message> {
        kwin(conn, "/Scripting", "org.kde.kwin.Scripting", "unloadScript", &(SCRIPT_NAME,)).await
    }

    /// Starts reporting the active app to [tx]; `None` if this desktop can't.
    pub async fn watch(tx: UnboundedSender<String>, dir: &Path) -> Option<Watcher> {
        let conn = zbus::connection::Builder::session()
            .ok()?
            .name(BUS_NAME)
            .ok()?
            .serve_at(OBJECT_PATH, Reporter { tx })
            .ok()?
            .build()
            .await
            .map_err(|e| log::info!("per-app layouts unavailable (D-Bus: {e})"))
            .ok()?;
        let path = dir.join("kwin-active-window.js");
        std::fs::write(&path, SCRIPT).ok()?;
        // A copy left over from a server that didn't exit cleanly would clash.
        let _ = unload(&conn).await;
        let id: i32 = match kwin(&conn, "/Scripting", "org.kde.kwin.Scripting", "loadScript", &(path.to_string_lossy().as_ref(), SCRIPT_NAME)).await {
            Ok(reply) => reply.body().deserialize().ok()?,
            Err(_) => {
                log::info!("per-app layouts unavailable (not running KDE Plasma)");
                return None;
            }
        };
        if id < 0 {
            log::info!("per-app layouts unavailable (KWin refused the script)");
            return None;
        }
        // KWin 6 names the script object /Scripting/Script<id>; KWin 5 used /<id>.
        let started = kwin(&conn, &format!("/Scripting/Script{id}"), "org.kde.kwin.Script", "run", &()).await.is_ok()
            || kwin(&conn, &format!("/{id}"), "org.kde.kwin.Script", "run", &()).await.is_ok();
        if !started {
            let _ = unload(&conn).await;
            log::info!("per-app layouts unavailable (couldn't start the KWin script)");
            return None;
        }
        log::info!("watching the active app (KWin)");
        Some(Watcher { conn })
    }
}

#[cfg(windows)]
mod imp {
    use super::*;
    use std::sync::Arc;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::time::Duration;
    use windows_sys::Win32::Foundation::CloseHandle;
    use windows_sys::Win32::System::Threading::{
        OpenProcess, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION, QueryFullProcessImageNameW,
    };
    use windows_sys::Win32::UI::WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId};

    pub struct Watcher {
        stop: Arc<AtomicBool>,
    }

    impl Watcher {
        pub async fn stop(self) {
            self.stop.store(true, Ordering::Relaxed);
        }
    }

    /// The foreground window's program name, e.g. "chrome".
    fn foreground_app() -> Option<String> {
        unsafe {
            let hwnd = GetForegroundWindow();
            if hwnd.is_null() {
                return None;
            }
            let mut pid = 0u32;
            GetWindowThreadProcessId(hwnd, &mut pid);
            if pid == 0 {
                return None;
            }
            let process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
            if process.is_null() {
                return None;
            }
            let mut buf = [0u16; 1024];
            let mut len = buf.len() as u32;
            let ok = QueryFullProcessImageNameW(process, PROCESS_NAME_WIN32, buf.as_mut_ptr(), &mut len);
            CloseHandle(process);
            if ok == 0 {
                return None;
            }
            let path = String::from_utf16_lossy(&buf[..len as usize]);
            Path::new(&path).file_stem().map(|s| s.to_string_lossy().into_owned())
        }
    }

    pub async fn watch(tx: UnboundedSender<String>, _dir: &Path) -> Option<Watcher> {
        let stop = Arc::new(AtomicBool::new(false));
        let flag = stop.clone();
        std::thread::Builder::new()
            .name("active-app".into())
            .spawn(move || {
                let mut last = None;
                while !flag.load(Ordering::Relaxed) {
                    let app = foreground_app();
                    if app.is_some() && app != last {
                        if tx.send(app.clone().unwrap()).is_err() {
                            return;
                        }
                        last = app;
                    }
                    std::thread::sleep(Duration::from_secs(1));
                }
            })
            .ok()?;
        Some(Watcher { stop })
    }
}

#[cfg(not(any(target_os = "linux", windows)))]
mod imp {
    use super::*;

    pub struct Watcher;

    impl Watcher {
        pub async fn stop(self) {}
    }

    pub async fn watch(_tx: UnboundedSender<String>, _dir: &Path) -> Option<Watcher> {
        None
    }
}
