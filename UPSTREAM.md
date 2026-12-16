# Keeping up with upstream (Material Files)

This fork is called **NC**, a nod to Norton Commander. The brief (`BRIEF-file-manager-xplore.md`) uses the earlier working name "xplore". In the code that name is now `nc`: the branch `nc`, the package `me.zhanghai.android.files.nc.*` and the resources `strings_nc.xml`.

This fork must keep taking fixes from the original project, `zhanghai/MaterialFiles`.

## Remotes and branches

| Name | What it is |
|---|---|
| `upstream` (remote) | `https://github.com/zhanghai/MaterialFiles.git`. Fetch only; its push URL is set to `DISABLED-never-push-to-upstream`. |
| `origin` (remote) | Your private fork, `https://github.com/selvent12/MaterialFiles-nc`. `nc` is its default branch, and `upstream-main` is pushed there too. |
| `upstream-main` | Untouched copy of `upstream/master`. Never commit on it. |
| `nc` | Our work. All commits go here. |

## Taking a new upstream version, step by step

1. `git fetch upstream --tags`
2. `git switch upstream-main` and then `git merge --ff-only upstream/master`. This only moves the copy forward and never creates a commit.
3. `git switch nc`
4. Merge from upstream:
   - `git merge --no-ff <tag>` for a new release, e.g. `git merge --no-ff v1.7.6`;
   - `git merge --no-ff upstream/master` for fixes that are not released yet.

   Always use merge, never rebase.
5. Resolve the conflicts using the rules below, then `git commit`. Name the upstream tag or commit in the message.
   Afterwards run `git push origin nc upstream-main`.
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
| `app/build.gradle` | `applicationId …files.smb` (kept from the earlier "Files SMB" builds, so updates install over them), `versionName …-nc`; Firebase plugin and deps, `dav4jvm`, `sshj`, `commons-net`, `ftpserver`, `mina` removed | own app id (installs next to the original); no telemetry; only SMB |
| `app/src/main/AndroidManifest.xml` | receiver `nc.install.ApkBundleInstallReceiver` and activity `nc.dualpane.DualPaneActivity` (hooks); `REQUEST_DELETE_PACKAGES` added (uninstall button of apps://); label "NC"; backup off; FTP/SFTP/WebDAV/FTP-server activities, services, receiver removed; `INSTALL_SHORTCUT` removed; Crashlytics meta-data removed. `QUERY_ALL_PACKAGES` and `POST_NOTIFICATIONS` are back exactly as upstream has them | as above, fewer permissions; apps:// must see the installed apps |
| `app/.../app/AppInitializers.kt` | `initializeFirebase()` empty; FTP/SFTP/WebDAV authenticators and FTP-server notification channel removed | no telemetry; only SMB |
| `app/.../app/AppUpgraders.kt` | SFTP path migration removed | SFTP class no longer exists |
| `app/.../about/AboutFragment.kt` | privacy-policy link (NONFREE block) removed | Play-store build only |
| `app/.../coil/PathAttributesFetcher.kt`, `filelist/FileItemExtensions.kt`, `util/MediaMetadataRetrieverPathExtensions.kt` | `isFtpPath` checks removed | FTP class no longer exists |
| `app/.../coil/PathAttributesFetcher.kt` | first line of `fetch()`: `nc.apps.AppsIcons.fetch(...)` | hook: app icons for the files of apps:// |
| `app/.../filelist/FileItemExtensions.kt` | first line of `supportsThumbnail`: `nc.apps.AppsIcons.supportsThumbnail(...)` | hook: app icons for the files of apps:// |
| `app/.../filelist/FileListFragment.kt` | in `onResume()`, returns early unless `DualPane.asksPermissions(this)` (with two panes only pane A asks, since two requests at once make Android deny the second); in `openFile()`, a call to `nc.apps.AppDetailsDialog` and then one to `nc.install.ApkBundleOpener`, before the APK check; dual-pane hooks: `setHasOptionsMenu(!DualPane.isHosted(this))`, `DualPane.setUpToolbar(...)` before `setSupportActionBar`, `DualPane.transfer(...)` at the start of `cutFiles()` / `copyFiles()`, the list error text goes through `nc.smb.SmbErrors.describe(...)`, and a private `addOnBackPressedCallback()` member that shadows the util extension and calls `DualPane.addOnBackPressedCallback` | hooks: details of an app in apps://, installing APK bundles; two lists in one activity (own toolbar each, Back only to the active one, Copy/Move into the other pane) |
| `app/.../filelist/FileListActivity.kt` | in `onCreate()`, after `super.onCreate`: `DualPaneActivity.openInsteadOfFileList(this)` then `finish()` | hook: the launcher opens the dual-pane screen; the launcher entry stays on `FileListActivity` |
| `app/.../filejob/FileJobService.kt` | public `start(job, context)` in the companion; `copy` / `move` / `delete` pass their job through `nc.jobs.JobProgress.describe(...)` | hooks: jobs of the fork's own packages run in the existing job service; what each job does, for the message at its end |
| `app/.../filejob/FileJobs.kt` | last line of `FileJob.postNotification(...)`: `nc.jobs.JobProgress.publish(...)` | hook: the same progress shown inside the app |
| `app/.../filejob/FileJob.kt` | `runOn()` keeps the error in `ncError` and calls `nc.jobs.JobProgress.finished(...)` in `finally` | hook: removes the job from the progress band and shows "done" / "stopped" |
| `app/src/main/res/values-ro/strings.xml` | `file_job_{archive,copy,extract,move}_notification_title_multiple_format` ("one" and "few"): stray "1" before the folder name removed (`“1%2$s”` → `“%2$s”`) | upstream translation bug; worth sending upstream |
| `app/.../navigation/NavigationItems.kt` | FTP-server menu entry removed; `nc.apps.AppsNavigationItem()` added before "Add storage" | FTP server removed; hook: "Apps" in the drawer |
| `app/.../provider/FileSystemProviders.kt` | FTP/SFTP/WebDAV providers not installed; `nc.apps.AppsFileSystemProvider` installed | only SMB; hook: registers apps:// |
| `app/.../provider/common/FutureExtensions.kt` | `Promise.asFuture()` (sshj) removed | sshj removed |
| `app/.../provider/smb/client/Client.kt` | refuses SMB servers outside the local network (private, link-local, loopback, IPv6 ULA) | local network only |
| `app/.../storage/AddStorageDialogFragment.kt` | FTP/SFTP/WebDAV entries removed | only SMB |
| `app/.../storage/SmbServer.kt` | `getDefaultName()` calls `nc.smb.SmbNames.defaultName(...)` | the default name is the address, without "user@" in front |
| `app/.../storage/EditSmbServerFragment.kt` | name placeholder from `nc.smb.SmbNames`; the "connect" error toast goes through `nc.smb.SmbErrors.describe(...)` | same name as above; plain message instead of the raw exception |
| Deleted | `provider/ftp/*`, `provider/sftp/*`, `provider/webdav/*`, `ftpserver/*`, `storage/Edit{Ftp,Sftp,WebDav}Server*`, `storage/{Ftp,Sftp,WebDav}Server*`, `nonfree/*`, `at/bitfire/dav4jvm/*`, `net/schmizz/sshj/*` | only SMB, no telemetry |

Note: `BRIEF-file-manager-xplore.md` says to keep FTP, SFTP and WebDAV. The earlier "Files SMB" work had already removed them, and that state was kept when this fork was set up. To bring them back, take those files from `upstream-main` and undo the matching lines in the table.

## Our own code

These files are new, so upstream merges never conflict with them:

| Path | What |
|---|---|
| `app/.../nc/install/` | installing apps split into several APKs: `.apks`, `.xapk`, `.apkm`, or a `.zip` whose first entry is an APK. The APKs are streamed into one `PackageInstaller` session. Native splits for other processors are skipped. OBB data is not copied. |
| `app/.../nc/apps/` | stage 1: installed apps as read-only files, under "Apps" in the drawer (`apps:///`; system apps in `apps:///System/`). One APK gives `Name_version.apk`. A split app gives `Name_version.zip` with all its APKs (STORED, written while it is read, so no temporary file). Exporting is the normal Copy, to any folder, USB stick or SMB share. Tapping an app shows its details: open, uninstall, app info. |
| `app/.../nc/dualpane/` | stage 2: `DualPaneActivity` hosts two `FileListFragment`s. They sit side by side when the screen is at least 600 dp wide; otherwise tabs A / B switch between them. The active pane has an outline. Copy and Move go to the other pane's folder after a confirmation that shows the source and the destination. The paths are kept across restarts. `DualPane` holds the hooks called from the fragment. `JobProgressBand` is the strip under the panes with the progress of each running job and a Cancel button. |
| `app/.../nc/jobs/` | `JobProgress`: the progress of running copy / move / delete jobs as `LiveData` (the same data as the notification), and a toast when a job ends: "Copy done: 5 items → Download" or "… stopped". |
| `app/.../nc/smb/` | `SmbNames`: default name of an SMB server. `SmbErrors`: plain messages for wrong password, locked account, access denied, missing share, server not answering, unknown host. |
| `app/src/main/res/values/ids_nc.xml` | ids of the two pane containers |
| `app/src/main/res/drawable/nc_apps_icon_white_24dp.xml` | drawer icon of "Apps" |
| `app/src/main/res/values/strings_nc.xml`, `values-ro/strings_nc.xml` | strings of the fork's features (EN, RO) |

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
