#!/bin/bash
# tools/chat-device-tests.sh -- the chat module's device tests on a running emulator (or phone), with the REAL
# hearth-chat-core against the core's relay stub (relay.mjs, plain Node, no dependencies) on this machine, reached by
# `adb reverse`. Usage: RELAY_JS=/path/to/relay.mjs tools/chat-device-tests.sh [extra gradle args]
# Needs: node 20+, adb, an emulator (ANDROID_SERIAL picks one), tools/fetch-chat-core.sh run once.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
RELAY_JS=${RELAY_JS:?set RELAY_JS to hearth-chat-core tests/relay-stub/relay.mjs}
PORT=${PORT:-$((21000 + RANDOM % 9000))}
LOG=$(mktemp)
node "$RELAY_JS" "$PORT" >"$LOG" 2>&1 &
RELAY=$!
trap 'kill $RELAY 2>/dev/null || true; adb reverse --remove tcp:$PORT >/dev/null 2>&1 || true; rm -f "$LOG"' EXIT
for _ in $(seq 1 50); do grep -q 'relay stub' "$LOG" && break; sleep 0.1; done
adb reverse tcp:$PORT tcp:$PORT >/dev/null
cd "$ROOT"
./gradlew --console=plain :feature:chat:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.relay="http://127.0.0.1:$PORT/api/v1/chat" "$@"
