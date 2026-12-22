/*
 * nc fork: the About screen of NC.
 */

package me.zhanghai.android.files.nc.about

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.add
import androidx.fragment.app.commit
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.NcAboutFragmentBinding
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.startActivitySafe

/** Opened from "About" in the drawer instead of upstream's AboutActivity. */
class NcAboutActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        if (savedInstanceState == null) {
            supportFragmentManager.commit { add<NcAboutFragment>(android.R.id.content) }
        }
    }
}

/**
 * NC, its version and repository, its licenses (NC's and Material Files'), and the project it is
 * a fork of.
 */
class NcAboutFragment : Fragment() {
    private lateinit var binding: NcAboutFragmentBinding

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        NcAboutFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        binding.pdfVersionText.text =
            getString(R.string.nc_pdf_version_format, BuildConfig.NC_ANDROIDX_PDF_VERSION)
        binding.gitHubLayout.setOnClickListener {
            startActivitySafe(GITHUB_URI.createViewIntent())
        }
        binding.licensesLayout.setOnClickListener { NcLicensesDialogFragment.show(this) }
        binding.upstreamGitHubLayout.setOnClickListener {
            startActivitySafe(UPSTREAM_GITHUB_URI.createViewIntent())
        }
    }

    companion object {
        private val GITHUB_URI = Uri.parse("https://github.com/selvent12/MaterialFiles-nc")
        private val UPSTREAM_GITHUB_URI = Uri.parse("https://github.com/zhanghai/MaterialFiles")
    }
}
