#!/usr/bin/env node
// MCPserved plugin launcher. Speaks MCP over stdio, so stdout belongs to the
// server: every diagnostic here goes to stderr.
//
// Resolution order:
//   A. installed desktop app   (MCPSERVED_BIN, PATH, or the platform install dir) -> `<bin> stdio`
//   B. bundled Node server     (<plugin>/mcp, built on first run; needs node>=20 + npm)
//   C. released Node bundle    (GitHub release asset mcpserved-mcp.tgz, fetched on first run)
import { spawn, spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, writeFileSync } from "node:fs";
import { homedir, platform, tmpdir } from "node:os";
import { delimiter, dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const data = process.env.CLAUDE_PLUGIN_DATA || join(tmpdir(), "mcpserved-plugin");
const repo = process.env.MCPSERVED_REPO || "HereLiesAz/MCPserved"; // the public project; override for a fork
const win = platform() === "win32";
const log = (m) => process.stderr.write(`[mcpserved-plugin] ${m}\n`);

const run = (cmd, args, cwd) =>
  spawnSync(cmd, args, { cwd, stdio: ["ignore", process.stderr, process.stderr], shell: win && cmd === "npm" }).status === 0;

function exec(cmd, args, env = process.env) {
  const child = spawn(cmd, args, { stdio: "inherit", env });
  for (const s of ["SIGINT", "SIGTERM"]) process.on(s, () => child.kill(s));
  child.on("exit", (code) => process.exit(code ?? 0));
  child.on("error", (e) => { log(`failed to start ${cmd}: ${e.message}`); process.exit(1); });
}

// A. installed desktop app
function installedBinary() {
  const home = homedir();
  const candidates = [process.env.MCPSERVED_BIN];
  const onPath = (process.env.PATH || "").split(delimiter).map((d) => join(d, win ? "mcpserved.exe" : "mcpserved"));
  candidates.push(...onPath);
  if (win) {
    for (const base of [process.env.LOCALAPPDATA, process.env.ProgramFiles, process.env["ProgramFiles(x86)"]])
      if (base) candidates.push(join(base, "MCPserved", "MCPserved.exe"));
  } else if (platform() === "darwin") {
    candidates.push("/Applications/MCPserved.app/Contents/MacOS/MCPserved", join(home, "Applications/MCPserved.app/Contents/MacOS/MCPserved"));
  } else {
    candidates.push("/opt/mcpserved/bin/MCPserved", "/opt/MCPserved/bin/MCPserved");
  }
  return candidates.find((c) => c && existsSync(c));
}

// B/C. Node server
const nodeOk = () => Number(process.versions.node.split(".")[0]) >= 20;
const npmOk = () => spawnSync("npm", ["--version"], { stdio: "ignore", shell: win }).status === 0;

function ensureBuilt(dir, { build }) {
  const entry = join(dir, "dist", "index.js");
  if (existsSync(entry)) return entry;
  log(`preparing Node server in ${dir} (first run)`);
  if (!run("npm", ["ci", "--no-audit", "--no-fund"], dir) && !run("npm", ["install", "--no-audit", "--no-fund"], dir)) return null;
  if (build && !run("npm", ["run", "build"], dir)) return null;
  return existsSync(entry) ? entry : null;
}

async function releasedBundle() {
  const dir = join(data, "mcp-release");
  const entry = join(dir, "dist", "index.js");
  if (existsSync(entry)) return entry;
  const url = `https://github.com/${repo}/releases/download/mcp-latest/mcpserved-mcp.tgz`;
  log(`downloading ${url}`);
  const res = await fetch(url, { redirect: "follow" });
  if (!res.ok) { log(`download failed: HTTP ${res.status}`); return null; }
  const buf = Buffer.from(await res.arrayBuffer());
  const sumRes = await fetch(`${url}.sha256`, { redirect: "follow" });
  const want = sumRes.ok ? (await sumRes.text()).trim().split(/\s+/)[0].toLowerCase() : "";
  const got = createHash("sha256").update(buf).digest("hex");
  if (!want || want !== got) { log("checksum missing or mismatched; refusing to run the download"); return null; }
  mkdirSync(dir, { recursive: true });
  const tgz = join(dir, "bundle.tgz");
  writeFileSync(tgz, buf);
  if (!run("tar", ["-xzf", tgz, "--strip-components=1", "-C", dir])) return null;
  if (!run("npm", ["install", "--omit=dev", "--no-audit", "--no-fund"], dir)) return null;
  return existsSync(entry) ? entry : null;
}

const bin = installedBinary();
if (bin) { log(`A: ${bin}`); exec(bin, ["stdio"]); }
else {
  const canNode = nodeOk() && npmOk();
  let entry = null;
  if (canNode && existsSync(join(root, "mcp", "package.json"))) { log("B: bundled Node server"); entry = ensureBuilt(join(root, "mcp"), { build: true }); }
  if (!entry && nodeOk()) { log("C: released bundle"); entry = await releasedBundle().catch((e) => (log(String(e)), null)); }
  if (!entry) {
    log("no usable MCPserved: install the desktop app (set MCPSERVED_BIN if it is in a custom location), or install Node >= 20 with npm.");
    process.exit(1);
  }
  exec(process.execPath, [entry]);
}
