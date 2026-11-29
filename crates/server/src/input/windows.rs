//! Windows backend: `SendInput` mouse and keyboard events, and virtual Xbox
//! 360 controllers through the ViGEmBus driver.
//!
//! Windows refuses injected input aimed at windows running as administrator
//! (UIPI) unless this server also runs as administrator. In that case
//! `SendInput` reports 0 events sent and we return an error.

use super::{InputBackend, VirtualPad};
use anyhow::{Result, anyhow, bail};
use remotepad_protocol::{GamepadState, MouseButton};
use remotepad_protocol::keys::{self, usage};
use std::collections::HashSet;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::{
    GetKeyboardLayout, HKL, INPUT, INPUT_0, INPUT_KEYBOARD, INPUT_MOUSE, KEYBDINPUT,
    KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP, KEYEVENTF_SCANCODE, KEYEVENTF_UNICODE,
    MAPVK_VK_TO_VSC_EX, MOUSE_EVENT_FLAGS, MOUSEEVENTF_HWHEEL, MOUSEEVENTF_LEFTDOWN,
    MOUSEEVENTF_LEFTUP, MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP, MOUSEEVENTF_MOVE,
    MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP, MOUSEEVENTF_WHEEL, MOUSEEVENTF_XDOWN,
    MOUSEEVENTF_XUP, MOUSEINPUT, MapVirtualKeyExW, SendInput, VK_NUMLOCK, VK_PAUSE,
    VK_VOLUME_DOWN, VK_VOLUME_MUTE, VK_VOLUME_UP, VkKeyScanExW,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId};

// From WinUser.h; not part of the KeyboardAndMouse module.
const XBUTTON1: u32 = 0x0001;
const XBUTTON2: u32 = 0x0002;

#[derive(Default)]
pub struct SendInputBackend {
    /// Connection to the ViGEmBus driver, opened when the first controller is needed.
    vigem: Option<vigem_client::Client>,
}

const VIGEM_HELP: &str = "install the ViGEmBus driver to use the controller: \
                          https://github.com/nefarius/ViGEmBus/releases";

struct VigemPad {
    // Unplugs itself when dropped.
    target: vigem_client::Xbox360Wired<vigem_client::Client>,
}

impl VirtualPad for VigemPad {
    fn update(&mut self, s: &GamepadState) -> Result<()> {
        // The protocol's button bits and stick conventions are XInput's.
        let gamepad = vigem_client::XGamepad {
            buttons: vigem_client::XButtons::from(s.buttons),
            left_trigger: s.lt,
            right_trigger: s.rt,
            thumb_lx: s.lx,
            thumb_ly: s.ly,
            thumb_rx: s.rx,
            thumb_ry: s.ry,
        };
        self.target
            .update(&gamepad)
            .map_err(|e| anyhow!("ViGEm update failed: {e}"))
    }
}

/// How to press a key on Windows.
#[derive(Clone, Copy)]
enum WinKey {
    /// Set-1 scancode; `true` = extended (E0-prefixed). Scancodes reach games
    /// that read raw input, which virtual-key codes don't.
    Scan(u16, bool),
    /// Keys whose scancodes are awkward to inject (Pause is E1-prefixed,
    /// NumLock and media keys behave better as virtual keys).
    Vk(u16),
}

/// HID usage (protocol) → Windows key.
fn win_key(hid: u16) -> Option<WinKey> {
    use WinKey::{Scan, Vk};
    let k = |code| Scan(code, false);
    let e = |code| Scan(code, true);
    Some(match hid {
        0x04 => k(0x1E), 0x05 => k(0x30), 0x06 => k(0x2E), 0x07 => k(0x20), // a b c d
        0x08 => k(0x12), 0x09 => k(0x21), 0x0A => k(0x22), 0x0B => k(0x23), // e f g h
        0x0C => k(0x17), 0x0D => k(0x24), 0x0E => k(0x25), 0x0F => k(0x26), // i j k l
        0x10 => k(0x32), 0x11 => k(0x31), 0x12 => k(0x18), 0x13 => k(0x19), // m n o p
        0x14 => k(0x10), 0x15 => k(0x13), 0x16 => k(0x1F), 0x17 => k(0x14), // q r s t
        0x18 => k(0x16), 0x19 => k(0x2F), 0x1A => k(0x11), 0x1B => k(0x2D), // u v w x
        0x1C => k(0x15), 0x1D => k(0x2C),                                   // y z
        0x1E..=0x26 => k(hid - 0x1E + 0x02), // 1-9
        0x27 => k(0x0B),                     // 0
        0x28 => k(0x1C), 0x29 => k(0x01), 0x2A => k(0x0E), 0x2B => k(0x0F), 0x2C => k(0x39),
        0x2D => k(0x0C), 0x2E => k(0x0D), 0x2F => k(0x1A), 0x30 => k(0x1B), 0x31 => k(0x2B),
        0x33 => k(0x27), 0x34 => k(0x28), 0x35 => k(0x29), 0x36 => k(0x33), 0x37 => k(0x34),
        0x38 => k(0x35), 0x39 => k(0x3A),
        0x3A..=0x43 => k(hid - 0x3A + 0x3B), // F1-F10
        0x44 => k(0x57), 0x45 => k(0x58),    // F11 F12
        0x46 => e(0x37), 0x47 => k(0x46), 0x48 => Vk(VK_PAUSE),
        0x49 => e(0x52), 0x4A => e(0x47), 0x4B => e(0x49),
        0x4C => e(0x53), 0x4D => e(0x4F), 0x4E => e(0x51),
        0x4F => e(0x4D), 0x50 => e(0x4B), 0x51 => e(0x50), 0x52 => e(0x48),
        0x53 => Vk(VK_NUMLOCK), 0x54 => e(0x35), 0x55 => k(0x37), 0x56 => k(0x4A),
        0x57 => k(0x4E), 0x58 => e(0x1C),
        0x59 => k(0x4F), 0x5A => k(0x50), 0x5B => k(0x51), 0x5C => k(0x4B), 0x5D => k(0x4C),
        0x5E => k(0x4D), 0x5F => k(0x47), 0x60 => k(0x48), 0x61 => k(0x49), 0x62 => k(0x52),
        0x63 => k(0x53), 0x64 => k(0x56), 0x65 => e(0x5D),
        0x68..=0x72 => k(hid - 0x68 + 0x64), // F13-F23
        0x73 => k(0x76),                     // F24
        0x7F => Vk(VK_VOLUME_MUTE), 0x80 => Vk(VK_VOLUME_UP), 0x81 => Vk(VK_VOLUME_DOWN),
        0xE0 => k(0x1D), 0xE1 => k(0x2A), 0xE2 => k(0x38), 0xE3 => e(0x5B),
        0xE4 => e(0x1D), 0xE5 => k(0x36), 0xE6 => e(0x38), 0xE7 => e(0x5C),
        _ => return None,
    })
}

fn mouse_input(flags: MOUSE_EVENT_FLAGS, dx: i32, dy: i32, data: i32) -> INPUT {
    INPUT {
        r#type: INPUT_MOUSE,
        Anonymous: INPUT_0 {
            mi: MOUSEINPUT {
                dx,
                dy,
                // Signed for wheel events, stored in an unsigned field.
                mouseData: data as u32,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

fn keybd_input(vk: u16, scan: u16, flags: u32) -> INPUT {
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: vk,
                wScan: scan,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

fn key_input(key: WinKey, pressed: bool) -> INPUT {
    let up = if pressed { 0 } else { KEYEVENTF_KEYUP };
    match key {
        WinKey::Scan(scan, extended) => {
            let ext = if extended { KEYEVENTF_EXTENDEDKEY } else { 0 };
            keybd_input(0, scan, KEYEVENTF_SCANCODE | ext | up)
        }
        // NumLock only toggles reliably when flagged as extended.
        WinKey::Vk(vk) if vk == VK_NUMLOCK => keybd_input(vk, 0x45, KEYEVENTF_EXTENDEDKEY | up),
        WinKey::Vk(vk) => keybd_input(vk, 0, up),
    }
}

fn send(inputs: &[INPUT]) -> Result<()> {
    if inputs.is_empty() {
        return Ok(());
    }
    let sent = unsafe {
        SendInput(
            inputs.len() as u32,
            inputs.as_ptr(),
            size_of::<INPUT>() as i32,
        )
    };
    if sent as usize != inputs.len() {
        bail!(
            "SendInput sent {sent}/{} events ({}). An admin window or UAC prompt may have focus",
            inputs.len(),
            std::io::Error::last_os_error()
        );
    }
    Ok(())
}

/// The keyboard layout of the window being typed into.
fn foreground_layout() -> HKL {
    unsafe {
        let thread = GetWindowThreadProcessId(GetForegroundWindow(), std::ptr::null_mut());
        GetKeyboardLayout(thread)
    }
}

/// Inputs that type `c` with a key on `layout`, or `None` if no key types it.
fn char_via_layout(c: char, layout: HKL, held: &HashSet<u16>, out: &mut Vec<INPUT>) -> bool {
    let mut buf = [0u16; 2];
    let units = c.encode_utf16(&mut buf);
    if units.len() != 1 {
        return false;
    }
    let scan_result = unsafe { VkKeyScanExW(units[0], layout) };
    if scan_result == -1 {
        return false;
    }
    let vk = (scan_result & 0xFF) as u32;
    let shift_state = ((scan_result >> 8) & 0xFF) as u8;
    // Bits: 1 Shift, 2 Ctrl, 4 Alt. Anything else (Kana etc.) is beyond us.
    if shift_state & !0b111 != 0 {
        return false;
    }
    let scan = unsafe { MapVirtualKeyExW(vk, MAPVK_VK_TO_VSC_EX, layout) };
    if scan == 0 {
        return false;
    }
    let key = WinKey::Scan((scan & 0xFF) as u16, scan >> 8 == 0xE0);

    let held_any = |a: u16, b: u16| held.contains(&a) || held.contains(&b);
    let mods: Vec<WinKey> = [
        (1, usage::LEFT_SHIFT, usage::RIGHT_SHIFT),
        (2, usage::LEFT_CTRL, usage::RIGHT_CTRL),
        (4, usage::LEFT_ALT, usage::RIGHT_ALT),
    ]
    .into_iter()
    .filter(|&(bit, l, r)| shift_state & bit != 0 && !held_any(l, r))
    .filter_map(|(_, l, _)| win_key(l))
    .collect();

    out.extend(mods.iter().map(|&m| key_input(m, true)));
    out.push(key_input(key, true));
    out.push(key_input(key, false));
    out.extend(mods.iter().rev().map(|&m| key_input(m, false)));
    true
}

impl InputBackend for SendInputBackend {
    fn describe(&self) -> String {
        "Windows SendInput".into()
    }

    fn mouse_move(&mut self, dx: i32, dy: i32) -> Result<()> {
        if dx == 0 && dy == 0 {
            return Ok(());
        }
        send(&[mouse_input(MOUSEEVENTF_MOVE, dx, dy, 0)])
    }

    fn mouse_button(&mut self, button: MouseButton, pressed: bool) -> Result<()> {
        let (flags, data) = match (button, pressed) {
            (MouseButton::Left, true) => (MOUSEEVENTF_LEFTDOWN, 0),
            (MouseButton::Left, false) => (MOUSEEVENTF_LEFTUP, 0),
            (MouseButton::Right, true) => (MOUSEEVENTF_RIGHTDOWN, 0),
            (MouseButton::Right, false) => (MOUSEEVENTF_RIGHTUP, 0),
            (MouseButton::Middle, true) => (MOUSEEVENTF_MIDDLEDOWN, 0),
            (MouseButton::Middle, false) => (MOUSEEVENTF_MIDDLEUP, 0),
            (MouseButton::Back, true) => (MOUSEEVENTF_XDOWN, XBUTTON1),
            (MouseButton::Back, false) => (MOUSEEVENTF_XUP, XBUTTON1),
            (MouseButton::Forward, true) => (MOUSEEVENTF_XDOWN, XBUTTON2),
            (MouseButton::Forward, false) => (MOUSEEVENTF_XUP, XBUTTON2),
        };
        send(&[mouse_input(flags, 0, 0, data as i32)])
    }

    fn scroll(&mut self, dx: i32, dy: i32) -> Result<()> {
        // Windows uses the same 120-per-notch units and sign convention as the protocol.
        let mut inputs = Vec::with_capacity(2);
        if dy != 0 {
            inputs.push(mouse_input(MOUSEEVENTF_WHEEL, 0, 0, dy));
        }
        if dx != 0 {
            inputs.push(mouse_input(MOUSEEVENTF_HWHEEL, 0, 0, dx));
        }
        send(&inputs)
    }

    fn key(&mut self, usage: u16, pressed: bool) -> Result<()> {
        match win_key(usage) {
            Some(key) => send(&[key_input(key, pressed)]),
            None => {
                log::debug!("no Windows key for HID usage 0x{usage:02x}");
                Ok(())
            }
        }
    }

    fn text(&mut self, text: &str, held_keys: &HashSet<u16>) -> Result<()> {
        let layout = foreground_layout();
        let mut inputs = Vec::new();
        for c in text.chars() {
            if c == '\r' {
                continue; // "\r\n" is one Enter
            }
            if let Some(key) = keys::control_char_key(c).and_then(win_key) {
                inputs.push(key_input(key, true));
                inputs.push(key_input(key, false));
            } else if !char_via_layout(c, layout, held_keys, &mut inputs) {
                // No key types it on this layout: send the character itself.
                // Works in normal apps, though not in most games.
                let mut buf = [0u16; 2];
                for &unit in c.encode_utf16(&mut buf).iter() {
                    inputs.push(keybd_input(0, unit, KEYEVENTF_UNICODE));
                    inputs.push(keybd_input(0, unit, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP));
                }
            }
        }
        // One call, so typing can't interleave with the real keyboard.
        send(&inputs)
    }

    fn create_pad(&mut self, rumble: super::RumbleSink) -> Result<Box<dyn VirtualPad>> {
        if self.vigem.is_none() {
            let client = vigem_client::Client::connect()
                .map_err(|e| anyhow!("can't reach ViGEmBus ({e}); {VIGEM_HELP}"))?;
            self.vigem = Some(client);
        }
        let client = self
            .vigem
            .as_ref()
            .expect("connected above")
            .try_clone()
            .map_err(|e| anyhow!("ViGEm: {e}"))?;
        let mut target =
            vigem_client::Xbox360Wired::new(client, vigem_client::TargetId::XBOX360_WIRED);
        target.plugin().map_err(|e| anyhow!("couldn't plug in the controller: {e}"))?;
        target.wait_ready().map_err(|e| anyhow!("controller didn't become ready: {e}"))?;
        // Games' rumble arrives as notifications on a thread of its own.
        match target.request_notification() {
            Ok(request) => {
                request.spawn_thread(move |_, n| rumble(n.large_motor, n.small_motor));
            }
            Err(e) => log::warn!("no rumble from this controller: {e}"),
        }
        Ok(Box::new(VigemPad { target }))
    }

    fn wants_key_repeat(&self) -> bool {
        true
    }
}
