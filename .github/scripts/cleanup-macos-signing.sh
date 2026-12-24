#!/usr/bin/env bash
set -euo pipefail

# Restore the user's macOS keychain search list and remove temporary signing artifacts.
# Safe to run with `if: always()` on both self-hosted and GitHub-hosted macOS runners.

keychains_backup="${RUNNER_TEMP:-/tmp}/original-keychains.txt"
if [[ -f "${keychains_backup}" ]]; then
  original_keychains=()
  while IFS= read -r kc; do
    if [[ -n "${kc}" && "${kc}" != "${CI_TEMP_KEYCHAIN_PATH:-}" ]]; then
      original_keychains+=("${kc}")
    fi
  done < "${keychains_backup}"

  if (( ${#original_keychains[@]} > 0 )); then
    security list-keychains -d user -s "${original_keychains[@]}" || true
  fi
  rm -f "${keychains_backup}"
fi

if [[ -n "${CI_TEMP_KEYCHAIN_PATH:-}" ]]; then
  security delete-keychain "${CI_TEMP_KEYCHAIN_PATH}" 2>/dev/null || true
  rm -f "${CI_TEMP_KEYCHAIN_PATH}"
fi

if [[ -n "${CI_TEMP_CERT_PATH:-}" ]]; then
  rm -f "${CI_TEMP_CERT_PATH}"
fi
