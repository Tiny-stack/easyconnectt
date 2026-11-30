# Virtual controller layouts

The phone app can act as a game controller. A **layout** is a set of controls
placed on the screen, stored as one `.json` file.

## Using it

Open **Game controller & custom layouts** (or **Controller layouts** before
pairing — you can build layouts while disconnected).

- **▶ Play** opens a layout full screen.
- **🔒 Lock** (while playing) stops the notification bar, Home and Recents from
  opening when a thumb strays to an edge. It uses Android's screen pinning, so
  Android asks you to confirm. **Hold to unlock** releases it.
- **Customise** copies a built-in layout so you can change it; **Edit** changes
  one of your own; **＋ New layout** starts empty.
- In edit mode, **＋ Add** places a button, joystick, touchpad or trigger. Drag a
  control to move it, drag the blue handle to resize it, and use **Properties**
  for its binding, label, size, shape, colour and opacity. Nothing is written
  until **Save**.
- **⋮ → Export .json** and **Import .json** copy layouts to and from the phone's
  storage, for backup or sharing. Importing always adds a new layout.

Your layouts live in the app's private storage (`files/layouts/<id>.json`); the
built-ins ship in
[assets/layouts/](../Android_app/app/src/main/assets/layouts/).

## Controls

| Type       | Can drive |
|------------|-----------|
| `button`   | A key or key combination, mouse button, mouse wheel (repeats), gamepad button or trigger. Optional **toggle** (tap to hold, tap to release). A finger can slide from one button to another, and one placed between two close buttons presses both (not for toggle buttons). |
| `joystick` | A gamepad stick, the mouse pointer, or four actions by direction (WASD, arrows, D-pad, custom; diagonals press two). |
| `touchpad` | The mouse (tap action, two fingers scroll), or a gamepad stick driven by swipe speed. |
| `trigger`  | Usually a gamepad L2/R2. **Analog**: slide up to pull further. |

## Background image

In the editor, tap **Background**, pick a photo, then drag and pinch it under
the frame, which has the shape of your screen. **Use image** applies it and
**Save** keeps it. Tap **Background** again to change or remove it. Built-in
layouts are read only, so customise a copy first.

The cropped image is stored inside the layout file, so export, import and
duplicate include it. On a screen of a different shape, or after switching
orientation, it is scaled to fill and the overflow is trimmed from the edges.

## What the PC needs

| Actions                  | Linux server       | Windows server     |
|--------------------------|--------------------|--------------------|
| Keyboard, mouse          | yes                | yes (AWT `Robot`)  |
| Media keys, side-scroll  | yes (uinput)       | no                 |
| Gamepad                  | yes (uinput)       | no                 |

Linux needs write access to `/dev/uinput` (the same requirement as the mouse).
The PC server must be new enough to advertise the `keys` / `gamepad`
capabilities; the app shows a warning otherwise.

## File format (version 1)

```json
{
  "format": "pcremote-layout",
  "version": 1,
  "id": "my-layout",
  "name": "My layout",
  "orientation": "landscape",
  "controls": [
    {
      "id": "jump",
      "type": "button",
      "label": "Jump",
      "anchor": "right",
      "x": 0.2,
      "y": 0.8,
      "width": 0.17,
      "height": 0.17,
      "shape": "circle",
      "color": "#6C8CFF",
      "opacity": 0.85,
      "action": { "type": "key", "keys": ["SPACE"] },
      "toggle": false
    }
  ]
}
```

### Position and size

The **unit** is the screen's shorter side (its height in landscape).

| Field             | Meaning |
|-------------------|---------|
| `anchor`          | `left`, `center` or `right` — the edge `x` is measured from. |
| `x`               | Distance of the control's **centre** from the anchor, in units: inward from `left`/`right`; signed from `center`. |
| `y`               | Vertical centre, as a fraction `0..1` of the screen height. |
| `width`, `height` | Size in units (`width` ≤ 2.4, `height` ≤ 1.0, both ≥ 0.06). |

This keeps circles round and keeps thumb clusters at the same distance from
their edge on phones of different aspect ratios. The editor picks the anchor
from where you drop a control.

Controls are drawn in list order, so **later ones are on top** and receive the
touch where they overlap.

### Common fields

`id` (unique within the file), `type`, `label` (empty = automatic), the geometry
above, `shape` (`circle` | `rounded`), `color` (`#RRGGBB`), `opacity`
(`0.15..1`).

### Per type

| `type`     | Fields |
|------------|--------|
| `button`   | `action`, `toggle` (bool) |
| `joystick` | `deadzone` (`0..0.6`) and `mode`:<br>`"gamepad"` + `side`<br>`"mouse"` + `speed` (`0.2..4`)<br>`"directions"` + actions `up`, `down`, `left`, `right` |
| `touchpad` | `sensitivity` (`0.2..5`) and `mode`:<br>`"mouse"` + `tap` (action)<br>`"gamepad"` + `side` |
| `trigger`  | `action`, `analog` (bool) |

`side` is `"L"` or `"R"`.

### Actions

| JSON | Does |
|------|------|
| `{"type":"none"}` | nothing |
| `{"type":"key","keys":["LCTRL","C"]}` | key or combination ([key names](../PROTOCOL.md#virtual-controller-commands-client--server-no-reply)) |
| `{"type":"mouse_button","button":"L"}` | `L`, `R`, `M`, `X1`, `X2` |
| `{"type":"mouse_scroll","direction":"up"}` | `up`, `down`, `left`, `right` |
| `{"type":"gamepad_button","button":"A"}` | `A B X Y LB RB BACK START GUIDE L3 R3 DPAD_UP DPAD_DOWN DPAD_LEFT DPAD_RIGHT` |
| `{"type":"gamepad_trigger","side":"L"}` | L2 / R2 |

### Background

The optional top-level `background` is a base64 JPEG or PNG (no `data:` prefix),
at most 1,500,000 characters. Apps without background support ignore it.

Importing rejects unknown types, keys and buttons with a message; out-of-range
numbers are clamped. A file may hold up to 100 controls.
