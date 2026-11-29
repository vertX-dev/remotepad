use super::{InputBackend, VirtualPad};
use anyhow::Result;
use remotepad_protocol::{GamepadState, MouseButton, keys, pad};
use std::collections::HashSet;

/// Logs input instead of injecting it. For testing without touching the real mouse.
pub struct DryRun;

fn up_down(pressed: bool) -> &'static str {
    if pressed { "down" } else { "up" }
}

impl InputBackend for DryRun {
    fn describe(&self) -> String {
        "dry run (input is logged, not injected)".into()
    }

    fn mouse_move(&mut self, dx: i32, dy: i32) -> Result<()> {
        log::info!("[dry-run] move {dx:+} {dy:+}");
        Ok(())
    }

    fn mouse_button(&mut self, button: MouseButton, pressed: bool) -> Result<()> {
        log::info!("[dry-run] button {button:?} {}", up_down(pressed));
        Ok(())
    }

    fn scroll(&mut self, dx: i32, dy: i32) -> Result<()> {
        log::info!("[dry-run] scroll {dx:+} {dy:+}");
        Ok(())
    }

    fn key(&mut self, usage: u16, pressed: bool) -> Result<()> {
        let name = keys::name(usage).unwrap_or("?");
        log::info!("[dry-run] key {name} (0x{usage:02x}) {}", up_down(pressed));
        Ok(())
    }

    fn create_pad(&mut self, _rumble: super::RumbleSink) -> Result<Box<dyn VirtualPad>> {
        log::info!("[dry-run] controller plugged in");
        Ok(Box::new(DryRunPad))
    }

    fn text(&mut self, text: &str, held_keys: &HashSet<u16>) -> Result<()> {
        let mut held: Vec<_> = held_keys.iter().filter_map(|&k| keys::name(k)).collect();
        held.sort();
        log::info!("[dry-run] text {text:?} (held: {held:?})");
        Ok(())
    }
}

struct DryRunPad;

const PAD_BUTTONS: [(u16, &str); 15] = [
    (pad::A, "A"), (pad::B, "B"), (pad::X, "X"), (pad::Y, "Y"),
    (pad::LB, "LB"), (pad::RB, "RB"), (pad::BACK, "Back"), (pad::START, "Start"),
    (pad::GUIDE, "Guide"), (pad::LEFT_STICK, "L3"), (pad::RIGHT_STICK, "R3"),
    (pad::DPAD_UP, "Up"), (pad::DPAD_DOWN, "Down"), (pad::DPAD_LEFT, "Left"),
    (pad::DPAD_RIGHT, "Right"),
];

impl VirtualPad for DryRunPad {
    fn update(&mut self, s: &GamepadState) -> Result<()> {
        let buttons: Vec<_> = PAD_BUTTONS.iter().filter(|(b, _)| s.pressed(*b)).map(|(_, n)| *n).collect();
        log::info!(
            "[dry-run] pad [{}] L({}, {}) R({}, {}) LT {} RT {}",
            buttons.join(" "), s.lx, s.ly, s.rx, s.ry, s.lt, s.rt
        );
        Ok(())
    }
}

impl Drop for DryRunPad {
    fn drop(&mut self) {
        log::info!("[dry-run] controller unplugged");
    }
}
