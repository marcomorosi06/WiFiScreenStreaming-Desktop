# Declared deviations from the specification

The protocol of this program is WFSS and WFSS-control on WFAS v3, as
specified in `wfss/spec/WFSS_PROTOCOL.md` (see `WFSS_PROTOCOL.md`). The
bundle in `wfss/` is used unmodified. This file lists, without softening,
what the Desktop program does differently from the specification, and
why. Each item is also said in the code where it happens.

## 1. Windows and macOS

The specification describes the desktop as Linux with Wayland. This
program also runs on Windows and macOS, with the nearest equivalents:

| Specification | Windows | macOS |
| ------------- | ------- | ----- |
| K_arch in the Secret Service (6.2) | sealed by DPAPI for this user, in `archive.key` next to the archive (`%LOCALAPPDATA%\wfss\archive`) | one item of the login Keychain, this device only (archive in `~/Library/Application Support/wfss/archive`) |
| A network filesystem is refused (6.1, `statfs`) | not checked | not checked |
| No dumps (0.2): `PR_SET_DUMPABLE` 0, `RLIMIT_CORE` 0 | nothing | `RLIMIT_CORE` 0 |
| Raw clock `CLOCK_MONOTONIC_RAW` (2) | the monotonic clock of the system for both clocks | `CLOCK_MONOTONIC_RAW`; the boot clock is `CLOCK_MONOTONIC`, which counts sleep on macOS |
| Control through the RemoteDesktop portal, with a window of the system for every grant (31.1, condition 9; 31.3) | the Robot of Java (SendInput): the yes with the three digits typed on this PC is the only consent | the Robot of Java (CGEvent), after the permission of Accessibility that macOS asks once |
| The lock of the screen known and proved (31.1, condition 4) | read as "the input desktop is not Default" (lock screen, UAC) | read from the session dictionary (`CGSSessionScreenIsLocked`, not on the console) |

| Control without confirmation (28.1): the window of the system still appears | there is none: with control without confirmation nobody is asked at all | there is none: with control without confirmation nobody is asked at all |
| In use (28.1): the last physical input, not counting what WFSS injected | `GetLastInputInfo`, less the input this program injected: an input within 1.5 s of an injection is taken as the injection's | `CGEventSourceSecondsSinceLastEventType` of the HID system state, with the same rule |

What none of these keystores protects against is in section 39 of the
specification: a program running as this user can ask the same keystore,
as this program does. On Linux the program does not offer control without
confirmation: the window of the system of every grant would still need a
person (section 38).

## 2. The decoder and the encoder are not isolated

Sections 36 and 37 require, on the desktop, the decoder of every session
and the encoder of every stream in a child process without keys, network
or files (seccomp, Landlock, `close_range`). They are not built yet: the
decoders and encoders run in the main process (FFmpeg through JavaCV).
Section 0.3 lists this among the conditions of release that do not hold.
The frames are still checked by the host before the decoder (section
24.5), and the values of the encoder are chosen by T alone (section 26).

## 3. Memory of the keys

Section 0.2 asks for the keys in locked memory (`mlock`) excluded from
core dumps (`MADV_DONTDUMP`). The host erases every secret it holds as soon
as it is not needed (zeroize, volatile writes), and on Linux the process
makes no dumps (`PR_SET_DUMPABLE` 0, `RLIMIT_CORE` 0), but the memory is not
locked and not marked: a secret may reach the swap.

On Linux the process is also made dumpable again (`PR_SET_DUMPABLE` 1) for
the moment it takes to open a session of the desktop portal, from the
connection to the answer of `CreateSession`: xdg-desktop-portal identifies
the calling program by opening `/proc/<pid>/root`, which a process that is
not dumpable forbids ("Portal operation not allowed: Unable to open
/proc/<pid>/root"), and then keeps that answer for the connection. During
that moment a program of the same user allowed to trace others could read
the memory of this one; core dumps stay off the whole time (`RLIMIT_CORE`
0).

## 4. Instants of arrival

Section 2 and 7.4 take the arrival of a message on T from the kernel
(`SO_TIMESTAMPNS`, moved to `CLOCK_MONOTONIC_RAW`). The host takes the
instant of the raw clock at which the read returned: later by the time the
socket thread took to be scheduled, never earlier.

## 5. IPv4 only

Section 7.3 has one socket for IPv4 and one for IPv6. The program gives the
host only the IPv4 addresses of the local interfaces (`Lan.localAddresses`),
and the socket of WFAS v3 on UDP 14114 is IPv4 only: two devices that share
only IPv6 do not find each other.

## 6. Suspension

Section 2 asks T to take a logind inhibitor and to close every grant and
session before the system sleeps (`PrepareForSleep`). This program does
not: a grant ends when the screen locks (most desktops lock before
sleeping), and the sessions end on the other side by silence; after the
resume, every handshake time is taken from the raw clock, which did not
move during the sleep on Linux.

## 7. Control on desktops that are not proved

Section 38 offers control only on the desktops proved in the laboratory,
and none is proved yet. This program offers control only when the person
turns it on in *Settings > Access*, after the warning, and only where the
lock of the screen can be read (on Linux the `LockedHint` of the logind
session, which GNOME, KDE Plasma and the desktops that lock through logind
keep; a desktop that locks without setting it is seen as never locked).
The session is the one of the process, else the one named by
`XDG_SESSION_ID` when it belongs to the same user, else the graphical
session of the user (`Display` of the user in logind): GNOME and KDE start
programs outside every session, in scopes of the user manager. With two
graphical sessions of the same user at once, the one logind gives as
`Display` is followed.
Condition 3 (the whole desktop shared) is taken as true when the person
turned control on: the portal of some desktops lets the person share one
window only, and this program does not check it.

## 8. Virtual screens (outside the specification)

Not a change of the protocol: for WFSS the picture is still one screen of
T, sent as usual. On Linux with KDE Plasma this program can share a new
virtual screen made by the ScreenCast portal (source type 4) instead of a
monitor (Extend), and can turn the physical screens off while someone
watches it (Only WFSS). The specification says nothing of either. Control
is never offered with a virtual screen, so conditions 3 to 9 of section
31.1 are not at stake. The safeguards that keep a screen on are in
`platform/VirtualScreens.kt` and in the CHANGELOG.

## 9. One each: one picture for several screens (outside the specification)

Not a change of the protocol. Section 26 gives every viewer of a sharing
the same picture from one encoder. In One each this program makes a
virtual screen for every paired device that watches and sends them all in
that one picture, side by side; the receivers of these two applications
show only their own part. What the specification does not say, and what
this means:

- **A convention of the applications, not of WFSS.** Cells of one size,
  exactly 16:9, in one row, at most 4; a new device gets a cell at the end;
  a cell never moves while its device watches. The picture carries nothing
  else (no list of cells, no names): a receiver recognises the row by its
  shape (`core/MosaicView`), and takes the last cell of the first picture
  that stays the same for 1.2 s as its own. Two devices let in at the same
  moment, or a new device given a free cell in the middle of a full row,
  may take the wrong cell: the person picks the right one by hand. A single
  monitor of exactly 32:9 looks like a row of two: the receiver can always
  show the whole picture, and remembers that choice.
- **Every device receives every screen.** The encryption of WFSS protects
  the picture on the network, not from the other viewers: each receives the
  screens of the others and could show them. The Share page says so, and
  guests are removed in this mode.
- **The size of the picture changes while sharing** (one cell more or less):
  the capabilities are sent again to the host, which chooses new values of
  the encoder and a new configuration, as for a monitor that changes size.
- **The geometry of section 33.3** given to the host is one rectangle of
  the size of the picture. It is used only by control, which is never
  offered in this mode.
- **The native size told to the host is not the size of the mosaic** when
  the mosaic is wider than 4096: it is the mosaic scaled to 4096 on its
  longest side (hardware H.264 encoders stop there), and the encoder scales
  the mosaic down to the size the host chooses. The ceiling of the bitrate
  told to the host is the one of the settings times the number of screens.
- **The size asked for when watching** is up to 4096 wide on this PC and in
  the Android app (before, the width of the screen), because the host takes
  the smallest wish of all the viewers. A single screen wider than the
  screen of the viewer can then come larger than before.
- **The screens of this PC off in One each** (each-only) follow the rules
  of Only WFSS (section 8), with a guard for each time they are off.

## 10. Sound in time on every device watching (outside the specification)

WFSS has no exchange that compares the clocks of the two ends (sections 20
and 21), so the synchronised playback of WFAS v3 (section 10.6) cannot be
used as written. The two applications do it on their own, on the receiving
side only, from what every AUDIO datagram already carries (the capture
instant on the clock of the sharing device):

- **The offset of the clocks** is the smallest (arrival - capture) seen:
  the smallest of the first 10 s, then moved towards the smallest of each
  second by at most 500 ppm, as WFAS v3 moves its estimate. It includes the
  fastest path of the network, which is almost the same for every device
  of one network: devices on very different paths (a VPN, a slow Wi-Fi
  repeater) can be a few milliseconds apart.
- **D** follows WFAS v3: lateness raises it (D + lateness + 5 ms, at most
  200 ms), 30 s without lateness lower it by 5 ms. Its floor and start are
  the sound delay of the settings (at least 30 ms). D is per device: a
  device that had to raise it plays later than the others by the
  difference until it comes down again. Devices with the same sound delay
  stay in time.
- **The time the output takes** to play what it holds is not known exactly
  on every device (Bluetooth speakers above all): what the output still
  holds is counted, what the hardware adds after it is not.
- Nothing changes on the network: a device that does not do this still
  plays the sound as it arrives.

## 11. Programs started for the firewall (Windows)

Section 0.2 starts no program but the isolated decoder and encoder. On
Windows, Settings > Network > Firewall starts PowerShell, which starts an
elevated PowerShell after the prompt of Windows, which runs netsh with two
fixed rules (WFSS-in-udp: UDP 14114 and 14115; WFSS-in-tcp: TCP 14114;
private and domain networks); Check runs netsh to read them. Only on a
button, with fixed text that nothing from the network, a file or the
person enters; the script travels in the command line (-EncodedCommand),
never in a file. On Linux and macOS nothing is started: the commands are
shown to be typed by the person.
