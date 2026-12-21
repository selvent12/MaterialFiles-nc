# Telemetry audit

Run it again after every merge from upstream: `tools/audit-telemetry.sh --deps`. It exits with 0 when nothing is found.

## Result: 2026-12-19, branch `nc` (v1.7.5 + upstream/master 93c33396)

The audit looked for analytics, crash reporters that upload, Firebase, Google Play services, ads, update checks, and HTTP connections the app opens on its own.

| What | Upstream (Play build) | This fork |
|---|---|---|
| Firebase Analytics | `firebase-analytics` (NONFREE flavour) | removed: dependency, Gradle plugin and `google-services` |
| Firebase Crashlytics (crash upload, NDK) | `firebase-crashlytics-ndk`, Crashlytics plugin, `CrashlyticsInitializer` / `FirebaseInitializer` | removed; `FirebaseInitProvider` explicitly removed in the manifest |
| Google Play services | only through Firebase | none |
| Ads / other trackers | none | none |
| Update checks | none | none |
| Privacy-policy link (opens a browser when tapped) | NONFREE About page | removed |
| Own HTTP | `okHttpClient` used by WebDAV | WebDAV and `okHttpClient` removed; cleartext traffic disabled in manifest |
| Links on the About page | GitHub, author links (upstream `AboutActivity`) | NC's own `NcAboutActivity` (fork GitHub, upstream GitHub, licenses); links open the browser only when tapped, no automatic traffic |

## Network use left

- **SMB.** Used only when the user opens or adds an SMB location. Restricted to local-network addresses: private, link-local, loopback and IPv6 ULA (`nc/net/LocalNetwork.kt`). See `provider/smb/client/Client.kt`.
- **FTP / FTPS / FTPES.** Used only when the user opens or adds an FTP location. Restricted to local-network addresses (`LocalNetwork.resolve`), with TLS SNI preserved and TOFU certificate pinning for self-signed LAN certificates (`nc/net/LanTrustStore.kt`). See `provider/ftp/client/Client.kt`.
- **SFTP.** Used only when the user opens or adds an SFTP location. Restricted to local-network addresses (`LocalNetwork.resolve`), with TOFU SSH host-key pinning (`nc/net/LanTrustStore.kt`). See `provider/sftp/client/Client.kt`.
- **LAN SMB server discovery.** Runs on the "Add storage → SMB (LAN)" screen and stays on the local network.
- **LocalSend v2 LAN file transfer (`nc/share/`).** Runs only while the "Send over LAN" dialog or "Receive over LAN" screen is open, or while a user-initiated send job is running. Uses UDP multicast (`224.0.0.167:53317`) and HTTPS with ephemeral self-signed TLS certificates, strictly restricted to local-network addresses (`nc/net/LocalNetwork.kt`). See `docs/SPEC-localsend-lan.md`.
- **GitHub Downloads (`nc/githubsync/`): the only feature that uses the internet.** Connects over HTTPS only to `api.github.com`, `github.com`, `codeload.github.com` and `*.githubusercontent.com`; any other host, redirects included, is refused (`data/GitHubHostPolicy.kt`). Nothing is contacted until the user adds a repository. After that: when the user asks, and on the schedule set in its settings (every 24 hours on an unmetered network by default). A token is stored encrypted with a key of Android Keystore and sent only to `api.github.com`. Everything else in NC stays limited to the local network.

## Permissions and backup removed compared with upstream

- `com.android.launcher.permission.INSTALL_SHORTCUT`
- Android cloud backup and device-to-device transfer (`allowBackup="false"`, `fullBackupContent="false"`, and `res/xml/data_extraction_rules.xml` excluding `<cloud-backup>` and `<device-transfer>`)

## Permissions added back or added for the fork

- `QUERY_ALL_PACKAGES` (same as upstream). Stage 1 ("Apps" as files) lists every installed app. The list stays on the device.
- `POST_NOTIFICATIONS` (same as upstream). Shows the progress of copy, move and delete jobs while the app is in the background. Android asks the user once.
- `REQUEST_DELETE_PACKAGES`. Used by the "Uninstall" button in the details of an app. Android still asks the user to confirm.
- `CHANGE_WIFI_MULTICAST_STATE`. Used by LocalSend v2 LAN peer discovery (`nc/share/`) to receive UDP multicast announcements on the local network.
- `FOREGROUND_SERVICE_DATA_SYNC`. Used while GitHub Downloads (`nc/githubsync/`) downloads a file in the background.
- `RECEIVE_BOOT_COMPLETED`. Added by AndroidX WorkManager, so that the scheduled checks of GitHub Downloads continue after a restart.
