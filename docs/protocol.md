# RemotePad protocol, version 5

The reference implementation is `crates/protocol` (`lib.rs` for messages, `crypto.rs`
for keys and encryption). Its tests `known_byte_layout` and `known_vectors` pin
example bytes, and the Android app's tests check its Kotlin port against them.

All integers are **big-endian**, which is Java's `ByteBuffer` default.
Strings are `[u8 length][UTF-8 bytes]`, at most 255 bytes.
Booleans are one byte, `0` or `1`. Any other value is an error.
`id` is 16 bytes, `nonce` is 16 bytes, and `secret` is 32 bytes.

## Overview

```
phone                                         PC (port 47800, TCP + UDP)
  │── UDP broadcast "RDQ1" ─────────────────────►│  discovery
  │◄──────────────── "RDR1" + server id + name ──│
  │                                               │
  │── TCP Hello {mode, device id, nonce} ───────►│  plaintext
  │◄──────────── Challenge {server id, nonce} ───│  plaintext
  │      both derive keys (HKDF), then everything is AES-256-GCM
  │── Ready ────────────────────────────────────►│  proves the phone has the key
  │◄────────────────────── [Paired {id, secret}] │  only when pairing
  │◄────────────────── Welcome {session, udp} ───│  proves the server has the key
  │── TCP: buttons, keys, text, Ping ───────────►│
  │── UDP: movement, scroll, controller ────────►│
```

## Discovery (UDP, plaintext)

The phone sends the 4 bytes `RDQ1` to port 47800. It sends them to the broadcast address
of each of its network interfaces, to `255.255.255.255`, and to addresses that worked
before. Each server answers to the sender:

```
"RDR1" [u16 version] [id server_id] [u16 tcp_port] [str name]
```

Nothing secret is in it. The phone uses `server_id` to recognize the PC it paired with,
whatever address the PC has now.

## Pairing and keys

A phone gets its credentials once, by **pairing**:
- The server shows a QR code holding
  `remotepad://pair?v=4&c=CODE&s=SERVERID&p=PORT&h=IP1,IP2&n=NAME`.
- `CODE` is 16 characters from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789` (80 random bits). It's
  shown to people as `XXXX-XXXX-XXXX-XXXX`, and the phone accepts it in any case, with
  or without dashes and spaces.
- The code works **once**, for **5 minutes**, and the server throws it away after
  **5 wrong attempts**.
- A successful pairing hands the phone its `device_id` and a random 32-byte `secret`,
  which both sides keep.

Every connection derives fresh session keys:

```
salt = client_nonce (16) ‖ server_nonce (16) ‖ server_id (16)
ikm  = secret (connect)  or  the code's 16 ASCII characters (pair)
info = "remotepad v4 connect"  or  "remotepad v4 pair"   (unchanged since v4)
okm  = HKDF-SHA256(salt, ikm, info, 96 bytes)
c2s_tcp = okm[0..32]   s2c_tcp = okm[32..64]   c2s_udp = okm[64..96]
```

Encryption is AES-256-GCM with 16-byte tags. The 12-byte nonce is a 4-byte label plus
an 8-byte counter:

| Use              | Label  | Counter                                      |
|------------------|--------|----------------------------------------------|
| phone → PC, TCP  | `CTcp` | frames sent so far in this direction (from 0) |
| PC → phone, TCP  | `STcp` | same, for the other direction                |
| phone → PC, UDP  | `CUdp` | the datagram's counter (in its header)       |

A TCP frame that fails to decrypt ends the connection.

## TCP

Frames are `[u16 length][body]`, with length 1 to 1024. The first two bodies are
plaintext (Hello, then Challenge or Reject). After that, every body is the AES-GCM
ciphertext of a message.

Handshake:
1. **Phone → Hello.** `mode` 1 means connect, with `device_id` set. Mode 2 means pair,
   with `device_id` all zeros.
2. **PC → Challenge** with its id and nonce, or **Reject**:
   - `4`: unknown device (not paired here, or unpaired)
   - `5`: not pairing (no code is open)
   - `2`: version mismatch
3. **Check the server id.** If the phone knows which server it wants (paired, or the QR
   code's `s=`), it gives up when `server_id` doesn't match.
4. **Phone → Ready** (encrypted). The server closes the connection if it doesn't decrypt:
   a wrong secret, or a wrong pairing code (which counts as a strike).
5. **PC → Paired** (encrypted, pairing only). This is also when the code is used up.
6. **PC → Welcome** (encrypted). The session is open.

The phone must send something at least every **3 s** (a Ping every 1 s). Otherwise the
server ends the session. Ending a session for any reason releases every button and key
it holds and unplugs its controller.

## UDP datagrams (phone → PC)

```
[u8 'R'][u8 'P'][u64 session_id][u64 counter][AES-GCM(body)]
```

- **Authenticated header:** the 18-byte header is the AES-GCM associated data, so it
  can't be altered.
- **Counter:** starts at 1 and goes up by one per datagram.
- **Replay protection:** the server only accepts datagrams that decrypt, from the IP
  address of the session's TCP connection. Each counter is accepted at most once, and
  nothing more than 64 behind the newest.
- **What's allowed:** only `MouseMove`, `Scroll` and `Gamepad` may be sent over UDP.
- **Gamepad ordering:** a `Gamepad` datagram older than the last one applied is
  dropped.

## Messages

### Phone → PC

| Type | Name        | Fields after the type byte                                  | Transport |
|------|-------------|-------------------------------------------------------------|-----------|
| 0x01 | Hello       | `u16 version`, `u8 mode`, `id device_id`, `nonce`, `str device_name` | TCP, plaintext |
| 0x03 | Ready       | (none)                                                      | TCP |
| 0x02 | Ping        | `u32 nonce`                                                 | TCP |
| 0x10 | MouseMove   | `i16 dx`, `i16 dy` (pixels, +x right, +y down)              | UDP or TCP |
| 0x11 | MouseButton | `u8 button`, `bool pressed`                                 | TCP |
| 0x12 | Scroll      | `i16 dx`, `i16 dy` (120 = one notch, +y up, +x right)       | UDP or TCP |
| 0x20 | Key         | `u16 usage`, `bool pressed`                                 | TCP |
| 0x21 | Text        | `str text`                                                  | TCP |
| 0x30 | Gamepad     | `u16 buttons`, `i16 lx, ly, rx, ry`, `u8 lt, rt`             | UDP or TCP |

- **Mouse buttons:** `0` left, `1` right, `2` middle, `3` back, `4` forward. The phone
  handles pointer acceleration and scroll direction, and the server applies values
  exactly as sent.
- **Key** presses or releases one key. `usage` is a USB HID Keyboard-page usage ID, a
  physical key position:
  - `0x04` A, `0x28` Enter, `0x29` Esc, `0x2A` Backspace
  - `0x4F`–`0x52` arrows, `0x3A`–`0x45` F1–F12
  - `0xE0`–`0xE7` modifiers (L Ctrl, L Shift, L Alt, L Super, then the right-hand ones)

  The full list is in `crates/protocol/src/keys.rs`, and unknown usages are ignored.
- **Text** types characters: `\n` presses Enter and `\t` presses Tab. Keys held with
  Key still apply, so Key(Ctrl down), Text("c"), Key(Ctrl up) is Ctrl+C. Split text
  longer than 255 bytes at character boundaries.
  - Windows types with the foreground window's keyboard layout, and sends the character
    directly when no key types it.
  - Linux on KDE Plasma types with the desktop's layouts. It uses the active layout
    when that has the character, otherwise it switches to another configured layout for
    that character and back. Other Linux desktops assume US. Characters no layout has
    are skipped.
- **Gamepad** is the full state of a virtual Xbox 360 controller.
  - The first one plugs a controller into the PC, and each session gets its own.
  - Button bits are the same as XInput's: `0x0001`–`0x0008` D-pad up, down, left, right;
    `0x0010` Start, `0x0020` Back, `0x0040` L3, `0x0080` R3, `0x0100` LB, `0x0200` RB,
    `0x0400` Guide; `0x1000` A, `0x2000` B, `0x4000` X, `0x8000` Y.
  - Sticks range from -32768 to 32767, with +y **up**. Triggers range from 0 to 255.
  - Send the state on change and at least every 100 ms. The server centers a controller
    that's silent for 1 s.
  - Send a neutral state over TCP when leaving the controller screen.

### PC → phone

| Type | Name      | Fields after the type byte                                       |
|------|-----------|------------------------------------------------------------------|
| 0x84 | Challenge | `id server_id`, `nonce` (plaintext)                              |
| 0x83 | Reject    | `u8 reason`: `2` version mismatch, `3` protocol error, `4` unknown device, `5` not pairing (plaintext) |
| 0x85 | Paired    | `id device_id`, `secret`                                         |
| 0x81 | Welcome   | `u16 version`, `u64 session_id`, `u16 udp_port`, `str server_name` |
| 0x82 | Pong      | `u32 nonce` (copied from the Ping)                               |
| 0x86 | Rumble    | `u8 strong`, `u8 weak` (0–255 each; `0, 0` stops)                |
| 0x87 | ActiveApp | `str name`                                                       |

- **Rumble** is the game's force feedback on this session's controller: the strong
  (low-frequency) and weak (high-frequency) motor. The server sends it on every change.
  The phone vibrates until the next Rumble, so a `0, 0` always follows.
- **ActiveApp** names the app in front on the PC, sent after Welcome and whenever it
  changes, for per-app layouts. On KDE it's the window's app id (`firefox`,
  `steam_app_1245620`), and on Windows the program name without `.exe` (`chrome`).
  Servers that can't tell never send it.

## Example bytes

```
Hello {v5, pair, device 0…0, nonce 11…11, "P"}
  01 00 05 02 [16 × 00] [16 × 11] 01 50
UDP header, session 0x0102030405060708, counter 3
  52 50 01 02 03 04 05 06 07 08 00 00 00 00 00 00 00 03
Discovery reply {v5, id EE…EE, port 47800, "pc"}
  52 44 52 31 00 05 [16 × EE] BA B8 02 70 63
MouseMove {dx: 1, dy: -2}   10 00 01 FF FE
Key {A, pressed}            20 00 04 01
Text {"hi"}                 21 02 68 69
Rumble {200, 10}            86 C8 0A
```

Crypto test vectors (secret `07`×32, client nonce `01`×16, server nonce `02`×16, server
id `03`×16, connect) are in `crypto.rs` → `known_vectors`.
