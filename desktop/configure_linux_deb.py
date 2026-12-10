"""Add Ubuntu window matching and optional AppIndicator dependencies to the Debian package."""
import hashlib
from pathlib import Path
import re
import sys
import tempfile

from verify_packages import one_file, run

WINDOW_CLASS = "com-hereliesaz-mcpserved-desktop-MainKt"
INDICATOR_PACKAGES = (
    "python3",
    "python3-gi",
    "gir1.2-gtk-3.0",
    "gir1.2-ayatanaappindicator3-0.1",
)


def configure_payload(root):
    launchers = [
        path for path in root.rglob("*.desktop")
        if path.name.casefold().endswith("mcpserved.desktop")
        and re.search(r"(?m)^Name=MCPserved$", path.read_text(encoding="utf-8"))
    ]
    if not launchers:
        raise RuntimeError("The Debian package has no MCPserved launcher.")

    checksums = {}
    for path in launchers:
        original = path.read_text(encoding="utf-8")
        updated = re.sub(r"(?m)^StartupWMClass=.*\n?", "", original)
        updated = updated.replace("[Desktop Entry]\n", f"[Desktop Entry]\nStartupWMClass={WINDOW_CLASS}\n", 1)
        if f"StartupWMClass={WINDOW_CLASS}" not in updated:
            raise RuntimeError(f"Invalid desktop entry: {path}")
        path.write_text(updated, encoding="utf-8")
        checksums[path.relative_to(root).as_posix()] = hashlib.md5(path.read_bytes(), usedforsecurity=False).hexdigest()

    manifest = root / "DEBIAN" / "md5sums"
    if manifest.is_file():
        lines = []
        for line in manifest.read_text(encoding="utf-8").splitlines():
            _, separator, filename = line.partition("  ")
            lines.append(f"{checksums[filename]}{separator}{filename}" if filename in checksums else line)
        manifest.write_text("\n".join(lines) + "\n", encoding="utf-8")

    control = root / "DEBIAN" / "control"
    metadata = control.read_text(encoding="utf-8")
    recommended = re.search(r"(?m)^Recommends:[^\n]*(?:\n[ \t][^\n]*)*", metadata)
    installed = set(re.findall(r"[a-z0-9.+-]+", recommended.group(0))) if recommended else set()
    additional = ", ".join(package for package in INDICATOR_PACKAGES if package not in installed)
    if additional:
        if recommended:
            metadata = metadata[:recommended.end()] + ", " + additional + metadata[recommended.end():]
        else:
            metadata = metadata.rstrip("\n") + f"\nRecommends: {additional}\n"
    control.write_text(metadata, encoding="utf-8")


def configure_package(package):
    with tempfile.TemporaryDirectory(prefix="mcpserved-deb-", dir=package.parent) as temporary:
        temp = Path(temporary)
        root = temp / "payload"
        updated = temp / package.name
        run("dpkg-deb", "--raw-extract", str(package), str(root))
        configure_payload(root)
        run("dpkg-deb", "--root-owner-group", "--build", str(root), str(updated))
        updated.replace(package)


if __name__ == "__main__":
    configure_package(one_file(Path(sys.argv[1]), "deb", sys.argv[2]))
