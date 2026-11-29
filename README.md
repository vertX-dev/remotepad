# RemotePad

Use an Android phone as a touchpad, keyboard, custom button panel and gamepad for
your PC (Linux and Windows) over local Wi-Fi.

**Status:** steps 1–4 of the roadmap. The Android app works as a touchpad (move, tap to
click, two-finger scroll, hold-able mouse buttons), a keyboard (phone keyboard typing,
special keys, sticky modifiers, shortcuts), an Xbox 360 controller, and custom layouts
of buttons, sticks and touchpads that you arrange yourself. The PC server turns that
into real mouse, keyboard and controller input.

## Layout

```
crates/protocol/     wire format shared by server and clients (spec: docs/protocol.md)
crates/server/       PC server: network + input injection
  src/input/linux.rs     uinput virtual mouse
  src/input/windows.rs   SendInput
crates/test-client/  stand-in for the phone, for testing the server
android/             Android app (Kotlin, Jetpack Compose)
  protocol/Protocol.kt   Kotlin port of the wire format
  net/RemoteClient.kt    TCP/UDP connection, heartbeat
  touchpad/              finger movement → pointer speed, acceleration, scroll
  keyboard/              phone-keyboard capture, sticky modifiers
  gamepad/               controller state streaming, sticks / D-pad / buttons
  layout/                custom layouts: model, templates, storage, input logic
  ui/                    screens: connect, touchpad, gamepad, layouts (list/player/editor)
docs/protocol.md     protocol spec both sides follow
```

## Android app

Open the `android/` folder in Android Studio and press Run with your phone plugged in
(USB debugging on). Or from a terminal:

```bash
cd android && ./gradlew installDebug
```

In the app, enter the address and token the server prints and tap Connect. Gestures:

- one finger: move the pointer, tap to left-click
- two fingers: scroll, tap to right-click
- three-finger tap: middle click
- the Left / Middle / Right buttons stay pressed while held. To drag, hold Left with
  your thumb and move with another finger.

Pointer speed, acceleration, scroll speed and natural scrolling are on the connect
screen.

Tap **Keyboard** for the phone keyboard plus a panel of keys it doesn't have:

- Esc, Tab, arrows, Home/End, Del. Hold an arrow to repeat it.
- **Ctrl / Alt / Shift / Win are sticky.** Tap once and the modifier applies to the
  next key or letter, so tap Ctrl then type `c` for Ctrl+C. Tap twice to lock it (🔒),
  and tap a third time to release.
- The scrolling row has Copy, Paste, Cut, Undo, Redo, Select all, Alt+Tab, PgUp/PgDn,
  F1–F12, PrtSc and more.
- ⌨ shows or hides the phone keyboard but keeps the panel. Back closes the panel.

A hardware keyboard paired with the phone works too.

Tap **Gamepad** for a landscape, full-screen Xbox controller:
- left stick and D-pad on the left; A/B/X/Y and right stick on the right
- LB/LT and RB/RT across the top, Back / Guide (⊙) / Start in the middle
- the sticks float: the stick centers wherever your thumb lands in its area
- you can slide across the D-pad and between A/B/X/Y; one thumb between two face
  buttons presses both
- triggers are on/off (fully pressed while touched)
- Back or "Touchpad" returns to the touchpad

### Custom layouts

Tap **Layouts** to build your own screens. Three ready-made ones are included:
**Shooter** (WASD stick, mouse-look area, Fire/Aim/Jump, number keys), **Xbox
controller** and **Media & slides**. **+ New** starts from any of them or from a blank
screen.

In the **editor** (landscape):
- **+ Add** places a button, stick, D-pad or touchpad area.
- Drag a control to move it, and drag the round handle to resize it. Everything snaps
  to an 8 dp grid.
- Tap a selected control again (or use **Settings**) to choose what it does:
  - **Button:** a key or combination such as Ctrl+Shift+T, a mouse button, a
    controller button or trigger, or text to type. It can be *hold* or *toggle* (tap on,
    tap off), rounded or circular.
  - **Stick:** controller left or right stick, mouse movement (with a speed setting),
    WASD or arrow keys. Diagonals press two keys.
  - **D-pad:** controller D-pad, arrow keys or WASD.
  - **Touchpad area:** a mouse touchpad, for example for mouse-look.
- **Done** (or Back) saves. **Discard** throws the changes away.

Layouts are stored on the phone. **More → Copy to clipboard** shares one as text, and
**Import** reads one from the clipboard. A layout only plugs a controller into the PC
if it uses controller sticks, buttons or the controller D-pad.

Each connected phone is its own controller, so two phones make two players. The PC
sees a wired Xbox 360 controller: on Linux through uinput (games, Steam and SDL
recognize it with no setup), on Windows through the
[ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) driver, which you need to
install once.

**Typing on Linux** assumes the PC's active layout is US. Characters that aren't on a
US keyboard (é, Cyrillic) are skipped for now. Switch the PC to the US layout while
typing from the phone. Windows has no such limit: it types with the layout of the
window you're typing into.

Tests run on the PC. To also check the app's network code against a running server:

```bash
cargo run -p remotepad-server -- --dry-run --token test
```

```bash
cd android && REMOTEPAD_SERVER=127.0.0.1:47800 REMOTEPAD_TOKEN=test ./gradlew :app:testDebugUnitTest
```

## Run it

```bash
cargo run --release -p remotepad-server
```

The server prints the address to connect to and a random token (use `--token` to fix
it). Then, from another terminal or another PC:

```bash
cargo run -p remotepad-test -- --token <TOKEN> circle       # mouse draws a circle
cargo run -p remotepad-test -- --token <TOKEN> ping         # round-trip latency
cargo run -p remotepad-test -- --token <TOKEN> click right
cargo run -p remotepad-test -- --token <TOKEN> scroll -3
cargo run -p remotepad-test -- --token <TOKEN> type "Hello!"
cargo run -p remotepad-test -- --token <TOKEN> key ctrl+shift+t
cargo run -p remotepad-test -- --token <TOKEN> stuck-test   # server must release button + key
cargo run -p remotepad-test -- --token <TOKEN> gamepad --edge-cases
```

Add `--host <PC IP>` when testing from another machine. Run the server with
`--dry-run` to log input instead of moving the real mouse.

## Linux setup

The server needs write access to `/dev/uinput`. Check with:

```bash
test -w /dev/uinput && echo ok
```

If that prints nothing, add a udev rule that gives the logged-in user access (the
same rule Steam and KDE Connect use):

```bash
echo 'KERNEL=="uinput", SUBSYSTEM=="misc", TAG+="uaccess", OPTIONS+="static_node=uinput"' | sudo tee /etc/udev/rules.d/60-remotepad-uinput.rules
sudo modprobe uinput && sudo udevadm control --reload && sudo udevadm trigger
```

uinput works below the display server, so X11 and Wayland behave the same.

If a firewall is running, open port 47800 for both TCP and UDP.

## Windows setup

Install Rust with the MSVC toolchain, then use the same `cargo run` commands. Allow the
server through Windows Firewall on private networks when asked. For the controller,
install the [ViGEmBus driver](https://github.com/nefarius/ViGEmBus/releases).

Windows blocks injected input into windows running as administrator (Task Manager,
installers, UAC prompts). To control those, run the server as administrator.

## How it works

- **TCP** carries the handshake, a heartbeat every second, and button presses, since
  those must arrive.
- **UDP** carries mouse movement and scroll, where a lost packet doesn't matter and
  waiting for a resend would only add lag.
- If a phone disconnects or stops sending heartbeats for 3 s, the server releases
  every button it was holding. Stopping the server does the same.

## Roadmap

1. ~~PC server + touchpad (mouse, clicks, scroll)~~ ← done
2. ~~Keyboard: typed text and special keys~~ ← done
3. ~~Virtual gamepad: Linux (uinput, shows up as an Xbox 360 pad), then Windows (ViGEmBus)~~ ← done
4. ~~Custom button layouts and profiles in the app~~ ← done
5. QR pairing, auto-discovery (mDNS), tray icon, start on boot
6. Polish: latency tuning, haptics, gyro aiming, per-game profiles
