# NC

[![Android CI](https://github.com/selvent12/MaterialFiles-nc/actions/workflows/android.yml/badge.svg?branch=nc)](https://github.com/selvent12/MaterialFiles-nc/actions/workflows/android.yml) [![License](https://img.shields.io/badge/license-GPL--3.0-blue)](../LICENSE)

A dual-pane file manager for Android phones, tablets and Android TV, named after Norton Commander.

NC is a fork of [Material Files](https://github.com/zhanghai/MaterialFiles) by Hai Zhang. It keeps the original's file browsing, archives, SMB and themes, and adds the features below.

<p>
<img src="../docs/screenshots/phone-dual-pane-copy.png" alt="Two panes on a phone: copy to the other pane, with progress" width="100%">
</p>
<p>
<img src="../docs/screenshots/tv-dual-pane.png" alt="Two panes side by side on Android TV" width="49%">
<img src="../docs/screenshots/tv-file-menu.png" alt="File menu opened with the remote's Menu key" width="49%">
</p>

## Why "NC"?

Plain nostalgia. For me, file management will always mean two blue panels, a bar of function keys at the bottom of the screen, and Norton Commander. One side was where the files were, the other was where they had to go, and Tab took you back and forth. Nothing I have used since has felt as quick.

I wanted that feeling back on the devices I use now: a phone in my pocket and a TV with a remote. Material Files was the best base I could find (clean, open source, well written), so NC is that, with a second panel and the habits of the old days. It is not a clone, and the panels are not blue, but the idea is the same: two folders on screen, and copying from one to the other is a single step.

*NC is a personal project and is not affiliated with Norton Commander or its owners; the name is a tribute.*

## What NC adds

**Two panes**
- Two folders side by side on wide screens (TV, tablet, phone in landscape); on a phone in portrait, tabs A / B switch between them.
- Copy and Move go straight to the other pane's folder, after a confirmation that shows source and destination.
- A progress strip under the panes shows every running copy, move or delete, with a Cancel button.
- The panes keep their folders across restarts. On a tablet in portrait, a menu option puts both panes side by side.

**Installed apps as files** (`Apps` in the drawer)
- Every installed app appears as a file: `Name_version.apk`, or `Name_version.zip` for apps split into several APKs.
- Export an app with the normal Copy, to any folder, USB stick or network share. Nothing is staged on internal storage.
- Tap an app for its details: open, uninstall, app info.

**Installing split apps**
- Open a `.apks`, `.xapk`, `.apkm` or a `.zip` of APKs to install it in one step. Splits for other processors are skipped.

**Android TV**
- Everything works with the arrow keys, OK and Back.
- Left / Right move between the panes; up / down stay inside a pane.
- Menu (or OK held down) opens a file's menu. Its first item, **Select**, selects several files without touch.
- Larger text, and a launcher banner.

**Network**
- SMB, FTP (with FTPS) and SFTP connect **only to servers on the local network** (private, link-local and loopback addresses). A public address is refused with a plain message.
- Plain error messages for the usual SMB problems, such as a wrong password, a missing share or a server that does not answer.

**GitHub Downloads** (in the drawer)
- Follow GitHub repositories, public or private (with a token), and download the files of their releases, by hand or on a schedule, to any folder NC can open.
- Filters by file name, title or notes, prereleases, the right APK for the device; the selection logic comes from [Obtainium](https://github.com/ImranR98/Obtainium). Files are checked against GitHub's SHA-256. The list shows the newest, downloaded and installed version, with a button to install or update; Android asks before it installs. The menu of a repository also offers the APKs for other architectures.
- It is the only feature that uses the internet, it connects only to GitHub, and it does nothing until you add a repository.

**PDF viewer**
- Opens PDFs inside NC, also from archives and network servers: scrolling, zoom, text search, password-protected files. Built on [AndroidX PDF](https://developer.android.com/jetpack/androidx/releases/pdf), which renders the file in an isolated process.
- It never uses the internet: links in a PDF can be copied, but are not opened.
- Needs Android 9 or newer, and search a recent enough system; on older versions a PDF opens in another app.

**Privacy**
- No telemetry: Firebase and Crashlytics are removed, and `tools/audit-telemetry.sh` checks each build for them.
- Removed: WebDAV and the built-in FTP server.

**Other**
- English and Romanian. The app follows the system language (Romanian if Android is set to Romanian, English otherwise), and Settings > Language can override it.
- "Root" in the drawer is shown only on rooted devices.

## Download

Get the APK from the **[latest release](https://github.com/selvent12/MaterialFiles-nc/releases/latest)**. The same APK works on phones, tablets and Android TV (Android 6.0 or newer).

- NC uses its own application id (`me.zhanghai.android.files.smb`), so it installs next to Material Files instead of replacing it.
- Every release is signed with the same key, so a new version installs over the old one and keeps your settings. The signing certificate's SHA-256 fingerprint is
  `36:8C:64:C9:9C:F7:FF:C5:77:76:A4:4A:5B:03:64:66:2E:3D:E0:3A:7C:DF:7C:1D:48:B7:07:C7:E5:32:C2:8A`.
- On Android TV, sideload it with a file manager or `adb install`; your TV may ask you to allow installs from that source.

You can also build it yourself (below).

## Building

Requirements: JDK 17 or newer and the Android SDK. Android 6.0 (API 23) or newer is needed to run the app.

```
JAVA_HOME=<jdk> ANDROID_HOME=<android sdk> ./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`.

For a signed release, create `signing.properties` in the project root (it is ignored by git):

```
storeFile=/path/to/your.keystore
storePassword=…
keyAlias=…
keyPassword=…
```

Always sign with the same key, so that updates install over the previous version. See [UPSTREAM.md](../UPSTREAM.md#signing-always-the-same-key) for details.

## Keeping up with Material Files

NC follows upstream with merges, never rebases. Its own code lives in `me.zhanghai.android.files.nc.*`, and each change to an upstream file is a small hook listed in [UPSTREAM.md](../UPSTREAM.md), along with the update steps and the usual conflicts.

## License

NC is licensed under the [GNU General Public License v3.0](../LICENSE), like Material Files.

Material Files is Copyright © 2018 Hai Zhang. NC is not affiliated with or endorsed by the Material Files project; please report problems with NC here, not upstream.
