#!/usr/bin/env bash
# Writes scripts/gradle-verification-metadata.xml: the SHA-256 of every file
# Gradle downloads for the release build of this system (plugins, libraries,
# their metadata, the native jars of this platform), starting from the one
# already there, so that each system only adds its own. Run it on Linux,
# Windows (Git Bash) and macOS, read the diff, then commit it.
#
# The file lives in scripts/, not in gradle/: Gradle reads gradle/verification-
# metadata.xml on every build, and an IDE asks for files no release needs
# (sources, javadoc) that it would refuse. The release workflow copies it into
# gradle/ and runs with --dependency-verification=strict: every file of the
# packages is checked there, and nothing is trusted by name.

set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
KEPT="scripts/gradle-verification-metadata.xml"
USED="gradle/verification-metadata.xml"
trap 'rm -f "$USED"' EXIT
rm -f "$USED"
[[ -f "$KEPT" ]] && cp "$KEPT" "$USED"
./gradlew --write-verification-metadata sha256 clean compileKotlin checkLicenceInventory createReleaseDistributable \
    --no-build-cache --no-configuration-cache --no-daemon
cp "$USED" "$KEPT.part"
mv "$KEPT.part" "$KEPT"
echo "Written: $KEPT. Read it (git diff $KEPT), then commit it."
