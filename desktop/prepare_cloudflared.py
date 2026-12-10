"""Stage the pinned native Cloudflare executable for Compose's app resources."""
import hashlib
from pathlib import Path
import platform
import shutil
import sys
import tarfile
import tempfile
from urllib.request import urlopen

VERSION = "2026.12.0"
# Exact asset SHA-256 digests from the GitHub release asset metadata.
ASSETS = {
    ("Linux", "x86_64"): ("cloudflared-linux-amd64", "55a73f40dfac9bee4a3bde83d8e8ff9364ba35816c4921adca949dc4fb9ba3ef"),
    ("Linux", "aarch64"): ("cloudflared-linux-arm64", "113022beb797eb4bb1fa4a32f451aac7ea013dbfad1a55ee22b59c424bf2d373"),
    ("Darwin", "x86_64"): ("cloudflared-darwin-amd64.tgz", "09d1bf18ac1659e14d008e4111be2e312b0227173ace39f96219c8e1fa3bf5a7"),
    ("Darwin", "aarch64"): ("cloudflared-darwin-arm64.tgz", "898c3fbb9660b56c1badc03e9cb978e9c503c206dc9ce611126da681de726d60"),
    ("Windows", "x86_64"): ("cloudflared-windows-amd64.exe", "d0e5ea55d46d0d28e5b55029f5a960b08751594634eb75e43652aeeb0082bcba"),
}


def download(url, destination):
    """Download only during packaging, never while a user connects."""
    with urlopen(url, timeout=120) as response, destination.open("wb") as stream:
        shutil.copyfileobj(response, stream)


def stage(root):
    """Verify the release asset before staging its executable and license."""
    system = platform.system()
    machine = platform.machine().lower()
    machine = {"amd64": "x86_64", "arm64": "aarch64"}.get(machine, machine)
    asset, expected = ASSETS[(system, machine)]
    common = root / "common"
    common.mkdir(parents=True, exist_ok=True)
    filename = "cloudflared.exe" if system == "Windows" else "cloudflared"
    with tempfile.TemporaryDirectory() as temporary:
        temp = Path(temporary)
        archive = temp / asset
        download(f"https://github.com/cloudflare/cloudflared/releases/download/{VERSION}/{asset}", archive)
        with archive.open("rb") as stream:
            actual = hashlib.file_digest(stream, "sha256").hexdigest()
        if actual != expected:
            raise RuntimeError(f"cloudflared release asset digest mismatch: {asset}")
        binary = temp / "native"
        if asset.endswith(".tgz"):
            with tarfile.open(archive, "r:gz") as tar:
                members = [m for m in tar.getmembers() if m.isfile() and Path(m.name).name == "cloudflared"]
                if len(members) != 1:
                    raise RuntimeError("Expected exactly one regular cloudflared executable")
                with tar.extractfile(members[0]) as source, binary.open("wb") as output:
                    shutil.copyfileobj(source, output)
        else:
            shutil.copyfile(archive, binary)
        binary.chmod(0o755)
        license_path = temp / "LICENSE"
        download(f"https://raw.githubusercontent.com/cloudflare/cloudflared/{VERSION}/LICENSE", license_path)
        data = license_path.read_bytes()
        blob = b"blob " + str(len(data)).encode() + b"\0" + data
        if hashlib.sha1(blob, usedforsecurity=False).hexdigest() != "7a4a3ea2424c09fbe48d455aed1eaa94d9124835":
            raise RuntimeError("cloudflared license blob mismatch")
        shutil.copy2(binary, common / filename)
        shutil.copy2(license_path, common / "cloudflared-LICENSE.txt")
        obsolete = common / ("cloudflared" if system == "Windows" else "cloudflared.exe")
        obsolete.unlink(missing_ok=True)


if __name__ == "__main__":
    stage(Path(sys.argv[1]))
