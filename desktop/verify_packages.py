"""Exercise every installer payload on the native build host.

The smoke test needs no phone, account, pairing or GUI. It uses the network for
an inert Quick Tunnel probe and otherwise starts the
same packaged executable registered in AI hosts and verifies JSON-RPC framing
and the MCP initialization/ping contract. This is not a signing or GUI test.
"""

import json
import os
from pathlib import Path
import platform
import plistlib
import subprocess
import sys
import tempfile
import time


def run(*args, **kwargs):
    """Run a native extraction utility, propagating failures and timeouts."""
    return subprocess.run(args, check=True, timeout=180, **kwargs)


# The live Quick Tunnel probe depends on a hosted runner reaching Cloudflare. Those
# failures are transient and move between OS runners from run to run, so they are
# retried; any other failure (a rejected request, a wrong response) is a real bug and
# fails at once.
TRANSIENT_MARKERS = (
    "Network is unreachable", "UnknownHostException", "HttpConnectTimeoutException",
    "HTTP connect timed out", "Connection reset", "Connection refused",
    "Temporary failure in name resolution", "did not announce a Quick Tunnel URL",
    "Quick Tunnel startup failed", "Quick Tunnel edge registration failed",
)


def is_transient(output):
    """True when [output] looks like a network blip rather than a product failure."""
    return any(marker in output for marker in TRANSIENT_MARKERS)


def run_live_check(launcher, env, root, attempts=3, backoff=(20, 45),
                   runner=subprocess.run, sleep=time.sleep):
    """Run the live Quick Tunnel check, retrying only transient network failures."""
    last = ""
    for attempt in range(1, attempts + 1):
        try:
            live = runner(
                [str(launcher), "host", "tunnel", "check-live"],
                capture_output=True, text=True, encoding="utf-8", errors="replace",
                env=env, cwd=root, timeout=720,
            )
        except subprocess.TimeoutExpired:
            last = "check-live timed out"
        else:
            if live.returncode == 0 and "Quick Tunnel live smoke passed" in live.stdout:
                return live
            last = f"{live.stdout} {live.stderr}"
            if not is_transient(last):
                raise RuntimeError(f"Packaged Quick Tunnel failed: {last}")
        if attempt < attempts:
            wait = backoff[min(attempt - 1, len(backoff) - 1)]
            print(f"Quick Tunnel check attempt {attempt}/{attempts} hit a network error; "
                  f"retrying in {wait}s", flush=True)
            sleep(wait)
    raise RuntimeError(f"Packaged Quick Tunnel failed after {attempts} attempts: {last}")


def one_file(root, suffix, version):
    """Reject missing, duplicate or empty packages for the current version."""
    matches = [
        path for path in (root / suffix).glob("*." + suffix)
        if path.is_file() and path.stat().st_size and (
            "-" + version + "." in path.name
            or "-" + version + "-" in path.name
            or "_" + version + "_" in path.name
        )
    ]
    if len(matches) != 1:
        raise RuntimeError(f"Expected one {suffix} installer for {version}, got {matches}")
    return matches[0].resolve()


def handshake(root, name):
    """Check the installed launcher, using literal independently expected RPC results."""
    launchers = [
        path for path in root.rglob("*")
        if path.name.casefold() == name.casefold() and path.is_file()
        and (name.endswith(".exe") or os.access(path, os.X_OK))
    ]
    if len(launchers) != 1:
        raise RuntimeError(f"Expected one {name} launcher in {root}, got {launchers}")

    # Verify the actual installed helper without opening a tunnel or using PATH.
    filename = "cloudflared.exe" if platform.system() == "Windows" else "cloudflared"
    helpers = [path for path in root.rglob(filename) if path.is_file()]
    if len(helpers) != 1:
        raise RuntimeError(f"Expected one bundled {filename}, got {helpers}")
    if not helpers[0].with_name("cloudflared-LICENSE.txt").is_file():
        raise RuntimeError("The bundled cloudflared license is missing")
    probe_env = {key: value for key, value in os.environ.items()
                 if not key.upper().startswith("MCPSERVED_")}
    # Call the launcher, not the raw resource: this also tests executable staging.
    version = run(str(launchers[0].resolve()), "host", "tunnel", "check",
                  capture_output=True, text=True, env=probe_env, cwd=root)
    if "cloudflared version 2026.12.0" not in version.stdout + version.stderr:
        raise RuntimeError(f"Unexpected bundled cloudflared version: {version.stdout} {version.stderr}")

    # Exercise the real bundled CLI, ephemeral TLS certificate, public route,
    # OAuth discovery, unauthorized rejection and authenticated MCP ping.
    live = run_live_check(launchers[0].resolve(), probe_env, root)
    print(live.stdout.strip(), flush=True)

    # ADB mode is deliberately selected: initialize and ping do not call ADB.
    # Strip inherited MCP configuration so no production device can be contacted.
    env = {key: value for key, value in os.environ.items()
           if not key.upper().startswith("MCPSERVED_")}
    env["MCPSERVED_MODE"] = "adb"
    # Regression: legacy flags inherited from the user's environment must not stop the
    # packaged JVM from starting ("Failed to launch JVM" on Windows).
    env["JAVA_TOOL_OPTIONS"] = "-XX:+UseConcMarkSweepGC -XX:MaxPermSize=256m"
    requests = (
        '{"jsonrpc":"2.0","id":17,"method":"initialize","params":'
        '{"protocolVersion":"2025-06-18","capabilities":{},'
        '"clientInfo":{"name":"installer-smoke","version":"1"}}}\n'
        '{"jsonrpc":"2.0","method":"notifications/initialized"}\n'
        '{"jsonrpc":"2.0","id":23,"method":"ping"}\n'
    )
    result = subprocess.run(
        [str(launchers[0].resolve()), "stdio"],
        input=requests, capture_output=True, text=True, encoding="utf-8",
        errors="replace", env=env, cwd=root, timeout=60,
    )
    if result.returncode != 0:
        raise RuntimeError(f"Packaged launcher exited {result.returncode}: {result.stderr}")
    responses = [json.loads(line) for line in result.stdout.splitlines()]
    if len(responses) != 2:
        raise RuntimeError(f"Expected exactly two JSON-RPC responses: {result.stdout!r}")
    initial, ping = responses
    if (initial.get("jsonrpc") != "2.0" or initial.get("id") != 17
            or initial.get("result", {}).get("protocolVersion") != "2025-06-18"
            or initial.get("result", {}).get("serverInfo", {}).get("name") != "mcpserved"
            or "tools" not in initial.get("result", {}).get("capabilities", {})):
        raise RuntimeError(f"Invalid MCP initialize response: {initial}")
    if ping != {"jsonrpc": "2.0", "id": 23, "result": {}}:
        raise RuntimeError(f"Invalid MCP ping response: {ping}")
    print(f"MCP stdio smoke passed: {launchers[0]}", flush=True)
    paired_unreachable(launchers[0].resolve(), root)


def paired_unreachable(launcher, root):
    """A pairing with no reachable device must not kill the stdio server at startup.

    Regression: the server once threw before reading stdin, which the console-less
    Windows launcher reports only as "Failed to launch JVM". It must answer the
    handshake and report the unreachable device as a tool error instead.
    """
    with tempfile.TemporaryDirectory(prefix="mcpserved-home-") as home:
        config = Path(home) / ".config" / "mcpserved"
        config.mkdir(parents=True)
        (config / "pairing.json").write_text(json.dumps({
            "deviceId": "installer-smoke",
            "serverPrivateKey": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "devicePublicKey": "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
        }))
        env = {key: value for key, value in os.environ.items()
               if not key.upper().startswith("MCPSERVED_")}
        env["MCPSERVED_MODE"] = "app"
        # An explicit unreachable host takes the direct-probe path: same startup failure as an
        # absent phone, but no mDNS browse, whose timing depends on the runner's network.
        env["MCPSERVED_HOST"] = "127.0.0.1"
        env["JAVA_TOOL_OPTIONS"] = "-Duser.home=" + home
        requests = (
            '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",'
            '"capabilities":{},"clientInfo":{"name":"installer-smoke","version":"1"}}}\n'
            '{"jsonrpc":"2.0","id":2,"method":"ping"}\n'
            '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"capabilities","arguments":{}}}\n'
        )
        result = subprocess.run(
            [str(launcher), "stdio"], input=requests, capture_output=True, text=True,
            encoding="utf-8", errors="replace", env=env, cwd=root, timeout=120,
        )
    if result.returncode != 0:
        raise RuntimeError(f"Paired launcher exited {result.returncode}: {result.stderr}")
    responses = [json.loads(line) for line in result.stdout.splitlines()]
    if [r.get("id") for r in responses] != [1, 2, 3]:
        raise RuntimeError(f"Expected responses 1, 2, 3 with an unreachable device: {result.stdout!r}")
    call = responses[2].get("result", {})
    text = "".join(part.get("text", "") for part in call.get("content", []))
    if call.get("isError") is not True or "did not answer" not in text:
        raise RuntimeError(f"Unreachable device must be a tool error: {responses[2]}")
    print("MCP paired-but-unreachable smoke passed", flush=True)


def verify(root, version, product_version, mac_build_version):
    """Extract or mount the generated packages without installing them system-wide."""
    system = platform.system()
    with tempfile.TemporaryDirectory(prefix="mcpserved-installer-") as temp:
        work = Path(temp)
        if system == "Linux":
            deb = one_file(root, "deb", version)
            deb_root = work / "deb"
            deb_root.mkdir()
            run("dpkg-deb", "-x", str(deb), str(deb_root))
            matching_launchers = [
                path for path in deb_root.rglob("*.desktop")
                if path.name.casefold().endswith("mcpserved.desktop")
                and "StartupWMClass=com-hereliesaz-mcpserved-desktop-MainKt" in path.read_text(encoding="utf-8").splitlines()
            ]
            if not matching_launchers:
                raise RuntimeError("Ubuntu launcher lacks the MCPServed window class.")
            handshake(deb_root, "MCPserved")

            rpm = one_file(root, "rpm", version)
            rpm_root = work / "rpm"
            rpm_root.mkdir()
            # Use a file rather than a shell pipeline, so both return codes are checked.
            archive = work / "payload.cpio"
            with archive.open("wb") as output:
                run("rpm2cpio", str(rpm), stdout=output)
            with archive.open("rb") as payload:
                run("cpio", "-idm", "--no-absolute-filenames", cwd=rpm_root, stdin=payload)
            handshake(rpm_root, "MCPserved")
        elif system == "Darwin":
            dmg = one_file(root, "dmg", version)
            mount = work / "mount"
            mount.mkdir()
            run("hdiutil", "attach", str(dmg), "-readonly", "-nobrowse", "-mountpoint", str(mount))
            try:
                bundle = mount / "MCPserved.app"
                with (bundle / "Contents" / "Info.plist").open("rb") as stream:
                    info = plistlib.load(stream)
                expected_short = ".".join(product_version.split(".")[:3])
                if info.get("CFBundleShortVersionString") != expected_short:
                    raise RuntimeError(f"Incorrect visible macOS version: {info.get('CFBundleShortVersionString')!r}, expected {expected_short!r}")
                if info.get("CFBundleVersion") != mac_build_version:
                    raise RuntimeError(f"Incorrect macOS build identifier: {info.get('CFBundleVersion')!r}, expected {mac_build_version!r}")
                run("codesign", "--verify", "--strict", str(bundle))
                print(f"macOS bundle version verified: {expected_short} ({mac_build_version})", flush=True)
                handshake(mount, "MCPserved")
            finally:
                run("hdiutil", "detach", str(mount))
        elif system == "Windows":
            msi = one_file(root, "msi", version)
            run("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                "-File", str(Path(__file__).with_name("configure_windows_msi.ps1")),
                "-Msi", str(msi), "-VerifyOnly")
            target = work / "admin"
            target.mkdir()
            log = work / "msi.log"
            try:
                run("msiexec.exe", "/a", str(msi), "/qn", "/norestart",
                    f"TARGETDIR={target}", "/L*v", str(log))
            except subprocess.CalledProcessError:
                if log.exists():
                    print(log.read_text(encoding="utf-16", errors="replace")[-12000:], file=sys.stderr)
                raise
            handshake(target, "MCPserved.exe")
        else:
            raise RuntimeError(f"Unsupported packaging host: {system}")


if __name__ == "__main__":
    if len(sys.argv) != 5:
        raise SystemExit("Usage: verify_packages.py PACKAGE_ROOT NATIVE_VERSION PRODUCT_VERSION MAC_BUILD_VERSION")
    verify(Path(sys.argv[1]).resolve(), sys.argv[2], sys.argv[3], sys.argv[4])
