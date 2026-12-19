/*
 * nc fork: two file lists side by side (stage 2).
 */

package me.zhanghai.android.files.nc.dualpane

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.filelist.FileListFragment
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.navigation.NavigationItemListLiveData
import me.zhanghai.android.files.navigation.NavigationRootMapLiveData
import me.zhanghai.android.files.nc.jobs.JobProgress
import me.zhanghai.android.files.nc.tv.TvUi
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.supportsExternalStorageManager
import java.net.URI

/**
 * Hosts two instances of the normal file list ([FileListFragment]), each with its own path and
 * history.
 *
 * - Wide screen (TV, phone in landscape, tablet): the two lists side by side; the active one has
 *   an outline.
 * - Narrow screen (phone in portrait): one list at a time, with tabs "A" and "B" to switch.
 * - Copy / Move in the active list go to the folder of the other list, after a confirmation.
 * - The paths of both lists are kept across restarts.
 */
class DualPaneActivity : AppActivity() {
    private val panes = arrayOfNulls<FileListFragment>(2)
    private val frames = arrayOfNulls<PaneFrame>(2)
    private var tabLayout: TabLayout? = null
    private var jobProgressBand: JobProgressBand? = null
    private var transferDialog: AlertDialog? = null
    private var consumedIntentUri: String? = null
    private var pendingIntentPath: Path? = null
    private val pendingRestoredPaths = arrayOfNulls<Path>(2)
    // Only pane A asks for storage access (see DualPane.asksPermissions); both panes reload once
    // it is granted.
    private var hadStorageAccess = true

    private var activePane = 0

    /** Whether the screen is wide enough for two panes side by side. */
    private val isWideEnough: Boolean
        get() = resources.configuration.screenWidthDp >= WIDE_SCREEN_WIDTH_DP

    private val isPortrait: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    /**
     * Two panes side by side: on a wide screen held sideways, or held upright (a tablet) when the
     * user asked for it. Otherwise tabs A / B switch between the panes.
     */
    private val isWide: Boolean by lazy {
        isWideEnough && (!isPortrait || getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
            .getBoolean(KEY_SIDE_BY_SIDE_IN_PORTRAIT, false))
    }

    /** The "side by side" choice exists only where it changes something. */
    internal val canChooseSideBySide: Boolean
        get() = isWideEnough && isPortrait

    internal val isSideBySide: Boolean
        get() = isWide

    internal fun setSideBySideInPortrait(sideBySide: Boolean) {
        getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE).edit()
            .putBoolean(KEY_SIDE_BY_SIDE_IN_PORTRAIT, sideBySide).apply()
        recreate()
    }

    /** Back callbacks of each list, in the order they were added. */
    private val backCallbacks = mutableMapOf<Fragment, MutableList<OnBackPressedCallback>>()

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            paneToolbar(activePane)?.takeIf { it.hasExpandedActionView() }?.let {
                it.collapseActionView()
                updateBackEnabled()
                return
            }
            val callback = panes[activePane]?.let { pane ->
                backCallbacks[pane]?.lastOrNull { it.isEnabled }
            }
            if (callback != null) {
                callback.handleOnBackPressed()
                updateBackEnabled()
            } else {
                // Nothing left to go back to in the active list: leave the screen.
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                updateBackEnabled()
            }
        }
    }

    private val focusChangeListener = ViewTreeObserver.OnGlobalFocusChangeListener { oldFocus, newFocus ->
        if (newFocus == null) {
            return@OnGlobalFocusChangeListener
        }
        val newPane = frames.indexOfFirst { it != null && it.isAncestorOf(newFocus) }
        if (newPane < 0) {
            return@OnGlobalFocusChangeListener
        }
        // When the focused view goes away (e.g. its folder was left for an empty one),
        // Android focuses the first view on the screen, which may be in the other pane.
        // Keep the focus in the pane the user was in.
        val focusWasLost = oldFocus == null || !oldFocus.isAttachedToWindow
        if (focusWasLost && newPane != activePane) {
            frames[activePane]?.let { frame ->
                frame.post {
                    if (!isDestroyed && frame.isAttachedToWindow) {
                        frame.requestFocus()
                    }
                }
            }
            return@OnGlobalFocusChangeListener
        }
        setActivePane(newPane)
    }

    internal fun updateBackEnabled() {
        val activeFragment = panes[activePane]
        val hasExpandedActionView = paneToolbar(activePane)?.hasExpandedActionView() == true
        val hasEnabledCallback = activeFragment != null &&
            backCallbacks[activeFragment]?.any { it.isEnabled } == true
        backCallback.isEnabled = hasExpandedActionView || hasEnabledCallback
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(TvUi.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        hadStorageAccess = hasStorageAccess()
        val preferences = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        activePane = savedInstanceState?.getInt(STATE_ACTIVE_PANE)
            ?: preferences.getInt(KEY_ACTIVE_PANE, 0).coerceIn(0, 1)

        setContentView(createLayout())
        onBackPressedDispatcher.addCallback(this, backCallback)

        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fm: FragmentManager,
                    f: Fragment,
                    v: View,
                    savedInstanceState: Bundle?
                ) {
                    if (f !is FileListFragment) {
                        return
                    }
                    val index = PANE_TAGS.indexOf(f.tag)
                    if (index < 0) {
                        return
                    }
                    panes[index] = f
                    if (index == activePane && pendingIntentPath != null) {
                        val path = pendingIntentPath!!
                        pendingIntentPath = null
                        f.navigateToRoot(path)
                    } else if (!f.hasTrail) {
                        pendingRestoredPaths[index]?.let { path ->
                            pendingRestoredPaths[index] = null
                            f.navigateToRoot(path)
                        }
                    }
                    if (tabLayout != null) {
                        f.observeCurrentPath(f.viewLifecycleOwner) { updateTabs() }
                    }
                    updateTabs()
                    updateBackEnabled()
                }
            }, false
        )

        if (savedInstanceState == null) {
            val initialPath = intent.extraPath
            consumedIntentUri = initialPath?.toUri()?.toString()
            supportFragmentManager.commit {
                for (index in 0..1) {
                    val path = if (index == activePane && initialPath != null) {
                        initialPath
                    } else {
                        loadPath(preferences, index)
                    }
                    val intent = if (path != null) {
                        FileListActivity.createViewIntent(path)
                    } else {
                        Intent()
                    }
                    val fragment = FileListFragment().putArgs(FileListFragment.Args(intent))
                    add(PANE_CONTAINER_IDS[index], fragment, PANE_TAGS[index])
                    panes[index] = fragment
                }
            }
        } else {
            consumedIntentUri = savedInstanceState.getString(STATE_CONSUMED_INTENT_URI)
            val intentPath = intent.extraPath
            val intentPathUri = intentPath?.toUri()?.toString()
            if (intentPath != null && intentPathUri != consumedIntentUri) {
                consumedIntentUri = intentPathUri
                pendingIntentPath = intentPath
            }
            for (index in 0..1) {
                pendingRestoredPaths[index] =
                    parsePathUri(savedInstanceState.getString(STATE_PANE_PATHS[index]))
                panes[index] = supportFragmentManager.findFragmentByTag(PANE_TAGS[index])
                    as FileListFragment?
            }
        }
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener(focusChangeListener)
        showActivePane()
        JobProgress.liveData.observe(this) { jobProgressBand?.update(it) }
        if (tabLayout != null) {
            NavigationRootMapLiveData.observe(this) { updateTabs() }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        window.decorView.viewTreeObserver.takeIf { it.isAlive }
            ?.removeOnGlobalFocusChangeListener(focusChangeListener)
        transferDialog?.dismiss()
        transferDialog = null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val path = intent.extraPath ?: return
        consumedIntentUri = path.toUri().toString()
        panes[activePane]?.navigateToRoot(path)
        updateTabs()
    }

    private fun createLayout(): View {
        val wide = isWide
        // Panes, then the progress of running jobs, then (narrow screens) the A / B tabs.
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isBaselineAligned = false
        }
        val panesLayout: ViewGroup = if (wide) {
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                // Baseline alignment measures the panes with an unspecified width first, which
                // DrawerLayout refuses.
                isBaselineAligned = false
            }
        } else {
            FrameLayout(this)
        }
        root.addView(
            panesLayout, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        for (index in 0..1) {
            val frame = PaneFrame(this, index).apply { id = PANE_CONTAINER_IDS[index] }
            frames[index] = frame
            val layoutParams = if (wide) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            } else {
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            panesLayout.addView(frame, layoutParams)
        }
        val band = JobProgressBand(this).apply {
            onVisibilityChanged = { root.requestApplyInsets() }
            // Above the navigation bar, unless the tabs are below it.
            setOnApplyWindowInsetsListener { view, insets ->
                val compatInsets = WindowInsetsCompat.toWindowInsetsCompat(insets, view)
                val bars = compatInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
                view.setPadding(bars.left, 0, bars.right, if (wide) bars.bottom else 0)
                insets
            }
        }
        jobProgressBand = band
        root.addView(
            band, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        if (!wide) {
            val tabs = (layoutInflater.inflate(R.layout.nc_dual_pane_tabs, root, false)
                as TabLayout).apply {
                addTab(newTab())
                addTab(newTab())
                addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                    override fun onTabSelected(tab: TabLayout.Tab) {
                        setActivePane(tab.position)
                    }

                    override fun onTabUnselected(tab: TabLayout.Tab) {}

                    override fun onTabReselected(tab: TabLayout.Tab) {}
                })
                // The tabs sit above the navigation bar.
                setOnApplyWindowInsetsListener { view, insets ->
                    val compatInsets = WindowInsetsCompat.toWindowInsetsCompat(insets, view)
                    val bars = compatInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars() or
                            WindowInsetsCompat.Type.displayCutout()
                    )
                    view.setPadding(bars.left, 0, bars.right, bars.bottom)
                    insets
                }
            }
            tabLayout = tabs
            root.addView(
                tabs, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        return root
    }

    fun setActivePane(index: Int) {
        if (index == activePane) {
            return
        }
        activePane = index
        showActivePane()
    }

    private fun showActivePane() {
        val wide = isWide
        val color = getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        val strokeWidth = (OUTLINE_WIDTH_DP * resources.displayMetrics.density).toInt()
        frames.forEachIndexed { index, frame ->
            frame ?: return@forEachIndexed
            val isActive = index == activePane
            if (wide) {
                frame.foreground = if (isActive) {
                    GradientDrawable().apply { setStroke(strokeWidth, color) }
                } else {
                    null
                }
            } else {
                frame.visibility = if (isActive) View.VISIBLE else View.GONE
            }
        }
        updateTabs()
        updateBackEnabled()
    }

    private fun updateTabs() {
        val tabs = tabLayout ?: return
        for (index in 0..1) {
            val path = panes[index]?.currentPathOrNull()
            // A storage root shows its name from the drawer ("Internal storage" rather than "0").
            val name = path?.let {
                NavigationRootMapLiveData.value?.get(it)?.getName(this) ?: it.name
            }
            val label = PANE_LABELS[index]
            val text = if (name != null) "$label · $name" else label
            tabs.getTabAt(index)?.takeIf { it.text?.toString() != text }?.text = text
        }
        if (tabs.selectedTabPosition != activePane) {
            tabs.getTabAt(activePane)?.select()
        }
    }

    override fun onResume() {
        super.onResume()
        updateTabs()
        val hasStorageAccess = hasStorageAccess()
        if (hasStorageAccess && !hadStorageAccess) {
            NavigationItemListLiveData.refresh()
            for (index in 0..1) {
                paneToolbar(index)?.menu?.performIdentifierAction(R.id.action_refresh, 0)
            }
        }
        hadStorageAccess = hasStorageAccess
    }

    private fun hasStorageAccess(): Boolean =
        if (Environment::class.supportsExternalStorageManager()) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun paneToolbar(index: Int): Toolbar? =
        panes[index]?.view?.findViewById(R.id.toolbar)

    // The Menu key of a remote opens the active pane's "⋮" menu (on a file it opens the file's
    // menu instead, see TvKeys).
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            val toolbar = paneToolbar(activePane)
            if (toolbar != null && !event.isCanceled) {
                if (toolbar.isOverflowMenuShowing) {
                    toolbar.hideOverflowMenu()
                } else {
                    toolbar.showOverflowMenu()
                }
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onPause() {
        super.onPause()
        val editor = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE).edit()
        for (index in 0..1) {
            val path = panes[index]?.currentPathOrNull() ?: continue
            editor.putString(PANE_KEYS[index], path.toUri().toString())
        }
        editor.putInt(KEY_ACTIVE_PANE, activePane).apply()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_ACTIVE_PANE, activePane)
        outState.putString(STATE_CONSUMED_INTENT_URI, consumedIntentUri)
        for (index in 0..1) {
            val uri = panes[index]?.currentPathOrNull()?.toUri()?.toString()
                ?: pendingRestoredPaths[index]?.toUri()?.toString()
            if (uri != null) {
                outState.putString(STATE_PANE_PATHS[index], uri)
            }
        }
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (panes[activePane]?.onKeyShortcut(keyCode, event) == true) {
            return true
        }
        return super.onKeyShortcut(keyCode, event)
    }

    internal fun addPaneBackCallback(fragment: Fragment, callback: OnBackPressedCallback) {
        val callbacks = backCallbacks.getOrPut(fragment) { mutableListOf() }
        callbacks += callback
        updateBackEnabled()
        fragment.viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                callbacks -= callback
                updateBackEnabled()
            }
        })
    }

    /**
     * Copy or move from a list to the folder of the other list, after a confirmation.
     *
     * @return false if this is not possible (e.g. both lists show the same folder), and the list
     * should do its usual copy (choose the destination, then Paste).
     */
    internal fun transfer(
        fragment: Fragment,
        sources: List<Path>,
        copy: Boolean,
        onAccepted: () -> Unit = {},
        chooseDestination: () -> Unit
    ): Boolean {
        val index = panes.indexOfFirst { it === fragment }
        if (index < 0 || sources.isEmpty()) {
            return false
        }
        setActivePane(index)
        val sourceDirectory = panes[index]?.currentPathOrNull() ?: return false
        val target = panes[1 - index]?.currentPathOrNull() ?: return false
        if (target == sourceDirectory || target.fileSystem.isReadOnly ||
            sources.any {
                (it.fileSystem == target.fileSystem && target.startsWith(it)) ||
                    (!copy && it.parent == target)
            }
        ) {
            return false
        }
        val count = sources.size
        val title = resources.getQuantityString(
            if (copy) R.plurals.nc_dual_pane_copy_title_format
            else R.plurals.nc_dual_pane_move_title_format, count, count
        )
        val message = getString(
            R.string.nc_dual_pane_confirm_message_format,
            // The names, at most five of them.
            sources.take(5).joinToString("\n") { it.name } + if (count > 5) "\n…" else "",
            sourceDirectory.toUserFriendlyString(), target.toUserFriendlyString()
        )
        transferDialog?.dismiss()
        transferDialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(if (copy) R.string.nc_dual_pane_copy else R.string.nc_dual_pane_move) { _, _ ->
                onAccepted()
                if (copy) {
                    FileJobService.copy(sources, target, this)
                } else {
                    FileJobService.move(sources, target, this)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.nc_dual_pane_choose_destination) { _, _ ->
                onAccepted()
                chooseDestination()
            }
            .setOnDismissListener { dialog ->
                if (transferDialog === dialog) {
                    transferDialog = null
                }
            }
            .show()
            .also { TvUi.focusMainButton(it) }
        return true
    }

    private fun FileListFragment.currentPathOrNull(): Path? =
        try {
            if (isAdded) currentPath else null
        } catch (e: Exception) {
            null
        }

    private fun loadPath(preferences: android.content.SharedPreferences, index: Int): Path? =
        parsePathUri(preferences.getString(PANE_KEYS[index], null))

    private fun parsePathUri(uri: String?): Path? {
        uri ?: return null
        return try {
            Paths.get(URI(uri))
        } catch (e: Exception) {
            // E.g. a storage that is gone; the list then opens its default folder.
            e.printStackTrace()
            null
        }
    }

    /** One pane; marks itself active when touched. Passes window insets to the list inside. */
    private inner class PaneFrame(context: Context, private val index: Int) : FrameLayout(context) {
        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                setActivePane(index)
            }
            return super.onInterceptTouchEvent(event)
        }

        override fun focusSearch(focused: View?, direction: Int): View? {
            val next = searchInPanes(focused, direction)
            // An empty list can take the focus but shows nothing: search again without it.
            if (next == null || !next.isEmptyList() || !next.isFocusable) {
                return next
            }
            next.isFocusable = false
            try {
                return searchInPanes(focused, direction) ?: focused
            } finally {
                next.isFocusable = true
            }
        }

        // Up and down stay inside the pane; only left and right go to the other pane.
        private fun searchInPanes(focused: View?, direction: Int): View? {
            val next = super.focusSearch(focused, direction) ?: return null
            if ((direction == View.FOCUS_UP || direction == View.FOCUS_DOWN) && focused != null &&
                !isAncestorOf(next) && frames.any { it?.isAncestorOf(next) == true }
            ) {
                return FocusFinder.getInstance().findNextFocus(this, focused, direction) ?: focused
            }
            return next
        }

        private fun View.isEmptyList(): Boolean =
            this is RecyclerView && (adapter?.itemCount ?: 0) == 0

        fun isAncestorOf(view: View): Boolean {
            var parent = view.parent
            while (parent != null) {
                if (parent === this) {
                    return true
                }
                parent = parent.parent
            }
            return false
        }

        override fun dispatchApplyWindowInsets(insets: WindowInsets): WindowInsets {
            // Each pane gets the insets on its own sides only, and never consumes them, so that
            // the other pane gets them too.
            val wide = isWide
            val compatInsets = WindowInsetsCompat.toWindowInsetsCompat(insets, this)
            val bars = compatInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val paneBars = Insets.of(
                if (wide && index == 1) 0 else bars.left,
                bars.top,
                if (wide && index == 0) 0 else bars.right,
                if (wide && jobProgressBand?.visibility != View.VISIBLE) bars.bottom else 0
            )
            val paneCompatInsets = WindowInsetsCompat.Builder(compatInsets)
                .setInsets(WindowInsetsCompat.Type.systemBars(), paneBars)
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.NONE)
                .build()
            paneCompatInsets.toWindowInsets()?.let { super.dispatchApplyWindowInsets(it) }
            return insets
        }
    }

    companion object {
        private const val WIDE_SCREEN_WIDTH_DP = 600
        private const val OUTLINE_WIDTH_DP = 2

        private const val PREFERENCES_NAME = "nc_dual_pane"
        private const val KEY_ACTIVE_PANE = "active_pane"
        private const val KEY_SIDE_BY_SIDE_IN_PORTRAIT = "side_by_side_in_portrait"
        private val PANE_KEYS = arrayOf("pane_a_path", "pane_b_path")
        private val PANE_TAGS = arrayOf("nc_pane_a", "nc_pane_b")
        private val PANE_LABELS = arrayOf("A", "B")
        private val PANE_CONTAINER_IDS = intArrayOf(R.id.nc_pane_a, R.id.nc_pane_b)
        private const val STATE_ACTIVE_PANE = "nc_active_pane"
        private const val STATE_CONSUMED_INTENT_URI = "nc_consumed_intent_uri"
        private val STATE_PANE_PATHS = arrayOf("nc_pane_a_path", "nc_pane_b_path")

        /**
         * Hook in [FileListActivity.onCreate]: when the app is started from the launcher, it opens
         * on this screen instead.
         *
         * @return true if this screen was started and the caller should finish
         */
        fun openInsteadOfFileList(activity: FileListActivity): Boolean {
            val intent = activity.intent
            if (intent.action != Intent.ACTION_MAIN || !(
                    intent.hasCategory(Intent.CATEGORY_LAUNCHER)
                        || intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))) {
                return false
            }
            activity.startActivity(DualPaneActivity::class.createIntent())
            return true
        }

        fun createViewIntent(path: Path): Intent =
            DualPaneActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                .apply { extraPath = path }
    }
}

/** Hooks called from [FileListFragment]; they do nothing outside the dual-pane screen. */
object DualPane {
    fun isHosted(fragment: Fragment): Boolean = fragment.activity is DualPaneActivity

    fun isSideBySide(fragment: Fragment): Boolean =
        (fragment.activity as? DualPaneActivity)?.isSideBySide == true

    fun updateBackEnabled(fragment: Fragment) {
        (fragment.activity as? DualPaneActivity)?.updateBackEnabled()
    }

    /**
     * Whether this list should ask for runtime permissions. With two panes only the first one
     * asks: two requests at once make the system deny the second without asking the user.
     */
    fun asksPermissions(fragment: Fragment): Boolean =
        !isHosted(fragment) || fragment.tag == "nc_pane_a"

    /**
     * The activity has a single action bar, so on the dual-pane screen each list drives its own
     * toolbar with the menu of the fragment.
     *
     * @return false outside the dual-pane screen (the toolbar is then the activity's action bar)
     */
    fun setUpToolbar(fragment: Fragment, toolbar: Toolbar): Boolean {
        if (!isHosted(fragment)) {
            return false
        }
        toolbar.setTitle(R.string.file_list_title)
        val menu = toolbar.menu
        val homeItem = menu.add(Menu.NONE, android.R.id.home, Menu.NONE, "")
            .apply { isVisible = false }
        val host = fragment.activity as DualPaneActivity
        toolbar.setOnMenuItemClickListener {
            if (it.itemId == R.id.nc_action_side_by_side) {
                host.setSideBySideInPortrait(!it.isChecked)
                return@setOnMenuItemClickListener true
            }
            @Suppress("DEPRECATION")
            fragment.onOptionsItemSelected(it)
        }
        @Suppress("DEPRECATION")
        toolbar.setNavigationOnClickListener { fragment.onOptionsItemSelected(homeItem) }
        // Like an activity menu, created once the list is set up (it reads the list's state).
        toolbar.post {
            if (fragment.view == null) {
                return@post
            }
            @Suppress("DEPRECATION")
            fragment.onCreateOptionsMenu(menu, fragment.requireActivity().menuInflater)
            @Suppress("DEPRECATION")
            fragment.onPrepareOptionsMenu(menu)
            if (host.canChooseSideBySide) {
                menu.add(
                    Menu.NONE, R.id.nc_action_side_by_side, Menu.CATEGORY_SECONDARY,
                    R.string.nc_dual_pane_side_by_side
                ).apply {
                    isCheckable = true
                    isChecked = host.isSideBySide
                }
            }
        }
        return true
    }

    /** Back goes only to the active pane (instead of the last list that registered). */
    fun addOnBackPressedCallback(fragment: Fragment, callback: OnBackPressedCallback) {
        val host = fragment.activity as? DualPaneActivity
        if (host != null) {
            host.addPaneBackCallback(fragment, callback)
        } else {
            fragment.requireActivity().onBackPressedDispatcher
                .addCallback(fragment.viewLifecycleOwner, callback)
        }
    }

    /**
     * Copy / Move go to the folder of the other pane, after a confirmation.
     *
     * @return true if handled; false to do the usual copy (choose a destination, then Paste)
     */
    fun transfer(
        fragment: Fragment,
        sources: List<Path>,
        copy: Boolean,
        onAccepted: () -> Unit = {},
        chooseDestination: () -> Unit
    ): Boolean =
        (fragment.activity as? DualPaneActivity)
            ?.transfer(fragment, sources, copy, onAccepted, chooseDestination) ?: false
}
