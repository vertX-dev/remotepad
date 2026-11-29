//! RemotePad wire protocol, shared by the PC server and clients.
//!
//! Plain binary, big-endian (network byte order), no serialization library,
//! so the Android app can implement it with a `ByteBuffer`.
//! The full layout is documented in `docs/protocol.md`; keep the two in sync.
//!
//! Two transports carry the same messages:
//! - **TCP** frames: `[u16 length][body]`, for anything that must arrive
//!   (handshake, heartbeat, button presses).
//! - **UDP** datagrams: `[magic "RP"][u64 session id][u64 counter][encrypted body]`,
//!   for high-rate data where a lost packet doesn't matter (mouse movement, scroll).
//!
//! After the handshake every TCP frame and every datagram is encrypted with
//! AES-256-GCM; see [`crypto`].

#[cfg(feature = "tokio")]
pub mod io;
pub mod crypto;
pub mod keys;

/// Bumped on any incompatible change to the wire format.
pub const PROTOCOL_VERSION: u16 = 5;
/// Default port. The server listens on this number for both TCP and UDP.
pub const DEFAULT_PORT: u16 = 47800;
/// Largest TCP frame body a peer may send.
pub const MAX_FRAME_LEN: usize = 1024;
/// First two bytes of every UDP datagram.
pub const UDP_MAGIC: [u8; 2] = *b"RP";
/// Size of the UDP header that precedes the encrypted body.
pub const UDP_HEADER_LEN: usize = 2 + 8 + 8;
/// Discovery: a phone broadcasts this to the server port; servers answer
/// with a [`DiscoveryReply`].
pub const DISCOVERY_QUERY: [u8; 4] = *b"RDQ1";
const DISCOVERY_REPLY_MAGIC: [u8; 4] = *b"RDR1";
/// Clients send a `Ping` this often.
pub const HEARTBEAT_INTERVAL_MS: u64 = 1000;
/// The server drops a session that has sent nothing over TCP for this long,
/// and releases every button it was holding.
pub const HEARTBEAT_TIMEOUT_MS: u64 = 3000;
/// Scroll units per wheel notch (same convention as Windows `WHEEL_DELTA`
/// and Linux `REL_WHEEL_HI_RES`).
pub const SCROLL_UNITS_PER_NOTCH: i16 = 120;

/// Message type ids, client to server.
mod client_type {
    pub const HELLO: u8 = 0x01;
    pub const PING: u8 = 0x02;
    pub const READY: u8 = 0x03;
    pub const MOUSE_MOVE: u8 = 0x10;
    pub const MOUSE_BUTTON: u8 = 0x11;
    pub const SCROLL: u8 = 0x12;
    pub const KEY: u8 = 0x20;
    pub const TEXT: u8 = 0x21;
    pub const GAMEPAD: u8 = 0x30;
}

/// Message type ids, server to client.
mod server_type {
    pub const WELCOME: u8 = 0x81;
    pub const PONG: u8 = 0x82;
    pub const REJECT: u8 = 0x83;
    pub const CHALLENGE: u8 = 0x84;
    pub const PAIRED: u8 = 0x85;
    pub const RUMBLE: u8 = 0x86;
    pub const ACTIVE_APP: u8 = 0x87;
}

/// What a connection is for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HelloMode {
    /// A paired device connecting with its secret.
    Connect,
    /// A new device pairing with a pairing code.
    Pair,
}

/// Complete state of a virtual Xbox-style controller. Sent as a snapshot,
/// so a lost packet is simply replaced by the next one.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Hash)]
pub struct GamepadState {
    /// Bitmask of [`pad`] buttons (same bits as XInput's `wButtons`).
    pub buttons: u16,
    /// Sticks: -32768..=32767, positive x = right, positive y = up.
    pub lx: i16,
    pub ly: i16,
    pub rx: i16,
    pub ry: i16,
    /// Triggers: 0 = released, 255 = fully pressed.
    pub lt: u8,
    pub rt: u8,
}

impl GamepadState {
    pub const NEUTRAL: GamepadState = GamepadState {
        buttons: 0,
        lx: 0,
        ly: 0,
        rx: 0,
        ry: 0,
        lt: 0,
        rt: 0,
    };

    pub fn is_neutral(&self) -> bool {
        *self == Self::NEUTRAL
    }

    pub fn pressed(&self, button: u16) -> bool {
        self.buttons & button != 0
    }
}

/// Gamepad button bits. Identical to XInput, so Windows passes them through.
pub mod pad {
    pub const DPAD_UP: u16 = 0x0001;
    pub const DPAD_DOWN: u16 = 0x0002;
    pub const DPAD_LEFT: u16 = 0x0004;
    pub const DPAD_RIGHT: u16 = 0x0008;
    pub const START: u16 = 0x0010;
    pub const BACK: u16 = 0x0020;
    pub const LEFT_STICK: u16 = 0x0040;
    pub const RIGHT_STICK: u16 = 0x0080;
    pub const LB: u16 = 0x0100;
    pub const RB: u16 = 0x0200;
    pub const GUIDE: u16 = 0x0400;
    pub const A: u16 = 0x1000;
    pub const B: u16 = 0x2000;
    pub const X: u16 = 0x4000;
    pub const Y: u16 = 0x8000;
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum MouseButton {
    Left,
    Right,
    Middle,
    Back,
    Forward,
}

impl MouseButton {
    pub const ALL: [MouseButton; 5] = [
        MouseButton::Left,
        MouseButton::Right,
        MouseButton::Middle,
        MouseButton::Back,
        MouseButton::Forward,
    ];

    fn to_u8(self) -> u8 {
        match self {
            MouseButton::Left => 0,
            MouseButton::Right => 1,
            MouseButton::Middle => 2,
            MouseButton::Back => 3,
            MouseButton::Forward => 4,
        }
    }

    fn from_u8(v: u8) -> Result<Self, DecodeError> {
        Ok(match v {
            0 => MouseButton::Left,
            1 => MouseButton::Right,
            2 => MouseButton::Middle,
            3 => MouseButton::Back,
            4 => MouseButton::Forward,
            _ => return Err(DecodeError::BadValue("mouse button")),
        })
    }
}

/// Messages sent by the phone (or test client) to the PC.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ClientMsg {
    /// First message on a new TCP connection (plaintext).
    Hello {
        version: u16,
        mode: HelloMode,
        /// The device's id when connecting; zeros when pairing.
        device_id: crypto::Id,
        nonce: crypto::HandshakeNonce,
        device_name: String,
    },
    /// First encrypted message: proves the client derived the same keys.
    Ready,
    /// Heartbeat. The server answers with `Pong` carrying the same nonce.
    Ping { nonce: u32 },
    /// Relative pointer movement in pixels. Positive x = right, positive y = down.
    MouseMove { dx: i16, dy: i16 },
    MouseButton { button: MouseButton, pressed: bool },
    /// In units of 1/120 notch. Positive y = wheel forward (scroll up),
    /// positive x = scroll right.
    Scroll { dx: i16, dy: i16 },
    /// Press or release a key. `usage` is a USB HID Keyboard-page usage ID
    /// (see [`keys`]); unknown values are ignored.
    Key { usage: u16, pressed: bool },
    /// The phone's virtual controller. Each session gets its own controller
    /// on the PC, created on the first message.
    Gamepad(GamepadState),
    /// Type these characters. `\n` presses Enter, `\t` Tab. Characters the PC
    /// can't type are skipped. At most 255 bytes; split longer text.
    Text { text: String },
}

impl ClientMsg {
    /// Whether this message may arrive over UDP. Anything whose loss would
    /// leave the PC in a wrong state (a lost button release = stuck button)
    /// must go over TCP.
    pub fn allowed_over_udp(&self) -> bool {
        matches!(
            self,
            ClientMsg::MouseMove { .. } | ClientMsg::Scroll { .. } | ClientMsg::Gamepad(_)
        )
    }
}

/// Messages sent by the PC to the phone.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ServerMsg {
    /// Reply to Hello (plaintext): the server's id and its half of the nonces.
    Challenge {
        server_id: crypto::Id,
        nonce: crypto::HandshakeNonce,
    },
    /// Pairing succeeded: the device's id and long-term secret (encrypted).
    Paired {
        device_id: crypto::Id,
        secret: crypto::Secret,
    },
    /// Handshake complete (encrypted). UDP datagrams must carry `session_id`.
    Welcome {
        version: u16,
        session_id: u64,
        udp_port: u16,
        server_name: String,
    },
    Pong { nonce: u32 },
    /// A game is vibrating this phone's controller: motor strengths 0..255
    /// (0, 0 = stop).
    Rumble { strong: u8, weak: u8 },
    /// The app in front on the PC (e.g. "firefox"), for per-app layouts.
    ActiveApp { name: String },
    /// Handshake refused; the server closes the connection after sending it.
    Reject { reason: RejectReason },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RejectReason {
    VersionMismatch,
    Protocol,
    /// Connect with a device id the server doesn't know (unpaired, or the
    /// server's pairings were reset).
    UnknownDevice,
    /// Pair while the server isn't accepting new phones.
    NotPairing,
}

impl RejectReason {
    fn to_u8(self) -> u8 {
        match self {
            RejectReason::VersionMismatch => 2,
            RejectReason::Protocol => 3,
            RejectReason::UnknownDevice => 4,
            RejectReason::NotPairing => 5,
        }
    }

    fn from_u8(v: u8) -> Result<Self, DecodeError> {
        Ok(match v {
            2 => RejectReason::VersionMismatch,
            3 => RejectReason::Protocol,
            4 => RejectReason::UnknownDevice,
            5 => RejectReason::NotPairing,
            _ => return Err(DecodeError::BadValue("reject reason")),
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DecodeError {
    /// Input ended before the message did.
    Truncated,
    /// Bytes left over after a complete message.
    TrailingBytes,
    UnknownType(u8),
    BadValue(&'static str),
    BadUtf8,
    BadMagic,
    /// Decryption failed: wrong key, or the data was tampered with.
    Crypto,
}

impl std::fmt::Display for DecodeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            DecodeError::Truncated => write!(f, "message truncated"),
            DecodeError::TrailingBytes => write!(f, "trailing bytes after message"),
            DecodeError::UnknownType(t) => write!(f, "unknown message type 0x{t:02x}"),
            DecodeError::BadValue(what) => write!(f, "invalid {what}"),
            DecodeError::BadUtf8 => write!(f, "string is not valid UTF-8"),
            DecodeError::BadMagic => write!(f, "not a RemotePad datagram"),
            DecodeError::Crypto => write!(f, "decryption failed"),
        }
    }
}

impl std::error::Error for DecodeError {}

// ---------------------------------------------------------------------------
// Encoding helpers

struct Writer<'a>(&'a mut Vec<u8>);

impl Writer<'_> {
    fn u8(&mut self, v: u8) {
        self.0.push(v);
    }
    fn u16(&mut self, v: u16) {
        self.0.extend_from_slice(&v.to_be_bytes());
    }
    fn i16(&mut self, v: i16) {
        self.0.extend_from_slice(&v.to_be_bytes());
    }
    fn u32(&mut self, v: u32) {
        self.0.extend_from_slice(&v.to_be_bytes());
    }
    fn u64(&mut self, v: u64) {
        self.0.extend_from_slice(&v.to_be_bytes());
    }
    fn bytes(&mut self, v: &[u8]) {
        self.0.extend_from_slice(v);
    }
    /// `[u8 length][UTF-8 bytes]`. Longer strings are cut at a char boundary.
    fn str(&mut self, s: &str) {
        let mut end = s.len().min(255);
        while !s.is_char_boundary(end) {
            end -= 1;
        }
        self.u8(end as u8);
        self.0.extend_from_slice(&s.as_bytes()[..end]);
    }
}

struct Reader<'a>(&'a [u8]);

impl<'a> Reader<'a> {
    fn take(&mut self, n: usize) -> Result<&'a [u8], DecodeError> {
        if self.0.len() < n {
            return Err(DecodeError::Truncated);
        }
        let (head, rest) = self.0.split_at(n);
        self.0 = rest;
        Ok(head)
    }
    fn u8(&mut self) -> Result<u8, DecodeError> {
        Ok(self.take(1)?[0])
    }
    fn u16(&mut self) -> Result<u16, DecodeError> {
        Ok(u16::from_be_bytes(self.take(2)?.try_into().unwrap()))
    }
    fn i16(&mut self) -> Result<i16, DecodeError> {
        Ok(i16::from_be_bytes(self.take(2)?.try_into().unwrap()))
    }
    fn u32(&mut self) -> Result<u32, DecodeError> {
        Ok(u32::from_be_bytes(self.take(4)?.try_into().unwrap()))
    }
    fn u64(&mut self) -> Result<u64, DecodeError> {
        Ok(u64::from_be_bytes(self.take(8)?.try_into().unwrap()))
    }
    fn array<const N: usize>(&mut self) -> Result<[u8; N], DecodeError> {
        Ok(self.take(N)?.try_into().unwrap())
    }
    fn bool(&mut self) -> Result<bool, DecodeError> {
        match self.u8()? {
            0 => Ok(false),
            1 => Ok(true),
            _ => Err(DecodeError::BadValue("bool")),
        }
    }
    fn str(&mut self) -> Result<String, DecodeError> {
        let len = self.u8()? as usize;
        let bytes = self.take(len)?;
        String::from_utf8(bytes.to_vec()).map_err(|_| DecodeError::BadUtf8)
    }
    fn finish(self) -> Result<(), DecodeError> {
        if self.0.is_empty() {
            Ok(())
        } else {
            Err(DecodeError::TrailingBytes)
        }
    }
}

// ---------------------------------------------------------------------------
// Message bodies

impl ClientMsg {
    /// Appends the message body (type byte + fields) to `buf`.
    pub fn encode_into(&self, buf: &mut Vec<u8>) {
        let mut w = Writer(buf);
        match self {
            ClientMsg::Hello {
                version,
                mode,
                device_id,
                nonce,
                device_name,
            } => {
                w.u8(client_type::HELLO);
                w.u16(*version);
                w.u8(match mode {
                    HelloMode::Connect => 1,
                    HelloMode::Pair => 2,
                });
                w.bytes(device_id);
                w.bytes(nonce);
                w.str(device_name);
            }
            ClientMsg::Ready => w.u8(client_type::READY),
            ClientMsg::Ping { nonce } => {
                w.u8(client_type::PING);
                w.u32(*nonce);
            }
            ClientMsg::MouseMove { dx, dy } => {
                w.u8(client_type::MOUSE_MOVE);
                w.i16(*dx);
                w.i16(*dy);
            }
            ClientMsg::MouseButton { button, pressed } => {
                w.u8(client_type::MOUSE_BUTTON);
                w.u8(button.to_u8());
                w.u8(*pressed as u8);
            }
            ClientMsg::Scroll { dx, dy } => {
                w.u8(client_type::SCROLL);
                w.i16(*dx);
                w.i16(*dy);
            }
            ClientMsg::Key { usage, pressed } => {
                w.u8(client_type::KEY);
                w.u16(*usage);
                w.u8(*pressed as u8);
            }
            ClientMsg::Text { text } => {
                w.u8(client_type::TEXT);
                w.str(text);
            }
            ClientMsg::Gamepad(g) => {
                w.u8(client_type::GAMEPAD);
                w.u16(g.buttons);
                w.i16(g.lx);
                w.i16(g.ly);
                w.i16(g.rx);
                w.i16(g.ry);
                w.u8(g.lt);
                w.u8(g.rt);
            }
        }
    }

    pub fn encode(&self) -> Vec<u8> {
        let mut buf = Vec::with_capacity(16);
        self.encode_into(&mut buf);
        buf
    }

    /// Decodes exactly one message body.
    pub fn decode(body: &[u8]) -> Result<Self, DecodeError> {
        let mut r = Reader(body);
        let msg = match r.u8()? {
            client_type::HELLO => ClientMsg::Hello {
                version: r.u16()?,
                mode: match r.u8()? {
                    1 => HelloMode::Connect,
                    2 => HelloMode::Pair,
                    _ => return Err(DecodeError::BadValue("hello mode")),
                },
                device_id: r.array()?,
                nonce: r.array()?,
                device_name: r.str()?,
            },
            client_type::READY => ClientMsg::Ready,
            client_type::PING => ClientMsg::Ping { nonce: r.u32()? },
            client_type::MOUSE_MOVE => ClientMsg::MouseMove {
                dx: r.i16()?,
                dy: r.i16()?,
            },
            client_type::MOUSE_BUTTON => ClientMsg::MouseButton {
                button: MouseButton::from_u8(r.u8()?)?,
                pressed: r.bool()?,
            },
            client_type::SCROLL => ClientMsg::Scroll {
                dx: r.i16()?,
                dy: r.i16()?,
            },
            client_type::KEY => ClientMsg::Key {
                usage: r.u16()?,
                pressed: r.bool()?,
            },
            client_type::TEXT => ClientMsg::Text { text: r.str()? },
            client_type::GAMEPAD => ClientMsg::Gamepad(GamepadState {
                buttons: r.u16()?,
                lx: r.i16()?,
                ly: r.i16()?,
                rx: r.i16()?,
                ry: r.i16()?,
                lt: r.u8()?,
                rt: r.u8()?,
            }),
            other => return Err(DecodeError::UnknownType(other)),
        };
        r.finish()?;
        Ok(msg)
    }
}

impl ServerMsg {
    pub fn encode_into(&self, buf: &mut Vec<u8>) {
        let mut w = Writer(buf);
        match self {
            ServerMsg::Welcome {
                version,
                session_id,
                udp_port,
                server_name,
            } => {
                w.u8(server_type::WELCOME);
                w.u16(*version);
                w.u64(*session_id);
                w.u16(*udp_port);
                w.str(server_name);
            }
            ServerMsg::Pong { nonce } => {
                w.u8(server_type::PONG);
                w.u32(*nonce);
            }
            ServerMsg::Challenge { server_id, nonce } => {
                w.u8(server_type::CHALLENGE);
                w.bytes(server_id);
                w.bytes(nonce);
            }
            ServerMsg::Paired { device_id, secret } => {
                w.u8(server_type::PAIRED);
                w.bytes(device_id);
                w.bytes(secret);
            }
            ServerMsg::Rumble { strong, weak } => {
                w.u8(server_type::RUMBLE);
                w.u8(*strong);
                w.u8(*weak);
            }
            ServerMsg::ActiveApp { name } => {
                w.u8(server_type::ACTIVE_APP);
                w.str(name);
            }
            ServerMsg::Reject { reason } => {
                w.u8(server_type::REJECT);
                w.u8(reason.to_u8());
            }
        }
    }

    pub fn encode(&self) -> Vec<u8> {
        let mut buf = Vec::with_capacity(32);
        self.encode_into(&mut buf);
        buf
    }

    pub fn decode(body: &[u8]) -> Result<Self, DecodeError> {
        let mut r = Reader(body);
        let msg = match r.u8()? {
            server_type::WELCOME => ServerMsg::Welcome {
                version: r.u16()?,
                session_id: r.u64()?,
                udp_port: r.u16()?,
                server_name: r.str()?,
            },
            server_type::PONG => ServerMsg::Pong { nonce: r.u32()? },
            server_type::CHALLENGE => ServerMsg::Challenge {
                server_id: r.array()?,
                nonce: r.array()?,
            },
            server_type::PAIRED => ServerMsg::Paired {
                device_id: r.array()?,
                secret: r.array()?,
            },
            server_type::RUMBLE => ServerMsg::Rumble {
                strong: r.u8()?,
                weak: r.u8()?,
            },
            server_type::ACTIVE_APP => ServerMsg::ActiveApp { name: r.str()? },
            server_type::REJECT => ServerMsg::Reject {
                reason: RejectReason::from_u8(r.u8()?)?,
            },
            other => return Err(DecodeError::UnknownType(other)),
        };
        r.finish()?;
        Ok(msg)
    }
}

// ---------------------------------------------------------------------------
// Transports

/// Wraps a message body in a TCP frame: `[u16 length][body]`.
pub fn frame(body: &[u8]) -> Vec<u8> {
    assert!(body.len() <= MAX_FRAME_LEN, "frame body too large");
    let mut out = Vec::with_capacity(2 + body.len());
    out.extend_from_slice(&(body.len() as u16).to_be_bytes());
    out.extend_from_slice(body);
    out
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct UdpHeader {
    pub session_id: u64,
    /// Goes up by one per datagram sent. Doubles as the encryption nonce, so
    /// it must never repeat within a session.
    pub counter: u64,
}

impl UdpHeader {
    pub fn encode(&self) -> [u8; UDP_HEADER_LEN] {
        let mut out = [0u8; UDP_HEADER_LEN];
        out[..2].copy_from_slice(&UDP_MAGIC);
        out[2..10].copy_from_slice(&self.session_id.to_be_bytes());
        out[10..].copy_from_slice(&self.counter.to_be_bytes());
        out
    }

    /// Reads the cleartext header (to find the session's key).
    pub fn decode(data: &[u8]) -> Result<Self, DecodeError> {
        let mut r = Reader(data);
        if r.take(2)? != UDP_MAGIC {
            return Err(DecodeError::BadMagic);
        }
        Ok(UdpHeader {
            session_id: r.u64()?,
            counter: r.u64()?,
        })
    }
}

/// `[header][AES-GCM(message body)]`, with the header authenticated.
pub fn seal_datagram(cipher: &crypto::DatagramCipher, header: UdpHeader, msg: &ClientMsg) -> Vec<u8> {
    let h = header.encode();
    let mut out = h.to_vec();
    out.extend_from_slice(&cipher.seal(header.counter, &h, &msg.encode()));
    out
}

pub fn open_datagram(cipher: &crypto::DatagramCipher, data: &[u8]) -> Result<(UdpHeader, ClientMsg), DecodeError> {
    let header = UdpHeader::decode(data)?;
    let (h, ct) = data.split_at(UDP_HEADER_LEN);
    let body = cipher.open(header.counter, h, ct).map_err(|_| DecodeError::Crypto)?;
    Ok((header, ClientMsg::decode(&body)?))
}

/// A server's answer to [`DISCOVERY_QUERY`] (plaintext; nothing secret).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiscoveryReply {
    pub version: u16,
    pub server_id: crypto::Id,
    pub tcp_port: u16,
    pub name: String,
}

impl DiscoveryReply {
    pub fn encode(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(32 + self.name.len());
        let mut w = Writer(&mut out);
        w.bytes(&DISCOVERY_REPLY_MAGIC);
        w.u16(self.version);
        w.bytes(&self.server_id);
        w.u16(self.tcp_port);
        w.str(&self.name);
        out
    }

    pub fn decode(data: &[u8]) -> Result<Self, DecodeError> {
        let mut r = Reader(data);
        if r.take(4)? != DISCOVERY_REPLY_MAGIC {
            return Err(DecodeError::BadMagic);
        }
        let reply = DiscoveryReply {
            version: r.u16()?,
            server_id: r.array()?,
            tcp_port: r.u16()?,
            name: r.str()?,
        };
        r.finish()?;
        Ok(reply)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn all_client_msgs() -> Vec<ClientMsg> {
        let mut v = vec![
            ClientMsg::Hello {
                version: PROTOCOL_VERSION,
                mode: HelloMode::Connect,
                device_id: [0xAB; 16],
                nonce: [0x5A; 16],
                device_name: "Pixel 8 — test".into(),
            },
            ClientMsg::Hello {
                version: PROTOCOL_VERSION,
                mode: HelloMode::Pair,
                device_id: [0; 16],
                nonce: [1; 16],
                device_name: String::new(),
            },
            ClientMsg::Ready,
            ClientMsg::Ping { nonce: 0xDEADBEEF },
            ClientMsg::MouseMove { dx: -5, dy: 32000 },
            ClientMsg::Scroll { dx: 0, dy: -120 },
            ClientMsg::Key { usage: keys::usage::LEFT_CTRL, pressed: true },
            ClientMsg::Key { usage: 0x04, pressed: false },
            ClientMsg::Text { text: "Hi, ñ!\n".into() },
            ClientMsg::Gamepad(GamepadState::NEUTRAL),
            ClientMsg::Gamepad(GamepadState {
                buttons: pad::A | pad::DPAD_LEFT | pad::Y,
                lx: i16::MIN,
                ly: i16::MAX,
                rx: -1,
                ry: 1,
                lt: 255,
                rt: 7,
            }),
        ];
        for button in MouseButton::ALL {
            v.push(ClientMsg::MouseButton { button, pressed: true });
            v.push(ClientMsg::MouseButton { button, pressed: false });
        }
        v
    }

    #[test]
    fn client_roundtrip() {
        for msg in all_client_msgs() {
            assert_eq!(ClientMsg::decode(&msg.encode()), Ok(msg));
        }
    }

    #[test]
    fn server_roundtrip() {
        let msgs = [
            ServerMsg::Welcome {
                version: PROTOCOL_VERSION,
                session_id: u64::MAX - 7,
                udp_port: DEFAULT_PORT,
                server_name: "desktop".into(),
            },
            ServerMsg::Pong { nonce: 7 },
            ServerMsg::Challenge { server_id: [3; 16], nonce: [4; 16] },
            ServerMsg::Paired { device_id: [5; 16], secret: [6; 32] },
            ServerMsg::Rumble { strong: 255, weak: 3 },
            ServerMsg::ActiveApp { name: "steam".into() },
            ServerMsg::Reject { reason: RejectReason::VersionMismatch },
            ServerMsg::Reject { reason: RejectReason::Protocol },
            ServerMsg::Reject { reason: RejectReason::UnknownDevice },
            ServerMsg::Reject { reason: RejectReason::NotPairing },
        ];
        for msg in msgs {
            assert_eq!(ServerMsg::decode(&msg.encode()), Ok(msg));
        }
    }

    #[test]
    fn every_truncation_is_an_error() {
        for msg in all_client_msgs() {
            let bytes = msg.encode();
            for len in 0..bytes.len() {
                assert!(ClientMsg::decode(&bytes[..len]).is_err(), "{msg:?} cut at {len}");
            }
        }
    }

    #[test]
    fn rejects_trailing_bytes_and_bad_values() {
        let mut bytes = ClientMsg::Ping { nonce: 1 }.encode();
        bytes.push(0);
        assert_eq!(ClientMsg::decode(&bytes), Err(DecodeError::TrailingBytes));
        assert_eq!(ClientMsg::decode(&[0x7f]), Err(DecodeError::UnknownType(0x7f)));
        assert!(matches!(
            ClientMsg::decode(&[0x11, 9, 1]),
            Err(DecodeError::BadValue(_))
        ));
        assert!(matches!(
            ClientMsg::decode(&[0x11, 0, 2]),
            Err(DecodeError::BadValue(_))
        ));
    }

    #[test]
    fn long_strings_are_cut_at_char_boundary() {
        let long = "é".repeat(200); // 400 bytes
        let msg = ClientMsg::Hello {
            version: 1,
            mode: HelloMode::Connect,
            device_id: [0; 16],
            nonce: [0; 16],
            device_name: long,
        };
        match ClientMsg::decode(&msg.encode()).unwrap() {
            ClientMsg::Hello { device_name, .. } => assert_eq!(device_name, "é".repeat(127)),
            _ => unreachable!(),
        }
    }

    #[test]
    fn known_byte_layout() {
        // Pins the wire format so the Kotlin side can be checked against it.
        assert_eq!(
            ClientMsg::MouseMove { dx: 1, dy: -2 }.encode(),
            [0x10, 0x00, 0x01, 0xFF, 0xFE]
        );
        assert_eq!(frame(&[0x02, 0, 0, 0, 9]), [0x00, 0x05, 0x02, 0, 0, 0, 9]);
        assert_eq!(ClientMsg::Key { usage: 0x04, pressed: true }.encode(), [0x20, 0x00, 0x04, 0x01]);
        assert_eq!(ClientMsg::Text { text: "hi".into() }.encode(), [0x21, 2, b'h', b'i']);
        let g = GamepadState { buttons: pad::A | pad::DPAD_UP, lx: 1, ly: -1, rx: 256, ry: 0, lt: 255, rt: 0 };
        assert_eq!(
            ClientMsg::Gamepad(g).encode(),
            [0x30, 0x10, 0x01, 0x00, 0x01, 0xFF, 0xFF, 0x01, 0x00, 0x00, 0x00, 0xFF, 0x00]
        );
        assert_eq!(
            UdpHeader { session_id: 0x0102030405060708, counter: 3 }.encode(),
            [b'R', b'P', 1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 0, 0, 0, 0, 3]
        );
        let hello = ClientMsg::Hello {
            version: 5,
            mode: HelloMode::Pair,
            device_id: [0; 16],
            nonce: [0x11; 16],
            device_name: "P".into(),
        };
        assert_eq!(ServerMsg::Rumble { strong: 200, weak: 10 }.encode(), [0x86, 200, 10]);
        assert_eq!(ServerMsg::ActiveApp { name: "vlc".into() }.encode(), [0x87, 3, b'v', b'l', b'c']);
        let mut expected = vec![0x01, 0x00, 0x05, 0x02];
        expected.extend([0u8; 16]);
        expected.extend([0x11u8; 16]);
        expected.extend([1, b'P']);
        assert_eq!(hello.encode(), expected);
        let reply = DiscoveryReply { version: 5, server_id: [0xEE; 16], tcp_port: 47800, name: "pc".into() };
        let mut expected = b"RDR1".to_vec();
        expected.extend([0x00, 0x05]);
        expected.extend([0xEEu8; 16]);
        expected.extend([0xBA, 0xB8, 2, b'p', b'c']);
        assert_eq!(reply.encode(), expected);
    }

    #[test]
    fn encrypted_datagrams_round_trip_and_reject_forgeries() {
        let keys = crypto::derive_session_keys(crypto::KeyPurpose::Connect, &[9; 32], &[1; 16], &[2; 16], &[3; 16]);
        let cipher = crypto::DatagramCipher::new(&keys);
        let header = UdpHeader { session_id: 42, counter: 9 };
        let msg = ClientMsg::MouseMove { dx: 3, dy: 4 };
        let bytes = seal_datagram(&cipher, header, &msg);
        assert_eq!(bytes.len(), UDP_HEADER_LEN + 5 + crypto::TAG_LEN);
        assert_eq!(open_datagram(&cipher, &bytes), Ok((header, msg)));
        // Changing the session id or counter in the header breaks authentication.
        let mut forged = bytes.clone();
        forged[9] ^= 1;
        assert_eq!(open_datagram(&cipher, &forged), Err(DecodeError::Crypto));
        let mut bad = bytes.clone();
        bad[0] = b'X';
        assert_eq!(open_datagram(&cipher, &bad), Err(DecodeError::BadMagic));
        let other = crypto::DatagramCipher::new(&crypto::derive_session_keys(
            crypto::KeyPurpose::Connect, &[8; 32], &[1; 16], &[2; 16], &[3; 16],
        ));
        assert_eq!(open_datagram(&other, &bytes), Err(DecodeError::Crypto));
    }

    #[test]
    fn discovery_reply_round_trip() {
        let r = DiscoveryReply { version: 4, server_id: [1; 16], tcp_port: 1234, name: "desk".into() };
        assert_eq!(DiscoveryReply::decode(&r.encode()), Ok(r));
        assert_eq!(DiscoveryReply::decode(b"RDQ1"), Err(DecodeError::BadMagic));
    }
}
