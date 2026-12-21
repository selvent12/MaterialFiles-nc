# Taking changes from Obtainium

`app/src/main/java/me/zhanghai/android/files/nc/githubsync/engine/` is a Kotlin port of the GitHub source of [Obtainium](https://github.com/ImranR98/Obtainium) (Dart, GPL-3.0). `UPSTREAM_STATE.json` says which version it follows, and where it differs on purpose.

## What corresponds to what

| Obtainium | Here |
|---|---|
| `lib/app_sources/github.dart`: `sourceSpecificStandardizeURL()`, `convertStandardUrlToAPIUrl()` | `engine/GitHubUrlNormalizer.kt` |
| `github.dart`: `getRequestHeaders()` | `engine/GitHubAuthHeaders.kt` |
| `github.dart`: `getLatestAPKDetails()`, `fetchReleaseDetailsWithTagFallback()`, `_fetchReleaseDetails()`, `_selectGitHubTargetRelease()`, `_sourceRequestWithAuthFallback()`, `rateLimitErrorCheck()`, `githubErrorCheck()` | `engine/GitHubReleaseSource.kt` |
| `github.dart`: `additionalSourceAppSpecificSettingFormItems` | `engine/GitHubSourceOptions.kt` |
| `github.dart`: `_sortGitHubReleases()`, `_positionLatestRelease()`, `_getReleaseDateFromRelease()` | `engine/ReleaseSorter.kt` |
| `lib/services/version_service.dart`: `_generateStandardVersionPatterns()`, `findStandardFormatsForVersion()`; `lib/utils/string_compare.dart` | `engine/VersionComparator.kt` |
| `lib/services/apk_filter_service.dart`: `filterApks()`, `filterApksByArch()`, `preferredApkIndexForArchFilter()`; `lib/utils/string_utils.dart`: `passesRegExFilter()` | `engine/AssetFilter.kt` |
| `lib/providers/apps_provider.dart`: check and download | `sync/GitHubSyncManager.kt` (same role, own code) |

Each ported function has a comment `Upstream Obtainium parity: <file> -> <function>()`.

## Steps

1. Get the changes since the last time, only in the files that matter:
   ```
   git clone --filter=blob:none https://github.com/ImranR98/Obtainium.git obtainium
   cd obtainium
   git diff <syncedCommitSha>..<new tag> -- <trackedUpstreamFiles>
   ```
   Both come from `UPSTREAM_STATE.json`. If a file is gone, find where its functions went (`git log --follow`, `git grep`) and update `trackedUpstreamFiles` and the table above.
2. Port what applies, with the prompt below or by hand.
3. Run `./gradlew testDebugUnitTest assembleDebug`.
4. Update `syncedCommitSha`, `syncedTag` and `syncedDate` in `UPSTREAM_STATE.json` **and** in `engine/ObtainiumUpstream.kt` (shown in the settings screen). A test fails if they differ.

## Prompt for Claude Code

> Read `docs/obtainium-sync/UPSTREAM_STATE.json` and `docs/obtainium-sync/SYNC_PLAYBOOK.md`. Clone Obtainium outside this repository and show the diff of `trackedUpstreamFiles` between `syncedCommitSha` and the newest release tag. For each change, say whether it concerns GitHub releases, and port those that do, only in `nc/githubsync/engine/`. Keep every item of `intentionalDivergences`; if a change conflicts with one, stop and ask me. Do not touch `GitHubHostPolicy`: NC may connect only to GitHub. Add a test to `EngineTest` for each behaviour that changes. Run `./gradlew testDebugUnitTest assembleDebug`. At the end, update the version in `UPSTREAM_STATE.json` and `ObtainiumUpstream.kt`, and list what you ported and what you left out, with the reason.
