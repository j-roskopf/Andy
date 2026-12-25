#!/usr/bin/env bash
set -euo pipefail

# Ensure Homebrew, Cargo/Rust, local JDK, and Android SDK paths are available on
# self-hosted macOS runners, especially when running under launchd (LaunchAgent)
# with a minimal default PATH.

prepend_path() {
  local dir="$1"
  if [[ -d "${dir}" ]]; then
    if [[ -n "${GITHUB_PATH:-}" ]]; then
      echo "${dir}" >> "${GITHUB_PATH}"
    fi
    case ":${PATH}:" in
      *":${dir}:"*) ;;
      *) export PATH="${dir}:${PATH}" ;;
    esac
  fi
}

is_matching_jdk() {
  local candidate="$1"
  local expected_major="$2"
  [[ -n "${candidate}" && -x "${candidate}/bin/java" ]] || return 1
  local version_out
  version_out="$("${candidate}/bin/java" -version 2>&1 || true)"
  grep -Eq "version \"${expected_major}(\.|\"|-)" <<< "${version_out}"
}

resolve_local_jdk() {
  local major="$1"
  local candidate=""

  if is_matching_jdk "${JAVA_HOME:-}" "${major}"; then
    printf '%s\n' "${JAVA_HOME}"
    return 0
  fi

  if is_matching_jdk "${HOME}/.sdkman/candidates/java/current" "${major}"; then
    printf '%s\n' "${HOME}/.sdkman/candidates/java/current"
    return 0
  fi

  if [[ -d "${HOME}/.sdkman/candidates/java" ]]; then
    while IFS= read -r candidate; do
      if is_matching_jdk "${candidate}" "${major}"; then
        printf '%s\n' "${candidate}"
        return 0
      fi
    done < <(find "${HOME}/.sdkman/candidates/java" -mindepth 1 -maxdepth 1 \( -type d -o -type l \) -name "${major}*" 2>/dev/null | sort -r)
  fi

  if [[ -x "/usr/libexec/java_home" ]]; then
    candidate="$(/usr/libexec/java_home -v "${major}" 2>/dev/null || true)"
    if is_matching_jdk "${candidate}" "${major}"; then
      printf '%s\n' "${candidate}"
      return 0
    fi
  fi

  for candidate in \
    "/opt/homebrew/opt/openjdk@${major}/libexec/openjdk.jdk/Contents/Home" \
    "/usr/local/opt/openjdk@${major}/libexec/openjdk.jdk/Contents/Home"; do
    if is_matching_jdk "${candidate}" "${major}"; then
      printf '%s\n' "${candidate}"
      return 0
    fi
  done

  return 1
}

# Order from lowest to highest precedence: each line prepends to PATH (and GITHUB_PATH),
# so ~/.cargo/bin and /opt/homebrew/bin end up ahead of /usr/local/bin and system paths.
prepend_path "/usr/local/bin"
prepend_path "/opt/homebrew/sbin"
prepend_path "/opt/homebrew/bin"
prepend_path "${HOME}/.cargo/bin"

if [[ "${RUNNER_ENVIRONMENT:-}" == "self-hosted" && -n "${JAVA_VERSION:-}" ]]; then
  if resolved_java_home="$(resolve_local_jdk "${JAVA_VERSION}")"; then
    if [[ -n "${GITHUB_ENV:-}" ]]; then
      echo "JAVA_HOME=${resolved_java_home}" >> "${GITHUB_ENV}"
    fi
    export JAVA_HOME="${resolved_java_home}"
    prepend_path "${resolved_java_home}/bin"
    echo "Configured JAVA_HOME=${resolved_java_home}"
    "${resolved_java_home}/bin/java" -version
  else
    echo "::error::Could not find a local JDK ${JAVA_VERSION} installation on this self-hosted macOS runner. Install JDK ${JAVA_VERSION} via SDKMAN (~/.sdkman/candidates/java), Homebrew (openjdk@${JAVA_VERSION}), or /Library/Java/JavaVirtualMachines."
    exit 1
  fi
fi

if [[ "${RUNNER_ENVIRONMENT:-}" == "self-hosted" ]]; then
  cargo_target_root="${HOME}/.cache/andy-cargo-target"
  mkdir -p "${cargo_target_root}"
  if [[ -n "${GITHUB_ENV:-}" ]]; then
    echo "ANDY_CARGO_TARGET_ROOT=${cargo_target_root}" >> "${GITHUB_ENV}"
  fi
  export ANDY_CARGO_TARGET_ROOT="${cargo_target_root}"
  echo "Configured ANDY_CARGO_TARGET_ROOT=${cargo_target_root}"
fi

if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" ]]; then
  if [[ -d "${HOME}/Library/Android/sdk" ]]; then
    if [[ -n "${GITHUB_ENV:-}" ]]; then
      {
        echo "ANDROID_HOME=${HOME}/Library/Android/sdk"
        echo "ANDROID_SDK_ROOT=${HOME}/Library/Android/sdk"
      } >> "${GITHUB_ENV}"
    fi
    echo "Configured ANDROID_HOME=${HOME}/Library/Android/sdk"
  fi
fi
