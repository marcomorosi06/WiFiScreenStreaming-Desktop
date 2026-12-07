# Building WiFi Screen Streaming (desktop)

Step by step, from a clean machine to a running program and an installable
package. The short version is in the README; this file is for when something
does not work.

What the build makes, besides the Kotlin program:

- `native/wfss-host`: the protocol (Rust), built with `cargo`. It drives the
  WFSS bundle in `wfss/`, which also compiles WFAS v3 (C) with `gcc`.
- the native helpers of the program (C, with CMake): the audio engine, the
  Wayland capture, the text input helper, the keystore bridge.

So every system needs: **Git, JDK 21, Rust 1.97 or later, CMake, a C
compiler (gcc)**. Linux also needs the **JetBrains Runtime 21** to draw on
Wayland.

Two rules hold everywhere:

- `wfss/` is the published bundle, checked byte for byte against
  `wfss.sha256` (`./gradlew checkWfssBundle`). Never edit it; if the check
  fails, see "Common errors".
- Do not build as root, and do not run the program with sudo.

---

## Linux (Wayland only)

The program refuses X11 on purpose: any program there can read the screen
and the keyboard of the others. A session on X11 ("GNOME on Xorg", Xfce,
MATE, Cinnamon...) cannot run it.

### 1. System packages

```bash
# Fedora
sudo dnf install git cmake gcc pkgconf pipewire-devel glib2-devel libsecret-devel xdg-desktop-portal
# Debian / Ubuntu
sudo apt install git cmake gcc pkg-config libpipewire-0.3-dev libglib2.0-dev libsecret-1-dev xdg-desktop-portal
# Arch
sudo pacman -S git cmake gcc pkgconf pipewire glib2 libsecret xdg-desktop-portal
# openSUSE
sudo zypper install git cmake gcc pkgconf pipewire-devel glib2-devel libsecret-devel xdg-desktop-portal
```

The desktop also needs its portal backend (`xdg-desktop-portal-kde`,
`-gnome`, `-wlr` or `-hyprland`, installed by default with every Wayland
desktop) and a running Secret Service (KWallet or GNOME Keyring): the key of
the archive of the pairings lives there, and without it WFSS does not start.

### 2. Rust

```bash
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh
# then open a new terminal, and check:
cargo --version        # 1.97 or later
```

The build looks for cargo in the PATH, in `$CARGO_HOME/bin` and in
`~/.cargo/bin`; `-Pcargo=/path/to/cargo` names another one.

### 3. JetBrains Runtime 21

Only the JetBrains Runtime draws on Wayland directly. From
https://github.com/JetBrains/JetBrainsRuntime/releases take the **JBRSDK**
for your machine, for example `jbrsdk-21.0.x-linux-x64-bNNNN.tar.gz` (not
JCEF, not fastdebug), and unpack it somewhere of yours:

```bash
mkdir -p ~/jdks
tar -xzf jbrsdk-21.0.*-linux-x64-*.tar.gz -C ~/jdks
ls ~/jdks                 # e.g. jbrsdk-21.0.9-linux-x64-b1038.91
```

Tell the build where it is, once per terminal or in `~/.bashrc`:

```bash
export JBR_HOME=~/jdks/jbrsdk-21.0.9-linux-x64-b1038.91
```

or on each command: `-PjbrHome=/path/to/jbr`. The same runtime goes into
the packages. Without it the build stops with "The runtime at ... cannot
draw on Wayland".

### 4. Get the sources and run

```bash
git clone https://github.com/marcomorosi06/WiFiScreenStreaming-Desktop.git
cd WiFiScreenStreaming-Desktop
./gradlew run
```

The first build downloads Gradle and the libraries and compiles the native
parts: some minutes. The next ones are fast.

### 5. Packages

```bash
./gradlew packageDeb          # Debian, Ubuntu
./gradlew packageRpm          # Fedora, openSUSE
./gradlew packageReleaseDeb   # the same, shrunk with ProGuard
./gradlew packageReleaseRpm
```

They are written under `build/compose/binaries/`. Install with
`sudo apt install ./file.deb` or `sudo dnf install ./file.rpm`.

### 6. Checks

```bash
./gradlew check
```

`checkWfssBundle` verifies `wfss/` against `wfss.sha256`; `checkWfssHost`
runs the tests of `native/wfss-host`.

---

## Windows 10 and 11

Windows needs a MinGW `gcc` (the bundle compiles WFAS v3 with it) and the
GNU toolchain of Rust, which links what `gcc` made. These steps use MSYS2
for the compiler and winget for the rest. Windows builds are not tried yet
beyond the protocol library: if a step fails, open an issue with the error.

Use **PowerShell**. Where it says "as administrator": right click on
PowerShell, "Run as administrator".

### 1. Git, JDK 21, CMake, Rust (winget, as administrator)

```powershell
winget install --id Git.Git -e
winget install --id EclipseAdoptium.Temurin.21.JDK -e
winget install --id Kitware.CMake -e
winget install --id Rustlang.Rustup -e
```

If winget does not find one, look for its exact name with
`winget search temurin` (or `cmake`, `rustup`...).

### 2. Git: never change the line endings

Before cloning. Otherwise Git turns the line ends of `wfss/` into Windows
ones, and the check of the bundle fails.

```powershell
git config --global core.autocrlf false
git config --global core.longpaths true
```

(The repository also has a `.gitattributes` that keeps `wfss/` as it is.)

### 3. MSYS2 and the compiler

Install MSYS2 from https://www.msys2.org (default folder `C:\msys64`).
Open the terminal **"MSYS2 UCRT64"** and install the whole toolchain (gcc
and `mingw32-make`):

```bash
pacman -Syu
pacman -S --needed mingw-w64-ucrt-x86_64-toolchain
```

Press Enter to take every package.

Put its folder on the PATH of Windows (PowerShell as administrator):

```powershell
[Environment]::SetEnvironmentVariable("Path", [Environment]::GetEnvironmentVariable("Path", "Machine") + ";C:\msys64\ucrt64\bin", "Machine")
```

Do **not** add `C:\msys64\usr\bin`: its Unix programs hide those of Windows
and break the build of Rust.

### 4. The GNU toolchain of Rust

In a **new** PowerShell:

```powershell
rustup toolchain install stable-x86_64-pc-windows-gnu
rustup default stable-x86_64-pc-windows-gnu
```

### 5. Check that everything is found

Close every terminal and open a new PowerShell (the PATH is read when it
starts):

```powershell
git --version
java -version          # 21
cmake --version
gcc --version
where.exe mingw32-make # C:\msys64\ucrt64\bin\mingw32-make.exe
cargo --version        # 1.97 or later
```

### 6. Get the sources and run

```powershell
git clone https://github.com/marcomorosi06/WiFiScreenStreaming-Desktop.git
cd WiFiScreenStreaming-Desktop
.\gradlew.bat run
```

The JetBrains Runtime is not needed on Windows (`-PjbrHome` only chooses
which Java goes into the package).

The first time Windows asks to let the program use the network: tick
**Private networks**. The network of the PC must be "Private" (Settings >
Network > your connection), not "Public", or the firewall blocks it.

### 7. Package

```powershell
.\gradlew.bat packageMsi
.\gradlew.bat packageReleaseMsi   # shrunk with ProGuard
```

Written under `build\compose\binaries\`.

### 8. New screens (optional, to try them)

Nothing more to build: `wfss_screens.dll` (`src/main/native/wfss_screens_win.c`)
is built by CMake with the other libraries, only on Windows. The screens
come from the Virtual Display Driver, which is not part of this project:
run the program, open *Share > This PC*, press **Install the driver** and
say yes: winget gets the driver's app, Virtual Driver Control, and the
program opens it; press **Install** there and say yes to Windows. Or by
hand (the winget package is that app, not the driver itself):

```powershell
winget install --id VirtualDrivers.Virtual-Display-Driver --exact --source winget
& "$env:LOCALAPPDATA\Microsoft\WinGet\Links\VDD Control.exe"   # then Install (or Uninstall)
```

The driver needs the Microsoft Visual C++ Redistributable.

In a virtual machine the new screens work too (the capture is gdigrab).

---

## macOS 13 or newer

```bash
xcode-select --install
brew install cmake          # or from cmake.org
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh
# JDK 21: for example Eclipse Temurin 21 from adoptium.net
git clone https://github.com/marcomorosi06/WiFiScreenStreaming-Desktop.git
cd WiFiScreenStreaming-Desktop
./gradlew run
./gradlew packageDmg
```

---

## Options of the build

| Option | What it does |
| --- | --- |
| `-PjbrHome=/path` (or `JBR_HOME`) | The JetBrains Runtime: needed on Linux, bundled into the packages |
| `-Pcargo=/path/to/cargo` | Another cargo than the one found |
| `-Pgpl=true` | ffmpeg with x264 and x265 too: the program you build is then under the GPL |

---

## Licences: what the build checks

- **`verifyLicenceCopies`**, on every build: each licence text in
  `src/main/resources/licenses/` is the upstream file pinned in
  `scripts/licence-copies.lock`, and is listed in its `README.txt` and
  `files.txt`. To check them upstream too:
  `python3 -I scripts/check-licence-copies.py --online`.
- **`checkLicenceInventory`**, before every package: each jar and each
  native file of the JavaCPP jars is in `licence-inventory.lock`, with
  texts that exist. When a dependency changes, the build says what is
  missing: run `./gradlew checkLicenceInventory -PwriteLicenceInventory=true`
  on each platform you package on, read the new lines, replace every
  `UNKNOWN` with the files of its licence (adding the text, its line in the
  lock and in `files.txt` and `README.txt`), and commit.

## Releasing

Releases are built by `.github/workflows/release.yml` from a tag, never on a
personal computer, and they are **reproducible**: every package is built
twice, by two independent machines, from different folders, time zones,
umasks and locales, and the two builds must agree before there is a draft
release. On Linux the `.deb` and the `.rpm` must be byte-identical; on
Windows and macOS every file the `.msi` and the `.dmg` install must be (their
containers hold a fresh product code or volume id and dates, by design of
Windows Installer and of disk images). Otherwise there is a diffoscope
report and no draft.

What makes them reproducible: Gradle's downloads pinned; jars without file
times and in a fixed order; the native libraries built with the folders of
the sources written as `/src` (`-ffile-prefix-map`, `--remap-path-prefix`),
without time stamps (`--no-insert-timestamp` on Windows, `ZERO_AR_DATE` on
macOS); the packages dated with the date of the tagged commit
(`SOURCE_DATE_EPOCH`, and rpmbuild's matching macros).

### Once, before the first release

1. **Gradle's dependency verification**, on Linux, Windows (Git Bash) and
   macOS, each adding the files of its own platform:
   `scripts/write-gradle-verification.sh`. It writes
   `scripts/gradle-verification-metadata.xml`; read the diff and commit it.
   It lives in `scripts/`, not in `gradle/`, on purpose: an IDE asks for
   files no release needs (sources, javadoc) that a file in `gradle/` would
   refuse. The release workflow copies it into `gradle/` and builds with
   `--dependency-verification=strict`: every file of the packages is
   checked, and nothing is trusted by name.
2. **The licence inventory**, `licence-inventory.lock` (above), on each
   platform.
3. **The sources of FFmpeg**, on Linux:
   `scripts/package-sources.sh --write-lock /tmp/source.tar.xz` writes
   `scripts/ffmpeg-sources.lock`, the SHA-256 of every source of the FFmpeg
   the packages carry.
4. **The JetBrains Runtime of the Linux packages**: set `JBR_URL` and
   `JBR_SHA256` at the top of the workflow (the linux-x64 `.tar.gz` of a
   JetBrains Runtime 21 release, and its SHA-256).

### Each release

1. Set the version in `build.gradle.kts` (`version` and `appVersion`) and in
   `src/main/kotlin/ui/AboutPage.kt` (`AppInfo.VERSION`), plain numbers
   (MAJOR.MINOR.PATCH), and give `CHANGELOG.md` its `## <version> - <date>`
   section.
2. `git tag v<version> && git push origin v<version>`. The workflow checks
   everything above, builds every package twice on Linux, Windows and macOS,
   compares the two builds of each, packs the source
   (`<name>-<version>-source.tar.xz`) and drafts the release with
   `SHA256SUMS` and the packages of the first build.
3. Read the draft, then publish it (as a release, not a pre-release). Keep
   the source archive in it: it is the source the LGPL asks to offer with
   the packages.

## Common errors

**"wfss/ is not the published bundle: wfss/... changed"**
Something changed a file of the bundle. On Windows it is almost always the
line endings (step 2): `git config core.autocrlf false`, then
`Remove-Item -Recurse -Force wfss` and `git checkout -- wfss`. On Linux,
`git status wfss` shows what changed; `git checkout -- wfss` puts it back.
A folder `wfss/target` left by a `cargo` run inside the bundle is an extra
file too: delete it.

**"wfas3-sys build: wfas-v3/: the files differ from the manifest"**
An old copy of the bundle without the fix for Windows paths: update the
repository (`git pull`).

**"CMake was unable to find a build program corresponding to MinGW Makefiles"**
`mingw32-make` is missing or not on the PATH (Windows step 3). Then stop the
Gradle daemon, which keeps the old PATH: `.\gradlew.bat --stop`.

**"cargo was not found"**
Install Rust (step 2 / 1) and open a new terminal, or `./gradlew --stop`.

**"The runtime at ... cannot draw on Wayland"**
Linux without the JetBrains Runtime: step 3.

**The program starts but does not find anything / "UDP 14114 is taken by another program"**
Another copy is running (look in the tray, or `ss -tulpn | grep 14114`), or a
firewall blocks it: on Fedora/openSUSE with firewalld,

```bash
sudo firewall-cmd --permanent --add-port=14114/tcp --add-port=14114/udp --add-port=14115/udp
sudo firewall-cmd --reload
```

**Nothing helps**
Turn on *Settings > Privacy > Technical log*, or start from a terminal with
`./gradlew run --args="--debug"`, and open an issue with the lines around
the error. The log never holds pictures, sound, keys, PINs or codes.
