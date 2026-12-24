# GitHub Actions

## Self-Hosted macOS Runner

All macOS jobs across `.github/workflows/pr-checks.yml`, `.github/workflows/release.yml`, and `.github/workflows/record-screenshot-baselines.yml` (`desktop-test`, `desktop-screenshots`, `assemble`, `andy-cli`, `andyd-runtime`, `macos` release, and `record-screenshot-baselines`) can run on a self-hosted Apple Silicon Mac instead of GitHub-hosted `macos-latest` runners.

Routing is controlled by the repository variable `USE_SELF_HOSTED_MACOS`:

- Set `USE_SELF_HOSTED_MACOS=true` in **Settings -> Secrets and variables -> Actions -> Variables** (or run `gh variable set USE_SELF_HOSTED_MACOS --body true -R j-roskopf/Andy`) to route macOS jobs to `["self-hosted", "macOS", "ARM64"]`.
- Set it to `false` (or delete it) to immediately fall back to GitHub-hosted `macos-latest` runners whenever the Mac is offline.
- Pull requests only route to the self-hosted runner when opened from this repository by `j-roskopf` (`head.repo.full_name == github.repository`, `pull_request.user.login == 'j-roskopf'`, and `github.actor == 'j-roskopf'`); all other PRs (forks, bots, or other contributors) stay on GitHub-hosted runners.

### Mac Prerequisites

- Apple Silicon Mac with Xcode Command Line Tools (`xcrun notarytool` / `stapler` / `codesign`)
- JDK 21 installed locally (via SDKMAN under `~/.sdkman/candidates/java`, Homebrew `openjdk@21`, or `/Library/Java/JavaVirtualMachines`)
- Rust stable toolchain installed via `rustup` (`~/.cargo/bin/cargo` and `~/.cargo/bin/rustc`)
- Homebrew installed at `/opt/homebrew` with:
  - `tmux` (`brew install tmux`)
  - Python 3.12+ (`brew install python`, used by the pinned `mitmproxy` conformance venv in `desktop-test`)

### Runner Setup

1. Create a dedicated runner directory (keep it separate from any other repo's runner directory, e.g. `~/Github/actions-runner-andy`).
2. Register a repository runner in **GitHub -> Settings -> Actions -> Runners -> New self-hosted runner** (macOS ARM64), keeping the default `self-hosted`, `macOS`, `ARM64` labels.
3. Install the runner as a **user LaunchAgent** (not a root LaunchDaemon), disable `SessionCreate` so the agent stays attached to your logged-in Aqua GUI session (required for WindowServer access in `desktopTest`, `data/mirror` Swing/Metal JAWT tests, and `verifyRoborazziDesktop`), and start it:

   ```sh
   ./svc.sh install
   plutil -replace SessionCreate -bool false ~/Library/LaunchAgents/actions.runner.j-roskopf-Andy.*.plist
   ./svc.sh start
   ```

4. Enable the repository variable once the runner shows as **Idle** in GitHub:

   ```sh
   gh variable set USE_SELF_HOSTED_MACOS --body true -R j-roskopf/Andy
   ```

### Hygiene On A Personal Mac

The workflows include safeguards so CI runs do not pollute local development state:

- `.github/scripts/setup-macos-runner-env.sh` prepends `~/.cargo/bin`, `/opt/homebrew/bin`, `/opt/homebrew/sbin`, and `/usr/local/bin` to `GITHUB_PATH`, exports `ANDROID_HOME` when `~/Library/Android/sdk` exists, and on self-hosted runners locates the local JDK 21 installation and exports `JAVA_HOME` + `$JAVA_HOME/bin` so jobs running under `launchd` find local toolchains without modifying shell profiles.
- `.github/scripts/ensure-macos-brew-deps.sh` checks `brew list --versions` first and skips `brew install` / Homebrew auto-update when formulae are already installed.
- `actions/setup-java@v4`, `dtolnay/rust-toolchain@stable`, and `actions/setup-python@v5` are skipped on self-hosted runners so CI reuses the Mac's existing JDK, Rust, and Python toolchains without mutating global `rustup` defaults or failing external tool downloads.
- `gradle/actions/setup-gradle` disables GitHub Actions remote caching on self-hosted runners (`cache-disabled: ${{ runner.environment == 'self-hosted' }}`) and reuses the local `~/.gradle` cache directly.
- Release code signing passes Compose signing flags via `-P` on `./gradlew --no-daemon` instead of mutating `~/.gradle/gradle.properties`, re-unlocks the temporary keychain in the build step's security session (preventing GUI keychain prompts from a warm Gradle daemon), preserves the existing user keychain search list, and deletes temporary keychains/certificates in an `if: always()` cleanup step (`.github/scripts/cleanup-macos-signing.sh`).
- Release notarization prefers App Store Connect API Key secrets (`APP_STORE_CONNECT_API_KEY_ID`, `APP_STORE_CONNECT_ISSUER_ID`, `APP_STORE_CONNECT_API_KEY_P8`) when configured and falls back to `APPLE_ID` / `APPLE_APP_SPECIFIC_PASSWORD` / `APPLE_TEAM_ID`.
