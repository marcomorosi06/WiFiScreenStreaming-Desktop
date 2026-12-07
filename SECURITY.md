# Security

## Reporting a vulnerability

Please report it privately, by email to **marcomorosi.dev@gmail.com**, with a
subject that starts with `[SECURITY ISSUE]`. Say what you found, how to see it
happen, and the version of the program. Please do not open a public issue
for it.

WiFi Screen Streaming is made by one person in spare time: you will get an
answer as soon as possible. Once a fix is released, it is named in the
release notes, with your name if you wish.

## Supported versions

Only the latest release gets fixes.

## What the program can and cannot reach

- **Local network only.** It listens only on local addresses and connects
  only to them; names are never resolved. No Internet connection of any
  kind: no updates, no statistics, no crash reports. The one exception
  happens only on request: on Windows, *Install the driver* runs winget,
  which downloads the Virtual Display Driver's app from its official source.
- **Encrypted, paired, and asked.** Picture, sound, control and keys travel
  with WFSS on WFAS v3 (post-quantum hybrid handshake), only with devices
  paired by a code you see on both sides; every viewer is asked for, and
  control needs its own yes (`WFSS_PROTOCOL.md`, `ARCHITECTURE.md`).
- **Few files.** Only its settings and the archive of pairs (its key in the
  system's keystore), readable by your user only; Settings > Privacy lists
  them and erases them.
- **Few programs, by full path.** On Linux `kscreen-doctor`, `gdctl`,
  `gdbus` and `bash` for the screens; on Windows `rundll32`, and, only with
  your permission each time, `pnputil`, `schtasks` and `cmd` of System32 for
  the Virtual Display Driver. Their arguments are fixed or checked.
- **Checked inputs.** The WFSS bundle is checked file by file against
  `wfss.sha256`; licence texts against `scripts/licence-copies.lock`; the
  sources of FFmpeg against `scripts/ffmpeg-sources.lock`; Gradle's
  downloads, for releases, against `scripts/gradle-verification-metadata.xml`.
- **Reproducible releases.** Every package is built twice, independently,
  and the two builds must agree (BUILDING.md, "Releasing").

## Known limits

- FFmpeg 8.1.2 (JavaCPP Presets 1.5.14) is used only to capture this
  computer and for codecs: none of its network protocols is ever opened,
  and it never reads files from the network.
- New screens on Windows depend on the Virtual Display Driver (MIT,
  installed only on request): its named pipe lets other programs of the
  same computer change how many virtual screens there are, not see them.
- The packages are not signed yet: Windows SmartScreen and macOS Gatekeeper
  may warn. Check a download against `SHA256SUMS` of its release.
