//! Injecting input into the OS.
//!
//! One thread owns the platform backend and applies [`InputCmd`]s in order.
//! Network tasks send commands through a channel, so they never block on
//! the OS and the backend never needs locking.

use anyhow::Result;
use remotepad_protocol::keys;
use remotepad_protocol::{ClientMsg, MouseButton};
use std::collections::HashSet;
use std::sync::mpsc::{self, RecvTimeoutError};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

mod dry_run;
#[cfg(target_os = "linux")]
mod linux;
#[cfg(windows)]
mod windows;

/// What the OS should do. Values are already validated and in OS units
/// (pixels for movement, 1/120 notch for scroll, HID usages for keys).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum InputCmd {
    MouseMove { dx: i32, dy: i32 },
    MouseButton { button: MouseButton, pressed: bool },
    Scroll { dx: i32, dy: i32 },
    Key { usage: u16, pressed: bool },
    Text(String),
}

impl InputCmd {
    /// Converts an input message. Returns `None` for control messages.
    pub fn from_msg(msg: ClientMsg) -> Option<Self> {
        match msg {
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
            ClientMsg::Key { usage, pressed } => Some(InputCmd::Key { usage, pressed }),
            ClientMsg::Text { text } => Some(InputCmd::Text(text)),
            ClientMsg::Hello { .. } | ClientMsg::Ping { .. } => None,
        }
    }
}

/// Something held down that must be released if its owner goes away.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Held {
    Button(MouseButton),
    Key(u16),
}

/// A way of making the OS believe a mouse and keyboard exist.
pub trait InputBackend: Send {
    /// Shown in the startup banner.
    fn describe(&self) -> String;
    fn mouse_move(&mut self, dx: i32, dy: i32) -> Result<()>;
    fn mouse_button(&mut self, button: MouseButton, pressed: bool) -> Result<()>;
    fn scroll(&mut self, dx: i32, dy: i32) -> Result<()>;
    /// Presses or releases a key (HID usage). Unknown usages are ignored.
    fn key(&mut self, usage: u16, pressed: bool) -> Result<()>;
    /// Types `text`. `held_keys` are the keys currently held down (e.g. a
    /// modifier the user latched), so the backend doesn't press or release
    /// them itself.
    fn text(&mut self, text: &str, held_keys: &HashSet<u16>) -> Result<()>;
    /// Whether held keys need repeating by us. Linux compositors repeat on
    /// their own; Windows doesn't repeat injected keys.
    fn wants_key_repeat(&self) -> bool {
        false
    }
}

/// Creates the backend for this OS, or the logging one if `dry_run`.
pub fn create_backend(dry_run: bool) -> Result<Box<dyn InputBackend>> {
    if dry_run {
        return Ok(Box::new(dry_run::DryRun));
    }
    #[cfg(target_os = "linux")]
    return Ok(Box::new(linux::Uinput::new()?));
    #[cfg(windows)]
    return Ok(Box::new(windows::SendInputBackend));
    #[cfg(not(any(target_os = "linux", windows)))]
    anyhow::bail!("this OS isn't supported yet; run with --dry-run");
}

/// Presses keys for each character of `text` using the US layout. For
/// backends that can only press keys. Returns the characters it couldn't type.
#[cfg(any(target_os = "linux", test))]
pub fn type_with_us_layout(
    text: &str,
    held_keys: &HashSet<u16>,
    mut key: impl FnMut(u16, bool) -> Result<()>,
) -> Result<String> {
    let shift_held = held_keys.iter().any(|&k| keys::is_shift(k));
    let mut skipped = String::new();
    for c in text.chars() {
        if c == '\r' {
            continue; // "\r\n" is one Enter
        }
        let (usage, shift) = match keys::control_char_key(c) {
            Some(u) => (u, false),
            None => match keys::us_layout_key(c) {
                Some(k) => k,
                None => {
                    skipped.push(c);
                    continue;
                }
            },
        };
        let press_shift = shift && !shift_held;
        if press_shift {
            key(keys::usage::LEFT_SHIFT, true)?;
        }
        key(usage, true)?;
        key(usage, false)?;
        if press_shift {
            key(keys::usage::LEFT_SHIFT, false)?;
        }
    }
    Ok(skipped)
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

    pub fn release(&self, held: Held) {
        self.send(match held {
            Held::Button(button) => InputCmd::MouseButton {
                button,
                pressed: false,
            },
            Held::Key(usage) => InputCmd::Key {
                usage,
                pressed: false,
            },
        });
    }
}

/// Owns the input thread. Call [`InputThread::shutdown`] before exiting so
/// held buttons and keys get released. That matters on Windows, where
/// nothing else releases them.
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

/// Typical keyboard repeat timing.
const REPEAT_DELAY: Duration = Duration::from_millis(500);
const REPEAT_INTERVAL: Duration = Duration::from_millis(33);

fn run(backend: &mut dyn InputBackend, rx: mpsc::Receiver<Envelope>) {
    let mut held_buttons: HashSet<MouseButton> = HashSet::new();
    let mut held_keys: HashSet<u16> = HashSet::new();
    // The key being auto-repeated and when it next fires (Windows only).
    let mut repeat: Option<(u16, Instant)> = None;
    let software_repeat = backend.wants_key_repeat();
    // Errors can repeat 100+ times a second (e.g. Windows blocks input while
    // a UAC prompt is open), so only log when the state changes.
    let mut failing = false;

    loop {
        let env = match repeat {
            Some((usage, at)) => match rx.recv_timeout(at.saturating_duration_since(Instant::now())) {
                Ok(env) => env,
                Err(RecvTimeoutError::Timeout) => {
                    let _ = backend.key(usage, true);
                    repeat = Some((usage, at + REPEAT_INTERVAL));
                    continue;
                }
                Err(RecvTimeoutError::Disconnected) => break,
            },
            None => match rx.recv() {
                Ok(env) => env,
                Err(_) => break,
            },
        };
        let cmd = match env {
            Envelope::Cmd(cmd) => cmd,
            Envelope::Shutdown => break,
        };
        let result = match cmd {
            InputCmd::MouseMove { dx, dy } => backend.mouse_move(dx, dy),
            InputCmd::MouseButton { button, pressed } => {
                if pressed {
                    held_buttons.insert(button);
                } else {
                    held_buttons.remove(&button);
                }
                backend.mouse_button(button, pressed)
            }
            InputCmd::Scroll { dx, dy } => backend.scroll(dx, dy),
            InputCmd::Key { usage, pressed } => {
                if pressed {
                    held_keys.insert(usage);
                    if software_repeat && !keys::is_modifier(usage) {
                        repeat = Some((usage, Instant::now() + REPEAT_DELAY));
                    }
                } else {
                    held_keys.remove(&usage);
                    if repeat.is_some_and(|(u, _)| u == usage) {
                        repeat = None;
                    }
                }
                backend.key(usage, pressed)
            }
            InputCmd::Text(text) => backend.text(&text, &held_keys),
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

    for button in held_buttons.drain() {
        log::info!("releasing {button:?} on shutdown");
        let _ = backend.mouse_button(button, false);
    }
    for usage in held_keys.drain() {
        log::info!("releasing key {} on shutdown", keys::name(usage).unwrap_or("?"));
        let _ = backend.key(usage, false);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use remotepad_protocol::keys::usage::*;

    fn typed(text: &str, held: &[u16]) -> (Vec<(u16, bool)>, String) {
        let mut events = Vec::new();
        let held: HashSet<u16> = held.iter().copied().collect();
        let skipped = type_with_us_layout(text, &held, |u, p| {
            events.push((u, p));
            Ok(())
        })
        .unwrap();
        (events, skipped)
    }

    #[test]
    fn types_with_shift_where_needed() {
        let (events, skipped) = typed("aB\n", &[]);
        assert_eq!(
            events,
            [
                (A, true), (A, false),
                (LEFT_SHIFT, true), (A + 1, true), (A + 1, false), (LEFT_SHIFT, false),
                (ENTER, true), (ENTER, false),
            ]
        );
        assert_eq!(skipped, "");
    }

    #[test]
    fn leaves_a_held_shift_alone() {
        let (events, _) = typed("B", &[RIGHT_SHIFT]);
        assert_eq!(events, [(A + 1, true), (A + 1, false)]);
    }

    #[test]
    fn reports_untypeable_characters() {
        let (events, skipped) = typed("é\r\nя", &[]);
        assert_eq!(events, [(ENTER, true), (ENTER, false)]);
        assert_eq!(skipped, "éя");
    }
}
