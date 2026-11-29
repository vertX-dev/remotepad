use super::InputBackend;
use anyhow::Result;
use remotepad_protocol::{MouseButton, keys};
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

    fn text(&mut self, text: &str, held_keys: &HashSet<u16>) -> Result<()> {
        let mut held: Vec<_> = held_keys.iter().filter_map(|&k| keys::name(k)).collect();
        held.sort();
        log::info!("[dry-run] text {text:?} (held: {held:?})");
        Ok(())
    }
}
