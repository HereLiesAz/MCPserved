#!/usr/bin/env bash
set -euo pipefail

SKILL_NAME="android-avd-mcpserved"
SCOPE="global"
TARGET_REPO="$(pwd)"
HOSTS="all"
FROM_GITHUB=0
REPO_SLUG="${MCPSERVED_REPO:-HereLiesAz/MCPserved}"
BRANCH="${MCPSERVED_BRANCH:-main}"

usage() {
  cat <<'EOF'
Usage: install-skill.sh [options]
  --scope global|project   Install into $HOME or --target-repo (default: global)
  --target-repo PATH       Target repo directory when --scope project
  --hosts LIST             Comma-separated: all,agents,claude,cursor,windsurf
  --from-github            Fetch the skill bundle directly from GitHub
  --repo OWNER/REPO        Override repository (default: HereLiesAz/MCPserved)
  --branch NAME            Override git branch (default: main)
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --scope) SCOPE="$2"; shift 2 ;;
    --target-repo) TARGET_REPO="$2"; shift 2 ;;
    --hosts) HOSTS="$2"; shift 2 ;;
    --from-github) FROM_GITHUB=1; shift ;;
    --repo) REPO_SLUG="$2"; shift 2 ;;
    --branch) BRANCH="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown option: $1" >&2; usage; exit 1 ;;
  esac
done

TMP_DIR=""
cleanup() {
  if [[ -n "$TMP_DIR" && -d "$TMP_DIR" ]]; then rm -rf "$TMP_DIR"; fi
}
trap cleanup EXIT

if [[ "$FROM_GITHUB" -eq 1 ]]; then
  command -v curl >/dev/null 2>&1 || { echo "curl is required for --from-github" >&2; exit 1; }
  command -v tar >/dev/null 2>&1 || { echo "tar is required for --from-github" >&2; exit 1; }
  TMP_DIR="$(mktemp -d)"
  TAR_URL="https://github.com/${REPO_SLUG}/archive/refs/heads/${BRANCH}.tar.gz"
  echo "Downloading ${TAR_URL} ..."
  curl -fsSL "$TAR_URL" | tar -xz -C "$TMP_DIR"
  SRC_DIR="$(find "$TMP_DIR" -maxdepth 4 -path "*/.agents/skills/${SKILL_NAME}" -type d | head -n 1 || true)"
else
  SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
  REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
  SRC_DIR="${REPO_ROOT}/.agents/skills/${SKILL_NAME}"
fi

if [[ -z "$SRC_DIR" || ! -f "${SRC_DIR}/SKILL.md" ]]; then
  echo "Skill bundle not found at: ${SRC_DIR:-<empty>}" >&2
  exit 1
fi

if [[ "$SCOPE" == "global" ]]; then
  BASE_DIR="$HOME"
elif [[ "$SCOPE" == "project" ]]; then
  BASE_DIR="$(cd "$TARGET_REPO" && pwd)"
else
  echo "Invalid --scope '${SCOPE}' (expected global or project)." >&2
  exit 1
fi

if [[ "$HOSTS" == "all" ]]; then
  SELECTED=(agents claude cursor windsurf)
else
  IFS=',' read -r -a SELECTED <<< "$HOSTS"
fi

for h in "${SELECTED[@]}"; do
  case "$h" in
    agents)   DEST="${BASE_DIR}/.agents/skills/${SKILL_NAME}" ;;
    claude)   DEST="${BASE_DIR}/.claude/skills/${SKILL_NAME}" ;;
    cursor)   DEST="${BASE_DIR}/.cursor/skills/${SKILL_NAME}" ;;
    windsurf) DEST="${BASE_DIR}/.windsurf/skills/${SKILL_NAME}" ;;
    *) echo "Unknown host '${h}'" >&2; exit 1 ;;
  esac
  rm -rf "$DEST"
  mkdir -p "$(dirname "$DEST")"
  cp -R "$SRC_DIR" "$DEST"
  find "${DEST}/scripts" -name "*.sh" -exec chmod +x {} + 2>/dev/null || true
  echo "Installed [${h}] -> ${DEST}"
done
