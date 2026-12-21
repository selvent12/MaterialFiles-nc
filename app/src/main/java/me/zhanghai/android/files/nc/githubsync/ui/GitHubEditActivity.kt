/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.NcGithubEditActivityBinding
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.nc.githubsync.data.SecretStore
import me.zhanghai.android.files.nc.githubsync.engine.AssetFilter
import me.zhanghai.android.files.nc.githubsync.engine.FileConflictPolicy
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAuthHeaders
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAuthMode
import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import me.zhanghai.android.files.nc.githubsync.engine.GitHubRepoConfig
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSourceOptions
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSyncMode
import me.zhanghai.android.files.nc.githubsync.engine.GitHubUrlNormalizer
import me.zhanghai.android.files.nc.githubsync.engine.ReleaseCheck
import me.zhanghai.android.files.nc.githubsync.sync.GitHubMessages
import me.zhanghai.android.files.nc.githubsync.sync.GitHubSync
import me.zhanghai.android.files.nc.githubsync.sync.GitHubSyncScheduler
import me.zhanghai.android.files.nc.githubsync.sync.SyncAction
import me.zhanghai.android.files.nc.tv.TvUi
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.showToast
import java.net.URI
import java.util.UUID

/** Adds or edits a repository. */
class GitHubEditActivity : AppActivity() {
    private lateinit var binding: NcGithubEditActivityBinding
    private lateinit var authField: ChoiceField
    private lateinit var modeField: ChoiceField
    private lateinit var conflictField: ChoiceField
    private lateinit var sortField: ChoiceField

    private var existingConfig: GitHubRepoConfig? = null

    /** Chosen by the user; otherwise it follows the name of the repository. */
    private var chosenDestinationUri: String? = null

    private val destinationLauncher =
        registerForActivityResult(FileListActivity.OpenDirectoryContract()) { path ->
            if (path == null) return@registerForActivityResult
            if (path.fileSystem.isReadOnly) {
                showToast(R.string.nc_lan_folder_read_only)
                return@registerForActivityResult
            }
            chosenDestinationUri = path.toUri().toString()
            updateDestination()
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(TvUi.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val repoId = intent.getStringExtra(EXTRA_REPO_ID)
        existingConfig = repoId?.let { GitHubSync.store.get(it)?.config }
        if (repoId != null && existingConfig == null) {
            finish()
            return
        }

        binding = NcGithubEditActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        setTitle(if (repoId != null) R.string.nc_github_edit else R.string.nc_github_add)

        authField = ChoiceField(
            this, binding.authEdit, resources.getStringArray(R.array.nc_github_auth_entries).toList(),
            ::updateToken
        )
        modeField = ChoiceField(
            this, binding.modeEdit, resources.getStringArray(R.array.nc_github_mode_entries).toList()
        )
        conflictField = ChoiceField(
            this, binding.conflictEdit,
            resources.getStringArray(R.array.nc_github_conflict_entries).toList()
        )
        sortField = ChoiceField(
            this, binding.sortEdit, resources.getStringArray(R.array.nc_github_sort_entries).toList()
        )
        binding.urlEdit.doAfterTextChanged {
            binding.urlLayout.error = null
            updateDestination()
        }
        binding.tokenEdit.doAfterTextChanged { binding.tokenLayout.error = null }
        binding.testButton.setOnClickListener { test() }
        binding.destinationButton.setOnClickListener {
            val current = try {
                Paths.get(URI.create(currentDestinationUri()))
            } catch (_: RuntimeException) {
                null
            }
            destinationLauncher.launch(
                // The default folder is only created by the first download.
                current.takeIf { chosenDestinationUri != null }
                    ?: Paths.get(URI.create(GitHubUi.defaultDestinationUri(null))).parent
            )
        }
        binding.apkOnlyButton.setOnClickListener {
            binding.assetFilterEdit.setText(GitHubSourceOptions.APK_FILTER_PRESET)
        }
        binding.advancedButton.setOnClickListener {
            binding.advancedLayout.isVisible = !binding.advancedLayout.isVisible
        }
        binding.cancelButton.setOnClickListener { finish() }
        binding.saveButton.setOnClickListener { save() }

        if (savedInstanceState == null) {
            show(existingConfig ?: GitHubRepoConfig("", "", destinationUri = ""))
        } else {
            chosenDestinationUri = savedInstanceState.getString(STATE_DESTINATION)
            binding.advancedLayout.isVisible = savedInstanceState.getBoolean(STATE_ADVANCED)
        }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)

        // After the views have restored their state.
        if (this::binding.isInitialized) {
            updateToken()
            updateDestination()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putString(STATE_DESTINATION, chosenDestinationUri)
        outState.putBoolean(STATE_ADVANCED, binding.advancedLayout.isVisible)
    }

    private fun show(config: GitHubRepoConfig) {
        val options = config.options
        binding.urlEdit.setText(config.url)
        binding.privateSwitch.isChecked = config.isPrivate
        authField.selectedIndex = config.authMode.ordinal
        chosenDestinationUri = config.destinationUri.takeIf { it.isNotEmpty() }
        modeField.selectedIndex = config.syncMode.ordinal
        conflictField.selectedIndex = config.conflictPolicy.ordinal
        binding.assetFilterEdit.setText(options.assetFilterRegEx)
        binding.invertAssetFilterSwitch.isChecked = options.invertAssetFilter
        binding.downloadAllSwitch.isChecked = options.downloadAllMatchingAssets
        binding.abiSwitch.isChecked = options.filterApkByDeviceAbi
        binding.prereleasesSwitch.isChecked = options.includePrereleases
        binding.draftsSwitch.isChecked = options.includeDrafts
        binding.fallbackSwitch.isChecked = options.fallbackToOlderReleases
        binding.verifyLatestSwitch.isChecked = options.verifyLatestTag
        binding.trackOnlySwitch.isChecked = options.trackOnly
        binding.zipsSwitch.isChecked = options.includeZips
        binding.tarballsSwitch.isChecked = options.includeTarballs
        binding.assetDateSwitch.isChecked = options.useLatestAssetDateAsReleaseDate
        sortField.selectedIndex =
            GitHubSourceOptions.SORT_METHODS.indexOf(options.sortMethodChoice)
        binding.titleFilterEdit.setText(options.filterReleaseTitlesByRegEx)
        binding.invertTitleFilterSwitch.isChecked = options.invertReleaseTitlesFilter
        binding.notesFilterEdit.setText(options.filterReleaseNotesByRegEx)
        binding.invertNotesFilterSwitch.isChecked = options.invertReleaseNotesFilter
    }

    private fun updateToken() {
        val isCustom = GitHubAuthMode.entries[authField.selectedIndex] == GitHubAuthMode.CUSTOM
        binding.tokenLayout.isVisible = isCustom
        // The saved token itself is never shown again.
        binding.tokenLayout.helperText = if (hasSavedToken()) {
            getString(R.string.nc_github_token_saved)
        } else {
            null
        }
    }

    private fun hasSavedToken(): Boolean =
        existingConfig?.let { GitHubSync.secrets.has(SecretStore.repoToken(it.id)) } ?: false

    private fun currentDestinationUri(): String =
        chosenDestinationUri ?: GitHubUi.defaultDestinationUri(
            try {
                GitHubUrlNormalizer.fullName(
                    GitHubUrlNormalizer.standardizeUrl(binding.urlEdit.text.toString())
                ).substringAfter('/')
            } catch (_: GitHubException.InvalidUrl) {
                null
            }
        )

    private fun updateDestination() {
        binding.destinationText.text = GitHubUi.displayPath(currentDestinationUri())
    }

    /** @return null, with the errors shown, if something is not valid */
    private fun readConfig(): GitHubRepoConfig? {
        var isValid = true
        val url = try {
            GitHubUrlNormalizer.standardizeUrl(binding.urlEdit.text.toString())
        } catch (e: GitHubException.InvalidUrl) {
            binding.urlLayout.error = GitHubMessages.describe(this, e)
            isValid = false
            ""
        }
        fun regex(
            layout: com.google.android.material.textfield.TextInputLayout
        ): String? {
            val text = layout.editText!!.text.toString().takeIf { it.isNotEmpty() }
            layout.error = null
            try {
                AssetFilter.compile(text)
            } catch (e: GitHubException.InvalidRegex) {
                layout.error = GitHubMessages.describe(this, e)
                isValid = false
            }
            return text
        }
        val options = GitHubSourceOptions(
            includePrereleases = binding.prereleasesSwitch.isChecked,
            includeDrafts = binding.draftsSwitch.isChecked,
            fallbackToOlderReleases = binding.fallbackSwitch.isChecked,
            verifyLatestTag = binding.verifyLatestSwitch.isChecked,
            trackOnly = binding.trackOnlySwitch.isChecked,
            filterReleaseTitlesByRegEx = regex(binding.titleFilterLayout),
            invertReleaseTitlesFilter = binding.invertTitleFilterSwitch.isChecked,
            filterReleaseNotesByRegEx = regex(binding.notesFilterLayout),
            invertReleaseNotesFilter = binding.invertNotesFilterSwitch.isChecked,
            sortMethodChoice = GitHubSourceOptions.SORT_METHODS[sortField.selectedIndex],
            useLatestAssetDateAsReleaseDate = binding.assetDateSwitch.isChecked,
            assetFilterRegEx = regex(binding.assetFilterLayout),
            invertAssetFilter = binding.invertAssetFilterSwitch.isChecked,
            downloadAllMatchingAssets = binding.downloadAllSwitch.isChecked,
            filterApkByDeviceAbi = binding.abiSwitch.isChecked,
            includeZips = binding.zipsSwitch.isChecked,
            includeTarballs = binding.tarballsSwitch.isChecked
        )
        val authMode = GitHubAuthMode.entries[authField.selectedIndex]
        val token = enteredToken()
        if (authMode == GitHubAuthMode.CUSTOM && (if (token.isEmpty()) !hasSavedToken()
                else !GitHubAuthHeaders.isValidToken(token))) {
            binding.tokenLayout.error = getString(R.string.nc_github_error_missing_token)
            isValid = false
        }
        if (binding.titleFilterLayout.error != null || binding.notesFilterLayout.error != null) {
            binding.advancedLayout.isVisible = true
        }
        if (!isValid) return null
        return GitHubRepoConfig(
            id = existingConfig?.id ?: UUID.randomUUID().toString(),
            url = url,
            isPrivate = binding.privateSwitch.isChecked,
            authMode = authMode,
            destinationUri = currentDestinationUri(),
            syncMode = GitHubSyncMode.entries[modeField.selectedIndex],
            conflictPolicy = FileConflictPolicy.entries[conflictField.selectedIndex],
            options = options
        )
    }

    private fun enteredToken(): String = binding.tokenEdit.text.toString().trim()

    private fun test() {
        val config = readConfig() ?: return
        val token = enteredToken()
        binding.testButton.isEnabled = false
        binding.testResultText.setText(R.string.nc_github_status_checking)
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    val effectiveToken =
                        if (config.authMode == GitHubAuthMode.CUSTOM && token.isNotEmpty()) token
                        else GitHubSync.manager.getToken(config)
                    val source = GitHubSync.source
                    val isPrivate = source.isRepositoryPrivate(config, effectiveToken)
                    val access = getString(
                        if (isPrivate) R.string.nc_github_access_private
                        else R.string.nc_github_access_public
                    )
                    try {
                        val found = when (
                            val check = source.getLatestRelease(config, effectiveToken)
                        ) {
                            is ReleaseCheck.Found -> check
                            // Only an answer to an ETag, and none was sent.
                            is ReleaseCheck.NotModified -> throw GitHubException.Http(304)
                        }
                        getString(
                            R.string.nc_github_test_result_format, access,
                            found.candidate.version,
                            found.candidate.assets.joinToString { it.name }.ifEmpty { "–" },
                            found.rateLimit?.remaining?.toString() ?: "?",
                            found.rateLimit?.limit?.toString() ?: "?"
                        )
                    } catch (e: GitHubException.NoReleases) {
                        access + "\n" + GitHubMessages.describe(this@GitHubEditActivity, e)
                    }
                } catch (e: Exception) {
                    GitHubMessages.describe(this@GitHubEditActivity, e)
                }
            }
            binding.testResultText.text = text
            binding.testButton.isEnabled = true
        }
    }

    private fun save() {
        val config = readConfig() ?: return
        val token = enteredToken()
        binding.saveButton.isEnabled = false
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching {
                    val tokenName = SecretStore.repoToken(config.id)
                    if (config.authMode != GitHubAuthMode.CUSTOM) {
                        GitHubSync.secrets.remove(tokenName)
                    } else if (token.isNotEmpty()) {
                        GitHubSync.secrets.set(tokenName, token)
                        GitHubSync.preferences.setRateLimitedUntil(config.id, 0)
                    }
                    GitHubSync.store.put(config)
                    GitHubSyncScheduler.reschedule(applicationContext)
                    if (existingConfig == null) {
                        // What was just added shows its state, or downloads if set to.
                        GitHubSyncScheduler.runNow(applicationContext, config.id, SyncAction.SYNC)
                    }
                }.exceptionOrNull()
            }
            if (error != null) {
                error.printStackTrace()
                showToast(
                    GitHubMessages.describe(this@GitHubEditActivity, error), Toast.LENGTH_LONG
                )
                binding.saveButton.isEnabled = true
            } else {
                finish()
            }
        }
    }

    companion object {
        private const val EXTRA_REPO_ID = "repo_id"
        private const val STATE_DESTINATION = "destination"
        private const val STATE_ADVANCED = "advanced"

        /** @param repoId null to add a repository */
        fun createIntent(repoId: String?): Intent =
            GitHubEditActivity::class.createIntent().putExtra(EXTRA_REPO_ID, repoId)
    }
}
