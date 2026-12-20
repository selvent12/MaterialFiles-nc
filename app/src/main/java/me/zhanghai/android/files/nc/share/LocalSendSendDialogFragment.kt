/*
 * nc fork: LocalSend v2 LAN peer picker & send preparation dialog.
 */

package me.zhanghai.android.files.nc.share

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.nc.jobs.JobProgress
import me.zhanghai.android.files.nc.tv.TvUi
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show
import me.zhanghai.android.files.util.showToast
import java.net.URI

/**
 * Discovers LocalSend v2 receivers on the local network (or connects by manual IP:port),
 * negotiates `/prepare-upload`, and hands accepted uploads off to [LocalSendSendJob].
 */
class LocalSendSendDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    @Volatile
    private var sourceItems: List<SendSourceItem> = emptyList()

    @Volatile
    private var identity: LocalSendIdentity? = null

    @Volatile
    private var selfInfo: LocalSendDeviceInfo? = null

    @Volatile
    private var discovery: LocalSendDiscovery? = null

    private var latestPeers: List<LocalSendPeer> = emptyList()
    private var isBusy: Boolean = false

    private lateinit var statusProgress: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var peerListContainer: LinearLayout

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val secondaryText = context.getColorByAttr(android.R.attr.textColorSecondary)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }

        val statusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        statusProgress = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
        }
        statusText = TextView(context).apply {
            setText(R.string.nc_lan_preparing_files)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(secondaryText)
            setPadding(dp(10), 0, 0, 0)
        }
        statusRow.addView(statusProgress)
        statusRow.addView(
            statusText,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(statusRow)

        val scrollView = ScrollView(context)
        peerListContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scrollView.addView(
            peerListContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            scrollView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(260)
            )
        )

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.nc_lan_send_title)
            .setView(root)
            .setNeutralButton(R.string.nc_lan_enter_address, null)
            .setPositiveButton(R.string.nc_lan_refresh, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.setOnClickListener {
                if (!isBusy) {
                    showManualAddressDialog()
                }
            }
            dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                if (!isBusy) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        runCatching { discovery?.announceNow() }
                    }
                }
            }
        }

        if (savedInstanceState == null || identity == null) {
            initializeSession()
        }

        return dialog
    }

    override fun onDestroyView() {
        stopDiscovery()
        super.onDestroyView()
    }

    override fun onDestroy() {
        stopDiscovery()
        super.onDestroy()
    }

    private fun stopDiscovery() {
        val disc = discovery ?: return
        discovery = null
        Thread({
            runCatching { disc.stop() }
        }, "LocalSendSendDiscoveryStop").start()
    }

    private fun initializeSession() {
        val appContext = requireContext().applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val paths = args.pathUris.map { Paths.get(URI(it)) }
                val expanded = LocalSendPaths.expandSources(paths)
                if (expanded.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (isAdded) {
                            showToast(R.string.nc_lan_no_files_to_send)
                            dismissAllowingStateLoss()
                        }
                    }
                    return@launch
                }
                sourceItems = expanded
                val createdIdentity = LocalSendTls.createEphemeralIdentity()
                val alias = LocalSendUi.getDeviceAlias(appContext)
                val info = LocalSendTls.createDeviceInfo(
                    context = appContext,
                    alias = alias,
                    port = LOCALSEND_DEFAULT_PORT,
                    fingerprint = createdIdentity.fingerprint
                )
                identity = createdIdentity
                selfInfo = info

                val lanDiscovery = LocalSendDiscovery(
                    context = appContext,
                    selfInfoProvider = { info },
                    onPeersChanged = { peers ->
                        val filtered = peers.filter { it.info.fingerprint != createdIdentity.fingerprint }
                        activity?.runOnUiThread {
                            if (isAdded) {
                                latestPeers = filtered
                                renderPeers()
                            }
                        }
                    }
                )
                discovery = lanDiscovery
                lanDiscovery.start()

                withContext(Dispatchers.Main) {
                    if (isAdded && !isBusy) {
                        statusText.setText(R.string.nc_lan_searching)
                        renderPeers()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    if (isAdded) {
                        showToast(
                            getString(
                                R.string.nc_lan_error_format,
                                e.message ?: e.javaClass.simpleName
                            ),
                            Toast.LENGTH_LONG
                        )
                        dismissAllowingStateLoss()
                    }
                }
            }
        }
    }

    private fun renderPeers() {
        if (!this::peerListContainer.isInitialized || !isAdded) {
            return
        }
        val context = requireContext()
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val onSurface = context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface)
        val secondaryText = context.getColorByAttr(android.R.attr.textColorSecondary)

        peerListContainer.removeAllViews()
        for (peer in latestPeers) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = !isBusy
                isClickable = !isBusy
                isEnabled = !isBusy
                alpha = if (isBusy) 0.5f else 1f
                setPadding(dp(8), dp(10), dp(8), dp(10))
                val outValue = TypedValue()
                if (context.theme.resolveAttribute(
                        android.R.attr.selectableItemBackground,
                        outValue,
                        true
                    )
                ) {
                    setBackgroundResource(outValue.resourceId)
                }
                setOnClickListener {
                    if (!isBusy) {
                        sendToPeer(peer, null)
                    }
                }
            }
            val titleView = TextView(context).apply {
                text = peer.info.alias
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(onSurface)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val subtitleParts = listOfNotNull(
                peer.info.deviceModel?.takeIf { it.isNotBlank() },
                "${peer.hostAddress}:${peer.info.port}"
            )
            val subtitleView = TextView(context).apply {
                text = subtitleParts.joinToString(" · ")
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(secondaryText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            row.addView(titleView)
            row.addView(subtitleView)
            peerListContainer.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun setBusyState(busy: Boolean, statusRes: Int) {
        isBusy = busy
        if (this::statusText.isInitialized) {
            statusText.setText(statusRes)
        }
        renderPeers()
    }

    private fun sendToPeer(peer: LocalSendPeer, pin: String?) {
        val currentIdentity = identity ?: return
        val currentSelfInfo = selfInfo ?: return
        val items = sourceItems
        if (items.isEmpty()) {
            return
        }

        setBusyState(true, R.string.nc_lan_waiting_acceptance)
        lifecycleScope.launch(Dispatchers.IO) {
            val result = try {
                LocalSendClient.prepareUpload(
                    peer = peer,
                    selfInfo = currentSelfInfo,
                    identity = currentIdentity,
                    files = items,
                    pin = pin
                )
            } catch (e: Exception) {
                PrepareResult.Error(e.message ?: e.javaClass.simpleName, e)
            }

            withContext(Dispatchers.Main) {
                if (!isAdded) {
                    return@withContext
                }
                when (result) {
                    is PrepareResult.Accepted -> {
                        val acceptedCount = result.response.files.size.coerceAtLeast(1)
                        val job = JobProgress.describe(
                            LocalSendSendJob(
                                peer = peer,
                                selfInfo = currentSelfInfo,
                                identity = currentIdentity,
                                items = items,
                                sessionId = result.response.sessionId,
                                tokens = result.response.files
                            ),
                            JobProgress.Kind.SEND,
                            acceptedCount,
                            null,
                            peer.info.alias
                        )
                        FileJobService.start(job, requireContext().applicationContext)
                        dismissAllowingStateLoss()
                    }
                    PrepareResult.PinRequired -> {
                        setBusyState(false, R.string.nc_lan_searching)
                        showPinDialog(peer)
                    }
                    PrepareResult.NoFilesAccepted -> {
                        showToast(R.string.nc_lan_no_files_accepted, Toast.LENGTH_LONG)
                        setBusyState(false, R.string.nc_lan_searching)
                    }
                    PrepareResult.Rejected -> {
                        showToast(R.string.nc_lan_rejected, Toast.LENGTH_LONG)
                        setBusyState(false, R.string.nc_lan_searching)
                    }
                    PrepareResult.Busy -> {
                        showToast(R.string.nc_lan_busy, Toast.LENGTH_LONG)
                        setBusyState(false, R.string.nc_lan_searching)
                    }
                    is PrepareResult.Error -> {
                        showToast(
                            getString(R.string.nc_lan_error_format, result.message),
                            Toast.LENGTH_LONG
                        )
                        setBusyState(false, R.string.nc_lan_searching)
                    }
                }
            }
        }
    }

    private fun showPinDialog(peer: LocalSendPeer) {
        val context = requireContext()
        val density = resources.displayMetrics.density
        val editText = EditText(context).apply {
            setHint(R.string.nc_lan_pin_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val container = FrameLayout(context).apply {
            val pad = (20 * density).toInt()
            setPadding(pad, (12 * density).toInt(), pad, 0)
            addView(
                editText,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.nc_lan_pin_required_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val enteredPin = editText.text.toString().trim()
                if (enteredPin.isNotEmpty()) {
                    sendToPeer(peer, enteredPin)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
        TvUi.focusMainButton(dialog)
    }

    private fun showManualAddressDialog() {
        val currentIdentity = identity ?: return
        val currentSelfInfo = selfInfo ?: return
        val context = requireContext()
        val density = resources.displayMetrics.density
        val editText = EditText(context).apply {
            setHint(R.string.nc_lan_enter_address_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val container = FrameLayout(context).apply {
            val pad = (20 * density).toInt()
            setPadding(pad, (12 * density).toInt(), pad, 0)
            addView(
                editText,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.nc_lan_enter_address)
            .setView(container)
            .setPositiveButton(R.string.nc_lan_connect) { _, _ ->
                val parsed = parseHostPort(editText.text.toString())
                if (parsed == null) {
                    showToast(R.string.nc_lan_invalid_address)
                    return@setPositiveButton
                }
                val (host, port) = parsed
                setBusyState(true, R.string.nc_lan_connecting)
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        val peer = LocalSendClient.probePeer(
                            host = host,
                            port = port,
                            selfInfo = currentSelfInfo,
                            identity = currentIdentity
                        )
                        withContext(Dispatchers.Main) {
                            if (isAdded) {
                                sendToPeer(peer, null)
                            }
                        }
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            if (isAdded) {
                                showToast(
                                    getString(
                                        R.string.nc_lan_error_format,
                                        e.message ?: e.javaClass.simpleName
                                    ),
                                    Toast.LENGTH_LONG
                                )
                                setBusyState(false, R.string.nc_lan_searching)
                            }
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
    }

    private fun parseHostPort(input: String): Pair<String, Int>? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            return null
        }
        val host: String
        val port: Int
        if (trimmed.startsWith("[")) {
            val closeIndex = trimmed.indexOf(']')
            if (closeIndex <= 1) {
                return null
            }
            host = trimmed.substring(1, closeIndex)
            val rest = trimmed.substring(closeIndex + 1)
            port = when {
                rest.isEmpty() -> LOCALSEND_DEFAULT_PORT
                rest.startsWith(":") -> rest.substring(1).toIntOrNull() ?: return null
                else -> return null
            }
        } else {
            val firstColon = trimmed.indexOf(':')
            val lastColon = trimmed.lastIndexOf(':')
            if (firstColon > 0 && firstColon == lastColon) {
                host = trimmed.substring(0, firstColon).trim()
                port = trimmed.substring(firstColon + 1).trim().toIntOrNull() ?: return null
            } else {
                host = trimmed
                port = LOCALSEND_DEFAULT_PORT
            }
        }
        if (host.isEmpty() || port !in 1..65535) {
            return null
        }
        return host to port
    }

    companion object {
        fun show(paths: List<Path>, fragment: Fragment) {
            if (paths.isEmpty()) {
                return
            }
            val uris = paths.map { it.toUri().toString() }
            LocalSendSendDialogFragment().putArgs(Args(uris)).show(fragment)
        }
    }

    @Parcelize
    class Args(val pathUris: List<String>) : ParcelableArgs
}
