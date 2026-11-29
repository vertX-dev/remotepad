//! Linux backend: a virtual mouse, keyboard and Xbox 360 controllers created
//! through `/dev/uinput`.
//!
//! uinput works below the display server, so this works the same on X11 and
//! Wayland, and in games that read raw input.

use super::{InputBackend, RumbleSink, VirtualPad, type_with_us_layout};
use anyhow::{Context, Result};
use evdev::uinput::VirtualDevice;
use evdev::{
    AbsInfo, AbsoluteAxisCode, AbsoluteAxisEvent, AttributeSet, BusType, EventSummary, FFEffectCode,
    FFEffectKind, InputEvent, InputId, KeyCode, KeyEvent, RelativeAxisCode, RelativeAxisEvent,
    UInputCode, UinputAbsSetup,
};
use std::collections::HashMap;
use std::os::fd::AsRawFd;
use std::time::{Duration, Instant};
use remotepad_protocol::{GamepadState, MouseButton, SCROLL_UNITS_PER_NOTCH, pad};
use std::collections::HashSet;
use std::io::ErrorKind;

const MOUSE_NAME: &str = "RemotePad Mouse";
const KEYBOARD_NAME: &str = "RemotePad Keyboard";
const NOTCH: i32 = SCROLL_UNITS_PER_NOTCH as i32;

// The controller copies how the kernel's xpad driver presents a wired Xbox
// 360 pad (name, USB IDs, codes, ranges), because games, Steam and SDL's
// controller database recognise exactly that.
const PAD_NAME: &str = "Microsoft X-Box 360 pad";
const PAD_VENDOR: u16 = 0x045e;
const PAD_PRODUCT: u16 = 0x028e;
const PAD_VERSION: u16 = 0x0110;

const PAD_BUTTONS: [(u16, KeyCode); 11] = [
    (pad::A, KeyCode::BTN_SOUTH),
    (pad::B, KeyCode::BTN_EAST),
    // xpad reports X as BTN_X and Y as BTN_Y, whose codes are BTN_NORTH and
    // BTN_WEST. Controller databases expect that, so keep it.
    (pad::X, KeyCode::BTN_NORTH),
    (pad::Y, KeyCode::BTN_WEST),
    (pad::LB, KeyCode::BTN_TL),
    (pad::RB, KeyCode::BTN_TR),
    (pad::BACK, KeyCode::BTN_SELECT),
    (pad::START, KeyCode::BTN_START),
    (pad::GUIDE, KeyCode::BTN_MODE),
    (pad::LEFT_STICK, KeyCode::BTN_THUMBL),
    (pad::RIGHT_STICK, KeyCode::BTN_THUMBR),
];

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
    /// Types with the desktop's layouts; looked up on first use (`None` inside: not KDE).
    typer: Option<Option<super::xkb_typing::Typer>>,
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
            typer: None,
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

    fn create_pad(&mut self, rumble: RumbleSink) -> Result<Box<dyn VirtualPad>> {
        let buttons: AttributeSet<KeyCode> = PAD_BUTTONS.iter().map(|(_, k)| *k).collect();
        let ff: AttributeSet<FFEffectCode> = [FFEffectCode::FF_RUMBLE].into_iter().collect();
        let axis = |code, min, max, fuzz, flat| {
            UinputAbsSetup::new(code, AbsInfo::new(0, min, max, fuzz, flat, 0))
        };
        let dev = open_uinput()?
            .name(PAD_NAME)
            .input_id(InputId::new(BusType::BUS_USB, PAD_VENDOR, PAD_PRODUCT, PAD_VERSION))
            .with_keys(&buttons)?
            .with_absolute_axis(&axis(AbsoluteAxisCode::ABS_X, -32768, 32767, 16, 128))?
            .with_absolute_axis(&axis(AbsoluteAxisCode::ABS_Y, -32768, 32767, 16, 128))?
            .with_absolute_axis(&axis(AbsoluteAxisCode::ABS_RX, -32768, 32767, 16, 128))?
            .with_absolute_axis(&axis(AbsoluteAxisCode::ABS_RY, -32768, 32767, 16, 128))?
            .with_absolute_axis(&axis(AbsoluteAxisCode::ABS_Z, 0, 255, 0, 0))?
            .with_absolute_axis(&axis(AbsoluteAxisCode::ABS_RZ, 0, 255, 0, 0))?
            .with_absolute_axis(&axis(AbsoluteAxisCode::ABS_HAT0X, -1, 1, 0, 0))?
            .with_absolute_axis(&axis(AbsoluteAxisCode::ABS_HAT0Y, -1, 1, 0, 0))?
            .with_ff(&ff)?
            .with_ff_effects_max(MAX_EFFECTS as u32)
            .build()
            .context("couldn't create the virtual controller")?;
        // Polled for force feedback; never block the input thread on it.
        unsafe {
            let fd = dev.as_raw_fd();
            let flags = libc::fcntl(fd, libc::F_GETFL);
            libc::fcntl(fd, libc::F_SETFL, flags | libc::O_NONBLOCK);
        }
        Ok(Box::new(UinputPad {
            dev,
            last: GamepadState::NEUTRAL,
            rumble,
            effects: HashMap::new(),
            playing: HashMap::new(),
            sent: (0, 0),
        }))
    }

    fn text(&mut self, text: &str, held_keys: &HashSet<u16>) -> Result<()> {
        let keyboard = &mut self.keyboard;
        if let Some(typer) = self
            .typer
            .get_or_insert_with(|| super::xkb_typing::Typer::new(HID_TO_EVDEV.iter().map(|(_, k)| k.code()).collect())) {
            let shift = super::xkb_typing::shift_in(held_keys);
            match typer.type_text(text, shift, &mut |code, pressed| {
                keyboard.emit(&[*KeyEvent::new(KeyCode(code), pressed as i32)])?;
                Ok(())
            }) {
                Ok(skipped) => {
                    if !skipped.is_empty() {
                        log::warn!("can't type {skipped:?}: none of the desktop's keyboard layouts has it");
                    }
                    return Ok(());
                }
                Err(e) => log::warn!("{e:#}; typing with the US layout instead"),
            }
        }
        let skipped = type_with_us_layout(text, held_keys, |usage, pressed| {
            if let Some(code) = evdev_key(usage) {
                keyboard.emit(&[*KeyEvent::new(code, pressed as i32)])?;
            }
            Ok(())
        })?;
        if !skipped.is_empty() {
            log::warn!("can't type {skipped:?} with the US layout");
        }
        Ok(())
    }
}

/// Force-feedback effects a game may upload at once.
const MAX_EFFECTS: i16 = 16;

struct UinputPad {
    dev: VirtualDevice,
    last: GamepadState,
    rumble: RumbleSink,
    /// Uploaded rumble effects: id → (strong, weak, length).
    effects: HashMap<i16, (u8, u8, Duration)>,
    /// Effects playing now, and when they end (None = until stopped).
    playing: HashMap<i16, Option<Instant>>,
    /// Last strength reported, to only report changes.
    sent: (u8, u8),
}

/// Axis values as Linux reports them: sticks have +y = down (the protocol
/// uses +y = up), and the D-pad is a hat with -1/0/+1 per axis.
fn pad_axes(s: &GamepadState) -> [(AbsoluteAxisCode, i32); 8] {
    let hat = |neg, pos| s.pressed(pos) as i32 - s.pressed(neg) as i32;
    [
        (AbsoluteAxisCode::ABS_X, s.lx.into()),
        (AbsoluteAxisCode::ABS_Y, s.ly.saturating_neg().into()),
        (AbsoluteAxisCode::ABS_RX, s.rx.into()),
        (AbsoluteAxisCode::ABS_RY, s.ry.saturating_neg().into()),
        (AbsoluteAxisCode::ABS_Z, s.lt.into()),
        (AbsoluteAxisCode::ABS_RZ, s.rt.into()),
        (AbsoluteAxisCode::ABS_HAT0X, hat(pad::DPAD_LEFT, pad::DPAD_RIGHT)),
        (AbsoluteAxisCode::ABS_HAT0Y, hat(pad::DPAD_UP, pad::DPAD_DOWN)),
    ]
}

impl VirtualPad for UinputPad {
    fn update(&mut self, s: &GamepadState) -> Result<()> {
        // Send only what changed, in one batch.
        let mut events = Vec::new();
        for (bit, code) in PAD_BUTTONS {
            if s.pressed(bit) != self.last.pressed(bit) {
                events.push(*KeyEvent::new(code, s.pressed(bit) as i32));
            }
        }
        for ((code, new), (_, old)) in pad_axes(s).into_iter().zip(pad_axes(&self.last)) {
            if new != old {
                events.push(*AbsoluteAxisEvent::new(code, new));
            }
        }
        self.last = *s;
        if !events.is_empty() {
            self.dev.emit(&events)?;
        }
        Ok(())
    }

    /// Handles games uploading, playing and stopping rumble effects, and
    /// reports the combined strength when it changes.
    fn poll(&mut self) {
        let events: Vec<InputEvent> = match self.dev.fetch_events() {
            Ok(events) => events.collect(),
            Err(e) if e.kind() == ErrorKind::WouldBlock => Vec::new(),
            Err(e) => {
                log::debug!("controller events: {e}");
                Vec::new()
            }
        };
        let now = Instant::now();
        for event in events {
            match event.destructure() {
                EventSummary::UInput(ev, UInputCode::UI_FF_UPLOAD, _) => {
                    let Ok(mut upload) = self.dev.process_ff_upload(ev) else { continue };
                    let mut id = upload.effect_id();
                    if id < 0 {
                        // A new effect: give it the lowest free slot.
                        id = (0..MAX_EFFECTS).find(|i| !self.effects.contains_key(i)).unwrap_or(0);
                        upload.set_effect_id(id);
                    }
                    let effect = upload.effect();
                    let (strong, weak) = match effect.kind {
                        FFEffectKind::Rumble { strong_magnitude, weak_magnitude } => {
                            ((strong_magnitude >> 8) as u8, (weak_magnitude >> 8) as u8)
                        }
                        _ => (0, 0), // other effect types: accept, but they don't rumble
                    };
                    self.effects.insert(id, (strong, weak, Duration::from_millis(effect.replay.length.into())));
                    upload.set_retval(0);
                }
                EventSummary::UInput(ev, UInputCode::UI_FF_ERASE, _) => {
                    let Ok(mut erase) = self.dev.process_ff_erase(ev) else { continue };
                    let id = erase.effect_id() as i16;
                    self.effects.remove(&id);
                    self.playing.remove(&id);
                    erase.set_retval(0);
                }
                EventSummary::ForceFeedback(_, code, value) if (code.0 as i16) < MAX_EFFECTS => {
                    let id = code.0 as i16;
                    if value > 0 {
                        let length = self.effects.get(&id).map(|e| e.2).unwrap_or_default();
                        self.playing.insert(id, (!length.is_zero()).then(|| now + length));
                    } else {
                        self.playing.remove(&id);
                    }
                }
                _ => {}
            }
        }
        self.playing.retain(|_, until| until.is_none_or(|u| now < u));
        let strength = self
            .playing
            .keys()
            .filter_map(|id| self.effects.get(id))
            .fold((0u8, 0u8), |(s, w), e| (s.max(e.0), w.max(e.1)));
        if strength != self.sent {
            self.sent = strength;
            (self.rumble)(strength.0, strength.1);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use remotepad_protocol::keys::KEYS;

    #[test]
    fn pad_axes_follow_linux_conventions() {
        let s = GamepadState {
            buttons: pad::DPAD_UP | pad::DPAD_RIGHT,
            ly: i16::MIN,
            ry: 100,
            ..GamepadState::NEUTRAL
        };
        let axes: std::collections::HashMap<_, _> = pad_axes(&s).into_iter().collect();
        assert_eq!(axes[&AbsoluteAxisCode::ABS_Y], 32767); // full down: protocol -y, Linux +y
        assert_eq!(axes[&AbsoluteAxisCode::ABS_RY], -100);
        assert_eq!(axes[&AbsoluteAxisCode::ABS_HAT0X], 1);
        assert_eq!(axes[&AbsoluteAxisCode::ABS_HAT0Y], -1);
        assert!(pad_axes(&GamepadState::NEUTRAL).iter().all(|(_, v)| *v == 0));
    }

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
