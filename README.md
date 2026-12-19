# MCPserved

**Give a model hands. Keep the keys.**

A model that can read a phone's screen, tap, type and launch apps is useful. It
is also the kind of thing you should be a little nervous about. MCPserved is the
nervousness, engineered: an MCP server for Android where the phone, not the
model, decides what is allowed, and where the default path touches nothing but
hardware you already own.

~~~
                          ┌─ adb: input / uiautomator / screencap          (quick connect)
Claude ─ MCP server ─────┼─ mDNS discovery → direct LAN socket → app       (auto-discovery)
        (stdio)           └─ adb forward → 127.0.0.1 → on-device app        (paired upgrade)
~~~

## The suite

| Piece | What it does |
| --- | --- |
| **Desktop app** (`desktop/`) | Compose app for Windows, macOS and Linux. Finds phones on Wi-Fi, pairs them, wires itself into your AI hosts in one click, and *is* the stdio MCP server (`mcpserved stdio`). |
| **Android app** (`app/`) | The enforcement point. Accessibility-backed control, per-package, per-scope, expiring grants, a notification mirror, macros, and its own MCP endpoint a host can dial directly. |
| **20 MCP tools** | `ui_tree`, `tap`, `type`, `launch`, `screenshot`, `notifications`, `clipboard_*`, `macro_*`, `shell` and more. One surface over two backends; a tool the device cannot honor is absent, not broken. See [mcp-tools](docs/guide/mcp-tools.md). |
| **Claude Code plugin** (`.claude-plugin/`) | `/plugin install` and the server is registered. Launches the installed app, falls back to the bundled Node server, then to a checksum-verified release download. |
| **AVD skill** (`.agents/skills/android-avd-mcpserved/`) | Teaches an agent to boot an emulator, install and compare APK/AAB builds, and stream the screen to a browser, from a workstation or a cloud session. |
| **Relay** (`relay/`) | Opt-in and blind. For a host with no path to the phone, it forwards sealed bytes it cannot read. Runs on a Cloudflare Worker or plain Node. |
| **Duplex MCP** (`mcp/`) | Opt-in broker that lets two agents talk to each other, full duplex, with per-peer tokens. Never touches a phone. See [duplex](docs/guide/duplex-agent-mcp.md). |

## See it

The desktop app, as it ships. Dark plum, amber for the thing you are meant to press.

| | |
| --- | --- |
| ![Devices: connection state, discovery, background service](docs/images/desktop-devices.png) | ![AI Hosts: one-click registration for each supported client](docs/images/desktop-ai-hosts.png) |
| **Devices** — what is paired, what adb sees, what answered on Wi-Fi. | **AI Hosts** — one click per client, or all of them. No config files. |
| ![Set up: serving this computer with explicit, expiring local grants](docs/images/desktop-setup.png) | ![AVD Host: emulator stack with optional APK/AAB slots](docs/images/desktop-avd-host.png) |
| **Set up** — every local permission is opt-in and expires in an hour. | **AVD Host** — boot a dual-emulator stack and compare two builds. |

These are the desktop app on a machine with no phone attached, so Devices is
honestly empty. The pairing screen shows a live one-time key and is left out.

## Why it is built this way

- **Local by default.** USB, adb over your Wi-Fi, or a direct LAN socket found
  over mDNS. No relay, no cloud, no account. The remote paths exist; they are
  off, and say so before you turn them on.
- **The phone says yes.** The desktop server holds no authority; it sits
  downstream of a model's output, the component least suited to being the thing
  that approves. Grants live on the device: `OBSERVE`, `INTERACT`, `TYPE`,
  `LAUNCH`, `SHELL`, per package, revocable, expiring. There is no denylist of
  "sensitive apps", because a denylist is wrong the moment something is rebranded.
- **Check, act, check again.** Every mutating call reads the foreground app,
  verifies the grant, acts, and reads the foreground app once more. Windows
  change between the check and the act; the second read is how you find out.
- **Sealed frames.** X25519, HKDF-SHA256, ChaCha20-Poly1305, paired out of band
  by QR. Discovery reveals an address; an address is useless without the secret.
- **Two backends, one device.** Plain `adb` for a no-install quick connect; the
  paired app for the semantic accessibility tree. The model cannot tell which
  one it has, and the capability report is honest about what each lacks.
- **Candid about limits.** See [Known constraints](#known-constraints). iOS is
  listed there. It is not coming.

## Start here

**As a Claude Code plugin**

~~~
/plugin marketplace add HereLiesAz/MCPserved
/plugin install mcpserved@mcpserved
~~~

The plugin launches the installed desktop app if it finds one, otherwise builds
the bundled Node server (Node 20+ and npm), otherwise downloads the released
bundle and verifies its SHA-256 before running it. Details in
[docs/guide/plugin.md](docs/guide/plugin.md).

**As a desktop app.** Install from the releases page, open it, pick your phone
under **Devices**, and use **AI Hosts** to connect Claude Desktop, Claude Code,
Cursor, VS Code, Windsurf or Cline. See [Setup](#setup).

**With only adb.** Enable USB debugging, plug in, point a host at `mcpserved
stdio`. No app on the phone.

**The AVD skill.**

~~~bash
bash scripts/install-skill.sh --hosts claude          # Linux / macOS
powershell -File scripts/install-skill.ps1 -Hosts claude   # Windows
~~~

## Local first, remote when you must

A **Compose desktop application** and an Android application that let an
authorized client observe and control a phone — over plain `adb` for a quick
connect, or through the on-device app for a richer, per-package-granted surface.

The desktop side is a Compose for Desktop app that ships as a native installer
for Windows, macOS, and Linux. It doubles as the MCP server: launched with no
arguments it opens a window for pairing, Wi-Fi discovery, and one-click host
setup; launched with `stdio` it is the headless server an AI host spawns and
speaks to over stdin/stdout.

By default, everything is local. There is no relay and no cloud in the path:
control travels a USB cable, an adb-over-Wi-Fi session, or a direct LAN socket
to a phone the desktop found over mDNS. The desktop server holds no authority
of its own — it sits downstream of a language model's output, which makes it
the component least suited to being the thing that says yes.

For a host with no local network path to the phone at all — a cloud-hosted AI
session, say — four opt-in paths exist, off by default and gated behind their
own disclosure in the app: a wider bind for use behind a private mesh; the
phone listening on its own global IPv6 address directly, no NAT and nothing
else in the way; a UPnP port mapping that reaches the phone directly with no
relay and no third party (Wi-Fi only); and a relay that carries the same
sealed-frame protocol without ever being able to decrypt it. See
[docs/guide/remote-access.md](docs/guide/remote-access.md).

## Shape

Two backends behind one interface. The default drives the device straight over
`adb`, so a model can control any phone with USB debugging (or adb-over-Wi-Fi)
enabled — no app to install. When the on-device app is installed, paired, and
reachable, the server upgrades to it for the semantic accessibility tree,
per-package grants, and the notification mirror. `MCPSERVED_MODE` pins the choice
to `adb` or `app`; `auto` uses adb only when no pairing exists, fails closed for
invalid pairing files or an unavailable paired app, and refuses subsequent raw
ADB requests if pairing appears during a session. Restart the server after pairing.

By default the app does not connect out; opt-in relays and Cloudflare tunnels do. It binds a control server on the phone; `adb forward`
bridges a desktop port onto its loopback, and — once armed — it also advertises
itself on the LAN over mDNS (`_mcpserved._tcp`) so the desktop can find it and
dial it directly, no cable and no manual `ip:port`. Either way the sealed-frame
pairing key is the boundary: discovery only reveals an address, and an address is
useless to anything that does not hold the paired secret. `auto` mode prefers a
discovered LAN device, then an `adb forward` tunnel; with an existing pairing it never silently falls back to raw adb.

## Finding each other

The desktop app and the phone find each other over Wi-Fi with no configuration.
The phone registers a `_mcpserved._tcp` DNS-SD service the moment its control
server is armed, carrying its device id and port; the desktop browses for it
(JmDNS) and lists every device on the network. Pick one and it connects straight
to the advertised address. mDNS over Wi-Fi is the discovery path because it is
the one mechanism both a JVM desktop and Android implement reliably and
symmetrically; Bluetooth has no dependable cross-platform desktop story.

Discovery is mutual. The desktop also advertises itself (`_mcpserved-desktop._tcp`),
and the phone app browses for it, so the app's Connect-a-model screen shows the
desktops on the network — the pairing feels two-way rather than one machine
quietly reaching for the other.

**Quick connect (adding a model).** The phone is itself an MCP server, so a model
can be pointed straight at it. The Connect-a-model screen offers a per-client
config for each popular AI host — Claude Desktop, Claude Code, Cursor, VS Code,
Windsurf, Cline — tailored to how that host speaks MCP (a native `url` + bearer
header where it can, the `mcp-remote` shim where it cannot). Copy one, paste it
in, done. The desktop's AI Hosts screen does the same one-click from the other
end.

## Control layers

Backends are not tiers. Root is not uniformly better — `su -c input tap` spawns a
process per gesture and lands ~200 ms behind `dispatchGesture`, while root is the
only path to a screenshot that skips the MediaProjection dialog. The resolver
dispatches per operation.

| Operation | Preferred | Fallback |
| --- | --- | --- |
| `ui_tree`, `scroll` | Accessibility | — |
| Gestures, text, keys | Accessibility | root, Shizuku |
| `screenshot` | root `screencap` | MediaProjection |
| `launch`, `shell` | root | Shizuku |

The pure-adb backend covers the same operations with `input`, `uiautomator dump`,
and `screencap`. It has no notification mirror or clipboard access — those need
the app — and it says so rather than faking them.

## Authorization

The on-device app authorizes per package, per scope, revocable, expiring by
default.

| Scope | Permits |
| --- | --- |
| `OBSERVE` | read the screen and notifications |
| `INTERACT` | tap, swipe, scroll, press keys |
| `TYPE` | enter text, set the clipboard |
| `LAUNCH` | bring the app to the foreground |
| `SHELL` | run shell commands while the app is open |

There is no denylist of sensitive applications. A denylist enumerates badness and
is wrong the moment something is installed or rebranded. An empty grant table
renders the whole service inert, which is the correct resting state.

Every mutating operation is bracketed: read the foreground package, check the
grant, act, read the foreground package again. The second read exists because a
window can change between check and act.

The pure-adb backend has **no** per-package grant model — `adb` holds shell-level
authority over the whole device, which is exactly what enabling USB debugging
conferred. That is disclosed in the capability report and the session notice
rather than dressed up as something narrower. When per-app authority matters, use
the paired app.

## Setup

**Install the desktop app.** Grab the installer for your OS from the releases
page — `.msi` (Windows), `.dmg` (macOS), `.deb`/`.rpm` (Linux) — or build it:

~~~bash
./gradlew :desktop:packageDistributionForCurrentOS
# installers land in desktop/build/compose/binaries/main/
~~~

Launch it with no arguments and it opens a window with six screens:

- **Set up** — serve this computer to authenticated clients, with explicit local
  grants (file listing, shell) that expire an hour after start.
- **Devices** — every phone on the Wi-Fi network, discovered automatically, plus
  a Test-connection button that reports the device's capabilities.
- **Pair** — shows a one-time QR; scan it from the phone's Desktop bridge screen
  and pairing finishes on the scan. One-time, keys exchanged out of band.
- **AI Hosts** — one click wires this server into Claude Desktop, Claude Code,
  Cursor, VS Code, VS Code Insiders, Windsurf, or Cline. "Connect all popular
  AIs" does the lot. No config-file editing.
- **AVD Host** — start an emulator stack (one or two AVDs) with optional APK/AAB
  slots, for comparing builds.
- **Log** — a running trace of what happened.

It wears the same dark plum-and-amber skin and the same launcher icon as the
phone app, so the two read as one product.

**Always-on (optional).** The Devices screen can install a small background
service — a systemd user unit on Linux, a LaunchAgent on macOS, the current-user
Run key on Windows — that keeps looking for the phone even when the window is
closed. It browses mDNS continuously and caches the device's address, so the
moment an AI host launches the stdio server the connection is already warm
instead of paying a discovery sweep. `mcpserved service install` does the same
from a terminal; `mcpserved service` runs the daemon in the foreground.

**Connect an AI (one click).** The AI Hosts screen registers this app in the
chosen host's MCP config, pointed at the installed executable in `stdio` mode.
The same thing from a terminal:

~~~bash
mcpserved install --all      # or: mcpserved install cursor claude-code
~~~

**Quick connect (adb).** No app needed: enable USB debugging on the phone and
attach it, or pair over Wi-Fi with `adb connect <ip>:5555`. With no pairing on
file, `auto` mode drives the device straight over `adb`. `MCPSERVED_ADB_SERIAL`
selects a device when more than one is attached (a USB serial, or an `ip:port`);
`MCPSERVED_ADB` points at a non-PATH adb binary.

**Paired app (upgrade).** Install the app, enable the accessibility service, arm
it, and grant packages, then pair from the desktop's Pair screen (or
`mcpserved pair`). With a pairing on file the server uses the app automatically —
it finds the phone on the LAN over mDNS, or sets up the `adb forward` tunnel
itself, whichever answers first.

The headless server is the same binary: `mcpserved stdio` is what an AI host
spawns. `MCPSERVED_MODE` pins the backend to `adb` or `app`; the default `auto`
uses adb only before pairing and fails closed if a paired app is unreachable.

## Known constraints

- **The screen stays on during an app session.** Accessibility events stop and
  the node tree empties once the device locks, so a session on a dark screen
  fails every action while appearing merely unlucky. Keep the TTL short.
- **Shizuku dies on reboot.** Without root, every restart costs a manual re-pair.
- **`adb input text` is ASCII-ish.** Spaces are handled; newlines and most
  non-ASCII are not. The app's text backend handles the rest.
- **adb has no clipboard or notification list.** Those operations need the app.
- **Play still requires disclosure.** Removing the relay removes the remote-
  control profile that gets accessibility apps pulled, but the AccessibilityService
  use must still be declared honestly (Permissions Declaration + a prominent
  in-app disclosure). The desktop adb server is not a Play app and has no such
  exposure.
- **iOS is impossible.** No third-party iOS application can automate another.

## Not yet done

- `MediaProjection` capture (`backend/MediaProjectionBackend.kt`) implements a
  one-shot screenshot but requires the user's screen-capture consent and has had
  little real-device exercise.
- Launcher icon is the template's.
- Test coverage is thin — the sealed-frame session logic and the relay's room
  pairing have unit tests; most of the rest does not yet.

## Layout

~~~
app/                 Android application — service, backends, grants, crypto, loopback server, UI
desktop/             Compose desktop app — GUI (pairing, discovery, one-click hosts, AVD host) and
                     the stdio MCP server, packaged as native installers for Windows/macOS/Linux
mcp/                 Node reference server — the original TypeScript stdio implementation the
                     Kotlin desktop side was ported from; kept as an executable spec. Also the
                     duplex broker, and the bundle the plugin falls back to.
relay/               Opt-in relay server — a blind byte-pipe pairing one device connection
                     with one host connection, for a host with no local network path to
                     the phone at all. Separately deployed; see relay/README.md.
.claude-plugin/      Claude Code plugin and marketplace manifests (.cursor-plugin/ mirrors them)
.mcp.json, plugin/   The plugin's server entry and its launcher (installed app -> Node -> download)
.agents/skills/      The android-avd-mcpserved skill bundle
scripts/             Skill installers (install-skill.sh / .ps1) and AVD helpers
docs/                The guide (docs/guide), the site, privacy policy and Play listing copy
~~~

The desktop side lives in `desktop/` as a Compose for Desktop module. It shares
the sealed-frame wire format (X25519 / HKDF-SHA256 / ChaCha20-Poly1305) with the
Android app byte for byte, so the Kotlin `crypto/` package and the device's
`crypto/` package must stay in lockstep. Installers are built with jpackage,
which can only target its host OS, so each platform's installer must be built on
that platform. [Central desktop packaging](https://github.com/HereLiesAz/workflows/blob/main/.github/workflows/desktop-package.yml) builds all four native formats and checks the packaged MCP stdio handshake before uploading installers. For a local check, run `./gradlew :desktop:smokeDesktopPackages` after packaging (using the same `-PdesktopPackageVersion` if set). Desktop release assets carry the full `MAJOR.MINOR.PATCH.BUILD` product version from `version.properties`; MSI uses `MAJOR.MINOR.BUILD`, macOS uses `MAJOR.MINOR.PATCH` as the Finder-visible version and a separate positive bundle build version (jpackage's temporary nonzero input is replaced in the app bundle before the DMG is created), and Linux retains all four components. Previously published 1.x packages were mislabeled; uninstall that obsolete package before installing a corrected 0.x package if the OS rejects a downgrade. Python 3 and native extraction utilities are required for this check, not for ordinary local packaging. The check extracts the payload without installing a service or contacting a phone.

## Agent-neutral duplex MCP

An independent, opt-in `mcpserved-duplex` process lets any two MCP clients communicate simultaneously through authenticated, bounded inboxes and live SSE notifications. It neither controls a phone nor grants either agent tool authority. Aive has a matching peer and governed session adapter. See [the duplex guide](docs/guide/duplex-agent-mcp.md).

## Android updates

The Status screen includes **Check for updates**, using AzNavRail 12.5. It is manual-only to preserve the default no-outbound-network contract; Play and GitHub flavors query their own official distribution, without sending control data.
