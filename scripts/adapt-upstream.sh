#!/usr/bin/env bash
set -euo pipefail

fail() {
  echo "::error::$1"
  exit 1
}

# This script runs after the upstream merge. Git's rerere database is enabled
# before merge by upstream-sync.yml, so previously reviewed conflict resolutions
# can be replayed automatically on later upstream updates.

[[ "$(git rev-parse --is-inside-work-tree)" == "true" ]] || fail "Not inside a Git worktree."
[[ "$(git rev-list --parents -n 1 HEAD | awk '{print NF}')" -ge 3 ]] || fail "Expected an upstream merge commit."

base="$(git rev-parse HEAD^1)"
upstream="$(git rev-parse HEAD^2)"
report="upstream-adaptation-report.md"
changed="$(git diff --name-only "$base" "$upstream" | sort -u)"

mkdir -p "$(dirname "$report")"
{
  echo "# Streamio upstream adaptation report"
  echo
  echo "- Streamio base: `$base`"
  echo "- CloudStream upstream: `$upstream`"
  echo
  echo "## Upstream files changed"
  if [[ -n "$changed" ]]; then
    while IFS= read -r path; do
      [[ -n "$path" ]] && printf '%s\n' "- `$path`"
    done <<< "$changed"
  else
    echo "- No file changes detected."
  fi
  echo
  echo "## Adaptation policy"
  echo "- Streamio-only integration files remain in the merged tree."
  echo "- Previously reviewed merge-conflict resolutions may be replayed by Git rerere."
  echo "- Shared CloudStream/Streamio files are validated by the Streamio feature contract and the full Gradle build."
  echo "- An unknown conflict or failed contract blocks publication; no unverified APK is released."
  echo
  echo "## Result"
  echo "- Feature contract and build must pass before this update can be published."
} > "$report"

echo "Upstream changes affecting shared integration points:"
for path in \
  "app/src/main/java/com/lagradost/cloudstream3/ui/player/FullScreenPlayer.kt" \
  "app/src/main/java/com/lagradost/cloudstream3/utils/downloader/DownloadManager.kt" \
  "app/src/main/java/com/lagradost/cloudstream3/utils/PlaybackSleepTimer.kt" \
  "app/src/main/java/com/example/telegramplayer/TelegramActivity.kt"; do
  if grep -Fxq "$path" <<< "$changed"; then
    echo "::notice::$path changed upstream; enforcing Streamio feature contract and compile/test gates."
  fi
done

git diff --check "$base" HEAD || fail "Whitespace/conflict-marker validation failed."
bash scripts/verify-streamio-features.sh
