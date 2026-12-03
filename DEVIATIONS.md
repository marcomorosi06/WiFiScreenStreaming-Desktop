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

What none of these keystores protects against is in section 39 of the
specification: a program running as this user can ask the same keystore,
as this program does.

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
