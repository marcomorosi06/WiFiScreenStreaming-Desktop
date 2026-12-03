# Changelog

All notable changes to WiFi Screen Streaming (Desktop).

## Unreleased - 2026-12-02

### Protocol: WFSS and WFSS-control on WFAS v3

- The protocol is now WFSS and WFSS-control on WFAS v3, from the bundle
  published on 2 December 2026 (`wfss/`, used unmodified, every file checked
  against `wfss.sha256` by `checkWfssBundle`). It replaces WFSS v1 with WSS
  pairing and WFAS v2. The previous protocol was removed on request; this
  version does not speak to older versions of the two applications.
- New native library `native/wfss-host` (Rust, EUPL-1.2): the runtime of
  the bundle (host thread, sockets, archive, JNI), built by Gradle with
  cargo (`buildWfssHost`, `copyWfssHost`, `checkWfssHost`), shared with the
  Android app. Tests include two hosts in two network namespaces.
- Ports: TCP 14114 (control channel), UDP 14115 (media), UDP 14114 (probes
  and pairing of WFAS v3). No mDNS any more: a paired device is found by the
  probes of WFAS v3.
- The sound is the AUDIO of WFSS: Opus at a constant bitrate, encrypted and
  authenticated with the picture. WFAS v2 is gone, and with it the sound
  served to WiFi Audio Streaming clients.
- Pairing with a code (52 characters, or the text of a QR code) or with a
  PIN (eight digits, then six digits to compare); guests for one session.
- Per pair: a name given here, the code of the pair, a screen permission
  (never, ask, always) and a control permission (never, ask).
- Control: asked from the viewer, granted with a yes and the three digits
  shown on the device that asks, a RemoteDesktop portal session of its own
  for every grant on Linux, at most 30 minutes, ended by the lock of the
  screen (logind `LockedHint` on Linux, the input desktop on Windows, the
  session on macOS) or by *Stop and revoke*.
- The archive of the pairs is sealed with K_arch, kept by the Secret
  Service on Linux (libsecret is now required), the Keychain on macOS and
  DPAPI on Windows. The identity key and the lists of paired devices of
  the previous protocol are erased at the first start: pair again.
- Sharing stopped and started again in the same run: the sound encoder is
  stopped with the sharing and asked for again, under a new epoch, at the
  next start (before, the sound and the silencing of the speakers came
  only at the first sharing of a run). The UDP port 14115 is let go at
  once, so that a sharing started right after a stop gets pictures and
  sound. Checked by the end to end test (`tests/netns.rs`).
- Linux: the lock of the screen is read from the session of the process,
  else `XDG_SESSION_ID`, else the graphical session of the user. Before,
  only the first was tried, and a program started by GNOME or KDE (or by
  Gradle) is outside every session: control was never offered ("the lock
  of the screen cannot be read"). The event now says why when it still
  cannot be read.
- Sound received: the speakers keep at most the chosen sound delay ready
  (20, 40, 80, 150 or 250 ms, 80 by default, `--sound-delay` 20 to 500;
  before, up to 200 ms): a packet that would go past it is left out, so
  the delay does not grow.
- Watching a device that asks its person first: the flows of the session
  (picture, sound, control) are taken from the wait, as the host gives
  them only there. Before, they were lost, and the button of control
  stayed off although the other device offered control.
- Control of this PC: smooth scrolling on Wayland (NotifyPointerAxis in
  pixels, 10 per notch, with the end of each series), so a touchpad on the
  other device scrolls as smoothly as one here; Windows and macOS still
  gather whole notches.
- Watching: the wheel sends fractions of a notch (precise wheel rotation),
  sideways with Shift. Shared `core/WfssInput.kt`: SCROLL carries both axes
  in 1/120 of a notch, buttons 4 and 5 (back, forward).

### Interface

- Share: the viewers (remove, Stop and revoke), the pairing window (Show a
  code, Show a PIN). Watch: the paired devices, pairing by code or PIN, the
  six digits to compare. Devices: names, codes, permissions, paused
  requests. Questions follow section 40 of the specification (Yes after
  1 s, No first, no answer in 30 s is a no).
- The command line options of the previous protocol (`--receive`,
  `--port`, `--watch`, ...) are refused or ignored; `--pair-code` and
  `--pair-pin` open a pairing window from the terminal.
- Watch: How to watch has a folded line "More" with the sound delay, from
  the next time a screen is watched.
- The question of control shows the seconds left of its 30, and that
  without an answer the device that asks waits 60 s before asking again.
- Release build (`createReleaseDistributable`, `packageRelease*`): ProGuard
  rules in `compose-desktop.pro` keep the classes bound by JNI (the native
  libraries of this program) and all of JavaCPP and JavaCV, which load by
  reflection, and silence the optional integrations of JavaCV that are not
  shipped (Maven, OSGi, SLF4J, JOGL, JavaFX, libGDX, Android, CPython).
  Before, ProGuard stopped on 930 unresolved references.

### Virtual screens (Linux, KDE Plasma)

- Share > This PC > Screen for the viewers: Mirror (as before), Extend (a
  new virtual screen, made by the ScreenCast portal as source type 4,
  placed left, right, above or below the main screen), Only WFSS (the same
  virtual screen, with the screens of this PC turned off). One click
  switches between Extend and Only WFSS without a new sharing; to or from
  Mirror the sharing starts again. Command line: `--screen
  mirror|extend|only`, `--screen-side left|right|above|below`.
- Never without a screen: the screens of this PC are turned off only while
  the virtual screen is on, someone is watching it and a guard process
  runs; a window asks to keep it and they come back after 15 s without an
  answer (also when no window can be shown); they come back after 3 s
  with nobody watching, when the virtual screen or its portal session
  ends, on Stop and on exit. The guard (bash, ignores SIGINT, SIGHUP,
  SIGTERM, SIGQUIT) brings them back when this program dies or is silent
  for 6 s. Only WFSS is never saved as the mode to start with. After a
  forced restart the virtual screen no longer exists and the desktop uses
  its configuration for the physical screens alone.
- Control is never offered with a virtual screen (Extend, Only WFSS).
- The place can change while sharing: the side (left, right, above, below)
  at once, or by dragging the WFSS screen on a map of the screens (Share >
  This PC), as in the display settings (big numbers, Apply and Cancel); on drop it snaps to the nearest
  side of a screen of this PC, touching it and covering none, and it is
  checked again before it is set. With the screens of this PC off the place
  is kept for when they come back.
- Only WFSS: the virtual screen of the portal is taken as on when it is
  among the screens and its portal session is alive; kscreen-doctor
  reports it as not enabled, so Only WFSS was always refused ("the virtual
  screen is not on").
- Only WFSS: when the screens of this PC come back for any reason other
  than choosing Extend (no answer, Back, nobody watching, the virtual screen
  gone, a refused change), the sharing ends: the viewers never turn into a
  screen next to this one by surprise. The question is a dialog of the app
  (Material 3, the seconds left), no longer a Swing window; the 15 s limit
  still does not depend on it. The side and the map are shown in Extend only.
- The map is there before Start too: the screens of this PC (read with
  `kscreen-doctor`) and the WFSS screen where it will go, the size of the
  main screen until the desktop gives its own. A place applied on the map is
  kept (`screenPlace`, relative to the main screen) and used at Start when
  it still fits, otherwise the side; choosing a side forgets it.
- Placing is read back and tried again up to 4 times (the desktop may still
  be setting up the new screen); a failure says what kscreen-doctor said or
  where the desktop put it. `kscreen-doctor -j` is read without its stderr
  (the warnings of Qt broke the JSON), sizes come from the current mode, and
  the new screen is told apart among several by its name (Virtual...) or the
  size of the portal, within 10 s; the events say which one was found, or
  which screens were seen. Screens are named by their name, not by the
  number of `kscreen-doctor`: that number changes from one run to the next
  when a screen is added, so the physical screen was taken for the new one
  (seen as "found 2:HDMI-A-1"), the virtual screen was never placed and the
  guard would have named the wrong screens. Before, a screen that was not found was left
  where the desktop put it (right) and Only WFSS never turned anything off.
- The layout goes through `DisplayLayout`, one per desktop: KDE Plasma
  (`kscreen-doctor`, from a system directory only, outputs named by name)
  for now; GNOME and wlroots can be added behind the same interface. Other
  desktops fall back to Mirror and say so.
- Native: `nativeOpenVirtual` in `wfss_wayland.c` (no input, persist mode
  0, no restore token; refused when the portal has no source type 4).

### Licences and dependencies

- Virtual screens: `kscreen-doctor` (libkscreen, GPL-2.0-or-later) and
  `bash` (GPL-3.0-or-later) are run as separate programs of the system,
  not linked and not shipped (THIRD_PARTY_NOTICES, "Used from the system").

- Added: the WFSS protocol library (MIT), WFAS v3 and its primitives
  (HACL*, KaRaMeL, libcrux, fiat-crypto: MIT, Apache-2.0, BSD-1-Clause),
  zeroize (MIT), Unicode data (Unicode-3.0), the Rust standard library
  (Apache-2.0); their texts in `src/main/resources/licenses/WFSS-MIT.txt`
  and `WFSS-THIRD-PARTY.txt`.
- Removed: Bouncy Castle, JmDNS, SLF4J (and `BouncyCastle.txt`,
  `SLF4J.txt`).

### Declared deviations

- See `DEVIATIONS.md`: Windows and macOS, decoder and encoder not yet
  isolated (sections 36, 37), no locked memory, dumpable again while a
  portal session opens (xdg-desktop-portal reads /proc/<pid>/root), no
  kernel timestamps,
  IPv4 only, no suspension inhibitor, control on desktops not yet proved.
