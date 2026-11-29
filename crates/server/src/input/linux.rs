//! Linux backend: a virtual mouse and keyboard created through `/dev/uinput`.
//!
//! uinput works below the display server, so this works the same on X11 and
//! Wayland, and in games that read raw input.

use super::{InputBackend, type_with_us_layout};
use anyhow::{Context, Result};
use evdev::uinput::VirtualDevice;
use evdev::{
    AttributeSet, BusType, InputEvent, InputId, KeyCode, KeyEvent, RelativeAxisCode,
    RelativeAxisEvent,
};
use remotepad_protocol::{MouseButton, SCROLL_UNITS_PER_NOTCH};
use std::collections::HashSet;
use std::io::ErrorKind;

const MOUSE_NAME: &str = "RemotePad Mouse";
const KEYBOARD_NAME: &str = "RemotePad Keyboard";
const NOTCH: i32 = SCROLL_UNITS_PER_NOTCH as i32;

/// HID usage (protocol) → Linux key code. Same mapping as the kernel's HID driver.
const HID_TO_EVDEV: &[(u16, KeyCode)] = &[
    (0x04, KeyCode::KEY_A), (0x05, KeyCode::KEY_B), (0x06, KeyCode::KEY_C),
    (0x07, KeyCode::KEY_D), (0x08, KeyCode::KEY_E), (0x09, KeyCode::KEY_F),
    (0x0A, KeyCode::KEY_G), (0x0B, KeyCode::KEY_H), (0x0C, KeyCode::KEY_I),
    (0x0D, KeyCode::KEY_J), (0x0E, KeyCode::KEY_K), (0x0F, KeyCode::KEY_L),
    (0x10, KeyCode::KEY_M), (0x11, KeyCode::KEY_N), (0x12, KeyCode::KEY_O),
    (0x13, KeyCode::KEY_P), (0x14, KeyCode::KEY_Q), (0x15, KeyCode::KEY_R),
    (0x16, KeyCode::KEY_S), (0x17, KeyCode::KEY_T), (0x18, KeyCode::KEY_U),
    (0x19, KeyCode::KEY_V), (0x1A, KeyCode::KEY_W), (0x1B, KeyCode::KEY_X),
    (0x1C, KeyCode::KEY_Y), (0x1D, KeyCode::KEY_Z),
    (0x1E, KeyCode::KEY_1), (0x1F, KeyCode::KEY_2), (0x20, KeyCode::KEY_3),
    (0x21, KeyCode::KEY_4), (0x22, KeyCode::KEY_5), (0x23, KeyCode::KEY_6),
    (0x24, KeyCode::KEY_7), (0x25, KeyCode::KEY_8), (0x26, KeyCode::KEY_9),
    (0x27, KeyCode::KEY_0),
    (0x28, KeyCode::KEY_ENTER), (0x29, KeyCode::KEY_ESC), (0x2A, KeyCode::KEY_BACKSPACE),
    (0x2B, KeyCode::KEY_TAB), (0x2C, KeyCode::KEY_SPACE), (0x2D, KeyCode::KEY_MINUS),
    (0x2E, KeyCode::KEY_EQUAL), (0x2F, KeyCode::KEY_LEFTBRACE), (0x30, KeyCode::KEY_RIGHTBRACE),
    (0x31, KeyCode::KEY_BACKSLASH), (0x33, KeyCode::KEY_SEMICOLON),
    (0x34, KeyCode::KEY_APOSTROPHE), (0x35, KeyCode::KEY_GRAVE), (0x36, KeyCode::KEY_COMMA),
    (0x37, KeyCode::KEY_DOT), (0x38, KeyCode::KEY_SLASH), (0x39, KeyCode::KEY_CAPSLOCK),
    (0x3A, KeyCode::KEY_F1), (0x3B, KeyCode::KEY_F2), (0x3C, KeyCode::KEY_F3),
    (0x3D, KeyCode::KEY_F4), (0x3E, KeyCode::KEY_F5), (0x3F, KeyCode::KEY_F6),
    (0x40, KeyCode::KEY_F7), (0x41, KeyCode::KEY_F8), (0x42, KeyCode::KEY_F9),
    (0x43, KeyCode::KEY_F10), (0x44, KeyCode::KEY_F11), (0x45, KeyCode::KEY_F12),
    (0x46, KeyCode::KEY_SYSRQ), (0x47, KeyCode::KEY_SCROLLLOCK), (0x48, KeyCode::KEY_PAUSE),
    (0x49, KeyCode::KEY_INSERT), (0x4A, KeyCode::KEY_HOME), (0x4B, KeyCode::KEY_PAGEUP),
    (0x4C, KeyCode::KEY_DELETE), (0x4D, KeyCode::KEY_END), (0x4E, KeyCode::KEY_PAGEDOWN),
    (0x4F, KeyCode::KEY_RIGHT), (0x50, KeyCode::KEY_LEFT), (0x51, KeyCode::KEY_DOWN),
    (0x52, KeyCode::KEY_UP),
    (0x53, KeyCode::KEY_NUMLOCK), (0x54, KeyCode::KEY_KPSLASH), (0x55, KeyCode::KEY_KPASTERISK),
    (0x56, KeyCode::KEY_KPMINUS), (0x57, KeyCode::KEY_KPPLUS), (0x58, KeyCode::KEY_KPENTER),
    (0x59, KeyCode::KEY_KP1), (0x5A, KeyCode::KEY_KP2), (0x5B, KeyCode::KEY_KP3),
    (0x5C, KeyCode::KEY_KP4), (0x5D, KeyCode::KEY_KP5), (0x5E, KeyCode::KEY_KP6),
    (0x5F, KeyCode::KEY_KP7), (0x60, KeyCode::KEY_KP8), (0x61, KeyCode::KEY_KP9),
    (0x62, KeyCode::KEY_KP0), (0x63, KeyCode::KEY_KPDOT), (0x64, KeyCode::KEY_102ND),
    (0x65, KeyCode::KEY_COMPOSE),
    (0x68, KeyCode::KEY_F13), (0x69, KeyCode::KEY_F14), (0x6A, KeyCode::KEY_F15),
    (0x6B, KeyCode::KEY_F16), (0x6C, KeyCode::KEY_F17), (0x6D, KeyCode::KEY_F18),
    (0x6E, KeyCode::KEY_F19), (0x6F, KeyCode::KEY_F20), (0x70, KeyCode::KEY_F21),
    (0x71, KeyCode::KEY_F22), (0x72, KeyCode::KEY_F23), (0x73, KeyCode::KEY_F24),
    (0x7F, KeyCode::KEY_MUTE), (0x80, KeyCode::KEY_VOLUMEUP), (0x81, KeyCode::KEY_VOLUMEDOWN),
    (0xE0, KeyCode::KEY_LEFTCTRL), (0xE1, KeyCode::KEY_LEFTSHIFT), (0xE2, KeyCode::KEY_LEFTALT),
    (0xE3, KeyCode::KEY_LEFTMETA), (0xE4, KeyCode::KEY_RIGHTCTRL),
    (0xE5, KeyCode::KEY_RIGHTSHIFT), (0xE6, KeyCode::KEY_RIGHTALT),
    (0xE7, KeyCode::KEY_RIGHTMETA),
];

fn evdev_key(usage: u16) -> Option<KeyCode> {
    HID_TO_EVDEV.iter().find(|(u, _)| *u == usage).map(|(_, k)| *k)
}

pub struct Uinput {
    mouse: VirtualDevice,
    keyboard: VirtualDevice,
    /// Hi-res scroll units not yet turned into a whole notch. Apps that only
    /// understand classic `REL_WHEEL` get a notch each time this passes ±120.
    wheel_rest: i32,
    hwheel_rest: i32,
}

fn open_uinput() -> Result<evdev::uinput::VirtualDeviceBuilder<'static>> {
    VirtualDevice::builder().map_err(|e| {
        if e.kind() == ErrorKind::PermissionDenied {
            anyhow::anyhow!(
                "no permission to open /dev/uinput. See README.md (\"Linux setup\") \
                 or run with --dry-run"
            )
        } else {
            anyhow::Error::new(e).context("couldn't open /dev/uinput")
        }
    })
}

impl Uinput {
    pub fn new() -> Result<Self> {
        let buttons: AttributeSet<KeyCode> = [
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
        let mouse = open_uinput()?
            .name(MOUSE_NAME)
            .input_id(InputId::new(BusType::BUS_VIRTUAL, 0, 0, 1))
            .with_keys(&buttons)?
            .with_relative_axes(&axes)?
            .build()
            .context("couldn't create the virtual mouse")?;

        // A separate device, so the desktop sees an ordinary keyboard rather
        // than a mouse with keys.
        let keys: AttributeSet<KeyCode> = HID_TO_EVDEV.iter().map(|(_, k)| *k).collect();
        let keyboard = open_uinput()?
            .name(KEYBOARD_NAME)
            .input_id(InputId::new(BusType::BUS_VIRTUAL, 0, 0, 1))
            .with_keys(&keys)?
            .build()
            .context("couldn't create the virtual keyboard")?;

        Ok(Uinput {
            mouse,
            keyboard,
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

impl InputBackend for Uinput {
    fn describe(&self) -> String {
        format!("Linux uinput (virtual \"{MOUSE_NAME}\" and \"{KEYBOARD_NAME}\")")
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
            self.mouse.emit(&events)?;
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
        self.mouse.emit(&[*KeyEvent::new(code, pressed as i32)])?;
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
            self.mouse.emit(&events)?;
        }
        Ok(())
    }

    fn key(&mut self, usage: u16, pressed: bool) -> Result<()> {
        match evdev_key(usage) {
            Some(code) => self.keyboard.emit(&[*KeyEvent::new(code, pressed as i32)])?,
            None => log::debug!("no Linux key for HID usage 0x{usage:02x}"),
        }
        Ok(())
    }

    fn text(&mut self, text: &str, held_keys: &HashSet<u16>) -> Result<()> {
        let keyboard = &mut self.keyboard;
        let skipped = type_with_us_layout(text, held_keys, |usage, pressed| {
            if let Some(code) = evdev_key(usage) {
                keyboard.emit(&[*KeyEvent::new(code, pressed as i32)])?;
            }
            Ok(())
        })?;
        if !skipped.is_empty() {
            log::warn!("can't type {skipped:?}: Linux typing only knows the US layout so far");
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use remotepad_protocol::keys::KEYS;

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

    #[test]
    fn every_named_key_has_a_linux_key() {
        for (usage, name) in KEYS {
            assert!(evdev_key(*usage).is_some(), "{name} (0x{usage:02x})");
        }
    }
}
