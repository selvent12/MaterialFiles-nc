# Updating AndroidX PDF

The PDF viewer (`app/src/main/java/me/zhanghai/android/files/nc/pdf/`) uses [AndroidX PDF](https://developer.android.com/jetpack/androidx/releases/pdf) (`androidx.pdf:pdf-viewer-fragment`, Apache 2.0). Unlike Obtainium, whose code is ported by hand, it is an unmodified Maven dependency, so an update is a new version number and a check. `UPSTREAM_STATE.json` says which version is used, and what NC does differently on purpose.

## What is where

| What | Where |
|---|---|
| Version, the only place that changes the build | `androidx_pdf_version` in `app/build.gradle` |
| The same version, compared by a test (`AndroidXPdfTest`) | `syncedVersion` in `UPSTREAM_STATE.json` |
| Shown to the user | About, under the version of NC |
| The only class that extends the library | `nc/pdf/NcPdfViewerFragment.kt` |
| Screen: toolbar, search, share, open with | `nc/pdf/PdfViewerActivity.kt` |
| Material 3 attributes the default (Material 2) theme lacks | `ThemeOverlay.MaterialFiles.NcPdf` in `res/values/nc_pdf.xml` |
| API 28 limit | `tools:overrideLibrary` in the manifest; `nc_pdf_viewer_enabled` in `res/values/nc_pdf.xml` and `res/values-v28/nc_pdf.xml` |

## No internet

The PDF viewer must never use the internet or lead to it. Four things keep it so, and an update must not weaken any of them:

- the library renders in an isolated process (`android:isolatedProcess="true"`), which has no permissions, so no network;
- the library has no network code: `tools/audit-telemetry.sh --deps` searches the compiled classes of every `androidx.pdf` artifact, and reports any library that AndroidX PDF brings and that is not in `dependencies.txt`. CI runs it at each push;
- links are not opened, and the selection menu is an allowlist, so an item added by a new version is hidden;
- the button for annotating in another app is hidden.

Android gives the internet permission to a whole app, so NC itself still has it, for SMB, FTP, SFTP, LocalSend and GitHub Downloads. A PDF on a server of the local network is read by NC's file provider. "Share" and "Open with" hand the file to an app chosen by the user.

## Steps

1. See if there is a newer version:
   ```
   curl -s https://dl.google.com/dl/android/maven2/androidx/pdf/pdf-viewer-fragment/maven-metadata.xml | grep '<version>' | tail -5
   ```
2. Read the [release notes](https://developer.android.com/jetpack/androidx/releases/pdf) from `syncedVersion` to the new one: API changes, the required API level, new permissions.
3. Change `androidx_pdf_version` in `app/build.gradle`, and `syncedVersion` and `syncedDate` in `UPSTREAM_STATE.json`. A test fails if the versions differ.
4. If the manifest merger complains about `minSdkVersion`, add the new `androidx.pdf` package to `tools:overrideLibrary`. If the library needs more than API 28, move `res/values-v28/nc_pdf.xml` to the new level, and change `@RequiresApi`, `tools:targetApi` and `libraryMinSdk` too.
5. Run `./gradlew testDebugUnitTest lintDebug assembleRelease` and `tools/audit-telemetry.sh --deps`. Lint reports any use of a non-public API (`RestrictedApi`): do not suppress it. The audit must find nothing; `pdf-ocr-play-services` must never be among the dependencies.
   If it reports a new dependency, find out what it is for before adding it to `dependencies.txt`.
6. Check what NC assumes about the inside of the library, where a change gives no build error (the `-sources.jar` is next to the AAR on Google Maven):
   - `isSearchSupported()` in `NcPdfViewerFragment.kt` copies the condition of `PdfFeature.SEARCH` (`SdkUtils.kt`). If `PdfFeature` has become public, use it instead (`document.isFeatureSupported(PdfFeature.SEARCH)`).
   - The annotation button (`ToolBoxView`) is shown only by `PdfViewerFragment.onRequestImmersiveMode()`, which NC overrides. Search for `_toolboxView.show()` and `isToolboxVisible` for new places.
   - Keys: `NcPdfViewerFragment.onKeyDown()` handles Up at the top, Down to the search bar, the arrows on a TV, and page keys before AndroidX PDF does. If the library starts handling them well itself (focus leaves the PDF at the top, larger steps), remove what is no longer needed.
   - Colors: any `?attr/color…` in the resources of the library that Material 2 lacks must be in `ThemeOverlay.MaterialFiles.NcPdf`.
   - `onPdfViewCreated` and `SelectionMenuItemPreparer` are experimental: a change breaks the build, and the allowlist must be kept in some other way.
7. Compare the size of the APK with the previous one.
8. Test the **release** APK (R8 can break what works in the debug one):
   - a PDF from the internal storage, from a zip, and from a network server;
   - scrolling, zoom, search with the keyboard open, Back closing the search bar;
   - a PDF with a password (wrong, then right), and a broken one;
   - tapping a link (only its address and "Copy link"), selecting text that is a web address (no browser in the menu);
   - no annotation button in the corner, also with an app installed that edits PDFs (one that handles `android.intent.action.ANNOTATE`);
   - Back leaves the viewer at once after the search bar was closed with its X;
   - on Android TV, with the remote only: scrolling with the arrows, Up at the top reaching search and the menu, Down reaching Previous/Next while searching, the link dialog starting on "Copy link";
   - rotation; the Material 2 theme in light, dark and black (the default below Android 12, or Settings with Material 3 off), Material 3, NC Slate and Midnight NC.

## Prompt for Claude Code

> Read `docs/androidx-pdf/UPSTREAM_STATE.json` and `docs/androidx-pdf/SYNC_PLAYBOOK.md`. Find the newest version of `androidx.pdf:pdf-viewer-fragment` and summarize the release notes since `syncedVersion`. Prefer a stable version, then rc, then beta; ask me before moving to an alpha. Follow the steps of the playbook. Keep every item of `intentionalDivergences`; if a change conflicts with one, stop and ask me. Use only public API of the library, without suppressing lint. At the end, say what changed for the user, the difference in APK size, and what you tested and could not test.
