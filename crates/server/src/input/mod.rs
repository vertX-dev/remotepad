//! Injecting input into the OS.
//!
//! One thread owns the platform backend and applies [`InputCmd`]s in order.
//! Network tasks send commands through a channel, so they never block on
//! the OS and the backend never needs locking.

use anyhow::Result;
use remotepad_protocol::{ClientMsg, MouseButton};
use std::collections::HashSet;
use std::sync::mpsc;
use std::thread::JoinHandle;

mod dry_run;
#[cfg(target_os = "linux")]
mod linux;
#[cfg(windows)]
mod windows;

/// What the OS should do. Values are already validated and in OS units
/// (pixels for movement, 1/120 notch for scroll).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum InputCmd {
    MouseMove { dx: i32, dy: i32 },
    MouseButton { button: MouseButton, pressed: bool },
    Scroll { dx: i32, dy: i32 },
}

impl InputCmd {
    /// Converts an input message. Returns `None` for control messages.
    pub fn from_msg(msg: &ClientMsg) -> Option<Self> {
        match *msg {
            ClientMsg::MouseMove { dx, dy } => Some(InputCmd::MouseMove {
                dx: dx.into(),
                dy: dy.into(),
            }),
            ClientMsg::MouseButton { button, pressed } => {
                Some(InputCmd::MouseButton { button, pressed })
            }
            ClientMsg::Scroll { dx, dy } => Some(InputCmd::Scroll {
                dx: dx.into(),
                dy: dy.into(),
            }),
            ClientMsg::Hello { .. } | ClientMsg::Ping { .. } => None,
        }
    }
}

/// A way of making the OS believe a mouse (and later keyboard and gamepad) exists.
pub trait InputBackend: Send {
    /// Shown in the startup banner.
    fn describe(&self) -> String;
    fn mouse_move(&mut self, dx: i32, dy: i32) -> Result<()>;
    fn mouse_button(&mut self, button: MouseButton, pressed: bool) -> Result<()>;
    fn scroll(&mut self, dx: i32, dy: i32) -> Result<()>;
}

/// Creates the backend for this OS, or the logging one if `dry_run`.
pub fn create_backend(dry_run: bool) -> Result<Box<dyn InputBackend>> {
    if dry_run {
        return Ok(Box::new(dry_run::DryRun));
    }
    #[cfg(target_os = "linux")]
    return Ok(Box::new(linux::UinputMouse::new()?));
    #[cfg(windows)]
    return Ok(Box::new(windows::SendInputMouse));
    #[cfg(not(any(target_os = "linux", windows)))]
    anyhow::bail!("this OS isn't supported yet; run with --dry-run");
}

enum Envelope {
    Cmd(InputCmd),
    Shutdown,
}

/// Sends commands to the input thread. Cheap to clone.
#[derive(Clone)]
pub struct InputHandle(mpsc::Sender<Envelope>);

impl InputHandle {
    pub fn send(&self, cmd: InputCmd) {
        // Only fails if the input thread is gone, which means we're shutting down.
        let _ = self.0.send(Envelope::Cmd(cmd));
    }
}

/// Owns the input thread. Call [`InputThread::shutdown`] before exiting so
/// held buttons get released. That matters on Windows, where nothing else
/// releases them.
pub struct InputThread {
    handle: InputHandle,
    join: JoinHandle<()>,
}

impl InputThread {
    pub fn spawn(mut backend: Box<dyn InputBackend>) -> Self {
        let (tx, rx) = mpsc::channel();
        let join = std::thread::Builder::new()
            .name("input".into())
            .spawn(move || run(backend.as_mut(), rx))
            .expect("failed to spawn input thread");
        InputThread {
            handle: InputHandle(tx),
            join,
        }
    }

    pub fn handle(&self) -> InputHandle {
        self.handle.clone()
    }

    pub fn shutdown(self) {
        let _ = self.handle.0.send(Envelope::Shutdown);
        let _ = self.join.join();
    }
}

fn run(backend: &mut dyn InputBackend, rx: mpsc::Receiver<Envelope>) {
    // Buttons currently held down, whichever session pressed them.
    let mut held: HashSet<MouseButton> = HashSet::new();
    // Errors can repeat 100+ times a second (e.g. Windows blocks input while
    // a UAC prompt is open), so only log when the state changes.
    let mut failing = false;

    while let Ok(env) = rx.recv() {
        let cmd = match env {
            Envelope::Cmd(cmd) => cmd,
            Envelope::Shutdown => break,
        };
        let result = match cmd {
            InputCmd::MouseMove { dx, dy } => backend.mouse_move(dx, dy),
            InputCmd::MouseButton { button, pressed } => {
                if pressed {
                    held.insert(button);
                } else {
                    held.remove(&button);
                }
                backend.mouse_button(button, pressed)
            }
            InputCmd::Scroll { dx, dy } => backend.scroll(dx, dy),
        };
        match result {
            Ok(()) if failing => {
                log::info!("input injection working again");
                failing = false;
            }
            Ok(()) => {}
            Err(e) if !failing => {
                log::warn!("input injection failed: {e:#}");
                failing = true;
            }
            Err(_) => {}
        }
    }

    for button in held.drain() {
        log::info!("releasing {button:?} on shutdown");
        let _ = backend.mouse_button(button, false);
    }
}
