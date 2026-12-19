# Plugin

MCPserved ships as a Claude Code plugin. The repository is its own marketplace.

~~~
/plugin marketplace add HereLiesAz/MCPserved
/plugin install mcpserved@mcpserved
~~~

The plugin registers one MCP server, `mcpserved`, and the `android-avd-mcpserved`
skill. A `.cursor-plugin/` manifest mirrors it for Cursor; that manifest is
unverified against Cursor's current format.

## How the server starts

`.mcp.json` runs `plugin/launch.mjs` with Node. The launcher tries three
sources, in order, and logs which it chose to stderr (stdout belongs to MCP).

| Order | Source | Needs |
| --- | --- | --- |
| A | The installed desktop app, run as `<app> stdio`. Found via `MCPSERVED_BIN`, `PATH`, or the default install directory for the OS. | The desktop app installed. |
| B | The bundled `mcp/` Node server, installed and built on first run. | Node 20+, npm. |
| C | `mcpserved-mcp.tgz` from the `mcp-latest` GitHub release, installed with `npm install --omit=dev`. | Node 20+, npm, network. |

C refuses to run a download unless its SHA-256 matches the published
`mcpserved-mcp.tgz.sha256`. `MCPSERVED_REPO` points C at a fork.

Set `MCPSERVED_BIN` if the desktop app is installed somewhere unusual. The
backend variables (`MCPSERVED_MODE`, `MCPSERVED_ADB_SERIAL`, and the rest, see
[desktop-server](desktop-server.md)) pass through to whichever source runs.

The same `.mcp.json` also works as a project-scoped config: with
`CLAUDE_PLUGIN_ROOT` unset, the path falls back to `.`, the repository root.

## Releasing the bundles

| Workflow | Tag | Publishes |
| --- | --- | --- |
| `mcp-bundle-release.yml` | `mcp-v*` | `mcpserved-mcp.tgz` and `.sha256` to the tag's release and to `mcp-latest`. |
| `skill-bundle-release.yml` | `skill-v*` | `android-avd-mcpserved.zip` and `.sha256` to the tag's release and to `skill-latest`. |

Both run on GitHub-hosted runners and work unchanged in forks. A tag on a commit
whose message contains `[skip ci]` does not trigger them; run the workflow by
hand and give it the tag.
