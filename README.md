# RemotePad

Use an Android phone as a touchpad, keyboard, custom button panel and gamepad for
your PC (Linux and Windows) over local Wi-Fi.

**Status:** step 1 of the roadmap. The PC server injects mouse movement, clicks and
scroll, and a PC test client stands in for the phone. The Android app comes next.

## Layout

```
crates/protocol/     wire format shared by server and clients (spec: docs/protocol.md)
crates/server/       PC server: network + input injection
  src/input/linux.rs     uinput virtual mouse
  src/input/windows.rs   SendInput
crates/test-client/  stand-in for the phone, for testing the server
docs/protocol.md     protocol spec for the Android app to follow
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
cargo run -p remotepad-test -- --token <TOKEN> stuck-test   # server must release the button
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
server through Windows Firewall on private networks when asked.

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

1. ~~PC server + touchpad (mouse, clicks, scroll)~~ ← done, minus the phone app
2. Keyboard: typed text and special keys
3. Virtual gamepad: Linux (uinput, shows up as an Xbox 360 pad), then Windows (ViGEmBus)
4. Custom button layouts and profiles in the app
5. QR pairing, auto-discovery (mDNS), tray icon, start on boot
6. Polish: latency tuning, haptics, gyro aiming, per-game profiles
