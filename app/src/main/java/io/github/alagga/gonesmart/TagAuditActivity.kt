package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagReviewSession.Row
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Field-scoped review. Only the separate verified confirmation can start a library change. */
class TagAuditActivity : AppCompatActivity() {
    private companion object {
        val METADATA = listOf("Title", "Artist", "Album", "Album artist", "Composer", "Remixer", "Year")
        val saves=Executors.newSingleThreadExecutor()
    }
    private data class ReviewRow(val track: TagAuditTrack, val items: List<TagReviewPolicy.Item>, val solved:Row?=null)
    private val worker = Executors.newSingleThreadExecutor()
    private var task: Future<*>? = null
    private var generation = 0
    private var busy = false
    private lateinit var panel:LibraryPanel
    private val pendingScan get()=getSharedPreferences("library-resume",MODE_PRIVATE)
    private val inbox by lazy { intent.getBooleanExtra(TagImportStore.INBOX,false) }
    private var openedImports=emptySet<String>()
    private var importsMenu:android.view.MenuItem?=null
    private var autoButton:MaterialButton?=null
    private val importsListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,_ -> refreshImports() }
    private fun refreshImports() {
        val n=TagImportStore.count(this,genreMode)
        val state=if(TagImportStore.generation(this,genreMode)==null) "Off" else "On"
        importsMenu?.title="New imports · $state"+if(n>0) " · $n to review" else ""
        autoButton?.apply {
            text=if(n==0) "New imports · $state" else "New imports · $n to review"
            isEnabled=!busy
            alpha=if(busy) 0.42f else 1f
        }
    }
    private fun checkerHelp() {
        val topics=linkedMapOf(
            "Start a local check" to if(genreMode)
                "Scan genres checks the styles in GMMP. No issues includes plausible custom styles. No suggestion means there is no usable value to propose. Check possible splits in Needs review. Use Find track to edit a genre yourself."
            else "Choose Tag fields, then Scan library. Check titles, artists, albums, album artists, composers, remix artists and years here. Use Genre Checker for genres. Find track opens the editor even when there is no suggestion.",
            "Select and write changes" to
                "Scanning leaves files unchanged. Check the old and new values, including Safe changes. Selected files counts each file once. Removable tags clears promotional text from "+(if(genreMode) "Genre" else "Album")+". Set tags asks for confirmation before writing to local MP3s. Keep a separate copy of your music.",
            "Ignore a suggestion" to
                "Swipe left to ignore the findings shown on that card. Tap Undo immediately or open Ignored and choose Restore finding. The same local suggestion stays ignored on the next scan if the file, field and value match. Unsupported files also appear in Ignored.",
            "Use AI check" to
                "From the full review, export "+aiScope+" as JSON, or the whole scan as ZIP. Only share filenames and tags with a service you trust. Import its answers into the same scan. AI solved contains suggestions, not writes. You can move explicit keep answers to Ignored. Missing answers do not count as approval.",
            "Check new imports" to
                "Turn on New imports separately in each checker. Existing tracks are excluded. Review the Removable tags checkbox before enabling automatic edits. New writable MP3s can receive Safe changes after a GMMP scan. The badge opens tracks that need a decision.",
            "Find and undo a change" to
                "Open Solved for verified results in this review. Undo history also includes older edits. Search the previous value or filename, check the matching fields and tap Review undo. Changed files may be skipped. Each checker shows its own fields.",
            "Backups and interrupted edits" to
                "Export private backup saves tag history for both checkers, including paths. Import backup adds history without editing music. Restore tags from backup writes selected eligible values. For an interrupted edit, open Undo history and review Recover. A mixed interruption must be handled together in Genre Checker.",
            "Troubleshoot a batch" to
                "After a GoneSmart update, fully restart GMMP. A rejected file can be skipped. An uncertain write stops the batch. In the full checker, open Review reports and export the last write issues before starting another batch. Check reports for private information before sharing."
        )
        CompanionDialogBuilder(this).setTitle("$auditTitle help")
            .setItems(topics.keys.toTypedArray()) { _,i ->
                val topic=topics.entries.elementAt(i)
                CompanionDialogBuilder(this).setTitle(topic.key).setMessage(topic.value)
                    .setNegativeButton("Back") { _,_-> checkerHelp() }
                    .setOnCancelListener { checkerHelp() }.setPositiveButton("Close",null).show()
            }.setNegativeButton("Close",null).show()
    }

    private fun importsDialog() {
        if(busy) return
        val on=TagImportStore.generation(this,genreMode)!=null
        val count=TagImportStore.count(this,genreMode)
        val content=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(skin.dp(20),skin.dp(6),skin.dp(20),skin.dp(8))
        }
        val dialog=CompanionDialogBuilder(this).setTitle("New imports")
            .setView(ScrollView(this).apply { addView(content) }).setNegativeButton("Close",null).create()
        content.addView(skin.text(if(on) TagImportStore.prefs(this,genreMode).getString(TagImportStore.STATUS,null).orEmpty()
            else "Automatic checks are off",15f,LibraryToolUi.TEXT,true))
        content.addView(skin.text((if(genreMode) "Check genres only. " else "Check metadata except genres. ")+"Write Safe changes to new MP3s after GMMP scans. Tracks needing review stay unchanged. Undo is available in history. Existing tracks are excluded when you enable this."))
        val clear=android.widget.CheckBox(this).apply {
            text="Automatically apply “${TagReviewPolicy.Category.REMOVABLE.label}”"
            setTextColor(LibraryToolUi.TEXT)
            isChecked=TagImportStore.prefs(this@TagAuditActivity,genreMode).getBoolean(TagImportStore.CLEAR,!on)
            if(on) setOnCheckedChangeListener { _,checked ->
                TagImportStore.prefs(this@TagAuditActivity,genreMode).edit().putBoolean(TagImportStore.CLEAR,checked).apply()
            }
        }
        content.addView(clear)
        content.addView(skin.text("Only pure promotional text or links in the ${if(genreMode) "genre" else "album"} field qualify. Conflicts go to Needs review.",13f))
        if(!inbox && count>0) content.addView(skin.button(if(genreMode) "Review new tracks ($count)" else "Needs review ($count)",true) {
            dialog.dismiss()
            startActivity(android.content.Intent(this,TagAuditActivity::class.java).putExtra("genres_only",genreMode).putExtra(TagImportStore.INBOX,true))
        })
        if(on) content.addView(skin.button("Check for new imports now") {
            dialog.dismiss()
            TagImportWorker.schedule(applicationContext,0)
            Toast.makeText(this,"Check queued",Toast.LENGTH_SHORT).show()
        })
        content.addView(skin.button(if(on) "Turn off" else "Enable automatic writes",!on) {
            dialog.dismiss()
            if(on) TagImportStore.disable(applicationContext,genreMode) else enableImports(clear.isChecked)
        })
        dialog.show()
    }
    private fun enableImports(clearPromotions:Boolean) {
        val token=begin("Recording existing tracks…")
        requestProgressPermission()
        val op=panel.begin("Set up new imports",genreMode) { cancelWork() }
        task=worker.submit {
            val result=runCatching {
                val tracks=TagAuditLiveLibrary.request(applicationContext) { label,n,total ->
                    op.progress(label,n,total)
                }
                op.await()
                TagImportStore.enable(applicationContext,tracks,clearPromotions,genreMode)
                val signal=checkNotNull(TagImportStore.generation(applicationContext,genreMode))
                TagImportStore.prefs(applicationContext).edit().putString(TagImportStore.TOKEN,signal).apply()
                GoneSmartSettingsRepository(applicationContext).setString(TagImportStore.TOKEN,signal)
                tracks.size
            }
            post(token) {
                val message=result.fold({ "New imports enabled · $it existing tracks excluded" },
                    { "Setup failed. Open GMMP and retry." })
                panel.end(message)
                status.text=message
                finishWork()
                Toast.makeText(this,message,Toast.LENGTH_LONG).show()
            }
        }
    }

    private val pendingKey get()=if(genreMode) "genre" else "metadata"
    private var writeBusy = false
    private lateinit var libraryActions:TagLibraryActions
    private lateinit var writeActions:LinearLayout
    private var readOnly = emptySet<String>()
    private var visibleReadOnly = 0
    private var rows = emptyList<Row>()
        set(value) {
            field=value
            readOnly=value.mapNotNullTo(hashSetOf()) { row ->
                row.track.key.takeIf { TagApplyPolicy.readOnlyReason(row.track)!=null }
            }
        }
    private var visible = emptyList<ReviewRow>()
    private val selected = mutableSetOf<TagReviewPolicy.Key>()
    private val ignored = mutableSetOf<TagReviewPolicy.Key>()
    private val manual = mutableMapOf<TagReviewPolicy.Key, String>()
    private val aiDrafts = mutableMapOf<TagReviewPolicy.Key, TagAiReviewPolicy.Draft>()
    private var genreBaseRows = emptyList<Row>()
    private val auditTitle get() = if (genreMode) "Genre Checker" else "ID3 Tag Checker"
    private val lookupOutcomes = mutableMapOf<String, String>()
    private var category = TagReviewPolicy.Category.SAFE
    private var genreMode = false
    private var genreLookupSummary = ""
    private var chosenFields = METADATA.filterNot { it == "Composer" }.toSet()
    private val skin by lazy { LibraryToolUi(this) }
    private lateinit var screen: LinearLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var body: LinearLayout
    private lateinit var scanOptions: LinearLayout
    private lateinit var scanHint: TextView
    private lateinit var setup: ScrollView
    private lateinit var results: LinearLayout
    private var detail: ScrollView? = null
    private lateinit var list: TagReviewList
    private var ignoreNotice:com.google.android.material.snackbar.Snackbar?=null
    private val saveIgnored=Runnable { if(!busy && !isDestroyed) checkpoint() }
    private lateinit var status: TextView
    private lateinit var summary: TextView
    private lateinit var selection: TextView
    private lateinit var empty: TextView
    private lateinit var scan: MaterialButton
    private lateinit var genreScan: MaterialButton
    private lateinit var aiButton: MaterialButton
    private lateinit var fieldButton: MaterialButton
    private lateinit var openResults: MaterialButton
    private lateinit var categoryButton: MaterialButton
    private lateinit var selectVisible: MaterialButton
    private lateinit var reviewSelected: MaterialButton
    private lateinit var setTags: MaterialButton
    private var missingOnly = false
    private lateinit var genres: MaterialButton
    private lateinit var cancel: MaterialButton
    private lateinit var progress: LinearProgressIndicator
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val notificationPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }

    private val savedReview by lazy {
        java.io.File(noBackupFilesDir,if(genreMode) "genre-review-v1.bin" else "metadata-review-v1.bin")
    }
    private var lastPosition=0
    private var lastOffset=0
    private fun rememberPosition() {
        if(results.visibility==View.VISIBLE && list.childCount>0) {
            lastPosition=list.firstVisiblePosition
            lastOffset=list.getChildAt(0).top
        }
    }
    private fun snapshot():TagReviewSession.Snapshot {
        rememberPosition()
        return TagReviewSession.Snapshot(rows,genreBaseRows,chosenFields.toSet(),category,lastPosition,lastOffset,
            selected.toSet(),ignored.toSet(),manual.toMap(),aiDrafts.toMap(),lookupOutcomes.toMap(),genreLookupSummary)
    }
    private fun checkpoint(clearKey:String?=null) {
        if(rows.isEmpty() && !inbox) return
        val data=snapshot()
        if(inbox) {
            val opened=openedImports
            val app=applicationContext
            saves.execute {
                runCatching { TagImportStore.save(app,data,opened,genreMode) }.onFailure {
                    android.util.Log.w("GoneSmart","TagImport | could not save review")
                }
            }
            return
        }
        val file=savedReview
        val app=applicationContext
        saves.execute {
            try { TagReviewSession.save(file,data)
                if(clearKey!=null) app.getSharedPreferences("library-resume",MODE_PRIVATE).edit().remove(clearKey).apply()
            }
            catch(_:Exception) { android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(app,"Could not save this review. Check free space.",Toast.LENGTH_LONG).show()
            } }
        }
    }
    private fun restore(snapshotData:TagReviewSession.Snapshot) {
        val saved=TagReviewSession.scoped(snapshotData,genreMode)
        val data=if(genreMode && (saved.outcomes.isNotEmpty() || saved.summary.isNotEmpty())) {
            val local=saved.base.map { it.copy(findings=it.findings.filter { f -> f.field=="Genre" },query=null,
                written=it.written.intersect(setOf("Genre"))) }
            saved.copy(rows=local,base=local,selected=emptySet(),outcomes=emptyMap(),summary="",category=TagReviewPolicy.Category.REVIEW)
        } else saved
        rows=data.rows; genreBaseRows=data.base; chosenFields=data.chosen
        selected.clear(); selected.addAll(data.selected.filterNot { it.track in readOnly })
        manual.clear(); manual.putAll(data.manual)
        aiDrafts.clear(); aiDrafts.putAll(data.ai)
        ignored.clear(); ignored.addAll(data.ignored)
        lookupOutcomes.clear(); lookupOutcomes.putAll(data.outcomes)
        genreLookupSummary=data.summary
        lastPosition=data.position; lastOffset=data.offset
        setBusy(false)
        status.text="Saved review · ${rows.size} tracks. Scan again for library changes."
        showResults(if(genreMode && data.category==TagReviewPolicy.Category.REVIEW &&
            rows.none { row -> row.items.any { activeCategory(it)==TagReviewPolicy.Category.REVIEW } } &&
            rows.any { row -> row.items.any { activeCategory(it)==TagReviewPolicy.Category.MISSING } })
            TagReviewPolicy.Category.MISSING else data.category)
        list.setSelectionFromTop(data.position,data.offset)
    }
    private fun resumeSaved() {
        val token=begin("Opening saved review…")
        cancel.visibility=View.GONE
        val file=savedReview
        saves.execute {
            val result=runCatching { if(inbox) TagImportStore.load(applicationContext,genreMode) else if(file.exists()) TagReviewSession.load(file) else null }
            post(token) {
                val data=result.getOrNull()
                if(data!=null) {
                    if(inbox) openedImports=data.rows.mapTo(hashSetOf()) { it.track.key }
                    restore(data)
                } else {
                    setBusy(false)
                    status.text=if(result.isFailure) "Saved review unavailable. Start a fresh scan." else "Ready to scan"
                }
            }
        }
    }
    private val reportPicker=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null && !busy && rows.isNotEmpty()) {
            val data=snapshot()
            val token=begin("Matching report to this review…")
            requestProgressPermission()
            val op=panel.begin("Import review",genreMode) { cancelWork() }
            task=worker.submit {
                val result=runCatching {
                    checkNotNull(contentResolver.openInputStream(uri)).use { TagReviewSession.importZip(it,data,genreMode) { n -> op.await(); op.progress("Matching decisions",n,0) } }
                }
                post(token) {
                    panel.end(if(result.isSuccess) "Ready for review" else "Import failed")
                    restore(data)
                    result.fold({ imported ->
                        CompanionDialogBuilder(this).setTitle("Import review decisions?")
                            .setMessage("${imported.matched} matching tags · ${imported.skipped} skipped. Replace selections, drafts and ignored flags for matching tags only. No files will be written.")
                            .setNegativeButton("Cancel",null)
                            .setPositiveButton("Import") { _,_-> restore(imported.snapshot); checkpoint() }.show()
                    },{
                        CompanionDialogBuilder(this).setTitle("Report not imported")
                            .setMessage("Choose a matching GoneSmart review ZIP for this scan. Invalid or duplicate entries and unmatched reports are rejected.")
                            .setPositiveButton("OK",null).show()
                    })
                }
            }
        }
    }
    private val aiImport = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null && !busy && rows.isNotEmpty()) importAiReview(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        genreMode = intent.getBooleanExtra("genres_only",false)
        GenreAuditWorker.retire(applicationContext)
        screen = skin.root(auditTitle) { navigateBack() }
        toolbar = screen.getChildAt(0) as MaterialToolbar
        toolbar.menu.clear()
        toolbar.setOnMenuItemClickListener(null)
        body = skin.body(screen)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scanOptions=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        controls.addView(scanOptions)
        scanOptions.addView(skin.text("Local scan", 22f, LibraryToolUi.TEXT, true))
        scanOptions.addView(skin.text("Scan the current library and review suggestions before applying changes."))
        fieldButton = skin.button("Tag fields") { chooseFields() }
        scanOptions.addView(fieldButton)
        fieldButton.visibility = if (genreMode) View.GONE else View.VISIBLE
        scan = skin.button("Scan library", primary = true) { confirmScan(false) }
        genreScan = skin.button("Scan genres", primary = true) { confirmScan(true) }
        scanOptions.addView(scan)
        scanOptions.addView(genreScan)
        scan.visibility = if (genreMode) View.GONE else View.VISIBLE
        genreScan.visibility = if (genreMode) View.VISIBLE else View.GONE
        aiButton = skin.button("AI check") { aiCheck() }
        controls.addView(aiButton)
        if(!inbox) {
            val imports=skin.button("New imports") { importsDialog() }
            controls.addView(imports)
            autoButton=imports
        }
        if(inbox) scanOptions.visibility=View.GONE 
        status = skin.text("Ready to scan", 14f, LibraryToolUi.TEXT, true)
        controls.addView(status)
        progress = skin.progress()
        controls.addView(progress)
        cancel = skin.button("Cancel") {
            if(panel.job!=null) panel.job?.command("Cancel")
            else if(writeBusy) {
                libraryActions.stopAfterFile()
                cancel.isEnabled=false
                cancel.text="Stopping after this file…"
            } else cancelWork()
        }
        val pauseLocal=skin.button("Pause") {}
        controls.addView(pauseLocal)
        controls.addView(cancel)
        panel=LibraryPanel(this,pauseLocal,cancel)
        openResults = skin.button(if (genreMode) "Open genre results" else "Open metadata results", primary = true) { showResults(); list.setSelectionFromTop(lastPosition,lastOffset) }
        controls.addView(openResults)
        libraryActions=TagLibraryActions(this,worker,panel,genreMode,{ busy },{ label ->
            writeBusy=true
            begin(label)
            requestProgressPermission()
            panel.begin(label,genreMode) { libraryActions.stopAfterFile() }
            if(label in setOf("Writing tags","Restoring tags","Undoing changes","Recovering files","Checking selected files…")) {
                cancel.text=if(label=="Checking selected files…") "Stop checking" else "Stop after current file"
                cancel.visibility=View.VISIBLE
            }
        },{ label,done,total ->
            status.text="$label · $done / $total"
            skin.progress(progress,done,total)
        },{ label,changed ->
            writeBusy=false
            if("completed" in label && libraryActions.revertedIds.isNotEmpty()) {
                selected.removeAll { it.track in libraryActions.revertedIds }
                if(changed.isEmpty()) checkpoint()
            }
            if(changed.isNotEmpty()) {
                val applied=libraryActions.applied
                val restored=mutableMapOf<String,Map<String,String>>()
                fun updated(source:List<Row>)=source.mapNotNull { row ->
                    val id=row.track.key
                    val undo=libraryActions.restored[id]
                    when {
                        id !in changed -> row
                        undo!=null -> if(TagFileHistory.matches(undo,row.track))
                            row.restored(restored.getOrPut(id) { TagFileHistory.values(undo).filterKeys { it in TagApplyPolicy.checkerFields(genreMode) } }) else row
                        else -> applied[id]?.let { row.verified(it,id in libraryActions.currentIds) }
                    }
                }
                val shared=rows===genreBaseRows
                rows=updated(rows)
                genreBaseRows=if(shared) rows else updated(genreBaseRows)
                fun completed(k:TagReviewPolicy.Key)=when {
                    k.track !in changed -> false
                    k.track in libraryActions.restored -> k.field in restored[k.track].orEmpty()
                    else -> k.track !in applied || k.field in applied.getValue(k.track)
                }
                selected.removeAll(::completed)
                manual.keys.removeAll(::completed)
                ignored.removeAll(::completed)
                aiDrafts.keys.removeAll(::completed)
                changed.forEach { lookupOutcomes.remove(it) }
                if(category==TagReviewPolicy.Category.SELECTED && selected.isEmpty() && applied.isNotEmpty())
                    category=TagReviewPolicy.Category.SOLVED
                if(rows.isEmpty()) { visible=emptyList(); render() }
                if(rows.isEmpty() && !inbox) saves.execute { savedReview.delete() } else checkpoint()
            }
            if("completed" in label) report("$auditTitle · $label")
            status.text=if("completed" in label) label else "Ready"
            setBusy(false)
            if(rows.isNotEmpty()) showResults()
        })
        importsMenu=toolbar.menu.add("New imports").setOnMenuItemClickListener { importsDialog(); true }
        toolbar.menu.add("Undo history").setOnMenuItemClickListener { libraryActions.history(); true }
        toolbar.menu.add("Tag backups").setOnMenuItemClickListener { libraryActions.archive(); true }
        if(!inbox) toolbar.menu.add("Review reports").setOnMenuItemClickListener {
            if(!busy) CompanionDialogBuilder(this).setTitle("Review reports")
                .setItems(arrayOf("Export review report","Import review report","Export last write issues")) { _,n ->
                    when {
                        n==2 -> TagBatchReport.share(this,genreMode)
                        rows.isEmpty() -> Toast.makeText(this,"Scan or resume a review first.",Toast.LENGTH_SHORT).show()
                        n==0 -> exportReview()
                        else -> reportPicker.launch(arrayOf("*/*"))
                    }
                }.show()
            true
        }
        toolbar.menu.add("Help").setOnMenuItemClickListener { checkerHelp(); true }
        scanHint=skin.text(if(genreMode) "Keep custom styles and clean up duplicates. Review uncertain splits or use AI check for missing genres." else "Use Genre Checker for genres. Find track lets you edit a song after scanning.")
        if(!inbox) controls.addView(scanHint)
        setup = ScrollView(this).apply { isFillViewport = false; addView(controls) }
        body.addView(setup, LinearLayout.LayoutParams(-1, -1))

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        summary = skin.text(size = 13f)
        results.addView(summary)
        categoryButton = CompanionActionButtons.selector(this, "Safe changes") { chooseCategory() }

        selectVisible = skin.button("") {
            val keys=visible.flatMap { it.items }.filter(::selectable).map { it.key }
            if(keys.isNotEmpty() && keys.all { it in selected }) selected.removeAll(keys.toSet())
            else selected.addAll(keys)
            val position=list.firstVisiblePosition
            render()
            list.setSelection(position.coerceAtLeast(0))
        }.apply {
            iconGravity=MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding=0
            iconSize=skin.dp(24)
        }
        val filters=LinearLayout(this).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL
            addView(categoryButton,LinearLayout.LayoutParams(0,-2,1f))
            addView(selectVisible,LinearLayout.LayoutParams(skin.dp(48),skin.dp(48)).apply { marginStart=skin.dp(8) })
        }
        results.addView(filters)
        reviewSelected = skin.button("Selected") { showResults(TagReviewPolicy.Category.SELECTED) }
        setTags = skin.button("Set tags", primary = true) { prepareSetTags() }
        writeActions=skin.buttonRow(reviewSelected,setTags)
        genres = skin.button(if(inbox) "Full library" else "AI check") {
            if(inbox) {
                startActivity(android.content.Intent(this,TagAuditActivity::class.java)
                    .putExtra("genres_only",genreMode))
                finish()
            } else aiCheck()
        }
        results.addView(skin.buttonRow(skin.button("Find track") { findTrack() },genres))
        selection = skin.text(size = 12f)
        results.addView(selection)
        empty = skin.text("No findings in this category.")
        results.addView(empty)
        list = TagReviewList(this).apply {
            canSwipe={ position ->
                !busy && results.visibility==View.VISIBLE && TagReviewPolicy.canIgnore(category) &&
                    visible.getOrNull(position)?.items?.isNotEmpty()==true
            }
            ignore={ position -> ignoreVisibleCard(position) }
            skin.list(this)
            choiceMode = ListView.CHOICE_MODE_NONE
            setOnItemClickListener { _, _, position, _ ->
                visible.getOrNull(position)?.let { row ->
                    if(row.solved!=null) libraryActions.fileHistory(row.solved) { allTags(row.track) }
                    else if(category==TagReviewPolicy.Category.CLEAN) allTags(row.track)
                    else showDetails(row)
                }
            }
        }
        results.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        results.addView(writeActions)
        body.addView(results, LinearLayout.LayoutParams(-1, -1))
        results.visibility = View.GONE
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = navigateBack()
        })
        setContentView(screen)
        setBusy(false)
        updateFields()
        updateAiButton()
        val interrupted=pendingScan.getStringSet(pendingKey,null)
        if(!inbox && interrupted!=null && LibraryOperation.jobs.isEmpty()) {
            chosenFields=interrupted.intersect(METADATA.toSet())
            updateFields()
            startScan(genreMode)
        } else resumeSaved()
    }

    override fun onStop() {
        uiHandler.removeCallbacks(saveIgnored)
        closeIgnoreNotice()
        if(!busy) checkpoint()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        TagImportStore.prefs(this,genreMode).registerOnSharedPreferenceChangeListener(importsListener)
        refreshImports()
        // Refresh after returning from Android notification settings as well.
    }
    override fun onPause() {
        TagImportStore.prefs(this,genreMode).unregisterOnSharedPreferenceChangeListener(importsListener)
        super.onPause()
    }
    private fun updateAiButton() {
        aiButton.visibility=if(inbox || rows.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun requestProgressPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun navigateBack() {
        if(panel.job!=null) { moveTaskToBack(true); return }
        if(writeBusy) { Toast.makeText(this,"Please wait for the current file to finish.",Toast.LENGTH_SHORT).show(); return }
        when {
            detail != null -> closeDetails()
            inbox && !busy -> finish()
            results.visibility == View.VISIBLE -> { rememberPosition(); showSetup() }
            busy -> CompanionDialogBuilder(this).setTitle("Cancel scan?")
                .setMessage("Leaving cancels the current check.")
                .setNegativeButton("Keep checking", null)
                .setPositiveButton("Leave") { _, _ -> cancelWork(); finish() }.show()
            else -> finish()
        }
    }

    private fun showSetup() {
        closeIgnoreNotice()
        removeDetail()
        results.visibility = View.GONE
        setup.visibility = View.VISIBLE
        toolbar.title = auditTitle
    }
    private fun showResults(next: TagReviewPolicy.Category = category) {
        closeIgnoreNotice()
        removeDetail()
        category = next
        missingOnly = false
        setup.visibility = View.GONE
        results.visibility = View.VISIBLE
        toolbar.title = if(inbox) (if(genreMode) "New imports · Genres" else "New imports") else if (genreMode) "Genre review" else "Metadata review"
        render()
    }

    private fun updateFields() {
        fieldButton.text = "Tag fields (" + chosenFields.size + " of " + METADATA.size + ")"
        scan.isEnabled = !busy && chosenFields.isNotEmpty()
        scan.alpha=if(scan.isEnabled) 1f else 0.42f
    }
    private fun chooseFields() {
        val choices = METADATA.map { it in chosenFields }.toBooleanArray()
        CompanionDialogBuilder(this).setTitle("Tags to check")
            .setMultiChoiceItems(METADATA.toTypedArray(), choices) { _, i, checked -> choices[i] = checked }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                chosenFields = METADATA.filterIndexed { i, _ -> choices[i] }.toSet()
                updateFields()
                if (rows.isNotEmpty()) status.text = "Tag selection updated. Open results to review."
            }.show()
    }

    private fun confirmScan(genresOnly: Boolean) {
        if (busy) return
        if (rows.isNotEmpty()) {
            CompanionDialogBuilder(this).setTitle("Start a new check?")
                .setMessage("Selections and drafts will be cleared. Unchanged local suggestions stay ignored. Written changes remain in history.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start check") { _, _ -> startScan(genresOnly) }.show()
        } else startScan(genresOnly)
    }
    private fun startScan(genresOnly: Boolean) {
        genreMode = genresOnly
        genreLookupSummary = ""

        category = TagReviewPolicy.Category.SAFE
        val previous=if(rows.isNotEmpty()) snapshot() else null
        val reviewFile=savedReview
        val token = begin("Reading current GMMP library…")
        requestProgressPermission()
        pendingScan.edit().putStringSet(pendingKey,chosenFields.toSet()).apply()
        val op=panel.begin(if(genreMode) "Genre scan" else "ID3 Tag Checker",genreMode) {
            pendingScan.edit().remove(pendingKey).apply()
            cancelWork()
        }
        task = worker.submit {
            try {
                val scanStart=android.os.SystemClock.elapsedRealtime()
                val tracks = TagAuditLiveLibrary.request(applicationContext) { label, done, total ->
                    op.progress("Reading GMMP",done,total)
                    post(token) { status.text = label; skin.progress(progress, done, total) }
                }
                op.await()
                op.progress("Checking library",0,tracks.size)
                val readMs=android.os.SystemClock.elapsedRealtime()-scanStart
                val inspection=TagScanCheck.Inspection { op.await() }
                val inspected=TagScanCheck.scan(applicationContext,tracks,genresOnly,{ count ->
                    op.await()
                    op.progress("Checking library",count,tracks.size)
                    post(token) {
                        status.text = "Checking tags · " + count + " / " + tracks.size
                        skin.progress(progress,count,tracks.size)
                    }
                },inspection) { metrics -> Log.i("GoneSmart","TagAudit | revision="+BuildConfig.GIT_REVISION+" | readMs="+readMs+" "+metrics) }
                // An automatically resumed scan may start before resumeSaved().
                val prior=previous ?: if(reviewFile.exists()) runCatching { TagReviewSession.load(reviewFile) }.getOrNull() else null
                val retained=TagReviewSession.retainedIgnores(prior,inspected)
                post(token) {
                    selected.clear(); manual.clear(); ignored.clear(); aiDrafts.clear(); lookupOutcomes.clear()
                    ignored.addAll(retained)
                    lastPosition=0; lastOffset=0
                    genreBaseRows = inspected
                    rows = inspected
                    val warning=if(inspection.missed>0)
                        "GMMP disconnected. ${inspection.missed} files could not be checked. Only verified changes appear in Solved."
                        else null
                    status.text = warning ?: ("Checked " + rows.size + " tracks.")
                    val key=pendingKey
                    val file=savedReview
                    if(rows.isEmpty()) {
                        saves.execute { file.delete() }
                        pendingScan.edit().remove(key).apply()
                    } else checkpoint(key)
                    panel.end(warning ?: "${rows.size} tracks · ${rows.count { it.written.isNotEmpty() }} solved")
                    report("$auditTitle · Checked ${rows.size} tracks")
                    finishWork()
                    if(warning!=null) {
                        report(warning)
                        CompanionDialogBuilder(this).setTitle("Incomplete scan").setMessage(warning)
                            .setPositiveButton("OK",null).show()
                    }
                }
            } catch (error: Exception) {
                post(token) {
                    panel.end("Scan failed")
                    pendingScan.edit().remove(pendingKey).apply()
                    val detail=error.message ?: "GMMP library read failed."
                    status.text=if(rows.isEmpty()) detail else "$detail Previous review kept."
                    report(status.text.toString())
                    task=null
                    setBusy(false)
                }
            }
        }
    }

    private fun inScope(item: TagReviewPolicy.Item) =
        item.key.field in TagApplyPolicy.checkerFields(genreMode)
    private fun requested(item: TagReviewPolicy.Item) =
        inScope(item) && (genreMode || inbox || item.key.field in chosenFields || item.key in aiDrafts)
    private fun activeCategory(item: TagReviewPolicy.Item): TagReviewPolicy.Category? {
        if (!inScope(item) || (item.manualOnly && item.key !in manual)) return null
        if (item.key in ignored) return TagReviewPolicy.Category.IGNORED
        if (!requested(item)) return TagReviewPolicy.Category.OPTIONAL
        aiDrafts[item.key]?.let { return it.category }
        if (item.key in manual || (inbox && (item.category==TagReviewPolicy.Category.SAFE || item.category==TagReviewPolicy.Category.REMOVABLE))) return TagReviewPolicy.Category.REVIEW
        return item.category
    }
    private fun proposed(item: TagReviewPolicy.Item): String? =
        manual[item.key] ?: item.finding.proposed.takeUnless { item.key in aiDrafts }
    private fun selectable(item: TagReviewPolicy.Item): Boolean =
        item.key.track !in readOnly && inScope(item) && (!item.manualOnly || item.key in manual) && item.key !in ignored && (item.key !in aiDrafts || item.key in manual) &&
            (proposed(item).isNullOrBlank() || proposed(item) != item.finding.before)

    private fun isRemoval(item: TagReviewPolicy.Item) =
        proposed(item)=="" && ((item.finding.remove && item.key !in manual) ||
            (item.key in manual && (item.key.field in setOf("Genre","Remixer"))))
    private fun displayProposal(item: TagReviewPolicy.Item): String =
        if (isRemoval(item)) "(remove tag)" else proposed(item) ?: aiLabel(item)

    private fun aiLabel(item: TagReviewPolicy.Item) = when (aiDrafts[item.key]?.solved) {
        true -> "AI recommends keeping the current value"
        false -> "AI uncertain"
        null -> "No suggestion"
    }

    private fun needsValue(item: TagReviewPolicy.Item) =
        (proposed(item).isNullOrBlank() && !isRemoval(item)) || proposed(item) == item.finding.before
    private fun shown(item: TagReviewPolicy.Item) =
        if (category == TagReviewPolicy.Category.SELECTED) item.key in selected && selectable(item) &&
            (!missingOnly || needsValue(item))
        else if(category==TagReviewPolicy.Category.TEST) false
        else activeCategory(item) == category

    private fun noGenreIssues(row:Row)=genreMode && !inbox &&
        TagReviewPolicy.noGenreIssues(row,manual.keys,aiDrafts.keys,ignored,selected)

    private fun counts(): Map<TagReviewPolicy.Category, Int> {
        val seen=java.util.EnumSet.noneOf(TagReviewPolicy.Category::class.java)
        val counts=TagReviewPolicy.fileCounts(rows) { row ->
            seen.clear()
            if(TagApplyPolicy.unsupportedFormat(row.track)) seen.add(TagReviewPolicy.Category.IGNORED)
            else if(noGenreIssues(row)) seen.add(TagReviewPolicy.Category.CLEAN)
            else row.items.mapNotNullTo(seen,::activeCategory)
            seen
        }
        counts[TagReviewPolicy.Category.SOLVED]=rows.count { it.written.isNotEmpty() && !TagApplyPolicy.unsupportedFormat(it.track) }
        counts[TagReviewPolicy.Category.SELECTED] = TagReviewPolicy.selectedFiles(selected)
        return counts
    }
    private fun categoryColor(c: TagReviewPolicy.Category): Int = when (c) {
        TagReviewPolicy.Category.CLEAN, TagReviewPolicy.Category.SOLVED, TagReviewPolicy.Category.SAFE -> 0xFF4CC96A.toInt()
        TagReviewPolicy.Category.AI_SOLVED -> LibraryToolUi.ACCENT
        TagReviewPolicy.Category.REVIEW -> 0xFFFFC857.toInt()
        TagReviewPolicy.Category.REMOVABLE -> LibraryToolUi.ACCENT
        TagReviewPolicy.Category.MISSING -> 0xFFFF5C68.toInt()
        TagReviewPolicy.Category.SELECTED -> LibraryToolUi.ACCENT
        else -> LibraryToolUi.SECONDARY
    }
    private fun categorySymbol(c: TagReviewPolicy.Category): String = when (c) {
        TagReviewPolicy.Category.SAFE -> "✓"
        TagReviewPolicy.Category.REVIEW -> "!"
        TagReviewPolicy.Category.AI_SOLVED -> "✦"
        TagReviewPolicy.Category.REMOVABLE -> "⌫"
        TagReviewPolicy.Category.MISSING -> "?"
        TagReviewPolicy.Category.OPTIONAL -> "−"
        TagReviewPolicy.Category.SELECTED -> "✓"
        TagReviewPolicy.Category.IGNORED -> "⊘"
        TagReviewPolicy.Category.TEST -> "♪"
        TagReviewPolicy.Category.SOLVED -> "✓"
        TagReviewPolicy.Category.CLEAN -> "✓"
    }
    private fun styledCategory(c: TagReviewPolicy.Category, suffix: String = ""): CharSequence =
        skin.reviewLabel(categorySymbol(c), c.label, categoryColor(c), suffix)

    private fun chooseCategory() {
        val categories = TagReviewPolicy.Category.values().filter {
            it != TagReviewPolicy.Category.TEST && (it != TagReviewPolicy.Category.CLEAN || (genreMode && !inbox)) &&
                (!genreMode || it != TagReviewPolicy.Category.OPTIONAL) && (!inbox || it != TagReviewPolicy.Category.AI_SOLVED) && (!inbox || (it!=TagReviewPolicy.Category.SAFE && it!=TagReviewPolicy.Category.REMOVABLE))
        }
        val totals = counts()
        CompanionDialogBuilder(this).setTitle("Filter tags")
            .setSingleChoiceItems(categories.map { styledCategory(it, " (" + (totals[it] ?: 0) + ")") }.toTypedArray(),
                categories.indexOf(category)) { dialog, index ->
                dialog.dismiss()
                showResults(categories[index])
            }.setNegativeButton("Cancel", null).show()
    }
    private fun closeIgnoreNotice() {
        ignoreNotice?.dismiss()
        ignoreNotice=null
        if(::list.isInitialized) list.resetSwipe()
    }

    private fun ignoreVisibleCard(position:Int) {
        val row=visible.getOrNull(position) ?: return
        if(busy || !TagReviewPolicy.canIgnore(category) || row.items.isEmpty()) return
        closeIgnoreNotice()
        val first=list.firstVisiblePosition
        val top=(list.getChildAt(0)?.top ?: list.paddingTop)-list.paddingTop
        val change=TagReviewPolicy.ignoreCard(row.items,selected,ignored)
        fun redraw() {
            render()
            if(visible.isNotEmpty()) list.setSelectionFromTop(first.coerceIn(0,visible.lastIndex),top)
            // Collapse successive gestures into one private snapshot on large libraries.
            uiHandler.removeCallbacks(saveIgnored)
            uiHandler.postDelayed(saveIgnored,750)
        }
        redraw()
        val message=if(change.keys.size==1) "Ignored · "+change.keys.first().field
            else "Ignored ${change.keys.size} findings"
        val bar=com.google.android.material.snackbar.Snackbar.make(results,message,5500)
            .setBackgroundTint(LibraryToolUi.SURFACE)
            .setTextColor(LibraryToolUi.TEXT)
            .setActionTextColor(LibraryToolUi.ACCENT)
        if(writeActions.visibility==View.VISIBLE) bar.setAnchorView(writeActions)
        ignoreNotice=bar
        bar.setAction("Undo") {
            if(ignoreNotice===bar && !busy) {
                ignoreNotice=null
                change.undo(selected,ignored)
                redraw()
            }
        }
        bar.show()
    }

    private fun render() {
        if (!::list.isInitialized) return
        list.resetSwipe()
        val totals = counts()
        summary.text = "${rows.size} tracks · ${totals[TagReviewPolicy.Category.SAFE] ?: 0} safe · ${totals[TagReviewPolicy.Category.REVIEW] ?: 0} to review"
        val solved = totals[TagReviewPolicy.Category.AI_SOLVED] ?: 0
        if(inbox) summary.text="${totals[TagReviewPolicy.Category.REVIEW] ?: 0} new tracks to review · Apply or ignore each suggestion"
        if(genreMode) {
            val missing=totals[TagReviewPolicy.Category.MISSING] ?: 0
            if(inbox) summary.text="${totals[TagReviewPolicy.Category.REVIEW] ?: 0} to review · $missing without a suggestion"
            else if(missing>0) summary.append(" · $missing without a suggestion")
        }
        if(category==TagReviewPolicy.Category.IGNORED) summary.text="Manually ignored findings and unsupported formats"
        if(category==TagReviewPolicy.Category.SOLVED) summary.text="Tap a file for changes and undo"
        if(category==TagReviewPolicy.Category.CLEAN) summary.text="No genre issues found. Tap a track to edit its genre."
        else if (solved > 0) summary.append(" · $solved AI solved")
        categoryButton.text = styledCategory(category, " (" + (totals[category] ?: 0) + ")  ▾")
        visible = if(category==TagReviewPolicy.Category.CLEAN)
            rows.mapNotNull { if(noGenreIssues(it)) ReviewRow(it.track,emptyList()) else null }
        else if(category==TagReviewPolicy.Category.SOLVED)
            rows.filter { it.written.isNotEmpty() && !TagApplyPolicy.unsupportedFormat(it.track) }.map { ReviewRow(it.track,emptyList(),it) }
        else rows.mapNotNull { row ->
            if(TagApplyPolicy.unsupportedFormat(row.track)) {
                return@mapNotNull if(category==TagReviewPolicy.Category.IGNORED)
                    ReviewRow(row.track,emptyList()) else null
            }
            val items = row.items.filter(::shown)
            if (items.isEmpty()) null else ReviewRow(row.track, items)
        }
        visibleReadOnly=visible.count { it.track.key in readOnly }
        val hasSelection = TagReviewPolicy.canIgnore(category)
        selectVisible.visibility=if(category==TagReviewPolicy.Category.CLEAN) View.GONE else View.VISIBLE
        list.adapter = skin.rows(visible,
            selected = if (hasSelection) { row: ReviewRow ->
                val eligible = row.items.filter(::selectable)
                eligible.isNotEmpty() && eligible.all { it.key in selected }
            } else null,
            onSelection = if (hasSelection) { row: ReviewRow, checked: Boolean ->
                row.items.filter(::selectable).forEach { if (checked) selected.add(it.key) else selected.remove(it.key) }
                if (category == TagReviewPolicy.Category.SELECTED) render() else updateSelection()
            } else null,
            canSelect = { row -> row.items.any(::selectable) }
        ) { row -> compactReview(row) }
        empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when (category) {
            TagReviewPolicy.Category.CLEAN -> "No other tracks passed the local genre check without findings."
            TagReviewPolicy.Category.SOLVED -> "Verified edits and confirmed selections appear here."
            TagReviewPolicy.Category.REMOVABLE -> "No clearly promotional " + (if (genreMode) "genre" else "album") + " values to remove."
            TagReviewPolicy.Category.AI_SOLVED -> "Open AI check to export tags and import suggestions."
            TagReviewPolicy.Category.MISSING -> "All requested fields have values or suggestions."
            TagReviewPolicy.Category.SELECTED -> "No selected changes. Choose safe changes or review a tag manually."
            TagReviewPolicy.Category.OPTIONAL -> "No findings outside the requested fields."
            else -> "No findings in this category."
        }
        selectVisible.isEnabled = hasSelection && visible.any { row -> row.items.any(::selectable) }
        genres.visibility = if (inbox || genreBaseRows.isNotEmpty()) View.VISIBLE else View.GONE
        updateSelection()
    }
    private fun updateSelection() {
        genres.isEnabled = !busy
        val clear=selectVisible.isEnabled && visible.all { row -> row.items.all { !selectable(it) || it.key in selected } }
        selectVisible.setIconResource(if(clear) R.drawable.gs_clear_shown else R.drawable.gs_select_shown)
        selectVisible.contentDescription=if(clear) "Deselect all shown" else "Select all shown"
        androidx.appcompat.widget.TooltipCompat.setTooltipText(selectVisible,selectVisible.contentDescription)
        selection.text = "${visible.size} tracks shown" +
            (if(visibleReadOnly>0) " · $visibleReadOnly read-only" else if(visible.isNotEmpty() && TagReviewPolicy.canIgnore(category)) " · Swipe left to ignore" else "")
        writeActions.visibility=if(selected.isEmpty()) View.GONE else View.VISIBLE
        val fileCount=TagReviewPolicy.selectedFiles(selected)
        reviewSelected.text = "Selected ($fileCount)"
        reviewSelected.isEnabled = selected.isNotEmpty()
        setTags.isEnabled = selected.isNotEmpty()
        if (category == TagReviewPolicy.Category.SELECTED) categoryButton.text =
            styledCategory(category, " (" + fileCount + ")  ▾")
    }
    private fun before(item: TagReviewPolicy.Item) =
        if (item.key.field == "Remixer" && item.finding.before.isBlank()) "(raw tag not read)"
        else item.finding.before.ifBlank { "(empty / unknown)" }
    private fun compactReview(row: ReviewRow): CharSequence {
        val text = android.text.SpannableStringBuilder()
        text.append(row.track.artist.ifBlank { "Unknown artist" }).append(" — ")
            .append(row.track.title.ifBlank { row.track.filename })
        if(category==TagReviewPolicy.Category.CLEAN) {
            val start=text.length
            text.append("\n✓ ").append(row.track.genre)
            text.setSpan(android.text.style.ForegroundColorSpan(categoryColor(TagReviewPolicy.Category.CLEAN)),
                start,text.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        row.solved?.let { solved ->
            val start=text.length
            val label=if(solved.alreadyCurrent==solved.written) "Already up to date" else "Verified"
            text.append("\n✓ ").append(label).append(" · ").append(solved.written.joinToString())
            text.setSpan(android.text.style.ForegroundColorSpan(categoryColor(TagReviewPolicy.Category.SOLVED)),
                start,text.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if(TagApplyPolicy.unsupportedFormat(row.track)) text.append("\n").append(row.track.filename)
        if(row.track.key in readOnly) text.append("\n").append(TagApplyPolicy.readOnlyReason(row.track))
        row.items.forEach { item ->
            val c = activeCategory(item) ?: TagReviewPolicy.Category.OPTIONAL
            text.append("\n")
            val start = text.length
            text.append(categorySymbol(c)).append(" ").append(item.key.field)
            text.setSpan(android.text.style.ForegroundColorSpan(categoryColor(c)), start, text.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.append(": ").append(before(item))
            val value = proposed(item)
            if (value != null) {
                text.append(" → ").append(displayProposal(item))
                if (item.key in aiDrafts) text.append(" · AI review")
                else if (item.key in manual) text.append(" · Manual")
                else if (c == TagReviewPolicy.Category.REVIEW) text.append(" · Review")
            } else text.append(" · ").append(aiLabel(item))
        }
        return text
    }

    private fun prepareSetTags() {
        val items = rows.asSequence().flatMap { it.items.asSequence() }.filter { it.key in selected && selectable(it) }.toList()
        if (items.isEmpty()) return
        val missing = items.count(::needsValue)
        if (missing > 0) {
            CompanionDialogBuilder(this).setTitle("Complete missing values")
                .setMessage(missing.toString() + " selected tags need a value. Enter one or deselect the tag. Other selections are kept.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Review missing") { _, _ ->
                    showResults(TagReviewPolicy.Category.SELECTED)
                    missingOnly = true
                    render()
                }.show()
            return
        }
        val tracks=rows.associateBy { it.track.key }
        val plans=items.groupBy { it.key.track }.map { (key,changes) ->
            TagLibraryActions.Plan(tracks.getValue(key).track,
                changes.associate { it.key.field to checkNotNull(proposed(it)) },
                changes.associate { item -> item.key.field to when {
                    item.key in aiDrafts -> "AI"
                    item.key in manual -> "Manual"
                    else -> item.category.label
                } })
        }
        libraryActions.review(plans)
    }

    private val libraryResponse=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null && !inbox && !busy && rows.isNotEmpty()) {
            val data=snapshot()
            val token=begin("Matching AI suggestions…")
            requestProgressPermission()
            val op=panel.begin("Import AI library",genreMode) { cancelWork() }
            task=worker.submit {
                val result=runCatching {
                    checkNotNull(contentResolver.openInputStream(uri)).use { input ->
                        TagLibraryAi.read(input,data,genreMode) { n ->
                            op.await()
                            if(n>0) op.progress("Matching suggestions",n,0)
                        }
                    }
                }
                post(token) {
                    panel.end(if(result.isSuccess) "AI check complete" else "Import failed")
                    task=null
                    restore(data)
                    result.fold({ review ->
                        report("$auditTitle · AI library · ${review.accepted} suggestions · ${review.skipped} skipped")
                        val title=if(review.accepted>0) "Review AI suggestions?" else "No new suggestions"
                        val dialog=CompanionDialogBuilder(this).setTitle(title)
                            .setMessage("${review.accepted} new tag suggestions · ${review.skipped} skipped. Existing selections, ignored tags and drafts are protected. New suggestions are unselected in AI solved.")
                            .setNegativeButton("Close",null)
                        if(review.accepted>0) dialog.setPositiveButton("Import") { _,_ ->
                            restore(review.snapshot)
                            checkpoint()
                        }
                        dialog.show()
                    },{
                        report("$auditTitle · AI library import rejected")
                        CompanionDialogBuilder(this).setTitle("No changes imported")
                            .setMessage("Choose a response JSON or ZIP from the same $auditTitle export. Check the schema, file sizes and duplicate track fields.")
                            .setPositiveButton("Close",null).show()
                    })
                }
            }
        }
    }

    private val aiScope get()=if(genreMode) "Needs review + No suggestion" else "Needs review"

    private fun ignoreKeeps(keys:Set<TagReviewPolicy.Key>) {
        val eligible=keys.filter { aiDrafts[it]?.keep==true && it !in ignored && it !in manual && it !in selected }
        if(eligible.isEmpty()) return
        ignored.addAll(eligible)
        showResults(if(aiDrafts.any { (key,draft) -> draft.solved && key !in ignored })
            TagReviewPolicy.Category.AI_SOLVED else TagReviewPolicy.Category.IGNORED)
        checkpoint()
        com.google.android.material.snackbar.Snackbar.make(results,
            "Moved to Ignored · "+eligible.size,6000).setAction("Undo") {
            if(!busy) {
                ignored.removeAll(eligible.toSet())
                showResults(TagReviewPolicy.Category.AI_SOLVED)
                checkpoint()
            }
        }.show()
    }

    private fun aiCheck() {
        if(busy || rows.isEmpty() || inbox) return
        val content=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(skin.dp(20),skin.dp(4),skin.dp(20),skin.dp(8))
        }
        val dialog=CompanionDialogBuilder(this).setTitle("AI check")
            .setView(ScrollView(this).apply { addView(content) }).setNegativeButton("Close",null).create()
        content.addView(skin.text("Entire library · ${rows.size} tracks",16f,LibraryToolUi.TEXT,true))
        content.addView(skin.text(if(genreMode) "Review genres only. Each JSON in the ZIP contains instructions and up to 100 tracks." else "Seven metadata fields including remixer, also for solved tracks. Use Genre Checker for genres. Each JSON in the ZIP contains instructions and up to 100 tracks."))
        content.addView(skin.buttonRow(
            skin.button("Export ZIP",true) { dialog.dismiss(); confirmLibraryExport() },
            skin.button("Import answers") { dialog.dismiss(); libraryResponse.launch(arrayOf("*/*")) }
        ))
        content.addView(skin.text("\n$aiScope",16f,LibraryToolUi.TEXT,true))
        content.addView(skin.text("Share all eligible findings in one JSON file, or select a subset first."))
        content.addView(skin.buttonRow(
            skin.button("Export JSON") { dialog.dismiss(); exportAiReview() },
            skin.button("Import JSON") { dialog.dismiss(); pickAiResponse() }
        ))
        content.addView(skin.text("You choose what to share. Import puts suggestions in AI solved for review. Only Set tags can write them."))
        val keeps=aiDrafts.filter { (k,d) -> d.keep && k !in ignored && k !in selected && k !in manual }.keys
        if(keeps.isNotEmpty()) {
            content.addView(skin.text("\nAI recommends no change",16f,LibraryToolUi.TEXT,true))
            content.addView(skin.text("Ignore these findings while the value and local suggestion stay the same. Restore them from Ignored."))
            content.addView(skin.button("Move to Ignored ("+keeps.size+")") {
                dialog.dismiss()
                ignoreKeeps(keeps)
            })
        }
        dialog.show()
    }

    private fun confirmLibraryExport() {
        val missing=if(genreMode) emptyList() else rows.filter { it.track.rawRemixer==null && it.track.key !in readOnly }
        val extra=if(missing.isEmpty()) "" else "Read ${missing.size} remaining remixer tags first. This may take a while. "
        CompanionDialogBuilder(this).setTitle("Export all ${rows.size} tracks?")
            .setMessage(extra+"Share filenames and current metadata from this scan, including ${readOnly.size} read-only tracks. No audio or folder paths are included. Import answers into this review before starting a new scan.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Export") { _,_ ->
                if(missing.isEmpty()) LibraryReviewExport.shareLibrary(this,rows,genreMode)
                else completeLibraryExport(missing)
            }.show()
    }

    private fun completeLibraryExport(missing:List<Row>) {
        val data=snapshot()
        val token=begin("Reading remixer tags…")
        requestProgressPermission()
        val op=panel.begin("Read remixer tags",false) { cancelWork() }
        task=worker.submit {
            val found=hashMapOf<String,String>()
            val result=runCatching {
                var done=0
                for(chunk in missing.asSequence().chunked(TagScanCheck.BATCH)) {
                    op.await()
                    val items=org.json.JSONArray()
                    for(row in chunk) items.put(org.json.JSONObject().put("song",row.track.key.toLong())
                        .put("identity",row.track.testWriteProof).put("remix",true))
                    val reply=org.json.JSONArray(TagAuditLiveLibrary.library(applicationContext,"library-inspect",
                        org.json.JSONObject().put("items",items)))
                    check(reply.length()==chunk.size)
                    chunk.forEachIndexed { i,row ->
                        val r=reply.getJSONObject(i)
                        check(r.getLong("song").toString()==row.track.key)
                        if(r.has("value")) found[row.track.key]=r.getString("value")
                    }
                    done+=chunk.size
                    op.progress("Reading remixer tags",done,missing.size)
                    val n=done
                    post(token) { status.text="Reading remixer tags · $n / ${missing.size}"; skin.progress(progress,n,missing.size) }
                }
            }
            val updated=data.rows.map { row ->
                found[row.track.key]?.let { row.copy(track=row.track.copy(rawRemixer=it)) } ?: row
            }
            post(token) {
                panel.end(if(result.isSuccess) "Remixer check finished" else "Remixer check interrupted")
                task=null
                restore(data.copy(rows=updated,base=updated))
                checkpoint()
                val left=missing.size-found.size
                if(left==0) LibraryReviewExport.shareLibrary(this,rows,genreMode)
                else CompanionDialogBuilder(this).setTitle("Incomplete remixer data")
                    .setMessage("$left remixer fields unavailable. Export all tracks with these fields marked unavailable, or retry later.")
                    .setNegativeButton("Close",null)
                    .setPositiveButton("Export") { _,_ -> LibraryReviewExport.shareLibrary(this,rows,genreMode) }.show()
            }
        }
    }

    private fun pickAiResponse() {
        aiImport.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
    }

    private fun aiCases(): List<TagAiReviewPolicy.Case> = rows.flatMap { row ->
        if(TagApplyPolicy.unsupportedFormat(row.track)) return@flatMap emptyList()
        row.items.filter { item ->
            requested(item) && item.key !in manual && item.key !in ignored && TagAiReviewPolicy.eligible(item, aiDrafts[item.key])
        }.map { TagAiReviewPolicy.Case(row.track, it) }
    }

    private fun exportAiReview() {
        val eligible = aiCases()
        val cases = TagAiReviewPolicy.exportCases(eligible, selected)
        val scope = if (cases.size == eligible.size) "All eligible findings" else "Selected findings"
        if (cases.isEmpty()) {
            CompanionDialogBuilder(this).setTitle("Choose review findings")
                .setMessage("No unresolved findings in $aiScope are available for AI export.")
                .setPositiveButton("OK", null).show()
            return
        }
        CompanionDialogBuilder(this).setTitle("Export ${cases.size} from $aiScope?")
            .setMessage("$scope from $aiScope only. Other categories and manual drafts are excluded. The JSON includes a prompt, filenames and relevant tags. Share only with a trusted service. Import its response here to review the results in AI solved.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Export") { _, _ ->
                LibraryReviewExport.shareAiReview(this,cases)
            }.show()
    }

    private fun importAiReview(uri: android.net.Uri) {
        val cases = aiCases()
        val token = begin("Reading AI review…")
        requestProgressPermission()
        val op=panel.begin("Import AI review",genreMode) { cancelWork() }
        task = worker.submit {
            try {
                val result = checkNotNull(contentResolver.openInputStream(uri)).use { input ->
                    TagAiReviewJson.read(input,cases) { stage,n,total ->
                        op.await()
                        op.progress(stage,n,total)
                    }
                }
                op.await()
                post(token) {
                    panel.end("Review loaded")
                    result.drafts.forEach { draft ->
                        aiDrafts[draft.key] = draft
                        draft.value?.let { manual[draft.key] = it }
                        selected.remove(draft.key)
                    }
                    val replacements = result.drafts.count { it.value != null }
                    val solved = result.drafts.count { it.solved }
                    val summary = "$solved AI solved ($replacements replacements, ${solved - replacements} keep). " +
                        "${result.drafts.size - solved} uncertain findings remain in ${if(genreMode) "No suggestion" else "Needs review"}. ${result.rejected} unmatched or invalid."
                    report("$auditTitle · AI review imported · " + summary)
                    status.text = summary
                    finishWork()
                    if(result.drafts.isNotEmpty()) showResults(when {
                        solved > 0 -> TagReviewPolicy.Category.AI_SOLVED
                        genreMode -> TagReviewPolicy.Category.MISSING
                        else -> TagReviewPolicy.Category.REVIEW
                    })
                    checkpoint()
                    val keeps=result.drafts.filter { it.keep }.mapTo(linkedSetOf()) { it.key }
                    val message=summary+" No tags were selected or written."
                    val prompt=CompanionDialogBuilder(this).setTitle("AI review imported")
                    if(keeps.isEmpty()) prompt.setMessage(message).setPositiveButton("OK",null)
                    else prompt.setMessage(message+"\n\nMove only the findings marked “keep” to Ignored? They stay ignored while the value and local suggestion match.")
                        .setNegativeButton("Leave in AI solved",null)
                        .setPositiveButton("Ignore ("+keeps.size+")") { _,_-> ignoreKeeps(keeps) }
                    prompt.show()
                }
            } catch (_: Exception) {
                post(token) {
                    panel.end("Import failed")
                    status.text = "Invalid AI response. No review changes imported."
                    report("$auditTitle · AI review import rejected")
                    finishWork()
                    CompanionDialogBuilder(this).setTitle("Import failed")
                        .setMessage("Use the response JSON specified in the export prompt. Duplicate cases, oversized individual answers or malformed JSON are rejected.")
                        .setPositiveButton("OK", null).show()
                }
            }
        }
    }

    private fun exportReview() {
        val snapshot = rows
        val selectedKeys = selected.toSet()
        val ignoredKeys = ignored.toSet()
        val drafts = manual.toMap()
        val notes = aiDrafts.toMap()
        val fields = if(genreMode) setOf("Genre") else chosenFields.toSet()
        val mode = genreMode
        val outcomes = lookupOutcomes.toMap()
        CompanionDialogBuilder(this).setTitle("Export complete review?")
            .setMessage("Includes local filenames, artist/title and all reviewed tag values, selections and reasons. Only share with people you trust.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Export") { _, _ ->
                LibraryReviewExport.share(this, "tag-review") { out ->
                    fun line(obj: org.json.JSONObject) { out.write(obj.toString()); out.write("\n") }
                    line(org.json.JSONObject().put("revision", BuildConfig.GIT_REVISION)
                        .put("tracks", snapshot.size).put("genreMode", mode)
                        .put("solvedFiles",snapshot.count { it.written.isNotEmpty() && !TagApplyPolicy.unsupportedFormat(it.track) })
                        .put("requested", org.json.JSONArray(fields.toList())))
                    for (row in snapshot) {
                        if (row.items.none { mode == (it.key.field == "Genre") } && row.track.key in outcomes) {
                            line(org.json.JSONObject().put("type",if (mode) "genre_checked_without_finding" else "metadata_checked_without_finding")
                                .put("id",row.track.key).put("artist",row.track.artist).put("title",row.track.title)
                                .put("genre",row.track.genre).put("lookup",outcomes[row.track.key]))
                        }
                        for (item in row.items) {
                            if (item.manualOnly && item.key !in drafts) continue
                            if (mode != (item.key.field == "Genre")) continue
                            val category = when {
                                TagApplyPolicy.unsupportedFormat(row.track) || item.key in ignoredKeys -> "IGNORED"
                                !mode && item.key.field !in fields -> "OPTIONAL"
                                item.key in notes -> notes.getValue(item.key).category.name
                                item.key in drafts -> "REVIEW"
                                else -> item.category.name
                            }
                            line(org.json.JSONObject().put("id", row.track.key)
                                .put("autoIgnoredFormat",TagApplyPolicy.unsupportedFormat(row.track))
                                .put("identity",row.track.testWriteProof)
                                .put("filename", row.track.filename).put("title", row.track.title)
                                .put("artist", row.track.artist).put("album", row.track.album)
                                .put("field", item.key.field).put("before", item.finding.before)
                                .put("proposed", item.finding.proposed ?: org.json.JSONObject.NULL)
                                .put("manual", drafts[item.key] ?: org.json.JSONObject.NULL)
                                .put("aiReviewNote", notes[item.key]?.note ?: org.json.JSONObject.NULL)
                                .put("remove", item.finding.remove && item.key !in drafts)
                                .put("reason", item.finding.reason).put("category", category)
                                .put("lookup", if(mode) "local" else outcomes[row.track.key] ?: if (row.canLookup) "not searched" else "blocked by artist/title uncertainty")
                                .put("lookupArtist", row.query?.artist ?: org.json.JSONObject.NULL)
                                .put("lookupTitle", row.query?.title ?: org.json.JSONObject.NULL)
                                .put("lookupEvidence", row.query?.evidence ?: org.json.JSONObject.NULL)
                                .put("selected", item.key in selectedKeys))
                        }
                    }
                }
            }.show()
    }

    private fun findTrack() {
        val dialog=android.app.Dialog(this,android.R.style.Theme_Material_NoActionBar)
        val root=skin.root("Find track") { dialog.dismiss() }
        (root.getChildAt(0) as MaterialToolbar).menu.clear()
        val box=skin.body(root).apply {
            setPadding(skin.dp(16),skin.dp(6),skin.dp(16),0)
        }
        val input=EditText(this).apply {
            hint="Title, artist, filename or folder"
            setSingleLine(true)
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setTextColor(LibraryToolUi.TEXT)
            setHintTextColor(LibraryToolUi.SECONDARY)
            background=skin.rounded(LibraryToolUi.SURFACE)
            setPadding(skin.dp(12),skin.dp(12),skin.dp(12),skin.dp(12))
            textSize=15f
        }
        box.addView(input,LinearLayout.LayoutParams(-1,-2))
        val hint=skin.text("Search ${rows.size} scanned tracks.",13f)
        box.addView(hint)
        val hits=ListView(this).apply { skin.list(this) }
        box.addView(hits,LinearLayout.LayoutParams(-1,0,1f))
        dialog.setContentView(root)
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val search=rows.map { it.track }
        val update=Runnable {
            val q=input.text.toString().trim()
            val matches=if(q.isEmpty()) emptyList() else {
                val direct=search.asSequence().filter {
                    it.title.contains(q,true) || it.artist.contains(q,true) || it.filename.contains(q,true)
                }.take(101).toList()
                if(direct.isNotEmpty()) direct else search.asSequence().filter {
                    it.folder.split('/').any { part -> part.startsWith(q,true) }
                }.take(101).toList()
            }
            hint.text=when {
                q.isEmpty() -> "Search ${rows.size} scanned tracks."
                matches.isEmpty() -> "No matches. Try another name."
                matches.size>100 -> "100+ matches"
                else -> "${matches.size} matches"
            }
            hits.adapter=skin.rows(matches.take(100)) { t ->
                val title=t.title.ifBlank { t.filename }
                val sub=listOf(t.artist,t.album).filter { it.isNotBlank() }.joinToString(" · ")
                android.text.SpannableStringBuilder(title).apply {
                    setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),0,length,33)
                    val start=length
                    append("\n").append(sub.ifBlank { t.folder.trimEnd('/').substringAfterLast('/') })
                    setSpan(android.text.style.ForegroundColorSpan(LibraryToolUi.SECONDARY),start,length,33)
                    setSpan(android.text.style.RelativeSizeSpan(0.9f),start,length,33)
                }
            }
            hits.setOnItemClickListener { _,_,i,_ -> dialog.dismiss(); allTags(matches[i]) }
        }
        input.addTextChangedListener(object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
            override fun afterTextChanged(s:android.text.Editable?) {
                hits.adapter=null
                input.removeCallbacks(update)
                input.postDelayed(update,180)
            }
        })
        dialog.setOnDismissListener { input.removeCallbacks(update) }
        dialog.show()
        input.requestFocus()
    }

    private fun editTags(track:TagAuditTrack,items:List<TagReviewPolicy.Item>) {
        if(detail==null) rememberPosition()
        removeDetail()
        toolbar.title=if(genreMode) "Edit genre" else "Edit metadata"
        val content=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        content.addView(skin.text(track.filename,16f,LibraryToolUi.TEXT,true))
        content.addView(skin.text(track.folder,12f))
        val issue=TagApplyPolicy.readOnlyReason(track)
        if(issue!=null) content.addView(skin.text(issue))
        val inputs=items.associateWith { item ->
            val name=item.key.field
            val original=item.finding.before
            val display=if(name=="Year" && original=="0") "" else original
            val label=skin.text(if(name=="Remixer") "Remix artist" else name,13f,LibraryToolUi.SECONDARY,true)
            content.addView(label)
            val field=EditText(this).apply {
                id=View.generateViewId()
                label.labelFor=id
                setSingleLine(true)
                if(name=="Year") inputType=android.text.InputType.TYPE_CLASS_NUMBER
                background=skin.rounded(LibraryToolUi.SURFACE,12)
                setTextColor(LibraryToolUi.TEXT)
                setHintTextColor(LibraryToolUi.SECONDARY)
                textSize=16f
                setPadding(skin.dp(14),skin.dp(12),skin.dp(14),skin.dp(12))
                minimumHeight=skin.dp(48)
                hint=if(name=="Remixer" && track.rawRemixer==null && issue==null) "Add if empty" else "Empty"
                isEnabled=issue==null
                setText(manual[item.key] ?: display)
            }
            content.addView(field,LinearLayout.LayoutParams(-1,-2))
            fun offer(title:String,value:String) {
                val caption=title+"  "+value.ifEmpty { "Remove tag" }
                content.addView(skin.text(caption,14f,LibraryToolUi.ACCENT).apply {
                    minimumHeight=skin.dp(48)
                    gravity=android.view.Gravity.CENTER_VERTICAL
                    setOnClickListener {
                        field.setText(value)
                        field.requestFocus()
                        field.setSelection(value.length)
                    }
                })
            }
            if(field.isEnabled && item.key in manual) offer("Original",display)
            if(field.isEnabled) item.finding.proposed?.takeIf { it!=original }?.let { offer("Proposed",it) }
            field to display
        }
        if(issue==null) content.addView(skin.button("Select edits",true) {
            val updates=mutableMapOf<TagReviewPolicy.Item,String?>()
            for((item,pair) in inputs) {
                val (field,original)=pair
                if(!field.isEnabled) continue
                val raw=field.text.toString().trim()
                if(raw==(manual[item.key] ?: original)) continue
                if(raw==original) { updates[item]=null; continue }
                val value=if(raw.isEmpty() && item.key.field in setOf("Genre","Remixer")) ""
                    else TagReviewPolicy.manualValue(item.key.field,raw)
                if(value==null) {
                    field.error=if(item.key.field=="Year") "Enter a valid year" else "Enter a valid value"
                    field.requestFocus()
                    return@button
                }
                updates[item]=value
            }
            for((item,value) in updates) {
                val k=item.key
                aiDrafts.remove(k)
                ignored.remove(k)
                if(value==null) { manual.remove(k); selected.remove(k) }
                else { retainManual(item); manual[k]=value; selected.add(k) }
            }
            if(updates.isEmpty()) closeDetails() else {
                showResults(TagReviewPolicy.Category.SELECTED)
                checkpoint()
            }
        })
        val scroll=ScrollView(this).apply { addView(content) }
        detail=scroll
        results.visibility=View.GONE
        setup.visibility=View.GONE
        body.addView(scroll,LinearLayout.LayoutParams(-1,-1))
    }

    private fun allTags(t:TagAuditTrack) {
        val chosen=rows.firstOrNull { it.track.key==t.key } ?: return
        fun open(track:TagAuditTrack) {
            val fields=TagApplyPolicy.checkerFields(genreMode)
            val all=fields.map { field ->
                val item=chosen.items.firstOrNull { it.key.field==field } ?: TagApplyPolicy.manualField(track,field)
                if(field=="Remixer" && track.rawRemixer!=null) item.copy(finding=item.finding.copy(before=track.rawRemixer))
                else item
            }
            editTags(track,all)
        }
        if(genreMode || t.testWriteProof==null) { open(t); return }
        val request=org.json.JSONObject().put("song",t.key.toLong()).put("identity",t.testWriteProof)
        val loading=CompanionDialogBuilder(this).setTitle("Reading tags…").setNegativeButton("Cancel",null).show()
        worker.execute {
            val read=runCatching { TagAuditLiveLibrary.library(applicationContext,"library-remixer",request) }
            val raw=read.getOrNull()
            runOnUiThread {
                if(!isDestroyed && !isFinishing && loading.isShowing) {
                    loading.dismiss()
                    if(raw==null) {
                        val error=read.exceptionOrNull()
                        android.util.Log.w("GoneSmart","TagAudit | remixer read failed · "+error?.javaClass?.simpleName)
                        val message=if(error?.message?.contains("different GoneSmart version")==true)
                            "Restart GMMP after updating GoneSmart. Reopen Edit metadata."
                        else "Could not read the remix artist. New entries will only fill an empty tag."
                        Toast.makeText(this,message,Toast.LENGTH_LONG).show()
                    }
                    val updated=t.copy(rawRemixer=raw)
                    if(raw!=t.rawRemixer || raw!=null) {
                        fun refresh(source:List<Row>)=source.map { row ->
                            if(row.track.key!=t.key) row else row.copy(track=updated,
                                manualFields=row.manualFields.map { item ->
                                    if(item.key.field=="Remixer") TagApplyPolicy.manualField(updated,"Remixer") else item
                                })
                        }
                        rows=refresh(rows)
                        genreBaseRows=refresh(genreBaseRows)
                    }
                    open(updated)
                }
            }
        }
    }

    private fun retainManual(item:TagReviewPolicy.Item) {
        if(item.manualOnly) rows=rows.map { row ->
            if(row.track.key!=item.key.track || row.items.any { it.key==item.key }) row
            else row.copy(manualFields=row.manualFields+item)
        }
    }

    private fun showDetails(row: ReviewRow) {
        closeIgnoreNotice()
        rememberPosition()
        removeDetail()
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(skin.text(row.track.artist.ifBlank { "Unknown artist" } + " — " +
            row.track.title.ifBlank { row.track.filename }, 18f, LibraryToolUi.TEXT, true))
        content.addView(skin.text(row.track.filename+"\n"+row.track.folder, 12f))
        content.addView(skin.button(if(genreMode) "Edit genre" else "Edit metadata") { allTags(row.track) })
        val issue=TagApplyPolicy.readOnlyReason(row.track)
        if(issue==null) {
            content.addView(skin.button("File history") {
                rows.firstOrNull { it.track.key==row.track.key }?.let { saved ->
                    libraryActions.fileHistory(saved) { allTags(row.track) }
                }
            })
        }
        content.addView(skin.text(issue ?: "Set tags verifies the current file before you confirm."))
        for (item in row.items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = skin.rounded(LibraryToolUi.SURFACE)
                setPadding(skin.dp(12), skin.dp(8), skin.dp(12), skin.dp(8))
            }
            card.addView(skin.text(item.key.field, 16f, LibraryToolUi.ACCENT, true))
            val current=if(item.key.field=="Remixer" && row.track.rawRemixer!=null)
                row.track.rawRemixer.ifBlank { "(empty)" } else before(item)
            card.addView(skin.text("Current: " + current, 14f, LibraryToolUi.TEXT))
            card.addView(skin.text("Proposed: " + displayProposal(item), 14f, LibraryToolUi.TEXT, true))
            card.addView(skin.text(item.finding.reason, 13f))
            aiDrafts[item.key]?.let { card.addView(skin.text(it.note, 13f)) }
            when {
                item.key in ignored -> card.addView(skin.button("Restore finding") {
                    ignored.remove(item.key); refreshDetails(row)
                })
                else -> {
                    if (!requested(item)) card.addView(skin.text("Not requested originally; select explicitly to include this tag."))
                    val actions=linkedMapOf<String,()->Unit>()
                    if(issue==null) actions["Edit value"]={ editValue(row,item) }
                    actions["Ignore finding"]={
                        TagReviewPolicy.ignoreCard(listOf(item),selected,ignored)
                        refreshDetails(row)
                    }
                    if(issue==null && item.key.field in setOf("Genre","Remixer") && item.finding.before.isNotBlank())
                        actions["Remove tag"]={
                            retainManual(item); manual[item.key]=""; aiDrafts.remove(item.key); selected.add(item.key); refreshDetails(row)
                        }
                    if(item.key in manual || item.key in aiDrafts) actions["Discard draft"]={
                        manual.remove(item.key); aiDrafts.remove(item.key); selected.remove(item.key); refreshDetails(row)
                    }
                    val edit=skin.button(if(actions.size==1) actions.keys.first() else "Edit") {
                        if(actions.size==1) actions.values.first().invoke()
                        else CompanionDialogBuilder(this).setTitle(item.key.field)
                            .setItems(actions.keys.toTypedArray()) { _,i -> actions.values.elementAt(i).invoke() }.show()
                    }
                    if(selectable(item)) card.addView(skin.buttonRow(
                        skin.button(if(item.key in selected) "Deselect" else "Select") {
                            if(!selected.add(item.key)) selected.remove(item.key)
                            refreshDetails(row)
                        },edit))
                    else if(actions.isNotEmpty()) card.addView(edit)
                }
            }
            content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = skin.dp(8) })
        }
        val view = ScrollView(this).apply { addView(content); isFillViewport = false }
        detail = view
        results.visibility = View.GONE
        setup.visibility = View.GONE
        body.addView(view, LinearLayout.LayoutParams(-1, -1))
        toolbar.title = "Track review"
    }
    private fun refreshDetails(row: ReviewRow) {
        if(inbox) checkpoint()
        val y=detail?.scrollY ?: 0
        showDetails(row)
        detail?.let { it.post { it.scrollTo(0,y) } }
    }
    private fun removeDetail() {
        detail?.let { body.removeView(it) }
        detail = null
    }
    private fun closeDetails() { showResults(); list.setSelectionFromTop(lastPosition,lastOffset) }
    private fun editValue(row: ReviewRow, item: TagReviewPolicy.Item) {
        val field = EditText(this).apply {
            setSingleLine(true)
            setText(proposed(item) ?: item.finding.before)
            setSelection(text.length)
            inputType = if (item.key.field == "Year") android.text.InputType.TYPE_CLASS_NUMBER
                else android.text.InputType.TYPE_CLASS_TEXT
        }
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            setPadding(skin.dp(20), skin.dp(8), skin.dp(20), skin.dp(8))
            addView(field, ViewGroup.LayoutParams(-1, -2))
        }
        val dialog = CompanionDialogBuilder(this).setTitle("Enter " + item.key.field)
            .setMessage("Save a manual draft for this tag. Nothing is written.")
            .setView(holder).setNegativeButton("Cancel", null).setPositiveButton("Save draft", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = TagReviewPolicy.manualValue(item.key.field, field.text.toString())
                if (value == null || value == item.finding.before) {
                    field.error = "Enter a valid, different value"
                } else {
                    retainManual(item);manual[item.key] = value; aiDrafts.remove(item.key); selected.add(item.key); dialog.dismiss(); refreshDetails(row)
                }
            }
        }
        dialog.show()
    }

    private fun begin(message: String): Int {
        generation++
        showSetup()
        status.text = message
        setBusy(true)
        return generation
    }
    private fun post(token: Int, action: () -> Unit) = runOnUiThread {
        if (token == generation && !isDestroyed && !isFinishing) action()
    }
    private fun cancelWork() {
        panel.end("Cancelled")
        generation++; task?.cancel(true); task = null
        status.text = "Cancelled. No files changed."
        report("$auditTitle · Cancelled")
        setBusy(false)
    }
    private fun finishWork() {
        task = null
        setBusy(false)
        if (rows.isNotEmpty()) {
            val totals = counts()
            Log.i("GoneSmart", "TagAudit | review counts=" + totals)
            if ((totals[category] ?: 0) == 0) {
                category = listOf(TagReviewPolicy.Category.SAFE, TagReviewPolicy.Category.REVIEW,
                    TagReviewPolicy.Category.REMOVABLE, TagReviewPolicy.Category.MISSING, TagReviewPolicy.Category.OPTIONAL,
                    TagReviewPolicy.Category.CLEAN)
                    .firstOrNull { (totals[it] ?: 0) > 0 } ?: category
            }
            showResults()
        }
    }
    private fun setBusy(value: Boolean) {
        busy = value
        refreshImports()
        toolbar.menu.setGroupEnabled(0,!busy)
        if(busy) setup.scrollTo(0,0)
        updateFields()
        genreScan.isEnabled = !busy
        aiButton.isEnabled = !busy
        fieldButton.isEnabled = !busy
        openResults.visibility = if (rows.isNotEmpty()) View.VISIBLE else View.GONE
        openResults.isEnabled = !busy
        for(button in listOf(fieldButton,genreScan,aiButton,openResults)) {
            button.alpha=if(busy) 0.42f else 1f
        }
        cancel.text="Cancel"
        cancel.isEnabled=true
        cancel.visibility = if (busy && !writeBusy) View.VISIBLE else View.GONE
        if (busy) skin.progress(progress, 0, 0) else progress.visibility = View.GONE
        updateAiButton()
    }
    private fun report(message: String) {
        Log.i("GoneSmart", "TagAudit | revision=" + BuildConfig.GIT_REVISION + " | " + message)
        GoneSmartEventStore.record(applicationContext, GoneSmartRuntimeContract.MODE_NONE, message,
            appendEvent = true, eventOnly = true, category = GoneSmartRuntimeContract.CATEGORY_SYSTEM)
    }
    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        if(::panel.isInitialized) panel.close()
        generation++; task?.cancel(true); if(writeBusy) worker.shutdown() else worker.shutdownNow()
        super.onDestroy()
    }
}
