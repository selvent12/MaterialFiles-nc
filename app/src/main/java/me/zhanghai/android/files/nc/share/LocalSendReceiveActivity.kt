/*
 * nc fork: LocalSend v2 LAN-only receiver screen.
 */

package me.zhanghai.android.files.nc.share

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.filelist.OpenFileActivity
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.nc.install.ApkBundles
import me.zhanghai.android.files.nc.install.InstallApkBundleJob
import me.zhanghai.android.files.nc.tv.TvUi
import me.zhanghai.android.files.util.createInstallPackageIntent
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.getLocalAddress
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import java.net.InetAddress
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Listens for LocalSend v2 incoming transfers strictly on the local network while open.
 * Stops discovery and the HTTPS server automatically when closed.
 */
class LocalSendReceiveActivity : AppActivity() {
    @Volatile
    private var targetDirectory: Path = defaultDownloadDirectory()

    @Volatile
    private var deviceAlias: String = "NC"

    @Volatile
    private var autoAccept: Boolean = false

    @Volatile
    private var requirePin: Boolean = false

    @Volatile
    private var currentPin: String = ""

    @Volatile
    private var serverPort: Int = LOCALSEND_DEFAULT_PORT

    @Volatile
    private var identity: LocalSendIdentity? = null

    @Volatile
    private var server: LocalSendHttpServer? = null

    @Volatile
    private var discovery: LocalSendDiscovery? = null

    private var activeOfferDialog: AlertDialog? = null

    private lateinit var statusText: TextView
    private lateinit var aliasValueText: TextView
    private lateinit var addressValueText: TextView
    private lateinit var folderValueText: TextView
    private lateinit var pinValueText: TextView

    private lateinit var progressCard: LinearLayout
    private lateinit var progressFileText: TextView
    private lateinit var progressDetailText: TextView
    private lateinit var progressBar: ProgressBar

    private lateinit var receivedEmptyText: TextView
    private lateinit var receivedListContainer: LinearLayout

    private val openDirectoryLauncher =
        registerForActivityResult(FileListActivity.OpenDirectoryContract()) { path ->
            if (path == null) {
                return@registerForActivityResult
            }
            if (path.fileSystem.isReadOnly) {
                showToast(R.string.nc_lan_folder_read_only)
                return@registerForActivityResult
            }
            targetDirectory = path
            folderValueText.text = path.toUserFriendlyString()
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(TvUi.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val initialPath = intent.extraPath
        targetDirectory = if (initialPath != null && !initialPath.fileSystem.isReadOnly) {
            initialPath
        } else {
            defaultDownloadDirectory()
        }
        deviceAlias = LocalSendUi.getDeviceAlias(this)

        buildContentView()
        startReceiver()
    }

    override fun onDestroy() {
        activeOfferDialog?.dismiss()
        activeOfferDialog = null

        val disc = discovery
        val srv = server
        discovery = null
        server = null
        if (disc != null || srv != null) {
            Thread({
                runCatching { disc?.stop() }
                runCatching { srv?.stop() }
            }, "LocalSendShutdown").start()
        }

        super.onDestroy()
    }

    private fun buildContentView() {
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val surfaceBg = getColorByAttr(android.R.attr.colorBackground)
        val cardBg = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainer,
            getColorByAttr(R.attr.colorAppBarSurface)
        )
        val onSurface = getColorByAttr(com.google.android.material.R.attr.colorOnSurface)
        val secondaryText = getColorByAttr(android.R.attr.textColorSecondary)
        val accentColor = getColorByAttr(androidx.appcompat.R.attr.colorPrimary)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surfaceBg)
        }

        val toolbar = Toolbar(this).apply {
            setBackgroundColor(getColorByAttr(R.attr.colorAppBarSurface))
            setTitleTextColor(onSurface)
            setTitle(R.string.nc_lan_receive_title)
        }
        root.addView(
            toolbar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }

        fun createCard(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = dp(12).toFloat()
            }
        }

        fun makeLabel(textRes: Int): TextView = TextView(this).apply {
            setText(textRes)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(secondaryText)
        }

        fun makeValue(initial: String): TextView = TextView(this).apply {
            text = initial
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(onSurface)
        }

        // 1. Info & settings card
        val infoCard = createCard()

        statusText = TextView(this).apply {
            setText(R.string.nc_lan_status_starting)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(accentColor)
            setPadding(0, 0, 0, dp(10))
        }
        infoCard.addView(statusText)

        // Device alias row (tappable / focusable for TV D-pad)
        val aliasRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(dp(4), dp(6), dp(4), dp(6))
            applySelectableItemBackground(this)
            setOnClickListener { showEditAliasDialog() }
        }
        aliasRow.addView(makeLabel(R.string.nc_lan_device_name_label))
        aliasValueText = makeValue(deviceAlias)
        aliasRow.addView(aliasValueText)
        infoCard.addView(
            aliasRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Local IP + port
        val addressBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(6))
        }
        addressBox.addView(makeLabel(R.string.nc_lan_address_label))
        addressValueText = makeValue(formatLocalAddress(serverPort))
        addressBox.addView(addressValueText)
        infoCard.addView(addressBox)

        // Destination folder + Change folder button
        val folderBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(4))
        }
        folderBox.addView(makeLabel(R.string.nc_lan_save_folder_label))
        folderValueText = makeValue(targetDirectory.toUserFriendlyString()).apply {
            ellipsize = TextUtils.TruncateAt.START
            maxLines = 2
        }
        folderBox.addView(folderValueText)
        val changeFolderButton = MaterialButton(
            this,
            null,
            androidx.appcompat.R.attr.borderlessButtonStyle
        ).apply {
            setText(R.string.nc_lan_change_folder)
            isFocusable = true
            setOnClickListener { openDirectoryLauncher.launch(targetDirectory) }
        }
        folderBox.addView(
            changeFolderButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        infoCard.addView(folderBox)

        // Auto-accept switch (default OFF)
        val autoAcceptSwitch = SwitchMaterial(this).apply {
            setText(R.string.nc_lan_auto_accept)
            setTextColor(onSurface)
            isChecked = false
            isFocusable = true
            setPadding(dp(4), dp(8), dp(4), dp(4))
            setOnCheckedChangeListener { _, isChecked ->
                autoAccept = isChecked
            }
        }
        infoCard.addView(
            autoAcceptSwitch,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Require PIN switch (default OFF)
        val requirePinSwitch = SwitchMaterial(this).apply {
            setText(R.string.nc_lan_require_pin)
            setTextColor(onSurface)
            isChecked = false
            isFocusable = true
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        pinValueText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(accentColor)
            setPadding(dp(4), dp(2), dp(4), dp(4))
            visibility = View.GONE
        }
        requirePinSwitch.setOnCheckedChangeListener { _, isChecked ->
            requirePin = isChecked
            if (isChecked) {
                currentPin = generatePin()
                pinValueText.text = getString(R.string.nc_lan_pin_display_format, currentPin)
                pinValueText.visibility = View.VISIBLE
            } else {
                currentPin = ""
                pinValueText.visibility = View.GONE
            }
        }
        infoCard.addView(
            requirePinSwitch,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        infoCard.addView(pinValueText)

        content.addView(
            infoCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // 2. Live progress card (shown when receiving)
        progressCard = createCard().apply {
            visibility = View.GONE
        }
        val progressTitle = TextView(this).apply {
            setText(R.string.nc_lan_receiving_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(onSurface)
        }
        progressFileText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(onSurface)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(4), 0, 0)
        }
        progressDetailText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(secondaryText)
            setPadding(0, dp(2), 0, dp(6))
        }
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = PROGRESS_MAX
        }
        val cancelReceiveButton = MaterialButton(
            this,
            null,
            androidx.appcompat.R.attr.borderlessButtonStyle
        ).apply {
            setText(android.R.string.cancel)
            isFocusable = true
            setOnClickListener {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching { server?.cancelActiveSession() }
                }
            }
        }
        progressCard.addView(progressTitle)
        progressCard.addView(progressFileText)
        progressCard.addView(progressDetailText)
        progressCard.addView(
            progressBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        progressCard.addView(
            cancelReceiveButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.END
            }
        )
        content.addView(
            progressCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
        )

        // 3. Received files card
        val receivedCard = createCard()
        val receivedHeader = TextView(this).apply {
            setText(R.string.nc_lan_received_files_header)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(onSurface)
            setPadding(0, 0, 0, dp(8))
        }
        receivedEmptyText = TextView(this).apply {
            setText(R.string.nc_lan_received_empty)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(secondaryText)
        }
        receivedListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        receivedCard.addView(receivedHeader)
        receivedCard.addView(receivedEmptyText)
        receivedCard.addView(receivedListContainer)

        content.addView(
            receivedCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
        )

        scrollView.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            scrollView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }

        setContentView(root)
    }

    private fun startReceiver() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val createdIdentity = LocalSendTls.createEphemeralIdentity()
                identity = createdIdentity
                val httpServer = LocalSendHttpServer(
                    identity = createdIdentity,
                    selfInfoProvider = ::buildSelfInfo,
                    listener = receiveListener
                )
                val boundPort = httpServer.start(LOCALSEND_DEFAULT_PORT)
                serverPort = boundPort
                server = httpServer

                val lanDiscovery = LocalSendDiscovery(
                    context = applicationContext,
                    selfInfoProvider = ::buildSelfInfo,
                    onPeersChanged = {}
                )
                discovery = lanDiscovery
                lanDiscovery.start()

                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        addressValueText.text = formatLocalAddress(boundPort)
                        statusText.setText(R.string.nc_lan_status_ready)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        statusText.text = getString(
                            R.string.nc_lan_server_error_format,
                            e.message ?: e.javaClass.simpleName
                        )
                    }
                }
            }
        }
    }

    private fun buildSelfInfo(): LocalSendDeviceInfo {
        val fingerprint = identity?.fingerprint ?: ""
        return LocalSendTls.createDeviceInfo(
            context = applicationContext,
            alias = deviceAlias,
            port = serverPort,
            fingerprint = fingerprint
        )
    }

    private val receiveListener = object : LocalSendReceiveListener {
        override fun onIncomingOffer(
            senderAddress: InetAddress,
            request: PrepareUploadRequest,
            pin: String?,
            respond: (IncomingDecision) -> Unit
        ) {
            val responded = AtomicBoolean(false)
            fun respondOnce(decision: IncomingDecision) {
                if (responded.compareAndSet(false, true)) {
                    respond(decision)
                }
            }

            if (requirePin && pin != currentPin) {
                respondOnce(IncomingDecision.PinRequired)
                return
            }
            if (autoAccept) {
                respondOnce(IncomingDecision.Accept(targetDirectory))
                return
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    respondOnce(IncomingDecision.Reject)
                    return@runOnUiThread
                }
                val fileCount = request.files.size
                val totalBytes = request.files.values.sumOf { it.size.coerceAtLeast(0L) }
                val fileCountText = resources.getQuantityString(
                    R.plurals.nc_lan_file_count_format,
                    fileCount,
                    fileCount
                )
                val sizeText = totalBytes.asFileSize().formatHumanReadable(this@LocalSendReceiveActivity)
                val senderHost = senderAddress.hostAddress ?: ""
                val senderDetail = listOfNotNull(
                    request.info.deviceModel?.takeIf { it.isNotBlank() },
                    senderHost.takeIf { it.isNotBlank() }
                ).joinToString(" · ")

                val dialog = MaterialAlertDialogBuilder(this@LocalSendReceiveActivity)
                    .setTitle(R.string.nc_lan_incoming_title)
                    .setMessage(
                        getString(
                            R.string.nc_lan_incoming_message_format,
                            request.info.alias,
                            senderDetail.ifEmpty { senderHost },
                            fileCountText,
                            sizeText
                        )
                    )
                    .setPositiveButton(R.string.nc_lan_accept) { _, _ ->
                        respondOnce(IncomingDecision.Accept(targetDirectory))
                    }
                    .setNegativeButton(R.string.nc_lan_decline) { _, _ ->
                        respondOnce(IncomingDecision.Reject)
                    }
                    .setOnCancelListener {
                        respondOnce(IncomingDecision.Reject)
                    }
                    .create()

                dialog.setOnDismissListener {
                    if (activeOfferDialog === dialog) {
                        activeOfferDialog = null
                    }
                    respondOnce(IncomingDecision.Reject)
                }
                activeOfferDialog = dialog
                dialog.show()
                TvUi.focusMainButton(dialog)
            }
        }

        override fun onReceiveProgress(
            currentFile: String,
            bytesReceived: Long,
            totalBytes: Long,
            filesDone: Int,
            totalFiles: Int
        ) {
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }
                progressCard.visibility = View.VISIBLE
                progressFileText.text = currentFile
                val receivedText = bytesReceived.asFileSize()
                    .formatHumanReadable(this@LocalSendReceiveActivity)
                val totalText = totalBytes.asFileSize()
                    .formatHumanReadable(this@LocalSendReceiveActivity)
                progressDetailText.text = getString(
                    R.string.nc_lan_sending_progress_format,
                    (filesDone + 1).coerceAtMost(totalFiles.coerceAtLeast(1)),
                    totalFiles.coerceAtLeast(1),
                    currentFile,
                    receivedText,
                    totalText
                )
                if (totalBytes > 0L) {
                    progressBar.isIndeterminate = false
                    progressBar.progress = (bytesReceived * PROGRESS_MAX / totalBytes)
                        .toInt()
                        .coerceIn(0, PROGRESS_MAX)
                } else {
                    progressBar.isIndeterminate = true
                }
            }
        }

        override fun onFileReceived(event: ReceivedFileEvent) {
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }
                addReceivedFileRow(event)
            }
        }

        override fun onSessionFinished(cancelled: Boolean, error: Throwable?) {
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }
                progressCard.visibility = View.GONE
                when {
                    cancelled -> showToast(R.string.nc_lan_receive_cancelled, Toast.LENGTH_SHORT)
                    error != null -> showToast(
                        getString(
                            R.string.nc_lan_error_format,
                            error.message ?: error.javaClass.simpleName
                        ),
                        Toast.LENGTH_LONG
                    )
                }
            }
        }
    }

    private fun addReceivedFileRow(event: ReceivedFileEvent) {
        receivedEmptyText.visibility = View.GONE
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val onSurface = getColorByAttr(com.google.android.material.R.attr.colorOnSurface)
        val secondaryText = getColorByAttr(android.R.attr.textColorSecondary)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(dp(8), dp(10), dp(8), dp(10))
            applySelectableItemBackground(this)
            setOnClickListener { openReceivedFile(event.savedPath) }
        }
        val nameView = TextView(this).apply {
            text = event.relativeName
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(onSurface)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        val sizeView = TextView(this).apply {
            text = event.size.asFileSize().formatHumanReadable(this@LocalSendReceiveActivity)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(secondaryText)
        }
        row.addView(nameView)
        row.addView(sizeView)

        receivedListContainer.addView(
            row,
            0,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun openReceivedFile(path: Path) {
        val fileName = path.fileName?.toString() ?: path.toString()
        if (ApkBundles.isBundleName(fileName)) {
            FileJobService.start(InstallApkBundleJob(path), this)
            return
        }
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension == "apk") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                startActivitySafe(path.fileProviderUri.createInstallPackageIntent())
            } else {
                FileJobService.installApk(path, this)
            }
            return
        }
        val mimeType = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(extension)
            ?.asMimeTypeOrNull()
            ?: MimeType.GENERIC
        startActivitySafe(OpenFileActivity.createIntent(path, mimeType))
    }

    private fun showEditAliasDialog() {
        val density = resources.displayMetrics.density
        val editText = EditText(this).apply {
            setText(deviceAlias)
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val container = FrameLayout(this).apply {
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
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.nc_lan_edit_device_name_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val updated = editText.text.toString().trim()
                if (updated.isNotEmpty()) {
                    deviceAlias = updated
                    LocalSendUi.setDeviceAlias(this, updated)
                    aliasValueText.text = updated
                    lifecycleScope.launch(Dispatchers.IO) {
                        runCatching { discovery?.announceNow() }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
    }

    private fun formatLocalAddress(port: Int): String {
        val host = InetAddress::class.getLocalAddress()?.hostAddress
        return if (!host.isNullOrEmpty()) {
            "$host:$port"
        } else {
            getString(R.string.nc_lan_address_unavailable)
        }
    }

    private fun applySelectableItemBackground(view: View) {
        val outValue = TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)) {
            view.setBackgroundResource(outValue.resourceId)
        }
    }

    private fun generatePin(): String {
        val code = SecureRandom().nextInt(10000)
        return String.format(Locale.US, "%04d", code)
    }

    companion object {
        private const val PROGRESS_MAX = 1000

        fun createIntent(initialDirectory: Path?): Intent =
            LocalSendReceiveActivity::class.createIntent().apply {
                initialDirectory?.let { extraPath = it }
            }

        @Suppress("DEPRECATION")
        private fun defaultDownloadDirectory(): Path =
            Paths.get(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
            )
    }
}
