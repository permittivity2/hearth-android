#!/bin/bash
# tools/fetch-chat-core.sh -- puts hearth-chat-core's Android library (the .aar and its .pom) where the build finds it,
# third_party/maven/com/silverliningsllc/hearth/hearth-chat-core/<version>/, after checking each file's sha256 against
# third_party/hearth-chat-core.pin. Any other bytes are refused and nothing is left behind.
#
# The source (the first argument, else HEARTH_CHAT_CORE_URL, else url= in the pin):
#   - by default the core's public GitHub release, url= in third_party/hearth-chat-core.pin
#     (https://github.com/permittivity2/hearth-chat-core/releases/download/hearth-chat-v<version>), over https only, or
#   - a directory or file:// URL holding hearth-chat-core-<v>.aar and .pom (a build machine's local copy, e.g. the
#     core's tools/build-android.sh output), or another https:// base URL serving the same two files.
# Whatever the source, the sha256 pins decide: other bytes are refused.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
PIN="$ROOT/third_party/hearth-chat-core.pin"
pin() { sed -n "s/^$1=//p" "$PIN" | head -1; }
V=$(pin version); AAR_SHA=$(pin aar.sha256); POM_SHA=$(pin pom.sha256)
[ -n "$V" ] && [ -n "$AAR_SHA" ] && [ -n "$POM_SHA" ] || { echo "fetch-chat-core: $PIN lacks version/aar.sha256/pom.sha256" >&2; exit 2; }
SRC=${1:-${HEARTH_CHAT_CORE_URL:-$(pin url)}}
[ -n "$SRC" ] || { echo "fetch-chat-core: no source (no argument, no HEARTH_CHAT_CORE_URL, no url= in $PIN)" >&2; exit 2; }
DEST="$ROOT/third_party/maven/com/silverliningsllc/hearth/hearth-chat-core/$V"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT

get() { # get NAME -> $TMP/NAME
  case "$SRC" in
    https://*) curl -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 --retry 3 -o "$TMP/$1" "${SRC%/}/$1" ;;
    http://*) echo "fetch-chat-core: refusing a plain http:// source" >&2; exit 2 ;;
    file://*) cp "${SRC#file://}/$1" "$TMP/$1" ;;
    *) cp "$SRC/$1" "$TMP/$1" ;;
  esac
}
check() { # check FILE SHA
  local got; got=$(sha256sum "$1" | cut -d' ' -f1)
  if [ "$got" != "$2" ]; then echo "fetch-chat-core: $(basename "$1") has sha256 $got, the pin says $2: refused" >&2; exit 1; fi
}
get "hearth-chat-core-$V.aar"; check "$TMP/hearth-chat-core-$V.aar" "$AAR_SHA"
get "hearth-chat-core-$V.pom"; check "$TMP/hearth-chat-core-$V.pom" "$POM_SHA"
# the native libraries inside, each against its pin (where the pin names them)
mkdir "$TMP/x" && (cd "$TMP/x" && unzip -q "../hearth-chat-core-$V.aar" 'jni/*')
for abi in arm64-v8a armeabi-v7a x86_64; do
  want=$(pin "so.$abi.sha256"); [ -n "$want" ] || continue
  check "$TMP/x/jni/$abi/libhearth_chat_ffi.so" "$want"
done
mkdir -p "$DEST"
install -m 0644 "$TMP/hearth-chat-core-$V.aar" "$TMP/hearth-chat-core-$V.pom" "$DEST/"
echo "fetch-chat-core: hearth-chat-core $V in place ($DEST), sha256 checked"
