//! Injecting input into the OS.
//!
//! One thread owns the platform backend and applies [`InputCmd`]s in order.
//! Network tasks send commands through a channel, so they never block on
//! the OS and the backend never needs locking.

use anyhow::Result;
use remotepad_protocol::keys;
use remotepad_protocol::{ClientMsg, GamepadState, MouseButton};
use std::collections::{HashMap, HashSet};
use std::sync::mpsc::{self, RecvTimeoutError};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

mod dry_run;
#[cfg(target_os = "linux")]
mod linux;
#[cfg(windows)]
mod windows;
#[cfg(target_os = "linux")]
mod xkb_typing;

/// What the OS should do. Values are already validated and in OS units
/// (pixels for movement, 1/120 notch for scroll, HID usages for keys).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum InputCmd {
    MouseMove { dx: i32, dy: i32 },
    MouseButton { button: MouseButton, pressed: bool },
    Scroll { dx: i32, dy: i32 },
    Key { usage: u16, pressed: bool },
    Text(String),
    /// New state for `session`'s controller (plugged in on first use).
    Gamepad { session: u64, state: GamepadState },
    /// `session` ended: unplug its controller.
    GamepadRemove { session: u64 },
}

impl InputCmd {
    /// Converts an input message from `session`. Returns `None` for control messages.
    pub fn from_msg(msg: ClientMsg, session: u64) -> Option<Self> {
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
            ClientMsg::Gamepad(state) => Some(InputCmd::Gamepad { session, state }),
            ClientMsg::Hello { .. } | ClientMsg::Ready | ClientMsg::Ping { .. } => None,
        }
    }
}

/// Something held down that must be released if its owner goes away.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Held {
    Button(MouseButton),
    Key(u16),
}

/// A virtual game controller. Dropping it unplugs it.
pub trait VirtualPad {
    fn update(&mut self, state: &GamepadState) -> Result<()>;
    /// Checks for force feedback from games (called every few ms).
    fn poll(&mut self) {}
}

/// Where a controller reports rumble from games: (strong, weak) motor
/// strength 0..255; (0, 0) = stopped.
pub type RumbleSink = Box<dyn Fn(u8, u8) + Send>;

/// Rumble for a session's controller: (session, strong, weak).
pub type RumbleEvents = tokio::sync::mpsc::UnboundedSender<(u64, u8, u8)>;

/// A way of making the OS believe a mouse, keyboard and controllers exist.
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
    /// Plugs in a new virtual Xbox 360 controller. Game rumble goes to [rumble].
    fn create_pad(&mut self, rumble: RumbleSink) -> Result<Box<dyn VirtualPad>>;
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
    return Ok(Box::new(windows::SendInputBackend::default()));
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
    pub fn spawn(mut backend: Box<dyn InputBackend>, rumble: RumbleEvents) -> Self {
        let (tx, rx) = mpsc::channel();
        let join = std::thread::Builder::new()
            .name("input".into())
            .spawn(move || run(backend.as_mut(), rx, rumble))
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
/// A controller that hears nothing for this long goes back to neutral
/// (clients resend their state at least every 100 ms).
const PAD_STALE: Duration = Duration::from_millis(1000);
/// How often controllers are checked for game rumble.
const PAD_POLL: Duration = Duration::from_millis(10);

struct PadEntry {
    pad: Box<dyn VirtualPad>,
    state: GamepadState,
    updated: Instant,
}

fn run(backend: &mut dyn InputBackend, rx: mpsc::Receiver<Envelope>, rumble: RumbleEvents) {
    let mut held_buttons: HashSet<MouseButton> = HashSet::new();
    let mut held_keys: HashSet<u16> = HashSet::new();
    // The key being auto-repeated and when it next fires (Windows only).
    let mut repeat: Option<(u16, Instant)> = None;
    let software_repeat = backend.wants_key_repeat();
    // One controller per session. `None` = creating it failed; don't retry
    // (and re-log) on every packet.
    let mut pads: HashMap<u64, Option<PadEntry>> = HashMap::new();
    // Errors can repeat 100+ times a second (e.g. Windows blocks input while
    // a UAC prompt is open), so only log when the state changes.
    let mut failing = false;

    loop {
        // Wake up for the next key repeat or stale-controller check.
        let pad_deadline = pads
            .values()
            .flatten()
            .filter(|e| !e.state.is_neutral())
            .map(|e| e.updated + PAD_STALE)
            .min();
        let poll_deadline = pads.values().flatten().next().map(|_| Instant::now() + PAD_POLL);
        let deadline = [repeat.map(|(_, at)| at), pad_deadline, poll_deadline].into_iter().flatten().min();
        let env = match deadline {
            Some(at) => match rx.recv_timeout(at.saturating_duration_since(Instant::now())) {
                Ok(env) => Some(env),
                Err(RecvTimeoutError::Timeout) => None,
                Err(RecvTimeoutError::Disconnected) => break,
            },
            None => match rx.recv() {
                Ok(env) => Some(env),
                Err(_) => break,
            },
        };

        let now = Instant::now();
        if let Some((usage, at)) = repeat
            && now >= at
        {
            let _ = backend.key(usage, true);
            repeat = Some((usage, at + REPEAT_INTERVAL));
        }
        for (session, entry) in pads.iter_mut() {
            if let Some(e) = entry {
                e.pad.poll();
            }
            if let Some(e) = entry
                && !e.state.is_neutral()
                && now >= e.updated + PAD_STALE
            {
                log::info!("session {session:016x}: controller went quiet, centering it");
                e.state = GamepadState::NEUTRAL;
                let _ = e.pad.update(&e.state);
            }
        }

        let cmd = match env {
            None => continue,
            Some(Envelope::Cmd(cmd)) => cmd,
            Some(Envelope::Shutdown) => break,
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
            InputCmd::Gamepad { session, state } => {
                let sink: RumbleSink = {
                    let rumble = rumble.clone();
                    Box::new(move |strong, weak| {
                        let _ = rumble.send((session, strong, weak));
                    })
                };
                let entry = pads.entry(session).or_insert_with(|| match backend.create_pad(sink) {
                    Ok(pad) => {
                        log::info!("session {session:016x}: controller plugged in");
                        Some(PadEntry {
                            pad,
                            state: GamepadState::NEUTRAL,
                            updated: now,
                        })
                    }
                    Err(e) => {
                        log::warn!("couldn't create a virtual controller: {e:#}");
                        None
                    }
                });
                match entry {
                    Some(e) => {
                        e.updated = now;
                        if e.state != state {
                            e.state = state;
                            e.pad.update(&state)
                        } else {
                            Ok(()) // keepalive
                        }
                    }
                    None => Ok(()),
                }
            }
            InputCmd::GamepadRemove { session } => {
                if let Some(Some(_)) = pads.remove(&session) {
                    log::info!("session {session:016x}: controller unplugged");
                }
                Ok(())
            }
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
    // Dropping the controllers unplugs them.
    drop(pads);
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
