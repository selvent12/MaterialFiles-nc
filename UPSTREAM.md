# Keeping up with upstream (Material Files)

This fork is called **NC**, a nod to Norton Commander. The brief (`BRIEF-file-manager-xplore.md`, kept locally and not in the repository) uses the earlier working name "xplore". In the code that name is now `nc`: the branch `nc`, the package `me.zhanghai.android.files.nc.*` and the resources `strings_nc.xml`.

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
8. Run the acceptance tests of every finished stage in the brief and install the APK over the old one.

### Usual conflicts and how to resolve them

- **Firebase / NONFREE** (`//#ifdef NONFREE` blocks, `nonfree/*`, Firebase in Gradle or the manifest): always keep it out.
  - Delete the upstream file (`git rm`).
  - Keep `initializeFirebase()` as an empty function.
  - Keep the manifest entry that *removes* `FirebaseInitProvider` (`tools:node="remove"`).
- **WebDAV / FTP server** (files we deleted, see below): upstream changes to these files give "modify/delete" conflicts.
  - Keep them deleted (`git rm <file>`).
  - Keep their registrations out of the shared files: `FileSystemProviders`, `AppInitializers`, `AddStorageDialogFragment`, the manifest and `NavigationItems`.
- **Dependency versions** in `build.gradle`: take upstream's version, unless the dependency is one we removed.
- **Anything else**: take upstream's code and re-apply our small change on top.

## Upstream files we changed (and why)

Our own files live in new files or packages and do not conflict. The upstream files below are touched; keep this list current.

| File | Change | Why |
|---|---|---|
| `app/build.gradle` | `localeFilters += ['en', 'ro']` (only English and Romanian are packaged: Romanian when Android is in Romanian, English otherwise; Settings > Language offers the same two); `applicationId …files.smb` (kept from the earlier "Files SMB" builds, so updates install over them), NC's own version numbers (`versionName '0.7.5.v6'`, `versionCode 46`); Firebase plugin and deps, `dav4jvm`, `ftpserver`, `mina` removed; `work-runtime-ktx` (2.11, since 2.12 needs API 24), `junit` and `org.json` (tests) added; `androidx_pdf_version` with `androidx.pdf:pdf-viewer-fragment` and the `NC_ANDROIDX_PDF_VERSION` build config field | own app id (installs next to the original); no telemetry; no WebDAV, no FTP server |
| `app/src/main/AndroidManifest.xml` | receiver `nc.install.ApkBundleInstallReceiver`, activity `nc.dualpane.DualPaneActivity`, activity `nc.usb.OpenDocumentRootActivity`, activity `nc.share.LocalSendReceiveActivity`, and the activities and receiver of `nc.githubsync` (hooks); activity `nc.pdf.PdfViewerActivity` (PDF viewer, disabled below API 28), with the `androidx.pdf` packages in `tools:overrideLibrary`, and `<queries tools:node="remove" />` (AndroidX PDF would declare browsers); `FOREGROUND_SERVICE_DATA_SYNC` and the type of WorkManager's `SystemForegroundService`; `REQUEST_DELETE_PACKAGES` (uninstall button of apps://) and `CHANGE_WIFI_MULTICAST_STATE` (LocalSend v2 LAN discovery) added; label `@string/nc_app_name`, icon / round icon `@mipmap/nc_launcher_icon`, TV banner `@drawable/nc_banner`; activity `nc.about.NcAboutActivity` (upstream `AboutActivity` removed); backup & D2D transfer off (`allowBackup="false"`, `fullBackupContent="false"`, `dataExtractionRules="@xml/data_extraction_rules"`); `usesCleartextTraffic` and `networkSecurityConfig` removed; WebDAV and FTP-server activities, services, receiver removed; `INSTALL_SHORTCUT` removed; Crashlytics meta-data removed; `tools:ignore="MissingClass"` on `FirebaseInitProvider` removal. `QUERY_ALL_PACKAGES` and `POST_NOTIFICATIONS` are back exactly as upstream has them | as above, fewer permissions, no cleartext/D2D leakage; apps:// must see the installed apps; LAN-only LocalSend discovery |
| `app/proguard-rules.pro` | obsolete Apache FtpServer / MINA keep rule removed | FTP server removed |
| `app/src/main/res/xml/shortcuts.xml` | `ftp_server` shortcut removed; `downloads` `targetPackage` set to `me.zhanghai.android.files.smb` | FTP server removed; matches fork `applicationId` |
| `app/src/main/res/raw/licenses.xml` | `dav4jvm` and `Apache FtpServer` notices removed | WebDAV and FTP server removed |
| `app/.../app/AppInitializers.kt` | `initializeFirebase()` empty; WebDAV authenticator and FTP-server notification channel removed | no telemetry; no WebDAV, no FTP server |
| `app/.../app/SystemServices.kt`, `app/.../app/NotificationIds.kt`, `app/.../settings/Settings.kt` | unused `okHttpClient`, `NotificationIds.FTP_SERVER`, and `FTP_SERVER_*` settings removed; `Settings.NC_THEME` added | WebDAV and FTP server removed; optional NC Slate & Midnight NC themes |
| `app/.../about/AboutFragment.kt` | privacy-policy link (NONFREE block) and unused `PRIVACY_POLICY_URI` removed | Play-store build only |
| `app/.../file/FileProvider.kt`, `app/.../filelist/OpenFileActivity.kt`, `app/.../viewer/saveas/SaveAsActivity.kt` | `FileProvider` and `SaveAsActivity` reject paths inside NC's own app-private data directory; `OpenFileActivity` requires a per-install random token in `EXTRA_TOKEN`; `SaveAsActivity` guards null `fileName` | prevents external apps from reading NC's private files/preferences via exported activities or URI grants |
| `app/.../coil/PathAttributesFetcher.kt` | first line of `fetch()`: `nc.apps.AppsIcons.fetch(...)` | hook: app icons for the files of apps:// |
| `app/.../filelist/FileItemExtensions.kt` | first line of `supportsThumbnail`: `nc.apps.AppsIcons.supportsThumbnail(...)` | hook: app icons for the files of apps:// |
| `app/.../filelist/FileListFragment.kt` | in `onResume()`, returns early unless `DualPane.asksPermissions(this)` (with two panes only pane A asks, since two requests at once make Android deny the second); in `openFile()`, a call to `nc.apps.AppDetailsDialog` and then one to `nc.install.ApkBundleOpener`, before the APK check; `sendFileOverLan()` and `nc_action_send_lan` in overlay selection mode open `nc.share.LocalSendSendDialogFragment`; dual-pane hooks: `setHasOptionsMenu(!DualPane.isHosted(this))`, `DualPane.setUpToolbar(...)` before `setSupportActionBar`, `DualPane.transfer(...)` at the start of `cutFiles()` / `copyFiles()`, the list error text goes through `nc.smb.SmbErrors.describe(...)`, and a private `addOnBackPressedCallback()` member that shadows the util extension and calls `DualPane.addOnBackPressedCallback` | hooks: details of an app in apps://, installing APK bundles, Send over LAN; two lists in one activity (own toolbar each, Back only to the active one, Copy/Move into the other pane) |
| `app/.../filelist/FileListAdapter.kt` | in `ViewHolder`, `nc.tv.TvKeys.addSelectItem(menu)` before `inflate(R.menu.file_item)`; in `onBindViewHolder()`, after the click listeners, `nc.tv.TvKeys.bindFileItem(...)`; handles `nc_action_send_lan` via `Listener.sendFileOverLan` | hooks: on a remote, Menu or OK held opens the file's menu, whose first item is "Select"; Send over LAN menu item |
| `app/.../filelist/FileListActivity.kt` | in `onCreate()`, after `super.onCreate`: `DualPaneActivity.openInsteadOfFileList(this)` then `finish()` | hook: the launcher opens the dual-pane screen; the launcher entry stays on `FileListActivity` |
| `app/.../filejob/FileJobService.kt` | public `start(job, context)` in the companion; `copy` / `move` / `delete` pass their job through `nc.jobs.JobProgress.describe(...)` | hooks: jobs of the fork's own packages run in the existing job service; what each job does, for the message at its end |
| `app/.../filejob/FileJobs.kt` | last line of `FileJob.postNotification(...)`: `nc.jobs.JobProgress.publish(...)` | hook: the same progress shown inside the app |
| `app/.../filejob/FileJob.kt` | `runOn()` keeps the error in `ncError`, shows no error toast when `nc.jobs.JobProgress.isCancellation(e)`, and calls `nc.jobs.JobProgress.finished(...)` in `finally` | hook: removes the job from the progress band and shows "done" / "stopped" |
| `app/src/main/res/values-ro/strings.xml` | `file_job_{archive,copy,extract,move}_notification_title_multiple_format` ("one" and "few"): stray "1" before the folder name removed (`“1%2$s”` → `“%2$s”`) | upstream translation bug; worth sending upstream |
| `app/.../navigation/NavigationItems.kt` | FTP-server menu entry removed; `nc.apps.AppsNavigationItem()` and `nc.share.ReceiveNavigationItem()` and `nc.githubsync.ui.GitHubNavigationItem()` added before "Add storage"; the storages are filtered through `nc.root.RootDetector.showsStorage(...)`; "About" opens `nc.about.NcAboutActivity` | FTP server removed; hooks: "Apps", "Receive over LAN" and "GitHub Downloads" in the drawer, "Root" only on a rooted device, the fork's own About page |
| `app/src/main/res/menu/file_item.xml`, `res/menu/file_list_select.xml` | adds `nc_action_send_lan` after `action_share` | Send over LAN (LocalSend v2) from single-item and multi-select menus |
| `app/.../settings/LocalePreference.kt`, `app/.../settings/SettingsPreferenceFragment.kt` | the list is always the app's own (`if (false && …)` disables the Android 13+ branch, which listed every region); entries show the language name only; `getPersistedString()` matches exact tag or language fallback against `entryValues`; `SettingsPreferenceFragment.onResume()` syncs `localePreference.value` before `notifyChanged()`; observes `Settings.NC_THEME`; on Android 13+ the choice is applied through `nc.settings.NcLocales.setApplicationLocales(...)` instead of `check(SDK_INT < 33)` | Settings > Language offers "System default / English / Română" on every Android version; live NC theme switching |
| `app/.../theme/custom/CustomThemeHelper.kt` | checks `Settings.NC_THEME` before Material 3 / Material 2 branch | switches between standard, NC Slate and Midnight NC themes |
| `app/src/main/res/xml/settings.xml`, `app/src/main/res/values/donottranslate_prefs.xml` | adds `nc_theme` preference | lets the user pick Off / NC Slate / Midnight NC |
| `app/.../storage/DeviceStorage.kt` | `PrimaryStorageVolume.getDefaultName()` returns `R.string.nc_storage_primary_name` | the same "Internal storage" / "Memorie internă" on every device, instead of the vendor's volume description |
| `app/.../provider/FileSystemProviders.kt` | WebDAV providers not installed; `nc.apps.AppsFileSystemProvider` installed | no WebDAV; hook: registers apps:// |
| `app/.../provider/smb/client/Client.kt` | refuses SMB servers outside the local network (private, link-local, loopback, IPv6 ULA); the refusal carries `nc.smb.SmbNotLocalException` as its cause, for a plain message | local network only |
| `app/.../storage/AddStorageDialogFragment.kt` | WebDAV entry removed | no WebDAV |
| `app/.../provider/ftp/client/Client.kt`, `provider/sftp/client/Client.kt` | `connect(...)` resolves via `nc.net.LocalNetwork.resolve(host)` (with pinned-address `SocketFactory` on FTP/FTPS to preserve TLS SNI) and verifies FTPS certificates / SFTP host keys via `nc.net.LanTrustStore` (TOFU) | FTP / SFTP servers only on the local network, with TOFU pinning |
| `app/.../storage/EditFtpServerFragment.kt`, `storage/EditSftpServerFragment.kt` | the "connect" error toast goes through `nc.smb.SmbErrors.describe(...)` | plain message, e.g. for a server outside the local network |
| `app/.../storage/SmbServer.kt` | `getDefaultName()` calls `nc.smb.SmbNames.defaultName(...)` | the default name is the address, without "user@" in front |
| `app/.../storage/EditSmbServerFragment.kt` | name placeholder from `nc.smb.SmbNames`; the "connect" error toast goes through `nc.smb.SmbErrors.describe(...)` | same name as above; plain message instead of the raw exception |
| Deleted | `provider/webdav/*`, `ftpserver/*`, `storage/EditWebDavServer*`, `storage/WebDavServer*`, `nonfree/*`, `at/bitfire/dav4jvm/*`, `res/xml/netework_security_config.xml`, `res/xml/ftp_server.xml`, `res/layout/ftp_server_fragment.xml`, `res/layout/edit_webdav_server_fragment.xml`, `res/drawable/ftp_server_shortcut_icon_foreground.xml`, `res/mipmap*/ftp_server_shortcut_icon.*` | no WebDAV, no FTP server, no telemetry, no cleartext config |

Note: the brief says to keep FTP, SFTP and WebDAV. The earlier "Files SMB" work had removed them; the FTP (with FTPS) and SFTP clients are back, as upstream has them, limited to the local network. WebDAV and the FTP server stay out. To bring them back, take those files from `upstream-main` and undo the matching lines in the table.

## Our own code

These files are new, so upstream merges never conflict with them:

| Path | What |
|---|---|
| `app/.../nc/install/` | installing apps split into several APKs: `.apks`, `.xapk`, `.apkm`, or a `.zip` whose first entry is an APK. The APKs are streamed into one `PackageInstaller` session. Native splits for other processors are skipped. OBB data is not copied. The progress also shows in the dual-pane progress band; Android's confirmation, if asked for while NC is in the background, is kept (`PendingInstallConfirmation`) and shown when NC comes back, since a TV does not show the notification. |
| `app/.../nc/apps/` | stage 1: installed apps as read-only files, under "Apps" in the drawer (`apps:///`; system apps in `apps:///System/`). One APK gives `Name_version.apk`. A split app gives `Name_version.zip` with all its APKs (STORED, written while it is read, so no temporary file). Exporting is the normal Copy, to any folder, USB stick or SMB share. Tapping an app shows its details: open, uninstall, app info. A single APK can also be read directly (`ApkFileChannel`), so Share / Open with work on it; a split app's `.zip` can only be copied. |
| `app/.../nc/dualpane/` | stage 2: `DualPaneActivity` hosts two `FileListFragment`s. They sit side by side when the screen is at least 600 dp wide; otherwise tabs A / B switch between them. The active pane has an outline. Copy and Move go to the other pane's folder after a confirmation that shows the source and the destination. The paths are kept across restarts. `DualPane` holds the hooks called from the fragment. Only pane A asks for storage access; once it is granted, both panes reload. Focus with a remote: up and down stay inside a pane, left and right go to the other one; an empty list is skipped (it would hold an invisible focus); when the focused row disappears the focus stays in the same pane; the transfer dialog starts on its main button. On a tablet in portrait the panes start as tabs; the toolbar menu item "Both panes side by side" switches to side by side (saved). `JobProgressBand` is the strip under the panes with the progress of each running job and a Cancel button. |
| `app/.../nc/jobs/` | `JobProgress`: the progress of running copy / move / delete jobs as `LiveData` (the same data as the notification), and a toast when a job ends: "Copy done: 5 items → Download" or "… stopped". |
| `app/.../nc/tv/` | stage 3, Android TV. `TvKeys`: each file is one focus stop on a TV (its icon and "⋮" button take no focus); Menu or OK held on a file opens its menu; "Select" / "Deselect" in it selects several files without touch (OK then toggles, as upstream does in selection mode). `TvUi`: on a TV the dual-pane screen uses 25 % larger text. In `DualPaneActivity`, the Menu key elsewhere than on a file opens the active pane's "⋮" menu. |
| `app/.../nc/root/` | `RootDetector`: looks for `su` in the usual places and in `PATH`; without it, "Root" is hidden from the drawer. |
| `app/.../nc/about/` | the fork's About page (version, GitHub of the fork, licenses including the fork's own, link to upstream) and its licenses dialog. |
| `app/.../nc/settings/` | `NcLocales`: sets the app language on Android 13+ through `LocaleManager`. |
| `app/.../nc/net/` | `LocalNetwork`: resolves a server name and refuses addresses outside the local network (private, link-local, loopback, IPv6 ULA); used by SMB, FTP and SFTP clients. `LanTrustStore`: private TOFU (Trust On First Use) store for SFTP SSH host keys and self-signed FTPS certificates. |
| `app/.../nc/usb/` | `OpenDocumentRootActivity` and `UsbDocumentRoot`: handles `vnd.android.document/root` intents (e.g. USB OTG notifications) via SAF. |
| `app/.../nc/theme/` | `NcTheme` (`NONE`, `SLATE`, `MIDNIGHT`) and `res/values*/themes_nc.xml`: muted Norton Commander dark themes (NC Slate and Midnight NC). |
| `app/.../nc/smb/` | `SmbNames`: default name of an SMB server. `SmbErrors`: plain messages for a server outside the local network, wrong password, locked account, access denied, missing share, server not answering, unknown host. |
| `app/.../nc/share/` | LocalSend v2 LAN-only file transfer (`LocalSendSendJob`, `LocalSendReceiveActivity`, `LocalSendSendDialogFragment`, `LocalSendUi`, protocol/discovery/TLS/HTTPS server & client). Strictly local-network only; see `docs/SPEC-localsend-lan.md`. |
| `app/.../nc/githubsync/` | "GitHub Downloads": follows the releases of GitHub repositories, public or private, and downloads their files. The only code that uses the internet, limited to GitHub by `data/GitHubHostPolicy.kt`. `engine/` is a port of Obtainium's GitHub source, without Android; `data/` has HTTP, tokens, storage and downloads; `sync/` the orchestration, WorkManager and notifications; `ui/` the screens. To take changes from Obtainium, see `docs/obtainium-sync/SYNC_PLAYBOOK.md`. Tests are in `app/src/test/`. |
| `app/.../nc/pdf/` | PDF viewer on top of the AndroidX PDF library: search, password, share, open with. The library renders in an isolated process and needs API 28; below that a PDF opens in another app. To update the library, see `docs/androidx-pdf/SYNC_PLAYBOOK.md`. |
| `app/src/main/res/layout/nc_pdf_viewer_activity.xml`, `menu/nc_pdf_viewer.xml`, `values*/nc_pdf.xml`, `values*/strings_nc_pdf.xml` | resources of the PDF viewer |
| `app/src/main/res/layout/nc_github_*.xml`, `menu/nc_github_repos.xml`, `drawable/nc_github_icon_white_24dp.xml`, `values*/strings_nc_github.xml` | resources of GitHub Downloads |
| `app/src/main/res/drawable/nc_lan_share_icon_white_24dp.xml` | drawer icon of "Receive over LAN" |
| `app/src/main/res/xml/data_extraction_rules.xml` | excludes app data from Android 12+ cloud backup and device-to-device transfer |
| `app/src/main/res/values/ids_nc.xml` | ids of the two pane containers and of the "Select" and "Both panes side by side" menu items |
| `app/src/main/res/layout/nc_dual_pane_tabs.xml` | the A / B tabs (they fill the width) |
| `app/src/main/res/layout/nc_about_fragment.xml`, `res/raw/nc_licenses.xml` | About page and the fork's licence notice |
| `app/src/main/res/drawable/nc_launcher_icon_*.xml`, `nc_banner.xml`, `mipmap*/nc_launcher_icon.xml`, `values/colors_nc.xml` | NC icon (adaptive, monochrome, pre-API 26) and TV banner |
| `app/src/main/res/drawable/nc_apps_icon_white_24dp.xml` | drawer icon of "Apps" |
| `app/src/main/res/values/strings_nc.xml`, `values-ro/strings_nc.xml` | strings of the fork's features (EN, RO) |
| `.github/README.md`, `docs/screenshots/` | the fork's README with screenshots. GitHub shows `.github/README.md` instead of upstream's `README.md`, which stays untouched (no merge conflicts). |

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
