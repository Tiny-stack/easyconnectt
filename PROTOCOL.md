# PC Remote — wire protocol

Shared contract between the PC server ([PC_Server/](PC_Server/)) and the Android
app ([Android_app/](Android_app/)). Keep both sides in sync with this file.

## Transport

Plain **TCP**. Control messages are UTF-8 **text lines** terminated by `\n`.
File transfer switches to raw bytes for exactly the declared length, then
returns to line mode on the same socket.

## Pairing

The PC shows a QR encoding:

```
tcr://<host>:<port>/<tokenHex>
```

- `host` / `port` — the server's LAN address (auto-detected site-local IPv4).
- `tokenHex` — a fresh random 128-bit secret, regenerated every server launch.

The phone scans it, connects, and must present the token. Any device that
didn't scan the QR has the wrong token and is rejected — so other phones on the
same Wi-Fi cannot control the PC.

## Handshake (version-negotiated)

```
client -> HELLO <tokenHex> [v<n>] [caps=a,b,…]
server -> OK v<n> caps=a,b,…   (token matches; session continues)
server -> DENIED               (wrong token; server closes the socket)
```

- Token comparison on the server is constant-time. The token is the **second
  whitespace field**; any trailing `v<n>` / `caps=…` fields are optional and are
  ignored by auth, so future clients can announce more without breaking older
  servers.
- The client treats **any reply starting with `OK`** as success and parses the
  version + comma-separated capabilities that follow. This is the forward-compat
  rule: a newer server advertising extra capabilities (e.g. `video`, `gamepad`)
  never looks "denied" to an older client — it just ignores caps it doesn't know.
- Current version is **`v4`**. Capabilities advertised today:
  - `input`, `file`, `push` — pointer/text input and file transfer both ways.
  - `maxfile` — [receive size limits](#receive-size-limits-and-computer-name).
  - `keys` — `KD` / `KU` / `RESET` and the `X1` / `X2` mouse buttons.
  - `hscroll` — horizontal scroll; only with the Linux uinput backend, since
    `java.awt.Robot` has no horizontal wheel.
  - `gamepad` — the virtual gamepad commands; only with the Linux uinput backend.

  Add new capability tokens here as features land, and gate optional features on
  the peer advertising them. (An older server treats an unknown mouse button as a
  **left** click, so the client must not send `X1`/`X2` without `keys`.)

> **Upgrade note:** the v0→v1 change to the handshake line requires the PC server
> and phone app to be rebuilt together. From v1 onward, version skew is graceful.

## Trusted devices (remember this phone)

The per-launch session token only works until the PC restarts. To reconnect
without rescanning, the phone asks to be remembered during its first pairing:

```
client -> HELLO <sessionToken> v3 trust
server -> OK v3 caps=… key=<deviceKey>     (128-bit, minted per phone)
```

- The phone stores `<deviceKey>` plus the PC's host/port, and on later launches
  sends `HELLO <deviceKey> v3`. The server accepts the session token **or** any
  trusted device key in that same field.
- Only a session-token login can mint a key (a device key can't create more),
  and data channels never do.
- The PC stores only a SHA-256 hash of each key, in
  `$XDG_CONFIG_HOME|~/.config|%APPDATA%/pcremote/trusted_devices` (mode 600).
- Revoke everything with `PCServer --forget-devices` (then restart the server);
  a phone presenting a revoked key gets `DENIED` and drops its saved key.
- Old servers ignore the extra `trust` field and never send `key=`, so the phone
  simply isn't remembered.

## Input commands (client → server, no reply)

| Line              | Action                                  |
|-------------------|-----------------------------------------|
| `M <dx> <dy>`     | Relative mouse move                     |
| `MA <x> <y>`      | Absolute mouse move                     |
| `C <btn>`         | Click (`btn` = `L` \| `R` \| `M` \| `X1` \| `X2`) |
| `DC <btn>`        | Double click                            |
| `DN <btn>`        | Button press (start drag)               |
| `UP <btn>`        | Button release (end drag)               |
| `SC <amount>`     | Scroll wheel (negative = up)            |
| `SCH <amount>`    | Horizontal scroll (negative = left) — only if server advertised `hscroll` |
| `K <text…>`       | Type unicode text (rest of the line)    |
| `PING`            | Server replies `PONG`                   |

## Virtual controller commands (client → server, no reply)

| Line                  | Action                                         | Needs     |
|-----------------------|------------------------------------------------|-----------|
| `KD <key>`            | Key press (stays down until `KU`)              | `keys`    |
| `KU <key>`            | Key release                                    | `keys`    |
| `RESET`               | Release everything this connection is holding  | `keys`    |
| `PAD <0\|1>`          | Unplug / plug the virtual gamepad              | `gamepad` |
| `GB <button> <0\|1>`  | Gamepad button release / press                 | `gamepad` |
| `GS <L\|R> <x> <y>`   | Stick position, `-32767..32767`, **+y = down** | `gamepad` |
| `GT <L\|R> <value>`   | Trigger, `0..255`                              | `gamepad` |

**Key names** (the table lives in
[KeyCodes.java](PC_Server/src/main/java/com/easyconnect/pcserver/input/KeyCodes.java),
mirrored by the app's `KeyCatalog.kt`; a unit test keeps them identical):
`A`–`Z`, `0`–`9`, `F1`–`F12`, `ESC TAB CAPSLOCK SPACE ENTER BACKSPACE`,
`LSHIFT RSHIFT LCTRL RCTRL LALT RALT LMETA RMETA MENU`,
`UP DOWN LEFT RIGHT INSERT DELETE HOME END PAGEUP PAGEDOWN`,
`PRINTSCREEN SCROLLLOCK PAUSE`,
`MINUS EQUALS LBRACKET RBRACKET BACKSLASH SEMICOLON APOSTROPHE GRAVE COMMA PERIOD SLASH`,
`NUM0`–`NUM9`, `NUMLOCK NUMADD NUMSUB NUMMUL NUMDIV NUMDOT NUMENTER`, and
(Linux only) `MUTE VOLUMEDOWN VOLUMEUP PLAYPAUSE NEXTTRACK PREVTRACK`.
They name physical keys on a US layout. Unknown names are ignored.

**Gamepad buttons:** `A B X Y LB RB BACK START GUIDE L3 R3 DPAD_UP DPAD_DOWN
DPAD_LEFT DPAD_RIGHT`. The virtual pad presents itself as an Xbox 360
controller; names are positional (`A` is the bottom face button).

**Nothing stays stuck.** The server tracks what each connection holds (keys,
mouse buttons, gamepad state) and releases it when the connection closes, when
the server stops, or when a client that is holding something has sent nothing for
12 s (the phone's `PING` every 5 s keeps a real hold alive). The gamepad is
unplugged when the last connection using it goes away.

## File transfer (client → server)

```
client -> FILE <sizeBytes> <nameUrlEncoded>
client -> <sizeBytes raw bytes>
server -> FILEOK <savedName>      (saved to ~/PC Remote Files/)
server -> FILEERR <reason>        (on failure; connection then dropped)
```

## Receive size limits and computer name

Each side may cap the size of file it accepts; by default neither does.

- The server's `OK` reply carries `name=<urlEncodedComputerName>`, which the app
  shows next to the PC's address, and `maxfile=<bytes>` when the PC has a limit.
  The app reads it from the upload connection's reply and doesn't send a larger
  file.
- The phone sends `MAXFILE <bytes>` (`0` = no limit) after connecting and when
  its setting changes, only to servers advertising the `maxfile` capability. The
  PC then refuses to push a larger file.
- The receiver enforces its limit too. A file over it is read and discarded, then
  answered with `FILEERR too-large` / `PUSHERR too-large`; the connection stays
  usable.

## Security notes / roadmap

- Current MVP is plaintext on the LAN, gated by the session token — enough to
  keep other devices out, but not encrypted.
- **Trusted devices (future):** persist the token (or a long-lived per-device
  key) on the phone so a paired device can auto-reconnect without rescanning.
- **Encryption (future):** wrap the socket in TLS, or do an ECDH handshake keyed
  by a secret embedded in the QR, to defend against a LAN eavesdropper.
