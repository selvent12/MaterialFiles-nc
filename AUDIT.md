# Telemetry audit

Run it again after every merge from upstream: `tools/audit-telemetry.sh --deps`. It exits with 0 when nothing is found.

## Result: 2026-12-16, branch `nc` (v1.7.5 + upstream/master 93c33396)

The audit looked for analytics, crash reporters that upload, Firebase, Google Play services, ads, update checks, and HTTP connections the app opens on its own.

| What | Upstream (Play build) | This fork |
|---|---|---|
| Firebase Analytics | `firebase-analytics` (NONFREE flavour) | removed: dependency, Gradle plugin and `google-services` |
| Firebase Crashlytics (crash upload, NDK) | `firebase-crashlytics-ndk`, Crashlytics plugin, `CrashlyticsInitializer` / `FirebaseInitializer` | removed; `FirebaseInitProvider` explicitly removed in the manifest |
| Google Play services | only through Firebase | none |
| Ads / other trackers | none | none |
| Update checks | none | none |
| Privacy-policy link (opens a browser when tapped) | NONFREE About page | removed |
| Own HTTP | `okHttpClient` used by WebDAV | WebDAV removed; the lazy `okHttpClient` is never created |
| Links on the About page (GitHub, author) | open the browser only when tapped | unchanged, no automatic traffic |

## Network use left

- **SMB.** Used only when the user opens or adds an SMB location. Restricted to local-network addresses: private, link-local, loopback and IPv6 ULA. See `provider/smb/client/Client.kt`.
- **LAN SMB server discovery.** Runs on the "Add storage → SMB (LAN)" screen and stays on the local network.

## Permissions removed compared with upstream

- `com.android.launcher.permission.INSTALL_SHORTCUT`
- Android backup (`allowBackup="false"`)

## Permissions added back or added for the fork

- `QUERY_ALL_PACKAGES` (same as upstream). Stage 1 ("Apps" as files) lists every installed app. The list stays on the device.
- `POST_NOTIFICATIONS` (same as upstream). Shows the progress of copy, move and delete jobs while the app is in the background. Android asks the user once.
- `REQUEST_DELETE_PACKAGES`. Used by the "Uninstall" button in the details of an app. Android still asks the user to confirm.
