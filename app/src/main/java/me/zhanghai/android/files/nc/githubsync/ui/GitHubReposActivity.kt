/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.ui

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.NcGithubRepoItemBinding
import me.zhanghai.android.files.databinding.NcGithubReposActivityBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.nc.dualpane.DualPaneActivity
import me.zhanghai.android.files.nc.githubsync.data.GitHubConfigJson
import me.zhanghai.android.files.nc.githubsync.data.RepoEntry
import me.zhanghai.android.files.nc.githubsync.data.SecretStore
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAuthMode
import me.zhanghai.android.files.nc.githubsync.engine.GitHubRepoConfig
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSyncMode
import me.zhanghai.android.files.nc.githubsync.engine.ReleaseCandidate
import me.zhanghai.android.files.nc.githubsync.sync.AppStatus
import me.zhanghai.android.files.nc.githubsync.sync.DownloadProgress
import me.zhanghai.android.files.nc.githubsync.sync.GitHubMessages
import me.zhanghai.android.files.nc.githubsync.sync.GitHubNotifications
import me.zhanghai.android.files.nc.githubsync.sync.GitHubSync
import me.zhanghai.android.files.nc.githubsync.sync.GitHubSyncScheduler
import me.zhanghai.android.files.nc.githubsync.sync.InstalledApps
import me.zhanghai.android.files.nc.githubsync.sync.SyncAction
import me.zhanghai.android.files.nc.tv.TvUi
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.util.createInstallPackageIntent
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import java.io.IOException
import java.net.URI
import java.util.UUID

/** The followed GitHub repositories. */
class GitHubReposActivity : AppActivity() {
    private lateinit var binding: NcGithubReposActivityBinding

    private val adapter = RepoAdapter()

    private val requestNotificationsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val exportLauncher =
        registerForActivityResult(FileListActivity.CreateFileContract()) { path ->
            path?.let { export(it) }
        }

    private val importLauncher =
        registerForActivityResult(FileListActivity.OpenFileContract()) { path ->
            path?.let { import(it) }
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(TvUi.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = NcGithubReposActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.itemAnimator = null
        binding.recyclerView.adapter = adapter
        binding.addButton.setOnClickListener {
            startActivitySafe(GitHubEditActivity.createIntent(null))
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // The first access to the store reads its file.
                val entries = withContext(Dispatchers.IO) { GitHubSync.store.entries }
                entries.combine(InstalledApps.changes(applicationContext)) { list, _ ->
                    list.map {
                        it to InstalledApps.getStatus(applicationContext, GitHubSync.store, it)
                    }
                }.combine(GitHubSync.manager.progress) { list, progress ->
                    list.map { (entry, app) -> Item(entry, app, progress[entry.config.id]) }
                }.flowOn(Dispatchers.IO).collect { items ->
                    adapter.submitList(items)
                    binding.emptyText.isVisible = items.isEmpty()
                    if (items.isNotEmpty()) requestNotificationsOnce()
                }
            }
        }
    }

    private var hasRequestedNotifications = false

    private fun requestNotificationsOnce() {
        if (!hasRequestedNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasRequestedNotifications = true
            // Android itself stops asking after the user has refused.
            requestNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.nc_github_repos, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.nc_github_action_check_all -> GitHubSyncScheduler.runAllNow(this)
            R.id.nc_github_action_settings ->
                startActivitySafe(GitHubSettingsActivity::class.createIntent())
            R.id.nc_github_action_export ->
                exportLauncher.launch(Triple(JSON_MIME_TYPE, EXPORT_FILE_NAME, null))
            R.id.nc_github_action_import -> importLauncher.launch(listOf(MimeType.ANY))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun export(path: Path) {
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching {
                    val text = GitHubConfigJson.export(
                        GitHubSync.store.entries.value.map { it.config }
                    )
                    path.newOutputStream().use { it.write(text.toByteArray()) }
                }.exceptionOrNull()
            }
            showToast(
                if (error == null) getString(R.string.nc_github_exported)
                else GitHubMessages.describe(this@GitHubReposActivity, error),
                Toast.LENGTH_LONG
            )
        }
    }

    private fun import(path: Path) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = path.newInputStream().use { input ->
                        val bytes = input.readBytesAtMost(MAX_IMPORT_SIZE)
                        String(bytes, Charsets.UTF_8)
                    }
                    val existing = GitHubSync.store.entries.value.map { it.config.copy(id = "") }
                    GitHubConfigJson.import(text) { UUID.randomUUID().toString() }
                        .filter { it.copy(id = "") !in existing }
                }
            }
            val configs = result.getOrElse {
                showToast(
                    GitHubMessages.describe(this@GitHubReposActivity, it), Toast.LENGTH_LONG
                )
                return@launch
            }
            if (configs.isEmpty()) {
                showToast(R.string.nc_github_import_nothing_new, Toast.LENGTH_LONG)
                return@launch
            }
            MaterialAlertDialogBuilder(this@GitHubReposActivity)
                .setTitle(R.string.nc_github_import)
                .setMessage(
                    getString(
                        R.string.nc_github_import_message_format,
                        configs.joinToString("\n") {
                            "• ${it.fullName} → ${GitHubUi.displayPath(it.destinationUri)}"
                        }
                    )
                )
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            configs.forEach { GitHubSync.store.put(it) }
                            GitHubSyncScheduler.reschedule(applicationContext)
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun openFolder(entry: RepoEntry) {
        lifecycleScope.launch {
            val folder = withContext(Dispatchers.IO) {
                try {
                    // With a subfolder for each tag, the one of the last download.
                    val downloaded = entry.state.downloadedFileUris.firstOrNull()
                        ?.let { Paths.get(URI.create(it)).parent }
                    val destination = Paths.get(URI.create(entry.config.destinationUri))
                    listOfNotNull(downloaded, destination).firstOrNull { it.exists() }
                } catch (e: RuntimeException) {
                    e.printStackTrace()
                    null
                }
            }
            if (folder != null) {
                startActivitySafe(DualPaneActivity.createViewIntent(folder))
            } else {
                showToast(R.string.nc_github_folder_missing)
            }
        }
    }

    /** Offers the APKs of the last release that are not for this device. */
    private fun chooseOtherApks(config: GitHubRepoConfig) {
        val loadingDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.nc_github_other_apks_title)
            .setMessage(R.string.nc_github_status_checking)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        val job = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { GitHubSync.manager.getCandidate(config) }
            }
            loadingDialog.setOnDismissListener(null)
            loadingDialog.dismiss()
            result.onSuccess { showOtherApks(config, it) }.onFailure {
                showToast(
                    GitHubMessages.describe(this@GitHubReposActivity, it), Toast.LENGTH_LONG
                )
            }
        }
        loadingDialog.setOnDismissListener { job.cancel() }
        loadingDialog.show()
    }

    private fun showOtherApks(config: GitHubRepoConfig, candidate: ReleaseCandidate) {
        val apks = candidate.otherApks
        if (apks.isEmpty()) {
            showToast(R.string.nc_github_other_apks_none, Toast.LENGTH_LONG)
            return
        }
        val isChecked = BooleanArray(apks.size)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.nc_github_other_apks_title) + " · " + candidate.version)
            .setMultiChoiceItems(
                apks.map { apk ->
                    apk.name + apk.size?.let { "\n" + Formatter.formatShortFileSize(this, it) }
                        .orEmpty()
                }.toTypedArray(), isChecked
            ) { dialog, index, checked ->
                isChecked[index] = checked
                (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled =
                    isChecked.any { it }
            }
            .setPositiveButton(R.string.nc_github_download) { _, _ ->
                GitHubSyncScheduler.downloadOtherApks(
                    applicationContext, config.id,
                    apks.filterIndexed { index, _ -> isChecked[index] }.map { it.name }
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
    }

    private fun confirmDelete(entry: RepoEntry) {
        MaterialAlertDialogBuilder(this)
            .setTitle(entry.config.fullName)
            .setMessage(R.string.nc_github_delete_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                val id = entry.config.id
                GitHubSync.manager.cancel(id)
                GitHubNotifications.cancelAll(id)
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        GitHubSync.store.remove(id)
                        GitHubSync.secrets.remove(SecretStore.repoToken(id))
                        GitHubSyncScheduler.reschedule(applicationContext)
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private data class Item(
        val entry: RepoEntry,
        val app: AppStatus?,
        val progress: DownloadProgress?
    )

    private class RepoViewHolder(val binding: NcGithubRepoItemBinding) :
        RecyclerView.ViewHolder(binding.root)

    private inner class RepoAdapter : ListAdapter<Item, RepoViewHolder>(
        object : DiffUtil.ItemCallback<Item>() {
            override fun areItemsTheSame(oldItem: Item, newItem: Item): Boolean =
                oldItem.entry.config.id == newItem.entry.config.id

            override fun areContentsTheSame(oldItem: Item, newItem: Item): Boolean =
                oldItem == newItem

            // Keeps the view, and with it the focus of a remote, while progress changes.
            override fun getChangePayload(oldItem: Item, newItem: Item): Any = Unit
        }
    ) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RepoViewHolder =
            RepoViewHolder(
                NcGithubRepoItemBinding.inflate(parent.context.layoutInflater, parent, false)
            )

        override fun onBindViewHolder(holder: RepoViewHolder, position: Int) {
            val item = getItem(position)
            val entry = item.entry
            val config = entry.config
            val state = entry.state
            val progress = item.progress
            val context = this@GitHubReposActivity
            val binding = holder.binding

            binding.nameText.text = config.fullName
            binding.lockImage.isVisible = config.isPrivate ||
                config.authMode == GitHubAuthMode.CUSTOM
            val none = getString(R.string.nc_github_version_none)
            binding.versionText.text = listOfNotNull(
                getString(R.string.nc_github_latest_format, state.availableVersion ?: none),
                getString(
                    R.string.nc_github_downloaded_version_format, state.downloadedVersion ?: none
                ),
                item.app?.let {
                    getString(
                        R.string.nc_github_installed_format,
                        it.installedVersion ?: getString(R.string.nc_github_not_installed)
                    )
                }
            ).joinToString("\n")
            binding.checkedText.text = getString(
                R.string.nc_github_last_checked_format,
                if (state.lastCheckedAt == 0L) {
                    getString(R.string.nc_github_never)
                } else {
                    DateUtils.getRelativeTimeSpanString(state.lastCheckedAt)
                }
            )
            binding.statusText.text = when {
                progress != null -> listOf(
                    progress.fileName, GitHubNotifications.formatProgress(context, progress)
                ).filter { it.isNotEmpty() }.joinToString("\n")
                state.lastError != null ->
                    getString(R.string.nc_github_status_error_format, state.lastError)
                state.hasUpdate -> getString(R.string.nc_github_status_update)
                item.app?.apkToInstall != null -> getString(
                    if (item.app.installedVersion == null) {
                        R.string.nc_github_status_not_installed
                    } else {
                        R.string.nc_github_status_update_not_installed
                    }
                )
                config.syncMode == GitHubSyncMode.DISABLED ->
                    getString(R.string.nc_github_status_paused)
                state.lastCheckedAt == 0L -> getString(R.string.nc_github_status_new)
                else -> getString(R.string.nc_github_status_up_to_date)
            }
            binding.progress.isVisible = progress != null
            binding.progress.isIndeterminate = progress?.percent == null
            binding.progress.progress = progress?.percent ?: 0

            binding.cancelButton.isVisible = progress != null
            binding.checkButton.isVisible = progress == null
            // Takes the place of the download, which stays in the menu. Before Android 7 the
            // installer cannot read from NC.
            val apkToInstall = item.app?.apkToInstall?.takeIf {
                !state.hasUpdate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
            }
            binding.installButton.isVisible = progress == null && apkToInstall != null
            binding.installButton.setText(
                if (item.app?.installedVersion == null) {
                    R.string.nc_github_install
                } else {
                    R.string.nc_github_update
                }
            )
            binding.installButton.setOnClickListener {
                // Android asks before it installs.
                apkToInstall?.let {
                    startActivitySafe(it.fileProviderUri.createInstallPackageIntent())
                }
            }
            binding.downloadButton.isVisible = progress == null && apkToInstall == null
            binding.cancelButton.setOnClickListener { GitHubSync.manager.cancel(config.id) }
            binding.checkButton.setOnClickListener {
                GitHubSyncScheduler.runNow(context, config.id, SyncAction.SYNC)
            }
            fun download() =
                GitHubSyncScheduler.runNow(context, config.id, SyncAction.DOWNLOAD)
            binding.downloadButton.setOnClickListener { download() }
            binding.folderButton.setOnClickListener { openFolder(entry) }
            fun edit() = startActivitySafe(GitHubEditActivity.createIntent(config.id))
            binding.root.setOnClickListener { edit() }
            binding.menuButton.setOnClickListener { view ->
                PopupMenu(context, view).apply {
                    if (binding.installButton.isVisible) {
                        menu.add(R.string.nc_github_download).setOnMenuItemClickListener {
                            download()
                            true
                        }
                    }
                    if (state.hasOtherApks != false && progress == null) {
                        menu.add(R.string.nc_github_other_apks).setOnMenuItemClickListener {
                            chooseOtherApks(config)
                            true
                        }
                    }
                    menu.add(R.string.nc_github_edit).setOnMenuItemClickListener {
                        edit()
                        true
                    }
                    menu.add(R.string.delete).setOnMenuItemClickListener {
                        confirmDelete(entry)
                        true
                    }
                    show()
                }
            }
        }
    }

    companion object {
        private const val EXPORT_FILE_NAME = "nc-github-downloads.json"
        private const val MAX_IMPORT_SIZE = 4 * 1024 * 1024
        private val JSON_MIME_TYPE = "application/json".asMimeType()
    }
}
