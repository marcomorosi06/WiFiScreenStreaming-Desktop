# Third-party notices - WiFi Screen Streaming (Desktop)

WiFi Screen Streaming is licensed under the European Union Public Licence
1.2 (`LICENSE.md`). The program ships with the components below. Their
licence texts are in `src/main/resources/licenses/`, which the build puts
inside the program's jar (`licenses/` at its root), so every package carries
them.

## Shipped with the program

| Component | Version (build.gradle.kts) | Author | Licence | Used for |
| --------- | -------------------------- | ------ | ------- | -------- |
| WFSS protocol library: `wfss-core`, `wfss-wire`, `wfas3-sys` (the bundle in `wfss/`, used unmodified) | 0.1.0, publication of 2 December 2026 (every file in `wfss.sha256`) | Marco Morosi | MIT (`WFSS-MIT.txt`) | WFSS, WFSS-control and WFAS v3: pairs, keys, handshake, records, media, control |
| WFAS v3 (draft 8) and its third-party primitives: HACL*, KaRaMeL headers, libcrux ML-KEM-768, fiat-crypto | in `wfss/crates/wfas3-sys/wfas-v3/` | Marco Morosi; the HACL* and KaRaMeL authors, Cryspen, the fiat-crypto authors | MIT, Apache-2.0, BSD-1-Clause, as its `NOTICE` says (all texts in `WFSS-THIRD-PARTY.txt`) | X25519, ML-KEM-768, ChaCha20-Poly1305, HKDF, the pairing of WFAS v3 |
| zeroize | 1.8.2 | the RustCrypto developers | Apache-2.0 OR MIT, used under MIT (`WFSS-THIRD-PARTY.txt`) | erasing secrets from memory |
| Unicode Character Database 18.0.0 (data, in the tables of `wfss-wire`) | 18.0.0 | Unicode, Inc. | Unicode License v3 (`WFSS-THIRD-PARTY.txt`) | the classes of TEXT of WFSS-control |
| Rust standard library (inside `libwfss_host`, built from `native/wfss-host`) | the Rust toolchain used to build, 1.97 or later | the Rust project developers | MIT OR Apache-2.0, used under Apache-2.0 (`Apache-2.0.txt`) | the runtime of the native protocol library |
| Compose Multiplatform (runtime, UI, foundation, Material 3) | plugin 1.12.2, material3 1.12.0-alpha03 | JetBrains, Google / AOSP | Apache-2.0 | the window |
| Material icons for Compose (material-icons-extended) | 1.7.3 | JetBrains, Google / AOSP | Apache-2.0 | the icons of the window |
| ZXing core (`com.google.zxing:core`) | 3.5.3 | the ZXing authors | Apache-2.0 (`Apache-2.0.txt`) | drawing the QR code of a pairing window, for a phone to scan; pure Java, no network |
| Skiko, with Skia inside | through Compose | JetBrains; Google | Apache-2.0; Skia: BSD-3-Clause (`Skia-BSD-3-Clause.txt`) | drawing the window |
| AndroidX libraries used by Compose (collection, lifecycle, annotation, ...) | through Compose | Google / AOSP | Apache-2.0 | - |
| Kotlin standard library, kotlinx.coroutines (core, swing) | 2.4.20, 1.10.2 | JetBrains | Apache-2.0 | the language runtime; the Swing module runs the window's coroutines on the event thread |
| JavaCV, JavaCPP | 1.5.14 | Samuel Audet (Bytedeco) | Apache-2.0 (dual licensed with GPLv2 + Classpath Exception; used here under Apache-2.0) | the bridge to FFmpeg |
| FFmpeg, as built by the JavaCPP Presets (`org.bytedeco:ffmpeg`) | 8.1.2-1.5.14 | the FFmpeg developers; Bytedeco | LGPL-2.1-or-later (`LGPL-2.1.txt`); with `-Pgpl=true`: GPL-2.0-or-later (`GPL-2.0.txt`), and the whole program is then under the GPL | capture on Windows and macOS, video encoders and decoders, scaling, Opus |
| JetBrains Runtime / OpenJDK (bundled in the packages) | 21 | JetBrains, Oracle and the OpenJDK contributors | GPL-2.0 with the Classpath Exception | the Java runtime; its own licence and notices are in the `legal/` folder of the bundled runtime |

FFmpeg is used as shared libraries loaded at run time (inside the
`org.bytedeco:ffmpeg-<platform>` jar), never linked into this program's own
code, as the LGPL allows; it can be replaced with another build of the same
version. Bytedeco's FFmpeg build also contains further libraries (codecs,
compression, TLS). Their names and licences are listed by the JavaCPP
Presets for FFmpeg project (github.com/bytedeco/javacpp-presets, folder
`ffmpeg`): check that list for the version above before distributing a
build. This program uses FFmpeg only for local capture and for codecs:
none of its network protocols is ever opened.

## Used from the system, not shipped

Linked dynamically or loaded at run time; they come with the operating
system and keep their own licences:

| Component | Licence | Used for |
| --------- | ------- | -------- |
| PipeWire (`libpipewire-0.3`) | MIT | the screen on Wayland |
| GLib / GIO | LGPL-2.1-or-later | D-Bus calls to the desktop portal and notifications |
| libsecret (required on Linux) | LGPL-2.1-or-later | the key of the archive of WFSS in the Secret Service (section 6.2 of the specification) |
| PulseAudio client libraries (`libpulse`, `libpulse-simple`), or PipeWire's | LGPL-2.1-or-later | the sound of this PC on Linux |
| `kscreen-doctor` (libkscreen, KDE Plasma) | GPL-2.0-or-later | run as a separate program for virtual screens: reads and sets the layout of the screens |
| `bash` | GPL-3.0-or-later | run as a separate program: the guard that brings the physical screens back (virtual screens, Only WFSS) |
| The sans-serif font of the system (through the Java runtime and fontconfig: usually Noto Sans or DejaVu Sans on Linux) | the licence of that font (Noto: SIL OFL 1.1; DejaVu: Bitstream Vera licence) | drawn into the waiting cells of One each, inside the picture sent; no font file is shipped or copied |
| Windows: WASAPI, DPAPI, SendInput; macOS: ScreenCaptureKit, Keychain, CoreGraphics | system | sound, the key of the archive, typing |
| Windows: user32 (EnumDisplayDevices, ChangeDisplaySettingsEx), `rundll32.exe` | system | new screens: reading and arranging the screens (`wfss_screens.dll`); the guard that puts them back if the program dies |
| Windows: `pnputil.exe`, `schtasks.exe`, `cmd.exe` (System32) | system | run with the permission of Windows: the Virtual Display Driver on at Start and off at Stop, a task that turns it off at every start of the PC, and Remove (device, package and task in one step) |
| Windows: winget (Windows Package Manager, App Installer) | MIT (Microsoft) | run as a separate program, only when the person presses Install or Remove for the Virtual Display Driver and says yes |

## Optional, installed by the person, not shipped

| Component | Author | Licence | Used for |
| --------- | ------ | ------- | -------- |
| Virtual Display Driver (github.com/VirtualDrivers/Virtual-Display-Driver) | the VirtualDrivers project and its contributors | MIT | Windows only: the new screens for the viewers |
| Virtual Driver Control (winget `VirtualDrivers.Virtual-Display-Driver`, github.com/VirtualDrivers/Virtual-Driver-Control) | the VirtualDrivers project and its contributors | MIT | Windows only: the project's app that installs and removes the driver |

The driver is not part of this program: no file of it is in the sources,
the jar or the packages, and it is never downloaded by the program on its
own. When the person asks for it (Share > This PC, Install the driver,
then Install in the question that explains it), the program runs winget,
which downloads the project's own app, Virtual Driver Control (VirtualDrivers,
MIT), from the winget source and checks its hash, and then opens that app:
the person presses Install there and Windows asks for the permission. By
installing, the person accepts the driver's MIT licence, as the question
says. The app stays in the profile of the user (winget adds its folder of
command aliases to PATH, as it does for every such package) and is removed
with winget after the driver is removed with Remove. Before opening the app, the program
checks with Windows (WinVerifyTrust) that its signature is valid and of
SignPath Foundation, which signs the project's builds. The
program talks to the driver only through the driver's own named pipe
(`MTTVirtualDisplayPipe`), with two commands: `PING` and `SETDISPLAYCOUNT`;
no code of the driver is copied or linked. It can be removed with Remove
on the same page (which opens Virtual Driver Control for Uninstall).

## Licence texts

- Apache License 2.0: `src/main/resources/licenses/Apache-2.0.txt`
- MIT (the WFSS protocol library): `src/main/resources/licenses/WFSS-MIT.txt`, a copy of `wfss/LICENSE`
- The third-party notices of the WFSS protocol library, with the full texts
  of WFAS v3, HACL*, KaRaMeL, libcrux, fiat-crypto (MIT, Apache-2.0,
  BSD-1-Clause), zeroize (MIT) and the Unicode License v3:
  `src/main/resources/licenses/WFSS-THIRD-PARTY.txt`, a copy of
  `wfss/THIRD_PARTY_NOTICES.md`
- BSD-3-Clause (Skia): `src/main/resources/licenses/Skia-BSD-3-Clause.txt`
- LGPL 2.1 (FFmpeg): `src/main/resources/licenses/LGPL-2.1.txt`
- GPL 2.0 (FFmpeg with `-Pgpl=true`): `src/main/resources/licenses/GPL-2.0.txt`
- EUPL 1.2 (this program): `LICENSE.md`

Keeping this file true: a new dependency in `build.gradle.kts` or in
`native/wfss-host/Cargo.toml` goes into the first table, and, if its
licence is a new one, its text into `src/main/resources/licenses/`. A new
publication of the WFSS bundle replaces `wfss/`, `wfss.sha256` and the two
`WFSS-*.txt` copies together.
