# Copyright (c) 2026 Marco Morosi
#
# Licensed under the EUPL, Version 1.2 or - as soon they will be approved by
# the European Commission - subsequent versions of the EUPL (the "Licence");
# You may not use this work except in compliance with the Licence.
# You may obtain a copy of the Licence at:
#
# https://joinup.ec.europa.eu/software/page/eupl
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the Licence is distributed on an "AS IS" basis,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the Licence for the specific language governing permissions and
# limitations under the Licence.

cmake_minimum_required(VERSION 3.21)
project(wfss_native C)

# Three libraries, one per job:
#   audio_engine  the sound of this PC (every system)
#   wfss_wayland  the screen, mouse and keyboard of a Wayland desktop through
#                 the desktop portal and PipeWire, desktop notifications and
#                 the Secret Service (Linux, required: this program never
#                 captures a Linux screen any other way)
#   wfss_input    typing any character without the clipboard, and the
#                 keystore of the system (Windows, macOS)
#   wfss_screens  the screens of Windows and the new screens of the Virtual
#                 Display Driver, installed apart by the person (Windows
#                 only: never built elsewhere)
option(WFSS_REQUIRE_WAYLAND "Fail when the Wayland capture cannot be built" ON)

# Objective-C only on macOS (ScreenCaptureKit).
if(APPLE)
    enable_language(OBJC)
endif()

# -- C standard ---------------------------------------------------------------
set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

# -- Hardening ----------------------------------------------------------------
# Every library handles what another device sends (pictures, sound,
# keystrokes) or the identity key, so every one is built with the same
# protections: stack protector, fortified libc calls, format checks,
# control-flow and stack-clash protection where the compiler has them, full
# RELRO, no executable stack, ASLR, and only the JNI functions exported.
include(CheckCCompilerFlag)
include(CheckLinkerFlag)

function(wfss_harden target)
    if(MSVC)
        target_compile_options(${target} PRIVATE /GS /sdl /guard:cf)
        target_link_options(${target} PRIVATE /guard:cf /DYNAMICBASE /NXCOMPAT /HIGHENTROPYVA)
        return()
    endif()

    set(flags -O2 -Wall -Wextra -Wformat -Wformat-security -Werror=format-security
              -fstack-protector-strong -fvisibility=hidden)
    foreach(optional -fstack-clash-protection -fcf-protection=full)
        string(MAKE_C_IDENTIFIER "WFSS_CC${optional}" have)
        check_c_compiler_flag(${optional} ${have})
        if(${have})
            list(APPEND flags ${optional})
        endif()
    endforeach()
    target_compile_options(${target} PRIVATE "$<$<COMPILE_LANGUAGE:C,OBJC>:${flags}>")

    # Reproducible: the folders of the sources and of the build are written as
    # /src and /build in the libraries, the same from any folder.
    target_compile_options(${target} PRIVATE
        "-ffile-prefix-map=${CMAKE_SOURCE_DIR}=/src" "-ffile-prefix-map=${CMAKE_BINARY_DIR}=/build")

    if(NOT WIN32)
        # Fortified libc calls (needs the -O2 above). MinGW would need libssp for it.
        target_compile_options(${target} PRIVATE -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=2)
    endif()

    if(WIN32)
        foreach(optional -Wl,--dynamicbase -Wl,--nxcompat -Wl,--high-entropy-va -Wl,--no-insert-timestamp)
            string(MAKE_C_IDENTIFIER "WFSS_LD${optional}" have)
            check_linker_flag(C ${optional} ${have})
            if(${have})
                target_link_options(${target} PRIVATE ${optional})
            endif()
        endforeach()
    elseif(NOT APPLE)
        # Full RELRO and a stack that cannot run code. (macOS has both by default.)
        target_link_options(${target} PRIVATE -Wl,-z,relro,-z,now -Wl,-z,noexecstack)
    endif()
endfunction()

# -- JNI ----------------------------------------------------------------------
# JAVA_HOME is passed by Gradle as a cmake variable (-DJAVA_HOME=...).
# find_package is only a fallback: the paths are built from JAVA_HOME first,
# so CMake does not pick headers from an incomplete system JRE.
if(NOT DEFINED JAVA_HOME AND DEFINED ENV{JAVA_HOME})
    set(JAVA_HOME "$ENV{JAVA_HOME}")
endif()

if(DEFINED JAVA_HOME)
    if(WIN32)
        set(_jni_platform "win32")
    elseif(APPLE)
        set(_jni_platform "darwin")
    else()
        set(_jni_platform "linux")
    endif()
    set(JNI_INCLUDE_DIRS "${JAVA_HOME}/include" "${JAVA_HOME}/include/${_jni_platform}")
    if(NOT EXISTS "${JAVA_HOME}/include/jni.h")
        message(FATAL_ERROR "jni.h not found in ${JAVA_HOME}/include - check JAVA_HOME")
    endif()
else()
    find_package(JNI REQUIRED)
endif()
message(STATUS "JNI include dirs: ${JNI_INCLUDE_DIRS}")

# -- Sound --------------------------------------------------------------------
set(NATIVE_SOURCES audio_engine.c)

if(APPLE)
    # The ScreenCaptureKit side, in Objective-C.
    list(APPEND NATIVE_SOURCES audio_engine_mac.m)
    set_source_files_properties(audio_engine_mac.m
        PROPERTIES COMPILE_FLAGS "-fobjc-arc"
    )
endif()

add_library(audio_engine SHARED ${NATIVE_SOURCES})
target_include_directories(audio_engine PRIVATE ${JNI_INCLUDE_DIRS})
wfss_harden(audio_engine)

# -- Per-OS linking ------------------------------------------------------------
if(WIN32)
    target_link_libraries(audio_engine PRIVATE ole32 mmdevapi ksuser)

    set_target_properties(audio_engine PROPERTIES
        PREFIX ""
        OUTPUT_NAME "audio_engine"
    )

elseif(APPLE)
    # ScreenCaptureKit + AVFoundation + CoreAudio
    target_link_libraries(audio_engine PRIVATE
        "-framework ScreenCaptureKit"
        "-framework AVFoundation"
        "-framework CoreAudio"
        "-framework CoreMedia"
        "-framework CoreFoundation"
        "-framework Foundation"
        "-framework AudioToolbox"
    )
    # ScreenCaptureKit needs macOS 12.3; the build targets 13.
    set_target_properties(audio_engine PROPERTIES
        MACOSX_RPATH TRUE
        BUILD_WITH_INSTALL_RPATH TRUE
        INSTALL_RPATH "@loader_path"
    )
    target_compile_options(audio_engine PRIVATE
            -mmacosx-version-min=13.0
    )

elseif(UNIX)
    # Linux: no link-time dependency on PulseAudio, which is loaded at run
    # time. Only threads and dlopen are linked.
    find_package(Threads REQUIRED)
    target_link_libraries(audio_engine PRIVATE Threads::Threads ${CMAKE_DL_LIBS})
endif()

# -- Output directory ----------------------------------------------------------
# The libraries go into <build>/output and Gradle copies them into
# src/main/resources/native/<os>/<arch>/.
set_target_properties(audio_engine PROPERTIES
    LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/output"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/output"
)

message(STATUS "audio_engine target configured for ${CMAKE_SYSTEM_NAME}")

# -- Wayland capture (Linux) --------------------------------------------------
if(UNIX AND NOT APPLE)
    find_package(PkgConfig)
    if(PkgConfig_FOUND)
        pkg_check_modules(WFSS_WAYLAND_DEPS IMPORTED_TARGET libpipewire-0.3 gio-2.0 gio-unix-2.0)
        # The archive key of WFSS lives in the Secret Service (GNOME Keyring, KWallet):
        # section 6.2 of the specification; without it WFSS does not start.
        pkg_check_modules(WFSS_SECRET IMPORTED_TARGET libsecret-1)
    endif()
    if(WFSS_WAYLAND_DEPS_FOUND)
        add_library(wfss_wayland SHARED wfss_wayland.c)
        target_include_directories(wfss_wayland PRIVATE ${JNI_INCLUDE_DIRS})
        target_link_libraries(wfss_wayland PRIVATE PkgConfig::WFSS_WAYLAND_DEPS Threads::Threads)
        if(WFSS_SECRET_FOUND)
            target_link_libraries(wfss_wayland PRIVATE PkgConfig::WFSS_SECRET)
            target_compile_definitions(wfss_wayland PRIVATE WFSS_HAVE_LIBSECRET=1)
            message(STATUS "wfss_wayland: archive key in the Secret Service")
        elseif(WFSS_REQUIRE_WAYLAND)
            message(FATAL_ERROR "libsecret-1 not found: WFSS keeps its archive key only in the Secret Service on Linux (section 6.2). Install its development files: libsecret-1-dev (Debian, Ubuntu), libsecret-devel (Fedora, openSUSE), libsecret (Arch).")
        else()
            message(WARNING "libsecret-1 not found: WFSS will not start on this Linux build.")
        endif()
        target_compile_options(wfss_wayland PRIVATE -Wshadow)
        wfss_harden(wfss_wayland)
        set_target_properties(wfss_wayland PROPERTIES
            LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/output"
            RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/output"
        )
        message(STATUS "wfss_wayland target configured")
    elseif(WFSS_REQUIRE_WAYLAND)
        message(FATAL_ERROR
            "The Wayland capture needs the development files of PipeWire and GLib. "
            "Debian/Ubuntu: sudo apt install pkg-config libpipewire-0.3-dev libglib2.0-dev. "
            "Fedora: sudo dnf install pkgconf pipewire-devel glib2-devel. "
            "Arch: sudo pacman -S pkgconf pipewire glib2.")
    endif()
endif()

# -- Text input without the clipboard, and the keystore (Windows, macOS) -----
if(WIN32 OR APPLE)
    add_library(wfss_input SHARED wfss_input.c)
    target_include_directories(wfss_input PRIVATE ${JNI_INCLUDE_DIRS})
    if(WIN32)
        target_link_libraries(wfss_input PRIVATE user32 crypt32)
        set_target_properties(wfss_input PROPERTIES PREFIX "" OUTPUT_NAME "wfss_input")
    else()
        target_link_libraries(wfss_input PRIVATE "-framework ApplicationServices" "-framework Security" "-framework CoreFoundation")
        target_compile_options(wfss_input PRIVATE -mmacosx-version-min=13.0)
    endif()
    wfss_harden(wfss_input)
    set_target_properties(wfss_input PROPERTIES
        LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/output"
        RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/output"
    )
endif()

# -- wfss_screens (Windows) -------------------------------------------------------
if(WIN32)
    add_library(wfss_screens SHARED wfss_screens_win.c)
    target_include_directories(wfss_screens PRIVATE ${JNI_INCLUDE_DIRS})
    target_link_libraries(wfss_screens PRIVATE user32 advapi32 shell32 setupapi cfgmgr32 wintrust crypt32)
    set_target_properties(wfss_screens PROPERTIES PREFIX "" OUTPUT_NAME "wfss_screens")
    wfss_harden(wfss_screens)
    set_target_properties(wfss_screens PROPERTIES
        LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/output"
        RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/output"
    )
endif()