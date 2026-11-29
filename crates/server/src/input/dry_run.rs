use super::InputBackend;
use anyhow::Result;
use remotepad_protocol::MouseButton;

/// Logs input instead of injecting it. For testing without touching the real mouse.
pub struct DryRun;

impl InputBackend for DryRun {
    fn describe(&self) -> String {
        "dry run (input is logged, not injected)".into()
    }

    fn mouse_move(&mut self, dx: i32, dy: i32) -> Result<()> {
        log::info!("[dry-run] move {dx:+} {dy:+}");
        Ok(())
    }

    fn mouse_button(&mut self, button: MouseButton, pressed: bool) -> Result<()> {
        let action = if pressed { "down" } else { "up" };
        log::info!("[dry-run] button {button:?} {action}");
        Ok(())
    }

    fn scroll(&mut self, dx: i32, dy: i32) -> Result<()> {
        log::info!("[dry-run] scroll {dx:+} {dy:+}");
        Ok(())
    }
}
