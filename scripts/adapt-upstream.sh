#!/usr/bin/env bash
set -euo pipefail

fail() {
  echo "::error::$1"
  exit 1
}

# This script runs after the upstream merge and after the AI adaptation commit.
# Find the merge commit in HEAD's ancestry instead of assuming HEAD itself is
# the merge commit. This keeps the upstream comparison valid when adaptation
# creates one or more ordinary commits on top of the merge.

[[ "$(git rev-parse --is-inside-work-tree)" == "true" ]] || fail "Not inside a Git worktree."

merge_commit="$(git rev-list --merges -n 1 HEAD)"
[[ -n "$merge_commit" ]] || fail "No upstream merge commit found in HEAD history."
[[ "$(git rev-list --parents -n 1 "$merge_commit" | awk '{print NF}')" -ge 3 ]] || fail "The detected upstream merge commit does not have two parents."

base="$(git rev-parse "$merge_commit^1")"
upstream="$(git rev-parse "$merge_commit^2")"
report="upstream-adaptation-report.md"
changed="$(git diff --name-only "$base" "$upstream" | sort -u)"

mkdir -p "$(dirname "$report")"
{
  echo "# Streamio upstream adaptation report"
  echo
  echo "- Upstream merge commit: `$merge_commit`"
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

# Upstream commits can contain pre-existing whitespace warnings. Validate only
# the Copilot adaptation delta, not the upstream merge itself; otherwise
# harmless upstream trailing whitespace blocks every scheduled sync.
git diff --check "$merge_commit" HEAD || fail "AI adaptation whitespace/conflict-marker validation failed."

# Also scan the merged source tree for actual conflict markers.
if git grep -n -E '^(<<<<<<< |=======|>>>>>>> )' HEAD -- app/src/main/java app/src/main/res app/src/test; then
  fail "Conflict markers found in merged source files."
fi
bash scripts/verify-streamio-features.sh
