# Streamio upstream adaptation report

## Upstream files that affect Streamio custom code

- `app/src/main/java/com/lagradost/cloudstream3/ui/player/FullScreenPlayer.kt`
- `app/src/main/java/com/lagradost/cloudstream3/ui/player/GeneratorPlayer.kt`
- `app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerView.kt`
- `app/src/main/java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt`
- `app/src/main/java/com/lagradost/cloudstream3/utils/downloader/DownloadManager.kt`
- `app/src/main/AndroidManifest.xml`
- `app/src/main/res/layout/player_custom_layout.xml`
- `app/src/main/res/layout/player_custom_layout_tv.xml`
- `app/build.gradle.kts`
- `app/src/main/java/com/lagradost/cloudstream3/utils/InAppUpdater.kt`
- `app/src/main/java/com/lagradost/cloudstream3/ui/settings/GithubReleases.kt`
- `app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsUpdates.kt`

## Files changed

No source adaptation was required. The merge result already preserves and reconciles Streamio's custom implementation with the merged upstream APIs.

## Protected features

- **Telegram integration:** Intact. `TelegramActivity`, Telegram session/state, range data source, media download service, local library, and fullscreen playback entry points remain present. Settings and downloads entry points still launch `TelegramActivity`.
- **Sleep timers:** Intact. Shared `PlaybackSleepTimer` persists wall-clock deadlines in `streamio_sleep_timers` and is used by both the CloudStream fullscreen player and Telegram fullscreen player. Timer deadlines survive activity recreation and process restart.
- **Screen lock:** Intact and gated. `StreamioScreenLocker` checks Android Device Admin activation and only calls `lockNow()` when the user has granted admin access. The Telegram and CloudStream timer finish paths request admin explicitly and pause playback first.
- **Player orientation:** Intact. CloudStream supports sensor/dynamic, portrait/landscape, and manual fixed orientation; the Telegram player exposes manual portrait/landscape rotation.
- **Player controls lock:** Intact in the CloudStream fullscreen player through `isLocked`, `toggleLock()`, and the existing lock control.
- **PiP:** Intact for the CloudStream activity/player and Telegram fullscreen activity, including existing Picture-in-Picture declarations and runtime mode handling.
- **Download range handling:** Intact. The downloader validates ranged HTTP responses, rejects ignored or incomplete ranges, detects EOF before a finite chunk completes, and applies backoff before retries.
- **Telegram range handling:** Intact. Telegram range reads are serialized and bounded, with TDLib download completion and incomplete-range checks.
- **Launcher and app identity:** Intact. `com.s1fen666.streamio` remains the application ID, the prerelease debug in-place package suffix remains present, Streamio signing setup remains in place, and Streamio-brand resources remain referenced.
- **Telegram credentials:** Intact. The build still injects Telegram API ID/hash from CI or local properties into generated build config.
- **Updater:** Intact. Streamio package identity, stable/prerelease version configuration, signing setup, release settings, and updater-compatible package paths remain unchanged.

## Checks and tests

- `git diff --stat HEAD^1 HEAD^2` and `git diff --name-status HEAD^1 HEAD^2`: inspected merge-parent changes.
- Detailed merge-parent diffs for player, downloader, Telegram, sleep timer, manifest, signing, resources, and updater-related files: inspected.
- `./gradlew testPrereleaseDebugUnitTest assemblePrereleaseDebug --stacktrace`: passed. Unit tests and the prerelease debug APK assembly completed successfully.
- Protected implementation searches and direct source reads: passed for Telegram entry points, persisted timers, screen-lock gating, rotation, controls lock, PiP, ranged downloads, and app identity.

## Unresolved risks

No unresolved merge-adaptation blockers were found. Android Device Admin and some PIP behavior remain platform/grant dependent, but the implementation is unchanged and explicitly checks activation/support.
