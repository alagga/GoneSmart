package io.github.alagga.gonesmart

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.File
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.alagga.gonesmart.StatusHealthPolicy.Revision
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial
import java.text.DateFormat
import java.util.Date

class MainActivity : AppCompatActivity() {

    companion object {
        private const val GMMP_PACKAGE = "gonemad.gmmp"
        private const val COMPATIBILITY_PREFS = "gonesmart_compatibility"
        private const val KEY_ACKNOWLEDGED_GMMP_UPDATE_WARNING_VERSIONS = "acknowledged_gmmp_update_warning_versions"

        private const val COLOR_BG = 0xFF151419.toInt()
        private const val COLOR_SURFACE = 0xFF1E1D23.toInt()
        private const val COLOR_SURFACE_2 = 0xFF25242B.toInt()
        private const val COLOR_NAV = 0xFF202127.toInt()
        private const val COLOR_TEXT = 0xFFF4F2F7.toInt()
        private const val COLOR_TEXT_SECONDARY = 0xFFBEBAC5.toInt()
        private const val COLOR_MUTED = 0xFF77737E.toInt()
        private const val COLOR_ACCENT = 0xFFA39AFF.toInt()
        private const val COLOR_ACCENT_DARK = 0xFF34305F.toInt()
        private const val COLOR_GREEN = 0xFF4CC96A.toInt()
        private const val COLOR_RED = 0xFFFF5C68.toInt()
        private const val COLOR_AMBER = 0xFFFFC857.toInt()
    }

    private enum class Tab {
        HOME,
        SMART,
        UI,
        QOL,
        LOGS,
        HELP
    }

    private lateinit var settingsRepository: GoneSmartSettingsRepository
    private lateinit var screenHost: FrameLayout
    private lateinit var mainScreen: View
    private lateinit var contentHost: FrameLayout
    private lateinit var statusHeadline: TextView
    private lateinit var statusSubline: TextView
    private lateinit var statusCard: MaterialCardView
    private lateinit var statusSummarySection: LinearLayout
    private lateinit var gmmpStatusText: TextView
    private lateinit var frameworkStatusText: TextView
    private lateinit var runtimeStatusText: TextView
    private lateinit var compatibilityText: TextView
    private var updateStatusText: TextView? = null
    private var updateVersionText: TextView? = null
    private var updateState: GitHubReleaseChecker.State = GitHubReleaseChecker.State.Checking
    private var updateCheckRunning = false
    private lateinit var logTextView: TextView
    private lateinit var logCountText: TextView
    private var diagnosticStatusText: TextView? = null
    private var diagnosticRecordingButton: MaterialButton? = null
    private var diagnosticRootButton: MaterialButton? = null
    private var diagnosticCaptureBusy = false
    private var diagnosticGrantBusy = false
    private var diagnosticBufferBusy = false
    private var diagnosticBufferStatusText: TextView? = null
    private var diagnosticBufferChangeButton: MaterialButton? = null
    private var diagnosticBufferRestoreButton: MaterialButton? = null
    private var diagnosticBufferResetCheckedThisSession = false
    private var minimumRatingSlider: Slider? = null
    private var minimumRatingValueText: TextView? = null
    private var ratingFallbackRow: LinearLayout? = null
    private var ratingFallbackSubtitle: TextView? = null
    private var ratingFallbackDefaultSubtitle: CharSequence? = null

    private val switches = linkedMapOf<String, SwitchMaterial>()
    private val settingRows = linkedMapOf<String, View>()
    private val providerWeightCards = linkedMapOf<String, View>()
    private val providerWeightSliders = linkedMapOf<String, Slider>()
    private var playlistSizeWeightingCardView: View? = null
    private val tabButtons = linkedMapOf<Tab, LinearLayout>()
    private val tabIconBackgrounds = linkedMapOf<Tab, FrameLayout>()
    private val tabLabels = linkedMapOf<Tab, TextView>()
    private var genreCountBadge:TextView?=null
    private var tagCountBadge:TextView?=null
    private val tagCountListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
        if(key==TagImportStore.COUNT) updateTagCount()
    }
    private fun updateTagCount() {
        val tags=TagImportStore.count(this)
        val genres=TagImportStore.count(this,true)
        fun badge(view:TextView?,n:Int) {
            view?.apply {
                text=n.toString()
                contentDescription="$n new tracks to review"
                visibility=if(n>0) View.VISIBLE else View.GONE
            }
        }
        badge(tagCountBadge,tags)
        badge(genreCountBadge,genres)
        qolWrappedDot?.visibility=if(tags>0 || genres>0 || WrappedNoticeStore.pending(this)!=null) View.VISIBLE else View.GONE
    }
    private var qolWrappedDot: View? = null
    private var shownQoLNoticeKey: String? = null

    private var refreshAudioFolders: (() -> Unit)? = null
    private val audioFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val granted = AudioFileAccess.grant(this, uri)
            refreshAudioFolders?.invoke()
            Toast.makeText(this, if (granted) "Read access saved. Add other folders or start the scan."
                else "Select a local music folder on your SD card or phone.", Toast.LENGTH_LONG).show()
        }
    }

    private var scanMissingAudio = false
    private val musicAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) AudioScanWorker.schedule(this, missing = scanMissingAudio)
        else Toast.makeText(this, "Allow the music folder, then retry.", Toast.LENGTH_LONG).show()
    }

    private val diagnosticNotificationRequest =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startDiagnosticRecording()
            } else {
                CompanionDialogBuilder(this)
                    .setTitle("Notification required")
                    .setMessage(
                        "Continuous recording needs a visible Android notification so you can see " +
                            "when logging is active and stop it. Allow notifications for GoneSmart to use this mode. " +
                            "The Save last 5 minutes button remains available."
                    )
                    .setPositiveButton("OK", null)
                    .show()
            }
        }

    private val handler = Handler(Looper.getMainLooper())
    private var activeTab = Tab.HOME
    private var lastServiceAvailable = false

    private var foreground = false
    private var moduleRevision = Revision.CHECKING
    private var cancelRevision: Runnable? = null
    private var lastTarget: Boolean? = null
    private var nextRevisionCheck = 0L

    private fun clearRevision() {
        cancelRevision?.run()
        cancelRevision = null
        lastTarget = null
        moduleRevision = Revision.CHECKING
        nextRevisionCheck = 0L
    }

    private fun checkRevision(installed: Boolean, target: Boolean) {
        if (!foreground || activeTab != Tab.HOME || !installed) {
            clearRevision()
            return
        }
        if (lastTarget != target) {
            clearRevision()
            lastTarget = target
        }
        val now = SystemClock.elapsedRealtime()
        if (cancelRevision != null || now < nextRevisionCheck) return
        cancelRevision = ModuleRevisionCheck.request(applicationContext) { loaded ->
            cancelRevision = null
            val state = StatusHealthPolicy.revision(BuildConfig.GIT_REVISION, loaded)
            if (state == Revision.RESTART && state != moduleRevision) {
                Log.i("GoneSmart","Home | GMMP restart required | installed="+BuildConfig.GIT_REVISION+" loaded="+loaded)
            }
            moduleRevision = state
            nextRevisionCheck = SystemClock.elapsedRealtime() + when {
                target && state == Revision.UNKNOWN -> 10000L
                state == Revision.RESTART -> 30000L
                else -> 60000L
            }
            refreshStatus()
        }
    }

    private val statusTicker = object : Runnable {
        override fun run() {
            refreshStatus()
            updateAudioBadge()
            if (activeTab == Tab.LOGS) {
                refreshLogs()
            }
            handler.postDelayed(this, 1500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = COLOR_BG
        window.navigationBarColor = COLOR_NAV
        window.decorView.systemUiVisibility = 0

        settingsRepository = GoneSmartSettingsRepository(this)
        settingsRepository.synchronizeWithFramework()

        mainScreen = buildRoot()
        screenHost = FrameLayout(this).apply { addView(mainScreen) }
        setContentView(screenHost)
        showTab(Tab.HOME)
        refreshSettingsSwitches()
        refreshStatus()
        if (savedInstanceState == null) {
            showGmmpUpdateWarningIfNeeded()
        }
        checkForUpdates()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        settingsRepository.synchronizeWithFramework()
        if (AudioScanWorker.prefs(this).getBoolean("auto", false)) AudioMaintenance.configure(this, true)
        refreshSettingsSwitches()
        refreshStatus()
        val wrappedNotice = WrappedNoticeStore.pending(this)
        qolWrappedDot?.visibility =
            if (wrappedNotice != null) View.VISIBLE else View.GONE
        TagImportStore.prefs(this).registerOnSharedPreferenceChangeListener(tagCountListener)
        TagImportStore.prefs(this,true).registerOnSharedPreferenceChangeListener(tagCountListener)
        updateTagCount()
        if (activeTab == Tab.QOL &&
            wrappedNotice?.key != shownQoLNoticeKey
        ) {
            showTab(Tab.QOL)
        }
        handler.removeCallbacks(statusTicker)
        handler.post(statusTicker)
    }

    override fun onPause() {
        TagImportStore.prefs(this).unregisterOnSharedPreferenceChangeListener(tagCountListener)
        TagImportStore.prefs(this,true).unregisterOnSharedPreferenceChangeListener(tagCountListener)
        foreground = false
        clearRevision()
        handler.removeCallbacks(statusTicker)
        super.onPause()
    }

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BG)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        root.addView(buildHeader())

        contentHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(contentHost)
        root.addView(buildBottomNavigation())

        return root
    }

    private fun buildHeader(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(16), dp(22), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(92)
            )
        }

        row.addView(buildBrandIcon())

        row.addView(textView("GoneSmart", 29f, COLOR_TEXT, bold = true).apply {
            setPadding(dp(14), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(textView("v${BuildConfig.VERSION_NAME}", 15f, COLOR_TEXT_SECONDARY).apply {
            gravity = Gravity.CENTER
            background = rounded(COLOR_SURFACE_2, 28f)
            setPadding(dp(17), dp(9), dp(17), dp(9))
        })

        return row
    }

    private fun buildBrandIcon(): View {
        val holder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
        }

        val logo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageResource(R.drawable.gonesmart_logo_round)
            contentDescription = "GoneSmart"
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER)
        }

        holder.addView(logo)
        return holder
    }

    private fun buildBottomNavigation(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(COLOR_NAV)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(82)
            )
        }

        addNavItem(bar, Tab.HOME, "Home", R.drawable.ic_gs_home)
        addNavItem(bar, Tab.SMART, "Smart DJ", R.drawable.ic_gs_auto_dj_headphones)
        addNavItem(bar, Tab.UI, "UI", R.drawable.ic_gs_ui)
        addNavItem(bar, Tab.QOL, "QoL", R.drawable.ic_gs_sparkles)
        addNavItem(bar, Tab.LOGS, "Logs", R.drawable.ic_gs_terminal)
        addNavItem(bar, Tab.HELP, "Help", R.drawable.ic_gs_help)

        return bar
    }

    private fun addNavItem(parent: LinearLayout, tab: Tab, label: String, iconRes: Int) {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { showTab(tab) }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        val iconHolder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(36))
        }
        val icon = ImageView(this).apply {
            setImageDrawable(AppCompatResources.getDrawable(this@MainActivity, iconRes))
            imageTintList = ColorStateList.valueOf(COLOR_TEXT_SECONDARY)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = FrameLayout.LayoutParams(dp(25), dp(25), Gravity.CENTER)
        }
        iconHolder.addView(icon)
        if (tab == Tab.QOL) {
            // A new monthly/yearly recap belongs to Quality of Life.
            // Keep its dot visible until the user actually opens Wrapped,
            // not merely when they switch to the QoL tab.
            val dot = View(this).apply {
                background = rounded(COLOR_AMBER, 8f)
                visibility = if (TagImportStore.count(this@MainActivity)>0 || TagImportStore.count(this@MainActivity,true)>0 || WrappedNoticeStore.pending(this@MainActivity) != null)
                    View.VISIBLE else View.GONE
            }
            iconHolder.addView(dot, FrameLayout.LayoutParams(dp(9), dp(9),
                Gravity.TOP or Gravity.RIGHT).apply {
                topMargin = dp(3)
                rightMargin = dp(11)
            })
            qolWrappedDot = dot
        }
        item.addView(iconHolder)

        val labelView = textView(label, 13f, COLOR_TEXT_SECONDARY, bold = false).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        item.addView(labelView)

        parent.addView(item)
        tabButtons[tab] = item
        tabIconBackgrounds[tab] = iconHolder
        tabLabels[tab] = labelView
        item.tag = icon
    }

    private fun showTab(tab: Tab) {
        closeAudioPage?.invoke()
        closeAudioPage = null
        audioBadge = null
        activeTab = tab
        providerBadges.clear()
        switches.clear()
        settingRows.clear()
        providerWeightCards.clear()
        providerWeightSliders.clear()
        playlistSizeWeightingCardView = null
        minimumRatingSlider = null
        minimumRatingValueText = null
        contentHost.removeAllViews()

        val view = when (tab) {
            Tab.HOME -> buildHomePage()
            Tab.SMART -> buildSmartPage()
            Tab.UI -> buildUiPage()
            Tab.QOL -> buildQoLPage()
            Tab.LOGS -> buildLogsPage()
            Tab.HELP -> buildHelpPage()
        }
        contentHost.addView(view)

        tabButtons.forEach { (candidate, item) ->
            val selected = candidate == tab
            val icon = item.tag as ImageView
            val color = if (selected) COLOR_TEXT else COLOR_TEXT_SECONDARY
            icon.imageTintList = ColorStateList.valueOf(color)
            tabLabels[candidate]?.apply {
                setTextColor(color)
                setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
            }
            tabIconBackgrounds[candidate]?.background =
                if (selected) rounded(COLOR_ACCENT_DARK, 24f) else null
        }

        if (tab == Tab.LOGS) refreshLogs()
        refreshUpdateStatus()
        refreshStatus()
    }

    private fun buildHomePage(): View {
        val container = pageContainer()
        container.addView(sectionTitle("STATUS"))

        statusCard = card().apply {
            setContentPadding(0, 0, 0, 0)
            clipToOutline = true
        }
        val statusContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        statusSummarySection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(16))
        }
        statusHeadline = textView("Checking module…", 21f, COLOR_TEXT, bold = true)
        statusSubline = textView("Waiting for Xposed service", 15f, COLOR_TEXT_SECONDARY).apply {
            setPadding(0, dp(5), 0, 0)
        }
        statusSummarySection.addView(statusHeadline)
        statusSummarySection.addView(statusSubline)
        statusContent.addView(statusSummarySection)
        // The only separator remains directly below the aggregate status.
        // The following health rows are contiguous colored sections of this
        // same outer card, not nested cards of their own.
        statusContent.addView(divider())

        gmmpStatusText = statusRow("GoneMAD Music Player", "Checking…")
        frameworkStatusText = statusRow("Xposed framework", "Checking…")
        runtimeStatusText = statusRow("GoneSmart state", "Idle")
        compatibilityText = statusRow(
            "Compatibility",
            "Tested with ${GmmpCompatibilityPolicy.TESTED_VERSION}"
        )

        statusContent.addView(gmmpStatusText)
        statusContent.addView(frameworkStatusText)
        statusContent.addView(runtimeStatusText)
        statusContent.addView(compatibilityText)
        statusCard.addView(statusContent)
        container.addView(statusCard)

        container.addView(verticalGap(14))
        container.addView(actionButton("Open GoneMAD Music Player") { openGmmp() })
        container.addView(verticalGap(10))
        container.addView(outlineButton("Restart GMMP") { restartGmmp() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        container.addView(verticalGap(24))
        container.addView(sectionTitle("UPDATES"))
        val updateCard = card()
        val updateContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(19), dp(18), dp(19), dp(18))
        }
        updateContent.addView(textView("Installed v${BuildConfig.VERSION_NAME}", 15f, COLOR_TEXT, bold = true))
        updateStatusText = textView("Checking GitHub Releases…", 16f, COLOR_TEXT_SECONDARY).apply {
            setPadding(0, dp(12), 0, dp(3))
        }
        updateVersionText = textView("", 13f, COLOR_MUTED)
        updateContent.addView(updateStatusText)
        updateContent.addView(updateVersionText)
        updateCard.addView(updateContent)
        container.addView(updateCard)
        container.addView(verticalGap(12))
        container.addView(actionButton("Add to Obtainium") { openObtainium() })
        container.addView(verticalGap(10))
        container.addView(outlineButton("Check for updates") { checkForUpdates() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        container.addView(verticalGap(10))
        container.addView(outlineButton("View GitHub releases") {
            openUrl("https://github.com/alagga/GoneSmart/releases")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        refreshUpdateStatus()

        container.addView(verticalGap(24))
        container.addView(sectionTitle("FEATURES"))
        container.addView(infoCard(
            title = "Smart DJ",
            body = "Smarter recommendations for your local library, directly in GMMP's Auto-DJ. GMMP still controls playback and its queue; configure recommendation and fallback options in the Smart DJ tab."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "UI extensions",
            body = "Optional GMMP extensions independent of Smart DJ: playlist and Smart-Playlist folders, multi-selection, Playlist Link, Flip and Track Auto-DJ. Configure them in the UI tab."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "Quality of Life",
            body = "Listening recaps and handy music-library extras live in the QoL tab."
        ))
        container.addView(verticalGap(24))
        container.addView(sectionTitle("SETTINGS"))
        container.addView(infoCard(
            title = "Settings apply live",
            body = "Changes in Smart DJ and UI take effect while GMMP is running. Home checks the loaded GoneSmart build. Use Restart GMMP if the player row asks you to."
        ))

        return scrollPage(container)
    }

    private fun buildQoLPage(): View {
        val container = pageContainer()
        container.addView(pageTitle("Quality of Life"))
        container.addView(textView(
            "Your music highlights and practical library tools, all in one place.",
            14f, COLOR_TEXT_SECONDARY
        ))
        container.addView(verticalGap(24))
        container.addView(sectionTitle("GMMP WRAPPED"))
        val wrappedNotice = WrappedNoticeStore.pending(this)
        shownQoLNoticeKey = wrappedNotice?.key
        // Match the native GoneSmart setting-group rows instead of drawing a
        // separate accented card around Wrapped. A single entire-row click
        // target is also easier to use than the old nested purple button.
        val wrappedCard = card().apply {
            setContentPadding(0, dp(4), 0, dp(4))
        }
        val wrappedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(13), dp(14), dp(13))
            minimumHeight = dp(76)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                startActivity(Intent(this@MainActivity, WrappedActivity::class.java))
            }
        }
        val glyph = textView("✦", 22f, COLOR_ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(withAlpha(COLOR_ACCENT, 0.18f), 14f)
        }
        wrappedRow.addView(glyph, LinearLayout.LayoutParams(dp(46), dp(46)))
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(8), 0)
        }
        val headline = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headline.addView(textView("GMMP Wrapped", 16f, COLOR_TEXT, bold = true))
        if (wrappedNotice != null) {
            headline.addView(textView("NEW", 11f, COLOR_BG, bold = true).apply {
                background = rounded(COLOR_AMBER, 12f)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(9) })
        }
        labels.addView(headline)
        labels.addView(textView(
            wrappedNotice?.label ?: "Your music. Your highlights. Your story.",
            13f, COLOR_TEXT_SECONDARY
        ).apply { setPadding(0, dp(3), 0, 0) })
        wrappedRow.addView(labels, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))
        wrappedRow.addView(CompanionActionButtons.chevron(this))
        wrappedCard.addView(wrappedRow)
        container.addView(wrappedCard)
        container.addView(verticalGap(28))
        container.addView(sectionTitle("LIBRARY TOOLS"))
        fun checkerCard(genre:Boolean) {
            val tagCard=card().apply {
                setContentPadding(dp(20),dp(18),dp(20),dp(18))
                isClickable=true
                isFocusable=true
                setOnClickListener {
                    startActivity(Intent(this@MainActivity,TagAuditActivity::class.java)
                        .putExtra("genres_only",genre)
                        .putExtra(TagImportStore.INBOX,TagImportStore.count(this@MainActivity,genre)>0))
                }
            }
            val tagContent=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
            val tagTitle=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
            tagTitle.addView(textView(if(genre) "Genre Checker" else "ID3 Tag Checker",17f,COLOR_TEXT,true),LinearLayout.LayoutParams(0,-2,1f))
            val badge=textView("",13f,0xFF211500.toInt(),true).apply {
                gravity=Gravity.CENTER
                minimumWidth=dp(24)
                minimumHeight=dp(24)
                setPadding(dp(7),0,dp(7),0)
                background=rounded(COLOR_AMBER,12f)
            }
            tagTitle.addView(badge)
            if(genre) genreCountBadge=badge else tagCountBadge=badge
            updateTagCount()
            tagContent.addView(tagTitle)
            tagContent.addView(textView(if(genre) "Clean up genres locally, review missing styles and check new imports." else "Check MP3 tags locally, review suggestions and undo changes.",14f,COLOR_TEXT_SECONDARY)
                .apply { setPadding(0,dp(7),0,0) })
            tagCard.addView(tagContent)
            container.addView(tagCard)
        }
        checkerCard(false)
        container.addView(verticalGap(12))
        checkerCard(true)
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "Date Added Reconstruction",
            body = "Review personal or release chronology for the earliest bulk import. Read-only preview."
        ).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                startActivity(Intent(this@MainActivity, DateAddedReconstructionActivity::class.java))
            }
        })

        return scrollPage(container)
    }

    private var closeAudioPage: (() -> Unit)? = null
    private var audioBadge: TextView? = null
    private fun updateAudioBadge() {
        val badge = audioBadge ?: return
        val on = switches[GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_ENABLED]?.isChecked == true
        val count = AudioScanWorker.prefs(this).getInt("available", -1)
        badge.text = when {
            !on -> "Off"
            count < 0 -> "On • checking index…"
            count == 0 -> "On • scan needed"
            else -> "On • $count indexed"
        }
        badge.setTextColor(if (!on) COLOR_TEXT_SECONDARY else if (count > 0) COLOR_GREEN else COLOR_AMBER)
    }

    override fun onDestroy() {
        closeAudioPage?.invoke()
        closeAudioPage = null
        super.onDestroy()
    }

    private inner class AudioPanel(private val testPage: Boolean) {
        private val app = this@MainActivity
        private val prefs = AudioScanWorker.prefs(app)
        private val worker = androidx.work.WorkManager.getInstance(app)
        private val jobs = worker.getWorkInfosForUniqueWorkLiveData(AudioScanWorker.JOB)
        private val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        private var closed = false
        private var busy = true
        @Volatile private var revision = 0
        private var songs = emptyMap<String, AudioSong>()
        private var indexed = emptySet<String>()
        private var failures = emptyMap<String, String>()
        private var groups = emptyMap<String, Int>()
        private var sizes = ""
        private var installed = false
        private var accessChecks = emptyMap<String, Boolean>()
        private fun column() = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }
        private val body = column()
        private val scroll = ScrollView(app)
        private val ui = LibraryToolUi(app)
        private var folderDialog: android.app.Dialog? = null
        private var folderContent: LinearLayout? = null
        private val status = textView("", 15f, COLOR_ACCENT, true)
        private val details = textView("", 13f, COLOR_TEXT_SECONDARY)
        private fun bar() = ui.progress().apply {
            isIndeterminate = false
            visibility = View.VISIBLE
            max = 100
        }
        private val meter = bar()
        private fun add(view: View, space: Int = 10) {
            body.addView(verticalGap(space))
            body.addView(view)
        }
        private fun hint(label: String) = add(textView(label, 14f, COLOR_TEXT_SECONDARY))
        private fun heading(label: String) = add(sectionTitle(label.uppercase(java.util.Locale.ROOT)), 12)

        private fun progress() {
            status.text = prefs.getString("status", "Open GMMP to get started")
            details.text = AudioScanPolicy.displayProgress(prefs.getString("progress", "").orEmpty())
            meter.visibility = if (details.text.isEmpty()) View.GONE else View.VISIBLE
            meter.progress = prefs.getInt("done", 0) * 100 / prefs.getInt("total", 1).coerceAtLeast(1)
        }

        private fun load() {
            val grants = AudioFileAccess.folders(app).map { it.second }
            executor.execute {
                try {
                    val catalog = AudioCatalog.read(app).associateBy { it.path }
                    val (known, errors) = AudioIndex(app).use { it.stamps().keys to it.failures() }
                    val byFolder = catalog.keys.groupBy { path ->
                        grants.firstOrNull { AudioTreePath.documentId(it, path) != null } ?: AudioTreePath.suggest(path)
                    }
                    val folders = byFolder.entries.mapNotNull { (id, paths) ->
                        id?.let { it to paths.size }
                    }.toMap()
                    val model = File(noBackupFilesDir, AudioScanWorker.MODEL)
                    val db = getDatabasePath("audio-effnet-v1.db")
                    val access = AudioFileAccess(app)
                    val checks = folders.keys.associateWith { id ->
                        val paths = byFolder[id].orEmpty()
                        val failed = paths.filter { errors[it]?.startsWith("File missing") == true ||
                            errors[it]?.startsWith("Cannot open") == true }
                        val sample = paths.firstOrNull { it !in errors } ?: paths.first()
                        val readable = if (id in grants) access.hasTreeAccess(sample)
                            else access.open(sample)?.use { true } == true
                        readable && (failed.isEmpty() || (failed.size <= 5 && failed.all {
                            access.open(it)?.use { true } == true
                        }))
                    }
                    val ready = model.length() == 18027718L
                    val summary = "Model %.1f MB • Index %.1f MB".format(model.length()/1e6, db.length()/1e6)
                    runOnUiThread {
                        if (closed) return@runOnUiThread
                        songs = catalog
                        indexed = known
                        failures = errors
                        groups = folders
                        installed = ready
                        accessChecks = checks
                        sizes = summary
                        render()
                    }
                } catch (_: Exception) {
                    runOnUiThread { if (!closed) hint("Could not read the audio index. Reopen this panel to retry.") }
                }
            }
        }

        private fun render(once: RecommendationProvider? = null) {
            revision++
            body.removeAllViews()
            scroll.scrollTo(0, 0)
            if (testPage) similar(once) else {
                overview()
                folderContent?.let { folders(it) }
            }
        }

        private fun scan(missing: Boolean = false) {
            scanMissingAudio = missing
            val permission = if (android.os.Build.VERSION.SDK_INT >= 33)
                android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE
            if (AudioFileAccess.folders(app).isNotEmpty() ||
                checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                AudioScanWorker.schedule(app, missing = missing)
            else musicAccess.launch(permission)
        }

        private fun refreshButton() {
            add(outlineButton("Refresh from GMMP") {
                AudioScanWorker.schedule(app, catalogOnly = true)
            }.apply { isEnabled = !busy })
        }

        // A refresh detaches only the direct children of body. Keep the entire
        // progress card together so its nested views never acquire a second parent.
        private val storageLabel = textView("", 13f, COLOR_TEXT_SECONDARY)
        private val progressCard = card().apply {
            addView(column().apply {
                setPadding(dp(14), dp(12), dp(14), dp(12))
                addView(status)
                addView(meter)
                addView(details)
                addView(verticalGap(8))
                addView(storageLabel)
            })
        }

        private fun overview() {
            progress()
            val pending = groups.keys.count { accessChecks[it] != true }
            val verified = groups.isNotEmpty() && pending == 0 && groups.values.sum() == songs.size
            val folderState = when {
                verified -> "✓ Access checked"
                groups.isEmpty() || pending == 0 -> "Check music folders before scanning"
                else -> "$pending to check • Tap to allow access"
            }
            val folderRow = LinearLayout(app).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(14), dp(12))
                addView(column().apply {
                    addView(textView("Music folders", 16f, COLOR_TEXT, true))
                    addView(textView(folderState, 13f, if (verified) COLOR_GREEN else COLOR_AMBER, true))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(CompanionActionButtons.chevron(app))
            }
            add(card().apply {
                addView(folderRow)
                isFocusable = true
                setOnClickListener { showFolders() }
            })
            val modelStatus = if (installed) "Downloaded • 18 MB" else "18 MB • Required for scanning"
            add(infoCard("Discogs-EffNet", modelStatus, if (installed) null else ({
                actionButton("Download model") {
                    AudioScanWorker.schedule(app, modelOnly = true)
                }.apply { isEnabled = !busy }
            })))
            heading("GMMP LIBRARY")
            val count = if (songs.isEmpty()) indexed.size else indexed.count { it in songs }
            storageLabel.text = "$count indexed\n$sizes"
            add(progressCard)
            val removed = prefs.getInt("removed", 0)
            if (removed > 0) hint("$removed removed from the audio index after GMMP sync.")
            if (busy) {
                add(outlineButton("Stop scan") {
                    worker.cancelUniqueWork(AudioScanWorker.JOB)
                    prefs.edit().putString("status", "Stopped • saved songs kept").apply()
                })
            } else {
                if (indexed.isEmpty()) {
                    add(actionButton("Full scan") { scan() })
                } else {
                    add(actionButton("Scan missing & retry") { scan(missing = true) })
                    add(outlineButton("Full scan") { scan() })
                }
            }
            if (failures.isNotEmpty()) {
                heading("Skipped songs • ${failures.size}")
                val list = column()
                add(outlineButton("Show details") {
                    if (list.childCount > 0) list.removeAllViews() else {
                        failures.entries.take(50).forEach { (path, reason) ->
                            list.addView(textView(songs[path]?.label ?: File(path).name, 14f, COLOR_TEXT, true))
                            list.addView(textView("$reason\n$path", 12f, COLOR_TEXT_SECONDARY))
                            list.addView(verticalGap(8))
                        }
                        if (failures.size > 50) list.addView(textView("Showing first 50", 12f, COLOR_TEXT_SECONDARY))
                    }
                })
                add(list, 0)
            }
            add(toggleCard("Auto-scan new songs", "Checks after supported GMMP imports and daily. A new mix can analyze its starting song first.", SwitchMaterial(app).apply {
                isChecked = prefs.getBoolean("auto", false)
                setOnCheckedChangeListener { _, on ->
                    prefs.edit().putBoolean("auto", on).apply()
                    AudioMaintenance.configure(app, on)
                }
            }), 18)
            hint("Open GMMP first. You can listen and scan on battery. Scans slow down when hot and pause at critical heat.")
            hint("Audio and results stay on this device. Discogs-EffNet by MTG, Universitat Pompeu Fabra • CC BY-NC-SA 4.0 • Non-commercial use.")
            if (!busy && (indexed.isNotEmpty() || File(noBackupFilesDir, AudioScanWorker.MODEL).exists())) {
                add(CompanionActionButtons.destructive(app, "Delete model and index") {
                    CompanionDialogBuilder(app).setTitle("Delete audio analysis?")
                        .setMessage("Remove the model, catalog and saved results. Your music is untouched.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete") { _, _ -> AudioScanWorker.schedule(app, clear = true) }.show()
                }, 18)
            }
        }

        private fun pick(id: String?) {
            val target = id?.let { android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", it) }
            try { audioFolderPicker.launch(target) }
            catch (_: ActivityNotFoundException) {
                Toast.makeText(app, "Android folder picker unavailable.", Toast.LENGTH_LONG).show()
            }
        }

        private fun folderCard(row: View, note: View? = null) = card().apply {
            addView(column().apply {
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addView(row)
                if (note != null) {
                    addView(verticalGap(6))
                    addView(note)
                }
            })
        }

        private fun showFolders() {
            if (folderDialog != null) return
            val list = column().apply { setPadding(dp(20), 0, dp(20), dp(8)) }
            folderContent = list
            folders(list)
            folderDialog = CompanionDialogBuilder(app).setTitle("Music folders")
                .setView(ScrollView(app).apply { addView(list) })
                .setPositiveButton("Done", null).show().also { dialog ->
                    dialog.setOnDismissListener { folderDialog = null; folderContent = null }
                }
        }

        private fun folders(list: LinearLayout) {
            list.removeAllViews()
            fun add(view: View) {
                list.addView(verticalGap(8))
                list.addView(view)
            }
            fun heading(label: String) = add(sectionTitle(label.uppercase(java.util.Locale.ROOT)))
            fun hint(label: String) = add(textView(label, 14f, COLOR_TEXT_SECONDARY))
            hint("Allow access to each folder that needs it, then confirm “Use this folder” in Android. Only GMMP songs are scanned. A check tests a sample file per folder.")
            add(outlineButton("Refresh from GMMP") {
                AudioScanWorker.schedule(app, catalogOnly = true)
            }.apply { isEnabled = !busy })
            val grants = AudioFileAccess.folders(app).associate { it.second to it.first }
            val suggestions = groups.filterKeys { it !in grants }
            if (songs.isEmpty()) hint("Open GMMP and refresh to list folders.")
            if (suggestions.isNotEmpty()) heading("Suggested folders")
            suggestions.entries.sortedByDescending { it.value }.forEach { (id, count) ->
                val row = LinearLayout(app).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(textView(id.replaceFirst("primary:", "Phone:").replaceFirst(":", " / ") + "\n$count songs", 14f, COLOR_TEXT),
                    LinearLayout.LayoutParams(0, -2, 1f))
                if (accessChecks[id] == true) {
                    row.addView(textView("✓ Readable", 13f, COLOR_GREEN, true))
                } else row.addView(outlineButton("Allow") { pick(id) }, LinearLayout.LayoutParams(-2, -2))
                add(folderCard(row))
            }
            if (grants.isNotEmpty()) heading("Allowed folders")
            for ((id, uri) in grants) {
                val row = LinearLayout(app).apply { gravity = Gravity.CENTER_VERTICAL }
                val count = groups[id]?.let { " • $it songs" }.orEmpty()
                row.addView(textView(id.replaceFirst("primary:", "Phone:").replaceFirst(":", " / ") + count, 13f, COLOR_TEXT),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(outlineButton("Remove") {
                    runCatching { AudioFileAccess.revoke(app, uri) }
                        .onFailure { Toast.makeText(app, "Could not remove access.", Toast.LENGTH_SHORT).show() }
                    load()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val ok = accessChecks[id] == true
                add(folderCard(row, textView(if (ok) "Granted • sample readable" else "Grant saved • access not verified",
                    13f, if (ok) COLOR_GREEN else COLOR_AMBER)))
            }
            add(outlineButton("Choose another folder") { pick(null) })
        }

        private var selectedProvider: RecommendationProvider? = null
        private var reference: AudioSong? = null
        private var queryText = ""
        private var testing = false
        private fun sourceName() = selectedProvider?.let { ProviderDashboard.name(it) } ?: "Current setup"

        private fun similar(once: RecommendationProvider?) {
            val sources = listOf<RecommendationProvider?>(null) +
                RecommendationProvider.entries.sortedBy { RecommendationProviderRegistry.require(it).networkRequired }
            heading("Recommendation source")
            add(CompanionActionButtons.selector(app, sourceName() + "   ▾") {
                val labels = sources.map { id ->
                    if (id == null) "Current setup"
                    else ProviderDashboard.name(id) + if (RecommendationProviderRegistry.require(id).networkRequired) " · Online" else ""
                }
                CompanionDialogBuilder(app).setTitle("Recommendation source")
                    .setItems(labels.toTypedArray()) { _, index ->
                        selectedProvider = sources[index]
                        render()
                    }.show()
            }.apply { isEnabled = !testing })
            val source = selectedProvider
            val online = source?.let { RecommendationProviderRegistry.require(it).networkRequired } == true
            val policy = RecommendationProviderPolicy.from(settingsRepository.read())
            if (source == null) hint("One song with your enabled sources and weights. Online sources receive track details. Queue and listening history stay unchanged.")
            if (source != null && online && !policy.isEnabled(source)) {
                hint("This source is off. You can allow one online test without turning it on.")
            }
            if (songs.isEmpty()) {
                hint("Open GMMP, then load the song list. No audio scan required for other providers.")
                refreshButton()
                return
            }
            if (busy) hint("Scan in progress • using the latest available GMMP catalog.")
            val picked = reference
            if (picked != null) {
                heading("REFERENCE SONG")
                add(textView(picked.label, 16f, COLOR_TEXT, true))
                add(outlineButton("Change song") { reference = null; render() }.apply { isEnabled = !testing })
                val results = column()
                fun start(approved: RecommendationProvider?) {
                    if (closed || testing || selectedProvider != source || reference != picked) return
                    testing = true
                    render(approved)
                }
                val run = actionButton("Get recommendations") {
                    if (source != null && online &&
                        !RecommendationProviderPolicy.from(settingsRepository.read()).isEnabled(source)) {
                        val fields = when (source) {
                            RecommendationProvider.LISTENBRAINZ -> "artist, title and music IDs"
                            RecommendationProvider.LASTFM -> "artist, title, tags and music IDs"
                            else -> "artist and title"
                        }
                        CompanionDialogBuilder(app).setTitle("Test ${sourceName()} once?")
                            .setMessage("Share the selected song’s $fields with ${sourceName()} for this test only? Audio stays on your device. The source stays off.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("OK") { _, _ -> start(source) }.show()
                    } else start(null)
                }
                if (!testing) add(run)
                add(results)
                if (!testing) return
                val token = revision
                val catalog = songs
                results.addView(textView("Finding similar songs…", 14f, COLOR_ACCENT))
                executor.execute {
                    val start = System.nanoTime()
                    val rows = runCatching {
                        if (source == RecommendationProvider.LOCAL_AUDIO) {
                            AudioIndex(app).use { db ->
                                if (picked.path !in db.stamps()) listOf("Scan this song in Local Audio first.")
                                else {
                                    val hits = db.neighbors(listOf(picked.path), 60, catalog.keys)[picked.path].orEmpty()
                                        .filterNot { catalog[it.path]?.label.equals(picked.label, true) }
                                        .distinctBy { catalog[it.path]?.label?.lowercase() }.take(20)
                                    listOf("${hits.size} audio matches") +
                                        hits.map { "${(it.score * 100).toInt()}%   ${catalog[it.path]?.label}" }
                                }
                            }
                        } else SimilarityPreview.request(applicationContext, picked, source, once)
                    }.getOrElse { listOf("Test unavailable. Open GMMP and retry.") }
                    val ms = (System.nanoTime() - start) / 1000000
                    runOnUiThread {
                        if (closed || token != revision) return@runOnUiThread
                        testing = false
                        render()
                        heading("RESULTS • $ms ms")
                        rows.forEachIndexed { index, label ->
                            add(textView(label, 14f, if (index == 0) COLOR_TEXT_SECONDARY else COLOR_TEXT))
                            if (index > 0 && source == RecommendationProvider.LOCAL_AUDIO)
                                add(bar().apply { progress = label.substringBefore('%').toIntOrNull() ?: 0 }, 3)
                            else if (index > 0) add(divider(), 8)
                        }
                    }
                }
                return
            }
            val search = android.widget.EditText(app).apply {
                hint = "Search GMMP by artist or title"
                setTextColor(COLOR_TEXT)
                setHintTextColor(COLOR_TEXT_SECONDARY)
                setSingleLine()
                setText(queryText)
            }
            add(search)
            val results = column()
            add(results)
            fun filter(query: String) {
                queryText = query
                val token = ++revision
                val catalog = songs
                executor.execute {
                    if (token != revision) return@execute
                    val choices = catalog.values.asSequence().filter { it.label.contains(query, true) }.take(40).toList()
                    runOnUiThread {
                        if (closed || token != revision) return@runOnUiThread
                        results.removeAllViews()
                        results.addView(textView(if (choices.isEmpty()) "No songs found" else "Choose a reference song", 13f, COLOR_TEXT_SECONDARY))
                        choices.forEach { song ->
                            results.addView(verticalGap(6))
                            results.addView(CompanionActionButtons.selector(app, song.label) {
                                getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
                                reference = song
                                render()
                            })
                        }
                    }
                }
            }
            search.addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) { filter(s.toString().trim()) }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            })
            filter(queryText)
            refreshButton()
        }

        private fun toggleCard(title: String, subtitle: String, toggle: SwitchMaterial): View {
            val labels = column().apply {
                setPadding(0, 0, dp(12), 0)
                addView(textView(title, 16f, COLOR_TEXT, true))
                addView(verticalGap(3))
                addView(textView(subtitle, 13f, COLOR_TEXT_SECONDARY))
            }
            toggle.contentDescription = title
            toggle.minimumHeight = dp(48)
            val row = LinearLayout(app).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(14), dp(12))
                addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
                addView(toggle)
            }
            return card().apply { addView(row) }
        }

        private fun leave() {
            closeAudioPage?.invoke()
            closeAudioPage = null
            updateAudioBadge()
        }

        fun show() {
            if (closeAudioPage != null) return
            val root = ui.root(if (testPage) "Test sources" else "Local Audio") { leave() }
            val content = ui.body(root)
            val controls = column()
            val providerSwitch = if (testPage) null else switches[GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_ENABLED]
            if (providerSwitch != null) {
                controls.addView(verticalGap(14))
                controls.addView(toggleCard("Use Local Audio", "Recommend songs by sound in Smart DJ.", providerSwitch))
            }
            controls.addView(body)
            controls.addView(verticalGap(12))
            scroll.addView(controls)
            content.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            mainScreen.visibility = View.GONE
            screenHost.addView(root)
            refreshAudioFolders = { load() }
            val updates = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> progress() }
            prefs.registerOnSharedPreferenceChangeListener(updates)
            var initial = true
            val observer = androidx.lifecycle.Observer<List<androidx.work.WorkInfo>> { entries ->
                val active = entries.any { !it.state.isFinished }
                if (initial || busy != active) {
                    val first = initial
                    initial = false
                    busy = active
                    if (!testing && (!testPage || reference == null)) {
                        if (first && !active && (testPage || !prefs.contains("catalog"))) {
                            hint("Reading GMMP songs…")
                            AudioScanWorker.schedule(app, catalogOnly = true)
                        } else load()
                    }
                }
            }
            jobs.observe(app, observer)
            val back = object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { leave() }
            }
            onBackPressedDispatcher.addCallback(app, back)
            closeAudioPage = {
                closed = true
                folderDialog?.dismiss()
                getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(root.windowToken, 0)
                // The Smart DJ page owns this switch and its settings listener.
                (providerSwitch?.parent as? ViewGroup)?.removeView(providerSwitch)
                screenHost.removeView(root)
                mainScreen.visibility = View.VISIBLE
                window.navigationBarColor = COLOR_NAV
                back.remove()
                jobs.removeObserver(observer)
                executor.shutdownNow()
                refreshAudioFolders = null
                prefs.unregisterOnSharedPreferenceChangeListener(updates)
            }
        }
    }

    private fun buildSmartPage(): View {
        val container = pageContainer()
        container.addView(pageTitle("Smart DJ"))
        container.addView(sectionTitle("GENERAL"))
        container.addView(settingGroup(listOf(
            SettingSpec(
                key = GoneSmartSettingsKeys.KEY_ENABLED,
                glyph = "✦",
                title = "Enable Smart DJ",
                subtitle = "Let GoneSmart choose music when GMMP Auto-DJ needs more tracks.",
                accent = COLOR_ACCENT
            )
        )))

        val recommendationOptions = settingsRepository.read()
        container.addView(verticalGap(24))
        container.addView(sectionTitle("RECOMMENDATION SOURCES"))
        container.addView(recommendationModeCard(recommendationOptions))
        container.addView(verticalGap(10))
        val smart = recommendationOptions.recommendationMode == RecommendationMode.SMART
        if (smart) {
            container.addView(infoCard("Smart weighting", "Choose sources below. Smart adjusts their weights using local matches, exclusive results and verified queue additions.") {
                outlineButton("Reset adaptive weights") { confirmProviderReset(true) }
            })
            container.addView(verticalGap(10))
        }
        val custom = RecommendationProviderPolicy.from(recommendationOptions).takeUnless { smart }
        container.addView(settingGroup(buildList {
            add(SettingSpec(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_PLAYLIST_ENABLED, "P", "Local Playlists", "Use your regular playlists.", COLOR_GREEN))
            add(SettingSpec(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LIBRARY_ENABLED, "A", "Local Library", "Use related albums and folders.", COLOR_GREEN))
            add(SettingSpec(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_METADATA_ENABLED, "M", "Local Metadata", "Use artists, remixes and composers.", COLOR_GREEN))
            add(SettingSpec(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LISTENING_ENABLED, "L", "Local Listening", "Learn from individual queue additions on this device. Playlist order is ignored.", COLOR_GREEN))
            add(SettingSpec(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_ENABLED, "♫", "Local Audio", "Sound similarity, scans and SD card access.", COLOR_GREEN))
        }, custom))
        container.addView(verticalGap(16))
        container.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(sectionTitle("ONLINE"), LinearLayout.LayoutParams(0, -2, 1f))
            addView(textView("Local sources recommended  ⓘ", 14f, COLOR_AMBER, bold = true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(8), 0, dp(8), 0)
            })
            contentDescription = "Online sources are optional. Why start with local sources?"
            setOnClickListener {
                CompanionDialogBuilder(this@MainActivity)
                    .setTitle("Why start with local sources?")
                    .setMessage("Smart DJ works offline. Online services receive song details and may suggest music you don’t own. Start with local sources and try an online source if you want more matches.")
                    .setPositiveButton("OK", null).show()
            }
        })
        container.addView(settingGroup(listOf(
            SettingSpec(GoneSmartSettingsKeys.KEY_PROVIDER_LISTENBRAINZ_ENABLED, "L", "ListenBrainz", "Share artist, title and music IDs with ListenBrainz.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_PROVIDER_LASTFM_ENABLED, "F", "Last.fm", "Share artist, title, tags and music IDs with Last.fm.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_PROVIDER_RECCOBEATS_ENABLED, "R", "ReccoBeats", "Share artist and title with ReccoBeats. Metadata from Spotify.", COLOR_ACCENT)
        ), custom))
        if (!smart) {
            container.addView(verticalGap(10))
            container.addView(outlineButton("Reset weights to defaults") {
                settingsRepository.resetRecommendationWeights()
                RecommendationProviderPolicy.defaultWeightPreferences().forEach { (key, value) ->
                    providerWeightSliders[key]?.value = value
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            container.addView(verticalGap(10))
            container.addView(playlistSizeWeightingCard(recommendationOptions))
        }
        container.addView(verticalGap(10))
        container.addView(recommendationVarietyCard(recommendationOptions))

        container.addView(verticalGap(24))
        container.addView(outlineButton("Test recommendation sources") { AudioPanel(true).show() })
        container.addView(verticalGap(10))
        container.addView(outlineButton("Provider statistics") {
            showProviderStatistics()
        })
        container.addView(verticalGap(24))
        container.addView(sectionTitle("MATCHING"))
        container.addView(minimumRatingCard())
        container.addView(verticalGap(10))
        container.addView(settingGroup(listOf(
            SettingSpec(GoneSmartSettingsKeys.KEY_SMART_RATING, "M", "Smart rating", "Use the median rating of the current recommendation context as a dynamic minimum. If Minimum rating is higher, the stricter value wins.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_FALLBACK_WITHOUT_RATING, "↘", "Rating fallback", "Available when Minimum rating is above zero or Smart rating is enabled. If no tracks pass, retry once without those thresholds before native GMMP fallback.", COLOR_AMBER),
            SettingSpec(GoneSmartSettingsKeys.KEY_PREFER_HIGHER_RATED, "★", "Prefer higher-rated matches", "When several tracks are suitable, favor the ones you've rated higher.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_EXCLUDE_HALF_STAR, "½", "Exclude 0.5-star tracks", "Never select tracks rated exactly half a star. This remains active even during Rating fallback.", COLOR_RED),
            SettingSpec(GoneSmartSettingsKeys.KEY_PREFER_STUDIO, "L", "Prefer studio over live", "Prefer studio recordings unless you're listening to live music.", COLOR_AMBER),
            SettingSpec(GoneSmartSettingsKeys.KEY_MATCH_QUEUE_ERA, "Y", "Match current music era", "Give a small bonus to tracks from a similar release period.", COLOR_GREEN),
            SettingSpec(GoneSmartSettingsKeys.KEY_FAVOR_RECENTLY_ADDED, "+", "Favor recently added tracks", "Favor recently added songs when you're listening to newer additions.", COLOR_GREEN),
            SettingSpec(GoneSmartSettingsKeys.KEY_PREVENT_BASE_VERSION_DUPLICATES, "≠", "Prevent version duplicates", "Block Original, Radio, Extended and Club Mix variants of the same song family. Remixes stay independent.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_PREVENT_REMIX_DUPLICATES, "R", "Prevent remix duplicates", "Block a remix when another version of the same song family is already in the current or recent queue.", COLOR_AMBER)
        )))

        container.addView(verticalGap(24))
        container.addView(sectionTitle("FALLBACK & STATUS"))
        container.addView(settingGroup(listOf(
            SettingSpec(GoneSmartSettingsKeys.KEY_FALLBACK_WHEN_NO_MATCHES, "↩", "Fallback when no matches exist", "Use regular GMMP Auto-DJ when GoneSmart finds no suitable local track.", COLOR_RED),
            SettingSpec(GoneSmartSettingsKeys.KEY_SHOW_STATUS_MESSAGES, "i", "Show status messages", "Show a short message when fallback or another important state is entered.", COLOR_ACCENT)
        )))
        container.addView(verticalGap(18))
        container.addView(infoCard(
            title = "Offline behavior",
            body = "Local sources work offline. Download the Local Audio model once before scanning. Online sources need a connection."
        ))
        refreshSettingsSwitches()
        return scrollPage(container)
    }

    private fun recommendationModeCard(options: GoneSmartOptions): View {
        val card = card().apply {
            setContentPadding(dp(20), dp(18), dp(20), dp(18))
            isClickable = true
            isFocusable = true
            setOnClickListener { showRecommendationModeDialog(options.recommendationMode) }
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            textView("Recommendation mode", 16f, COLOR_TEXT, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(textView(
            if (options.recommendationMode == RecommendationMode.SMART) "Smart" else "Custom",
            15f,
            COLOR_ACCENT,
            bold = true
        ))
        content.addView(row)
        content.addView(textView(
            if (options.recommendationMode == RecommendationMode.SMART)
                "Recommended. GoneSmart automatically balances enabled recommendation sources. Tap to customize."
            else
                "Choose your recommendation sources and how much they influence your mix.",
            13f,
            COLOR_TEXT_SECONDARY
        ).apply { setPadding(0, dp(5), 0, 0) })
        card.addView(content)
        return card
    }

    private fun showRecommendationModeDialog(current: RecommendationMode) {
        val modes = arrayOf("Smart (recommended)", "Custom")
        val checked = if (current == RecommendationMode.SMART) 0 else 1
        CompanionDialogBuilder(this)
            .setTitle("Recommendation mode")
            .setSingleChoiceItems(modes, checked) { dialog, which ->
                val selected = if (which == 0) RecommendationMode.SMART else RecommendationMode.CUSTOM
                settingsRepository.setString(
                    GoneSmartSettingsKeys.KEY_RECOMMENDATION_MODE,
                    selected.preferenceValue
                )
                dialog.dismiss()
                showTab(Tab.SMART)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun providerWeightRow(id: RecommendationProvider, policy: RecommendationProviderPolicy): View {
        val key = RecommendationProviderPolicy.weightKey(id)
        val enabled = policy.isEnabled(id)
        val value = policy.weight(id)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(60), 0, dp(18), dp(6))
            visibility = if (enabled) View.VISIBLE else View.GONE
        }
        val valueText = textView(providerWeightLabel(value), 14f, COLOR_ACCENT, bold = true)
        val slider = Slider(this).apply {
            contentDescription = ProviderDashboard.name(id) + " weight"
            valueFrom = RecommendationProviderPolicy.MIN_PROVIDER_WEIGHT.toFloat()
            valueTo = RecommendationProviderPolicy.MAX_PROVIDER_WEIGHT.toFloat()
            stepSize = 0.05f
            this.value = value.toFloat().coerceIn(valueFrom, valueTo)
            trackActiveTintList = ColorStateList.valueOf(COLOR_ACCENT)
            trackInactiveTintList = ColorStateList.valueOf(0xFF494650.toInt())
            thumbTintList = ColorStateList.valueOf(COLOR_ACCENT)
            haloTintList = ColorStateList.valueOf(withAlpha(COLOR_ACCENT, 0.20f))
            setLabelFormatter { providerWeightLabel(it.toDouble()) }
            isEnabled = enabled
            addOnChangeListener { slider, sliderValue, fromUser ->
                valueText.text = providerWeightLabel(sliderValue.toDouble())
                if (fromUser && !slider.isPressed) {
                    settingsRepository.setFloat(key, sliderValue)
                }
            }
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) = Unit
                override fun onStopTrackingTouch(slider: Slider) {
                    settingsRepository.setFloat(key, slider.value)
                }
            })
        }
        providerWeightCards[key] = content
        providerWeightSliders[key] = slider
        content.addView(slider, LinearLayout.LayoutParams(0, dp(48), 1f))
        content.addView(valueText, LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.WRAP_CONTENT))
        return content
    }

    private fun providerWeightLabel(value: Double): String =
        String.format(java.util.Locale.US, "×%.2f", value)


    private fun recommendationVarietyCard(options: GoneSmartOptions): View {
        val label = when (options.recommendationVariety) {
            RecommendationVariety.OFF -> "Off"
            RecommendationVariety.BALANCED -> "Balanced"
            RecommendationVariety.HIGH -> "High"
        }
        val card = card().apply {
            setContentPadding(dp(20), dp(18), dp(20), dp(18))
            isClickable = true
            isFocusable = true
            setOnClickListener { showRecommendationVarietyDialog(options.recommendationVariety) }
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            textView("Recommendation variety", 16f, COLOR_TEXT, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(textView(label, 15f, COLOR_ACCENT, bold = true))
        content.addView(row)
        content.addView(textView(
            "Space out repeat artists and albums among close matches. Balanced aims for up to 3 tracks per artist in 10, High for 2. Off keeps score order.",
            13f,
            COLOR_TEXT_SECONDARY
        ).apply { setPadding(0, dp(5), 0, 0) })
        card.addView(content)
        return card
    }

    private fun showRecommendationVarietyDialog(current: RecommendationVariety) {
        val values = RecommendationVariety.entries
        val labels = arrayOf("Off", "Balanced (recommended)", "High")
        val checked = values.indexOf(current).coerceAtLeast(0)
        CompanionDialogBuilder(this)
            .setTitle("Recommendation variety")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val selected = values[which]
                settingsRepository.setString(
                    GoneSmartSettingsKeys.KEY_RECOMMENDATION_VARIETY,
                    selected.preferenceValue
                )
                dialog.dismiss()
                showTab(Tab.SMART)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun playlistSizeWeightingCard(options: GoneSmartOptions): View {
        val label = when (options.playlistSizeWeighting) {
            PlaylistSizeWeighting.OFF -> "Off"
            PlaylistSizeWeighting.BALANCED -> "Balanced"
            PlaylistSizeWeighting.STRONG -> "Strong"
        }
        val enabled = options.localPlaylistProviderEnabled
        val card = card().apply {
            setContentPadding(dp(20), dp(18), dp(20), dp(18))
            isEnabled = enabled
            isClickable = enabled
            isFocusable = enabled
            alpha = if (enabled) 1f else 0.45f
            setOnClickListener { showPlaylistSizeWeightingDialog(options.playlistSizeWeighting) }
        }
        playlistSizeWeightingCardView = card
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            textView("Large-playlist weighting", 16f, COLOR_TEXT, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(textView(label, 15f, COLOR_ACCENT, bold = true))
        content.addView(row)
        content.addView(textView(
            "Balanced gives full size weight up to 100 songs, then tapers gently. Strong favors smaller playlists. Off ignores size.",
            13f,
            COLOR_TEXT_SECONDARY
        ).apply { setPadding(0, dp(5), 0, 0) })
        card.addView(content)
        return card
    }

    private fun showPlaylistSizeWeightingDialog(current: PlaylistSizeWeighting) {
        val values = PlaylistSizeWeighting.entries
        val labels = arrayOf("Off", "Balanced (recommended)", "Strong")
        val checked = values.indexOf(current).coerceAtLeast(0)
        CompanionDialogBuilder(this)
            .setTitle("Large-playlist weighting")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val selected = values[which]
                settingsRepository.setString(
                    GoneSmartSettingsKeys.KEY_PLAYLIST_SIZE_WEIGHTING,
                    selected.preferenceValue
                )
                dialog.dismiss()
                showTab(Tab.SMART)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun companionTrackAutoDjLabel(): String = TrackMixPlan.COMPANION_LABEL

    private fun localizedFeatureLogs(log: String): String =
        log.replace("Track Mix", companionTrackAutoDjLabel())

    private fun buildUiPage(): View {
        val container = pageContainer()
        container.addView(pageTitle("UI"))
        container.addView(sectionTitle("AUDIO"))
        container.addView(infoCard(
            title = "Audio profiles",
            body = "Use different GMMP Equalizer and Effects overrides for each Bluetooth output or when no Bluetooth device is connected. Settings left on GMMP default continue to follow GMMP."
        ))
        container.addView(verticalGap(10))
        container.addView(actionButton("Configure audio profiles") {
            startActivity(Intent(this, AudioProfilesActivity::class.java))
        })
        container.addView(verticalGap(24))
        container.addView(sectionTitle("PLAYLISTS"))
        container.addView(settingGroup(listOf(
            SettingSpec(
                key = GoneSmartSettingsKeys.KEY_MULTI_PLAYLIST,
                glyph = "✓",
                title = "Multi-selection",
                subtitle = "Long-press a playlist in Add to Playlist, select more playlists, then confirm once to add the current songs to all selected playlists.",
                accent = COLOR_ACCENT
            )
        )))
        container.addView(verticalGap(12))
        container.addView(settingGroup(listOf(
            SettingSpec(GoneSmartSettingsKeys.KEY_PLAYLIST_FOLDERS, "▣", "Folders", "Browse physical folders directly in GMMP's Playlists tab and Add to Playlist picker.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_GROUP_EXTERNAL_PLAYLISTS, "↗", "Group external playlists", "Show SD-card and other external playlists inside the virtual Other Locations folder.", COLOR_GREEN),
            SettingSpec(GoneSmartSettingsKeys.KEY_GROUP_ROOT_PLAYLISTS, "⌂", "Group root playlists", "Show root playlists inside the virtual Other Locations folder. Keeps the virtual folder available even when empty.", COLOR_ACCENT)
        )))
        container.addView(verticalGap(24))
        container.addView(sectionTitle("SMART-PLAYLISTS"))
        container.addView(settingGroup(listOf(
            SettingSpec(GoneSmartSettingsKeys.KEY_PLAYLIST_BRIDGE, "↔", "Playlist Link", "Use ordinary Playlists as live rules inside Smart-Playlists.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_SMART_MULTI_PLAYLIST, "✓", "Multi-selection", "Long-press a Smart-Playlist in the Smart-Playlists tab, select more Smart-Playlists, then choose Move to move all selected Smart-Playlists.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_SMART_PLAYLIST_FOLDERS, "▤", "Folders", "Browse physical folders directly in GMMP's Smart-Playlists tab and move Smart-Playlists between them.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_SMART_GROUP_ROOT_PLAYLISTS, "⌂", "Group root Smart-Playlists", "Show root Smart-Playlists inside the virtual Other Locations folder. Keeps the virtual folder available even when empty.", COLOR_ACCENT)
        )))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "Playlist & Smart-Playlist folders",
            body = "Both folder views reuse GMMP's native rows and actions. Create or delete physical folders, move one or several entries, and configure the virtual Other Locations grouping separately."
        ))
        container.addView(verticalGap(24))
        container.addView(sectionTitle("PLAYBACK & QUEUE"))
        container.addView(settingGroup(listOf(
            SettingSpec(GoneSmartSettingsKeys.KEY_TRACK_MIX, "♫", companionTrackAutoDjLabel(), "Start Auto-DJ from any song and fill a fresh queue with similar tracks.", COLOR_ACCENT),
            SettingSpec(GoneSmartSettingsKeys.KEY_FLIP_QUEUE, "⇵", "Flip queue / Play flipped", "Reverse your entire queue while keeping the current song, or play any playlist or Smart-Playlist from its last song to its first.", COLOR_ACCENT)
        )))
        refreshSettingsSwitches()
        return scrollPage(container)
    }

    private fun buildLogsPage(): View {
        val container = pageContainer()
        container.addView(pageTitle("Logs"))
        container.addView(textView(
            "Concise support history from Smart DJ, playlists, Flip and ${companionTrackAutoDjLabel()}. Routine per-track diagnostics stay out of this view.",
            14f,
            COLOR_TEXT_SECONDARY
        ))
        container.addView(verticalGap(14))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(outlineButton("Clear") {
            GoneSmartEventStore.clear(this)
            refreshLogs()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        actions.addView(actionButton("Copy") {
            val text = localizedFeatureLogs(GoneSmartEventStore.logText(this))
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("GoneSmart logs", text))
            Toast.makeText(this, "Logs copied", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        container.addView(actions)

        // Keep the copyable companion event history above the optional
        // diagnostic recorder. Its own scroll area prevents long histories
        // from stretching the entire Logs page.
        logCountText = textView("0 lines", 14f, COLOR_TEXT_SECONDARY).apply {
            setPadding(0, dp(14), 0, dp(8))
        }
        container.addView(logCountText)

        val logCard = card().apply { setContentPadding(dp(18), dp(18), dp(18), dp(18)) }
        logTextView = textView("No runtime events yet.", 13f, COLOR_TEXT_SECONDARY).apply {
            typeface = Typeface.MONOSPACE
            // Copy is available above; a selectable, focusable TextView can
            // repeatedly pull the outer ScrollView back during live updates.
            setTextIsSelectable(false)
            isFocusable = false
            isFocusableInTouchMode = false
            setLineSpacing(0f, 1.14f)
        }
        val logScroll = object : ScrollView(this) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        // Only reserve the gesture for the inner history when
                        // there is actually something to scroll inside it.
                        if (canScrollVertically(1) || canScrollVertically(-1)) {
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        logScroll.addView(logTextView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        logCard.addView(logScroll, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(260)
        ))
        container.addView(logCard)

        container.addView(verticalGap(14))
        container.addView(textView(
            "The activity history above is a concise summary. For sporadic playback bugs, start a bounded diagnostic recording before listening. Wrapped snapshot failures use the GoneSmartWrapped Logcat tag. Snapshots are best effort: Android may have already overwritten older Logcat. Exported ZIPs can be attached to a bug report.",
            13f,
            COLOR_MUTED
        ))

        container.addView(verticalGap(24))
        container.addView(sectionTitle("DETAILED MATCH HISTORY"))
        container.addView(settingGroup(listOf(
            SettingSpec(GoneSmartSettingsKeys.KEY_DETAILED_MATCH_HISTORY, "≡",
                "Record match history",
                "Save recommendation decisions and playlist weights, including playlist names, while using Smart DJ.", COLOR_ACCENT)
        )))
        container.addView(verticalGap(8))
        container.addView(outlineButton("Share match history") {
            shareMatchHistory()
        })
        container.addView(verticalGap(8))
        container.addView(outlineButton("Clear match history") {
            confirmClearMatchHistory()
        })
        container.addView(verticalGap(8))
        container.addView(textView(
            "Off by default. Keeps up to 64 MiB of recent history on this device. Older records are replaced when full. " +
                "No Logcat permission needed. Track names and listening context may be included. " +
                "Switch off to stop recording; share or clear saved history separately.",
            12.5f, COLOR_MUTED
        ))
        refreshSettingsSwitches()
        container.addView(verticalGap(24))
        container.addView(sectionTitle("DEBUG CAPTURE"))
        diagnosticStatusText = textView("", 13f, COLOR_TEXT_SECONDARY)
        container.addView(diagnosticStatusText)
        container.addView(verticalGap(8))
        container.addView(actionButton("Save available Logcat (up to 5 min)") {
            saveDiagnosticSnapshot()
        })
        container.addView(verticalGap(8))
        diagnosticRecordingButton = outlineButton("Start recording") {
            toggleDiagnosticRecording()
        }
        container.addView(diagnosticRecordingButton)
        container.addView(verticalGap(8))
        container.addView(outlineButton("Share recorded log") {
            shareDiagnosticRecording()
        })
        container.addView(verticalGap(8))
        diagnosticRootButton = outlineButton("Use root for diagnostics") {
            toggleRootDiagnosticCapture()
        }
        container.addView(diagnosticRootButton)
        container.addView(verticalGap(16))
        container.addView(textView(
            "ANDROID LOGCAT BUFFER (OPTIONAL)", 12.5f, COLOR_TEXT_SECONDARY
        ))
        diagnosticBufferStatusText = textView(
            "Not checked on this device. Checking does not change Android settings.",
            13f, COLOR_TEXT_SECONDARY
        )
        container.addView(diagnosticBufferStatusText)
        container.addView(verticalGap(8))
        container.addView(outlineButton("Check current buffer sizes") {
            inspectDiagnosticBuffers()
        })
        container.addView(verticalGap(8))
        diagnosticBufferChangeButton = outlineButton("Increase main buffer to 8 MiB") {
            confirmDiagnosticBufferChange()
        }
        container.addView(diagnosticBufferChangeButton)
        container.addView(verticalGap(8))
        diagnosticBufferRestoreButton = outlineButton("Restore previous main buffer size") {
            GoneSmartDiagnosticCapture.previousMainBufferBytes(this)?.let {
                confirmDiagnosticBufferRestore(it)
            }
        }
        container.addView(diagnosticBufferRestoreButton)
        container.addView(verticalGap(8))
        container.addView(textView(
            "Captures GMMP and GoneSmart Android Logcat, not only the activity history above. " +
                "A snapshot requests the previous five minutes but Android may retain only seconds of them. " +
                "The ZIP reports the earliest/latest captured entries and includes the companion event history. " +
                "Continuous recording keeps up to 6 MB of rotating traces while its visible notification is active. " +
                "Log access can be enabled with Root, on-device Shizuku + aShell, or PC ADB. " +
                "Android 13+ limits background Logcat without Root; optionally enable the root recorder for longer captures. " +
                "Buffer size checking is one-shot. Increasing the system-wide main ring buffer requires " +
                "root and separate confirmation, uses additional RAM until restored or reset, and does not " +
                "start a recording. It can extend history but cannot guarantee five minutes. " +
                "Logs may contain track names and local paths.",
            12.5f,
            COLOR_MUTED
        ))

        return scrollPage(container)
    }

    private fun buildHelpPage(): View {
        val container = pageContainer()
        container.addView(pageTitle("Help"))

        container.addView(sectionTitle("ID3 AND GENRE CHECKERS"))
        container.addView(infoCard(
            title = "What does a scan change?",
            body = "A local scan only suggests edits. Genre Checker cleans up known styles and duplicates. Open No issues to see tracks that passed the local genre check, including custom styles. No suggestion lists missing or unusable genres. Check uncertain splits in Needs review. Select files and tap Set tags to write. Swipe left to ignore a suggestion, then tap Undo to restore it. Open Solved for file history."
        ))
        container.addView(infoCard(
            title = "How do I use AI check?",
            body = "Export the library as a ZIP or Needs review as JSON. Genre Checker includes No suggestion in the JSON too. Share only with a service you trust. Import the answers into the same scan. Check AI solved before writing. A keep decision leaves the file unchanged."
        ))
        container.addView(infoCard(
            title = "Which new tracks are edited automatically?",
            body = "Enable New imports separately in each checker. Existing tracks are excluded. Safe changes can be applied to new MP3s. Removable tags also allows clearing promotional text from Album (ID3) or Genre (Genre Checker). Uncertain tracks stay unchanged. Tap a checker with a count to review them."
        ))

        container.addView(sectionTitle("HOW IT WORKS"))
        container.addView(infoCard(
            title = "How are tracks selected?",
            body = "GMMP handles playback. Smart DJ picks songs from your GMMP library based on the current song and recent choices. Start with local sources for offline recommendations."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "What does ${companionTrackAutoDjLabel()} do?",
            body = "In a song's three-dot menu, choose ${companionTrackAutoDjLabel()} after Play next. GoneSmart plays that song, keeps it as the only initial queue entry, switches GMMP to Auto-DJ and fills the queue to your configured Initial Size with recommended local tracks. Choosing ${companionTrackAutoDjLabel()} also enables Smart DJ if it was off. Turn ${companionTrackAutoDjLabel()} on or off in the UI tab. Completed mixes show one confirmation; errors appear separately."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "How much queue history is used?",
            body = "GoneSmart uses up to five representative seed tracks for the external recommendation providers. The current and most recent tracks carry the strongest weight. The wider session is still used for context such as rating, era, duplicate handling and drift control, without turning a long playlist into dozens of network requests."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "What happens when no local match is found?",
            body = "Smart DJ can broaden the search with enabled sources. If no suitable song remains, your rating and GMMP fallback settings apply."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "How does the recommendation pool work?",
            body = "GoneSmart prepares a pool of suitable local tracks instead of running a full network search for every song. GMMP can take tracks from that pool immediately. A refill is only prepared when the pool becomes low or when the queue session or relevant settings change, which keeps the system responsive and resource-efficient."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "How do Minimum rating and Smart rating work?",
            body = "Minimum rating is a fixed 0-5 star threshold in 0.5-star steps. Smart rating calculates the median GMMP rating of the tracks currently used as recommendation context. If both are enabled, GoneSmart uses whichever threshold is stricter. A 0 rating counts as 0 stars."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "What does Rating fallback do?",
            body = "The switch is only available while Minimum rating is above zero or Smart rating is enabled; otherwise it is greyed out and reset to off. When enabled, GoneSmart can retry the same recommendations once without those two thresholds. Exclude 0.5-star tracks still applies. If nothing suitable remains, the configured GMMP Auto-DJ fallback behavior applies."
        ))

        container.addView(verticalGap(22))
        container.addView(sectionTitle("RECOMMENDATION SOURCES"))
        container.addView(infoCard(
            title = "Which sources should I use?",
            body = "Start with playlists, albums and folders, or metadata. Local Listening learns from individual queue additions and ignores playlist order. Local Audio compares sound after a scan. Smart adjusts weights automatically. Custom lets you set them."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "When are new songs scanned?",
            body = "Open GMMP and let it finish importing. In Local Audio, allow the listed folders and download the model. Auto-scan checks after supported GMMP imports and daily. Starting a mix can analyze a new song first. Allow a few extra seconds. For an immediate check, tap Scan missing & retry."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "How can I compare sources?",
            body = "Use Test recommendation sources to try the same song with different sources. ListenBrainz, Last.fm and ReccoBeats receive song details only when enabled or approved for one test. Provider statistics shows local matches and temporary pauses."
        ))
        container.addView(verticalGap(12))
        container.addView(outlineButton("Open ListenBrainz") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://listenbrainz.org/")))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(verticalGap(10))
        container.addView(outlineButton("Open Last.fm") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.last.fm/")))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        container.addView(verticalGap(22))
        container.addView(sectionTitle("GMMP WRAPPED"))
        container.addView(infoCard(
            title = "Where is my Wrapped?",
            body = "Open QoL → GMMP Wrapped, choose an available period and design, then view your story. If there is no data yet, open GMMP and reopen Wrapped after collection. Swipe left or right to navigate; Share appears when a card finishes."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "Why are periods or Music Age missing?",
            body = "All time uses saved cumulative play counters, not a live count. Monthly recaps need snapshots in consecutive months. Yearly Wrapped is not available yet for new installations: it needs January snapshots in the selected year and the following year. Keep using GMMP normally so GoneSmart can save snapshots. Retain the app data. Earlier years cannot be reconstructed; late boundaries are marked incomplete. Listening minutes are estimates from track durations and play counts. Music Age is a playful estimate and requires at least five distinct dated songs in one five-year era."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "Where is Wrapped data stored?",
            body = "Wrapped snapshots stay in private app storage and are not sent to recommendation providers or a GoneSmart cloud service. Android-managed backup and device transfer may include them. Sharing sends only the selected image to the destination you choose."
        ))

        container.addView(verticalGap(22))
        container.addView(sectionTitle("AUDIO PROFILES"))
        container.addView(infoCard(
            title = "How do Audio Profiles work?",
            body = "Standard is your normal no-Bluetooth GMMP Equalizer and Effects state. A remembered Bluetooth output can override only the audio groups you enable; settings left on GMMP default keep following Standard. Connecting, disconnecting or switching outputs reapplies the effective profile automatically."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "What if the Equalizer band count changes?",
            body = "GoneSmart keeps one canonical Equalizer curve and maps it to GMMP's current 2-10-band layout using the verified center frequencies. Editing the visible layout is mapped back into canonical storage, so switching band layouts does not create a separate hidden profile."
        ))

        container.addView(verticalGap(22))
        container.addView(sectionTitle("GMMP UI EXTENSIONS"))
        container.addView(infoCard(
            title = "How does Multi-playlist selection work?",
            body = "Enable it in the UI tab. In GMMP's Add to Playlist dialog, long-press a playlist to enter the original-style contextual selection mode, then select as many destinations as needed, including destinations in different folders. Tap the sparkle-marked native checkmark to add the original source tracks through GMMP's own playlist writer. One result message summarizes the accepted source files and completed destinations; Back cancels selection. If enabled when you create a new playlist, creation does not automatically add the selected tracks until you choose destinations."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "What do Flip Queue and Play Flipped do?",
            body = "Enable Flip queue in the UI tab. The GMMP Queue menu gets a sparkle-marked reverse action next to its existing commands; it reverses the entire native queue while preserving the exact currently playing entry and its position in the song. In ordinary and Smart-Playlist context menus, the sparkle-marked Play action starts the original GMMP playlist in reverse order. GMMP still resolves, writes and plays the selected native tracks; GoneSmart never edits the saved playlist file."
        ))

        container.addView(verticalGap(22))
        container.addView(sectionTitle("PLAYLISTS & FOLDERS"))
        container.addView(infoCard(
            title = "How do Playlist folders work?",
            body = "Enable Playlist folders in the UI tab to browse physical folders in both GMMP playlist views. Group external playlists and Group root playlists independently control the virtual Other Locations folder. A real folder with that name stays separate. The normal Playlists tab remembers its location, while each new Add to Playlist dialog opens at root. Android Back and the picker's top-left Back button ascend folders before closing from root."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "How do I create playlists and folders?",
            body = "Open the destination folder first. GoneSmart uses GMMP's original playlist creator/writer and folder actions. When Group root playlists is enabled, create main-root playlists from virtual Other Locations; otherwise use the root view. The Add to Playlist picker also offers playlist and folder creation options. A multi-selection confirm always remains available while playlists are selected."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "How do I move one or more playlists?",
            body = "In GMMP's Playlists tab, long-press a playlist and select any others, choose Move, navigate to an eligible destination and tap the white-check confirmation button above the mini-player. A verified successful move updates the playlist list without an extra popup; actual failures are reported. GoneSmart uses GMMP's original playlist delete and scan operations with a recoverable private staging step."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "How do Smart-Playlist folders work?",
            body = "Enable UI → Smart-Playlists → Folders to browse physical .spl folders in GMMP's Smart-Playlists tab. Group root Smart-Playlists optionally places root .spl files in the virtual Other Locations folder. Use Move from a Smart-Playlist three-dot menu, or enable Multi-selection and long-press native Smart-Playlist rows to move several together. A move is blocked if another native Smart-Playlist links to a selected file by its absolute path."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "What is Playlist Link?",
            body = "Enable UI → Smart-Playlists → Playlist Link to extend GMMP's existing Link action in the Smart-Playlist editor. Choose Playlist to link an ordinary GMMP playlist as a live membership rule instead of copying its current tracks. Changes to that source playlist are picked up when the Smart-Playlist is evaluated again. If Playlist Link or GoneSmart itself is disabled later, saved Link rules stay visible but become neutral: GMMP can still open and use the Smart-Playlist, while those Link rules no longer filter its results. Re-enable Playlist Link to restore their live membership behavior."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "How do GMMP language and theme settings apply?",
            body = "The GoneSmart companion app stays English. Added controls inside GMMP reuse its original theme and translated native action labels. The feature-owned Move command and virtual Other Locations name use central host-language translations when the player lacks a native equivalent. The existing Playlists drawer entry shows a lilac GoneSmart sparkle only while Playlist folders is enabled; the Move confirm has a plain white checkmark."
        ))

        container.addView(verticalGap(22))
        container.addView(sectionTitle("INDICATOR"))
        container.addView(infoCard(
            title = "What does the sparkle mean?",
            body = "Green: GMMP Auto-DJ is selected and GoneSmart is ready, either through an online recommendation path or a still-valid cached pool. Red: GMMP Auto-DJ is selected but GoneSmart currently cannot supply a smart track, an error/no-match state occurred, or regular GMMP Auto-DJ fallback is being used. No sparkle: GoneSmart is disabled, or the GMMP playback mode is Shuffle/Normal rather than Auto-DJ."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "What happens offline?",
            body = "A valid GoneSmart pool from the current queue session can continue offline. Starting a different queue never reuses an old session pool. If there is no suitable cached GoneSmart track and the device is offline, the regular GMMP Auto-DJ fallback can take over when enabled."
        ))

        container.addView(verticalGap(22))
        container.addView(sectionTitle("SETTINGS"))
        container.addView(infoCard(
            title = "Settings apply live",
            body = "Both Smart DJ and UI settings apply to the running GMMP process without a restart. Recommendation-related changes invalidate the old pool so the next Auto-DJ refill follows the new settings without interrupting playback. UI extensions, including Playlist Link, both folder views and their multi-selection options, can be enabled or disabled independently. Restart GMMP only after module/framework updates or if troubleshooting requires it."
        ))

        container.addView(verticalGap(22))
        container.addView(sectionTitle("COMPATIBILITY"))
        container.addView(infoCard(
            title = "Tested GMMP version",
            body = "GoneSmart is currently tested against GoneMAD Music Player ${GmmpCompatibilityPolicy.TESTED_VERSION}. Other GMMP versions are considered untested because GoneSmart hooks GMMP internals that can change between releases."
        ))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "Automatic GMMP updates",
            body = "A new GMMP version can change internal components and temporarily break GoneSmart features. We recommend disabling automatic Play Store updates for GMMP and checking GoneSmart compatibility before updating. The startup reminder is remembered per GMMP version and appears again after the installed GMMP version changes."
        ))
        container.addView(verticalGap(10))
        container.addView(outlineButton("Open GMMP in Play Store") { openGmmpPlayStore() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(verticalGap(12))
        container.addView(infoCard(
            title = "Xposed / LSPatch",
            body = "The rooted setup targets the modern libxposed API 102 implementation in Vector 2.2 or newer. LSPatch 1.2 is documented as an experimental no-root path and has not been tested by the maintainer."
        ))

        container.addView(verticalGap(22))
        container.addView(sectionTitle("TROUBLESHOOTING"))
        container.addView(infoCard(
            title = "Module not active?",
            body = "Make sure GoneSmart is enabled for gonemad.gmmp in your Xposed framework. After an update, Home checks which GoneSmart build GMMP loaded. If the player row says Restart GMMP, use the button below. An unverified build means the check was inconclusive. Use Logs for recent activity. Enable Detailed Match History to collect recommendation decisions over longer listening sessions, or use Debug Capture to diagnose technical problems. Review exported logs before sharing."
        ))
        container.addView(verticalGap(14))
        container.addView(outlineButton("Restart GMMP") { restartGmmp() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(verticalGap(10))
        container.addView(actionButton("Open GoneSmart on GitHub") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/alagga/GoneSmart")))
        })
        return scrollPage(container)
    }

    private fun minimumRatingCard(): View {
        val options = settingsRepository.read()
        val card = card().apply { setContentPadding(dp(20), dp(18), dp(20), dp(14)) }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(textView("Minimum rating", 16f, COLOR_TEXT, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val valueText = textView(minimumRatingLabel(options.minimumRatingStars), 15f, COLOR_ACCENT, bold = true)
        minimumRatingValueText = valueText
        titleRow.addView(valueText)
        content.addView(titleRow)
        content.addView(textView(
            "Only allow automatically selected tracks with at least this GMMP rating. 0 disables the fixed minimum.",
            13f,
            COLOR_TEXT_SECONDARY
        ).apply { setPadding(0, dp(5), 0, dp(8)) })

        val slider = Slider(this).apply {
            valueFrom = 0f
            valueTo = 5f
            stepSize = 0.5f
            value = options.minimumRatingStars.toFloat()
            trackActiveTintList = ColorStateList.valueOf(COLOR_ACCENT)
            trackInactiveTintList = ColorStateList.valueOf(0xFF494650.toInt())
            thumbTintList = ColorStateList.valueOf(COLOR_ACCENT)
            haloTintList = ColorStateList.valueOf(withAlpha(COLOR_ACCENT, 0.20f))
            setLabelFormatter { sliderValue -> minimumRatingLabel(sliderValue.toDouble()) }
            addOnChangeListener { _, sliderValue, fromUser ->
                minimumRatingValueText?.text = minimumRatingLabel(sliderValue.toDouble())
                if (fromUser) {
                    settingsRepository.setFloat(GoneSmartSettingsKeys.KEY_MINIMUM_RATING, sliderValue)
                    refreshRatingFallbackAvailability()
                }
            }
        }
        minimumRatingSlider = slider
        content.addView(slider)
        card.addView(content)
        return card
    }

    private fun minimumRatingLabel(value: Double): String {
        val normalized = kotlin.math.round(value * 2.0) / 2.0
        return if (normalized <= 0.0) "Off" else String.format(java.util.Locale.US, "%.1f ★", normalized)
    }

    private fun settingGroup(specs: List<SettingSpec>, custom: RecommendationProviderPolicy? = null): View {
        val card = card().apply { setContentPadding(0, dp(4), 0, dp(4)) }
        val group = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        specs.forEachIndexed { index, spec ->
            group.addView(settingRow(spec))
            if (custom != null) recommendationProviderForSetting(spec.key)?.let { id ->
                group.addView(providerWeightRow(id, custom))
            }
            if (index != specs.lastIndex) {
                group.addView(divider().apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                        marginStart = dp(76)
                        marginEnd = dp(18)
                    }
                })
            }
        }
        card.addView(group)
        return card
    }

    private fun settingRow(spec: SettingSpec): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(13), dp(14), dp(13))
            minimumHeight = dp(76)
        }
        val glyph = textView(spec.glyph, 18f, spec.accent, bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(withAlpha(spec.accent, 0.18f), 14f)
        }
        row.addView(glyph, LinearLayout.LayoutParams(dp(46), dp(46)))
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(8), 0)
        }
        labels.addView(textView(spec.title, 16f, COLOR_TEXT, bold = true))
        labels.addView(textView(spec.subtitle, 13f, COLOR_TEXT_SECONDARY).apply { setPadding(0, dp(3), 0, 0) })
        recommendationProviderForSetting(spec.key)?.let { id ->
            if (RecommendationProviderRegistry.require(id).networkRequired) {
                val badge = textView("", 13f, COLOR_AMBER, bold = true).apply {
                    visibility = View.GONE
                    setPadding(0, dp(5), 0, 0)
                }
                providerBadges[id] = spec.key to badge
                labels.addView(badge)
            }
        }
        if (spec.key == GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_ENABLED) {
            audioBadge = textView("", 13f, COLOR_GREEN, true).also { labels.addView(it) }
            row.isFocusable = true
            row.background = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x33A39AFF), null, android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
            row.setOnClickListener { AudioPanel(false).show() }
            val prefs = AudioScanWorker.prefs(this)
            if (!prefs.contains("available")) Thread {
                val n = runCatching { AudioIndex(applicationContext).use { db ->
                    android.database.DatabaseUtils.queryNumEntries(db.readableDatabase, "vectors").toInt()
                } }.getOrNull() ?: return@Thread
                if (!prefs.contains("available")) prefs.edit().putInt("available", n).apply()
                runOnUiThread { updateAudioBadge() }
            }.start()
        }
        row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val switch = SwitchMaterial(this).apply {
            buttonTintList = null
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(COLOR_ACCENT_DARK, 0xFF46434D.toInt())
            )
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(COLOR_ACCENT, 0xFFC8C5CE.toInt())
            )
            setOnCheckedChangeListener { _, checked -> onSettingChanged(spec.key, checked) }
        }
        switches[spec.key] = switch
        settingRows[spec.key] = row
        if (spec.key == GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_ENABLED) {
            row.addView(CompanionActionButtons.chevron(this))
        } else row.addView(switch)
        return row
    }

    private fun refreshSettingsSwitches() {
        if (switches.isEmpty()) return
        val options = settingsRepository.read()
        setSwitch(GoneSmartSettingsKeys.KEY_ENABLED, options.enabled)
        setSwitch(GoneSmartSettingsKeys.KEY_MULTI_PLAYLIST, options.multiPlaylistEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_PLAYLIST_FOLDERS, options.playlistFoldersEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_SMART_PLAYLIST_FOLDERS, options.smartPlaylistFoldersEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_SMART_MULTI_PLAYLIST, options.smartMultiPlaylistEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_PLAYLIST_BRIDGE, options.playlistBridgeEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_SMART_GROUP_ROOT_PLAYLISTS, options.smartGroupRootPlaylists)
        setSwitch(GoneSmartSettingsKeys.KEY_GROUP_EXTERNAL_PLAYLISTS, options.groupExternalPlaylists)
        setSwitch(GoneSmartSettingsKeys.KEY_GROUP_ROOT_PLAYLISTS, options.groupRootPlaylists)
        refreshPlaylistFolderAvailability(options)
        refreshSmartPlaylistFolderAvailability(options)
        setSwitch(GoneSmartSettingsKeys.KEY_FLIP_QUEUE, options.flipQueueEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_TRACK_MIX, options.trackMixEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_PROVIDER_LISTENBRAINZ_ENABLED, options.listenBrainzProviderEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_PROVIDER_LASTFM_ENABLED, options.lastFmProviderEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_PLAYLIST_ENABLED, options.localPlaylistProviderEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LIBRARY_ENABLED, options.localLibraryProviderEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_METADATA_ENABLED, options.localMetadataProviderEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LISTENING_ENABLED, options.localListeningProviderEnabled)
        setSwitch(GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_ENABLED, options.localAudioProviderEnabled)
        updateAudioBadge()
        setSwitch(GoneSmartSettingsKeys.KEY_PROVIDER_RECCOBEATS_ENABLED, options.reccoBeatsProviderEnabled)
        refreshProviderWeightAvailability(options)
        refreshPlaylistSizeWeightingAvailability(options)
        setSwitch(GoneSmartSettingsKeys.KEY_PREFER_HIGHER_RATED, options.preferHigherRatedMatches)
        setSwitch(GoneSmartSettingsKeys.KEY_SMART_RATING, options.smartRatingEnabled)
        setSwitch(
            GoneSmartSettingsKeys.KEY_FALLBACK_WITHOUT_RATING,
            options.fallbackWithoutRatingRestrictions && (options.minimumRatingStars > 0.0 || options.smartRatingEnabled)
        )
        setSwitch(GoneSmartSettingsKeys.KEY_EXCLUDE_HALF_STAR, options.excludeHalfStarTracks)
        minimumRatingSlider?.let { slider ->
            val value = options.minimumRatingStars.toFloat()
            if (kotlin.math.abs(slider.value - value) > 0.001f) slider.value = value
            minimumRatingValueText?.text = minimumRatingLabel(options.minimumRatingStars)
        }
        setSwitch(GoneSmartSettingsKeys.KEY_PREFER_STUDIO, options.preferStudioVersionsOverLive)
        setSwitch(GoneSmartSettingsKeys.KEY_MATCH_QUEUE_ERA, options.matchQueueEra)
        setSwitch(GoneSmartSettingsKeys.KEY_FAVOR_RECENTLY_ADDED, options.favorRecentlyAddedTracks)
        setSwitch(GoneSmartSettingsKeys.KEY_PREVENT_BASE_VERSION_DUPLICATES, options.preventBaseVersionDuplicates)
        setSwitch(GoneSmartSettingsKeys.KEY_PREVENT_REMIX_DUPLICATES, options.preventRemixDuplicates)
        setSwitch(GoneSmartSettingsKeys.KEY_FALLBACK_WHEN_NO_MATCHES, options.fallbackToNativeAutoDjWhenNoSuitableTracks)
        setSwitch(GoneSmartSettingsKeys.KEY_SHOW_STATUS_MESSAGES, options.showStatusMessages)
        setSwitch(GoneSmartSettingsKeys.KEY_DETAILED_MATCH_HISTORY, options.detailedMatchHistory)
        refreshRatingFallbackAvailability(options)
    }


    private fun refreshProviderWeightAvailability(options: GoneSmartOptions = settingsRepository.read()) {
        val availability = mapOf(
            GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_PLAYLIST_WEIGHT to options.localPlaylistProviderEnabled,
            GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LIBRARY_WEIGHT to options.localLibraryProviderEnabled,
            GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_METADATA_WEIGHT to options.localMetadataProviderEnabled,
            GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LISTENING_WEIGHT to options.localListeningProviderEnabled,
            GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_WEIGHT to options.localAudioProviderEnabled,
            GoneSmartSettingsKeys.KEY_PROVIDER_RECCOBEATS_WEIGHT to options.reccoBeatsProviderEnabled,
            GoneSmartSettingsKeys.KEY_PROVIDER_LISTENBRAINZ_WEIGHT to options.listenBrainzProviderEnabled,
            GoneSmartSettingsKeys.KEY_PROVIDER_LASTFM_WEIGHT to options.lastFmProviderEnabled
        )
        availability.forEach { (key, enabled) ->
            providerWeightSliders[key]?.isEnabled = enabled
            providerWeightCards[key]?.visibility = if (enabled) View.VISIBLE else View.GONE
        }
    }

    private fun refreshPlaylistSizeWeightingAvailability(
        options: GoneSmartOptions = settingsRepository.read()
    ) {
        val enabled = options.localPlaylistProviderEnabled
        playlistSizeWeightingCardView?.apply {
            isEnabled = enabled
            isClickable = enabled
            isFocusable = enabled
            alpha = if (enabled) 1f else 0.45f
        }
    }

    private fun refreshPlaylistFolderAvailability(options: GoneSmartOptions = settingsRepository.read()) {
        for (key in listOf(GoneSmartSettingsKeys.KEY_GROUP_EXTERNAL_PLAYLISTS, GoneSmartSettingsKeys.KEY_GROUP_ROOT_PLAYLISTS)) {
            switches[key]?.isEnabled = options.playlistFoldersEnabled
            settingRows[key]?.alpha = if (options.playlistFoldersEnabled) 1f else 0.45f
        }
    }

    private fun refreshSmartPlaylistFolderAvailability(options: GoneSmartOptions = settingsRepository.read()) {
        for (key in listOf(GoneSmartSettingsKeys.KEY_SMART_MULTI_PLAYLIST, GoneSmartSettingsKeys.KEY_SMART_GROUP_ROOT_PLAYLISTS)) {
            switches[key]?.isEnabled = options.smartPlaylistFoldersEnabled
            settingRows[key]?.alpha = if (options.smartPlaylistFoldersEnabled) 1f else 0.45f
        }
    }

    private fun refreshRatingFallbackAvailability(suppliedOptions: GoneSmartOptions? = null) {
        val options = suppliedOptions ?: settingsRepository.read()
        val available = options.minimumRatingStars > 0.0 || options.smartRatingEnabled
        if (!available && options.fallbackWithoutRatingRestrictions) {
            settingsRepository.setBoolean(GoneSmartSettingsKeys.KEY_FALLBACK_WITHOUT_RATING, false)
        }
        val fallbackKey = GoneSmartSettingsKeys.KEY_FALLBACK_WITHOUT_RATING
        setSwitch(fallbackKey, available && options.fallbackWithoutRatingRestrictions)
        switches[fallbackKey]?.isEnabled = available
        settingRows[fallbackKey]?.alpha = if (available) 1f else 0.45f
    }

    private fun recommendationProviderForSetting(
        key: String
    ): RecommendationProvider? = when (key) {
        GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_PLAYLIST_ENABLED ->
            RecommendationProvider.LOCAL_PLAYLIST
        GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LIBRARY_ENABLED ->
            RecommendationProvider.LOCAL_LIBRARY
        GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_METADATA_ENABLED ->
            RecommendationProvider.LOCAL_METADATA
        GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LISTENING_ENABLED ->
            RecommendationProvider.LOCAL_LISTENING
        GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_ENABLED ->
            RecommendationProvider.LOCAL_AUDIO
        GoneSmartSettingsKeys.KEY_PROVIDER_RECCOBEATS_ENABLED ->
            RecommendationProvider.RECCOBEATS
        GoneSmartSettingsKeys.KEY_PROVIDER_LISTENBRAINZ_ENABLED ->
            RecommendationProvider.LISTENBRAINZ
        GoneSmartSettingsKeys.KEY_PROVIDER_LASTFM_ENABLED ->
            RecommendationProvider.LASTFM
        else -> null
    }

    private fun onSettingChanged(key: String, checked: Boolean) {
        val provider = recommendationProviderForSetting(key)
        if (
            provider != null &&
            !checked &&
            !RecommendationSourceSelectionPolicy.canDisable(
                provider = provider,
                options = settingsRepository.read()
            )
        ) {
            setSwitch(key, true)
            Toast.makeText(
                this,
                "At least one recommendation source must remain enabled.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        if (key == GoneSmartSettingsKeys.KEY_FALLBACK_WITHOUT_RATING) {
            val options = settingsRepository.read()
            if (options.minimumRatingStars <= 0.0 && !options.smartRatingEnabled) {
                refreshRatingFallbackAvailability(options)
                return
            }
        }
        settingsRepository.setBoolean(key, checked)
        if (provider != null) refreshProviderBadges()
        if (key == GoneSmartSettingsKeys.KEY_PLAYLIST_FOLDERS) refreshPlaylistFolderAvailability()
        if (key == GoneSmartSettingsKeys.KEY_SMART_PLAYLIST_FOLDERS) refreshSmartPlaylistFolderAvailability()
        if (
            key == GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_PLAYLIST_ENABLED ||
            key == GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LIBRARY_ENABLED ||
            key == GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_METADATA_ENABLED ||
            key == GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LISTENING_ENABLED ||
            key == GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_ENABLED ||
            key == GoneSmartSettingsKeys.KEY_PROVIDER_RECCOBEATS_ENABLED ||
            key == GoneSmartSettingsKeys.KEY_PROVIDER_LISTENBRAINZ_ENABLED ||
            key == GoneSmartSettingsKeys.KEY_PROVIDER_LASTFM_ENABLED
        ) {
            updateAudioBadge()
            refreshProviderWeightAvailability()
            if (key == GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_PLAYLIST_ENABLED) {
                refreshPlaylistSizeWeightingAvailability()
            }
        }
        if (key == GoneSmartSettingsKeys.KEY_SMART_RATING) refreshRatingFallbackAvailability()
    }

    private fun setSwitch(key: String, value: Boolean) {
        val switch = switches[key] ?: return
        if (switch.isChecked == value) return
        switch.setOnCheckedChangeListener(null)
        switch.isChecked = value
        switch.setOnCheckedChangeListener { _, checked -> onSettingChanged(key, checked) }
    }

    private val providerBadges = mutableMapOf<RecommendationProvider, Pair<String, TextView>>()

    private fun refreshProviderBadges() {
        if (providerBadges.isEmpty()) return
        val data = ProviderDashboard.latest(this)
        val now = System.currentTimeMillis()
        providerBadges.forEach { (id, pair) ->
            val (key, label) = pair
            val state = ProviderHealth(data.optJSONObject(id.name) ?: org.json.JSONObject())
            val enabled = switches[key]?.isChecked == true
            val paused = enabled && state.until > now
            val detail = when {
                !enabled -> ""
                paused -> "Paused · " + state.status(now)
                state.error.isNotEmpty() -> state.status(now)
                state.recent.length >= 5 && state.status(now) != "Active" -> state.status(now)
                else -> ""
            }
            if (label.text.toString() != detail) label.text = detail
            label.visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
            val providerName = ProviderDashboard.name(id)
            switches[key]?.apply {
                alpha = if (paused) 0.6f else 1f
                thumbTintList = ColorStateList.valueOf(if (paused) COLOR_AMBER else if (enabled) COLOR_ACCENT else 0xFFC8C5CE.toInt())
                contentDescription = listOf(providerName, detail).filter { it.isNotBlank() }.joinToString(", ")
            }
        }
    }

    private fun confirmProviderReset(weights: Boolean, done: () -> Unit = {}) {
        CompanionDialogBuilder(this)
            .setTitle(if (weights) "Reset adaptive weights?" else "Reset provider statistics?")
            .setMessage(if (weights)
                "Start Smart learning again at the next pool fill. Custom weights, statistics, listening links and provider pauses are kept."
                else "Clear counters for both periods at the next pool fill. Adaptive weights, listening links and provider pauses are kept.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Reset") { _, _ ->
                settingsRepository.setString(if (weights) ProviderDashboard.WEIGHTS else ProviderDashboard.STATS,
                    java.util.UUID.randomUUID().toString())
                Toast.makeText(this, "Reset scheduled for the next pool fill.", Toast.LENGTH_SHORT).show()
                done()
            }.show()
    }

    private fun showProviderStatistics(thisBuild: Boolean = true) {
        val data = ProviderDashboard.latest(this)
        val policy = RecommendationProviderPolicy.from(settingsRepository.read())
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(12))
        }
        content.addView(textView(ProviderDashboard.updated(data), 13f, COLOR_TEXT_SECONDARY))
        val resetWeights = settingsRepository.pendingReset(ProviderDashboard.WEIGHTS, data.optString("weightReset"))
        val resetStats = settingsRepository.pendingReset(ProviderDashboard.STATS, data.optString("statsReset"))
        lateinit var dialog: android.app.Dialog
        content.addView(verticalGap(12))
        fun period(title: String, current: Boolean) = CompanionActionButtons.category(this, title, current == thisBuild) {
            if (current != thisBuild) {
                dialog.dismiss()
                showProviderStatistics(current)
            }
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(period("This build", true))
            addView(Space(this@MainActivity), LinearLayout.LayoutParams(dp(8), 1))
            addView(period("All builds", false))
        })
        content.addView(verticalGap(10))
        if (resetWeights || resetStats) content.addView(textView("Reset pending until next pool fill", 13f, COLOR_AMBER))
        content.addView(textView("Accepted counts pool candidates. Queued counts verified additions attributed to a source. Tap a source for details.", 13f, COLOR_TEXT_SECONDARY))
        val now = System.currentTimeMillis()
        for (online in listOf(true, false)) {
            content.addView(verticalGap(14))
            content.addView(sectionTitle(if (online) "ONLINE" else "ON DEVICE"))
            for (id in RecommendationProvider.entries.filter { RecommendationProviderRegistry.require(it).networkRequired == online }) {
                val h = ProviderHealth(data.optJSONObject(id.name) ?: org.json.JSONObject())
                if (resetWeights) h.resetWeights()
                if (resetStats || (thisBuild && data.optString("revision") != BuildConfig.GIT_REVISION)) h.resetStats()
                else if (thisBuild) h.subtract(data.optJSONObject("baseline")?.optJSONObject(id.name))
                val enabled = policy.isEnabled(id)
                val status = if (enabled) h.status(now) else "Off"
                val tone = when {
                    !enabled || status == "Collecting data" -> COLOR_TEXT_SECONDARY
                    status == "Active" -> COLOR_GREEN
                    else -> COLOR_AMBER
                }
                val panel = card().apply {
                    setCardBackgroundColor(COLOR_SURFACE_2)
                    setContentPadding(dp(14), dp(12), dp(14), dp(12))
                }
                val block = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val heading = textView(ProviderDashboard.name(id) + "   ▾", 16f, COLOR_TEXT, true)
                block.addView(heading)
                block.addView(textView(status, 13f, tone, true))
                val numbers = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for ((label, count) in listOf("Found" to h.candidates, "Local" to h.matches, "Accepted" to h.accepted)) {
                    val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    cell.addView(textView(count.toString(), 17f, COLOR_TEXT, true))
                    cell.addView(textView(label, 12f, COLOR_TEXT_SECONDARY))
                    numbers.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
                block.addView(verticalGap(8))
                block.addView(numbers)
                val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
                fun metric(label: String, value: String) {
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    row.addView(textView(label, 13f, COLOR_TEXT_SECONDARY), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(textView(value, 13f, COLOR_TEXT, true))
                    details.addView(verticalGap(5))
                    details.addView(row)
                }
                val factor = if (policy.mode == RecommendationMode.SMART) h.factor() else 1.0
                metric("Next weight", if (enabled && h.until <= now) "%.2f".format((policy.weight(id) * factor).coerceIn(0.25, 1.5)) else "—")
                metric("Pool fills", h.fills.toString())
                metric("Exclusive", h.unique.toString())
                metric("Queued", h.queued.toString())
                if (id == RecommendationProvider.LOCAL_LISTENING)
                    metric("Saved links (all time)", data.optInt("relationships").toString())
                metric("Errors", h.errors.toString())
                if (online) {
                    metric("Requests", h.requests.toString())
                    metric("Mean response", if (h.requests > 0) "${h.elapsed / h.requests} ms" else "—")
                }
                block.addView(details)
                panel.addView(block)
                panel.setOnClickListener {
                    val open = details.visibility != View.VISIBLE
                    details.visibility = if (open) View.VISIBLE else View.GONE
                    heading.text = ProviderDashboard.name(id) + if (open) "   ▴" else "   ▾"
                }
                content.addView(panel)
                content.addView(verticalGap(8))
            }
        }
        content.addView(outlineButton("Retry on next fill") {
            settingsRepository.setString(ProviderDashboard.RETRY, System.currentTimeMillis().toString())
            Toast.makeText(this, "Retry requested. Rate limits still apply.", Toast.LENGTH_SHORT).show()
        })
        content.addView(verticalGap(10))
        content.addView(outlineButton("Reset statistics") {
            confirmProviderReset(false) {
                dialog.dismiss()
                showProviderStatistics(thisBuild)
            }
        })
        dialog = CompanionDialogBuilder(this).setTitle("Provider statistics")
            .setView(ScrollView(this).apply { addView(content) }).setPositiveButton("Close", null).show()
    }

    private fun refreshStatus() {
        refreshProviderBadges()
        if (!::statusHeadline.isInitialized) return

        val service = GoneSmartApplication.xposedService
        val serviceAvailable = service != null
        if (serviceAvailable && !lastServiceAvailable) {
            settingsRepository.synchronizeWithFramework()
            refreshSettingsSwitches()
        }
        lastServiceAvailable = serviceAvailable

        val targetRunning = try {
            service?.runningTargets?.any {
                it.processName == GMMP_PACKAGE || it.processName.startsWith("$GMMP_PACKAGE:")
            } == true
        } catch (_: Throwable) {
            false
        }

        val gmmpVersion = getGmmpVersion()
        val installed = gmmpVersion != null
        checkRevision(installed, targetRunning)
        // The live module can reply before the framework has refreshed its target list.
        val restart = moduleRevision == Revision.RESTART
        val running = targetRunning || restart || moduleRevision == Revision.CURRENT
        val options = settingsRepository.read()
        val runtime = GoneSmartEventStore.snapshot(this)

        when {
            restart -> {
                statusHeadline.text = "Restart GMMP"
                statusSubline.text = "GoneMAD Music Player is using a different GoneSmart build."
            }
            !serviceAvailable -> {
                statusHeadline.text = "Xposed service not connected"
                statusSubline.text = "Open your Xposed framework and verify GoneSmart is enabled."
            }
            running && moduleRevision != Revision.CURRENT -> {
                statusHeadline.text = "GMMP is running"
                statusSubline.text = if (moduleRevision == Revision.CHECKING)
                    "Checking the loaded GoneSmart build…" else "Could not verify the loaded GoneSmart build."
            }
            running && options.enabled -> {
                statusHeadline.text = "GoneSmart module active"
                statusSubline.text = "Injected into GoneMAD Music Player"
            }
            running && !options.enabled -> {
                statusHeadline.text = "GoneSmart disabled"
                statusSubline.text = "GMMP is running with its normal Auto-DJ selection."
            }
            else -> {
                statusHeadline.text = "GoneSmart ready"
                statusSubline.text = "Start GoneMAD Music Player to activate the module."
            }
        }
        // The card itself stays neutral. Health colors belong exclusively to
        // their individual rows so amber/red never blend with a green parent.
        statusCard.setCardBackgroundColor(COLOR_SURFACE)

        val playerState = when {
            !installed -> "Not installed or not visible"
            restart -> "$gmmpVersion • Restart GMMP to load the installed GoneSmart update."
            !running -> "Installed • $gmmpVersion • not running"
            moduleRevision == Revision.CHECKING -> "$gmmpVersion • Checking GoneSmart…"
            moduleRevision == Revision.UNKNOWN -> "$gmmpVersion • Running • build unverified"
            else -> "$gmmpVersion • Running • current GoneSmart build loaded"
        }
        gmmpStatusText.text = "GoneMAD Music Player\n$playerState"
        val gmmpTone = StatusHealthPolicy.gmmp(installed, running, moduleRevision)
        applyStatusTone(gmmpStatusText, gmmpTone)

        val frameworkApi = if (service != null) {
            try { service.apiVersion } catch (_: Throwable) { null }
        } else null
        frameworkStatusText.text = if (service != null) {
            val frameworkName = try { service.frameworkName } catch (_: Throwable) { "Xposed" }
            val frameworkVersion = try { service.frameworkVersion } catch (_: Throwable) { "" }
            val supportSuffix = if (frameworkApi != null &&
                frameworkApi in StatusHealthPolicy.MIN_XPOSED_API..StatusHealthPolicy.TARGET_XPOSED_API
            ) "" else " • unsupported API"
            "Xposed framework\n$frameworkName $frameworkVersion • API ${frameworkApi ?: "?"}$supportSuffix"
        } else {
            "Xposed framework\nNot connected"
        }
        val frameworkTone = StatusHealthPolicy.framework(serviceAvailable, frameworkApi)
        applyStatusTone(frameworkStatusText, frameworkTone)

        runtimeStatusText.text = "GoneSmart state\n${runtimeDescription(runtime)}"
        val runtimeTone = StatusHealthPolicy.runtime(
            serviceAvailable = serviceAvailable,
            gmmpInstalled = installed,
            running = running,
            enabled = options.enabled,
            runtimeMode = runtime.mode
        )
        applyStatusTone(runtimeStatusText, runtimeTone)

        val compatibilityState = GmmpCompatibilityPolicy.state(gmmpVersion)
        compatibilityText.text = when (compatibilityState) {
            GmmpCompatibilityPolicy.State.UNKNOWN ->
                "Compatibility\nGMMP unavailable • tested: ${GmmpCompatibilityPolicy.TESTED_VERSION}"
            GmmpCompatibilityPolicy.State.TESTED ->
                "Compatibility\nTested • GMMP $gmmpVersion"
            GmmpCompatibilityPolicy.State.UNTESTED ->
                "Compatibility\nUntested GMMP version $gmmpVersion • tested: ${GmmpCompatibilityPolicy.TESTED_VERSION}"
        }
        val compatibilityTone = StatusHealthPolicy.compatibility(compatibilityState)
        applyStatusTone(compatibilityText, compatibilityTone)

        val overallTone = StatusHealthPolicy.overall(
            gmmpTone,
            frameworkTone,
            runtimeTone,
            compatibilityTone
        )
        applyStatusTone(statusSummarySection, overallTone)
    }

    private fun runtimeDescription(snapshot: GoneSmartEventStore.RuntimeSnapshot): String {
        val label = when (snapshot.mode) {
            GoneSmartRuntimeContract.MODE_SMART -> "Ready / GoneSmart"
            GoneSmartRuntimeContract.MODE_FALLBACK -> "Fallback / problem"
            GoneSmartRuntimeContract.MODE_STOPPED -> "Problem / stopped"
            else -> "Normal / idle"
        }
        if (snapshot.timestamp <= 0L) return label
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(snapshot.timestamp))
        return "$label • $time\n${snapshot.message}"
    }

    private fun refreshLogs() {
        if (!::logTextView.isInitialized) return
        val access = GoneSmartDiagnosticCapture.hasLogAccess(this)
        val recording = GoneSmartDiagnosticCapture.recordingRequested(this)
        val root = GoneSmartDiagnosticCapture.rootCaptureApproved(this)
        val statusLabel = when {
            !access -> "Logcat permission required • tap a capture button to choose Root, Shizuku or ADB"
            recording -> "Recording enabled (${if (root) "Root" else "READ_LOGS"}) • use notification to stop"
            root -> "Ready • root Logcat enabled • recent snapshots depend on Android retention"
            else -> "Ready • recent snapshots depend on Android retention"
        }
        diagnosticStatusText?.let { if (it.text.toString() != statusLabel) it.text = statusLabel }
        diagnosticRecordingButton?.let {
            val label = if (recording) "Stop recording" else "Start recording"
            if (it.text.toString() != label) it.text = label
        }
        diagnosticRootButton?.visibility =
            if (Build.VERSION.SDK_INT >= 33 && access) View.VISIBLE else View.GONE
        diagnosticRootButton?.let {
            val label = if (root) "Disable root diagnostics" else "Use root for diagnostics"
            if (it.text.toString() != label) it.text = label
        }
        diagnosticBufferChangeButton?.let {
            if (it.text.toString() != "Increase main buffer to 8 MiB") it.text = "Increase main buffer to 8 MiB"
        }
        val savedOriginalBuffer = GoneSmartDiagnosticCapture.previousMainBufferBytes(this)
        diagnosticBufferRestoreButton?.visibility =
            if (savedOriginalBuffer != null) {
                View.VISIBLE
            } else View.GONE
        // Root is already opt-in. Check once per Activity whether Android
        // reset logd across a reboot, without blocking the UI or changing
        // the system-wide buffer implicitly.
        if (savedOriginalBuffer != null && root && !diagnosticBufferResetCheckedThisSession) {
            diagnosticBufferResetCheckedThisSession = true
            Thread({
                val cleared = runCatching {
                    GoneSmartDiagnosticCapture.clearStaleMainBufferRestore(applicationContext)
                }.getOrDefault(false)
                if (cleared) runOnUiThread {
                    diagnosticBufferStatusText?.text =
                        "Android already reset main to its original size; Restore is no longer needed."
                    refreshLogs()
                }
            }, "GoneSmartLogcatResetCheck").start()
        }
        val text = localizedFeatureLogs(GoneSmartEventStore.logText(this))
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        val summary = GoneSmartEventStore.summary(this)
        val countLabel =
            "${summary.total} events • Smart DJ ${summary.smartDj} • Playlists ${summary.playlists} • Flip ${summary.flip} • ${companionTrackAutoDjLabel()} ${summary.trackMix} • UI ${summary.ui} • System ${summary.system}" +
                (if (summary.wrapped > 0) " • Wrapped ${summary.wrapped}" else "") +
                if (summary.other > 0) " • Other ${summary.other}" else ""
        if (logCountText.text.toString() != countLabel) logCountText.text = countLabel
        val newLogText = if (lines.isEmpty()) {
            "No events yet. Activity will appear here as you use GoneSmart."
        } else {
            lines.joinToString("\n")
        }
        if (logTextView.text.toString() != newLogText) logTextView.text = newLogText
    }

    private fun requireDiagnosticAccess(): Boolean {
        if (GoneSmartDiagnosticCapture.hasLogAccess(this)) return true
        CompanionDialogBuilder(this)
            .setTitle("Enable detailed GMMP logs")
            .setMessage(
                "Android restricts access to other apps' Logcat data. Choose how to grant " +
                    "GoneSmart the READ_LOGS permission.\n\n" +
                    "Root: approve one Magisk/SuperSU prompt; no PC needed.\n\n" +
                    "Without root: use Shizuku + aShell on your phone, or a computer with ADB.\n\n" +
                    "Logs can contain private information; only enable this on a device you control."
            )
            .setPositiveButton("Grant via root") { _, _ ->
                confirmRootDiagnosticGrant()
            }
            .setNeutralButton("Without root") { _, _ ->
                showNonRootDiagnosticSetup()
            }
            .setNegativeButton("Cancel", null)
            .show()
        return false
    }

    private fun inspectDiagnosticBuffers() {
        if (diagnosticBufferBusy) return
        diagnosticBufferBusy = true
        diagnosticBufferStatusText?.text = "Checking Android Logcat buffer capacities…"
        Thread({
            val result = runCatching {
                val cleared = GoneSmartDiagnosticCapture.clearStaleMainBufferRestore(
                    applicationContext
                )
                val display = LogcatBufferPolicy.display(
                    GoneSmartDiagnosticCapture.inspectLogcatBuffers(applicationContext)
                )
                if (cleared) "$display\nAndroid already restored its original size; saved restore state cleared."
                else display
            }
            runOnUiThread {
                diagnosticBufferBusy = false
                result.onSuccess {
                    diagnosticBufferStatusText?.text = it
                    refreshLogs()
                }
                    .onFailure {
                        diagnosticBufferStatusText?.text =
                            "Could not read sizes. Root or ADB log access may be required."
                        showDiagnosticError(it)
                    }
            }
        }, "GoneSmartLogcatBufferInspect").start()
    }

    private fun confirmDiagnosticBufferChange() {
        if (diagnosticBufferBusy) return
        if (!GoneSmartDiagnosticCapture.rootCaptureApproved(this)) {
            CompanionDialogBuilder(this)
                .setTitle("Root access required")
                .setMessage(
                    "Changing Android's system-wide Logcat buffer requires root. " +
                        "Enable diagnostic root access first, then return to this button. " +
                        "No buffer settings will change during permission setup."
                )
                .setPositiveButton("Enable root access") { _, _ -> confirmRootDiagnosticGrant() }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        diagnosticBufferBusy = true
        diagnosticBufferStatusText?.text = "Checking the current size before offering a change…"
        Thread({
            val result = runCatching {
                GoneSmartDiagnosticCapture.inspectLogcatBuffers(applicationContext)
            }
            runOnUiThread {
                diagnosticBufferBusy = false
                result.onSuccess { buffers ->
                    diagnosticBufferStatusText?.text = LogcatBufferPolicy.display(buffers)
                    val main = buffers.getValue("main").sizeBytes
                    val savedOriginal = GoneSmartDiagnosticCapture.previousMainBufferBytes(this)
                    if (savedOriginal != null && savedOriginal != main) {
                        CompanionDialogBuilder(this)
                            .setTitle("Restore state still active")
                            .setMessage(
                                "GoneSmart saved ${LogcatBufferPolicy.format(savedOriginal)} " +
                                    "as the previous buffer size. Android now reports " +
                                    "${LogcatBufferPolicy.format(main)}. Restore the previous " +
                                    "size or inspect the external change before increasing again."
                            )
                            .setPositiveButton("OK", null)
                            .show()
                    } else if (main >= LogcatBufferPolicy.TARGET_MAIN_BYTES) {
                        CompanionDialogBuilder(this)
                            .setTitle("Already at least 8 MiB")
                            .setMessage(
                                "Android already uses ${LogcatBufferPolicy.format(main)} for " +
                                    "the main Logcat buffer. GoneSmart has not changed it."
                            )
                            .setPositiveButton("OK", null)
                            .show()
                    } else if (!LogcatBufferPolicy.restorable(main)) {
                        showDiagnosticError(IllegalStateException(
                            "The original size cannot be safely saved for restoration."
                        ))
                    } else {
                        CompanionDialogBuilder(this)
                            .setTitle("Increase Android main Logcat buffer?")
                            .setMessage(
                                "Current main buffer: ${LogcatBufferPolicy.format(main)}.\n" +
                                    "Proposed: 8 MiB (only main; system/crash unchanged).\n\n" +
                                    "This system-wide setting may use up to " +
                                    "${LogcatBufferPolicy.format(LogcatBufferPolicy.TARGET_MAIN_BYTES - main)} " +
                                    "additional RAM while active. No recording service will run. " +
                                    "This helps retain future logs, but does not guarantee five " +
                                    "minutes or recover already overwritten messages.\n\n" +
                                    "GoneSmart will remember the previous size and provide a " +
                                    "separate Restore button. If Android already reset the " +
                                    "buffer to its saved original after a reboot, the stale " +
                                    "restore record will be cleared before increasing again."
                            )
                            .setPositiveButton("Increase to 8 MiB") { _, _ ->
                                executeDiagnosticBufferChange(restore = false)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }.onFailure(::showDiagnosticError)
            }
        }, "GoneSmartLogcatBufferPrecheck").start()
    }

    private fun confirmDiagnosticBufferRestore(previous: Long) {
        if (diagnosticBufferBusy) return
        diagnosticBufferBusy = true
        diagnosticBufferStatusText?.text = "Checking current buffer size before restoration…"
        Thread({
            val result = runCatching {
                GoneSmartDiagnosticCapture.inspectLogcatBuffers(applicationContext)
            }
            runOnUiThread {
                diagnosticBufferBusy = false
                result.onSuccess { buffers ->
                    diagnosticBufferStatusText?.text = LogcatBufferPolicy.display(buffers)
                    val current = buffers.getValue("main").sizeBytes
                    val applied = GoneSmartDiagnosticCapture.appliedMainBufferBytes(this)
                    val state = LogcatBufferPolicy.restoreState(previous, applied, current)
                    if (state == LogcatBufferPolicy.RestoreState.CHANGED_EXTERNALLY) {
                        CompanionDialogBuilder(this)
                            .setTitle("Main buffer changed elsewhere")
                            .setMessage(
                                "GoneSmart last applied ${LogcatBufferPolicy.format(applied!!)}, " +
                                    "but Android now reports ${LogcatBufferPolicy.format(current)}. " +
                                    "To avoid overwriting another setting, no restoration " +
                                    "will be attempted."
                            )
                            .setPositiveButton("OK", null)
                            .show()
                        return@onSuccess
                    }
                    val legacy = state ==
                        LogcatBufferPolicy.RestoreState.LEGACY_APPLIED_SIZE_UNKNOWN
                    val explanation = when {
                        state == LogcatBufferPolicy.RestoreState.ALREADY_ORIGINAL ->
                            "Android already reports the saved original size " +
                                "(${LogcatBufferPolicy.format(previous)}). " +
                                "GoneSmart will only clear the saved restore state."
                        legacy ->
                            "The older GoneSmart build saved the original main buffer size " +
                                "(${LogcatBufferPolicy.format(previous)}), but not the size " +
                                "Android actually accepted. Android now reports " +
                                "${LogcatBufferPolicy.format(current)}.\n\n" +
                                "Restoring will replace that current size with the saved " +
                                "original. If you changed the buffer manually afterward, " +
                                "that newer setting will also be overwritten."
                        else ->
                            "GoneSmart previously changed main to " +
                                "${LogcatBufferPolicy.format(current)}. " +
                                "Restore the saved original " +
                                "${LogcatBufferPolicy.format(previous)}?"
                    }
                    CompanionDialogBuilder(this)
                        .setTitle(if (legacy) "Restore size saved by older build?"
                            else "Restore main Logcat buffer?")
                        .setMessage("$explanation\n\nSystem/crash buffers will remain unchanged.")
                        .setPositiveButton("Restore") { _, _ ->
                            executeDiagnosticBufferChange(
                                restore = true,
                                confirmedCurrentBytes = current,
                                allowLegacyUnverified = legacy
                            )
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }.onFailure(::showDiagnosticError)
            }
        }, "GoneSmartLogcatBufferRestorePrecheck").start()
    }

    private fun executeDiagnosticBufferChange(
        restore: Boolean,
        confirmedCurrentBytes: Long? = null,
        allowLegacyUnverified: Boolean = false
    ) {
        if (diagnosticBufferBusy) return
        diagnosticBufferBusy = true
        diagnosticBufferStatusText?.text =
            if (restore) "Restoring main Logcat buffer…" else "Setting main Logcat buffer…"
        Thread({
            val result = runCatching {
                val message = if (restore) {
                    GoneSmartDiagnosticCapture.restoreMainBuffer(
                        applicationContext,
                        requireNotNull(confirmedCurrentBytes),
                        allowLegacyUnverified
                    )
                } else {
                    val (before, after) = GoneSmartDiagnosticCapture.enlargeMainBuffer(applicationContext)
                    if (before == after) "Already at ${LogcatBufferPolicy.format(after)}; unchanged."
                    else "Main Logcat buffer: ${LogcatBufferPolicy.format(before)} → " +
                        "${LogcatBufferPolicy.format(after)}" +
                        (if (after < LogcatBufferPolicy.TARGET_MAIN_BYTES) {
                            " (Android accepted less than the requested 8 MiB; restore available)."
                        } else " (restore available).")
                }
                val sizes = LogcatBufferPolicy.display(
                    GoneSmartDiagnosticCapture.inspectLogcatBuffers(applicationContext)
                )
                "$message\n$sizes"
            }
            runOnUiThread {
                diagnosticBufferBusy = false
                result.onSuccess { diagnosticBufferStatusText?.text = it }
                    .onFailure {
                        diagnosticBufferStatusText?.text =
                            "Could not verify the buffer change; check sizes before retrying."
                        showDiagnosticError(it)
                    }
                refreshLogs()
            }
        }, "GoneSmartLogcatBufferChange").start()
    }

    private fun toggleRootDiagnosticCapture() {
        if (GoneSmartDiagnosticCapture.recordingRequested(this)) {
            Toast.makeText(
                this, "Stop recording before changing the capture mode.", Toast.LENGTH_LONG
            ).show()
            return
        }
        if (GoneSmartDiagnosticCapture.rootCaptureApproved(this)) {
            val previous = GoneSmartDiagnosticCapture.previousMainBufferBytes(this)
            if (previous != null) {
                CompanionDialogBuilder(this)
                    .setTitle("Leave the enlarged Logcat buffer active?")
                    .setMessage(
                        "Disabling diagnostic root access will not undo the system-wide " +
                            "main Logcat buffer change. Restore the saved previous size " +
                            "(${LogcatBufferPolicy.format(previous)}) first if you want " +
                            "to release that extra buffer capacity."
                    )
                    .setPositiveButton("Disable root anyway") { _, _ ->
                        GoneSmartDiagnosticCapture.setRootCaptureApproved(this, false)
                        refreshLogs()
                    }
                    .setNegativeButton("Keep root access", null)
                    .show()
            } else {
                GoneSmartDiagnosticCapture.setRootCaptureApproved(this, false)
                refreshLogs()
            }
        } else {
            confirmRootDiagnosticGrant()
        }
    }

    private fun confirmRootDiagnosticGrant() {
        if (diagnosticGrantBusy) return
        CompanionDialogBuilder(this)
            .setTitle("Enable privileged diagnostic logging?")
            .setMessage(
                "GoneSmart will ask Magisk/SuperSU for root access. It will verify the root identity " +
                    "and, if necessary, grant:\n\n" +
                    DiagnosticPermissionCommands.LOCAL_SHELL_GRANT +
                    "\n\nAfter approval, GoneSmart will also run UID-filtered Logcat under root " +
                    "when you explicitly save logs or start a recording. This avoids Android 13+ " +
                    "background restrictions. Only GMMP and GoneSmart UIDs are requested, " +
                    "exports stay local until you share them, and recording can be stopped. " +
                    "A separate, explicitly confirmed button can also change the system-wide " +
                    "main Logcat buffer size; granting root alone never changes it. " +
                    "System logs can still contain private information."
            )
            .setPositiveButton("Request root") { _, _ -> grantDiagnosticViaRoot() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun grantDiagnosticViaRoot() {
        if (diagnosticGrantBusy) return
        diagnosticGrantBusy = true
        diagnosticStatusText?.text = "Waiting for root approval (Magisk)…"
        Thread({
            val result = runCatching {
                GoneSmartLogPermissionSetup.grantViaRoot(applicationContext)
            }
            runOnUiThread {
                diagnosticGrantBusy = false
                result.onSuccess {
                    Toast.makeText(
                        this, "Logcat access granted. You can now capture logs.", Toast.LENGTH_LONG
                    ).show()
                }.onFailure(::showDiagnosticError)
                refreshLogs()
            }
        }, "GoneSmartRootLogGrant").start()
    }

    private fun showNonRootDiagnosticSetup() {
        CompanionDialogBuilder(this)
            .setTitle("Enable logs without root")
            .setMessage(
                "No PC (Android 11+): Install Shizuku and start it through Android's " +
                    "Wireless debugging developer option, then use aShell with Shizuku " +
                    "access. In aShell run:\n\n" +
                    DiagnosticPermissionCommands.LOCAL_SHELL_GRANT +
                    "\n\nShizuku setup: https://shizuku.rikka.app/guide/setup/\n\n" +
                    "Alternatively, on a PC with USB debugging run:\n\n" +
                    DiagnosticPermissionCommands.ADB_GRANT +
                    "\n\nA normal Android app cannot directly approve READ_LOGS without " +
                    "root, shell/ADB or a privileged service. Once granted, return here and " +
                    "use Save last 5 minutes or Start recording."
            )
            .setPositiveButton("Copy phone command") { _, _ ->
                copyDiagnosticCommand(DiagnosticPermissionCommands.LOCAL_SHELL_GRANT)
            }
            .setNeutralButton("Copy PC command") { _, _ ->
                copyDiagnosticCommand(DiagnosticPermissionCommands.ADB_GRANT)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun copyDiagnosticCommand(command: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("GoneSmart Logcat access", command))
        Toast.makeText(this, "Permission command copied", Toast.LENGTH_SHORT).show()
    }

    private fun saveDiagnosticSnapshot() {
        if (!requireDiagnosticAccess() || diagnosticCaptureBusy) return
        diagnosticCaptureBusy = true
        diagnosticStatusText?.text = "Collecting available Logcat (up to 5 minutes)…"
        Thread({
            val result = runCatching { GoneSmartDiagnosticCapture.snapshot(applicationContext) }
            runOnUiThread {
                diagnosticCaptureBusy = false
                result.onSuccess { shareDiagnosticZip(it) }
                    .onFailure { showDiagnosticError(it) }
                refreshLogs()
            }
        }, "GoneSmartSnapshotExport").start()
    }

    private fun toggleDiagnosticRecording() {
        if (GoneSmartDiagnosticCapture.recordingRequested(this)) {
            GoneSmartDiagnosticCapture.setRecordingRequested(this, false)
            stopService(Intent(this, GoneSmartLogCaptureService::class.java))
            refreshLogs()
            return
        }
        if (!requireDiagnosticAccess()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            diagnosticNotificationRequest.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startDiagnosticRecording()
    }

    private fun startDiagnosticRecording() {
        val launched = runCatching {
            GoneSmartDiagnosticCapture.setRecordingRequested(this, true)
            ContextCompat.startForegroundService(
                this, Intent(this, GoneSmartLogCaptureService::class.java)
                    .setAction(GoneSmartLogCaptureService.ACTION_START)
            )
        }
        launched.onFailure {
            GoneSmartDiagnosticCapture.setRecordingRequested(this, false)
            showDiagnosticError(it)
        }
        refreshLogs()
    }

    private fun shareMatchHistory() {
        if (diagnosticCaptureBusy) return
        diagnosticCaptureBusy = true
        Thread({
            val result = runCatching {
                GoneSmartDiagnosticCapture.exportMatchHistory(applicationContext)
            }
            runOnUiThread {
                diagnosticCaptureBusy = false
                result.onSuccess { shareDiagnosticZip(it) }
                    .onFailure { showDiagnosticError(it) }
                refreshLogs()
            }
        }, "GoneSmartMatchHistoryExport").start()
    }

    private fun confirmClearMatchHistory() {
        if (diagnosticCaptureBusy) return
        CompanionDialogBuilder(this)
            .setTitle("Clear match history?")
            .setMessage("Delete saved match history? Other logs and music statistics are not affected.")
            .setPositiveButton("Clear") { _, _ ->
                diagnosticCaptureBusy = true
                Thread({
                    val result = runCatching {
                        check(DetailedMatchHistory.clear(applicationContext)) {
                            "Could not delete all match history files."
                        }
                    }
                    runOnUiThread {
                        diagnosticCaptureBusy = false
                        result.onSuccess {
                            Toast.makeText(this, "Match history cleared", Toast.LENGTH_SHORT).show()
                        }.onFailure { showDiagnosticError(it) }
                    }
                }, "GoneSmartMatchHistoryClear").start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun shareDiagnosticRecording() {
        if (diagnosticCaptureBusy) return
        diagnosticCaptureBusy = true
        diagnosticStatusText?.text = "Preparing recorded trace…"
        Thread({
            val result = runCatching {
                GoneSmartDiagnosticCapture.exportRecording(applicationContext)
            }
            runOnUiThread {
                diagnosticCaptureBusy = false
                result.onSuccess { shareDiagnosticZip(it) }
                    .onFailure { showDiagnosticError(it) }
                refreshLogs()
            }
        }, "GoneSmartRecordingExport").start()
    }

    private fun shareDiagnosticZip(file: File) {
        runCatching {
            val uri = GoneSmartDiagnosticCapture.shareUri(this, file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newUri(contentResolver, "GoneSmart diagnostics", uri)
            }
            startActivity(Intent.createChooser(intent, "Share GoneSmart diagnostic logs"))
        }.onFailure(::showDiagnosticError)
    }

    private fun showDiagnosticError(error: Throwable) {
        Log.w("GoneSmartDiagnostics", "Diagnostic action failed", error)
        CompanionDialogBuilder(this)
            .setTitle("Diagnostic capture unavailable")
            .setMessage(error.message ?: "Unable to capture logs. Please check ADB permission and try again.")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showGmmpUpdateWarningIfNeeded() {
        val gmmpVersion = getGmmpVersion() ?: return
        val preferences = getSharedPreferences(COMPATIBILITY_PREFS, Context.MODE_PRIVATE)
        val acknowledgedVersions =
            preferences.getStringSet(KEY_ACKNOWLEDGED_GMMP_UPDATE_WARNING_VERSIONS, emptySet())
                ?.toSet()
                .orEmpty()
        if (!GmmpUpdateWarningPolicy.shouldShow(gmmpVersion, acknowledgedVersions)) return

        val compatibilityState = GmmpCompatibilityPolicy.state(gmmpVersion)
        val message = when (compatibilityState) {
            GmmpCompatibilityPolicy.State.TESTED ->
                "GoneSmart is tested with GMMP $gmmpVersion. Future GMMP updates can change internal components and temporarily break GoneSmart features.\n\nWe recommend disabling automatic Play Store updates for GMMP and checking GoneSmart compatibility before updating."
            GmmpCompatibilityPolicy.State.UNTESTED ->
                "Installed GMMP $gmmpVersion has not been verified with GoneSmart yet. New GMMP versions can temporarily break GoneSmart features.\n\nWe recommend disabling automatic Play Store updates for GMMP and checking the GoneSmart compatibility status before updating again."
            GmmpCompatibilityPolicy.State.UNKNOWN -> return
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, dp(24), dp(6))
        }
        content.addView(textView(message, 14f, COLOR_TEXT_SECONDARY))
        content.addView(verticalGap(14))
        val doNotShowAgain = CheckBox(this).apply {
            text = "Don't show again for GMMP $gmmpVersion"
            setTextColor(COLOR_TEXT)
            textSize = 14f
        }
        content.addView(doNotShowAgain)

        fun acknowledgeIfRequested() {
            if (!doNotShowAgain.isChecked) return
            val updated = GmmpUpdateWarningPolicy.withAcknowledged(gmmpVersion, acknowledgedVersions)
            preferences.edit()
                .putStringSet(KEY_ACKNOWLEDGED_GMMP_UPDATE_WARNING_VERSIONS, updated)
                .apply()
        }

        CompanionDialogBuilder(this)
            .setTitle("GMMP automatic updates")
            .setView(content)
            .setPositiveButton("Got it") { _, _ -> acknowledgeIfRequested() }
            .setNeutralButton("Open Play Store") { _, _ ->
                acknowledgeIfRequested()
                openGmmpPlayStore()
            }
            .show()
    }

    private fun openGmmpPlayStore() {
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$GMMP_PACKAGE")).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            setPackage("com.android.vending")
        }
        try {
            startActivity(marketIntent)
        } catch (_: Throwable) {
            openUrl("https://play.google.com/store/apps/details?id=$GMMP_PACKAGE")
        }
    }

    private fun getGmmpVersion(): String? {
        return try {
            val info = if (android.os.Build.VERSION.SDK_INT >= 33) {
                packageManager.getPackageInfo(GMMP_PACKAGE, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(GMMP_PACKAGE, 0)
            }
            info.versionName
        } catch (_: Throwable) {
            null
        }
    }

    private fun openGmmp() {
        val intent = packageManager.getLaunchIntentForPackage(GMMP_PACKAGE)
        if (intent == null) {
            Toast.makeText(this, "GoneMAD Music Player was not found.", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(intent)
    }

    private fun restartGmmp() {
        val launchIntent = packageManager.getLaunchIntentForPackage(GMMP_PACKAGE)
        if (launchIntent == null) {
            Toast.makeText(this, "GoneMAD Music Player was not found.", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Restarting GMMP…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "am force-stop $GMMP_PACKAGE"))
                val exitCode = process.waitFor()
                if (exitCode != 0) throw IllegalStateException("root force-stop returned $exitCode")
                Thread.sleep(450L)
                runOnUiThread {
                    try {
                        startActivity(launchIntent)
                    } catch (_: Throwable) {
                        Toast.makeText(this, "GMMP was stopped but could not be opened automatically.", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (_: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, "Could not restart GMMP. Root access may be unavailable.", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun refreshUpdateStatus() {
        val (message, detail, color) = when (val state = updateState) {
            GitHubReleaseChecker.State.Checking -> Triple("Checking GitHub Releases…", "No APK downloads are started.", COLOR_TEXT_SECONDARY)
            is GitHubReleaseChecker.State.UpToDate -> Triple("You have the latest published release", "GitHub: v${state.version}", COLOR_GREEN)
            is GitHubReleaseChecker.State.NewVersion -> Triple("New version available: v${state.version}", "Open Obtainium to install this update.", COLOR_AMBER)
            is GitHubReleaseChecker.State.DevelopmentBuild -> Triple("Development build", "Latest published release: v${state.version}", COLOR_ACCENT)
            is GitHubReleaseChecker.State.Unavailable -> Triple("Update check unavailable", "Check your connection or retry. ${state.reason}", COLOR_TEXT_SECONDARY)
        }
        updateStatusText?.apply {
            text = message
            setTextColor(color)
        }
        updateVersionText?.text = detail
    }

    private fun checkForUpdates() {
        if (updateCheckRunning) return
        updateCheckRunning = true
        updateState = GitHubReleaseChecker.State.Checking
        refreshUpdateStatus()
        GitHubReleaseChecker.check(BuildConfig.VERSION_NAME) { result ->
            runOnUiThread {
                updateCheckRunning = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                updateState = result
                refreshUpdateStatus()
            }
        }
    }

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, "Could not open link", Toast.LENGTH_SHORT).show() }
    }

    private fun openObtainium() {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("obtainium://add/https://github.com/alagga/GoneSmart")
        ).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            setPackage("dev.imranr.obtainium")
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            CompanionDialogBuilder(this)
                .setTitle("Obtainium is not installed")
                .setMessage("Obtainium can track GoneSmart's GitHub Releases and install signed updates. Install Obtainium first or add the GoneSmart repository URL manually.")
                .setPositiveButton("Get Obtainium") { _, _ -> openUrl("https://github.com/ImranR98/Obtainium/releases/latest") }
                .setNeutralButton("View GoneSmart") { _, _ -> openUrl("https://github.com/alagga/GoneSmart") }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun pageContainer(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(12), dp(24), dp(34))
    }

    private fun scrollPage(content: View): View = ScrollView(this).apply {
        isFillViewport = true
        clipToPadding = false
        addView(content)
    }

    private fun card(): MaterialCardView = MaterialCardView(this).apply {
        radius = dp(24).toFloat()
        cardElevation = 0f
        strokeWidth = 0
        setCardBackgroundColor(COLOR_SURFACE)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun infoCard(title: String, body: String, action: (() -> View)? = null): View {
        val card = card().apply { setContentPadding(dp(20), dp(18), dp(20), dp(18)) }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(textView(title, 17f, COLOR_TEXT, bold = true))
        content.addView(textView(body, 14f, COLOR_TEXT_SECONDARY).apply { setPadding(0, dp(7), 0, 0) })
        if (action != null) {
            content.addView(verticalGap(12))
            content.addView(action())
        }
        card.addView(content)
        return card
    }

    private fun statusRow(title: String, value: String): TextView {
        return textView("$title\n$value", 14f, COLOR_TEXT_SECONDARY).apply {
            setLineSpacing(0f, 1.08f)
            setPadding(dp(22), dp(13), dp(22), dp(13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun applyStatusTone(view: View, tone: StatusHealthPolicy.Tone) {
        val accent = when (tone) {
            StatusHealthPolicy.Tone.GREEN -> COLOR_GREEN
            StatusHealthPolicy.Tone.AMBER -> COLOR_AMBER
            StatusHealthPolicy.Tone.RED -> COLOR_RED
        }
        view.setBackgroundColor(blendColors(COLOR_SURFACE, accent, 0.30f))
    }

    private fun blendColors(base: Int, accent: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        fun channel(baseChannel: Int, accentChannel: Int): Int =
            (baseChannel + (accentChannel - baseChannel) * f).roundToInt()
        return Color.rgb(
            channel(Color.red(base), Color.red(accent)),
            channel(Color.green(base), Color.green(accent)),
            channel(Color.blue(base), Color.blue(accent))
        )
    }

    private fun pageTitle(text: String): View = textView(text, 31f, COLOR_TEXT, bold = true).apply {
        setPadding(dp(4), dp(4), 0, dp(26))
    }

    private fun sectionTitle(text: String): View = textView(text, 15f, COLOR_ACCENT, bold = true).apply {
        letterSpacing = 0.08f
        setPadding(dp(6), dp(10), 0, dp(12))
    }

    private fun actionButton(text: String, onClick: () -> Unit): MaterialButton =
        CompanionActionButtons.primary(this, text, onClick)

    private fun outlineButton(text: String, onClick: () -> Unit): MaterialButton =
        CompanionActionButtons.outline(this, text, onClick)

    private fun textView(text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            setTypeface(typeface, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(0xFF343239.toInt())
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
    }

    private fun verticalGap(heightDp: Int): View = Space(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
    }

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun withAlpha(color: Int, fraction: Float): Int {
        val alpha = (255 * fraction.coerceIn(0f, 1f)).toInt()
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()

    private data class SettingSpec(
        val key: String,
        val glyph: String,
        val title: String,
        val subtitle: String,
        val accent: Int
    )
}
