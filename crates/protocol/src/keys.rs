//! Key codes on the wire: USB HID usage IDs from the Keyboard/Keypad page
//! (0x07). They name physical key positions (like a scancode), so `A` is the
//! key labelled A on a US keyboard whatever layout the PC uses.
//!
//! Text is sent separately (`ClientMsg::Text`), as characters. This module
//! is for keys that aren't characters (Esc, arrows, F-keys) and for shortcuts.

/// `(usage, name)`. Names are what the test client and logs use.
pub const KEYS: &[(u16, &str)] = &[
    (0x04, "a"), (0x05, "b"), (0x06, "c"), (0x07, "d"), (0x08, "e"), (0x09, "f"),
    (0x0A, "g"), (0x0B, "h"), (0x0C, "i"), (0x0D, "j"), (0x0E, "k"), (0x0F, "l"),
    (0x10, "m"), (0x11, "n"), (0x12, "o"), (0x13, "p"), (0x14, "q"), (0x15, "r"),
    (0x16, "s"), (0x17, "t"), (0x18, "u"), (0x19, "v"), (0x1A, "w"), (0x1B, "x"),
    (0x1C, "y"), (0x1D, "z"),
    (0x1E, "1"), (0x1F, "2"), (0x20, "3"), (0x21, "4"), (0x22, "5"),
    (0x23, "6"), (0x24, "7"), (0x25, "8"), (0x26, "9"), (0x27, "0"),
    (0x28, "enter"), (0x29, "esc"), (0x2A, "backspace"), (0x2B, "tab"), (0x2C, "space"),
    (0x2D, "minus"), (0x2E, "equal"), (0x2F, "leftbracket"), (0x30, "rightbracket"),
    (0x31, "backslash"), (0x33, "semicolon"), (0x34, "apostrophe"), (0x35, "grave"),
    (0x36, "comma"), (0x37, "dot"), (0x38, "slash"), (0x39, "capslock"),
    (0x3A, "f1"), (0x3B, "f2"), (0x3C, "f3"), (0x3D, "f4"), (0x3E, "f5"), (0x3F, "f6"),
    (0x40, "f7"), (0x41, "f8"), (0x42, "f9"), (0x43, "f10"), (0x44, "f11"), (0x45, "f12"),
    (0x46, "printscreen"), (0x47, "scrolllock"), (0x48, "pause"),
    (0x49, "insert"), (0x4A, "home"), (0x4B, "pageup"),
    (0x4C, "delete"), (0x4D, "end"), (0x4E, "pagedown"),
    (0x4F, "right"), (0x50, "left"), (0x51, "down"), (0x52, "up"),
    (0x53, "numlock"), (0x54, "kpslash"), (0x55, "kpasterisk"), (0x56, "kpminus"),
    (0x57, "kpplus"), (0x58, "kpenter"),
    (0x59, "kp1"), (0x5A, "kp2"), (0x5B, "kp3"), (0x5C, "kp4"), (0x5D, "kp5"),
    (0x5E, "kp6"), (0x5F, "kp7"), (0x60, "kp8"), (0x61, "kp9"), (0x62, "kp0"),
    (0x63, "kpdot"), (0x64, "102nd"), (0x65, "menu"),
    (0x68, "f13"), (0x69, "f14"), (0x6A, "f15"), (0x6B, "f16"), (0x6C, "f17"), (0x6D, "f18"),
    (0x6E, "f19"), (0x6F, "f20"), (0x70, "f21"), (0x71, "f22"), (0x72, "f23"), (0x73, "f24"),
    (0x7F, "mute"), (0x80, "volumeup"), (0x81, "volumedown"),
    (0xE0, "ctrl"), (0xE1, "shift"), (0xE2, "alt"), (0xE3, "super"),
    (0xE4, "rctrl"), (0xE5, "rshift"), (0xE6, "ralt"), (0xE7, "rsuper"),
];

/// Named constants for the usages code refers to directly.
pub mod usage {
    pub const A: u16 = 0x04;
    pub const Z: u16 = 0x1D;
    pub const DIGIT_1: u16 = 0x1E;
    pub const DIGIT_0: u16 = 0x27;
    pub const ENTER: u16 = 0x28;
    pub const ESC: u16 = 0x29;
    pub const BACKSPACE: u16 = 0x2A;
    pub const TAB: u16 = 0x2B;
    pub const SPACE: u16 = 0x2C;
    pub const MINUS: u16 = 0x2D;
    pub const EQUAL: u16 = 0x2E;
    pub const LEFT_BRACKET: u16 = 0x2F;
    pub const RIGHT_BRACKET: u16 = 0x30;
    pub const BACKSLASH: u16 = 0x31;
    pub const SEMICOLON: u16 = 0x33;
    pub const APOSTROPHE: u16 = 0x34;
    pub const GRAVE: u16 = 0x35;
    pub const COMMA: u16 = 0x36;
    pub const DOT: u16 = 0x37;
    pub const SLASH: u16 = 0x38;
    pub const DELETE: u16 = 0x4C;
    pub const LEFT_CTRL: u16 = 0xE0;
    pub const LEFT_SHIFT: u16 = 0xE1;
    pub const LEFT_ALT: u16 = 0xE2;
    pub const LEFT_SUPER: u16 = 0xE3;
    pub const RIGHT_CTRL: u16 = 0xE4;
    pub const RIGHT_SHIFT: u16 = 0xE5;
    pub const RIGHT_ALT: u16 = 0xE6;
    pub const RIGHT_SUPER: u16 = 0xE7;
}

pub fn is_modifier(usage: u16) -> bool {
    (usage::LEFT_CTRL..=usage::RIGHT_SUPER).contains(&usage)
}

pub fn is_shift(usage: u16) -> bool {
    usage == usage::LEFT_SHIFT || usage == usage::RIGHT_SHIFT
}

pub fn name(usage: u16) -> Option<&'static str> {
    KEYS.iter().find(|(u, _)| *u == usage).map(|(_, n)| *n)
}

/// Looks up a key by name, case-insensitively. Accepts a few common aliases.
pub fn from_name(name: &str) -> Option<u16> {
    let lower = name.to_ascii_lowercase();
    let canonical = match lower.as_str() {
        "escape" => "esc",
        "return" => "enter",
        "del" => "delete",
        "ins" => "insert",
        "pgup" => "pageup",
        "pgdn" => "pagedown",
        "control" | "lctrl" => "ctrl",
        "lshift" => "shift",
        "lalt" => "alt",
        "win" | "meta" | "cmd" | "lsuper" => "super",
        "altgr" => "ralt",
        "prtsc" | "print" => "printscreen",
        other => other,
    };
    KEYS.iter().find(|(_, n)| *n == canonical).map(|(u, _)| *u)
}

/// The US-layout key (and whether Shift is needed) that types `c`.
/// Used where the platform can only press keys, not type characters.
pub fn us_layout_key(c: char) -> Option<(u16, bool)> {
    use usage::*;
    let plain = |u| Some((u, false));
    let shifted = |u| Some((u, true));
    match c {
        'a'..='z' => plain(A + (c as u16 - 'a' as u16)),
        'A'..='Z' => shifted(A + (c as u16 - 'A' as u16)),
        '1'..='9' => plain(DIGIT_1 + (c as u16 - '1' as u16)),
        '0' => plain(DIGIT_0),
        '!' => shifted(DIGIT_1),
        '@' => shifted(DIGIT_1 + 1),
        '#' => shifted(DIGIT_1 + 2),
        '$' => shifted(DIGIT_1 + 3),
        '%' => shifted(DIGIT_1 + 4),
        '^' => shifted(DIGIT_1 + 5),
        '&' => shifted(DIGIT_1 + 6),
        '*' => shifted(DIGIT_1 + 7),
        '(' => shifted(DIGIT_1 + 8),
        ')' => shifted(DIGIT_0),
        ' ' => plain(SPACE),
        '-' => plain(MINUS),
        '_' => shifted(MINUS),
        '=' => plain(EQUAL),
        '+' => shifted(EQUAL),
        '[' => plain(LEFT_BRACKET),
        '{' => shifted(LEFT_BRACKET),
        ']' => plain(RIGHT_BRACKET),
        '}' => shifted(RIGHT_BRACKET),
        '\\' => plain(BACKSLASH),
        '|' => shifted(BACKSLASH),
        ';' => plain(SEMICOLON),
        ':' => shifted(SEMICOLON),
        '\'' => plain(APOSTROPHE),
        '"' => shifted(APOSTROPHE),
        '`' => plain(GRAVE),
        '~' => shifted(GRAVE),
        ',' => plain(COMMA),
        '<' => shifted(COMMA),
        '.' => plain(DOT),
        '>' => shifted(DOT),
        '/' => plain(SLASH),
        '?' => shifted(SLASH),
        _ => None,
    }
}

/// Characters in text that mean "press this key" rather than "type this".
pub fn control_char_key(c: char) -> Option<u16> {
    match c {
        '\n' => Some(usage::ENTER),
        '\t' => Some(usage::TAB),
        '\u{8}' => Some(usage::BACKSPACE),
        '\u{1b}' => Some(usage::ESC),
        '\u{7f}' => Some(usage::DELETE),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_are_unique_and_round_trip() {
        for (i, (u, n)) in KEYS.iter().enumerate() {
            assert!(KEYS[i + 1..].iter().all(|(u2, n2)| u2 != u && n2 != n), "duplicate {n}");
            assert_eq!(from_name(n), Some(*u));
            assert_eq!(name(*u), Some(*n));
        }
        assert_eq!(from_name("Escape"), Some(usage::ESC));
        assert_eq!(from_name("WIN"), Some(usage::LEFT_SUPER));
        assert_eq!(from_name("nope"), None);
    }

    #[test]
    fn us_layout_covers_printable_ascii() {
        for c in ' '..='~' {
            let (u, _) = us_layout_key(c).unwrap_or_else(|| panic!("no key for {c:?}"));
            assert!(name(u).is_some(), "{c:?} maps to unnamed usage {u:#x}");
        }
        assert_eq!(us_layout_key('a'), Some((0x04, false)));
        assert_eq!(us_layout_key('Z'), Some((0x1D, true)));
        assert_eq!(us_layout_key('0'), Some((0x27, false)));
        assert_eq!(us_layout_key('@'), Some((0x1F, true)));
        assert_eq!(us_layout_key('é'), None);
    }

    #[test]
    fn modifiers() {
        assert!(is_modifier(usage::LEFT_CTRL) && is_modifier(usage::RIGHT_SUPER));
        assert!(!is_modifier(usage::ENTER));
        assert!(is_shift(usage::RIGHT_SHIFT) && !is_shift(usage::LEFT_CTRL));
    }
}
