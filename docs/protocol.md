# RemotePad protocol, version 3

The reference implementation is `crates/protocol/src/lib.rs`. Its test
`known_byte_layout` pins example bytes, so use it to check other implementations (the
Android app).

All integers are **big-endian**, which is Java's `ByteBuffer` default.
Strings are `[u8 length][UTF-8 bytes]`, at most 255 bytes.
Booleans are one byte, `0` or `1`. Any other value is an error.

## Connection flow

```
phone                                   PC (port 47800, TCP + UDP)
  │── TCP connect ───────────────────────►│
  │── Hello {version, token, name} ──────►│  token check
  │◄──────── Welcome {session_id, udp} ───│  (or Reject, then close)
  │                                        │
  │── UDP: MouseMove / Scroll ───────────►│  many per second, loss is OK
  │── TCP: MouseButton ──────────────────►│  must arrive
  │── TCP: Ping (every 1 s) ─────────────►│
  │◄─────────────────────────────── Pong ─│
```

- The server listens on the **same port number** for TCP and UDP (default 47800).
  `Welcome.udp_port` says where to send datagrams.
- The client must send something over TCP at least every **3 s** (send a `Ping` every
  1 s). Otherwise the server drops the session and **releases every button that
  session was holding**. A disconnect does the same.
- The server only accepts a session's datagrams from the IP address of that session's
  TCP connection.
- For now the token is printed by the server at startup. QR-code pairing comes in a
  later step.

## TCP frames

```
[u16 length][body]       length = body size, 1..=1024
```

## UDP datagrams

```
[u8 'R'][u8 'P'][u64 session_id][u32 seq][body]
```

Each datagram carries exactly one message body. `seq` goes up by 1 for every datagram
the client sends. Only `MouseMove`, `Scroll` and `Gamepad` are accepted over UDP.
Everything else must go over TCP, because a lost button release would leave a button
stuck down. Gamepad messages are full snapshots, so a lost one is replaced by the next.
The server drops a `Gamepad` datagram whose `seq` is older than the last one it applied,
so a late packet can't undo newer input.

## Message bodies

The first byte of a body is the message type.

### Client → server

| Type | Name        | Fields after the type byte                       | Transport |
|------|-------------|--------------------------------------------------|-----------|
| 0x01 | Hello       | `u16 version`, `str token`, `str device_name`    | TCP (first message) |
| 0x02 | Ping        | `u32 nonce`                                      | TCP |
| 0x10 | MouseMove   | `i16 dx`, `i16 dy` (pixels, +x right, +y down)   | UDP or TCP |
| 0x11 | MouseButton | `u8 button`, `bool pressed`                      | TCP |
| 0x12 | Scroll      | `i16 dx`, `i16 dy` (120 = one notch, +y = scroll up, +x = right) | UDP or TCP |
| 0x20 | Key         | `u16 usage`, `bool pressed`                      | TCP |
| 0x21 | Text        | `str text`                                       | TCP |
| 0x30 | Gamepad     | `u16 buttons`, `i16 lx`, `i16 ly`, `i16 rx`, `i16 ry`, `u8 lt`, `u8 rt` | UDP or TCP |

Mouse buttons: `0` left, `1` right, `2` middle, `3` back, `4` forward.

**Key** presses or releases one key. `usage` is a USB HID usage ID from the
Keyboard/Keypad page (0x07), so it names a physical key position: `0x04` A, `0x28`
Enter, `0x29` Esc, `0x2A` Backspace, `0x4F`–`0x52` arrows, `0x3A`–`0x45` F1–F12,
`0xE0`–`0xE7` modifiers (L Ctrl, L Shift, L Alt, L Super, then the right-hand ones).
The full list the server knows is in `crates/protocol/src/keys.rs`. Unknown usages are
ignored. Held keys are released if the session ends, like mouse buttons.

**Text** types characters. Use it for anything typed on the phone keyboard. `\n`
presses Enter and `\t` presses Tab. Modifiers held with Key still apply, so
Key(Ctrl down), Text("c"), Key(Ctrl up) is Ctrl+C. At most 255 bytes per message;
split longer text at character boundaries.

**Gamepad** is the complete state of a virtual Xbox 360 controller. The first one in a
session plugs a controller into the PC, and the controller is unplugged when the session
ends, so each connected phone is its own player.
- Button bits are the same as XInput's: `0x0001` D-pad up, `0x0002` down, `0x0004`
  left, `0x0008` right, `0x0010` Start, `0x0020` Back, `0x0040` L3, `0x0080` R3,
  `0x0100` LB, `0x0200` RB, `0x0400` Guide, `0x1000` A, `0x2000` B, `0x4000` X,
  `0x8000` Y.
- Sticks range from -32768 to 32767, with +x right and +y **up**.
- Triggers range from 0 to 255.
- While a controller is in use, send the state whenever it changes and at least every
  100 ms. If the server hears nothing for 1 s, it returns that controller to neutral.
- Send a neutral state over TCP when leaving the controller screen.

How the PC types text:
- **Windows** uses the foreground window's keyboard layout to find the key for each
  character, and sends the character directly when no key types it.
- **Linux** can only press keys, so it assumes the PC's active layout is US.
  Characters that aren't on a US keyboard are skipped for now.

The phone handles pointer acceleration, sensitivity and natural-scroll inversion. The
server applies the values exactly as sent. Scroll uses the 120-units-per-notch
convention shared by Windows (`WHEEL_DELTA`) and Linux (`REL_WHEEL_HI_RES`), so smooth
partial scrolling works on both.

### Server → client

| Type | Name    | Fields after the type byte                                      |
|------|---------|-----------------------------------------------------------------|
| 0x81 | Welcome | `u16 version`, `u64 session_id`, `u16 udp_port`, `str server_name` |
| 0x82 | Pong    | `u32 nonce` (copied from the Ping)                              |
| 0x83 | Reject  | `u8 reason`: `1` bad token, `2` version mismatch, `3` protocol error |

## Example bytes

```
MouseMove {dx: 1, dy: -2}            10 00 01 FF FE
Key {usage: 0x04 (A), pressed}       20 00 04 01
Text {"hi"}                          21 02 68 69
Gamepad {A + D-pad up, lx 1, ly -1, rx 256, lt 255}
  30 10 01 00 01 FF FF 01 00 00 00 FF 00
TCP frame around Ping {nonce: 9}     00 05 02 00 00 00 09
UDP Scroll {dy: 120}, session 0x0102030405060708, seq 3
  52 50 01 02 03 04 05 06 07 08 00 00 00 03 12 00 00 00 78
```
