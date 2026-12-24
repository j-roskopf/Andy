#!/usr/bin/env bash
set -euo pipefail

# Install only missing Homebrew formulae so self-hosted macOS runners avoid
# redundant `brew install` / auto-update overhead when deps are already present.

if (( $# == 0 )); then
  exit 0
fi

if ! command -v brew >/dev/null 2>&1; then
  echo "::error::Homebrew is required on macOS runners (missing from PATH: ${PATH})."
  exit 1
fi

missing=()
for pkg in "$@"; do
  if ! brew list --versions "${pkg}" >/dev/null 2>&1; then
    missing+=("${pkg}")
  fi
done

if (( ${#missing[@]} == 0 )); then
  echo "Homebrew dependencies already installed: $*"
  exit 0
fi

echo "Installing missing Homebrew dependencies: ${missing[*]}"
HOMEBREW_NO_AUTO_UPDATE=1 HOMEBREW_NO_INSTALL_CLEANUP=1 brew install "${missing[@]}"
