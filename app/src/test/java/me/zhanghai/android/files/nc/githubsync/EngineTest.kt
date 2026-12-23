/*
 * nc fork: GitHub Downloads tests: parity with Obtainium.
 */

package me.zhanghai.android.files.nc.githubsync

import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import me.zhanghai.android.files.nc.githubsync.engine.GitHubHttpClient
import me.zhanghai.android.files.nc.githubsync.engine.GitHubHttpResponse
import me.zhanghai.android.files.nc.githubsync.engine.GitHubReleaseSource
import me.zhanghai.android.files.nc.githubsync.engine.GitHubRepoConfig
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSourceOptions
import me.zhanghai.android.files.nc.githubsync.engine.GitHubUrlNormalizer
import me.zhanghai.android.files.nc.githubsync.engine.ObtainiumUpstream
import me.zhanghai.android.files.nc.githubsync.engine.ReleaseCandidate
import me.zhanghai.android.files.nc.githubsync.engine.ReleaseCheck
import me.zhanghai.android.files.nc.githubsync.engine.SafeFileNames
import me.zhanghai.android.files.nc.githubsync.engine.VersionComparator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class EngineTest {
    private fun candidate(
        options: GitHubSourceOptions,
        releases: String,
        latest: String? = null,
        tags: String = "[]",
        abis: List<String> = listOf("arm64-v8a", "armeabi-v7a")
    ): ReleaseCandidate {
        val client = object : GitHubHttpClient {
            override fun get(
                url: String,
                headers: Map<String, String>,
                onConnect: (abort: () -> Unit) -> Unit
            ): GitHubHttpResponse {
                val body = when {
                    url.endsWith("/releases/latest") -> latest
                    url.contains("/releases?") -> releases
                    else -> tags
                }
                return GitHubHttpResponse(
                    if (body != null) 200 else 404, emptyMap(),
                    ByteArrayInputStream(body.orEmpty().toByteArray())
                )
            }
        }
        val config =
            GitHubRepoConfig("id", "https://github.com/o/r", destinationUri = "", options = options)
        return (GitHubReleaseSource(client, abis).getLatestRelease(config, null)
            as ReleaseCheck.Found).candidate
    }

    private fun names(candidate: ReleaseCandidate) = candidate.assets.map { it.name }

    private val apk = Fixtures.asset(1, "app.apk")

    @Test
    fun normalizesUrls() {
        for (url in listOf(
            "owner/repo", "https://github.com/owner/repo", "https://github.com/owner/repo/",
            "https://github.com/owner/repo.git", "http://www.github.com/owner/repo",
            "github.com/owner/repo", " https://github.com/owner/repo/releases/latest ",
            "https://github.com/owner/repo?tab=readme#x"
        )) {
            assertEquals(url, "https://github.com/owner/repo", GitHubUrlNormalizer.standardizeUrl(url))
        }
        for (url in listOf(
            "", "owner", "https://github.com/owner", "https://gitlab.com/owner/repo",
            "https://github.com.evil.com/owner/repo", "https://evil.com/github.com/owner/repo",
            "owner/..", "owner/repo/extra", "https://user@github.com/owner/repo"
        )) {
            assertThrows(url, GitHubException.InvalidUrl::class.java) {
                GitHubUrlNormalizer.standardizeUrl(url)
            }
        }
    }

    @Test
    fun choosesNewestStableRelease() {
        val releases = Fixtures.list(
            Fixtures.release(3, "v3.0", apk, prerelease = true),
            Fixtures.release(4, "v4.0", apk, draft = true),
            Fixtures.release(2, "v2.0", apk),
            Fixtures.release(1, "v1.0", apk)
        )
        assertEquals("v2.0", candidate(GitHubSourceOptions(), releases).version)
        assertEquals(
            "v3.0", candidate(GitHubSourceOptions(includePrereleases = true), releases).version
        )
        assertEquals("v4.0", candidate(GitHubSourceOptions(includeDrafts = true), releases).version)
        // Skipped prereleases do not count as "older releases".
        assertEquals(
            "v2.0", candidate(GitHubSourceOptions(fallbackToOlderReleases = false), releases).version
        )
    }

    @Test
    fun fallsBackToOlderReleases() {
        val releases = Fixtures.list(
            Fixtures.release(2, "v2.0", Fixtures.asset(2, "notes.txt")),
            Fixtures.release(1, "v1.0", apk)
        )
        val options = GitHubSourceOptions(assetFilterRegEx = GitHubSourceOptions.APK_FILTER_PRESET)
        assertEquals("v1.0", candidate(options, releases).version)
        assertThrows(GitHubException.NoReleases::class.java) {
            candidate(options.copy(fallbackToOlderReleases = false), releases)
        }
    }

    @Test
    fun filtersTitlesAndNotes() {
        val releases = Fixtures.list(
            Fixtures.release(3, "v3", apk, name = "Desktop 3", body = "for PC"),
            Fixtures.release(2, "v2", apk, name = "Android 2", body = "for phones"),
            Fixtures.release(1, "Android-1", apk, name = null, body = null)
        )
        fun version(options: GitHubSourceOptions) = candidate(options, releases).version
        assertEquals("v2", version(GitHubSourceOptions(filterReleaseTitlesByRegEx = "^Android")))
        assertEquals("v2", version(GitHubSourceOptions(filterReleaseNotesByRegEx = "phones$")))
        // Without a title, the tag is used.
        assertEquals("Android-1", version(GitHubSourceOptions(filterReleaseTitlesByRegEx = "-1$")))
        assertEquals(
            "v2",
            version(
                GitHubSourceOptions(
                    filterReleaseTitlesByRegEx = "Desktop", invertReleaseTitlesFilter = true
                )
            )
        )
        assertThrows(GitHubException.InvalidRegex::class.java) {
            version(GitHubSourceOptions(filterReleaseTitlesByRegEx = "("))
        }
    }

    @Test
    fun filtersAssets() {
        val releases = Fixtures.list(
            Fixtures.release(
                1, "v1", Fixtures.asset(1, "a.zip"), Fixtures.asset(2, "b.apk"),
                Fixtures.asset(3, "c.exe")
            )
        )
        fun names(options: GitHubSourceOptions) = names(candidate(options, releases))
        assertEquals(listOf("a.zip"), names(GitHubSourceOptions()))
        assertEquals(
            listOf("a.zip", "b.apk", "c.exe"),
            names(GitHubSourceOptions(downloadAllMatchingAssets = true))
        )
        assertEquals(listOf("b.apk"), names(GitHubSourceOptions(assetFilterRegEx = "\\.apk$")))
        assertEquals(
            listOf("a.zip", "c.exe"),
            names(
                GitHubSourceOptions(
                    assetFilterRegEx = "\\.apk$", invertAssetFilter = true,
                    downloadAllMatchingAssets = true
                )
            )
        )
    }

    @Test
    fun choosesApkForDevice() {
        val releases = Fixtures.list(
            Fixtures.release(
                1, "v1", Fixtures.asset(1, "app-x86_64.apk"), Fixtures.asset(2, "app-arm64.apk"),
                Fixtures.asset(3, "app-armeabi-v7a.apk"), Fixtures.asset(4, "app-universal.apk"),
                Fixtures.asset(5, "sums.txt")
            )
        )
        val options = GitHubSourceOptions()
        assertEquals(listOf("app-arm64.apk"), names(candidate(options, releases)))
        assertEquals(
            listOf("app-x86_64.apk"), names(candidate(options, releases, abis = listOf("x86_64")))
        )
        assertEquals(
            listOf("app-universal.apk"),
            names(candidate(options, releases, abis = listOf("riscv64")))
        )
        assertEquals(
            listOf("app-arm64.apk", "app-universal.apk", "sums.txt"),
            names(candidate(options.copy(downloadAllMatchingAssets = true), releases))
        )
        assertEquals(
            listOf("app-x86_64.apk"),
            names(candidate(options.copy(filterApkByDeviceAbi = false), releases))
        )
    }

    @Test
    fun prefersApkForDeviceToUniversal() {
        fun name(abis: List<String>, vararg names: String) = names(
            candidate(
                GitHubSourceOptions(),
                Fixtures.list(
                    Fixtures.release(
                        1, "v1",
                        *names.mapIndexed { index, it -> Fixtures.asset(index + 1L, it) }
                            .toTypedArray()
                    )
                ),
                abis = abis
            )
        ).single()
        val arm64 = listOf("arm64-v8a", "armeabi-v7a")
        assertEquals(
            "app-arm64-v8a.apk", name(arm64, "app-universal.apk", "app-arm64-v8a.apk")
        )
        assertEquals(
            "app-arm64-v8a.apk",
            name(arm64, "CHECKSUMS.txt", "app-universal.apk", "app-arm64-v8a.apk")
        )
        assertEquals(
            "app-arm64.apk", name(arm64, "sums.txt", "app-arm64.apk", "app-arm64-debug.apk")
        )
        assertEquals(
            "app-universal.apk", name(listOf("riscv64"), "sums.txt", "app-universal.apk", "b.apk")
        )
        // A release that is not about APKs for several ABIs keeps its first file.
        assertEquals("a.zip", name(arm64, "a.zip", "app.apk"))
        for (x64 in listOf("app-x86_64.apk", "app-x86-64.apk", "app-x64.apk")) {
            assertEquals("app-x86.apk", name(listOf("x86"), x64, "app-x86.apk"))
            assertEquals("app-x86.apk", name(listOf("x86"), "app-x86.apk", x64))
            assertEquals(x64, name(listOf("x86_64", "x86"), "app-x86.apk", x64))
        }
    }

    @Test
    fun listsOtherApks() {
        val releases = Fixtures.list(
            Fixtures.release(
                1, "v1", Fixtures.asset(1, "app-arm64.apk"), Fixtures.asset(2, "app-x86_64.apk"),
                Fixtures.asset(3, "sums.txt"), Fixtures.asset(4, "app-armv7.apk")
            )
        )
        // The filter is about this device.
        for (filter in listOf(null, "arm64")) {
            val candidate = candidate(GitHubSourceOptions(assetFilterRegEx = filter), releases)
            assertEquals(listOf("app-arm64.apk"), names(candidate))
            assertEquals(
                listOf("app-x86_64.apk", "app-armv7.apk"), candidate.otherApks.map { it.name }
            )
        }
        assertTrue(
            candidate(GitHubSourceOptions(), Fixtures.list(Fixtures.release(1, "v1", apk)))
                .otherApks.isEmpty()
        )
    }

    @Test
    fun fallsBackToTags() {
        val tags = """[{"name":"v1.9","zipball_url":"https://api.github.com/repos/o/r/zipball/v1.9",
            "tarball_url":"t","commit":{"sha":"a"}},{"name":"v1.10","zipball_url":"z",
            "tarball_url":"https://api.github.com/repos/o/r/tarball/v1.10"}]"""
        assertThrows(GitHubException.NoReleases::class.java) {
            candidate(GitHubSourceOptions(), "[]", tags = tags)
        }
        val tracked = candidate(GitHubSourceOptions(trackOnly = true), "[]", tags = tags)
        assertEquals("v1.10", tracked.version)
        assertTrue(tracked.assets.isEmpty())
        assertEquals(
            listOf("r-v1.10.zip"),
            names(candidate(GitHubSourceOptions(trackOnly = true, includeZips = true), "[]", tags = tags))
        )
    }

    @Test
    fun includesSourceArchives() {
        val releases = Fixtures.list(Fixtures.release(1, "rel/1.0"))
        val candidate = candidate(
            GitHubSourceOptions(
                includeZips = true, includeTarballs = true, downloadAllMatchingAssets = true
            ),
            releases
        )
        assertEquals(listOf("r-rel_1.0.zip", "r-rel_1.0.tar.gz"), names(candidate))
    }

    @Test
    fun sortsReleases() {
        // As GitHub returns them. The highest version is neither the last published nor the first.
        val releases = Fixtures.list(
            Fixtures.release(1, "v1.9.0", apk, publishedAt = "2026-03-01T00:00:00Z"),
            Fixtures.release(2, "v1.10.0", apk, publishedAt = "2026-02-01T00:00:00Z"),
            Fixtures.release(3, "v1.2.0", apk, publishedAt = "2026-04-01T00:00:00Z"),
            Fixtures.release(4, "zeta", apk, publishedAt = "2026-01-01T00:00:00Z")
        )
        fun version(method: String) =
            candidate(GitHubSourceOptions(sortMethodChoice = method), releases).version
        assertEquals("v1.2.0", version(GitHubSourceOptions.SORT_DATE))
        assertEquals("v1.9.0", version(GitHubSourceOptions.SORT_NONE))
        assertEquals("zeta", version(GitHubSourceOptions.SORT_NAME))
        assertEquals("zeta", version(GitHubSourceOptions.SORT_SMARTNAME))
        assertEquals("v1.10.0", version(GitHubSourceOptions.SORT_SMARTNAME_DATE_FALLBACK))
    }

    @Test
    fun choosesNewestOfSameStandardVersion() {
        // The releases of NC itself, as GitHub returns them.
        val releases = listOf(
            Fixtures.release(7, "nc-v0.7.5.v7", apk, publishedAt = "2026-12-22T20:18:56Z"),
            Fixtures.release(6, "nc-v0.7.5.v6", apk, publishedAt = "2026-12-21T19:03:00Z"),
            Fixtures.release(2, "nc-v0.7.5.v2", apk, publishedAt = "2026-12-16T19:44:30Z"),
            Fixtures.release(1, "nc-v0.7.5", apk, publishedAt = "2026-12-16T18:51:02Z")
        )
        for (method in listOf(
            GitHubSourceOptions.SORT_SMARTNAME_DATE_FALLBACK, GitHubSourceOptions.SORT_SMARTNAME
        )) {
            val options = GitHubSourceOptions(sortMethodChoice = method)
            for (list in listOf(releases, releases.reversed())) {
                assertEquals(
                    method, "nc-v0.7.5.v7",
                    candidate(options, Fixtures.list(*list.toTypedArray())).version
                )
            }
            // Published at the same time: the first listed.
            assertEquals(
                method, "v1.0-b",
                candidate(
                    options,
                    Fixtures.list(
                        Fixtures.release(2, "v1.0-b", apk), Fixtures.release(1, "v1.0-a", apk)
                    )
                ).version
            )
        }
    }

    @Test
    fun usesAssetDate() {
        val releases = Fixtures.list(
            Fixtures.release(
                1, "a", Fixtures.asset(1, "a", updatedAt = "2026-05-01T00:00:00Z"),
                publishedAt = "2026-01-01T00:00:00Z"
            ),
            Fixtures.release(2, "b", Fixtures.asset(2, "b"), publishedAt = "2026-02-01T00:00:00Z")
        )
        val options = GitHubSourceOptions(sortMethodChoice = GitHubSourceOptions.SORT_DATE)
        assertEquals("b", candidate(options, releases).version)
        assertEquals(
            "a", candidate(options.copy(useLatestAssetDateAsReleaseDate = true), releases).version
        )
    }

    @Test
    fun verifiesLatestTag() {
        val latest = Fixtures.release(1, "v1.0", apk)
        val releases = Fixtures.list(Fixtures.release(2, "v2.0", apk), latest)
        val options = GitHubSourceOptions(verifyLatestTag = true)
        assertEquals("v1.0", candidate(options, releases, latest.toString()).version)
        assertEquals("v2.0", candidate(options, releases, null).version)
        // Also when it is not among the releases listed.
        assertEquals(
            "v1.0",
            candidate(
                options, Fixtures.list(Fixtures.release(2, "v2.0", apk)), latest.toString()
            ).version
        )
    }

    @Test
    fun comparesAlphaNumerically() {
        assertTrue(VersionComparator.compareAlphaNumeric("1.10", "1.9") > 0)
        assertTrue(VersionComparator.compareAlphaNumeric("1.2", "1.2.1") < 0)
        assertEquals(0, VersionComparator.compareAlphaNumeric("v1", "v1"))
        assertTrue(VersionComparator.compareAlphaNumeric("1", "a") > 0)
    }

    @Test
    fun rejectsUnsafeFileNames() {
        for (name in listOf(
            "../../evil.apk", "dir/file.bin", "..", ".", "", " ", "a\\b", "a\u0000b", "x".repeat(300)
        )) {
            assertThrows(name, GitHubException.UnsafeFileName::class.java) {
                SafeFileNames.requireSafe(name)
            }
        }
        assertEquals("a_b.apk", SafeFileNames.requireSafe("a:b.apk"))
        assertEquals("_.._x", SafeFileNames.fromTag("/../x"))
        assertEquals("release", SafeFileNames.fromTag(".."))
    }

    @Test
    fun optionsSurviveJson() {
        val options = GitHubSourceOptions(
            includePrereleases = true, fallbackToOlderReleases = false, trackOnly = true,
            assetFilterRegEx = "\\.apk$", sortMethodChoice = GitHubSourceOptions.SORT_NAME,
            filterApkByDeviceAbi = false, includeTarballs = true
        )
        assertEquals(options, GitHubSourceOptions.fromJson(JSONObject(options.toJson().toString())))
        assertEquals(GitHubSourceOptions(), GitHubSourceOptions.fromJson(JSONObject()))
    }

    @Test
    fun upstreamStateMatchesDocumentation() {
        val file = listOf("../docs", "docs").map { File(it, "obtainium-sync/UPSTREAM_STATE.json") }
            .first { it.exists() }
        val json = JSONObject(file.readText())
        assertEquals(ObtainiumUpstream.SYNCED_TAG, json.getString("syncedTag"))
        assertEquals(ObtainiumUpstream.SYNCED_COMMIT_SHA, json.getString("syncedCommitSha"))
        assertEquals(ObtainiumUpstream.SYNCED_DATE, json.getString("syncedDate"))
    }
}
