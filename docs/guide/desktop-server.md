# Desktop MCP server

The `mcp/` package is a Node/TypeScript MCP server that speaks over **stdio** and
drives **one device per process**. Multiple devices would mean routing every call
by a target argument the model has to get right, and getting it wrong means acting
on the wrong phone — a failure with no recovery. Running a second server entry is
cheaper than a mistake of that shape.

- Package name: `mcpserved`, version `0.2.0`.
- Binary: `mcpserved` → `dist/index.js`.
- Requires Node `>= 20`.
- Dependencies: `@modelcontextprotocol/sdk`, `qrcode-terminal`.

## Serve the desktop computer over HTTPS

Phone pairing is optional. The local computer's server setup is available even when no phone is paired or reachable.

Open **Set up → This computer** in the desktop app, enter a PKCS#12 keystore and its password,
and select **Start HTTPS server**. The screen shows the endpoint and bearer token.
Select **Stop** or close the app to close the listener.

For a terminal session, run `mcpserved host` as the signed-in user. It starts a separate
Streamable HTTP server for the computer running the app. It offers shell commands, directory listing, and bounded UTF-8 file reads with the
process's existing OS permissions.
An access denial is returned to the client. Startup requires verification that
the listener is running unelevated. On Windows it requires medium integrity,
on Linux it checks the process user IDs and privilege capabilities, and on
macOS it checks the real and effective user IDs. If the privilege check fails,
the listener refuses to start.

A bearer token authenticates clients but does not grant operations. Select local
permissions in Set up before starting the listener. Grants are initially absent
and expire one hour after startup. Clients must call `session_begin` (30–1800 seconds,
default 300) before tool use. Only successful actions renew the session. End session
interrupts the admitted action; Revoke all clears grants and stops the listener.
Log shows bounded in-memory operation names and outcomes, never arguments or output.
The log is retained until the next local start. All authenticated clients of one
listener share its session; this is not per-client isolation. Shell permission is
account-wide, not an application sandbox; completed OS effects and detached
processes cannot be undone. The
shell uses Windows PowerShell on Windows and /bin/sh on macOS and Linux.
Commands have no interactive terminal or standard input. Native approval
dialogs can appear in the desktop session when the OS supports them. Existing
OS policy determines whether an operation prompts, is already authorized, or
fails. The shell combines stdout and stderr and reports its exit status,
timeout, and whether output was truncated.

Set these environment variables before launching:

| Variable | Purpose |
| --- | --- |
| `MCPSERVED_HOST_KEYSTORE` | Path to a PKCS#12 keystore containing the server private key and certificate chain. |
| `MCPSERVED_HOST_KEYSTORE_PASSWORD` | Keystore and private-key password. |
| `MCPSERVED_HOST_TOKEN` | Bearer credential. Generate 32 random bytes with a cryptographic random source and encode as 64 hex characters. |
| `MCPSERVED_HOST_BIND` | Defaults to `127.0.0.1`. Set a specific private interface address to allow LAN clients. |
| `MCPSERVED_HOST_PORT` | Defaults to `8792`. |
| `MCPSERVED_HOST_SCOPES` | Explicit comma-separated `OBSERVE` and/or `SHELL`; absent means no operations. Grants expire one hour after each listener startup. Stored when explicitly installing the host service, so configured grants are re-created on its restart. |

Connect the MCP client to `https://<certificate-hostname>:8792/mcp` and
configure its `Authorization: Bearer <token>` header. Use a certificate whose
subject alternative name matches the client URL and whose issuer the client
trusts. Rotate the shared credential by restarting the launcher with a new
token. Stop the foreground process to close the listener.

To keep it running independently of the window, set the same environment
variables and run `mcpserved host service install` from the signed-in account.
This registers a systemd user unit on Linux, a LaunchAgent on macOS, or a
limited interactive scheduled task on Windows. It starts now and at sign-in.
Use `mcpserved host service status` to check its native status and
`mcpserved host service uninstall` to stop it and remove the registration
and stored credentials. Re-run install with updated settings to rotate the
token. Windows protects stored settings with DPAPI. Linux and macOS store
them in a mode-0600 file.

### Ubuntu desktop indicator

The Ubuntu package uses the MCPServed icon in the app launcher and dock.
When the Ubuntu AppIndicator extension is active, the top-bar icon offers
**Open MCPServed** and **Quit**. Closing the window hides it while the
indicator is available. Choose **Quit** to stop the app.

### Connect a private ChatGPT plugin

Choose **Set up → This computer → Connect to ChatGPT**. Native installers include a pinned,
verified cloudflared executable; no separate installation is required.
MCPServed creates a temporary loopback certificate and copies the live connector
URL before opening ChatGPT. Add it as a custom MCP server with OAuth and approve
on MCPServed’s consent screen using the token shown in the desktop app.

For terminal setup, configure the same host settings and run
`mcpserved host tunnel`. Use a loopback bind and a certificate valid for that
bind address. If the certificate issuer is private, set
`MCPSERVED_HOST_TUNNEL_CA` to its PEM certificate bundle. The desktop server
keeps TLS verification enabled on the origin connection.

The command prints the live MCP endpoint and writes
`~/.config/mcpserved/mcpserved-desktop-plugin.zip`. The archive contains the
endpoint and plugin metadata. Enter the host token only on the OAuth consent
page at the advertised origin. Keep the process running while using the plugin.
A new Quick Tunnel has a different address, so its plugin must be updated.
Plugin installation and OAuth consent take place in ChatGPT.

## Install and build

From the repository:

```bash
cd mcp
npm install
npm run build          # tsc → dist/
```

Scripts:

| Script | Does |
| --- | --- |
| `npm run build` | Compiles TypeScript to `dist/`. |
| `npm start` | `node dist/index.js`. |
| `npm run pair` | `node dist/index.js pair` — the pairing flow. |

Subcommands (`node dist/index.js <cmd>`, or `mcpserved <cmd>` when installed):

| Subcommand | Does |
| --- | --- |
| _(none)_ | Runs the MCP server on stdio. |
| `pair` | One-time device pairing for the app backend. |
| `install [hosts…]` | Registers the **desktop bridge** with an MCP host's config. `--all`, `--npx`, `--print`, `--list`. See [connect](connect.md). |
| `connect [hosts…]` | Wires a host **straight to the device's own MCP server**: sets up `adb forward` and writes each host's direct config (native `url`+headers, or the `mcp-remote` shim). `--token`, `--host`, `--serial`, `--no-forward`, `--all`, `--print`, `--list`. See [connect](connect.md). |

Or install globally:

```bash
npm i -g mcpserved
```

## Running

```bash
node dist/index.js         # or: mcpserved  (global install)
```

The process reads MCP requests on stdin and writes responses on stdout. **Nothing
but protocol messages may go to stdout** — anything else corrupts the stream, so
all diagnostics go to stderr. On `SIGINT`/`SIGTERM` it closes the link and exits.

Capabilities are queried **lazily**, on the first `ListTools` or `CallTool`, not
at startup. An MCP host may launch the process long before anything is asked of
it, and waking a phone to answer a question nobody posed wastes battery. If the
device is unreachable when tools are first resolved, the server advertises the
**unprivileged** surface (no `shell`) rather than an empty manifest, so a tool
can still be called and then explain what went wrong.

## Environment variables

| Variable | Default | Effect |
| --- | --- | --- |
| `MCPSERVED_MODE` | `auto` | Backend choice: `auto`, `adb`, or `app` (case-insensitive). See below. |
| `MCPSERVED_ADB_SERIAL` | unset | Selects a device when more than one is attached: a USB serial, or an `ip:port` such as `192.168.1.5:5555` for Wi-Fi. Unset uses adb's own default (fine with exactly one device). |
| `MCPSERVED_ADB` | `adb` | Path to the `adb` binary when it is not on `PATH`. |
| `MCPSERVED_PORT` | `8790` | Loopback port on the desktop that `adb forward` bridges to the device. Must match the device's `LocalServer.DEFAULT_PORT` (8790). Invalid values fall back to the default. Used only by the app backend. |

## The two backends behind one interface

Both backends implement the `Link` interface — a single `send(request, timeoutMs)`
plus `close()`. The tool surface is written entirely against `send`, so the tools
cannot tell them apart, which is the point: the model gets one consistent device
whether or not the app is installed.

| Backend | Source | How it answers |
| --- | --- | --- |
| `AppLink` | `app-link.ts` | Dials the device's loopback control port through an `adb forward` tunnel, sends **sealed** frames (ChaCha20-Poly1305), matches responses to requests by ordering. Single-flight. Derives fresh per-connection keys from a random salt in the opening hello. |
| `AdbLink` | `adb-link.ts` | Shells out to `adb` for every op — `input` for gestures and keys, `uiautomator dump` for the tree, `screencap` for pixels — and shapes each into the same response shape the app returns. Stateless: every call spawns adb afresh. |

`send` never rejects for an ordinary device-level refusal; those come back as
`{ ok: false, error }` so the model can reason about them. It rejects only for a
genuine transport failure the host should surface.

### AdbLink specifics

- Reports caps `TREE`, `GESTURE`, `TEXT_INPUT`, `GLOBAL_KEYS`, `CAPTURE_SILENT`,
  `NOTIFICATIONS`, `SHELL_SHIZUKU` (adb *is* a shell-level backend, so
  `shizuku: true` stands in for that ADB-level authority and the `shell` tool is
  offered), plus `SHELL_ROOT` when `su -c id` reports uid 0. Always `a11y: false`.
- `grants_list` returns an empty list; there is no per-app grant model over adb.
- `clipboard_get` / `clipboard_set` return an error pointing at the paired app.
- `session_begin` best-effort wakes the screen (`input keyevent 224`,
  `wm dismiss-keyguard`); the session id is the constant `"adb"`.
- `screenshot` returns the raw `screencap` PNG at native resolution — `maxPx` is
  not honored, there being no host-side image scaler.

## Backend selection

`chooseLink()` in `index.ts` decides:

```
mode = MCPSERVED_MODE (default "auto")
config = (mode == "adb") ? none : load ~/.config/mcpserved/pairing.json
if config exists but cannot be read or validated: error (except explicit adb)

if mode == "app" and no config:      error "run `npx mcpserved pair` first"
if config exists:
    probe the app (capabilities, 5s timeout)
    if it answers ok:                use AppLink (already connected)
    else:                            error (never expand to adb)
else if mode == "auto":              use AdbLink with pairing-state check on each request
else if mode == "adb":               use AdbLink
```

| `MCPSERVED_MODE` | No pairing | Pairing, app answers | Pairing, app silent |
| --- | --- | --- | --- |
| `auto` (default) | adb | app | **error** |
| `adb` | adb | adb | adb |
| `app` | **error** | app | **error** |

Once a pairing exists, `auto` never silently becomes adb: adb has device-wide
shell authority and would bypass the app's grants, audit log, and disarm switch.
Unrestricted control despite an existing pairing requires explicit
`MCPSERVED_MODE=adb`. An unpaired `auto` session also stops accepting raw adb
requests as soon as it observes a new or unreadable pairing file. Restart after
pairing to select the paired backend. See [security](security.md).

## Pairing flow

Run `npx mcpserved pair` (or `node dist/index.js pair`). See
[quickstart](quickstart.md) for the step-by-step and [security](security.md) for
what the exchange does and does not establish.

- The tool prompts for the device's payload string:
  `mcpserved:2:<deviceId>:<b64url pubkey>`. It rejects anything that is not a v2
  payload or whose key is not 32 bytes.
- It generates its own X25519 keypair, writes the pairing to
  `~/.config/mcpserved/pairing.json` (directory `0700`, file `0600`), and prints
  its own QR/string for the device to scan.
- Only raw keys are stored. The directional frame keys are derived per connection
  from a fresh salt, so there is nothing durable to store for them.
- The stored config is kept under the home directory, not alongside the code, so
  a checkout never contains key material and a stray `git add` cannot publish it.

## Explicit phone connections

The existing **Devices** screen can test automatic discovery, a direct address
(IPv4/IPv6 and control port), or a secure relay URL and room token. Direct and
relay modes require a valid pairing and never fall back to raw adb. Testing is
read-only; **Use connection for AI hosts** explicitly writes the selected
transport to the supported AI host configuration files, including the relay room
credential when applicable. Restart the AI host after updating its configuration.
The local computer server is independent of these phone connection settings.

## Version and release history

Android and the desktop matrix consume a single canonical `MAJOR.MINOR.PATCH.BUILD`
allocation per main source revision. PATCH and BUILD advance together; an explicit
minor change resets PATCH to zero and leaves BUILD advancing. Android versionCode
is BUILD, and Android versionName contains all four fields. Windows MSI encodes
BUILD in its third numeric field; macOS keeps the patch in its short version and
BUILD in its bundle build version. Native platform numeric limits still apply.
Local Gradle builds allocate once per invocation in the root project. The shared
publisher keeps each patch's release and exact source tag, without deleting old
installers or moving a legacy rolling release. Parallel platform jobs can add their
own versioned assets to the same release.

For a real connectivity diagnostic, `mcpserved host tunnel check-live` creates
an ephemeral inert TLS listener and Quick Tunnel, verifies OAuth discovery,
unauthenticated rejection and authenticated ping, then closes the tunnel.
It does not grant access to desktop tools. A failed GUI connection includes
bounded cloudflared startup output instead of only a Java exception.

Quick Tunnel startup verifies the local TLS listener against its supplied PEM before
contacting Cloudflare. It retries with TCP/HTTP2 when automatic transport fails,
backs off on upstream throttling, and reports the last public discovery HTTP status
or network error. No certificate checks or authentication checks are bypassed.

Desktop Quick Tunnel readiness requires both the native helper's registered-edge
notification and the exact public OAuth discovery resource. Public discovery and
installer ping use the same multi-address HTTPS client, with normal certificate
and hostname verification and redirects disabled. A failed registration remains
a failed live test; URL assignment and connectivity prechecks alone are not success.
