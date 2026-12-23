/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import me.zhanghai.android.files.nc.githubsync.engine.FileConflictPolicy
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAuthMode
import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import me.zhanghai.android.files.nc.githubsync.engine.GitHubRepoConfig
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSourceOptions
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSyncMode
import me.zhanghai.android.files.nc.githubsync.engine.GitHubUrlNormalizer
import me.zhanghai.android.files.nc.githubsync.engine.stringOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** What is known about a repository from the last check and the last download. */
data class RepoState(
    val lastCheckedAt: Long = 0,
    val availableVersion: String? = null,
    val availableIdentity: String? = null,
    val downloadedVersion: String? = null,
    val downloadedIdentity: String? = null,
    val downloadedFileUris: List<String> = emptyList(),
    /** Of the APK downloaded last, if any. */
    val packageName: String? = null,
    /** Whether the last release has more APKs than the chosen; null before a check. */
    val hasOtherApks: Boolean? = null,
    /** Only kept once the release it stands for has been downloaded or announced. */
    val etag: String? = null,
    val lastError: String? = null
) {
    val hasUpdate: Boolean
        get() = availableIdentity != null && availableIdentity != downloadedIdentity
}

data class RepoEntry(val config: GitHubRepoConfig, val state: RepoState = RepoState())

/** The followed repositories, in a JSON file written atomically. Tokens are not part of it. */
class GitHubRepoStore(private val file: File) {
    private val lock = Any()
    private val _entries by lazy { MutableStateFlow(load()) }
    val entries: StateFlow<List<RepoEntry>>
        get() = _entries

    fun get(id: String): RepoEntry? = entries.value.find { it.config.id == id }

    /** Adds or changes a repository. What was learnt with other settings no longer applies. */
    fun put(config: GitHubRepoConfig) = update { list ->
        val old = list.find { it.config.id == config.id }
        if (old == null) {
            list + RepoEntry(config)
        } else {
            val state = if (old.config.url == config.url) {
                old.state.copy(
                    etag = null, lastCheckedAt = 0, lastError = null, availableVersion = null,
                    availableIdentity = null, hasOtherApks = null
                )
            } else {
                RepoState()
            }
            list.map { if (it === old) RepoEntry(config, state) else it }
        }
    }

    fun remove(id: String) = update { list -> list.filter { it.config.id != id } }

    fun updateState(id: String, transform: (RepoState) -> RepoState) = update { list ->
        list.map { if (it.config.id == id) it.copy(state = transform(it.state)) else it }
    }

    /** After the global token changed. */
    fun clearEtags() = update { list ->
        list.map { it.copy(state = it.state.copy(etag = null)) }
    }

    private fun update(transform: (List<RepoEntry>) -> List<RepoEntry>) {
        synchronized(lock) {
            val entries = transform(_entries.value)
            if (entries == _entries.value) return
            save(entries)
            _entries.value = entries
        }
    }

    private fun load(): List<RepoEntry> {
        if (!file.exists()) return emptyList()
        return try {
            val root = JSONObject(file.readText())
            val array = root.getJSONArray("repositories")
            // The releases may be the same, but not the one that is chosen among them.
            val keepEtags = root.optInt("selectionVersion") == SELECTION_VERSION
            (0 until array.length()).map { index ->
                val json = array.getJSONObject(index)
                val state = stateFromJson(json.getJSONObject("state"))
                RepoEntry(
                    GitHubConfigJson.configFromJson(json, json.getString("id")),
                    if (keepEtags) state else state.copy(etag = null)
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
            // Not overwritten by the next save, in case it can be repaired.
            file.renameTo(File(file.path + ".bad"))
            emptyList()
        }
    }

    private fun save(entries: List<RepoEntry>) {
        val array = JSONArray()
        entries.forEach {
            array.put(
                GitHubConfigJson.configToJson(it.config)
                    .put("id", it.config.id)
                    .put("state", stateToJson(it.state))
            )
        }
        val temporaryFile = File(file.path + ".tmp")
        file.parentFile?.mkdirs()
        FileOutputStream(temporaryFile).use { output ->
            val root = JSONObject()
                .put("selectionVersion", SELECTION_VERSION)
                .put("repositories", array)
            output.write(root.toString().toByteArray())
            output.fd.sync()
        }
        if (!temporaryFile.renameTo(file)) {
            // Only where rename does not replace, which is not the case on Android.
            file.delete()
            if (!temporaryFile.renameTo(file)) throw IOException("Cannot write $file")
        }
    }

    private fun stateToJson(state: RepoState): JSONObject = JSONObject()
        .put("lastCheckedAt", state.lastCheckedAt)
        .put("availableVersion", state.availableVersion)
        .put("availableIdentity", state.availableIdentity)
        .put("downloadedVersion", state.downloadedVersion)
        .put("downloadedIdentity", state.downloadedIdentity)
        .put("downloadedFileUris", JSONArray(state.downloadedFileUris))
        .put("packageName", state.packageName)
        .put("hasOtherApks", state.hasOtherApks)
        .put("etag", state.etag)
        .put("lastError", state.lastError)

    private fun stateFromJson(json: JSONObject): RepoState {
        val uris = json.optJSONArray("downloadedFileUris") ?: JSONArray()
        return RepoState(
            lastCheckedAt = json.optLong("lastCheckedAt"),
            availableVersion = json.stringOrNull("availableVersion"),
            availableIdentity = json.stringOrNull("availableIdentity"),
            downloadedVersion = json.stringOrNull("downloadedVersion"),
            downloadedIdentity = json.stringOrNull("downloadedIdentity"),
            downloadedFileUris = (0 until uris.length()).map { uris.getString(it) },
            packageName = json.stringOrNull("packageName"),
            hasOtherApks =
                if (json.isNull("hasOtherApks")) null else json.optBoolean("hasOtherApks"),
            etag = json.stringOrNull("etag"),
            lastError = json.stringOrNull("lastError")
        )
    }

    companion object {
        /** To increase when the engine starts to choose another release for the same answer. */
        private const val SELECTION_VERSION = 1
    }
}

/** JSON of the configurations: for [GitHubRepoStore], and for export and import. */
object GitHubConfigJson {
    private const val FORMAT = "nc-github-downloads"

    fun configToJson(config: GitHubRepoConfig): JSONObject = JSONObject()
        .put("url", config.url)
        .put("private", config.isPrivate)
        .put("authMode", config.authMode.name)
        .put("destination", config.destinationUri)
        .put("syncMode", config.syncMode.name)
        .put("conflictPolicy", config.conflictPolicy.name)
        .put("additionalSettings", config.options.toJson())

    @Throws(GitHubException.InvalidUrl::class, JSONException::class)
    fun configFromJson(json: JSONObject, id: String): GitHubRepoConfig =
        GitHubRepoConfig(
            id = id,
            url = GitHubUrlNormalizer.standardizeUrl(json.getString("url")),
            isPrivate = json.optBoolean("private"),
            authMode = enumOrDefault(json.optString("authMode"), GitHubAuthMode.GLOBAL),
            destinationUri = json.getString("destination"),
            // Never more automatic than what the file says.
            syncMode = enumOrDefault(json.optString("syncMode"), GitHubSyncMode.DISABLED),
            conflictPolicy = enumOrDefault(
                json.optString("conflictPolicy"), FileConflictPolicy.KEEP_BOTH
            ),
            options = GitHubSourceOptions.fromJson(
                json.optJSONObject("additionalSettings") ?: JSONObject()
            )
        )

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String, default: T): T =
        enumValues<T>().find { it.name == name } ?: default

    /** Tokens are never exported; a repository with its own needs it entered again. */
    fun export(configs: List<GitHubRepoConfig>): String {
        val array = JSONArray()
        configs.forEach { array.put(configToJson(it).put("hasCustomToken", false)) }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", 1)
            .put("repositories", array)
            .toString(2)
    }

    /** @throws IOException if [text] is not such an export */
    @Throws(IOException::class)
    fun import(text: String, newId: () -> String): List<GitHubRepoConfig> =
        try {
            val json = JSONObject(text)
            if (json.optString("format") != FORMAT) throw IOException("Unknown format")
            val array = json.getJSONArray("repositories")
            (0 until array.length()).map { configFromJson(array.getJSONObject(it), newId()) }
        } catch (e: JSONException) {
            throw IOException("Unknown format", e)
        }
}
