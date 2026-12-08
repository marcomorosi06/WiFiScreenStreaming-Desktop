<h1 align="center">WiFi Screen Streaming (Desktop)</h1>

<p align="center">
  <a href="https://github.com/marcomorosi06/WiFiScreenStreaming-Desktop/releases"><img src="https://img.shields.io/badge/Available%20on-GitHub-181717?style=for-the-badge&logo=github" alt="Available on GitHub" /></a>
</p>

Turn your computer into a **wireless screen transmitter or receiver**.

This application allows you to send your PC's screen to any device on the same local network, or view the screen from another device. It is designed to work seamlessly with the Android version.

⚠️ **Note:** WiFi Screen Streaming is currently in **BETA**. Features may be incomplete or subject to change.

**Protocol.** The two applications speak **WFSS** and **WFSS-control** on **WFAS v3** (pairing, keys and probes), from the bundle in [`wfss/`](wfss/) (specification `wfss/spec/WFSS_PROTOCOL.md` and reference implementation), used unmodified and checked byte for byte against `wfss.sha256`. They no longer speak the previous protocol (WSS and WFAS v2): devices paired with an older version must pair again. As section 0.3 of the specification says, WFSS is experimental: its formal models, a second implementation and the isolated decoder and encoder of the desktop are not finished, and no release build should rely on it yet. What this application does differently from the specification is written in [WFSS_PROTOCOL.md](WFSS_PROTOCOL.md).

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

- **Virtual screens (Linux: KDE Plasma, GNOME 47 or later; Windows 10 and 11)**
  Share > This PC asks three things: whether the viewers see this screen
  or new screens of their own; one new screen for everyone or one for each
  device (up to 4: they travel in one picture and each device shows only
  its own, placed where you put it the first time); and whether the
  screens of this PC turn off while watched (they come back by themselves).
  A map shows every screen by name, with a legend: drag, or use the
  arrows. No control with new screens; with This screen, a switch right
  there lets paired devices ask for control. With one for each device every
  device receives the whole picture, so use it with devices you trust.

---

# 🖥️ Platform Support

- **Windows** 10 and 11: capture with gdigrab or Desktop Duplication (ddagrab), hardware encoders (NVIDIA, Intel, AMD) or software. New screens for the viewers need the free [Virtual Display Driver](https://github.com/VirtualDrivers/Virtual-Display-Driver) (MIT, not part of this program): *Share > This PC* gets its official app, Virtual Driver Control, with winget when you ask (after explaining what it is) and opens it: you press Install there. Remove works the same way. The driver is kept off: it is turned on only while you share with new screens (Windows asks for your permission at Start and at Stop), and a task of Windows turns it off at every start of the PC.
- **macOS** 13 or newer: capture with AVFoundation, VideoToolbox encoder.
- **Linux: Wayland only.** The screen is shared through the desktop's own dialog (xdg-desktop-portal, PipeWire), and mouse and keyboard only if you allow it there. **The program refuses to run on X11**, and never uses XWayland: on X11 any program can read the screen and the keyboard of every other one. GNOME, KDE Plasma, Sway, Hyprland and most desktops offer a Wayland session on the login screen.

---

# Privacy

- **Local network only.** WFSS listens only on the Wi-Fi, Ethernet, USB and hotspot interfaces of this PC (never on VPNs, virtual machines, containers or mobile data): TCP 14114 for the control channel, UDP 14115 for the media, UDP 14114 for the probes and the pairing of WFAS v3. It never connects to the Internet: no updates, no statistics, no crash reports. Names are never looked up. *Settings > Network* can narrow it to one interface.
- **One exception, only if you ask:** on Windows, *Install the driver* runs winget, the installer of Windows, which downloads the driver's official app (Virtual Driver Control) from its official source. The program itself still connects to nothing.
- **The firewall, only if you ask:** *Settings > Network > Firewall*. On Windows, *Open the ports of WFSS* adds two inbound rules (UDP 14114 and 14115, TCP 14114, private and domain networks) through netsh, after the permission of Windows; *Check* looks for them. On Linux it shows the firewalld or ufw command to copy and runs nothing. On macOS it says where to allow the program (Local Network, and the firewall).
- **Nothing is announced.** A paired device finds this PC with probes that only the two devices of the pair can make (WFAS v3); there is no mDNS and no list of devices on the network. Only a pairing window with a PIN sends a beacon, for two minutes.
- **Nothing of a session is ever written.** The screen, the sound and the keyboard pass through memory while a session runs and are wiped when it ends. The event list lives in memory and is gone when the program closes.
- **What it stores, and nothing else:** the settings, and the archive of WFSS (the pairs: their keys, chains, permissions and the names you gave them), encrypted with a key kept by the Secret Service on Linux (the Keychain on macOS, DPAPI on Windows). A guest pair is never written. *Settings > Privacy* shows the files and erases them all with one button.
- **You always see who is there.** While someone watches or controls this PC, a red banner (Windows, macOS) or a desktop notification (Linux) says who, with a button to stop at once, and the tray icon changes.
- **Nobody gets in by default.** Only paired devices (or a guest you approve for one session) can watch, each as you decided: never, ask every time, or always. Every question waits a second before Yes works, and no answer in 30 s is a no.
- **Control needs a yes with a code, by default.** It is off by default; the device that asks shows three digits, which you type here. A grant ends after 30 minutes (or the limit you chose for that device: one, four or eight hours, or none), after 10 minutes without commands, on the lock screen, or with *Stop and revoke*.
- **Control without confirmation, only if you choose it** (Windows and macOS). For your own devices, for example a computer you use to work on this one with nobody here: allow it in *Settings > Access*, then choose the device in *Devices*. Each step shows what it allows and waits for you to tick that you understand. By default it holds only while nobody used this computer in the last 5 minutes; the banner says "without confirmation", and *Stop and revoke* sets that device back to never. Whoever has that device, or a copy of its keys, can use this computer while you are away: keep it locked and its disk encrypted. If the keys of that device may have been copied (the alarm), it goes back to asking by itself. Not offered on Linux, where the desktop's own window appears at every grant anyway. Section 28.1 of the specification.
- **The clipboard is never used**, not even to type text sent by the other device.
- Picture, sound and control are encrypted and authenticated (WFSS); the frames are checked before the decoder.

**A computer without a screen of its own**, controlled from another one: on it, allow control without confirmation for the other computer, turn on *Start sharing when the program opens* (*Settings > Access*) and *Open when you log in* (*Settings > Window*), and keep it from locking its screen or sleeping; on the other computer, turn on *Ask for control at the first click* (*Watch*). After a restart, the first login needs a keyboard there (FileVault, BitLocker or the login screen come before any program).

How it is built, and where every piece of data lives: [ARCHITECTURE.md](ARCHITECTURE.md). The protocol: [WFSS_PROTOCOL.md](WFSS_PROTOCOL.md).

---

# 🚀 Getting Started

1. **Pair once.** On the PC, *Share* > **Show a code** (or **Show a PIN**). On the other device, *Pair* > *With a code* and type the 52 characters, or *With a PIN*, pick the PC and type the eight digits, then check that both screens show the same six digits. A guest pair lasts one session and is never written.
2. **Share.** Press **Start** on the *Share* page. A paired device asks to watch; you answer here, or never have to, as you set for it in *Devices*.
3. **Watch.** On the *Watch* page pick a paired device and press **Watch**: it is found on the network by itself.

From a terminal: `--cli` shares without a window (`--pair-code` or `--pair-pin` opens a pairing window there), `--help` lists every option.

---

# 🛠️ Building from Source

The full guide, step by step for Linux, Windows and macOS with the common errors, is in [BUILDING.md](BUILDING.md).

Requires **JDK 21**, CMake and a C compiler (the native audio engine, the Wayland capture, the text input helper and the keystore bridge are built with the program), and **Rust 1.97 or later** with `cargo`: the protocol runs in `native/wfss-host`, a Rust library that drives the bundle in `wfss/` and is built by Gradle (`-Pcargo=/path/to/cargo` picks another cargo).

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

Your desktop also needs its portal backend (`xdg-desktop-portal-gnome`, `-kde`, `-wlr` or `-hyprland`), which every Wayland desktop installs by default, and a running Secret Service (GNOME Keyring, KWallet): the key of the archive lives there, and without it WFSS does not start (section 6.2 of the specification).

### Windows and macOS

```bash
./gradlew run
# Windows:
gradlew.bat run
```

Windows needs MinGW (`gcc` and `mingw32-make`, for example from MSYS2: `pacman -S mingw-w64-ucrt-x86_64-toolchain`, with `C:\msys64\ucrt64\bin` on the path), CMake and Rust (rustup); macOS needs the Xcode command line tools. Windows builds are not tried yet beyond the protocol library.

### Encoders

The default ffmpeg build has the hardware encoders and OpenH264. `-Pgpl=true` uses the build that also has x264 and x265; the program you build is then under the GPL.

### Checks

```bash
./gradlew check
```

`checkWfssBundle` verifies that `wfss/` is exactly the published bundle (every file against `wfss.sha256`); `checkWfssHost` runs the tests of `native/wfss-host`. The end-to-end test of two hosts in two network namespaces needs root:

```bash
sudo python3 native/wfss-host/tools/netns_setup.py
cd native/wfss-host && WFSS_NETNS=1 cargo test --test netns
```

### Sound from a virtual cable (legacy)

*Settings > Sound > Sound to send > A virtual cable* (or `--audio-cable`) sends only what programs play to one output device, instead of everything the PC plays. The settings list the output devices (virtual cables first) to choose from; only the chosen one is read, it is never muted, and there is no fallback to any other device. Only output devices are listed, so a microphone cannot be chosen on Linux and Windows.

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

The licences of the libraries the program ships with are summarised in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md); the complete list, with every licence text, is [`src/main/resources/licenses/README.txt`](src/main/resources/licenses/README.txt), also readable in the program (Settings > About). The packages are a combined work with FFmpeg, under the LGPL-3.0 or later: each release carries their complete source (`*-source.tar.xz`) and `SHA256SUMS`. How releases are built and checked: [BUILDING.md](BUILDING.md), "Releasing". Security reports: [SECURITY.md](SECURITY.md).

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
