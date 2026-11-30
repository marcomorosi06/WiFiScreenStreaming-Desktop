# WiFi Screen Streaming Desktop - Architecture

This file is the map of the program: what each module does, the
interfaces between them, how the data moves, and where every piece of data
lives and for how long. It is kept up to date with the code: a change that
moves a responsibility, adds an interface or touches what is stored must
change this file in the same commit.

The protocol itself is described in `WFSS_PROTOCOL.md`. WFAS v2 (the
sound) is used exactly as it is and is never modified.

## 1. Principles, in order of priority

1. **Privacy.** The screen, the sound and the input are transient: they
   pass through memory while a session runs, every buffer that held them
   is overwritten when it is let go, and they are never written anywhere.
   The program keeps no log, on disk or anywhere else (nothing reaches
   stderr unless debugging was asked for, because a desktop session may
   keep the stderr of its programs). The only files it writes are the
   settings, the key of this PC (sealed by the system's keystore where
   there is one) and the two lists of paired devices (section 6). It
   never connects to the Internet and never starts another program.
2. **Security.** Nothing is let in by default that the person did not
   choose; every question names who asks and what a yes allows; a check
   that fails stops the connection and never downgrades it; the person
   always sees who is watching or controlling; anything that comes from
   the network is length-checked and bounded before it is used.
3. **Quality.** Low latency, a picture that adapts to the network, clean
   recovery from loss. When quality and privacy disagree, privacy wins and
   the code says why.

## 2. Modules

Every module is a folder of `src/main/kotlin`. Dependencies only go
downwards in this list; a module never reaches one above it.

```
ui/        windows and interface          -> app, platform (only VideoWindow -> core types)
app/       sessions, settings, wiring     -> platform, core
platform/  one OS facility per file       -> core
core/      WFSS v1, WSS crypto, WFAS v2   -> nothing but the JDK and BouncyCastle
check/     self-checks of core            -> core
```

`core/` is shared with the Android app byte for byte (only the package
line differs). It compiles on its own: the self-check build compiles
`core/` and `check/` without any other file, which proves the rule above.

### core/ (shared with Android)

| File | Responsibility |
| ---- | -------------- |
| `WssCrypto.kt` | ChaCha20-Poly1305 channel, HKDF, random, text cleaning, `WssRefusal` (why a handshake was refused) |
| `WssHandshake.kt` | X25519 + J-PAKE pairing, SAS, DeviceRequest; a failed check is a typed refusal, never a fallback |
| `WssIdentity.kt` | the key of this device, `WssKeyVault` (sealing at rest), `PrivateFile` (owner-only atomic writes) |
| `WssDevices.kt` | paired devices list, `PairingWindow` (PIN, lifetime, attempts) |
| `WfssLan.kt` | what "local network" means (`Lan`), which interfaces count (`WfssLinks`, `Lan.PHYSICAL`), `LanListener` (never the wildcard address) |
| `WfssOpen.kt` | preamble, paired opening, watch-only opening with commitment, `WfssDeadline`, `WfssOpenings` (places for openings) |
| `WfssWire.kt` | constants, TLV control messages, REPORT |
| `WfssMediaCrypto.kt` | media keys from the exporter, sealer and opener with anti-replay |
| `WfssVideo.kt` | Annex-B scan, fragmentation, reassembly, NACK and RECOVER |
| `WfssCongestion.kt` | RTT, bandwidth estimate |
| `WfssAdapt.kt` | profiles, Auto/fixed dimensions, adaptation ladder, audio policy |
| `WfssTransmitter.kt` | one session seen from the transmitter |
| `WfssReceiver.kt` | one session seen from the receiver |
| `WfasServer.kt`, `WfasClient.kt`, `WfasBeacon.kt` | WFAS v2, unchanged on the wire; the server answers only peers on the same link |
| `WfssLog.kt` | the technical log (`WfssLog`, `WfssMeter`): off by default, console only, never a file |
| `WfssAudioLink.kt` | lets a session steer the WFAS payload (PCM or Opus) |
| `InputCodec.kt` | input messages of a verified session |

### platform/ (one OS facility per file)

| File | Implements | Notes |
| ---- | ---------- | ----- |
| `NativeLibrary.kt` | - | unpacks native libraries owner-only, in RAM on Linux, deletes them once loaded |
| `LinuxDesktop.kt` | `ScreenCapture` (WaylandCapture) | the Wayland gate, the portal grant, PipeWire frames |
| `DesktopVideo.kt` | `ScreenCapture` (GrabberCapture), `WfssVideoSource` (DesktopVideoSource) | capture of Windows/macOS, encoder, frame pacing |
| `GpuNative.kt` | `WfssVideoSource` (GpuNativeSource) | Windows + NVIDIA: the picture stays on the card |
| `DesktopAudio.kt` | `WfasAudioSource`, `WfasPayloadEncoder`, `WfasPayloadDecoder`, `WfasAudioSink` | loopback capture, Opus, speakers |
| `AudioEngine.kt` | - | JNI side of the native audio engine: start, read, stop; on Linux also a named source and creating a null sink |
| `AudioCable.kt` | `WfasAudioSource` (CableAudioSource), `VirtualCable` | the legacy way of WiFi Audio Streaming: one output device chosen from a list (a virtual cable, usually) instead of the whole output; the native engine on Linux (a sink's monitor) and Windows (WASAPI loopback of that device), ffmpeg on macOS |
| `InputInjector.kt` | `InputBackend` (RobotBackend, PortalBackend) | applies input, rate limits, releases stuck keys |
| `KeyVault.kt` | `WssKeyVault` (DpapiVault, WrappedVault), `DesktopVault` | the key of this PC sealed by DPAPI, the Keychain or the Secret Service |
| `Advertiser.kt` | - | mDNS announcement, minimal |

Native code in `src/main/native`:

| File | Library | Systems |
| ---- | ------- | ------- |
| `audio_engine.c`, `audio_engine_mac.m` | `audio_engine` | all: the loopback, and the opt-in mute through the system's audio API; Linux and Windows: the list of output devices and the loopback of a chosen one (virtual cable); Linux: module-null-sink through the PulseAudio client API |
| `wfss_wayland.c` | `wfss_wayland` | Linux (required): portal, PipeWire, notifications, Secret Service (with libsecret) |
| `wfss_input.c` | `wfss_input` | Windows, macOS: typing without the clipboard, DPAPI / Keychain |

Every library is built by the same `wfss_harden()` of `CMakeLists.txt`:
stack protector, `_FORTIFY_SOURCE`, format checks, stack-clash and
control-flow protection where the compiler has them, full RELRO, no
executable stack, ASLR on Windows, and only the JNI functions exported.
No native code calls `system()`, `popen()` or a shell.

### app/

| File | Responsibility |
| ---- | -------------- |
| `Main.kt` | the Linux gate, choice of window / terminal / receiver, terminal questions |
| `Options.kt` | every setting, command line, `Config` (the only settings file), `DesktopLinks` (which interfaces to listen on), the neutral default name |
| `ScreenServer.kt` | transmitter: listening, who gets in, one session at a time, wiring of platform sources |
| `ScreenClient.kt` | receiver: `Finder` (mDNS, only while the page is open), connecting, the viewer |
| `AppState.kt` | everything the window shows; answers bound to the question they were given for |
| `AppDebug.kt` | debug switch of the native audio engine (terminal only) |

### ui/

| File | Responsibility |
| ---- | -------------- |
| `MainWindow.kt` | Swing frame + Compose panel, tray where the system has one; never minimises itself |
| `SessionBadge.kt` | who is watching or controlling, always visible, with Stop (section 7) |
| `DesktopUI.kt` | the shell: navigation rail (Share, Watch, Devices, Settings, Quit), the event list, and the questions drawn inside the window (no popups) |
| `SharePage.kt` | sharing this PC: status, Start/Stop, this PC, the viewer, the paired devices and the row that pairs one more; the selected one on the right |
| `WatchPage.kt` | watching another device: transmitters found on the network or an address; Watch, pairing with the PIN, refusals |
| `DevicesPage.kt` | the two lists of paired devices, rename and remove |
| `SettingsPage.kt` | the settings by section, list on the left and rows on the right |
| `Panes.kt` | building blocks (two panes, button groups, list rows, figure tiles, settings rows), Material 3 Expressive at desktop density |
| `Blob.kt` | the expressive shapes: status shapes that morph and turn, device avatars |
| `Look.kt` | the live dot, the colours of the red buttons, and the accent picker of WiFi Audio Streaming (hue, lightness, hex, colour of an image, default teal) |
| `Theme.kt` | the scheme generator (`MaterialYou.scheme`, as WFAS), the default accent (teal) and the swatches |
| `VideoWindow.kt` | the viewer window (plain Swing, dark: styled bar, quality dot, waiting animation, full screen with a bar that hides) and `DesktopVideoSink` (decoder) |
| `Theme.kt`, `AppIcon.kt` | colours, icon |

## 3. Interfaces (the seams)

Each interface is the only way across a module boundary. An
implementation can be replaced without touching the other side.

| Interface | Declared in | Called by | Implemented by |
| --------- | ----------- | --------- | -------------- |
| `WfssVideoSource` | core/WfssTransmitter | WfssTransmitter | DesktopVideoSource, GpuNativeSource |
| `WfssFrameSink` | core/WfssTransmitter | video sources | WfssTransmitter |
| `WfssAudioOutput` | core/WfssTransmitter | WfssTransmitter | WfasOutput, ExternalAudio |
| `WfssVideoSink` | core/WfssReceiver | WfssReceiver | DesktopVideoSink |
| `WfssAudioInput` | core/WfssReceiver | WfssReceiver | WfasInput |
| `WfssLinks` | core/WfssLan | LanListener, WfasServer, `Lan.localAddresses` | `Lan.PHYSICAL`, `DesktopLinks.rule` |
| `WssKeyVault` | core/WssIdentity | WssIdentity.loadOrCreate | DpapiVault, WrappedVault (Keychain, Secret Service) |
| `WfasAudioSource` | core/WfasServer | WfasServer | EngineAudioSource, CableAudioSource |
| `WfasPayloadEncoder` | core/WfasServer | WfasServer | FfOpusEncoder |
| `WfasAudioSink` | core/WfasClient | WfasClient | JavaSoundSink |
| `WfasPayloadDecoder` | core/WfasClient | WfasClient | FfOpusDecoder |
| `ScreenCapture` | platform/DesktopVideo | DesktopVideoSource | GrabberCapture, WaylandCapture |
| `InputBackend` | platform/InputInjector | InputInjector | RobotBackend, PortalBackend |
| `WfssTransmitter.Listener` | core | WfssTransmitter | ScreenServer |
| `WfssReceiver.Listener` | core | WfssReceiver | ScreenClient |
| `ScreenClient.Ui` | app | ScreenClient | AppState, the terminal receiver |
| `VideoWindow.Handler` | ui | VideoWindow | ScreenClient |

Rules that every implementation keeps:

- `ScreenCapture`: a frame from `grab()` is valid until the next `grab()`
  or `close()`, and only the thread that reads the frames calls either.
- `WfssVideoSource.configure()` returns at once; the work happens on the
  source's own thread. `stop()` only signals and waits; the thread closes
  its capture on the way out.
- Every buffer that held a picture or sound is overwritten before it is
  released, where the code owns it: the encoded frames kept for sending
  again (`WfssOutFrame.wipe`), the frames being put back together and the
  decoder queue (`WfssInFrame.wipe`, `WfssReassembler.wipeAll`), the
  datagram buffers of both loops, the FFmpeg frames (`Ff.wipe`), the
  native sound buffers (`ae_wipe`), the JVM sound buffer (`wipeBuffer`).
  The audio engine copies samples into the Java array itself, so the JVM
  never makes a copy nobody wipes.
- `WfssLinks.allows()` is cheap and may be called often; an implementation
  that asks the system (Android) caches its answer for a short while.
- `WssKeyVault.seal()` must be reversible by `open()` on this device: the
  core checks the round trip before replacing a plain key.

## 4. Threads

| Thread | Owner | Does |
| ------ | ----- | ---- |
| `screen-server` | ScreenServer | prepare (portal dialog, encoders, sound), accept loop |
| `screen-session` | ScreenServer | opening and one session (`WfssTransmitter.run`) |
| `wfss-t-*` | WfssTransmitter | control in, send loop, media in |
| `wfss-video` / `wfss-gpu-video` | video source | capture, convert, encode |
| `wfss-pipewire` | wfss_wayland.c | PipeWire stream, copies the newest frame |
| `input-watchdog` | InputInjector | lets go of keys held by a silent device |
| `screen-client`, `screen-client-input` | ScreenClient | receiver session, input towards the transmitter |
| Swing event thread | ui | everything drawn, every answer to a question |

## 5. Data flows

Transmitter, one session:

```
portal / gdigrab / ddagrab
   -> ScreenCapture.grab()            (newest frame only, in RAM)
   -> Converter (sws)                 (into the encoder's own frame)
   -> VideoEncoder                    (H.264 / H.265, keyframes on request)
   -> WfssFrameSink.frame()           (Annex-B access unit)
   -> WfssTransmitter: fragment, seal (ChaCha20-Poly1305), pace
   -> UDP to the address of the session only
sound: AudioEngine loopback -> WfasServer -> UDP (WFAS v2, PCM or agreed Opus)
input: TCP control channel (encrypted) -> InputInjector -> InputBackend
```

Opening (transmitter):

```
accept -> Lan.isLocal (peer and our end) -> WfssOpenings.admit (place, deadline armed)
       -> preamble -> WfssAccept: paired handshake | watch-only exchange
       -> ScreenServer: busy? pairing? ask the person? -> session
```

Opening (receiver): `ScreenClient.connect` with an intent (PAIRED, PAIR,
UNVERIFIED). A paired transmitter that answers with another key, that does
not know this device, or that asks to pair, is a `WssRefusal`: the
connection stops and the window says why. Watching unverified happens
only when the person chooses it then.

Receiver, one session:

```
UDP -> open (authenticate, anti-replay) -> reassemble -> WfssVideoSink
    -> DesktopVideoSink: decode -> scale to the window -> two image buffers -> paint
WFAS -> WfasClient -> (Opus decoder) -> JavaSoundSink
VideoWindow key/mouse (only with Control on) -> TCP control channel
```

## 6. Privacy: every piece of data, where it lives, for how long

| Data | Where | Lifetime | Seen by |
| ---- | ----- | -------- | ------- |
| settings | `config.properties`, owner-only, no date inside (Windows: `%LOCALAPPDATA%`, never the roaming profile) | until changed or erased | this user |
| key of this PC | `identity.key`, owner-only; sealed ("WSSK" format) by DPAPI, the Keychain or the Secret Service where reachable | until erased (the keystore entry too) | this user |
| paired receivers | `devices.tsv` (public key, name) | until removed or erased | this user |
| paired transmitters | `transmitters.tsv` (public key, name) | until removed or erased | this user |
| screen pictures | native and JVM buffers, frames kept for resending (at most a fraction of a second) | wiped when let go and at session end | the session's peer, encrypted |
| sound | a few reused buffers | wiped at stream end | the WFAS client on the same link (not encrypted, WFAS v2) |
| input events, typed text | memory, one message at a time | until applied | nobody else; never the clipboard |
| event list | memory, at most 800 lines | until the program closes | the window |
| session keys, PINs, SAS | memory | the session or the pairing | nobody; wiped on close |
| Wayland restore token | memory | this run of the program | the portal (persist mode 1: not kept by it either) |
| addresses of peers | memory | the session (and the opening) | the event list only |
| who is watching | the badge / a transient desktop notification | the session | this screen; the notification is marked transient, not kept in the desktop's history |
| mDNS announcement | the local link | while the transmitter is free | the local network: name ("Windows PC", "Mac", "Linux PC" unless chosen), port, version |
| native libraries | owner-only temp copy (RAM on Linux) | deleted once loaded | - |

Written by nobody, ever: logs, screenshots, recordings, crash reports,
core dumps, heap dumps (the launcher turns them off), statistics,
telemetry, update checks. The JVM refuses agents (`DisableAttachMechanism`).

## 7. Security boundaries

- **Network**: listening only on the IPv4 addresses of the physical
  interfaces (Wi-Fi, Ethernet, USB, hotspot) through `WfssLinks`: never
  loopback, VPNs, tunnels, virtual machines, containers, ZeroTier,
  Tailscale or mobile data, never IPv6, never the wildcard address. The
  settings can narrow it to one interface. The only exception is the WFAS
  v2 server, whose socket stays as the protocol has it (the wildcard
  address): it drops every datagram that does not come from the same
  subnet of an allowed interface (`Lan.sameLink`), which changes nothing on
  the wire. Connecting only to numeric local addresses; names are never
  resolved; `Proxy.NO_PROXY` everywhere.
- **Openings** (`WfssOpenings`): at most 16 at once and 2 per address, each
  under a deadline from the first byte (10 s for the preamble, 10 s for the
  machine part of the handshake, people's time only while people answer).
  When all places are taken, the oldest opening that has had 3 s and only
  waits for a machine gives its place: nobody holds the door shut by
  leaving connections half open.
- **Who gets in** (ScreenServer): paired devices prove their key;
  unpaired ones may only watch, and only as the settings say (never / ask
  / always). Never while a pairing PIN is on screen. A paired device
  pre-empts an unpaired viewer. Questions are rate limited per address and
  globally.
- **Control** only on verified sessions, only if the settings allow it,
  and on Linux only if the person allowed it in the desktop's dialog.
- **Technical log** (`WfssLog`): off unless the person turns it on
  (Settings > Privacy, or `--debug`). It then goes to the terminal of this
  run only, never to a file: one line a second per part (transmitter,
  capture and encoder, receiver network, decoder, ffmpeg's own warnings).
  It never carries picture, sound, input, keys, PINs or codes; whoever
  adds a line keeps to that.
- **Seeing who is there**: while a session runs, `SessionBadge` shows who
  watches or controls, with Stop. Windows and macOS: an always-on-top,
  non-focusable banner at the top of the screen and a red dot on the tray
  icon. Linux (Wayland): windows cannot place themselves above others, so
  a transient desktop notification says who; the desktop's own
  screen-sharing indicator shows that the screen is shared. The window
  never minimises itself when control starts.
- **Refusals instead of downgrades**: a paired transmitter with another
  key (`KEY_CHANGED`), one that does not know this device (`UNKNOWN_KEY`,
  `FORGOTTEN`) or asks to pair (`ASKS_TO_PAIR`) stops the connection. A
  name that matches a paired device while the key is unknown is flagged as
  suspicious and asks for two confirmations before watching unverified.
- **Sound**: WFAS v2 is not encrypted and is not changed. Outside a
  verified session this program, as a receiver, asks only for PCM (no
  Opus decoder on unauthenticated data) and says the sound is not
  encrypted.
- **Everything parsed** from the network has an exact length, bounded
  counts and bounded sizes (pictures at most 8192 on a side, 36 Mpx;
  audio 8-192 kHz, 1-8 channels).
- **Linux**: Wayland only (section 8).

## 8. Linux: Wayland only

On X11 every program of the session can read every window and every
keystroke and can inject input anywhere. The program refuses to run there:

1. `Main` asks `LinuxDesktop.refusal()` before AWT, Compose, the settings
   file or the network are touched. An X11 session, a missing or dead
   Wayland socket, or (for a window) a Java runtime without the Wayland
   toolkit means the program stops with an explanation.
2. Before AWT starts, the Wayland toolkit (JetBrains Runtime `WLToolkit`)
   is selected and Skiko draws on the CPU; after AWT starts,
   `verifyToolkit()` checks that the toolkit really is the Wayland one.
3. The terminal transmitter runs headless: AWT never starts at all.
4. The screen comes only from the xdg-desktop-portal (ScreenCast, and
   RemoteDesktop for control) through the desktop's own dialog; the D-Bus
   address comes from the environment or `$XDG_RUNTIME_DIR/bus`, never
   from GLib's X11 autolaunch.
5. Robot, x11grab and the clipboard are never used on Linux.

## 9. Maintaining

- A new capture method: implement `ScreenCapture`, choose it in
  `ScreenServer.openSource`. A new encoder: add it to
  `Encoders.candidates` and, if it needs options, to `VideoEncoder.open`.
- A new input target: implement `InputBackend`.
- Anything in `core/` is shared: change it here, run the self-checks
  (`gradlew checkWfss checkHandshake checkCrypto`), copy it to Android.
- A new file written to disk is a privacy change: it must be listed in
  `Config.storedFiles`, shown on the Privacy page and added to section 6.
- A new keystore: implement `WssKeyVault` with a new `id` (Windows 1, macOS
  2, Linux 3, Android 4 are taken) and choose it in `DesktopVault`.
- A new kind of interface to exclude: add its name to `Lan.NOT_LAN_NAMES`
  or `NOT_LAN_WORDS`, and a check in `checkLan`.
- Dependencies: only Maven Central and Google's Maven (for Google's
  groups). After any version change, regenerate
  `gradle/verification-metadata.xml` and read the diff (README). The
  licences of what ships are in `THIRD_PARTY_NOTICES.md`.
