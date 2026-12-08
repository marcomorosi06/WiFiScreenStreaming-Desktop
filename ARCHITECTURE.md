# WiFi Screen Streaming Desktop - Architecture

This file is the map of the program: what each module does, the
interfaces between them, how the data moves, and where every piece of data
lives and for how long. It is kept up to date with the code: a change that
moves a responsibility, adds an interface or touches what is stored must
change this file in the same commit.

The protocol is WFSS and WFSS-control on WFAS v3, from the bundle in
`wfss/` (used unmodified): see `WFSS_PROTOCOL.md`, and `DEVIATIONS.md` for
what this program does differently from the specification.

## 1. Principles, in order of priority

1. **Privacy.** The screen, the sound and the input are transient: they
   pass through memory while a session runs, every buffer that held them
   is overwritten when it is let go, and they are never written anywhere.
   The program keeps no log, on disk or anywhere else (nothing reaches
   stderr unless debugging was asked for, because a desktop session may
   keep the stderr of its programs). The only files it writes are the
   settings and the archive of WFSS (the pairs), sealed with a key kept by
   the system's keystore (section 6). It never connects to the Internet.
   The only programs it starts are the few of the new screens, by full
   path and with checked arguments (section 2, native code), and on
   Windows winget, only when the person asks to install or remove the
   Virtual Display Driver (winget, not this program, downloads it), and on
   Windows netsh and PowerShell, only when the person asks to open the
   ports of WFSS in the firewall (Settings > Network) or to check them.
2. **Security.** The protocol is decided in the native host only, never
   in the interface. Nothing is let in by default that the person did not
   choose; every question names who asks and what a yes allows, and takes
   no yes in its first second; the person always sees who is watching or
   controlling; anything that comes from the network is length-checked and
   bounded before it is used.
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
core/      the door to the native host    -> nothing but the JDK
native/wfss-host (Rust)  the protocol     -> wfss/ (the bundle, unmodified)
```

`core/` is shared with the Android app byte for byte (only the package
line differs), and so is `native/wfss-host`.

### wfss/ and native/wfss-host

| Path | Responsibility |
| ---- | -------------- |
| `wfss/` | the published bundle: the specification, `wfss-core` (the sans-IO machines), `wfss-wire` (the formats), `wfas3-sys` (WFAS v3, with its C library). Never edited: `checkWfssBundle` checks every file against `wfss.sha256`. |
| `native/wfss-host/src/host.rs` | the host thread: the loop, the library of WFAS v3 and its stores, the writer of the archive, the pairs, the commands |
| `native/wfss-host/src/t.rs`, `r.rs` | the side of T (ingress, admission, sessions, media out, the grant of control) and of R (outbound, sessions, media in, control requests) |
| `native/wfss-host/src/net.rs` | the sockets and their threads: they only move bytes |
| `native/wfss-host/src/store.rs`, `sys.rs` | the directory of the archive (lock, temporary files, `O_NOFOLLOW`, remote filesystems), the clocks, the random source, socket options, no dumps |
| `native/wfss-host/src/policy.rs` | the decisions the specification leaves to the application: capabilities of T, admission, the values of the encoder, audio parameters, the padding of Opus, the level of H.264 / H.265 |
| `native/wfss-host/src/api.rs`, `jni.rs` | the binary commands and events, and the JNI surface (seven functions, no JNI library) |
| `native/wfss-host/tests/netns.rs` | two hosts in two network namespaces: pairing with a PIN, consent, video, audio, the grant of control and one key |

### core/ (shared with Android)

| File | Responsibility |
| ---- | -------------- |
| `WfssHost.kt` | `WfssNative` (the JNI functions), `WfssHost` (commands and the thread that reads events), `WfssEvent`, `Wfss` (constants and texts of the states) |
| `WfssMedia.kt` | the seams of picture and sound: `WfssVideoSource`, `WfssFrameSink`, `WfssVideoSink`, `WfssAudioCapture`, `WfssOpusEncoder`, `WfssOpusDecoder`, `WfssSpeaker`, `PcmFramer` |
| `WfssInput.kt` | input messages of the viewer, `HidKeys` (virtual keys to USB HID usages, HID usages to evdev, section 33.4) |
| `WfssLan.kt` | what "local network" means (`Lan`), which interfaces count (`WfssLinks`, `Lan.PHYSICAL`) |
| `WfssLog.kt` | the technical log (`WfssLog`, `WfssMeter`): off by default, console only, never a file |
| `WfssMosaic.kt` | `MosaicView`: the receiving side of One each, a convention of the two apps (DEVIATIONS 9): how many cells a picture has, which is the own one, what part to show, and what is kept of it |
| `WfssPlayout.kt` | Sound in time on every device watching (DEVIATIONS 10): `SyncClock` (offset of the clocks and D, after WFAS v3 10.6), `Playout` (late dropped, early waits, 500 ppm slip), `PlayoutPlayer` (5 ms blocks to the speakers), `SyncedSound` |

### platform/ (one OS facility per file)

| File | Implements | Notes |
| ---- | ---------- | ----- |
| `NativeLibrary.kt` | - | unpacks native libraries owner-only, in RAM on Linux, deletes them once loaded |
| `LinuxDesktop.kt` | `ScreenCapture` (WaylandCapture) | the Wayland gate, the portal grant, PipeWire frames |
| `DesktopVideo.kt` | `ScreenCapture` (GrabberCapture), `WfssVideoSource` (DesktopVideoSource) | capture of Windows/macOS, encoder, frame pacing |
| `GpuNative.kt` | `WfssVideoSource` (GpuNativeSource) | Windows + NVIDIA: the picture stays on the card |
| `DesktopAudio.kt` | `WfssAudioCapture`, `WfssOpusEncoder` (CBR), `WfssOpusDecoder`, `WfssSpeaker` | loopback capture, Opus, speakers |
| `AudioEngine.kt` | - | JNI side of the native audio engine: start, read, stop; on Linux also a named source and creating a null sink |
| `AudioCable.kt` | `WfssAudioCapture` (CableAudioSource), `VirtualCable` | one output device chosen from a list (a virtual cable, usually) instead of the whole output; the native engine on Linux (a sink's monitor) and Windows (WASAPI loopback of that device), ffmpeg on macOS |
| `InputInjector.kt` | `InputBackend` (RobotBackend, PortalBackend), `ScreenLock`, `LocalUse` | applies what the host decided (evdev codes, MOUSE_ABS, discrete scroll), releases stuck keys; reads the lock of the screen; `LocalUse` tells the host how long ago a person last used this PC, less what was injected (section 28.1) |
| `../ui/ScreenMap.kt`, `../ui/ScreenPlacing.kt` | - | the map of the screens on the Share page and in the question of One each: every screen named (connector, device, Main), a legend, drag with a preview of the snap, arrows, Undo; the rules (snap, sides, names, a dropped place held until the desktop agrees) apart, without drawing |
| `../ui/QrCode.kt` | - | the QR code of a pairing window (ZXing core), drawn in memory |
| `../ui/ScreenSetup.kt` | - | the screen for the viewers on the Share page: what they see, how many, the screens of this PC off, the map |
| `GnomeLayout.kt` | `GnomeLayout` (gdbus GetCurrentState, read by `GVariantText`; gdctl set, a whole configuration each time, merged with the screens as they are) | The `DisplayLayout` of GNOME 47 and later |
| `VirtualScreens.kt` | `DisplayLayout` (KdeLayout), `VirtualScreens`, `ScreenConfirmer` (the question is drawn by ui/DesktopUI) | Extend and Only WFSS on Linux: the virtual screen of the portal, its place, the physical screens off and always back (guard process, timeout, watchdog); in a group (One each) one per device, no guard, places computed on the screens as they are now |
| `ScreensOff.kt` | - | each-only: the physical screens off while a device watches its screen, with the safeguards of Only WFSS (a guard for each time, a question, back by themselves) |
| `Mosaic.kt` | `ScreenCapture` (MosaicCapture), `MosaicLayout` | One each: the virtual screens of the devices composed side by side into one picture (cells 16:9 in one row, stable places), the waiting and free cells drawn with Java2D |
| `WindowsLayout.kt` | `DisplayLayout` (WindowsLayout), `WinScreens` | Windows only: the screens of Windows through `wfss_screens.dll`; the screens of the Virtual Display Driver told apart (monitor MTT1337, adapter MttVDD); names for people (`title`); the guard is rundll32 with `WfssGuard` |
| `NewScreens.kt` | `NewScreen` (WaylandSession on Linux, VddScreen on Windows), `ScreenCapture` (FollowingCapture) | one new screen of a sharing whatever the system; on Windows a screen of the driver turned on for the sharing and off after it, captured with gdigrab and followed when moved |
| `VddSetup.kt` | - | Windows only: gets the driver's app (Virtual Driver Control) with winget and opens it for Install or Uninstall, waits for the driver, only after the button and the yes of `ui/DriverSetup` |
| `VddPower.kt` | - | Windows only: the device of the driver on only during a sharing (pnputil, with the permission of Windows), and the task of Windows that turns it off at every start of the PC (schtasks) |
| `../ui/DriverSetup.kt` | - | Windows only: the card of the driver on the Share page and the question before installing it |
| `../ui/AboutPage.kt` | `AppInfo` | Settings > About: the version, the licence, and every licence text of `licenses/` in the jar (as its `files.txt` lists them); nothing fetched |
| `KeyVault.kt` | `DesktopArchive`, `NativeVault` | the directory of the archive and K_arch: the Secret Service on Linux, the Keychain on macOS, DPAPI on Windows |

Native code in `src/main/native`:

| File | Library | Systems |
| ---- | ------- | ------- |
| `audio_engine.c`, `audio_engine_mac.m` | `audio_engine` | all: the loopback, and the opt-in mute through the system's audio API; Linux and Windows: the list of output devices and the loopback of a chosen one (virtual cable); Linux: module-null-sink through the PulseAudio client API |
| `wfss_wayland.c` | `wfss_wayland` | Linux (required): portal (a RemoteDesktop session of its own for every grant, persist mode 0), PipeWire, notifications, the archive key in the Secret Service (libsecret, required), the `LockedHint` of logind |
| `wfss_screens_win.c` | `wfss_screens` | Windows only (never built elsewhere): reads, arranges, turns on and off the screens of Windows (ChangeDisplaySettingsEx); `PING` and `SETDISPLAYCOUNT` to the Virtual Display Driver through its named pipe (SECURITY_IDENTIFICATION); `WfssGuard`, run by rundll32, puts the screens back after 6 s of silence |
| `wfss_input.c` | `wfss_input` | Windows, macOS: typing without the clipboard, DPAPI / Keychain, the lock of the screen |
| `native/wfss-host` (Rust) | `wfss_host` | all: the protocol; built by `buildWfssHost` with cargo, copied into the resources by `copyWfssHost` |

Every library is built by the same `wfss_harden()` of `CMakeLists.txt`:
stack protector, `_FORTIFY_SOURCE`, format checks, stack-clash and
control-flow protection where the compiler has them, full RELRO, no
executable stack, ASLR on Windows, and only the JNI functions exported.
No native code calls `system()`, `popen()` or a shell.
The Kotlin side runs two programs of the system, only for virtual screens
and only from `/usr/bin`, `/bin`, `/usr/local/bin` or
`/run/current-system/sw/bin`, never through PATH: `kscreen-doctor` (KDE
Plasma), or `gdbus` to read and `gdctl` to set (GNOME 47 or later), with
arguments made of numbers, of names of screens that are only letters,
digits, `-` and `_` (any other name: nothing is changed) and of the modes
GNOME itself gave; and `bash` with a fixed script (the guard of Only
WFSS), which receives the same command as arguments, never as text of the
script.
On Windows it runs two programs, by full path only: `rundll32.exe` of
`%SystemRoot%\System32` with `WfssGuard` of the loaded `wfss_screens.dll`
(the guard; the restoring command is one argument made of the checked
names `DISPLAYn` and numbers), and, only after the person presses Install
or Remove and says yes, winget of this user
(`%LOCALAPPDATA%\Microsoft\WindowsApps\winget.exe`) with fixed arguments
and the fixed id of the package of the driver's app, then that app
(Virtual Driver Control, where winget put it in `%LOCALAPPDATA%`), opened
by `explorer.exe` of the system so that it can ask for the permission,
only when Windows finds its signature valid and of SignPath Foundation
(`nativeSigner`, WinVerifyTrust). With the permission of Windows
(ShellExecuteEx "runas", the person says yes each time) it runs only
`pnputil.exe` (`/enable-device`, `/disable-device`) and `schtasks.exe`
(`/Create` and `/Delete` of one task, "WiFi Screen Streaming\Virtual Display
Driver off at startup"), both from System32, and for Remove one `cmd.exe /d /s /c`
of System32 that runs those two programs on fixed arguments, the instance id
(letters, digits, `\ _ . -` only) and the package name (`oemNN.inf`), with the instance id of the
driver as Windows gives it, checked to letters, digits and `\ _ & . -`.

### app/

| File | Responsibility |
| ---- | -------------- |
| `Main.kt` | the Linux gate, choice of window / terminal, terminal questions and pairing (`--pair-code`, `--pair-pin`) |
| `FirewallHelper.kt` | `FirewallHelper` | the ports of WFSS in the firewall (from WiFi Audio Streaming): Windows, two inbound rules through netsh run elevated, only on the button and the prompt of Windows; Linux, the firewall-cmd or ufw commands to copy, nothing run; macOS, where to allow the program |
| `LoginItem.kt` | `LoginItem` | open at login: a launch agent (macOS) or an XDG autostart entry (Linux) with the path of the installed program; never from the sources |
| `Options.kt` | every setting, command line, `Config` (the only settings file), `DesktopLinks` (which interfaces to listen on), the neutral default name, `cleanName` |
| `ScreenServer.kt` | this PC as T: capture, encoder at the values of the host, sound, a window of the system and an injector for every grant of control, the lock watch; in One each the mosaic, and the capabilities sent again when its size changes |
| `EachScreens.kt` | One each: a virtual screen for every admitted paired device (made one at a time), its cell, its place kept per device, 15 s of grace, guests removed, the question of where it goes (`ScreenAsk`) |
| `ScreenClient.kt` | this PC as R: the viewer window, decoders, speakers, the input while control is granted; with "Ask for control at the first click", a gesture in the picture asks again after an expiry, a lock, busy or conditions gone, never after a no |
| `AppState.kt` | starts the host on the archive; everything the window shows; answers bound to the question they were given for |
| `AppDebug.kt` | debug switch of the native audio engine (terminal only) |

### ui/

| File | Responsibility |
| ---- | -------------- |
| `MainWindow.kt` | Swing frame + Compose panel, tray where the system has one; never minimises itself |
| `SessionBadge.kt` | who is watching or controlling, always visible, with Stop (section 7) |
| `DesktopUI.kt` | the shell: navigation rail (Share, Watch, Devices, Settings, Quit), the event list, and the questions drawn inside the window (no popups) |
| `SharePage.kt` | sharing this PC: status, Start/Stop, the viewers (Remove, Stop and revoke), the pairing window (Show a code, Show a PIN) |
| `WatchPage.kt` | watching another device: the paired devices, pairing by code or by PIN (the devices near by that show one), guests, the comparison of the six digits |
| `DevicesPage.kt` | the pairs: name, code of the pair, screen and control permissions (with the text of "always"), control without confirmation, the longest grant and "also while someone uses this PC" (each raise behind the words of section 40.3), paused requests, rename and remove |
| `SettingsPage.kt` | the settings by section, list on the left and rows on the right; the switch of control without confirmation (Access), start sharing when the program opens, open at login (Window) |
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
| commands and events | native/wfss-host `api.rs`, core `WfssHost.kt` | AppState, ScreenServer, ScreenClient / the host | the native host / AppState |
| `WfssVideoSource` | core/WfssMedia | ScreenServer | DesktopVideoSource, GpuNativeSource |
| `WfssFrameSink` | core/WfssMedia | video sources | ScreenServer |
| `WfssVideoSink` | core/WfssMedia | ScreenClient | DesktopVideoSink |
| `WfssAudioCapture` | core/WfssMedia | ScreenServer (AudioPump) | EngineAudioSource, CableAudioSource |
| `WfssOpusEncoder` / `WfssOpusDecoder` | core/WfssMedia | AudioPump / ScreenClient | FfOpusEncoder / FfOpusDecoder |
| `WfssSpeaker` | core/WfssMedia | ScreenClient | JavaSoundSink |
| `WfssLinks` | core/WfssLan | `Lan.localAddresses` | `Lan.PHYSICAL`, `DesktopLinks.rule` |
| `ScreenCapture` | platform/DesktopVideo | DesktopVideoSource | GrabberCapture, WaylandCapture |
| `InputBackend` | platform/InputInjector | InputInjector | RobotBackend, PortalBackend |
| `VideoWindow.Handler` | ui | VideoWindow | ScreenClient |

Rules that every implementation keeps:

- `ScreenCapture`: a frame from `grab()` is valid until the next `grab()`
  or `close()`, and only the thread that reads the frames calls either.
- `WfssVideoSource.configure()` returns at once and produces exactly the
  width and height the host chose; the work happens on the source's own
  thread. A frame goes to the host only tagged with the configuration of
  its size.
- Every buffer that held a picture or sound is overwritten before it is
  released, where the code owns it: the access units handed to the host,
  the FFmpeg frames (`Ff.wipe`), the native sound buffers (`ae_wipe`), the
  JVM sound buffer (`wipeBuffer`), the decoded audio. The host erases its
  own copies.
- `WfssLinks.allows()` is cheap and may be called often.

## 4. Threads

| Thread | Owner | Does |
| ------ | ----- | ---- |
| `wfss-host` | native host | every call into the bundle and WFAS v3 |
| `wfss-listen`, `wfss-conn-rd`, `wfss-conn-wr`, `wfss-udp`, `wfss-connect` | native host | sockets: they only move bytes |
| `wfss-disk` | native host | writes of the archive |
| `wfss-events` | WfssHost | reads the events and hands them to AppState |
| `screen-server` | ScreenServer | prepare (portal dialog, encoders), caps, sharing on |
| `wfss-video` / `wfss-gpu-video` | video source | capture, convert, encode |
| `wfss-audio` | ScreenServer | capture, Opus, to the host |
| `wfss-portal`, `wfss-lock` | ScreenServer | the window of the system for a grant; the lock of the screen |
| `wfss-pipewire` | wfss_wayland.c | PipeWire stream, copies the newest frame |
| `input-watchdog` | InputInjector | lets go of keys held by a silent device |
| Swing event thread | ui | everything drawn, every answer to a question |

## 5. Data flows

This PC as T:

```
portal / gdigrab / ddagrab
   -> ScreenCapture.grab()            (newest frame only, in RAM)
   -> Converter (sws)                 (into the encoder's own frame, exact size)
   -> VideoEncoder                    (H.264, keyframes when the host asks)
   -> WfssFrameSink.frame()           (Annex-B access unit, capture instant)
   -> WfssHost.video                  (configuration, keyframe flag)
   -> native host: level, fragments, seal, pace -> UDP 14115
sound: AudioEngine loopback -> PcmFramer -> Opus CBR -> WfssHost.audio
       -> native host: padded to the size of AUDIO, sealed
control: TCP 14114 -> native host (grant, epoch, filters of section 33)
       -> Inject events -> InputInjector -> PortalBackend (Linux) / RobotBackend
```

Who gets in, the pairs, the questions, the grant: all in the native host
(sections 13 to 17, 28 to 32 of the specification). The window shows the
question it was asked to, and gives back the answer to that one only.

This PC as R:

```
native host: probes of WFAS v3, handshake, session, records, media,
             checks before the decoder (section 24.5)
   -> VideoFrame / AudioFrame events -> ScreenClient
   -> DesktopVideoSink: decode -> scale to the window -> paint
   -> FfOpusDecoder -> JavaSoundSink
VideoWindow key/mouse (only while CONTROL_STATE is 1) -> WfssHost.input -> TCP 14114
```

## 6. Privacy: every piece of data, where it lives, for how long

| Data | Where | Lifetime | Seen by |
| ---- | ----- | -------- | ------- |
| settings | `config.properties`, owner-only, no date inside (Windows: `%LOCALAPPDATA%`, never the roaming profile) | until changed or erased | this user |
| places of the screens of the devices (One each) | `screenPlaces` in the settings: a 12 hex digit hash of the code of a pair and a place, at most 16 | until Forget the places, or erased | this user |
| the pictures of the other screens of a row (One each, both as T and as R) | the mosaic buffer of T; the decoded picture of R, of which only the own cell is drawn | wiped when let go | every viewer of that sharing receives them, encrypted |
| the archive of WFSS (pairs: keys, chains, permissions with the limit of a grant and the use while in use, the names given here; the settings of section 6.7 with the switch of control without confirmation) | `archive` in `$XDG_DATA_HOME/wifi-screen-streaming` (macOS: `~/Library/Application Support/wfss/archive`, Windows: `%LOCALAPPDATA%\wfss\archive`), mode 0600, sealed with K_arch | until a pair is removed or everything is erased | this user |
| K_arch | the Secret Service (Linux), the login Keychain (macOS), `archive.key` sealed by DPAPI (Windows) | until erased | this user, through the keystore |
| the lock of the archive | `archive.lock` (empty) | kept | - |
| open at login (only when turned on) | macOS: `~/Library/LaunchAgents/com.cuscus.wifiscreenstreaming.plist`; Linux: `$XDG_CONFIG_HOME/autostart/wifi-screen-streaming.desktop`: the path of the program and nothing else | until turned off | this user, the system at login |
| the last physical input (in use, section 28.1) | memory: one instant, read every half second while control may be asked | while the program runs | the host, as "in use" or not |
| guest pairs | memory of the host | one session | - |
| screen pictures | native and JVM buffers, frames kept by the host for resending (a fraction of a second) | wiped when let go and at session end | the viewers, encrypted |
| sound | a few reused buffers | wiped at stream end | the viewers, encrypted |
| input events, typed text | memory, one message at a time | until applied | nobody else; never the clipboard |
| event list | memory, at most 800 lines | until the program closes | the window |
| codes, PINs, the six digits, session keys | memory | the pairing / session | nobody; erased |
| portal sessions | memory; no restore token for control (persist mode 0) | one grant | the portal |
| addresses of peers | memory | the session | the event list only |
| who is watching | the badge / a transient desktop notification | the session | this screen |
| native libraries | owner-only temp copy (RAM on Linux) | deleted once loaded | - |

Written by nobody, ever: logs, screenshots, recordings, crash reports,
core dumps, heap dumps (the launcher turns them off), statistics,
telemetry, update checks. The JVM refuses agents (`DisableAttachMechanism`).
The files of the previous protocol (`identity.key`, `devices.tsv`,
`transmitters.tsv`) are overwritten and deleted at the first start.

## 7. Security boundaries

- **The protocol** is the bundle, unmodified, run by the native host. The
  Kotlin side never decides who gets in, never sees a key, and never
  builds a record.
- **Network**: the host gets only the IPv4 addresses of the physical
  interfaces (Wi-Fi, Ethernet, USB, hotspot) through `WfssLinks`: never
  loopback, VPNs, tunnels, virtual machines, containers, ZeroTier,
  Tailscale or mobile data. The settings can narrow it to one interface.
  No mDNS, no announcement: a paired device is found by probes of WFAS v3.
- **Questions**: Yes works only after 1 s, No is first, no answer in 30 s
  is a no (the host counts it), after noes the requests of a pair pause
  (section 40.1), and "accept the requests of <name> again" undoes it.
- **Control**: only when the person turned it on (*Settings > Access*),
  only where the lock of the screen can be read, a yes with three digits
  typed on this PC for every grant, a window of the system for every grant
  on Linux, at most 30 minutes, ended by the lock or by *Stop and revoke*.
- **Technical log** (`WfssLog`): off unless the person turns it on
  (Settings > Privacy, or `--debug`). It then goes to the terminal of this
  run only, never to a file. It never carries picture, sound, input, keys,
  PINs or codes; whoever adds a line keeps to that.
- **Seeing who is there**: while a session runs, `SessionBadge` shows who
  watches or controls, with Stop. Windows and macOS: an always-on-top,
  non-focusable banner at the top of the screen and a red dot on the tray
  icon. Linux (Wayland): windows cannot place themselves above others, so
  a transient desktop notification says who; the desktop's own
  screen-sharing indicator shows that the screen is shared. The window
  never minimises itself when control starts.
- **Windows, new screens**: the Virtual Display Driver is installed only
  by the person (a button, then a question that explains it; winget, then
  the permission of Windows). Its pipe is open to every program of the PC,
  as the driver makes it: through it a program can change how many
  virtual screens there are, not see them. This program sends it only
  `PING` and `SETDISPLAYCOUNT`, asks for more screens only when needed,
  never for fewer, and turns its screens on only for a sharing. The
  driver itself is off outside a sharing, and a task of Windows turns it
  off at every start of the PC, so a screen of it can never be left in the
  way.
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
- Anything in `core/` or `native/wfss-host` is shared: change it here, run
  `gradlew check` (and the network namespace test of the README), copy it
  to Android.
- `wfss/` is never edited: a new publication of the bundle replaces it,
  with `wfss.sha256` and the two `WFSS-*.txt` licence copies.
- A command or an event of the host changes `api.rs` and `WfssHost.kt`
  together, field for field.
- A new file written to disk is a privacy change: it must be listed in
  `Config.storedFiles` or `AppState.storedFiles`, shown on the Privacy page
  and added to section 6.
- A new kind of interface to exclude: add its name to `Lan.NOT_LAN_NAMES`
  or `NOT_LAN_WORDS`.
- Dependencies: only Maven Central and Google's Maven (for Google's
  groups). After any version change, regenerate
  `gradle/verification-metadata.xml` and read the diff (README). The
  licences of what ships are in `THIRD_PARTY_NOTICES.md`.
