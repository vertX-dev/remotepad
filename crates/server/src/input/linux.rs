//! Linux backend: a virtual mouse created through `/dev/uinput`.
//!
//! uinput works below the display server, so this works the same on X11 and
//! Wayland, and in games that read raw input.

use super::InputBackend;
use anyhow::{Context, Result};
use evdev::uinput::VirtualDevice;
use evdev::{
    AttributeSet, BusType, InputEvent, InputId, KeyCode, KeyEvent, RelativeAxisCode,
    RelativeAxisEvent,
};
use remotepad_protocol::{MouseButton, SCROLL_UNITS_PER_NOTCH};
use std::io::ErrorKind;

const DEVICE_NAME: &str = "RemotePad Mouse";
const NOTCH: i32 = SCROLL_UNITS_PER_NOTCH as i32;

pub struct UinputMouse {
    dev: VirtualDevice,
    /// Hi-res scroll units not yet turned into a whole notch. Apps that only
    /// understand classic `REL_WHEEL` get a notch each time this passes ±120.
    wheel_rest: i32,
    hwheel_rest: i32,
}

impl UinputMouse {
    pub fn new() -> Result<Self> {
        let keys: AttributeSet<KeyCode> = [
            KeyCode::BTN_LEFT,
            KeyCode::BTN_RIGHT,
            KeyCode::BTN_MIDDLE,
            KeyCode::BTN_SIDE,
            KeyCode::BTN_EXTRA,
        ]
        .into_iter()
        .collect();
        let axes: AttributeSet<RelativeAxisCode> = [
            RelativeAxisCode::REL_X,
            RelativeAxisCode::REL_Y,
            RelativeAxisCode::REL_WHEEL,
            RelativeAxisCode::REL_HWHEEL,
            RelativeAxisCode::REL_WHEEL_HI_RES,
            RelativeAxisCode::REL_HWHEEL_HI_RES,
        ]
        .into_iter()
        .collect();

        let dev = VirtualDevice::builder()
            .map_err(|e| {
                if e.kind() == ErrorKind::PermissionDenied {
                    anyhow::anyhow!(
                        "no permission to open /dev/uinput. See README.md (\"Linux setup\") \
                         or run with --dry-run"
                    )
                } else {
                    anyhow::Error::new(e).context("couldn't open /dev/uinput")
                }
            })?
            .name(DEVICE_NAME)
            .input_id(InputId::new(BusType::BUS_VIRTUAL, 0, 0, 1))
            .with_keys(&keys)?
            .with_relative_axes(&axes)?
            .build()
            .context("couldn't create the virtual mouse")?;

        Ok(UinputMouse {
            dev,
            wheel_rest: 0,
            hwheel_rest: 0,
        })
    }
}

fn rel(code: RelativeAxisCode, value: i32) -> InputEvent {
    *RelativeAxisEvent::new(code, value)
}

/// Adds `delta` to `rest` and returns how many whole notches that completes.
fn take_notches(rest: &mut i32, delta: i32) -> i32 {
    *rest += delta;
    let notches = *rest / NOTCH; // rounds toward zero, so it's symmetric
    *rest -= notches * NOTCH;
    notches
}

impl InputBackend for UinputMouse {
    fn describe(&self) -> String {
        format!("Linux uinput (virtual device \"{DEVICE_NAME}\")")
    }

    fn mouse_move(&mut self, dx: i32, dy: i32) -> Result<()> {
        let mut events = Vec::with_capacity(2);
        if dx != 0 {
            events.push(rel(RelativeAxisCode::REL_X, dx));
        }
        if dy != 0 {
            events.push(rel(RelativeAxisCode::REL_Y, dy));
        }
        if !events.is_empty() {
            self.dev.emit(&events)?;
        }
        Ok(())
    }

    fn mouse_button(&mut self, button: MouseButton, pressed: bool) -> Result<()> {
        let code = match button {
            MouseButton::Left => KeyCode::BTN_LEFT,
            MouseButton::Right => KeyCode::BTN_RIGHT,
            MouseButton::Middle => KeyCode::BTN_MIDDLE,
            MouseButton::Back => KeyCode::BTN_SIDE,
            MouseButton::Forward => KeyCode::BTN_EXTRA,
        };
        self.dev.emit(&[*KeyEvent::new(code, pressed as i32)])?;
        Ok(())
    }

    fn scroll(&mut self, dx: i32, dy: i32) -> Result<()> {
        let mut events = Vec::with_capacity(4);
        if dy != 0 {
            events.push(rel(RelativeAxisCode::REL_WHEEL_HI_RES, dy));
            let notches = take_notches(&mut self.wheel_rest, dy);
            if notches != 0 {
                events.push(rel(RelativeAxisCode::REL_WHEEL, notches));
            }
        }
        if dx != 0 {
            events.push(rel(RelativeAxisCode::REL_HWHEEL_HI_RES, dx));
            let notches = take_notches(&mut self.hwheel_rest, dx);
            if notches != 0 {
                events.push(rel(RelativeAxisCode::REL_HWHEEL, notches));
            }
        }
        if !events.is_empty() {
            self.dev.emit(&events)?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::take_notches;

    #[test]
    fn partial_scrolls_add_up_to_notches() {
        let mut rest = 0;
        assert_eq!(take_notches(&mut rest, 30), 0);
        assert_eq!(take_notches(&mut rest, 30), 0);
        assert_eq!(take_notches(&mut rest, 30), 0);
        assert_eq!(take_notches(&mut rest, 30), 1);
        assert_eq!(rest, 0);
        assert_eq!(take_notches(&mut rest, -250), -2);
        assert_eq!(rest, -10);
        assert_eq!(take_notches(&mut rest, 130), 1);
        assert_eq!(rest, 0);
    }
}
