# RemotePad

Use an Android phone as a touchpad, keyboard, custom button panel and gamepad for
your PC (Linux and Windows) over local Wi-Fi.

**Status:** steps 1–5 of the roadmap. The Android app works as a touchpad (move, tap to
click, two-finger scroll, hold-able mouse buttons), a keyboard (phone keyboard typing,
special keys, sticky modifiers, shortcuts), an Xbox 360 controller, and custom layouts
of buttons, sticks and touchpads that you arrange yourself. The PC server turns that
into real mouse, keyboard and controller input. Phones pair once with a QR code, find
the PC by themselves on any network, and everything they send is encrypted.

## Quick start

1. On the PC, start the server:

   ```bash
   cargo run --release -p remotepad-server
   ```

   The first time, no phone is paired yet, so it shows a **QR code** and a code like
   `ABCD-EFGH-JKLM-NPQR`.
2. In the app, tap **Scan QR code** and point the camera at it. With no camera handy,
   use **Enter code** and type the PC's address and the code instead.
3. That's it. From then on the phone finds the PC by itself on whatever network you're
   on (home Wi-Fi, your phone's hotspot) and connects. **Connect automatically** does
   it as soon as the PC shows up.

To pair another phone later, type `p` + Enter in the server's terminal, or pick
**Pair new phone…** from its tray icon, which shows the QR code as a web page.

## Layout

```
crates/protocol/     wire format shared by server and clients (spec: docs/protocol.md)
crates/server/       PC server
  src/session.rs         encrypted handshake (pair / connect), input
  src/store.rs           server id + paired phones (~/.config/remotepad)
  src/pairing.rs         pairing codes, QR in the terminal and as a web page
  src/tray.rs            tray icon (KDE/StatusNotifier on Linux, notification area on Windows)
  src/autostart.rs       start at login
  src/input/linux.rs     uinput mouse, keyboard, Xbox 360 pads
  src/input/windows.rs   SendInput, ViGEm pads
crates/test-client/  stand-in for the phone, for testing the server
android/             Android app (Kotlin, Jetpack Compose)
  protocol/              Kotlin port of the wire format and crypto
  net/                   encrypted connection, discovery, pairing, paired PCs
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

Pair as in the quick start. Your PCs are listed on the first screen with a green dot
when they're on the network; PCs that answer but aren't paired yet are listed with a
**Pair** button. Touchpad gestures:

- one finger: move the pointer, tap to left-click
- two fingers: scroll, tap to right-click
- the **scroll strip** beside the touchpad: drag it with one finger to scroll. Flick it
  and it keeps gliding until you touch it again. Turn it off in Settings → Touchpad.
- three-finger tap: middle click
- the Left / Middle / Right buttons stay pressed while held. To drag, hold Left with
  your thumb and move with another finger.

**Settings** (on the first screen and in Layouts) has three tabs:
- **Touchpad:** pointer speed, acceleration, scroll speed, natural scrolling.
- **Keybinds:** **By action** lists your named actions (see *Action name* below) with
  their keys, and **Change** sets new keys for that action in every layout. **By key**
  lists every keyboard key your layouts press, with where it's used. **Change**
  replaces a key in all layouts, or only the ones you tick. It works inside combos (C → V
  turns Ctrl+C into Ctrl+V), in custom stick zones and D-pads. A WASD or arrow-key stick
  or D-pad becomes its custom-keys equivalent, so it keeps working the same.
- **General:** connect automatically, a master switch for vibration, low-latency touch,
  rumble from games, and per-app layouts.

**Latency:** tap the ms reading (touchpad, gamepad or layout screen) for a live graph of
the round trip to the PC, with the typical value, spikes (95th percentile), jitter, and
tips if it's slow. The phone pings 4× a second while it's open. What's done to keep
latency low:
- **Low-latency touch** (on by default): Android normally hands touches to apps once per
  screen frame; this delivers each one as soon as the screen reports it, up to a frame
  (8–16 ms) sooner.
- Wi-Fi low-latency mode while connected, so the phone's Wi-Fi doesn't nap between
  packets, which causes lag spikes.
- No Nagle buffering on the TCP connection, and movement and the controller go over UDP,
  where nothing waits for a lost packet.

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

Tap **Layouts** to build your own screens. Ready-made ones are included:
**Shooter** (WASD stick, mouse-look area, Fire/Aim/Jump, number keys, ⌨ for chat), **Xbox
controller** (with analog triggers), **Media & slides**, and the vertical **Vertical
remote** (touchpad, arrows, Back/Select, volume, Alt+Tab). **+ New** starts from any of them
or from a blank screen, landscape or vertical.

A layout is landscape or **vertical** (portrait). The player and editor turn the screen to
match. Layouts (and the gamepad) stay clear of the camera cutout and of the system bars,
even while the bars are hidden, so a swipe that brings them back never covers a control. **More → Make vertical / Make horizontal** flips an existing layout; controls keep
their relative positions, so you'll probably want to tidy it up in the editor.

In the **editor**:
- **+ Add** places a button, stick, D-pad, touchpad area, analog trigger, gyro aim or
  scroll strip.
- Drag a control to move it, and drag the round handle to resize it. Everything snaps
  to an 8 dp grid. While dragging, pink **snap guides** appear when the selection's edge or
  middle lines up with another control's edge or middle, or with the middle of the
  screen, and it snaps exactly into line.
- **Undo / Redo** (↶ ↷) step back and forward through every change: moves, resizes,
  settings, adds and deletes.
- **Selecting several:** drag across the empty grid to select every control the
  rectangle touches, or turn on **Select many** and tap controls to add or remove them.
  Dragging any selected control moves the whole selection. **Duplicate** and **Delete**
  work on the whole selection.
- **Copy / Paste** moves controls between layouts: select, **Copy**, open another layout
  in the editor, **Paste**. Pasted controls keep their size on screen (so landscape
  controls fit a vertical layout), shrink together if they don't fit, and keep their
  settings and groups.
- **Arrange** opens a panel beside the canvas (⇄ moves it to the other side):
  - a pad that nudges the selection by one grid step, or by 1 dp (tap the middle to
    switch). Hold an arrow to keep moving. The header shows position and size in dp.
  - **Align:** left, center, right, top, middle, bottom. One control (or group) lines
    up with the screen edge or middle; several line up with each other.
  - **Center on screen** across or up–down, moving the selection as one block.
  - **Space evenly** (three or more): equal gaps, keeping the outer ones in place.
  - **Same size** as the control you tapped last: width, height or both.
  - **Group / Ungroup:** grouped controls are selected, moved and aligned as one unit.
    Tap a grouped control once to select the group, again to open that control's
    settings. A dashed outline marks a selected group.
- Tap a selected control again (or use **Settings**) to open its settings. Categories
  run down the left (Action, Mode, Zones, Lock points, Feel, Look...). Lists such as a
  stick's zones or lock points get their own side list, so you switch between them
  instead of scrolling. The key picker has a tab per key group. What each control can
  do:
  - **Button:** a key or combination such as Ctrl+Shift+T, a mouse button, a
    controller button or trigger, text to type, or **Phone keyboard**, which shows the
    phone keyboard over the layout so you can type to the PC. It can be *hold* or
    *toggle* (tap on, tap off), rounded or circular.
  - **Action name** (buttons and custom stick zones, optional): a name such as *Jump* or
    *Reload*. Named actions are listed in **Settings → Keybinds → By action**, where you
    change their keys across all layouts at once.
  - **Stick:** controller left or right stick, mouse movement (with a speed setting),
    WASD, arrow keys, or **Custom keys**. The center either follows your thumb or is
    fixed in the middle of the area.
    - **Custom keys** are built from *zones*. Each zone is a slice of the circle with its
      own key or combination, a direction, a width and a push-distance range. You can
      have any number of zones, and where zones overlap, both zones' keys are held. Presets: 4 (WASD), 8 (numpad
      directions), 3, 2 ↔, 2 ↕, and Walk / run (inner ring WASD, outer ring Shift+WASD).
    - **Lock points** work with any stick. Dragging near one snaps the knob to it, and
      letting go there keeps the stick locked (keys or stick held) until you touch it
      again, for example to auto-run.
  - **D-pad:** controller D-pad, arrow keys, WASD, or **custom keys** (pick each of
    the four).
  - **Analog trigger:** a bar for LT or RT, in one of two modes:
    - **Finger position:** the further your finger is along it in the pull direction
      (down, up, left or right), the harder the trigger presses, from 0 to 100%. There's a
      small dead zone at the start and a full press near the end.
    - **Hold to charge:** touch anywhere and hold; the press builds up over the **time to
      charge**. Let go and it holds for the **wait before dropping**, then falls back over
      the **time to drop**. Touching again before it's empty charges on from there. Each
      time is 0–3 s (0 = at once).
  - **Gyro aim:** while you hold it (or after a tap, in toggle mode, or always), turning
    the phone moves the mouse, the right stick or the left stick. Settings: speed,
    inverting either axis, and *steering* (left/right from tilting the phone like a wheel
    instead of turning it).
  - **Feel (every control):** vibration Off, Light, Medium or Strong, a length (a short
    click up to a long buzz) and a "Try it" button. New buttons start with vibration off;
    other controls start on Light. Buttons vibrate on press (optionally on release too), D-pads on direction
    change, key sticks when a key goes down, triggers on touch and on reaching a full
    press, and touchpad areas on taps. Analog triggers can also **pulse while pressing**:
    a pulse each time the press passes another of up to 10 steps, stronger the harder it's pressed.
  - **Touchpad area:** a mouse touchpad, for example for mouse-look.
  - **Scroll strip:** drag with one finger to turn the mouse wheel, up and down or
    sideways, with its own speed. A flick keeps scrolling until you touch it again
    (can be turned off), and it can tick once per wheel notch.
- **Done** (or Back) saves. **Discard** throws the changes away.

Layouts are stored on the phone. **More → Copy to clipboard** shares one as text, and
**Import** reads one from the clipboard.

**Per-app layouts:** **More → Auto-open for apps…** links a layout to PC apps (tap *Add
"…" (in front now)* while the app is in front, or type its name). When that app comes to
the front on the PC, the phone opens the layout (not while you're editing a layout or in
Settings). Turn it off in **Settings → General**. This
needs KDE Plasma (the server loads a tiny KWin script) or Windows.

**Game rumble:** when a game vibrates the virtual controller, the phone vibrates with it
(strong and weak motors mixed). Turn it off in **Settings → General → Rumble from
games**. A layout only plugs a controller into the PC
if it uses controller sticks, buttons or the controller D-pad.

Each connected phone is its own controller, so two phones make two players. The PC
sees a wired Xbox 360 controller: on Linux through uinput (games, Steam and SDL
recognize it with no setup), on Windows through the
[ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) driver, which you need to
install once.

**Typing on Linux** uses your keyboard layouts on KDE Plasma. Text is typed with the
active layout where it can. A character only another configured layout has (Cyrillic
while English is active, say) briefly switches to that layout and back, so you can type
in any of your layouts without switching on the PC. Other desktops assume the US layout
and skip characters that aren't on it. Windows types with the layout of the window you're
typing into.

## The server

```bash
cargo run --release -p remotepad-server               # run (tray icon + terminal)
cargo run --release -p remotepad-server -- devices    # list paired phones
cargo run --release -p remotepad-server -- unpair A35 # forget a phone (name or id)
cargo run --release -p remotepad-server -- autostart on   # start at login (off / status)
```

- **While it runs:** `p` + Enter opens pairing for 5 minutes, `d` lists paired phones,
  and `q` quits. The tray icon shows who's connected and offers **Pair new phone…**,
  **Start at login** and **Quit**.
- **Where things are kept:** the server's id and the paired phones live in
  `~/.config/remotepad` (or `%APPDATA%\remotepad`), readable only by you. Unpairing
  takes effect at once, even while the server runs.
- **Useful options:** `--dry-run` logs input instead of injecting it. `--no-tray` runs
  without the tray icon. `--pair` opens pairing at startup, which happens by itself
  while no phone is paired. `--config-dir` uses another folder.

**Security:**
- **Pairing:** the code is 80 random bits, works once, expires after 5 minutes, and
  pairing closes after 5 wrong tries. Pairing gives the phone its own 256-bit secret.
- **Encryption:** every later connection derives fresh AES-256-GCM keys from that
  secret, so everything you type travels encrypted and can't be tampered with.
- **Discovery:** answers reveal only the PC's name and id.

### Test client

`remotepad-test` stands in for the phone:

```bash
cargo run -p remotepad-test -- discover                       # list servers on the network
cargo run -p remotepad-test -- --host 127.0.0.1 pair ABCD-EFGH-JKLM-NPQR
cargo run -p remotepad-test -- circle                         # mouse draws a circle
cargo run -p remotepad-test -- ping                           # round-trip latency
cargo run -p remotepad-test -- type "Hello!"
cargo run -p remotepad-test -- key ctrl+shift+t
cargo run -p remotepad-test -- stuck-test                     # server must release button + key
cargo run -p remotepad-test -- gamepad --edge-cases
```

It saves its pairing in `remotepad-test-creds.json` (`--creds` to change). For a
throwaway server that doesn't touch your real pairings:

```bash
cargo run -p remotepad-server -- --dry-run --no-tray --config-dir /tmp/rp
```

The app's network code can be tested against such a server too, using the code it
logs:

```bash
cd android && REMOTEPAD_SERVER=127.0.0.1:47800 REMOTEPAD_PAIR_CODE=ABCD-EFGH-JKLM-NPQR ./gradlew :app:testDebugUnitTest
```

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

Building the server needs libxkbcommon (for typing with your keyboard layouts). Every
desktop has it installed; on a bare system install `libxkbcommon` (Arch, Fedora:
`libxkbcommon-devel`) or `libxkbcommon-dev` (Debian, Ubuntu).

If a firewall is running, open port 47800 for both TCP and UDP.

## Windows setup

Install Rust with the MSVC toolchain, then use the same `cargo run` commands. Allow the
server through Windows Firewall on private networks when asked. For the controller,
install the [ViGEmBus driver](https://github.com/nefarius/ViGEmBus/releases).

Windows blocks injected input into windows running as administrator (Task Manager,
installers, UAC prompts). To control those, run the server as administrator.

## How it works

- **Discovery:** the phone broadcasts a small query on every network interface (and to
  addresses that worked before). Servers answer with their name and id, and the phone
  connects to the one it's paired with, wherever it is now.
- **TCP** carries the encrypted handshake, a heartbeat every second, and button and key
  presses, since those must arrive.
- **UDP** carries mouse movement, scroll and the controller, where a lost packet doesn't
  matter and waiting for a resend would only add lag. Datagrams are encrypted too, and
  replayed ones are dropped.
- If a phone disconnects or stops sending heartbeats for 3 s, the server releases
  every button it was holding. Stopping the server does the same.

## Roadmap

1. ~~PC server + touchpad (mouse, clicks, scroll)~~ ← done
2. ~~Keyboard: typed text and special keys~~ ← done
3. ~~Virtual gamepad: Linux (uinput, shows up as an Xbox 360 pad), then Windows (ViGEmBus)~~ ← done
4. ~~Custom button layouts and profiles in the app~~ ← done
5. ~~QR pairing, auto-discovery, encryption, tray icon, start at login~~ ← done
6. Polish: ~~analog triggers, per-control vibration, keybinds and named actions, tabbed
   control settings, undo/redo, gyro aiming, game rumble on the phone, per-app layouts,
   vertical layouts, any keyboard layout on Linux (KDE), latency tuning and display,
   arrange tools, snap guides, copy/paste between layouts, charge-mode triggers~~ ← done
