#!/usr/bin/env bash
set -euo pipefail

export PATH="$HOME/.local/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

chmod +x "$REPO_ROOT/.githooks/pre-commit"
git config core.hooksPath .githooks

if [ -d "$REPO_ROOT/.git/hooks" ]; then
  cp "$REPO_ROOT/.githooks/pre-commit" "$REPO_ROOT/.git/hooks/pre-commit"
  chmod +x "$REPO_ROOT/.git/hooks/pre-commit"
fi

if command -v gitleaks >/dev/null 2>&1; then
  echo "[OK] pre-commit hook installed (gitleaks $(gitleaks version))."
else
  echo "[WARN] pre-commit hook installed, but 'gitleaks' is not yet on PATH." >&2
  exit 1
fi
