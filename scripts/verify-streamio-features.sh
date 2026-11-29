#!/usr/bin/env bash
set -euo pipefail

fail() {
  echo "::error::$1"
  exit 1
}

require_file() {
  [[ -f "$1" ]] || fail "Missing Streamio-owned file: $1"
}

require_text() {
  local file="$1"
  local pattern="$2"
  local label="$3"
  grep -Fq -- "$pattern" "$file" || fail "Streamio feature check failed: $label (missing '$pattern' in $file)"
  echo "OK: $label"
}

# Telegram integration must remain part of the application.
TELEGRAM="app/src/main/java/com/example/telegramplayer/TelegramActivity.kt"
require_file "$TELEGRAM"
require_text "$TELEGRAM" "class TelegramActivity" "Telegram activity"

# Both players must continue using the shared persistent sleep timer and screen locker.
TIMER="app/src/main/java/com/lagradost/cloudstream3/utils/PlaybackSleepTimer.kt"
LOCKER="app/src/main/java/com/example/telegramplayer/StreamioScreenLocker.kt"
PLAYER="app/src/main/java/com/lagradost/cloudstream3/ui/player/FullScreenPlayer.kt"
require_file "$TIMER"
require_file "$LOCKER"
require_file "$PLAYER"
require_text "$TIMER" "class PlaybackSleepTimer" "Persistent sleep timer"
require_text "$TIMER" "streamio_sleep_timers" "Persisted timer storage"
require_text "$LOCKER" "fun lockNow(context: Context): Boolean" "Device screen-lock integration"
require_text "$PLAYER" "PlaybackSleepTimer(" "CloudStream sleep timer integration"
require_text "$PLAYER" "StreamioScreenLocker.lockNow(act)" "CloudStream screen lock integration"

# Keep the Streamio application identity and the package ID used by installed builds.
GRADLE="app/build.gradle.kts"
require_file "$GRADLE"
require_text "$GRADLE" 'applicationId = "com.s1fen666.streamio"' "Streamio application ID"
require_text "$GRADLE" 'applicationIdSuffix = ".prerelease.debug"' "In-place stable updater package identity"

# Keep the hardened ranged-download implementation; if upstream refactors it,
# this check intentionally stops publication for manual adaptation.
DOWNLOADER="app/src/main/java/com/lagradost/cloudstream3/utils/downloader/DownloadManager.kt"
require_file "$DOWNLOADER"
require_text "$DOWNLOADER" 'request.code' "HTTP range response validation"
require_text "$DOWNLOADER" 'delay(500L * (i + 1))' "Download retry backoff"

echo "All Streamio feature-contract checks passed."
