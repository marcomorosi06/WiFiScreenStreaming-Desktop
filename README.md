<h1 align="center">WiFi Screen Streaming (Desktop)</h1>

<p align="center">
  <a href="https://github.com/marcomorosi06/WiFiScreenStreaming-Desktop/releases"><img src="https://img.shields.io/badge/Available%20on-GitHub-181717?style=for-the-badge&logo=github" alt="Available on GitHub" /></a>
</p>

Turn your computer into a **wireless screen transmitter or receiver**.

This application allows you to send your PC's screen to any device on the same local network, or view the screen from another device. It is designed to work seamlessly with the Android version.

⚠️ **Note:** WiFi Screen Streaming is currently in **BETA**. Features may be incomplete or subject to change.

---

# 📸 Overview

*Work in progress. Screenshots coming soon!*

---

# ✨ Key Features

- **Server & Client Modes**
  Use the app to **send (Server)** or **receive (Client)** your screen.
- **Low Latency**
  Designed for fast and responsive screen mirroring over the local network.
- **Modern Interface**
  A Material You interface built with Jetpack Compose for Desktop.

---

# 🖥️ Platform Support

- **Windows** 10 and 11: capture with gdigrab or Desktop Duplication (ddagrab), hardware encoders (NVIDIA, Intel, AMD) or software.
- **macOS** 13 or newer: capture with AVFoundation, VideoToolbox encoder.
- **Linux: Wayland only.** The screen is shared through the desktop's own dialog (xdg-desktop-portal, PipeWire), and mouse and keyboard only if you allow it there. **The program refuses to run on X11**, and never uses XWayland: on X11 any program can read the screen and the keyboard of every other one. GNOME, KDE Plasma, Sway, Hyprland and most desktops offer a Wayland session on the login screen.

---

# Privacy

- **Local network only.** It listens only on the Wi-Fi, Ethernet, USB and hotspot interfaces of this PC (never on VPNs, virtual machines, containers, mobile data or IPv6), and connects only to numeric local addresses. It never connects to the Internet: no updates, no statistics, no crash reports. Names are never looked up. *Settings > Network* can narrow it to one interface.
- **Nothing of a session is ever written.** The screen, the sound and the keyboard pass through memory while a session runs and are wiped when it ends. The event list lives in memory and is gone when the program closes.
- **What it stores, and nothing else:** the settings, the key of this PC and the lists of paired devices, readable by your user only. The key is also sealed by the keystore of the system (DPAPI on Windows, the Keychain on macOS, the Secret Service on Linux) where one is reachable. *Settings > Privacy* shows the files, says whether the key is sealed, and erases them all with one button.
- **You always see who is there.** While someone watches or controls this PC, a red banner (Windows, macOS) or a desktop notification (Linux) says who, with a button to stop at once, and the tray icon changes.
- **Nobody gets in by default.** Paired devices prove who they are; a device that never paired can only watch, and only after you say yes (or never, as you choose). Control is for paired devices only, and off by default.
- **A failed check stops, it never downgrades.** When a paired PC answers with a different key, or does not recognise this device, the connection stops and says why, as SSH does. Watching without verification happens only when you choose it.
- **The clipboard is never used**, not even to type text sent by the other device.
- Picture, control and keys are encrypted. The sound uses WFAS v2, which is not encrypted: by default only the receiver of the running session can fetch it, from the same local network. Outside a verified session this program, as a receiver, asks only for uncompressed sound, so nothing from an unverified sender reaches the Opus decoder; it also says that the sound is not encrypted.

How it is built, and where every piece of data lives: [ARCHITECTURE.md](ARCHITECTURE.md). The protocol: [WFSS_PROTOCOL.md](WFSS_PROTOCOL.md).

---

# 🚀 Getting Started

1. Start the program on the PC and press **Start** on the *Send this screen* page.
2. On the phone (or another PC), pick the PC from the list or type the address shown.
3. To pair (needed for control and for being recognised later), press **Pair a device**, type the PIN on the other device and check that both show the same code.

From a terminal: `--cli` runs the transmitter without a window, `--receive <address>` shows another device's screen, `--help` lists every option.

---

# 🛠️ Building from Source

Requires **JDK 21**, CMake and a C compiler (the native audio engine, the Wayland capture, the text input helper and the keystore bridge are built with the program).

```bash
git clone https://github.com/marcomorosi06/WiFiScreenStreaming-Desktop.git
cd WiFiScreenStreaming-Desktop
```

### Linux (Wayland)

The window needs the **JetBrains Runtime 21**, the only Java runtime that draws on Wayland directly. Download it from https://github.com/JetBrains/JetBrainsRuntime/releases (the plain "JBR" build is enough, JCEF is not needed) and point the build at it:

```bash
# Debian / Ubuntu
sudo apt install cmake gcc pkg-config libpipewire-0.3-dev libglib2.0-dev libsecret-1-dev xdg-desktop-portal
# Fedora
sudo dnf install cmake gcc pkgconf pipewire-devel glib2-devel libsecret-devel xdg-desktop-portal
# Arch
sudo pacman -S cmake gcc pkgconf pipewire glib2 libsecret xdg-desktop-portal

./gradlew run -PjbrHome=/path/to/jbr
```

Your desktop also needs its portal backend (`xdg-desktop-portal-gnome`, `-kde`, `-wlr` or `-hyprland`), which every Wayland desktop installs by default. Without libsecret the program still builds, and the key of this PC stays a plain file only your user can read; the privacy page says so.

### Windows and macOS

```bash
./gradlew run
# Windows:
gradlew.bat run
```

Windows needs MinGW (for `gcc`) and CMake on the path; macOS needs the Xcode command line tools.

### Encoders

The default ffmpeg build has the hardware encoders and OpenH264. `-Pgpl=true` uses the build that also has x264 and x265; the program you build is then under the GPL.

### Checks

```bash
./gradlew checkWfss checkHandshake checkCrypto
```

### Sound from a virtual cable (legacy)

*Settings > Sound > Sound to send > A virtual cable* (or `--audio-cable`) sends only what programs play to one output device, as the legacy engine of WiFi Audio Streaming does, instead of everything the PC plays. The settings list the output devices (virtual cables first) to choose from; only the chosen one is read, it is never muted, and there is no fallback to any other device. Only output devices are listed, so a microphone cannot be chosen on Linux and Windows.

- **Windows:** install [VB-Audio Virtual Cable](https://vb-audio.com/Cable/), send the programs to *CABLE Input* and choose *CABLE Input* in the list. It is read by WASAPI loopback, like the native engine does with the default output.
- **macOS:** install BlackHole 2ch, send the programs to it (or to a multi-output device that includes it) and choose it in the list. macOS asks once to allow the program to use it. Devices that also record (a headset) are marked: what their microphone hears would be sent.
- **Linux:** *Create the virtual cable* makes a PulseAudio/PipeWire null sink named `VirtualCable` through the sound server's own API, until the end of the desktop session (the default output is left alone), and chooses it. Send programs to it in the sound settings, pavucontrol or qpwgraph. Any other sink of the list can be chosen too; its monitor is read.

### Technical log

When something does not work, *Settings > Privacy > Technical log* (or `--debug` on the command line) makes every part of the program write one line a second to the terminal: frames, sizes, timings, losses, codec names, and ffmpeg's own warnings. It never contains the picture, the sound, what is typed, keys, PINs or codes, and it is never written to a file. Start the program from a terminal to read it (`./gradlew run --args="--debug"`).

### Verifying what the build downloads

The build takes its libraries only from Maven Central and Google's Maven (for Google's own groups), and Gradle itself only with the checksum written in `gradle/wrapper/gradle-wrapper.properties`. To pin every library to the exact file you reviewed, generate the verification metadata once, on a machine you trust, and keep it with the sources:

```bash
./gradlew --write-verification-metadata sha256 help
```

From then on Gradle refuses any library whose checksum differs from `gradle/verification-metadata.xml`. Regenerate it only when you change a version on purpose, and read the diff.

The licences of the libraries the program ships with are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

# ☕ Support the Project

This project is free and open-source. If it helped you as much as it helped me, consider buying me a coffee to support its ongoing development!

[![ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/marcomorosi)

---

# ⚠️ Disclaimer

The author is not responsible for any improper or potentially malicious use of this application by third parties. This software is provided "as is" and the author assumes no liability for any security vulnerabilities, data leaks, or damages that may arise from its use.

---

# 📄 License

This project is licensed under the **European Union Public Licence v1.2 (EUPL v1.2)**.

You are free to:

- **Use**: use the software in any circumstances and for all usage types.
- **Modify**: adapt, transform, or modify the software.
- **Distribute**: distribute, lend, or communicate the software to the public.
- **Commercial use**: use the software for commercial purposes.

**Key Obligations:**

- **Copyleft**: If you modify and distribute the software, you must release it under the same EUPL license.
- **Attribution**: You must retain all copyright, patent, and trademark notices.
- **No Warranty**: The software is provided **"as is"**, without any warranties.

For the full legal text, see the `LICENSE.md` file included in this repository or visit the [official EUPL website](https://joinup.ec.europa.eu/collection/eupl/eupl-text-eupl-12).
