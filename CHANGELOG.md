# Changelog

All notable changes to WiFi Screen Streaming (Desktop).

## 1.0.0 - 2026-12-07

The first public release. Version numbers are plain numbers from now on
(MAJOR.MINOR.PATCH); the tag is v<version>.

### The firewall

- Settings > Network > Firewall, from the firewall helper of WiFi Audio
  Streaming, with the ports of WFSS (TCP 14114, UDP 14114 and 14115). On
  Windows, after a button and the permission of Windows, two inbound rules
  through netsh (private and domain networks), and a Check; on Linux the
  firewalld or ufw command to copy, nothing run; on macOS where to allow
  the program (Local Network and the firewall). DEVIATIONS.md, section 11.

### Control without confirmation, and the limit of a grant

- The WFSS bundle is the publication of 7 December 2026: section 28.1 of
  the specification, control without confirmation. For one pair the person
  on the controlled computer can give up the question and its code: it
  takes the switch of the device (settings, byte 1, bit 5) and the control
  permission of the pair at 2, both off by default, both raised only by a
  gesture there, never during a grant. By default it holds only while the
  computer has not been used for 5 minutes. Every other condition and end
  of a grant holds (the lock, the pause after a no, Stop and revoke, the
  indicator); lowering the pair or the switch ends at once what had no
  confirmation; an alarm of the keys of the pair sets it back to "ask".
  Nothing changes on the wire: a device that controls works as before.
- The longest a grant lasts is now chosen per pair (section 32.1): 30
  minutes (the default), one, four or eight hours, or no limit. A shorter
  limit holds at once; a longer one cannot be set during a grant.
- The pair record of the archive is 792 bytes (bytes 790 and 791) and the
  rule "one state, one record" covers the permissions; a stored control
  permission 2 now means without confirmation. Archives written by earlier
  development builds are not read (the program says so and erases nothing):
  erase them in Settings > Privacy and pair again.
- Every permission of a pair (screen, control, limit, use while in use) is
  raised or lowered by itself: a lowering holds at once, a raise only when
  it is on the disk; the switch of the device follows the same rule. The
  fuzzers of the grant and of the writer check it with new properties
  (G-8 to G-10, W-7 field by field), and the test vectors carry a record
  without confirmation.
- Devices: Control this PC: never, ask every time, without confirmation;
  the longest grant; "Also while someone uses this PC". Each raise shows
  the words of section 40.3 and, for control without confirmation, waits
  5 s and a tick that you understand.
- Settings > Access: "Allow control without confirmation" (Windows and
  macOS; on Linux the window of the desktop appears at every grant), and
  "Start sharing when the program opens". Settings > Window: "Open when you
  log in" (macOS: a launch agent; Linux: an XDG autostart entry; listed in
  Settings > Privacy).
- Watch: "Ask for control at the first click": a click, a key or a scroll
  in the picture asks for control at the start and again after an expiry,
  a lock, busy or conditions gone, never after a no.
- The banner and the tray say "controls this computer without
  confirmation" during such a grant.
- In use: the last input that the system reports (`GetLastInputInfo` on
  Windows, the HID system state on macOS), less the input this program
  injected (DEVIATIONS.md, section 1).

### Licences, built and checked like the rest

- FFmpeg was described as LGPL-2.1: the JavaCPP Presets build it with
  `--enable-version3`, so it is LGPL-3.0-or-later (GPL-3.0-or-later in the
  `-Pgpl=true` build). NOTICE, README and THIRD_PARTY_NOTICES say so.
- `src/main/resources/licenses/` now carries the licence text of every
  component inside the packages: FFmpeg and each of the libraries built
  into it (zlib, LAME, Speex, Opus, opencore-amr, vo-amrwbenc, OpenSSL,
  OpenH264, libvpx with its patent grant, FreeType, HarfBuzz, libxml2, SRT,
  libwebp, libaom and SVT-AV1 with the AOMedia patent licence, zimg;
  mfx_dispatch, nv-codec-headers, alsa-lib, libva; x264 and x265 for the GPL
  build), JavaCPP, JavaCV and the Presets, Kotlin (with its NOTICE),
  kotlinx.coroutines, ZXing, Skia and the libraries built into it, the GCC
  runtime exception and the mingw-w64 runtime. Its `README.txt` says which
  text covers what, with versions; `wifi-screen-streaming/NOTICE.txt` gives
  the licence of the packages as a whole and where their source is.
- Every copied text is pinned by commit and SHA-256 in
  `scripts/licence-copies.lock`, fetched from its project's repository at
  the version shipped. The build checks the copies, `files.txt` and the
  README (`verifyLicenceCopies`, on every build);
  `scripts/check-licence-copies.py --online` reads every text upstream
  again. The DNG SDK's texts (in Skia) and libdrm's licence (the header
  of its xf86drm.c, an excerpt the lock pins by lines) are the copies
  already pinned in WiFi Audio Streaming, checked again here.
- `licence-inventory.lock` and `checkLicenceInventory`: every jar of the
  packages, with its exact version, and every native file inside the
  JavaCPP jars, each with the texts that cover it. A package with anything
  the inventory does not cover is refused. Made once per platform with
  `-PwriteLicenceInventory=true`.
- Settings > About: the version, the licence, and every licence text,
  readable in the program.

### Releases

- `.github/workflows/release.yml`: for every v* tag, checks the tag against
  the version, the WFSS bundle, every licence text online, the Gradle
  wrapper, the verification and inventory files; builds .deb and .rpm,
  .msi and .dmg each on its own system, with the dependencies verified and
  the inventory checked; packs the Corresponding Source; and only then
  drafts the release with SHA256SUMS. Every action is pinned by commit.
- `scripts/package-sources.sh`: the program at the tag, the JavaCPP Presets
  at the commit of 1.5.14, and FFmpeg with every library its build
  downloads, each checked against `scripts/ffmpeg-sources.lock`.
  A source the project moved (zlib.net keeps only its latest release at
  the top) is taken from the project's official archive (zlib.net/fossils,
  then madler/zlib's GitHub release), still checked by SHA-256; the lock
  records the address actually used.
- Reproducible releases: every package is built twice, by two independent
  machines from different folders, time zones, umasks and locales, and the
  two must agree before there is a draft (the .deb and .rpm byte for byte;
  every file the .msi and .dmg install). Jars without file times and in a
  fixed order; native libraries with their folders written as `/src`
  (`-ffile-prefix-map`, `--remap-path-prefix`) and no time stamps
  (`--no-insert-timestamp`, `ZERO_AR_DATE`); packages dated by the tagged
  commit (`SOURCE_DATE_EPOCH`). `scripts/tree-manifest.py` lists a folder by
  SHA-256 for the comparison. The Windows libraries were checked here:
  built in two folders, identical, with no time stamp and no path inside.
- Gradle's dependency verification lives in
  `scripts/gradle-verification-metadata.xml` (written by
  `scripts/write-gradle-verification.sh` on each system) and is copied into
  `gradle/` only for the release build, with `--dependency-verification=strict`:
  an IDE no longer meets it, and nothing is trusted by name.
- `core/WfssPlayout.kt`: the playout queue reads its ends with `first`/`last`
  (no nullable calls; the same file as on Android).
- SECURITY.md: how to report a vulnerability, and what the program can and
  cannot reach.
- `version` is 1.0.0, as `appVersion` and `AppInfo.VERSION`.
- The first inventory (Linux x86-64) showed `libdrm.so.2`, `libva.so.2`
  and `libva-drm.so.2` inside the FFmpeg jar: their licences are in, and
  the guesses for native files now come before those for jars (they had
  given FFmpeg's licence to every file of its jar). jbr-api, JSpecify,
  kotlinx.serialization, kotlinx-datetime and atomicfu are Apache-2.0.
  `licence-inventory.lock` is committed, read line by line.
- `build.gradle.kts`: `ZipFile` is imported (inside a task class of the
  script, `java.` named the `java` extension of the project, not the package).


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

### One each: a screen of its own for every device (Linux, KDE Plasma)

- Share > This PC > Screen for the viewers > One each (`--screen each`):
  every paired device that watches gets a new virtual screen of its own,
  next to the screens of this PC, up to 4. Start asks the desktop for
  nothing; the screen of a device is made when it is let in (its yes, or
  permission Always), and kept with its windows for 15 s after it stops
  watching, so that it finds them again if it comes back.
- No change of the protocol: WFSS sends one picture to every viewer
  (section 26), so the screens travel together in one picture, side by
  side (the mosaic, `platform/Mosaic.kt`): cells of one size, exactly 16:9,
  in one row. A new device always gets a cell at the end, and a cell never
  moves while its device watches (a cell let go stays free until every cell
  after it is free), so each receiver knows its own (core/MosaicView, the
  same in the Android app) and shows only that one. A receiver that knows
  nothing of this shows the whole row. The size of the picture changes with
  the number of screens: the host is told again (caps) and chooses new
  values for the encoder.
- While its screen is being made, the cell of a device shows "Getting your
  screen ready" with the turning shape of the app (drawn with Java2D, no
  name in it); a free cell is drawn as an empty frame.
- The first time a device watches, a question shows the map with its new
  screen highlighted: drag it, then Keep this place; the place is kept for
  that device only (`screenPlaces` in the settings, by the first 12 hex
  digits of a SHA-256 of the code of the pair: nothing that names it; at
  most 16 devices; Forget the places on the Share page). Not now asks again
  next time. A new screen goes on the chosen side, past the screens already
  there.
- The map of the Share page shows every screen of the devices with their
  names; any of them can be dragged and applied, and the place is kept for
  its device.
- Guests are removed at once: they would see the screens of the others.
  Control is never offered. The Share page says that every device receives
  the whole picture, the screens of the others included.
- Stop closes every portal session (the desktop removes the screens) and
  puts the screens of this PC back where they were before the first one.
- Watching a PC in One each (this PC as receiver): the own cell is shown,
  found once the shape of the picture stays the same for 1.2 s (until then
  "Getting your screen ready"); a button of the bar goes to another cell,
  or to all of them.
- `VirtualScreens` has a group mode (no guard, no question, places
  computed on the screens as they are now, the other virtual screens of
  the group included). Switching between Extend and Only WFSS still keeps
  the sharing; any change to or from One each starts it again.

### New screens: sharper picture, a clearer map, simpler settings

- Sharper picture in One each. The host takes the smallest size that the
  viewers ask for, and the viewers asked for the width of their own screen,
  so a row of two screens arrived at half its size and was blown up. Now
  this PC, when it watches, asks for up to 4096 pixels of width (the height
  is still that of its monitor), and so does the Android app. The size told
  to the host for the mosaic is kept within 4096 a side, where hardware
  H.264 encoders stop (before, three or four screens asked the encoder for
  more and it did not open), and the ceiling of the bitrate grows with the
  number of screens. Two devices get the full 1920 x 1080 of their screen;
  three or four share 4096 pixels of width.
- The map of the screens, rewritten: every box says what it is (the screens
  of this PC by their connector, "HDMI 1", "DisplayPort 2", "Built-in
  screen", with their size and "Main"; a new screen by the device it is
  for, in a colour of its own) and a legend under the map says it again; no
  more numbers. While dragged, a dashed frame shows where the screen will
  snap; it moves when dropped, with no Apply, and arrows put the chosen
  screen on a side of the main screen; Undo for 10 s. A dropped screen
  stays where it was dropped until the desktop reports it there. Updates
  from the desktop no longer interrupt a drag (before, every new reading
  of the screens restarted the gesture and reset the map), and the frame
  of the map stays still while dragging, then glides.
- Share > This PC: the screen for the viewers is three questions instead
  of a row of modes: what they see (This screen, or New screens, two cards
  with a drawing), how many (one for everyone, one for each device), and a
  switch to turn the screens of this PC off while watched. Then the map,
  live while sharing or as it will be at Start.
- The screens of this PC can be turned off in One each too (each-only,
  `--screen each-only`), with the safeguards of Only WFSS
  (`platform/ScreensOff.kt`): only while a device watches its screen and a
  guard runs; a question to keep it, back after 15 s without a yes, after
  3 s with nobody watching, when the screens of the devices are gone, on
  Stop and on exit; every return not asked for ends the sharing. When they
  come back the screens of the devices are placed again one at a time. The
  switch works while sharing, without a new sharing; each-only is never
  saved as the mode to start with.
- One each: a device seen for the first time goes where the map before
  Start put the new screen (`screenPlace`), else on the chosen side.
- Share > This PC > This screen: a switch lets paired devices ask to
  control this PC (the same setting as Settings > Control of this PC, with
  the same warning before it turns on). It takes effect while sharing: the
  host is told at once, a grant in course ends when it is turned off, and a
  device already watching can ask once it watches again. Shown only with
  This screen: control is never offered with new screens.

### Pairing with a QR code, and a quieter window

- The pairing window with a code shows its QR code (ZXing core, drawn in
  memory as rounded modules on a light card, never saved): a phone scans
  it from Receive > With a code > Scan. The code is still shown, and can
  be selected and copied, for a PC that types it.
- Pairing with a code (typed or scanned): no six digits to compare any
  more. In WFAS v3 only a PIN has digits to compare; with a code the code
  itself is the proof, and the side of the window is not given the digits
  at all, so the device that typed or scanned showed digits that could not
  be found on the other screen. Now it says to answer yes on the other
  device, and the question there says why there is nothing to compare.
- Share and Watch say only what a person needs: the addresses of this PC,
  where the key of the archive is kept, how devices find this PC and the
  route of the screen moved to Settings > Details, with the technical log.
  The event list stays under each page, and its lines can now be selected
  with the mouse and copied. A line about photos of the code left the
  pairing window.

### The picture stopping for a moment with the screens of this PC off

- With the screens of this PC off (Only WFSS, and One each with them off)
  the safeguard read the screens with `kscreen-doctor -j` every second to
  check that the virtual screen was still there: a new Qt program and a
  query of the configuration of KWin each time, which can make the
  compositor skip frames (seen as the picture stopping for about two
  seconds, often, also over USB tethering). Now the check of every second
  is the portal session and its stream (a stream that failed or ended
  counts as gone, `WaylandSession.lost`), and the screens are read only as
  a backstop every 30 s. The other safeguards are unchanged.

### New screens or nothing on Linux too; restart; Experimental on Windows

- Linux: with New screens chosen on a desktop that can make them (KDE
  Plasma, GNOME 47 or later), a new screen that does not come (the window
  of the desktop closed or cancelled, the screens not readable) ends the
  sharing before anything is sent, as on Windows, instead of sharing this
  screen; a desktop that cannot make them still shows and shares This
  screen. One question for every system (`ScreenServer.onNewScreensFailed`,
  NEW_SCREENS_*): no permission, the desktop made none, a restart needed,
  or another error, each in plain words, with OK or Use This screen.
- Windows: when Windows will change the driver only after the PC restarts
  (pnputil 3010, or the device flagged so: `DN_NEED_RESTART`,
  `CM_PROB_NEED_RESTART`, read by `nativeVddDevice`), the question says to
  restart the PC and start again.
- Windows: New screens carries an "Experimental" label, and the question
  before installing the driver says so in plain words (not yet tried on
  many PCs; Stop always puts the screens back, Remove takes the driver
  away; an issue on GitHub helps).

### Remove takes the driver away for good, with one permission

- Remove no longer goes through Virtual Driver Control (its Uninstall was
  hard to finish): with one permission of Windows, one `cmd.exe` of
  System32 runs `pnputil /remove-device` on the driver's device,
  `pnputil /delete-driver oemNN.inf /uninstall /force` on its package
  (the name read from the device's key, checked to `oemNN.inf`), and
  `schtasks /Delete` of the task of the start of the PC. The instance id
  must be letters, digits and `\ _ . -` only (nothing cmd.exe reads as a
  command), the rest is fixed. Done when Windows no longer lists the
  device; then the app Virtual Driver Control goes with winget.
- Seen in a virtual machine: a driver turned on by hand, with the setup
  not finished (no task of the start of the PC yet), stayed on after a
  restart. The Share page asks to finish the setup whenever it is missing.

### New screens or nothing

- With New screens chosen on Windows, the sharing never falls back to
  this screen: when the driver cannot be turned on (the permission of
  Windows not given, or an error) or the new screen does not come, the
  sharing ends before anything is sent, and a question says why in plain
  words (the driver is kept off outside a sharing, so it needs the
  permission each time), with OK or Use This screen.
- Turning the driver on or off is judged by what Windows says of the
  device afterwards, not only by the exit code of pnputil (it ended with
  1167 in a virtual machine); if the device did not change, pnputil is
  asked once more by the hardware id of the driver (`Root\MttVDD`,
  Windows 11 21H2 and later). The instance id is in the event list.

### The driver is off whenever nobody shares

With the driver installed, a virtual machine started with a mouse that
clicked nothing, and Win+P could not undo it; turning the driver off in
Device Manager did (most likely a screen of the driver that Windows turned
on at start, and made the main one). This must never happen, so:

- The device of the driver is now turned off (disabled) outside a
  sharing: on at Start and off at Stop with `pnputil` of System32 and the
  permission of Windows each time (`platform/VddPower.kt`; the library
  runs it with ShellExecuteEx "runas" and reads the device with SetupAPI).
  Refused at Start: the sharing goes on with This screen.
- A task of Windows, made once after installing (one permission), turns
  the driver off at every start of the PC, as the system and before anyone
  logs in (`schtasks`, folder "WiFi Screen Streaming"): whatever happened
  (a crash, a power cut, a refused permission), the PC starts without it.
  Remove deletes the task too. Kept in the settings as `vddBootTask`.
- Installing ends with these two permissions ("Almost done"); refused,
  the page says the setup is not finished, with Finish setup, and new
  screens wait for it.
- If the driver is on while nothing uses it (a sharing that did not end
  well), the Share page says so with Turn it off.
- New screens are offered when the driver is installed, on or off.
- Virtual machines: the question before installing adds a plain warning
  (the mouse of the machine may click in the wrong place while the driver
  is on). The adapters of the PC are read by name to tell one.

### New screens on Windows, part 3: the page, the driver, the documents

- Share > This PC is now on Windows too (where `wfss_screens` loads), with
  the same three questions and the map as on Linux.
- `ui/DriverSetup.kt`: when the Virtual Display Driver is missing, a card
  says what it is for and offers "Install the driver". Before anything
  happens a question explains it in plain words: what it is (free, open
  source, MIT, by the VirtualDrivers project, not part of this program,
  removable with Remove), how it gets here (winget, from its
  official source; Windows asks for the permission), privacy (it sends
  nothing; its screens are on only while sharing), and what is good to
  know (other programs on the PC can tell it how many virtual screens to
  have, which does not let them see the screens; when that number
  changes the screens blink). "Not now" is the easy answer. Installing
  shows a progress bar, then Ready; refused, failed, or no winget each
  say so simply, with Try again or the page of the driver. Once
  installed, one quiet line with About and Remove (not while sharing).
  Motion: a short fade with a slight scale between the steps, the size
  following with a spring, and the tick of Ready popping in once.
- `platform/VddSetup.kt`: runs winget of this user from its fixed place
  (`%LOCALAPPDATA%\Microsoft\WindowsApps`, never through PATH) with fixed
  arguments and the fixed package id `VirtualDrivers.Virtual-Display-Driver`
  from the winget source, only after the button and the yes; then waits
  for the driver to answer and turns off the screen the driver turns on at
  first. Only the last lines of winget's output go to the event list.
- `DisplayLayouts.supported` is a state of the window, read again every
  5 s off the thread of the window, and at once after installing or
  removing the driver: the page follows by itself.
- The screens of Windows have names for people: "Screen 2", with the model
  of the monitor when Windows knows it, and "Virtual screen 3" for the
  driver's (`WindowsLayout.title`), instead of DISPLAY2.
- Words: "On KDE Plasma, GNOME 47 or later, and Windows, for now."; on
  Windows without the driver, "Needs a small free driver: see below.". A
  greyed-out choice is no longer written in red.
- "New screens" not available (Windows without the driver, other
  desktops) is drawn greyed out, as Material 3 draws a disabled control:
  title and drawing at 38%, a lower container, no accent border; the line
  that says why stays readable. It comes back with a soft fade when the
  driver is installed.
- THIRD_PARTY_NOTICES (the driver and winget, used, not shipped), README,
  BUILDING, ARCHITECTURE updated.

### The driver is installed through its own app

- The winget package `VirtualDrivers.Virtual-Display-Driver` is the
  project's app, Virtual Driver Control, not the driver: after winget the
  driver did not answer ("not installed"). Now Install gets the app with
  winget (if it is not there yet), opens it, and the page says to press
  Install there and say yes to Windows; it carries on by itself when the
  driver answers, with "Open it again" and "Cancel" (waits 15 minutes at
  most). Remove opens the app for Uninstall, waits for the driver to go,
  then removes the app with winget. The words of the question, the
  notices, README, BUILDING and ARCHITECTURE say so; a hint names the
  Visual C++ Redistributable the driver needs.
- Virtual Driver Control would not open ("IOException"): the alias of
  winget is a link, and the shell of Java refused it. Now the real file
  is opened, and if the shell of Java still refuses, `explorer.exe` of the
  system opens it as a double click (so Windows can ask for the
  permission); the event list says why it refused.
- Virtual Driver Control is opened only when it is the file winget put
  in this user's WinGet folder and Windows finds its Authenticode
  signature valid and of SignPath Foundation (`nativeSigner` in
  `wfss_screens`: WinVerifyTrust, revocation from the cache only, a
  revoked certificate refused; wintrust and crypt32 linked). It is opened
  by `explorer.exe` straight away (the shell of Java refused the file).
  Checked by hand on version 25.7.23 of the winget package: the download
  matches the SHA-256 of Microsoft's manifest, the app, the driver
  (MttVDD.dll, x64 and ARM64) and its catalog are signed by SignPath
  Foundation (GlobalSign chain, time stamped), the catalog covers the
  driver's files, and devcon.exe inside is signed by Microsoft.

### New screens on Windows, part 2: capture and the modes

- `platform/NewScreens.kt`: one new screen of a sharing, whatever the
  system (`NewScreen`): the portal session on Linux (WaylandSession), a
  screen of the Virtual Display Driver on Windows (`VddScreen`). The
  driver's screens are there all the time, turned off; one is turned on
  for a sharing (to the right of everything, then placed as on Linux) and
  off again at the end. When more are needed the driver is asked for more
  once (its screens blink as it starts again), never for fewer; screens
  that Windows turns on by itself then are turned off again; the screens
  of the driver the person keeps on for their own use are left alone.
- One for everyone, Only WFSS, One for each device (the driver gets 4
  screens at the start of the sharing, one blink), the map, the main
  screen and the screens of this PC turned off all work on Windows with
  the same code as on Linux; the guard of Windows puts the screens back if
  the program dies.
- `FollowingCapture`: a new screen of Windows is captured with gdigrab,
  which works on every card and in virtual machines, and followed when it
  is moved on the map (read every second, the capture opened again there).
- The new screen is told apart among the screens of Windows as one of the
  driver's that came on (on Linux, still a new name).
- `wfss_screens`: when the main screen is turned off, another one that
  stays on becomes the main one (Windows refuses the change otherwise).
- New screens are offered on Windows when the driver is installed and
  answers (checked again every 5 s, so installing it while the program
  runs is seen).

### New screens on Windows, part 1: the base

Parts 1 and 2 are in; the words and the look of the Share page for Windows,
the help to install the driver and the documents come in part 3.

- `src/main/native/wfss_screens_win.c` (Windows only, never built on Linux
  or macOS): reads the screens of Windows, turns them on and off, moves
  them and chooses the main one (ChangeDisplaySettingsEx, the main screen
  kept at 0,0), sends the two commands the program uses (PING,
  SETDISPLAYCOUNT) to the Virtual Display Driver through its named pipe,
  and holds WfssGuard, the guard of Windows, run by rundll32.
- `platform/WindowsLayout.kt`: the DisplayLayout of Windows on that
  library; the screens of the driver are told apart by their monitor
  (MTT1337) or adapter (MttVDD).
- The guard is now asked of the layout (`DisplayLayout.guardArgv`): bash
  with the same fixed script on Linux, rundll32 with WfssGuard on Windows.
- The Virtual Display Driver (VirtualDrivers, MIT) is not part of this
  program and is never downloaded by it on its own.

### Closing the window quits, by default

- "Closing the window keeps the program running" is now off by default on
  every system: closing the window ends the program unless the person
  turns it on in Settings > Window. A settings file that already holds a
  value keeps it.

### Windows capture, and a smaller badge

- Windows, GDI capture (gdigrab): a read refused for a moment (frequent in
  a virtual machine) left the grabber empty for good, and the sharing sent
  only its first picture ("the capture ended"). After three empty reads
  the grabber is started again; only five restarts within 10 s end the
  capture.
- Windows, Desktop Duplication (ddagrab): where it cannot open (no
  Direct3D 11 card: virtual machines, remote desktop) the GDI capture is
  used instead of no picture at all, and the capture label says so.
- The badge is smaller (one line: who and what, Stop, and a button to
  fold it) and folds into a small round button at the top of the screen;
  a click opens it again. Each session starts with it open. Folding and
  opening are animated: one shape that shrinks and grows on a spring, the
  words and buttons sliding in and out, the colour following. The window
  is only as large as what it shows (its transparent part would still take
  the clicks): folding, it shrinks after the animation; opening, it grows
  before it. Folded, the button also moves up, 2 dp from the top edge
  of the screen instead of 8.

### Building, and the badge on Windows and macOS

- `BUILDING.md`: how to build on Linux, Windows and macOS step by step,
  the options of the build and the common errors; linked from the README.
- The badge that says who is watching or controlling this PC (Windows,
  macOS) is now a Material 3 pill in the colours of the theme: the error
  container, an icon of what is happening, who and what, and one button
  ("Stop sharing", or "Stop and revoke" while controlled). It sits in a
  window without frame and with a transparent background, outside the
  task bar; where such a window cannot be made, the plain red bar of
  before is shown.

### The WFSS bundle builds on Windows

- `wfss/crates/wfas3-sys/build.rs` (bundle): the check of `wfas-v3/`
  against its manifest compared paths joined with `\` on Windows with
  the `/` of the manifest, so it always failed there. The paths are now
  written with `/` before the comparison (Windows only); nothing else of
  the bundle changes. `wfss.sha256` has the new hash of that file.
- `.gitattributes`: Git never changes the line endings of `wfss/` and
  `wfss.sha256`, which a clone on Windows did (core.autocrlf), failing
  checkWfssBundle.

### Dialogs

- The dark veil behind a dialog no longer lights up when the mouse goes
  over it (it was clickable with the hover highlight of a button).

### The icon in the task bar

- On Wayland the task bar showed a generic icon: the desktop finds the
  icon through the application id of the window (`wifi-screen-streaming`)
  in a desktop entry of the same name, and there was none. The app now
  writes `~/.local/share/applications/wifi-screen-streaming.desktop`
  (hidden from the menus, NoDisplay) and its icon in
  `~/.local/share/icons/hicolor/256x256/apps/`, in the folders of the
  user (XDG_DATA_HOME), only when they are missing or different. Also for
  a run from the sources.

### The QR code of the pairing window

- Release builds (ProGuard): ZXing is kept whole. The shrinker could
  unbox its enums, which it reads with Enum.valueOf, and the QR code did
  not appear, without a word.
- When a QR code cannot be made, the window says so in red ("type the code
  instead") instead of leaving an empty place.

### New screens on GNOME too

- Extend, Only WFSS, One for each device, the map, the main screen with
  the taskbar and the screens of this PC turned off now work on GNOME 47
  and later (Wayland) as on KDE Plasma: `platform/GnomeLayout.kt` reads the
  screens with `gdbus` (org.gnome.Mutter.DisplayConfig.GetCurrentState)
  and sets them with `gdctl set`, keeping the mode, scale and rotation of
  every screen. GNOME calls the new screens Meta-0, Meta-1, ...
- No new dependency: both programs come with GNOME, and are run only from
  system directories, never through PATH. Other desktops stay greyed out.
- Not tried on a real GNOME yet.

### Pairing waits for the sharing to stop

- While this PC shares its screen, Show a code, Show a PIN and pairing
  from the Watch page are greyed out, with "Stop sharing to pair a
  device". While a code is shown the pictures stop for every viewer
  (section 24.4, as written), and with new screens the window of the app
  may be on one of them, where nothing could be reached any more.

### The main screen, with the taskbar

- On the Share page, with New screens, "Main screen, with the taskbar":
  any screen of this PC, the viewers' screen, or (One for each device) the
  screen of any paired device, also before it ever watched, can be made
  the main one of the desktop (KDE Plasma: `kscreen-doctor output.NAME.priority.1`). While
  sharing it changes at once; the choice is kept for the next time (the
  new screen of Extend and Only WFSS, or the screen of a device in One
  each, by the same hash as its place). Before Start, a screen of this PC
  is made the main one at once.
- The choices follow the desktop: what is ticked is the main screen the
  desktop has now, the same as the "Main" on the map. Only the devices
  watching now are listed; one chosen before is named in a line under
  the list until it watches again.
- A new screen that the desktop makes the main one by itself, without
  being asked, gives it back to the main screen of this PC.
- Desktops other than KDE Plasma: New screens and everything under it are
  greyed out ("Only on KDE Plasma for now"), and a mode kept from KDE shows
  as This screen (`DisplayLayouts.supported`).
- Moving a screen no longer sends the priorities of the screens again, so
  a move never changes which screen is the main one; the places are still
  kept relative to the main screen of this PC.
- When the sharing stops, the screens of this PC are put back as they
  were, the main one too (as before). With the screens of this PC off and
  back again, the chosen screen is made the main one again.

### Watching: the code of the pair while the other device is asked

- While the person on the other device is asked, the window of the
  screen shows the code of the pair, large: the question there shows the
  same code, so they can tell which device is asking.
- The line under the window no longer keeps saying "waiting for the
  person ... to say yes" once the other device said yes.
- Technical log: when this PC closes a session because a picture or sound
  datagram failed the checks of sections 24.5 and 25, a line says so (new
  notice 11 of the native host, `MEDIA_REFUSED`, local API only: nothing
  changes on the network). A "protocol error" without it comes from a
  record of the control channel.

### Sound in time on every device watching

- The sound received is always played in sync with the other devices
  watching the same sharing, so that two phones and a PC in one room do not
  echo each other. It follows the synchronised playback of WFAS v3 (section
  10.6) and the playout of WiFi Audio Streaming, inside the application:
  nothing new travels on the network (DEVIATIONS 10). New shared module
  `core/WfssPlayout.kt` (`SyncClock`, `Playout`, `PlayoutPlayer`,
  `SyncedSound`): late sound is dropped, early sound waits, small drifts
  are corrected by one sample in 2000, jumps glide over 2 ms. The sound
  delay of the settings is now the smallest delay of the sync.

### Sound sent: no crackles, less delay

- The capture instant of every AUDIO packet is now the instant its first
  sample was captured (section 25.1: the same clock as the video), worked
  out from the samples read (`SampleClock` in `core/WfssPlayout.kt`). Before
  it was the moment the packet left the encoder, which comes in bursts: the
  receivers in sync dropped or delayed the sound by 20-40 ms at a time,
  heard as crackles, and the sound drifted from the picture.
- Sound that waited more than 80 ms in the capture (the sending thread held
  up) is skipped down to 25 ms (`CaptureCatchUp`), instead of keeping that
  delay for the whole sharing. The positions keep a gap there.

### Licences and dependencies

- Added: ZXing core 3.5.3 (Apache-2.0), for the QR code of the pairing
  window (THIRD_PARTY_NOTICES; its text is `Apache-2.0.txt`).
- One each: the text of the waiting cells is drawn with the sans-serif
  font of the system (through the Java runtime and fontconfig); no font is
  shipped (THIRD_PARTY_NOTICES, "Used from the system"). No new library.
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
  IPv4 only, no suspension inhibitor, control on desktops not yet proved,
  virtual screens and One each (outside the specification, no change of
  the protocol).
