/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.ui

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.annotation.WorkerThread
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.NcGithubSettingsActivityBinding
import me.zhanghai.android.files.nc.githubsync.data.GitHubPreferences
import me.zhanghai.android.files.nc.githubsync.data.SecretStore
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAuthHeaders
import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import me.zhanghai.android.files.nc.githubsync.engine.ObtainiumUpstream
import me.zhanghai.android.files.nc.githubsync.sync.GitHubMessages
import me.zhanghai.android.files.nc.githubsync.sync.GitHubSync
import me.zhanghai.android.files.nc.githubsync.sync.GitHubSyncScheduler
import me.zhanghai.android.files.nc.tv.TvUi
import me.zhanghai.android.files.util.showToast

/** The global token, and when repositories are checked. */
class GitHubSettingsActivity : AppActivity() {
    private lateinit var binding: NcGithubSettingsActivityBinding
    private lateinit var intervalField: ChoiceField

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(TvUi.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = NcGithubSettingsActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)

        intervalField = ChoiceField(
            this, binding.intervalEdit,
            GitHubPreferences.INTERVALS_HOURS.map {
                if (it == 0) getString(R.string.nc_github_interval_manual)
                else resources.getQuantityString(R.plurals.nc_github_interval_format, it, it)
            }
        )
        binding.upstreamText.text = getString(
            R.string.nc_github_upstream_format, ObtainiumUpstream.SYNCED_TAG,
            ObtainiumUpstream.SYNCED_DATE
        )
        binding.tokenEdit.doAfterTextChanged { binding.tokenLayout.error = null }
        binding.testButton.setOnClickListener { test() }
        binding.removeTokenButton.setOnClickListener {
            binding.tokenEdit.setText("")
            binding.removeTokenButton.isEnabled = false
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { setToken(null) }
                binding.removeTokenButton.isEnabled = true
                updateToken()
            }
        }
        binding.cancelButton.setOnClickListener { finish() }
        binding.saveButton.setOnClickListener { save() }

        if (savedInstanceState == null) {
            val preferences = GitHubSync.preferences
            intervalField.selectedIndex =
                GitHubPreferences.INTERVALS_HOURS.indexOf(preferences.intervalHours)
                    .coerceAtLeast(0)
            binding.unmeteredSwitch.isChecked = preferences.requiresUnmetered
            binding.chargingSwitch.isChecked = preferences.requiresCharging
            binding.batterySwitch.isChecked = preferences.requiresBatteryNotLow
        }
        updateToken()
    }

    private fun updateToken() {
        val hasToken = GitHubSync.secrets.has(SecretStore.GLOBAL_TOKEN)
        binding.tokenLayout.helperText =
            if (hasToken) getString(R.string.nc_github_token_saved) else null
        binding.removeTokenButton.isVisible = hasToken
    }

    @WorkerThread
    private fun setToken(token: String?) {
        if (token == null) {
            GitHubSync.secrets.remove(SecretStore.GLOBAL_TOKEN)
        } else {
            GitHubSync.secrets.set(SecretStore.GLOBAL_TOKEN, token)
        }
        GitHubSync.preferences.setRateLimitedUntil(SecretStore.GLOBAL_TOKEN, 0)
        GitHubSync.store.clearEtags()
    }

    private fun enteredToken(): String = binding.tokenEdit.text.toString().trim()

    private fun test() {
        val entered = enteredToken()
        if (entered.isNotEmpty() && !GitHubAuthHeaders.isValidToken(entered)) {
            binding.tokenLayout.error = getString(R.string.nc_github_error_bad_credentials)
            return
        }
        binding.testButton.isEnabled = false
        binding.testResultText.setText(R.string.nc_github_status_checking)
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    val token = entered.ifEmpty { GitHubSync.secrets.get(SecretStore.GLOBAL_TOKEN) }
                        ?: throw GitHubException.MissingToken()
                    val (login, rateLimit) = GitHubSync.source.testToken(token)
                    getString(
                        R.string.nc_github_test_token_result_format, login,
                        rateLimit?.remaining?.toString() ?: "?", rateLimit?.limit?.toString() ?: "?"
                    )
                } catch (e: Exception) {
                    GitHubMessages.describe(this@GitHubSettingsActivity, e)
                }
            }
            binding.testResultText.text = text
            binding.testButton.isEnabled = true
        }
    }

    private fun save() {
        val token = enteredToken()
        if (token.isNotEmpty()) {
            if (!GitHubAuthHeaders.isValidToken(token)) {
                binding.tokenLayout.error = getString(R.string.nc_github_error_bad_credentials)
                return
            }
        }
        val hours = GitHubPreferences.INTERVALS_HOURS[intervalField.selectedIndex]
        val isUnmetered = binding.unmeteredSwitch.isChecked
        val isCharging = binding.chargingSwitch.isChecked
        val isBatteryNotLow = binding.batterySwitch.isChecked
        binding.saveButton.isEnabled = false
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching {
                    if (token.isNotEmpty()) setToken(token)
                    GitHubSync.preferences.apply {
                        intervalHours = hours
                        requiresUnmetered = isUnmetered
                        requiresCharging = isCharging
                        requiresBatteryNotLow = isBatteryNotLow
                    }
                    GitHubSyncScheduler.reschedule(applicationContext)
                }.exceptionOrNull()
            }
            if (error != null) {
                error.printStackTrace()
                showToast(
                    GitHubMessages.describe(this@GitHubSettingsActivity, error), Toast.LENGTH_LONG
                )
                binding.saveButton.isEnabled = true
            } else {
                finish()
            }
        }
    }
}
