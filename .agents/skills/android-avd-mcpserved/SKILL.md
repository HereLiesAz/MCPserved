---
name: android-avd-mcpserved
description: Spin up, connect to, or control an Android Virtual Device (AVD) over MCPserved (stdio or Streamable HTTP) with browser streaming (serve-avd) to install, launch, test, and compare APK or AAB builds from either a local workstation or a cloud agent session.
---

# Android AVD Testing & Control via MCPserved

Use this skill whenever you need to deploy, launch, inspect, automate, or compare Android `.apk` or `.aab` builds on an emulator from either a local machine or a remote/cloud AI session.

## 1. Detect Execution Environment First

1. **Remote / Cloud Agent (`ANDROID_MCP_URL` is set, or no local `adb`/`emulator` exists):**
   - Connect to `$ANDROID_MCP_URL` with header `Authorization: Bearer $ANDROID_MCP_API_KEY`.
   - If `ANDROID_MCP_URL_B` is set, register both slots (`android-avd-a` and `android-avd-b`) for side-by-side comparison.
2. **Local Workstation (`adb` and `emulator` are on `PATH`):**
   - Run `scripts/connect-or-boot.ps1` (Windows) or `scripts/connect-or-boot.sh` (Linux/macOS) to boot AVD(s), keep screens awake (`svc power stayon true`), start `serve-avd` (`http://localhost:3200`), and expose `mcpserved stdio` via `supergateway`.

## 2. Operational Guardrails

- Keep the screen awake with `adb -s <serial> shell svc power stayon true` so Accessibility trees stay populated.
- Set `MCPSERVED_MODE=adb` on fresh/unpaired AVDs (`auto` fails closed when a pairing file exists and the paired app is unreachable).
- For `.aab` bundles, convert with `bundletool build-apks --connected-device --device-id=<serial>` before running `bundletool install-apks`.
