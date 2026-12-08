# Third-party notices - WiFi Screen Streaming (Desktop)

WiFi Screen Streaming is licensed under the European Union Public Licence
1.2 (`LICENSE.md`); its packages are a combined work with FFmpeg, under the
LGPL-3.0 or later (`src/main/resources/licenses/wifi-screen-streaming/NOTICE.txt`).

This page summarises. The complete, authoritative list, every component
with its version and the files of its licence texts, is
**`src/main/resources/licenses/README.txt`**; the texts are next to it, and
the build puts the folder inside the program's jar (`licenses/` at its
root), so every package carries them, readable in Settings > About. Every
text copied from another project is pinned by commit and SHA-256 in
`scripts/licence-copies.lock`; every jar and native file of the packages is
in `licence-inventory.lock`. The build checks both (`verifyLicenceCopies`,
`checkLicenceInventory`); `scripts/check-licence-copies.py --online` reads
every text upstream again, for each release.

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
| Skiko, with Skia inside | through Compose | JetBrains; Google | Apache-2.0; Skia: BSD-3-Clause (`skia/LICENSE.txt`), with the libraries built into it (`skia-libraries/`) | drawing the window |
| AndroidX libraries used by Compose (collection, lifecycle, annotation, ...) | through Compose | Google / AOSP | Apache-2.0 | - |
| Kotlin standard library, kotlinx.coroutines (core, swing) | 2.4.20, 1.10.2 | JetBrains | Apache-2.0 | the language runtime; the Swing module runs the window's coroutines on the event thread |
| JavaCV, JavaCPP | 1.5.14 | Samuel Audet (Bytedeco) | Apache-2.0 (dual licensed with GPLv2 + Classpath Exception; used here under Apache-2.0) | the bridge to FFmpeg |
| FFmpeg, as built by the JavaCPP Presets (`org.bytedeco:ffmpeg`) | 8.1.2-1.5.14 | the FFmpeg developers; Bytedeco | LGPL-3.0-or-later: the Presets configure it with `--enable-version3` (`ffmpeg/`); with `-Pgpl=true` (x264, x265): GPL-3.0-or-later, and the whole program is then distributed under the GPL-3.0 (EUPL Article 5) | capture on Windows and macOS, video encoders and decoders, scaling, Opus |
| Libraries built into that FFmpeg: zlib, LAME, Speex, Opus, opencore-amr, vo-amrwbenc, OpenSSL, OpenH264, libvpx, FreeType, HarfBuzz, libxml2, SRT, libwebp, libaom, SVT-AV1, zimg; on Windows mfx_dispatch and the GCC and mingw-w64 runtimes; on Linux alsa-lib and libva | as in `ffmpeg/cppbuild.sh` of the Presets 1.5.14 (each listed in `licenses/README.txt`) | their authors | zlib, LGPL-2.0-or-later, BSD-2/BSD-3/BSD-3-Clear, Apache-2.0, FTL, MIT, MPL-2.0, WTFPL, AOMedia Patent License 1.0, GCC Runtime Library Exception (`ffmpeg-libraries/`, `gcc/`, `mingw-w64/`) | inside FFmpeg |
| GCC runtime, mingw-w64 runtime (Windows: in `libwfss_host` and the program's own native libraries, built with MinGW-w64) | the toolchain used to build | the GCC and mingw-w64 developers | GPL-3.0 with the GCC Runtime Library Exception 3.1; ZPL-2.1, MIT, public domain (`gcc/`, `mingw-w64/`) | the runtime of the native libraries on Windows |
| JetBrains Runtime / OpenJDK (bundled in the packages) | 21 | JetBrains, Oracle and the OpenJDK contributors | GPL-2.0 with the Classpath Exception | the Java runtime; its own licence and notices are in the `legal/` folder of the bundled runtime |

FFmpeg is used as shared libraries loaded at run time (inside the
`org.bytedeco:ffmpeg-<platform>` jar), never linked into this program's own
code, as the LGPL allows; it can be replaced with another build of the same
version. Its complete Corresponding Source (FFmpeg, every library built into
it, and the Presets scripts that build them) is attached to every release
as `<name>-<version>-source.tar.xz` (`scripts/package-sources.sh`), next to
the packages. This program uses FFmpeg only for local capture and for
codecs: none of its network protocols is ever opened.

## Used from the system, not shipped

Linked dynamically or loaded at run time; they come with the operating
system and keep their own licences:

| Component | Licence | Used for |
| --------- | ------- | -------- |
| PipeWire (`libpipewire-0.3`) | MIT | the screen on Wayland |
| GLib / GIO, `gdbus` | LGPL-2.1-or-later | D-Bus calls to the desktop portal and notifications; on GNOME, reading the layout of the screens |
| `gdctl` (mutter, GNOME 47 or later) | GPL-2.0-or-later | run as a separate program for virtual screens on GNOME: sets the layout of the screens |
| libsecret (required on Linux) | LGPL-2.1-or-later | the key of the archive of WFSS in the Secret Service (section 6.2 of the specification) |
| PulseAudio client libraries (`libpulse`, `libpulse-simple`), or PipeWire's | LGPL-2.1-or-later | the sound of this PC on Linux |
| `kscreen-doctor` (libkscreen, KDE Plasma) | GPL-2.0-or-later | run as a separate program for virtual screens: reads and sets the layout of the screens |
| `bash` | GPL-3.0-or-later | run as a separate program: the guard that brings the physical screens back (virtual screens, Only WFSS) |
| The sans-serif font of the system (through the Java runtime and fontconfig: usually Noto Sans or DejaVu Sans on Linux) | the licence of that font (Noto: SIL OFL 1.1; DejaVu: Bitstream Vera licence) | drawn into the waiting cells of One each, inside the picture sent; no font file is shipped or copied |
| Windows: WASAPI, DPAPI, SendInput, GetLastInputInfo, netsh and PowerShell (only for the firewall, on request); macOS: ScreenCaptureKit, Keychain, CoreGraphics (events and their source), launchd (a launch agent, only when asked) | system | sound, the key of the archive, typing, the last input of the computer, opening at login |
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

All in `src/main/resources/licenses/`, indexed by its `README.txt` and
listed by its `files.txt`: the program's own (`wifi-screen-streaming/`),
FFmpeg's (`ffmpeg/`), the libraries built into it (`ffmpeg-libraries/`),
JavaCPP, JavaCV and the Presets, Kotlin, kotlinx.coroutines, ZXing, the
Apache License 2.0, Skia and the libraries built into it
(`skia-libraries/`), the GCC and mingw-w64 runtimes, and the WFSS bundle's
(`WFSS-MIT.txt`, `WFSS-THIRD-PARTY.txt`, copies of `wfss/LICENSE` and
`wfss/THIRD_PARTY_NOTICES.md`).

Keeping this file true: a new dependency in `build.gradle.kts` or in
`native/wfss-host/Cargo.toml` goes into the first table and into
`licenses/README.txt`; its licence text, copied from its repository at a
commit, into `src/main/resources/licenses/`, with its line in
`scripts/licence-copies.lock` and in `files.txt`; the build then asks for
its line in `licence-inventory.lock` (`-PwriteLicenceInventory=true`). A new
publication of the WFSS bundle replaces `wfss/`, `wfss.sha256` and the two
`WFSS-*.txt` copies together.
