#!/usr/bin/env bash
set -euo pipefail

AVD_A="${AVD_A:-}"
AVD_B="${AVD_B:-}"
APP_A="${APP_A:-}"
APP_B="${APP_B:-}"
DUAL="${DUAL:-0}"
MODE="${MCPSERVED_MODE:-adb}"
BUNDLETOOL_JAR="${BUNDLETOOL_JAR:-$HOME/tools/bundletool-all.jar}"
NO_LAUNCH="${NO_LAUNCH:-0}"
HEADLESS="${HEADLESS:-auto}"
MCPSERVED_BIN="${MCPSERVED_BIN:-mcpserved}"
BIND_HOST="${BIND_HOST:-127.0.0.1}"
PREVIEW_PORT_A="${PREVIEW_PORT_A:-3200}"
PREVIEW_PORT_B="${PREVIEW_PORT_B:-3201}"
MCP_PORT_A="${MCP_PORT_A:-8000}"
MCP_PORT_B="${MCP_PORT_B:-8001}"
API_KEY_A="${AVD_MCP_API_KEY_A:-${ANDROID_MCP_API_KEY:-}}"
API_KEY_B="${AVD_MCP_API_KEY_B:-${ANDROID_MCP_API_KEY_B:-}}"

if [[ -n "${ANDROID_MCP_URL:-}" ]] && command -v curl >/dev/null 2>&1; then
  hdrs=(-H "Accept: application/json, text/event-stream")
  [[ -n "${ANDROID_MCP_API_KEY:-}" ]] && hdrs+=(-H "Authorization: Bearer ${ANDROID_MCP_API_KEY}")
  code="$(curl -sS -o /dev/null -w "%{http_code}" --max-time 5 "${hdrs[@]}" "${ANDROID_MCP_URL}" || true)"
  if [[ "$code" != "000" && "$code" != "502" && "$code" != "503" && "$code" != "504" ]]; then
    echo "[remote] Reachable (HTTP ${code}): ${ANDROID_MCP_URL}"
    exit 0
  fi
fi

for bin in adb emulator npx "$MCPSERVED_BIN"; do
  command -v "$bin" >/dev/null 2>&1 || { echo "Missing required binary: $bin" >&2; exit 1; }
done

gen_key() { head -c 24 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=\n'; }
[[ -z "$API_KEY_A" ]] && API_KEY_A="$(gen_key)"
[[ -z "$API_KEY_B" ]] && API_KEY_B="$(gen_key)"

mapfile -t AVDS < <(emulator -list-avds | sed '/^[[:space:]]*$/d')
[[ "${#AVDS[@]}" -eq 0 ]] && { echo "No AVDs found." >&2; exit 1; }
[[ -z "$AVD_A" ]] && AVD_A="${AVDS[0]}"
[[ "$DUAL" -eq 1 && -z "$AVD_B" ]] && AVD_B="${AVDS[1]:-${AVDS[0]}}"

PIDS=()
trap 'for p in "${PIDS[@]:-}"; do kill "$p" >/dev/null 2>&1 || true; done' EXIT INT TERM

boot_slot() {
  local label="$1" avd="$2" port="$3" app="$4" serial="emulator-${port}"
  if ! adb devices | grep -q "^${serial}[[:space:]]\+device$"; then
    local eargs=(-avd "$avd" -port "$port" -no-snapshot-load)
    [[ "$DUAL" -eq 1 && "$AVD_A" == "$AVD_B" ]] && eargs+=(-read-only)
    if [[ "$HEADLESS" == "1" || ( "$HEADLESS" == "auto" && "$(uname -s)" == "Linux" && -z "${DISPLAY:-}" && -z "${WAYLAND_DISPLAY:-}" ) ]]; then
      eargs+=(-no-window -no-audio)
      [[ "$(uname -s)" == "Linux" && ! -w /dev/kvm ]] && eargs+=(-gpu swiftshader_indirect -accel off)
    fi
    emulator "${eargs[@]}" >/tmp/emu-"${label}".log 2>&1 &
  fi
  adb -s "$serial" wait-for-device >/dev/null
  while [[ "$(adb -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n')" != "1" ]]; do sleep 2; done
  adb -s "$serial" shell svc power stayon true >/dev/null
  if [[ -n "$app" ]]; then
    if [[ "${app,,}" == *.aab ]]; then
      java -jar "$BUNDLETOOL_JAR" build-apks --bundle="$app" --output="/tmp/${label}.apks" --connected-device --device-id="$serial" --overwrite
      java -jar "$BUNDLETOOL_JAR" install-apks --apks="/tmp/${label}.apks" --device-id="$serial"
    else
      adb -s "$serial" install -r "$app"
    fi
  fi
}

ADB_BIN="$(command -v adb)"
MCP_PATH="$(command -v "$MCPSERVED_BIN")"
boot_slot "Agent-A" "$AVD_A" 5554 "$APP_A"
ANDROID_SERIAL="emulator-5554" PORT="$PREVIEW_PORT_A" npx -y serve-avd >/tmp/serve-avd-A.log 2>&1 &
PIDS+=($!)
MCPSERVED_ADB_SERIAL="emulator-5554" MCPSERVED_MODE="$MODE" MCPSERVED_ADB="$ADB_BIN" \
  npx -y supergateway --stdio "\"${MCP_PATH}\" stdio" --outputTransport streamableHttp --host "$BIND_HOST" --port "$MCP_PORT_A" --streamableHttpPath /mcp --apiKey "$API_KEY_A" >/tmp/mcpserved-gw-A.log 2>&1 &
PIDS+=($!)
echo "Agent-A: preview=http://localhost:${PREVIEW_PORT_A} mcp=http://${BIND_HOST}:${MCP_PORT_A}/mcp key=${API_KEY_A}"

if [[ "$DUAL" -eq 1 ]]; then
  boot_slot "Agent-B" "$AVD_B" 5556 "$APP_B"
  ANDROID_SERIAL="emulator-5556" PORT="$PREVIEW_PORT_B" npx -y serve-avd >/tmp/serve-avd-B.log 2>&1 &
  PIDS+=($!)
  MCPSERVED_ADB_SERIAL="emulator-5556" MCPSERVED_MODE="$MODE" MCPSERVED_ADB="$ADB_BIN" \
    npx -y supergateway --stdio "\"${MCP_PATH}\" stdio" --outputTransport streamableHttp --host "$BIND_HOST" --port "$MCP_PORT_B" --streamableHttpPath /mcp --apiKey "$API_KEY_B" >/tmp/mcpserved-gw-B.log 2>&1 &
  PIDS+=($!)
  echo "Agent-B: preview=http://localhost:${PREVIEW_PORT_B} mcp=http://${BIND_HOST}:${MCP_PORT_B}/mcp key=${API_KEY_B}"
fi
wait
