#!/usr/bin/env bash
# Telemetry audit for this fork (NC). Run it after every merge from upstream:
#   tools/audit-telemetry.sh           source, manifest and Gradle files
#   tools/audit-telemetry.sh --deps    also the resolved release dependencies (needs a working Gradle build)
# Exit code 0 = nothing found, 1 = something to look at (the matches are printed).
set -u
cd "$(dirname "$0")/.."

found=0
section() { printf '\n== %s\n' "$1"; }
report() { # $1 = title, stdin = matches
    local out; out="$(cat)"
    if [ -n "$out" ]; then section "$1"; printf '%s\n' "$out"; found=1; fi
}

TRACKERS='firebase|crashlytics|google-services|com\.google\.gms|play-services|com\.google\.android\.gms|analytics|sentry|bugsnag|acra|appcenter|flurry|amplitude|mixpanel|onesignal|admob|appsflyer|adjust\.sdk|instabug|newrelic|datadog|hockeyapp|countly|matomo|yandex\.metrica'
# The empty Firebase hook and the manifest line that REMOVES Firebase's init provider are expected (kept to merge upstream easily).
# "sEntry(" is part of names such as isSplitsEntry(), not Sentry.
ALLOWED='sEntry\(|initializeFirebase|Firebase removed|firebaseinitprovider|FirebaseInitProvider'

# Classes that open connections or a browser; java/net/URI and android/net/Uri are only addresses.
NETWORK_CLASSES='java/net/(URL|HttpURLConnection|URLConnection|Socket|ServerSocket|DatagramSocket|MulticastSocket|Proxy|ProxySelector|InetAddress|Inet4Address|Inet6Address|InetSocketAddress)[^A-Za-z0-9]|java/net/http/|java/nio/channels/(Asynchronous)?(Server)?SocketChannel|java/nio/channels/DatagramChannel|javax/net/|android/net/(http|ssl|Network|ConnectivityManager)|android/webkit/Web|android/app/DownloadManager|androidx/browser/|org/chromium/net/|okhttp3/|retrofit2/|io/ktor/|com/android/volley/'

report "Tracker / analytics / crash-reporter references" < <(
    grep -rnI -i -E "$TRACKERS" app/src app/build.gradle build.gradle settings.gradle gradle.properties 2>/dev/null \
        | grep -v -E "$ALLOWED" | grep -v '/res/values')

# Firebase init provider must stay removed (tools:node="remove") while any Firebase artifact could be pulled in.
if grep -q 'FirebaseInitProvider' app/src/main/AndroidManifest.xml && \
   ! grep -A4 'FirebaseInitProvider' app/src/main/AndroidManifest.xml | grep -q 'tools:node="remove"'; then
    report "Manifest" <<< 'FirebaseInitProvider is declared without tools:node="remove"'
fi

# NONFREE blocks are the upstream Play-store build: none may be left in our tree.
report "NONFREE blocks (upstream Play build)" < <(grep -rnI '#ifdef NONFREE' app/src app/build.gradle build.gradle 2>/dev/null)

# Code that opens network connections by itself (SMB, FTP, SFTP, LocalSend v2 LAN-only transfer in nc/share/, and GitHub Downloads in nc/githubsync/ are expected and left out).
report "Own HTTP connections (check what they contact)" < <(
    grep -rnI -E 'HttpURLConnection|openConnection\(|OkHttpClient|okHttpClient|\.newCall\(|URL\("http|Retrofit|Volley' app/src/main/java 2>/dev/null \
        | grep -v -E '/provider/(smb|ftp|sftp)/|/jcifs/|/nc/share/|/nc/githubsync/')

# Update checks against a server.
report "Update checks" < <(grep -rnI -i -E 'checkForUpdate|update[_-]?check|api\.github\.com|/releases/latest' app/src/main 2>/dev/null | grep -v -E '/nc/githubsync/|strings_nc_github')

if [ "${1:-}" = "--deps" ]; then
    section "Resolved release dependencies (Gradle)"
    deps="$(./gradlew -q :app:dependencies --configuration releaseRuntimeClasspath 2>&1)"
    if [ $? -ne 0 ]; then echo "Gradle failed:"; printf '%s\n' "$deps" | tail -20; found=1
    else
        report "Tracker libraries among the dependencies" < <(printf '%s\n' "$deps" | grep -i -E "$TRACKERS")
        # The PDF viewer must not use the internet (docs/androidx-pdf/SYNC_PLAYBOOK.md). Searches the compiled classes.
        # The resolved version of each androidx.pdf artifact ("a:b:1 -> 2" means 2), which may differ from one another.
        pdf_artifacts="$(printf '%s\n' "$deps" | tr -d '\r' | sed -nE 's/^.*--- androidx\.pdf:([a-z0-9-]+):([^ ]+ -> )?([^ ]+).*$/\1 \3/p' | sort -u)"
        [ -n "$pdf_artifacts" ] || report "PDF viewer" <<< "AndroidX PDF was not found among the dependencies, so it was not checked"
        pdf_aars=""
        while read -r name version; do
            [ -n "$name" ] || continue
            aar="$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/androidx.pdf/$name/$version" -name '*.aar' 2>/dev/null | head -1)"
            if [ -n "$aar" ]; then pdf_aars="$pdf_aars$aar"$'\n'
            else report "PDF viewer" <<< "$name $version was not downloaded, so it was not checked (build first)"; fi
        done <<< "$pdf_artifacts"
        # Libraries that AndroidX PDF brings: a new one must be reviewed before it is added to the list.
        report "New dependencies of AndroidX PDF (review them, then add them to docs/androidx-pdf/dependencies.txt)" < <(
            printf '%s\n' "$deps" | tr -d '\r' \
                | awk '/^[+\\]--- /{inside = /androidx\.pdf:/} inside' \
                | sed -nE 's/^.*--- ([^: ]+:[^: ]+).*$/\1/p' | sort -u \
                | grep -vxF -f <(tr -d '\r' < docs/androidx-pdf/dependencies.txt | grep -v '^#'))
        report "Network code in AndroidX PDF" < <(printf '%s\n' "$pdf_aars" | while read -r aar; do
            [ -n "$aar" ] || continue
            jar="$(mktemp)"; unzip -p "$aar" classes.jar > "$jar"
            # Every class names java/lang/Object: without it, nothing was read.
            unzip -p "$jar" | LC_ALL=C grep -aqF 'java/lang/Object' || echo "$(basename "$aar"): could not be read"
            classes="$(unzip -p "$jar" | LC_ALL=C grep -aoE "$NETWORK_CLASSES" | tr -d '\000-\011\013-\037' | sort -u)"; rm -f "$jar"
            [ -z "$classes" ] || printf '%s: %s\n' "$(basename "$aar")" "$(printf '%s' "$classes" | tr '\n' ' ')"
        done)
        echo "(checked $(printf '%s\n' "$pdf_aars" | grep -c .) AARs of AndroidX PDF for network code)"
        echo "(checked $(printf '%s\n' "$deps" | grep -c -- '--- ') dependency lines)"
    fi
fi

if [ $found -eq 0 ]; then echo "Telemetry audit: nothing found."; else echo; echo "Telemetry audit: review the matches above."; fi
exit $found
