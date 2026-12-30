#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# The wireless controller's Java part on a PC, no Android and no controller needed: bash tools/pad_test/run.sh <output directory> [cases...]
#   the classes without Android types with a played controller (PadTest), then the real service, hub and clients against a played
#   Android (android/, HubTest). Needs JAVA_HOME (17 or newer).
set -euo pipefail
T="$(cd "$(dirname "$0")" && pwd)"; S="$T/../../platforms/android/app/src/main/java/dev/melee/pad"
mkdir -p "$1"; cd "$1"; shift; rm -rf shared own files; mkdir -p shared own files
w() { if command -v cygpath > /dev/null; then cygpath -m "$1"; else echo "$1"; fi; }
C="$JAVA_HOME/bin/javac"; X=":"; [ -z "${WINDIR:-}" ] || X=";"
{ find "$T/android" -name '*.java'; echo "$T/HubTest.java"; } | while read -r f; do echo "\"$(w "$f")\""; done > list
"$C" --release 17 -encoding UTF-8 -d shared @list
{ ls "$S"/*.java | grep -v 'PadNative\|PadSign'; echo "$T/PadNative.java"; echo "$T/Door.java"; echo "$T/PadTest.java"; } | while read -r f; do echo "\"$(w "$f")\""; done > list
"$C" --release 17 -encoding UTF-8 -cp shared -d own @list
J=("$JAVA_HOME/bin/java" -Dstdout.encoding=UTF-8); BAD=0
"${J[@]}" -cp "shared${X}own" dev.melee.pad.PadTest || BAD=1
CASES=(${*:-first refused off play gap away back crash battery lost xbox two retry flat}); I=()
for c in "${CASES[@]}"; do "${J[@]}" -cp shared HubTest "$c" files own/ > "$c.txt" 2>&1 & I+=($!); done
for i in "${!CASES[@]}"; do if wait "${I[$i]}"; then echo "${CASES[$i]}: ok"; else BAD=1; echo "${CASES[$i]}: FAILED"; head -60 "${CASES[$i]}.txt" | cut -c1-260; fi; done
exit $BAD
