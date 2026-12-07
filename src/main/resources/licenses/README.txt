WiFi Screen Streaming (Desktop) - licences and notices
======================================================

This folder holds the licence of WiFi Screen Streaming and the licences and
copyright notices of every third-party component inside its packages. In
the program: Settings > About > Open-source licences. Paths are relative to
this folder. Every text copied from another project is pinned, by commit and
SHA-256, in scripts/licence-copies.lock of the source, and checked by the
build.

WiFi Screen Streaming
  Copyright (c) 2025-2026 Marco Morosi.
  Source code: EUPL-1.2. The packages are a combined work with FFmpeg (LGPL-3.0
  or later): see wifi-screen-streaming/NOTICE.txt.
  Files: wifi-screen-streaming/NOTICE.txt, wifi-screen-streaming/LICENSE.txt

Each component below keeps its own licence.


1. WFSS protocol library (libwfss_host, built from the source's native/wfss-host)
-------------------------------------------------------------------------------
WFSS bundle 0.1.0 (wfss-core, wfss-wire, wfas3-sys), publication of
2 December 2026, used unmodified ........ MIT            WFSS-MIT.txt
WFAS v3 (draft 8) inside it, with HACL*, the KaRaMeL headers, libcrux
ML-KEM-768, fiat-crypto; zeroize 1.8.2; Unicode Character Database 18.0.0
(data) .................................. MIT, Apache-2.0, BSD-1-Clause,
                                          Unicode License v3, as the bundle's
                                          notices say:   WFSS-THIRD-PARTY.txt
Rust standard library (the Rust toolchain that builds the library)
                                          MIT or Apache-2.0, used under
                                          Apache-2.0:    Apache-2.0.txt
On Windows the library and the program's own native libraries
(audio_engine, wfss_input, wfss_screens) are built with MinGW-w64 and carry
parts of its runtime:
GCC runtime (libgcc) .................... GPL-3.0 with the GCC Runtime Library
                                          Exception 3.1, which allows it in
                                          programs under any licence:
                                          gcc/COPYING.RUNTIME.txt, gcc/COPYING3.txt
mingw-w64 runtime (CRT, winpthreads) .... ZPL-2.1, MIT and public domain:
                                          mingw-w64/COPYING.txt,
                                          mingw-w64/winpthreads-COPYING.txt


2. FFmpeg (capture on Windows and macOS, video codecs, scaling, Opus)
-----------------------------------------------------------------------
FFmpeg 8.1.2, as built by the JavaCPP Presets 1.5.14
(org.bytedeco:ffmpeg:8.1.2-1.5.14), shared libraries loaded at run time
                                          LGPL-3.0-or-later (configured with
                                          --enable-version3); with -Pgpl=true
                                          GPL-3.0-or-later:
                                          ffmpeg/LICENSE.md, ffmpeg/COPYING.LGPLv3,
                                          ffmpeg/COPYING.GPLv3, ffmpeg/COPYING.LGPLv2.1,
                                          ffmpeg/COPYING.GPLv2
JavaCPP Presets 1.5.14 (the build scripts and the Java bindings)
                                          Apache-2.0 or GPL-2.0 with the
                                          Classpath Exception, used under
                                          Apache-2.0:    javacpp-presets/LICENSE.txt
JavaCPP 1.5.14, JavaCV 1.5.14 ........... the same:      javacpp/LICENSE.txt,
                                                         javacv/LICENSE.txt
The Java bindings of the other Presets that JavaCV depends on (artoolkitplus,
flycapture, leptonica, libdc1394, libfreenect, libfreenect2, librealsense,
librealsense2, openblas, opencv, tesseract, videoinput): Java classes only,
none of the native libraries of those projects is in the packages
                                          the same:      javacpp-presets/LICENSE.txt

Libraries built into FFmpeg (versions as in ffmpeg/cppbuild.sh of the
JavaCPP Presets 1.5.14):
zlib 1.3.2 .............................. zlib           ffmpeg-libraries/zlib.txt
LAME 3.100 .............................. LGPL-2.0-or-later
                                          ffmpeg-libraries/lame-COPYING.txt,
                                          ffmpeg-libraries/lame-LICENSE.txt
Speex 1.2.1 ............................. BSD-3-Clause   ffmpeg-libraries/speex.txt
Opus 1.3.1 .............................. BSD-3-Clause   ffmpeg-libraries/opus.txt
opencore-amr 0.1.6 ...................... Apache-2.0     ffmpeg-libraries/opencore-amr.txt
vo-amrwbenc 0.1.3 ....................... Apache-2.0     ffmpeg-libraries/vo-amrwbenc.txt
OpenSSL 3.5.7 ........................... Apache-2.0     ffmpeg-libraries/openssl.txt
OpenH264 2.6.0 (built from source) ...... BSD-2-Clause   ffmpeg-libraries/openh264.txt
libvpx 1.16.0 ........................... BSD-3-Clause, with a patent grant
                                          ffmpeg-libraries/libvpx.txt,
                                          ffmpeg-libraries/libvpx-PATENTS.txt
FreeType 2.14.3 ......................... FreeType License (FTL), chosen of
                                          FTL or GPL-2.0  ffmpeg-libraries/freetype.txt
HarfBuzz 14.3.0 ......................... MIT ("Old MIT") ffmpeg-libraries/harfbuzz.txt
libxml2 2.9.12 .......................... MIT            ffmpeg-libraries/libxml2.txt
SRT 1.5.6 ............................... MPL-2.0        ffmpeg-libraries/srt.txt
libwebp 1.6.0 ........................... BSD-3-Clause   ffmpeg-libraries/libwebp.txt
libaom 3.14.1 ........................... BSD-2-Clause, with the Alliance for
                                          Open Media Patent License 1.0
                                          ffmpeg-libraries/libaom.txt,
                                          ffmpeg-libraries/libaom-PATENTS.txt
SVT-AV1 4.2.0 ........................... BSD-3-Clause-Clear, with the AOMedia
                                          Patent License 1.0
                                          ffmpeg-libraries/svt-av1.txt,
                                          ffmpeg-libraries/svt-av1-PATENTS.txt
zimg 3.0.6 .............................. WTFPL          ffmpeg-libraries/zimg.txt
Windows: mfx_dispatch 1.35.1 ............ BSD-3-Clause   ffmpeg-libraries/mfx_dispatch.txt
Windows and Linux: nv-codec-headers 13.1.15.0 (headers)
                                          MIT            ffmpeg-libraries/nv-codec-headers.txt
Windows: the GCC runtime (libgcc, libstdc++) and the mingw-w64 runtime
(winpthreads), statically linked ........ as in section 1
Linux x86-64: libva (libva.so.2, libva-drm.so.2) and libdrm (libdrm.so.2),
separate files in the FFmpeg jar, as found in Bytedeco's build machine
                                          MIT  ffmpeg-libraries/libva.txt,
                                               ffmpeg-libraries/libdrm.txt
                                          (libdrm has no licence file: this is
                                          the licence header of its xf86drm.c)
Linux ARM64: alsa-lib 1.2.16.1 .......... LGPL-2.1-or-later
                                          ffmpeg-libraries/alsa-lib.txt
Only with -Pgpl=true (not in official releases):
x264 (stable branch) .................... GPL-2.0-or-later ffmpeg-libraries/x264.txt
x265 3.4 ................................ GPL-2.0-or-later ffmpeg-libraries/x265.txt

The native files inside the FFmpeg jar of each platform are checked by the
build against the components above (task checkLicenceInventory).


3. The window: Compose Multiplatform, Skiko and Skia
-----------------------------------------------------
Compose Multiplatform 1.12.2 (runtime, UI, foundation), Material 3 1.12.0-alpha03,
material-icons-extended 1.7.3, and the AndroidX libraries they use
                                          Apache-2.0     Apache-2.0.txt
Skiko 0.150.2 (the version Compose 1.12.2 uses)
                                          Apache-2.0     Apache-2.0.txt
Skia, inside Skiko ...................... BSD-3-Clause   skia/LICENSE.txt
Libraries built into Skia (as JetBrains' skia-pack builds it):
FreeType, HarfBuzz, zlib, libwebp ....... as in section 2 (the same texts)
libpng .................................. libpng License v2  skia-libraries/libpng.txt
libjpeg-turbo ........................... IJG and BSD-3-Clause, zlib
                                          skia-libraries/libjpeg-turbo.txt,
                                          skia-libraries/libjpeg-turbo-README.ijg.txt
ICU ..................................... Unicode License v3 skia-libraries/icu.txt
Expat ................................... MIT            skia-libraries/expat.txt
Wuffs ................................... Apache-2.0     skia-libraries/wuffs.txt
piex (not on Windows) ................... Apache-2.0     skia-libraries/piex.txt
DNG SDK ................................. Adobe DNG SDK License, as Android's
                                          copy of it gives it:
                                          skia-libraries/dng-sdk/LICENSE.txt,
                                          skia-libraries/dng-sdk/NOTICE.txt,
                                          skia-libraries/dng-sdk/LICENSE.source_code.txt,
                                          skia-libraries/dng-sdk/LICENSE.technology.txt


4. Other libraries
------------------
Kotlin 2.4.20 standard library .......... Apache-2.0     kotlin/LICENSE.txt,
                                                         kotlin/NOTICE.txt
kotlinx.coroutines 1.10.2 (core, swing) . Apache-2.0     kotlinx-coroutines/LICENSE.txt
kotlinx.serialization core 1.7.3, kotlinx-datetime 0.7.1, atomicfu 0.28.0,
JetBrains Runtime API (jbr-api) 1.9.0, JetBrains annotations 23.0.0,
JSpecify 1.0.0 (through Compose) ........ Apache-2.0     Apache-2.0.txt
ZXing core 3.5.3 ........................ Apache-2.0     zxing/LICENSE.txt
The Apache License 2.0, full text ....... Apache-2.0.txt

Every library of the program's jar folder, with its exact version, is in
licence-inventory.lock of the source; the build refuses a package with a
library that is not there (task checkLicenceInventory).


5. Java runtime
---------------
The packages carry a Java runtime made by jlink from the JetBrains Runtime 21
(OpenJDK): GPL-2.0 with the Classpath Exception. Its own licence and notices
are in the "legal" folder of the runtime inside every package.


6. Used from the system, not shipped
------------------------------------
PipeWire (MIT), GLib/GIO (LGPL-2.1-or-later), libsecret (LGPL-2.1-or-later),
the PulseAudio client libraries (LGPL-2.1-or-later), kscreen-doctor
(GPL-2.0-or-later), gdctl and gdbus (GPL-2.0-or-later, LGPL-2.1-or-later),
bash (GPL-3.0-or-later) on Linux; the system's own libraries and programs on
Windows and macOS. They keep their own licences; none is copied into the
packages. Optional, installed by the person only on request (Windows): the
Virtual Display Driver and Virtual Driver Control (MIT), with winget.
