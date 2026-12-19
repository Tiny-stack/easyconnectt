# PC Remote

Control your PC from your phone — move the cursor, click, scroll, type, send
files, and use it as a game controller with layouts you design. The phone pairs by **scanning a QR code** shown on the PC, so only your
device can connect (other phones on the same Wi-Fi are locked out).

![alt text](https://raw.githubusercontent.com/Tiny-stack/easyconnectt/refs/heads/main/logo.png)

## Components

| Folder | What it is | Stack |
|---|---|---|
| [PC_Server/](PC_Server/) | Desktop server that receives input & files | Java 21, JPMS module, Swing UI, `java.awt.Robot` |
| [Android_app/](Android_app/) | Phone app: QR scanner + touchpad | Kotlin, Jetpack Compose, ZXing |
| [PROTOCOL.md](PROTOCOL.md) | The wire protocol both sides implement | — |

## Features

- **Pointer control** — trackpad-style drag to move, tap / double-tap / hold for
  left / double / right click, scroll buttons.
- **Typing** — send text to the PC.
- **File transfer** — push a file from the phone into `~/PC Remote Files/`.
  Each side can set the largest file it will receive.
- **Browse PC files** — look through a folder on the PC from the phone and
  download files, or whole folders as a zip. Off until you turn it on in the PC
  window; the phone can only see the one folder you pick, and hidden files stay
  hidden unless you allow them.
- **Virtual controller** — built-in PS3, Xbox and keyboard + mouse layouts, or
  build your own from buttons, joysticks, touchpads and triggers mapped to
  keyboard, mouse or gamepad actions. See
  [docs/CONTROLLER_LAYOUTS.md](docs/CONTROLLER_LAYOUTS.md). Gamepad actions need
  a Linux PC; keyboard and mouse actions use `java.awt.Robot` elsewhere.
- **QR pairing** — connection is gated by a per-session token embedded in the QR.
- **Trusted devices** — scan once; the phone is remembered and the app reconnects automatically on launch.
- **Small builds** — PC ships a jlink'd runtime (~52 MB vs ~300 MB JDK); Android
  APK is R8-minified and resource-shrunk.

## How to run

### PC server
```bash
cd PC_Server
./gradlew run                 # from source
# or a self-contained build:
./gradlew jpackageImage       # build/jpackage/PCServer/bin/PCServer
```
A window shows the pairing QR. (Headless? it prints an ASCII QR instead.)

### Android app
```bash
cd Android_app
./gradlew :app:assembleRelease   # app/build/outputs/apk/release/
# install on a connected device:
./gradlew :app:installRelease
```
Open the app → **Scan QR to connect** → point at the PC window → control it.

> Both devices must be on the **same network**, and the PC firewall must allow
> the server's TCP port (default **5555**).

## Cross-platform builds

- **PC:** `jpackage` app-image works on Linux and Windows. For OS installers,
  change `--type` in `PC_Server/build.gradle` to `deb`/`rpm` (Linux) or
  `msi`/`exe` (Windows). Build on the target OS (jpackage isn't a cross-compiler).
- **Android:** the same APK runs on Linux-built and Windows-built machines; the
  Android toolchain is cross-platform.

## Roadmap

- Trusted-device management UI on the PC (revoke one phone; today it's all-or-nothing via `--forget-devices`).
- Auto-discovery (mDNS) so a saved PC is found even if its LAN IP changes.
- TLS / encrypted transport.
- Two-finger scroll gesture on the trackpad surface.


## License

This project is licensed under the MIT License. See the [LICENSE](LICENSE) file for details.
