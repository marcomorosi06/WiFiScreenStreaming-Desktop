#!/usr/bin/env bash
# Packs the complete Corresponding Source of the desktop packages of the
# checked-out commit into one archive, which .github/workflows/release.yml
# attaches to the release.
#
# The packages carry FFmpeg 8.1.2 as built by the JavaCPP Presets 1.5.14,
# under the LGPL-3.0 (configured with --enable-version3), with the libraries
# its build script links into it. The LGPL-3.0 (with GPL-3.0 section 6) asks
# whoever distributes that object code to keep its Corresponding Source
# available; the sites the build downloads it from can move or disappear: this
# archive keeps a copy next to the packages, on the same release page.
#
# The archive holds:
#   wifi-screen-streaming/   the program at the checked-out commit (git archive HEAD),
#                            with the WFSS bundle and every licence text;
#   javacpp-presets/         the build scripts of the JavaCPP Presets at the commit
#                            of the tag 1.5.14 (cppbuild.sh, ffmpeg/: patches and
#                            the FFmpeg build script);
#   ffmpeg-sources/          FFmpeg and every library ffmpeg/cppbuild.sh downloads
#                            for the default (LGPL) build, as downloaded, each
#                            checked against scripts/ffmpeg-sources.lock;
#   SOURCES.txt              where each one comes from, and how they are built.
#
# The list of downloads is read from ffmpeg/cppbuild.sh at the pinned commit
# (its "download URL FILE" lines and the NAME=value lines they use), never
# run: only plain assignments are read, and a URL that still holds a "$" after
# expansion stops the script. x264 and x265 (only in the -Pgpl=true build,
# never in releases) and NASM (a build tool) are left out.
#
# A source whose project moved it (zlib.net keeps only its latest release at the
# top) is taken from that project's official archive instead: see alternatives().
#
# Every download is checked against its SHA-256 in scripts/ffmpeg-sources.lock:
# a source that changed upstream stops the script. --write-lock records the
# SHA-256 of what it downloads now, into that file: run it once (and again when
# the Presets move), read the file, and commit it.
#
# Usage: scripts/package-sources.sh [--write-lock] OUTPUT.tar.xz
# Needs bash, git, curl, tar, xz and sha256sum. Writes nothing but OUTPUT (and
# with --write-lock the lock), and a temporary folder it deletes.

set -euo pipefail
export GIT_NO_REPLACE_OBJECTS=1 GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export LC_ALL=C

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOCK="$ROOT/scripts/ffmpeg-sources.lock"
PRESETS_REPOSITORY=https://github.com/bytedeco/javacpp-presets.git
# The commit of the tag 1.5.14 (org.bytedeco:ffmpeg:8.1.2-1.5.14 in build.gradle.kts).
PRESETS_COMMIT=d57d8a28635211e174df378611cb1952f751c943

die() { echo "error: $*" >&2; exit 1; }
info() { echo "==> $*"; }

WRITE=false
if [[ "${1:-}" == "--write-lock" ]]; then WRITE=true; shift; fi
[[ $# -eq 1 ]] || die "usage: scripts/package-sources.sh [--write-lock] OUTPUT.tar.xz"
OUT="$1"
case "$OUT" in /*) ;; *) OUT="$PWD/$OUT" ;; esac
[[ "$OUT" == *.tar.xz ]] || die "the output must be a .tar.xz file"
grep -q "ffmpeg:8.1.2-\$javacvVersion\|ffmpegVersion = \"8.1.2-\$javacvVersion\"" "$ROOT/build.gradle.kts" \
    && grep -q 'val javacvVersion = "1.5.14"' "$ROOT/build.gradle.kts" \
    || die "build.gradle.kts no longer uses FFmpeg 8.1.2 from the Presets 1.5.14: update PRESETS_COMMIT and the lock first"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
TOP="$WORK/top"
mkdir -p "$TOP/ffmpeg-sources"

info "the program at $(git -C "$ROOT" rev-parse HEAD)"
mkdir "$TOP/wifi-screen-streaming"
git -C "$ROOT" archive --format=tar HEAD | tar -x -C "$TOP/wifi-screen-streaming"

info "the JavaCPP Presets at $PRESETS_COMMIT"
git init -q "$WORK/presets"
git -C "$WORK/presets" fetch -q --depth 1 "$PRESETS_REPOSITORY" "$PRESETS_COMMIT"
[[ "$(git -C "$WORK/presets" rev-parse FETCH_HEAD)" == "$PRESETS_COMMIT" ]] || die "the Presets are not the pinned commit"
mkdir "$TOP/javacpp-presets"
git -C "$WORK/presets" archive --format=tar FETCH_HEAD -- cppbuild.sh pom.xml LICENSE.txt README.md ffmpeg \
    | tar -x -C "$TOP/javacpp-presets"
SCRIPT="$TOP/javacpp-presets/ffmpeg/cppbuild.sh"

# The plain NAME=value assignments of the script (letters, digits and . _ - only).
declare -A VARS
while IFS='=' read -r k v; do VARS[$k]="$v"; done < <(grep -E '^[A-Z0-9_]+=[A-Za-z0-9._-]+$' "$SCRIPT")

expand() {
    local s="$1" k
    for k in "${!VARS[@]}"; do
        s="${s//\$\{$k\}/${VARS[$k]}}"
        s="${s//\$$k/${VARS[$k]}}"
    done
    [[ "$s" != *'$'* ]] || die "cannot expand $1"
    printf '%s' "$s"
}

declare -A EXPECTED
if [[ -f "$LOCK" ]]; then
    while read -r sha file _; do
        [[ -z "$sha" || "$sha" == \#* ]] && continue
        EXPECTED[$file]="$sha"
    done < "$LOCK"
elif ! $WRITE; then
    die "scripts/ffmpeg-sources.lock is missing: run with --write-lock once, read it and commit it"
fi

LIST="$WORK/list"
: > "$LIST"
while read -r _ url file; do
    url="$(expand "$url")"
    file="$(expand "$file")"
    case "$file" in nasm-*|x264-*|x265-*) continue ;; esac
    [[ "$file" =~ ^[A-Za-z0-9._-]+$ ]] || die "unexpected file name $file"
    echo "$url $file" >> "$LIST"
done < <(grep -E '^download ' "$SCRIPT")
[[ -s "$LIST" ]] || die "no download found in ffmpeg/cppbuild.sh"

NEW_LOCK="$WORK/lock"
{
    echo "# SHA-256 of each source ffmpeg/cppbuild.sh of the JavaCPP Presets ($PRESETS_COMMIT)"
    echo "# downloads for the default (LGPL) FFmpeg build. Written by"
    echo "# scripts/package-sources.sh --write-lock; read before committing."
    echo "# sha256 file url"
} > "$NEW_LOCK"
# Official places a source moves to when its project publishes a newer one (the
# URL of the build script then stops working). Only the projects' own sites:
# every file is still checked against its SHA-256.
alternatives() {
    local url="$1" file="$2" v
    case "$url" in
        https://zlib.net/*)
            v="${file#zlib-}"; v="${v%.tar.gz}"
            echo "https://zlib.net/fossils/$file"
            echo "https://github.com/madler/zlib/releases/download/v$v/$file"
            ;;
    esac
}

fetch() {
    local url="$1" file="$2" alt
    if curl --proto '=https,http' --tlsv1.2 -fsSL --retry 3 -o "$TOP/ffmpeg-sources/$file" -- "$url"; then
        echo "$url"
        return 0
    fi
    while read -r alt; do
        [[ -n "$alt" ]] || continue
        echo "    $url is gone; trying $alt" >&2
        if curl --proto '=https' --tlsv1.2 -fsSL --retry 3 -o "$TOP/ffmpeg-sources/$file" -- "$alt"; then
            echo "$alt"
            return 0
        fi
    done < <(alternatives "$url" "$file")
    return 1
}

while read -r url file; do
    info "$file"
    url="$(fetch "$url" "$file")" || die "cannot download $file (from $url or any official alternative)"
    got="$(sha256sum "$TOP/ffmpeg-sources/$file" | cut -d ' ' -f 1)"
    if [[ -n "${EXPECTED[$file]:-}" ]]; then
        [[ "$got" == "${EXPECTED[$file]}" ]] || die "$file is not the one in scripts/ffmpeg-sources.lock: its source changed"
    elif ! $WRITE; then
        die "$file is not in scripts/ffmpeg-sources.lock"
    fi
    echo "$got $file $url" >> "$NEW_LOCK"
done < "$LIST"

if $WRITE; then
    cp "$NEW_LOCK" "$LOCK"
    info "wrote scripts/ffmpeg-sources.lock: read it, then commit it"
fi

cat > "$TOP/SOURCES.txt" <<EOF
The complete Corresponding Source of WiFi Screen Streaming (Desktop) at
commit $(git -C "$ROOT" rev-parse HEAD).

wifi-screen-streaming/  the program (EUPL-1.2), from
                        https://github.com/marcomorosi06/WiFiScreenStreaming-Desktop.
                        Build it as its BUILDING.md says.
javacpp-presets/        $PRESETS_REPOSITORY at $PRESETS_COMMIT
                        (tag 1.5.14): ffmpeg/cppbuild.sh builds FFmpeg 8.1.2 and
                        the libraries below into org.bytedeco:ffmpeg:8.1.2-1.5.14,
                        the FFmpeg the packages carry (LGPL-3.0-or-later).
ffmpeg-sources/         every source that script downloads for the default build,
                        as downloaded (SHA-256 below). Put them where the script
                        downloads them, then run it as the Presets' README says.

$(grep -v '^#' "$NEW_LOCK")

Licences: wifi-screen-streaming/src/main/resources/licenses/README.txt.
EOF

info "packing $OUT"
tar --sort=name --owner=0 --group=0 --numeric-owner --mtime='2026-01-01 00:00Z' \
    -C "$TOP" -cf - . | xz -T0 -9 > "$OUT"
sha256sum "$OUT"
