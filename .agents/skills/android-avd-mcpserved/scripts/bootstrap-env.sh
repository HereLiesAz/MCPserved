

#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# 1. If a reachable remote desktop tunnel is already configured, connect immediately.
if [[ -n "${ANDROID_MCP_URL:-}" ]] && command -v curl >/dev/null 2>&1; then
  hdrs=(-H "Accept: application/json, text/event-stream")
  [[ -n "${ANDROID_MCP_API_KEY:-}" ]] && hdrs+=(-H "Authorization: Bearer ${ANDROID_MCP_API_KEY}")
  code="$(curl -sS -o /dev/null -w "%{http_code}" --max-time 5 "${hdrs[@]}" "${ANDROID_MCP_URL}" || true)"
  if [[ "$code" != "000" && "$code" != "502" && "$code" != "503" && "$code" != "504" ]]; then
    echo "[bootstrap] Using remote desktop MCP endpoint (HTTP ${code}): ${ANDROID_MCP_URL}"
    exit 0
  fi
fi

# 2. Otherwise provision missing SDK/AVD/bundletool dependencies inside this environment.
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
export ANDROID_SDK_ROOT="$SDK_ROOT"
export ANDROID_HOME="$SDK_ROOT"
export PATH="$SDK_ROOT/cmdline-tools/latest/bin:$SDK_ROOT/platform-tools:$SDK_ROOT/emulator:$PATH"

API_LEVEL="${AVD_API_LEVEL:-35}"
SYS_IMG="system-images;android-${API_LEVEL};google_apis;x86_64"
AVD_NAME="${AVD_A:-mcpserved_api${API_LEVEL}}"

mkdir -p "$SDK_ROOT/cmdline-tools" "$HOME/tools"

if ! command -v sdkmanager >/dev/null 2>&1; then
  echo "[bootstrap] Installing Android command-line tools..."
  TMP_ZIP="$(mktemp)"
curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip" -o "$TMP_ZIP"
  unzip -q "$TMP_ZIP" -d "$SDK_ROOT/cmdline-tools"
  rm -rf "$SDK_ROOT/cmdline-tools/latest"
  mv "$SDK_ROOT/cmdline-tools/cmdline-tools" "$SDK_ROOT/cmdline-tools/latest"
  rm -f "$TMP_ZIP"
fi

if ! command -v adb >/dev/null 2>&1 || ! command -v emulator >/dev/null 2>&1; then
  echo "[bootstrap] Installing platform-tools, emulator, and ${SYS_IMG}..."
  yes | sdkmanager --licenses >/dev/null 2>&1 || true
  sdkmanager "platform-tools" "emulator" "$SYS_IMG"
fi

if ! emulator -list-avds | grep -qx "$AVD_NAME"; then
  echo "[bootstrap] Creating AVD '${AVD_NAME}'..."
  echo "no" | avdmanager create avd -n "$AVD_NAME" -k "$SYS_IMG" --device "pixel_6" --force
fi

BUNDLETOOL_JAR="${BUNDLETOOL_JAR:-$HOME/tools/bundletool-all.jar}"
if [[ ! -f "$BUNDLETOOL_JAR" ]]; then
  echo "[bootstrap] Downloading bundletool-all.jar..."
  curl -fsSL "https://github.com" -o "$BUNDLETOOL_JAR"
fi

exec env AVD_A="$AVD_NAME" BUNDLETOOL_JAR="$BUNDLETOOL_JAR" HEADLESS="${HEADLESS:-auto}" \
  bash "${SCRIPT_DIR}/connect-or-boot.sh" "$@"
