//! Typing text on Linux with the user's real keyboard layouts.
//!
//! uinput can only press keys, and what a key types depends on the layout
//! the desktop has active. So: ask KDE (over D-Bus) which layouts are set up
//! and which is active, compile each with libxkbcommon to learn which key +
//! modifiers type each character, and type with the active layout. For a
//! character only another layout has (Cyrillic while US is active), switch
//! to that layout for a moment, type it, and switch back.

use anyhow::Result;
use std::collections::{HashMap, HashSet};
use std::time::Duration;
use xkbcommon::xkb;

/// How to type one character: modifier keys to hold, then the key (evdev codes).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Stroke {
    pub mods: Vec<u16>,
    pub key: u16,
}

const KEY_LEFTCTRL: u16 = 29;
const KEY_LEFTSHIFT: u16 = 42;
const KEY_LEFTALT: u16 = 56;
const KEY_RIGHTALT: u16 = 100; // AltGr: the usual Level3 (Mod5) key
const KEY_ENTER: u16 = 28;
const KEY_TAB: u16 = 15;
const KEY_BACKSPACE: u16 = 14;
const KEY_ESC: u16 = 1;
const KEY_DELETE: u16 = 111;

/// Characters → strokes for one layout.
pub struct LayoutMap {
    chars: HashMap<char, Stroke>,
}

impl LayoutMap {
    /// Compiles `layout` / `variant` (e.g. "us", "" or "ua", "") with libxkbcommon,
    /// using only the keys in `keys` (evdev codes the virtual keyboard has).
    pub fn compile(layout: &str, variant: &str, keys: &HashSet<u16>) -> Option<LayoutMap> {
        let ctx = xkb::Context::new(xkb::CONTEXT_NO_FLAGS);
        let keymap = xkb::Keymap::new_from_names(&ctx, "", "", layout, variant, None, xkb::KEYMAP_COMPILE_NO_FLAGS)?;
        // Modifier bits we know how to press.
        let bit = |name: &str| {
            let i = keymap.mod_get_index(name);
            if i == xkb::MOD_INVALID { 0 } else { 1u32 << i }
        };
        let (shift, ctrl, alt, level3) = (bit(xkb::MOD_NAME_SHIFT), bit(xkb::MOD_NAME_CTRL), bit(xkb::MOD_NAME_ALT), bit("Mod5"));
        let pressable = shift | ctrl | alt | level3;

        let mut chars: HashMap<char, Stroke> = HashMap::new();
        let (min, max) = (keymap.min_keycode().raw(), keymap.max_keycode().raw());
        for raw in min..=max {
            let key = xkb::Keycode::new(raw);
            let Some(evdev) = raw.checked_sub(8).and_then(|c| u16::try_from(c).ok()).filter(|c| keys.contains(c)) else { continue };
            for level in 0..keymap.num_levels_for_key(key, 0) {
                let mut masks = [0u32; 8];
                let n = keymap.key_get_mods_for_level(key, 0, level, &mut masks);
                // The simplest modifier combination we can press for this level.
                let Some(mask) = masks[..n.min(8)].iter().copied().filter(|m| m & !pressable == 0).min_by_key(|m| m.count_ones()) else {
                    continue;
                };
                for sym in keymap.key_get_syms_by_level(key, 0, level) {
                    let Some(c) = char::from_u32(xkb::keysym_to_utf32(*sym)).filter(|c| !c.is_control()) else { continue };
                    let mut mods = Vec::new();
                    if mask & ctrl != 0 { mods.push(KEY_LEFTCTRL) }
                    if mask & alt != 0 { mods.push(KEY_LEFTALT) }
                    if mask & level3 != 0 { mods.push(KEY_RIGHTALT) }
                    if mask & shift != 0 { mods.push(KEY_LEFTSHIFT) }
                    let stroke = Stroke { mods, key: evdev };
                    // Keep the easiest way to type each character (fewest modifiers).
                    match chars.get(&c) {
                        Some(old) if old.mods.len() <= stroke.mods.len() => {}
                        _ => {
                            chars.insert(c, stroke);
                        }
                    }
                }
            }
        }
        Some(LayoutMap { chars })
    }

    pub fn stroke(&self, c: char) -> Option<&Stroke> {
        self.chars.get(&c)
    }
}

/// Keys for characters that mean "press this" rather than "type this".
fn control_key(c: char) -> Option<u16> {
    match c {
        '\n' => Some(KEY_ENTER),
        '\t' => Some(KEY_TAB),
        '\u{8}' => Some(KEY_BACKSPACE),
        '\u{1b}' => Some(KEY_ESC),
        '\u{7f}' => Some(KEY_DELETE),
        _ => None,
    }
}

/// KDE's keyboard-layout service on the session bus.
struct Kde {
    conn: zbus::blocking::Connection,
}

impl Kde {
    fn connect() -> Option<Kde> {
        let kde = Kde { conn: zbus::blocking::Connection::session().ok()? };
        kde.layouts()?;
        Some(kde)
    }

    fn call(&self, method: &str, body: &(impl serde::Serialize + zbus::zvariant::DynamicType)) -> Option<zbus::Message> {
        self.conn
            .call_method(Some("org.kde.keyboard"), "/Layouts", Some("org.kde.KeyboardLayouts"), method, body)
            .ok()
    }

    /// Configured (layout, variant) pairs and the index of the active one.
    fn layouts(&self) -> Option<(Vec<(String, String)>, u32)> {
        let list: Vec<(String, String, String)> = self.call("getLayoutsList", &())?.body().deserialize().ok()?;
        let current: u32 = self.call("getLayout", &())?.body().deserialize().ok()?;
        Some((list.into_iter().map(|(l, v, _)| (l, v)).collect(), current))
    }

    fn set(&self, index: u32) -> bool {
        self.call("setLayout", &(index,)).and_then(|m| m.body().deserialize::<bool>().ok()).unwrap_or(false)
    }
}

/// Types text with the desktop's layouts (KDE). See the module docs.
pub struct Typer {
    kde: Kde,
    keys: HashSet<u16>,
    maps: HashMap<(String, String), Option<LayoutMap>>,
}

/// Time for the desktop to act on queued keys before the layout changes under them.
const SWITCH_PAUSE: Duration = Duration::from_millis(60);

impl Typer {
    /// `None` when KDE's layout service isn't there (other desktops: US fallback).
    /// `keys`: evdev codes the virtual keyboard can press.
    pub fn new(keys: HashSet<u16>) -> Option<Typer> {
        let kde = Kde::connect()?;
        log::info!("typing with the desktop's keyboard layouts (KDE)");
        Some(Typer { kde, keys, maps: HashMap::new() })
    }

    fn map(&mut self, layout: &(String, String)) -> Option<&LayoutMap> {
        self.maps
            .entry(layout.clone())
            .or_insert_with(|| LayoutMap::compile(&layout.0, &layout.1, &self.keys))
            .as_ref()
    }

    /// Types `text` through `key(evdev code, pressed)`. `shift_held`: the user
    /// holds Shift themselves, so don't press or release it. Returns the
    /// characters no configured layout can type.
    pub fn type_text(&mut self, text: &str, shift_held: bool, key: &mut dyn FnMut(u16, bool) -> Result<()>) -> Result<String> {
        let Some((layouts, current)) = self.kde.layouts() else {
            anyhow::bail!("couldn't read the keyboard layouts from KDE");
        };
        let current = current as usize;
        // Which layout types each character: the one that will be active by then
        // if it can (so spaces in Ukrainian text don't switch back to US), else
        // the desktop's active one, else the first that can.
        let mut plan: Vec<(char, Option<usize>)> = Vec::new();
        let mut planned = current;
        for c in text.chars() {
            if c == '\r' {
                continue; // "\r\n" is one Enter
            }
            if control_key(c).is_some() {
                plan.push((c, Some(planned)));
                continue;
            }
            let mut order: Vec<usize> = vec![planned, current];
            order.extend(0..layouts.len());
            let found = order.into_iter().find(|&i| layouts.get(i).is_some_and(|l| self.map(&l.clone()).is_some_and(|m| m.stroke(c).is_some())));
            if let Some(i) = found {
                planned = i;
            }
            plan.push((c, found));
        }

        let mut skipped = String::new();
        let mut active = current;
        for (c, layout) in plan {
            let Some(layout) = layout else {
                skipped.push(c);
                continue;
            };
            if layout != active {
                std::thread::sleep(SWITCH_PAUSE);
                if !self.kde.set(layout as u32) {
                    skipped.push(c);
                    continue;
                }
                std::thread::sleep(SWITCH_PAUSE);
                active = layout;
            }
            let stroke = match control_key(c) {
                Some(k) => Stroke { mods: vec![], key: k },
                None => self.map(&layouts[layout].clone()).and_then(|m| m.stroke(c)).cloned().expect("planned above"),
            };
            let mods: Vec<u16> = stroke.mods.iter().copied().filter(|&m| !(shift_held && m == KEY_LEFTSHIFT)).collect();
            for &m in &mods {
                key(m, true)?;
            }
            key(stroke.key, true)?;
            key(stroke.key, false)?;
            for &m in mods.iter().rev() {
                key(m, false)?;
            }
        }
        if active != current {
            std::thread::sleep(SWITCH_PAUSE);
            self.kde.set(current as u32);
        }
        Ok(skipped)
    }
}

/// Whether one of the user's Shift keys is among `held` (HID usages).
pub fn shift_in(held: &std::collections::HashSet<u16>) -> bool {
    held.iter().any(|&u| remotepad_protocol::keys::is_shift(u))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn us_and_ukrainian_maps() {
        let keys: HashSet<u16> = (1..=127).collect();
        let us = LayoutMap::compile("us", "", &keys).expect("us layout");
        assert_eq!(us.stroke('a'), Some(&Stroke { mods: vec![], key: 30 }));
        assert_eq!(us.stroke('A'), Some(&Stroke { mods: vec![KEY_LEFTSHIFT], key: 30 }));
        assert_eq!(us.stroke('@'), Some(&Stroke { mods: vec![KEY_LEFTSHIFT], key: 3 }));
        assert_eq!(us.stroke('я'), None);
        let ua = LayoutMap::compile("ua", "", &keys).expect("ua layout");
        // Ukrainian: ф is on the A key, я on Z, ї on ].
        assert_eq!(ua.stroke('ф'), Some(&Stroke { mods: vec![], key: 30 }));
        assert_eq!(ua.stroke('Я'), Some(&Stroke { mods: vec![KEY_LEFTSHIFT], key: 44 }));
        assert_eq!(ua.stroke('ї').map(|s| s.key), Some(27));
        // AltGr layouts: € on German is AltGr+E.
        let de = LayoutMap::compile("de", "", &keys).expect("de layout");
        assert_eq!(de.stroke('€'), Some(&Stroke { mods: vec![KEY_RIGHTALT], key: 18 }));
    }

    /// Needs a KDE session with "us" and "ua" layouts; flips the layout for a
    /// moment. `cargo test -p remotepad-server kde_switch -- --ignored`
    #[test]
    #[ignore]
    fn kde_switch() {
        let mut typer = Typer::new((1..=127).collect()).expect("KDE layouts");
        let before = typer.kde.layouts().unwrap().1;
        let mut keys = Vec::new();
        let skipped = typer.type_text("aф ї\n☃b", false, &mut |k, p| {
            keys.push((k, p, typer_layout()));
            Ok(())
        });
        assert_eq!(skipped.unwrap(), "☃");
        assert_eq!(typer.kde.layouts().unwrap().1, before, "switched back");
        let pressed: Vec<(u16, u32)> = keys.iter().filter(|k| k.1).map(|k| (k.0, k.2)).collect();
        // a on US (0); ф, space, ї and Enter on Ukrainian (1) without switching; b on US.
        assert_eq!(pressed, vec![(30, 0), (30, 1), (57, 1), (27, 1), (28, 1), (48, 0)]);
    }

    fn typer_layout() -> u32 {
        Kde::connect().unwrap().layouts().unwrap().1
    }
}
