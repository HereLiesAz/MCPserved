# Bundled cloudflared provenance and integrity

The Android Quick and Named Tunnel modes execute the bundled ARM binaries,
packaged as `libcloudflared.so` (a position-independent executable, **not** a JNI library).
These are rebuilt from Cloudflare's `cloudflared` source at
`733bfb939963e150dcf5c4faddb1603f744fbc98` (release 2026.8.2), with
Android NDK/Bionic, `CGO_ENABLED=1` and `-buildmode=pie`. The exact
two-ABI rebuild commands and original Android DNS/PIE reasons are in
[CloudflareTunnel.kt](../../app/src/main/java/com/hereliesaz/mcpserved/transport/CloudflareTunnel.kt).

## Pinned repository artifacts

| ABI | Git blob SHA-1 of checked-in executable |
| --- | --- |
| arm64-v8a | `b96ce1ff861edb895fd1a87c0d67b31391591efc` |
| armeabi-v7a | `0142aad65724c21a93e83177142708334260a04d` |

The Gradle `verifyCloudflaredBinaries` task streams each file, computes Git's
`SHA1("blob " + byteLength + NUL + content)` and compares it with the pinned
IDs. `preBuild` depends on that task, so APK/AAB builds refuse modified
bundles until a reviewer updates the baseline deliberately. A simple Git blob
hash does **not** demonstrate that the build reproduces upstream source.
These bytes are not Cloudflare-signed release assets, and a fully reproducible
toolchain + independently checked SHA-256 provenance remains future work.

The binary was previously exercised on Android to establish PIE startup;
actual tunnel connectivity and DNS resolution must be checked on device.
Do not infer either from an ELF header, a successful Gradle build, or these hashes.

## Desktop installers

Windows x64, Linux x64/ARM64, and macOS x64/ARM64 package Cloudflare's native
2026.12.0 release executable and Apache license via `desktop/prepare_cloudflared.py`.
The script pins the SHA-256 of each release asset from GitHub asset metadata,
not the mutable latest URL, and verifies the license Git blob. The installer
smoke test runs `mcpserved host tunnel check`, which invokes the bundled binary
with `--version` through the actual launcher without opening a tunnel.
Compose may drop POSIX execute permissions when copying native resources. In
that case the launcher stages the bundled bytes in a mode-0700 temporary
directory, grants execution only to the current user, and deletes the copy
when the invocation ends. It never changes the installed app or needs elevation.
The existing **This computer → Connect to ChatGPT** action uses that binary;
`MCPSERVED_CLOUDFLARED` remains an explicit override. The helper is not downloaded
at runtime, and automatic helper updates are disabled. Origin TLS verification
and OAuth are unchanged. A successful version probe does not prove tunnel connectivity.

The installed launcher also runs `host tunnel check-live` in native installer
CI on Linux, macOS and Windows. It provisions an ephemeral Quick Tunnel to an
inert loopback TLS listener (no desktop tools), verifies public OAuth discovery,
HTTP 401 without a bearer and an authenticated MCP ping, then tears it down.
A provisioning or connectivity failure fails packaging verification. The
launcher isolates default named-tunnel configuration, retains bounded startup
messages, excludes the provisioning API from URL detection and validates the local
HTTPS certificate and unauthenticated rejection using an isolated trust store.
It tries automatic transport first and HTTP/2 over TCP on bounded retries with
longer backoff for HTTP 429. The assigned URL is not readiness: desktop waits for cloudflared's actual edge
registration before public HTTPS discovery. The public probe and authenticated
ping share the project's OkHttp client, which retries alternate resolved addresses
without disabling TLS or following redirects. Public readiness requires the exact
OAuth discovery resource; diagnostics distinguish provisioning, registration,
local TLS and public HTTP failures.
TLS verification remains on. Each platform must pass its live test before its
installer can be published; a failed platform does not hide the others.
