# Third-party notices - WiFi Screen Streaming (Desktop)

WiFi Screen Streaming is licensed under the European Union Public Licence
1.2 (`LICENSE.md`). The program ships with the components below. Their
licence texts are in `src/main/resources/licenses/`, which the build puts
inside the program's jar (`licenses/` at its root), so every package carries
them.

## Shipped with the program

| Component | Version (build.gradle.kts) | Author | Licence | Used for |
| --------- | -------------------------- | ------ | ------- | -------- |
| Bouncy Castle `bcprov-jdk18on` | 1.87 | The Legion of the Bouncy Castle Inc. | MIT (`BouncyCastle.txt`) | X25519, Ed25519, J-PAKE, ChaCha20-Poly1305, HKDF |
| Compose Multiplatform (runtime, UI, foundation, Material 3) | plugin 1.12.2, material3 1.12.0-alpha03 | JetBrains, Google / AOSP | Apache-2.0 | the window |
| Material icons for Compose (material-icons-extended) | 1.7.3 | JetBrains, Google / AOSP | Apache-2.0 | the icons of the window |
| Skiko, with Skia inside | through Compose | JetBrains; Google | Apache-2.0; Skia: BSD-3-Clause (`Skia-BSD-3-Clause.txt`) | drawing the window |
| AndroidX libraries used by Compose (collection, lifecycle, annotation, ...) | through Compose | Google / AOSP | Apache-2.0 | - |
| Kotlin standard library, kotlinx.coroutines (core, swing) | 2.4.20, 1.10.2 | JetBrains | Apache-2.0 | the language runtime; the Swing module runs the window's coroutines on the event thread |
| JavaCV, JavaCPP | 1.5.14 | Samuel Audet (Bytedeco) | Apache-2.0 (dual licensed with GPLv2 + Classpath Exception; used here under Apache-2.0) | the bridge to FFmpeg |
| FFmpeg, as built by the JavaCPP Presets (`org.bytedeco:ffmpeg`) | 8.1.2-1.5.14 | the FFmpeg developers; Bytedeco | LGPL-2.1-or-later (`LGPL-2.1.txt`); with `-Pgpl=true`: GPL-2.0-or-later (`GPL-2.0.txt`), and the whole program is then under the GPL | capture on Windows and macOS, video encoders and decoders, scaling, Opus |
| JmDNS | 3.5.9 | the JmDNS authors | Apache-2.0 | the mDNS announcement on the local network |
| SLF4J no-op binding | 2.0.17 | QOS.ch | MIT (`SLF4J.txt`) | makes sure JmDNS logs nothing |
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
| libsecret (optional) | LGPL-2.1-or-later | the key of this PC sealed in the Secret Service |
| PulseAudio client libraries (`libpulse`, `libpulse-simple`), or PipeWire's | LGPL-2.1-or-later | the sound of this PC on Linux |
| Windows: WASAPI, DPAPI, SendInput; macOS: ScreenCaptureKit, Keychain, CoreGraphics | system | sound, key at rest, typing |

## Licence texts

- Apache License 2.0: `src/main/resources/licenses/Apache-2.0.txt`
- MIT (Bouncy Castle): `src/main/resources/licenses/BouncyCastle.txt`
- MIT (SLF4J): `src/main/resources/licenses/SLF4J.txt`
- BSD-3-Clause (Skia): `src/main/resources/licenses/Skia-BSD-3-Clause.txt`
- LGPL 2.1 (FFmpeg): `src/main/resources/licenses/LGPL-2.1.txt`
- GPL 2.0 (FFmpeg with `-Pgpl=true`): `src/main/resources/licenses/GPL-2.0.txt`
- EUPL 1.2 (this program): `LICENSE.md`

Keeping this file true: a new dependency in `build.gradle.kts` goes into
the first table, and, if its licence is a new one, its text into
`src/main/resources/licenses/`.
