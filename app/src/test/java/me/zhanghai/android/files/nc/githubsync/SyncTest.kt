/*
 * nc fork: GitHub Downloads tests: HTTP, downloads, tokens and the state of repositories.
 */

package me.zhanghai.android.files.nc.githubsync

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.zhanghai.android.files.nc.githubsync.data.AssetDownloader
import me.zhanghai.android.files.nc.githubsync.data.GitHubConfigJson
import me.zhanghai.android.files.nc.githubsync.data.GitHubHostPolicy
import me.zhanghai.android.files.nc.githubsync.data.GitHubRepoStore
import me.zhanghai.android.files.nc.githubsync.data.SecretStore
import me.zhanghai.android.files.nc.githubsync.data.UrlConnectionGitHubHttpClient
import me.zhanghai.android.files.nc.githubsync.data.toHex
import me.zhanghai.android.files.nc.githubsync.engine.FileConflictPolicy
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAuthMode
import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import me.zhanghai.android.files.nc.githubsync.engine.GitHubReleaseSource
import me.zhanghai.android.files.nc.githubsync.engine.GitHubRepoConfig
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSyncMode
import me.zhanghai.android.files.nc.githubsync.engine.SyncResult
import me.zhanghai.android.files.nc.githubsync.sync.DownloadProgress
import me.zhanghai.android.files.nc.githubsync.sync.GitHubSyncManager
import me.zhanghai.android.files.nc.githubsync.sync.InstalledApps
import me.zhanghai.android.files.nc.githubsync.sync.SyncAction
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

private const val TOKEN = "github_pat_secret123"

class SyncTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val content = ByteArray(300_000) { (it * 31).toByte() }
    private val digest = "sha256:" + AssetDownloader.sha256().digest(content).toHex()
    private val storage = MemoryStorage()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val secrets = SecretStore(storage) { key }
    private val store by lazy { GitHubRepoStore(File(folder.root, "state/repositories.json")) }
    private val target by lazy { File(folder.root, "target") }
    private val cache by lazy { File(folder.root, "cache") }
    private var server: TestServer? = null
    private lateinit var manager: GitHubSyncManager

    private fun start(handler: (TestServer, Request) -> Response): TestServer {
        lateinit var server: TestServer
        server = TestServer { handler(server, it) }
        this.server = server
        val source = GitHubReleaseSource(
            UrlConnectionGitHubHttpClient("Test", TestHostPolicy), listOf("arm64-v8a"), server.api
        )
        manager = GitHubSyncManager(
            store, secrets, storage, source, AssetDownloader(cache),
            { FileTargetDirectory(target) }, { it.toString() },
            { if (it.length() == content.size.toLong()) "com.example" else null }
        )
        return server
    }

    @After
    fun stop() {
        server?.close()
    }

    private fun addRepo(
        isPrivate: Boolean = false,
        authMode: GitHubAuthMode = GitHubAuthMode.GLOBAL,
        syncMode: GitHubSyncMode = GitHubSyncMode.AUTO_DOWNLOAD,
        policy: FileConflictPolicy = FileConflictPolicy.OVERWRITE
    ) = store.put(
        GitHubRepoConfig(
            "id", "https://github.com/o/r", isPrivate, authMode, "file:///target", syncMode, policy
        )
    )

    private fun sync(action: SyncAction = SyncAction.SYNC): SyncResult =
        runBlocking { manager.sync("id", action) }

    private val state
        get() = store.get("id")!!.state

    private fun releases(
        server: TestServer,
        digest: String? = this.digest,
        name: String = "app.apk"
    ) = Fixtures.list(
        Fixtures.release(1, "v1", Fixtures.asset(7, name, server, content, digest))
    )

    /** Like GitHub: the asset API redirects to the CDN, which refuses any Authorization. */
    private fun gitHub(server: TestServer, request: Request, needsToken: Boolean): Response {
        val isAuthorized = request.header("Authorization") == "Bearer $TOKEN"
        return when {
            request.host == "127.0.0.1" -> when {
                request.header("Authorization") != null -> Response(400)
                needsToken && request.path.startsWith("/o/r/") -> Response(404)
                else -> Response(200, content)
            }
            needsToken && !isAuthorized -> Response(404)
            request.path.contains("/releases/assets/") -> Response(
                302, ByteArray(0), mapOf("Location" to "${server.cdn}/signed?sig=x")
            )
            else -> Response(200, releases(server))
        }
    }

    private fun assertDownloaded(file: File = File(target, "app.apk")) {
        assertArrayEquals(content, file.readBytes())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test
    fun downloadsFromPublicRepositoryWithoutToken() {
        val server = start { server, request -> gitHub(server, request, false) }
        addRepo()
        assertTrue(sync() is SyncResult.Downloaded)
        assertDownloaded()
        assertEquals("v1", state.downloadedVersion)
        assertEquals("com.example", state.packageName)
        assertEquals("/o/r/releases/download/app.apk", server.requests.last().path)
        assertTrue(server.requests.all { it.header("Authorization") == null })
        // Already there: no second download.
        val count = server.requests.size
        assertTrue(sync() is SyncResult.UpToDate)
        assertEquals(count + 1, server.requests.size)
    }

    @Test
    fun downloadsOtherApksWithoutChangingState() {
        start { server, request ->
            if (request.path.contains("releases?")) {
                Response(
                    200, Fixtures.list(
                        Fixtures.release(
                            1, "v1", Fixtures.asset(7, "app-arm64.apk", server, content, digest),
                            Fixtures.asset(8, "app-x86_64.apk", server, content, digest),
                            Fixtures.asset(9, "app-armv7.apk", server, content, digest)
                        )
                    )
                )
            } else {
                Response(200, content)
            }
        }
        addRepo()
        fun syncOther(name: String) =
            runBlocking { manager.sync("id", SyncAction.DOWNLOAD, setOf(name)) }
        // Before the one for this device: still not downloaded for it.
        val result = syncOther("app-x86_64.apk") as SyncResult.Downloaded
        assertFalse(result.isForThisDevice)
        assertDownloaded(File(target, "app-x86_64.apk"))
        assertEquals(listOf("app-x86_64.apk"), target.list()!!.toList())
        assertTrue(state.hasUpdate)
        assertNull(state.packageName)
        assertEquals(true, state.hasOtherApks)

        assertTrue(sync() is SyncResult.Downloaded)
        assertDownloaded(File(target, "app-arm64.apk"))
        val oldState = state
        syncOther("app-armv7.apk")
        assertDownloaded(File(target, "app-armv7.apk"))
        assertEquals(oldState.copy(lastCheckedAt = state.lastCheckedAt), state)
        assertTrue((syncOther("gone.apk") as SyncResult.Failed).error is GitHubException.NoReleases)
    }

    @Test
    fun downloadsFromPrivateRepositoryWithoutLeakingToken() {
        val server = start { server, request -> gitHub(server, request, true) }
        secrets.set(SecretStore.GLOBAL_TOKEN, TOKEN)
        addRepo(isPrivate = true)
        assertTrue(sync() is SyncResult.Downloaded)
        assertDownloaded()
        val (list, asset, cdn) = server.requests
        assertEquals("Bearer $TOKEN", list.header("Authorization"))
        assertEquals("2022-11-28", list.header("X-GitHub-Api-Version"))
        assertEquals("/repos/o/r/releases/assets/7", asset.path)
        assertEquals("application/octet-stream", asset.header("Accept"))
        assertEquals("Bearer $TOKEN", asset.header("Authorization"))
        assertEquals("127.0.0.1", cdn.host)
        assertNull(cdn.header("Authorization"))
        assertEquals("*/*", cdn.header("Accept"))
    }

    @Test
    fun reportsErrorsOfPrivateRepositoryWithoutAnonymousFallback() {
        for ((status, type) in listOf(
            401 to GitHubException.BadCredentials::class, 403 to GitHubException.Forbidden::class,
            404 to GitHubException.NotFound::class
        )) {
            val server = start { _, _ -> Response(status, """{"message":"No"}""") }
            secrets.set(SecretStore.repoToken("id"), TOKEN)
            addRepo(isPrivate = true, authMode = GitHubAuthMode.CUSTOM)
            val result = sync() as SyncResult.Failed
            assertEquals(type, result.error::class)
            assertFalse(result.error.toString().contains(TOKEN))
            assertEquals(1, server.requests.size)
            server.close()
        }
    }

    @Test
    fun retriesPublicRepositoryWithoutRejectedToken() {
        for (status in listOf(401, 403)) {
            val server = start { server, request ->
                if (request.header("Authorization") != null) {
                    Response(status, """{"message":"Bad credentials"}""")
                } else {
                    gitHub(server, request, false)
                }
            }
            secrets.set(SecretStore.GLOBAL_TOKEN, TOKEN)
            addRepo()
            assertTrue(sync(SyncAction.DOWNLOAD) is SyncResult.Downloaded)
            assertDownloaded()
            server.close()
        }
    }

    @Test
    fun doesNotIgnoreMissingToken() {
        val server = start { server, request -> gitHub(server, request, false) }
        addRepo(authMode = GitHubAuthMode.CUSTOM)
        assertTrue((sync() as SyncResult.Failed).error is GitHubException.MissingToken)
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun usesEtag() {
        val server = start { server, request ->
            when {
                request.header("If-None-Match") == "\"abc\"" -> Response(304)
                request.path.contains("releases?") ->
                    Response(200, releases(server), mapOf("ETag" to "\"abc\""))
                else -> gitHub(server, request, false)
            }
        }
        addRepo()
        assertTrue(sync() is SyncResult.Downloaded)
        val count = server.requests.size
        assertTrue(sync() is SyncResult.UpToDate)
        assertEquals(count + 1, server.requests.size)
        // Asked for explicitly, it is downloaded again.
        assertTrue(sync(SyncAction.DOWNLOAD) is SyncResult.Downloaded)
        // Other options may choose another file of the same release.
        store.put(store.get("id")!!.config.copy(conflictPolicy = FileConflictPolicy.KEEP_BOTH))
        assertEquals(0L, state.lastCheckedAt)
        assertEquals("v1", state.downloadedVersion)
        assertNull(state.etag)
    }

    @Test
    fun forgetsEtagsOfOlderSelection() {
        addRepo()
        store.updateState("id") { it.copy(availableVersion = "v1", etag = "\"abc\"") }
        val file = File(folder.root, "state/repositories.json")
        assertEquals("\"abc\"", GitHubRepoStore(file).get("id")!!.state.etag)
        // As written before there was a selection version.
        val json = JSONObject(file.readText())
        json.remove("selectionVersion")
        file.writeText(json.toString())
        val oldState = GitHubRepoStore(file).get("id")!!.state
        assertNull(oldState.etag)
        assertEquals("v1", oldState.availableVersion)
    }

    @Test
    fun doesNotKeepEtagOfFailedDownload() {
        start { server, request ->
            if (request.path.contains("releases?")) {
                Response(200, releases(server), mapOf("ETag" to "\"abc\""))
            } else {
                Response(500)
            }
        }
        addRepo()
        assertTrue(sync() is SyncResult.Failed)
        assertNull(state.etag)
        assertNull(state.downloadedIdentity)
        assertTrue(state.hasUpdate)
    }

    @Test
    fun reportsRateLimitAndWaits() {
        val resetAt = System.currentTimeMillis() / 1000 + 1000
        for (status in listOf(403, 429)) {
            val server = start { _, _ ->
                Response(
                    status, """{"message":"API rate limit exceeded"}""",
                    mapOf("X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "$resetAt")
                )
            }
            storage.setRateLimitedUntil("none", 0)
            addRepo()
            assertEquals(SyncResult.RateLimited(resetAt), sync())
            assertEquals(SyncResult.RateLimited(resetAt), sync())
            assertEquals(1, server.requests.size)
            server.close()
        }
    }

    @Test
    fun onlyNotifiesOnce() {
        start { server, request -> gitHub(server, request, false) }
        addRepo(syncMode = GitHubSyncMode.NOTIFY_ONLY)
        assertTrue((sync() as SyncResult.UpdateAvailable).isNew)
        assertFalse((sync() as SyncResult.UpdateAvailable).isNew)
        assertFalse(target.exists())
        assertTrue(state.hasUpdate)
    }

    @Test
    fun rejectsWrongDigest() {
        start { server, request ->
            if (request.path.contains("releases?")) {
                Response(200, releases(server, "sha256:" + "0".repeat(64)))
            } else {
                Response(200, content)
            }
        }
        target.mkdirs()
        val file = File(target, "app.apk").apply { writeText("old") }
        addRepo()
        assertTrue((sync() as SyncResult.Failed).error is GitHubException.IntegrityCheckFailed)
        assertEquals("old", file.readText())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test
    fun rejectsUnsafeAssetName() {
        val server = start { server, request ->
            if (request.path.contains("releases?")) {
                Response(200, releases(server, name = "../../evil.apk"))
            } else {
                Response(200, content)
            }
        }
        addRepo()
        assertTrue((sync() as SyncResult.Failed).error is GitHubException.UnsafeFileName)
        assertEquals(1, server.requests.size)
        assertFalse(File(folder.root.parentFile, "evil.apk").exists())
    }

    @Test
    fun resumesInterruptedDownload() {
        val server = start { server, request ->
            val range = request.header("Range")
            when {
                request.path.contains("releases?") -> Response(200, releases(server))
                range == null -> Response(200, content, bytesSent = 100_000)
                else -> {
                    val start = range.removePrefix("bytes=").removeSuffix("-").toInt()
                    Response(
                        206, content.copyOfRange(start, content.size),
                        mapOf("Content-Range" to "bytes $start-${content.size - 1}/${content.size}")
                    )
                }
            }
        }
        addRepo()
        assertTrue(sync() is SyncResult.Failed)
        assertFalse(File(target, "app.apk").exists())
        assertEquals(1, cache.listFiles()!!.size)
        assertTrue(sync() is SyncResult.Downloaded)
        assertDownloaded()
        assertTrue(server.requests.last().header("Range")!!.startsWith("bytes="))
    }

    @Test
    fun restartsWhenServerIgnoresRange() {
        var isFirst = true
        start { server, request ->
            when {
                request.path.contains("releases?") -> Response(200, releases(server))
                isFirst -> Response(200, content, bytesSent = 100_000).also { isFirst = false }
                else -> Response(200, content)
            }
        }
        addRepo()
        assertTrue(sync() is SyncResult.Failed)
        assertTrue(sync() is SyncResult.Downloaded)
        assertDownloaded()
    }

    @Test
    fun cancelDeletesPartialFile() {
        val release = CountDownLatch(1)
        start { server, request ->
            if (request.path.contains("releases?")) {
                Response(200, releases(server))
            } else {
                release.await(10, TimeUnit.SECONDS)
                Response(200, content)
            }
        }
        addRepo()
        runBlocking {
            val result = async { manager.sync("id", SyncAction.SYNC) }
            manager.progress.first { it["id"]?.status == DownloadProgress.Status.CHECKING }
            manager.cancel("id")
            release.countDown()
            assertEquals(SyncResult.Cancelled, result.await())
        }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        assertFalse(File(target, "app.apk").exists())
        assertTrue(manager.progress.value.isEmpty())
        // The next one is not affected.
        assertTrue(sync() is SyncResult.Downloaded)
    }

    /**
     * Without waiting for the timeout of 30 seconds. Only the request: once the body is being read,
     * the disconnect() of the JDK waits for the read, unlike that of Android.
     */
    @Test
    fun cancelAbortsStalledRequest() {
        val release = CountDownLatch(1)
        start { _, _ ->
            release.await(20, TimeUnit.SECONDS)
            Response(500)
        }
        addRepo()
        runBlocking {
            val result = async { manager.sync("id", SyncAction.SYNC) }
            manager.progress.first { it["id"]?.status == DownloadProgress.Status.CHECKING }
            delay(500)
            manager.cancel("id")
            assertEquals(SyncResult.Cancelled, withTimeout(5000) { result.await() })
        }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        assertNull(state.lastError)
        release.countDown()
    }

    @Test
    fun appliesConflictPolicies() {
        start { server, request -> gitHub(server, request, false) }
        target.mkdirs()
        val file = File(target, "app.apk").apply { writeText("old") }

        addRepo(policy = FileConflictPolicy.KEEP_BOTH)
        sync(SyncAction.DOWNLOAD)
        assertEquals("old", file.readText())
        assertDownloaded(File(target, "app (1).apk"))

        addRepo(policy = FileConflictPolicy.SUBFOLDER_BY_TAG)
        sync(SyncAction.DOWNLOAD)
        assertDownloaded(File(target, "v1/app.apk"))

        // Another content under the same name is not lost.
        addRepo(policy = FileConflictPolicy.SKIP_IF_EXISTS)
        sync(SyncAction.DOWNLOAD)
        assertEquals("old", file.readText())
        assertDownloaded(File(target, "app (2).apk"))

        addRepo(policy = FileConflictPolicy.OVERWRITE)
        sync(SyncAction.DOWNLOAD)
        assertDownloaded()

        addRepo(policy = FileConflictPolicy.SKIP_IF_EXISTS)
        val count = server!!.requests.size
        sync(SyncAction.DOWNLOAD)
        assertEquals(count + 1, server!!.requests.size)
    }

    @Test
    fun onlyGitHubHostsAreAllowed() {
        val policy = GitHubHostPolicy()
        for (url in listOf(
            "https://api.github.com/repos/o/r", "https://github.com/o/r",
            "https://codeload.github.com/o/r", "https://objects.githubusercontent.com/x",
            "https://release-assets.githubusercontent.com/x"
        )) {
            assertTrue(url, policy.isAllowed(URL(url)))
        }
        for (url in listOf(
            "http://api.github.com/", "https://evil.com/", "https://api.github.com.evil.com/",
            "https://evilgithubusercontent.com/", "https://.githubusercontent.com/",
            "https://api.github.com@evil.com/",
            "https://user@api.github.com/", "https://api.github.com:8443/", "https://192.168.1.1/"
        )) {
            assertFalse(url, policy.isAllowed(URL(url)))
        }
        assertFalse(policy.mayReceiveToken(URL("https://github.com/o/r")))
        assertThrows(GitHubException.HostNotAllowed::class.java) {
            UrlConnectionGitHubHttpClient("Test").get("https://example.com/", emptyMap())
        }
    }

    @Test
    fun removesAuthorizationInAnyCase() {
        val server = start { _, _ -> Response(200) }
        val client = UrlConnectionGitHubHttpClient("Test", TestHostPolicy)
        client.get(server.cdn, mapOf("authorization" to "Bearer $TOKEN")).close()
        assertNull(server.requests.single().header("Authorization"))
    }

    @Test
    fun refusesRedirectAwayFromGitHub() {
        start { _, _ -> Response(302, ByteArray(0), mapOf("Location" to "http://evil.invalid/")) }
        addRepo()
        assertTrue((sync() as SyncResult.Failed).error is GitHubException.HostNotAllowed)
    }

    @Test
    fun encryptsTokens() {
        secrets.set("a", TOKEN)
        val first = storage.get("a")
        assertEquals(TOKEN, secrets.get("a"))
        assertFalse(first!!.contains(TOKEN))
        secrets.set("a", TOKEN)
        assertFalse(first == storage.get("a"))
        // Moved to another name, damaged, or with another key: not usable.
        storage.set("b", first)
        assertNull(secrets.get("b"))
        storage.set("c", "zz")
        assertNull(secrets.get("c"))
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertNull(SecretStore(storage) { otherKey }.get("a"))
        secrets.remove("a")
        assertFalse(secrets.has("a"))
    }

    @Test
    fun neverWritesTokensToFiles() {
        start { server, request -> gitHub(server, request, true) }
        secrets.set(SecretStore.repoToken("id"), TOKEN)
        addRepo(isPrivate = true, authMode = GitHubAuthMode.CUSTOM)
        assertTrue(sync() is SyncResult.Downloaded)
        val export = GitHubConfigJson.export(store.entries.value.map { it.config })
        val saved = File(folder.root, "state/repositories.json").readText()
        for (text in listOf(export, saved)) {
            assertTrue(text.contains("o/r"))
            assertFalse(text.contains(TOKEN))
        }
        assertTrue(export.contains("\"hasCustomToken\": false"))
        val imported = GitHubConfigJson.import(export) { "new" }.single()
        assertEquals(store.get("id")!!.config.copy(id = "new"), imported)
    }

    @Test
    fun keepsStateAcrossRestart() {
        start { server, request -> gitHub(server, request, false) }
        addRepo()
        sync()
        val restarted = GitHubRepoStore(File(folder.root, "state/repositories.json"))
        assertEquals(store.entries.value, restarted.entries.value)
    }

    @Test
    fun recognizesUpdateOfInstalledApp() {
        assertTrue(InstalledApps.isUpdate(1, "1", 2, "2"))
        assertTrue(InstalledApps.isUpdate(1, "1", 1, "1.1"))
        assertFalse(InstalledApps.isUpdate(1, "1", 1, "1"))
        assertFalse(InstalledApps.isUpdate(2, "2", 1, "3"))
    }

    @Test
    fun setsDamagedStateAside() {
        val file = File(folder.root, "broken.json").apply { writeText("{") }
        assertTrue(GitHubRepoStore(file).entries.value.isEmpty())
        assertTrue(File(folder.root, "broken.json.bad").exists())
    }
}
