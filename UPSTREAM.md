# Keeping up with upstream (Material Files)

This fork must keep taking fixes from the original project, `zhanghai/MaterialFiles`.

## Remotes and branches

| Name | What it is |
|---|---|
| `upstream` (remote) | `https://github.com/zhanghai/MaterialFiles.git`. Fetch only; its push URL is set to `DISABLED-never-push-to-upstream`. |
| `origin` (remote) | Your own private fork. **Not set yet**: add it with `git remote add origin <url>` when the repository exists. |
| `upstream-main` | Untouched copy of `upstream/master`. Never commit on it. |
| `xplore` | Our work. All commits go here. |

## Taking a new upstream version, step by step

1. `git fetch upstream --tags`
2. `git switch upstream-main` and then `git merge --ff-only upstream/master`. This only moves the copy forward and never creates a commit.
3. `git switch xplore`
4. Merge from upstream:
   - `git merge --no-ff <tag>` for a new release, e.g. `git merge --no-ff v1.7.6`;
   - `git merge --no-ff upstream/master` for fixes that are not released yet.

   Always use merge, never rebase.
5. Resolve the conflicts using the rules below, then `git commit`. Name the upstream tag or commit in the message.
6. Build: `./gradlew assembleRelease`. See "Signing" below; the environment variables are listed there.
7. Run `tools/audit-telemetry.sh --deps`. It must print "nothing found".
8. Run the acceptance tests of every finished stage in `BRIEF-file-manager-xplore.md` and install the APK over the old one.

### Usual conflicts and how to resolve them

- **Firebase / NONFREE** (`//#ifdef NONFREE` blocks, `nonfree/*`, Firebase in Gradle or the manifest): always keep it out.
  - Delete the upstream file (`git rm`).
  - Keep `initializeFirebase()` as an empty function.
  - Keep the manifest entry that *removes* `FirebaseInitProvider` (`tools:node="remove"`).
- **FTP / SFTP / WebDAV / FTP server** (files we deleted, see below): upstream changes to these files give "modify/delete" conflicts.
  - Keep them deleted (`git rm <file>`).
  - Keep their registrations out of the shared files: `FileSystemProviders`, `AppInitializers`, `AddStorageDialogFragment`, the manifest and `NavigationItems`.
- **Dependency versions** in `build.gradle`: take upstream's version, unless the dependency is one we removed.
- **Anything else**: take upstream's code and re-apply our small change on top.

## Upstream files we changed (and why)

Our own files live in new files or packages and do not conflict. The upstream files below are touched; keep this list current.

| File | Change | Why |
|---|---|---|
| `app/build.gradle` | `applicationId …files.smb`, `versionName …-smb`; Firebase plugin and deps, `dav4jvm`, `sshj`, `commons-net`, `ftpserver`, `mina` removed | own app id (installs next to the original); no telemetry; only SMB |
| `app/src/main/AndroidManifest.xml` | label "Files SMB"; backup off; FTP/SFTP/WebDAV/FTP-server activities, services, receiver removed; `POST_NOTIFICATIONS`, `QUERY_ALL_PACKAGES`, `INSTALL_SHORTCUT` removed; Crashlytics meta-data removed | as above, fewer permissions |
| `app/.../app/AppInitializers.kt` | `initializeFirebase()` empty; FTP/SFTP/WebDAV authenticators and FTP-server notification channel removed | no telemetry; only SMB |
| `app/.../app/AppUpgraders.kt` | SFTP path migration removed | SFTP class no longer exists |
| `app/.../about/AboutFragment.kt` | privacy-policy link (NONFREE block) removed | Play-store build only |
| `app/.../coil/PathAttributesFetcher.kt`, `filelist/FileItemExtensions.kt`, `util/MediaMetadataRetrieverPathExtensions.kt` | `isFtpPath` checks removed | FTP class no longer exists |
| `app/.../filelist/FileListFragment.kt` | `ensureNotificationPermission()` does nothing | no notification permission prompt |
| `app/.../navigation/NavigationItems.kt` | FTP-server menu entry removed | FTP server removed |
| `app/.../provider/FileSystemProviders.kt` | FTP/SFTP/WebDAV providers not installed | only SMB |
| `app/.../provider/common/FutureExtensions.kt` | `Promise.asFuture()` (sshj) removed | sshj removed |
| `app/.../provider/smb/client/Client.kt` | refuses SMB servers outside the local network (private, link-local, loopback, IPv6 ULA) | local network only |
| `app/.../storage/AddStorageDialogFragment.kt` | FTP/SFTP/WebDAV entries removed | only SMB |
| Deleted | `provider/ftp/*`, `provider/sftp/*`, `provider/webdav/*`, `ftpserver/*`, `storage/Edit{Ftp,Sftp,WebDav}Server*`, `storage/{Ftp,Sftp,WebDav}Server*`, `nonfree/*`, `at/bitfire/dav4jvm/*`, `net/schmizz/sshj/*` | only SMB, no telemetry |

Note: `BRIEF-file-manager-xplore.md` says to keep FTP, SFTP and WebDAV. The earlier "Files SMB" work had already removed them, and that state was kept when this fork was set up. To bring them back, take those files from `upstream-main` and undo the matching lines in the table.

## Signing (always the same key)

The release APK must always be signed with the same key, so that an update installs over the old version and keeps the settings.

- `signing.properties` in the project root is ignored by git; never commit it. It holds:
  ```
  storeFile=C:/path/to/your.keystore
  storePassword=…
  keyAlias=…
  keyPassword=…
  ```
  Instead of the file, the environment variables `STORE_FILE`, `STORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` can be set.
- To create a new key (only if there is none; a different key means the app must be uninstalled first):
  ```
  keytool -genkeypair -v -keystore my-release.keystore -alias files -keyalg RSA -keysize 4096 -validity 10000
  ```
  Keep the keystore and its passwords outside the repository, and back them up.
- Build with
  ```
  JAVA_HOME=<jdk 17+> ANDROID_HOME=<android sdk> ./gradlew assembleRelease
  ```
  The output is `app/build/outputs/apk/release/app-release.apk`.
