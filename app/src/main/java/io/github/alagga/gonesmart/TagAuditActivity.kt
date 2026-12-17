package io.github.alagga.gonesmart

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
        val ALL_FIELDS = (METADATA + "Genre").toSet()
    }
    private data class Row(val track: TagAuditTrack, val findings: List<TagAuditFinding>, val query: TagAuditLookupPolicy.Query?,
                           val manualFields: List<TagReviewPolicy.Item> = emptyList()) {
        val canLookup get() = query != null
        private val audited = TagReviewPolicy.items(track, findings, ALL_FIELDS)
        val items = if(manualFields.isEmpty()) audited else audited + manualFields.filter { extra ->
            audited.none { it.key == extra.key }
        }
    }
    private data class ReviewRow(val track: TagAuditTrack, val items: List<TagReviewPolicy.Item>)
    private val worker = Executors.newSingleThreadExecutor()
    private var task: Future<*>? = null
    private var generation = 0
    private var busy = false
    private var writeBusy = false
    private lateinit var libraryActions:TagLibraryActions
    private var testMode = false
    private var rows = emptyList<Row>()
    private var visible = emptyList<ReviewRow>()
    private val selected = mutableSetOf<TagReviewPolicy.Key>()
    private val ignored = mutableSetOf<TagReviewPolicy.Key>()
    private val manual = mutableMapOf<TagReviewPolicy.Key, String>()
    private val aiDrafts = mutableMapOf<TagReviewPolicy.Key, TagAiReviewPolicy.Draft>()
    private var genreBaseRows = emptyList<Row>()
    private val genreStore by lazy { GenreAuditStore.get(applicationContext,metadata = !genreMode) }
    private val auditTitle get() = if (genreMode) "Genre Checker" else "ID3 Tag Checker"
    private val onlineTitle get() = if (genreMode) "Online genre check" else "Online metadata check"
    private val providerName get() = if (genreMode) "Last.fm" else "MusicBrainz"
    private val lookupOutcomes = mutableMapOf<String, String>()
    private var category = TagReviewPolicy.Category.SAFE
    private var genreMode = false
    private var genreLookupSummary = ""
    private var chosenFields = METADATA.filterNot { it == "Composer" }.toSet()
    private val skin by lazy { LibraryToolUi(this) }
    private lateinit var screen: LinearLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var body: LinearLayout
    private lateinit var setup: ScrollView
    private lateinit var results: LinearLayout
    private var detail: ScrollView? = null
    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var summary: TextView
    private lateinit var selection: TextView
    private lateinit var empty: TextView
    private lateinit var scan: MaterialButton
    private lateinit var genreScan: MaterialButton
    private lateinit var onlineControl: MaterialButton
    private lateinit var fieldButton: MaterialButton
    private lateinit var openResults: MaterialButton
    private lateinit var aiActions: View
    private lateinit var categoryButton: MaterialButton
    private lateinit var selectVisible: MaterialButton
    private lateinit var reviewSelected: MaterialButton
    private lateinit var setTags: MaterialButton
    private var missingOnly = false
    private lateinit var genres: MaterialButton
    private lateinit var cancel: MaterialButton
    private lateinit var progress: LinearProgressIndicator
    private lateinit var onlineSetupStatus: TextView
    private lateinit var onlineResultsStatus: TextView
    private lateinit var onlineSetupProgress: LinearProgressIndicator
    private lateinit var onlineResultsProgress: LinearProgressIndicator
    private val onlineHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val onlinePoll = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (!busy) updateOnlineStatus()
            onlineHandler.postDelayed(this,2000)
        }
    }
    private val notificationPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) OnlineAuditNotification.update(applicationContext,!genreMode)
    }

    private val aiImport = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null && !busy && !testMode && rows.isNotEmpty()) importAiReview(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        genreMode = intent.getBooleanExtra("genres_only",false)
        screen = skin.root(auditTitle) { navigateBack() }
        toolbar = screen.getChildAt(0) as MaterialToolbar
        body = skin.body(screen)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        controls.addView(skin.text("Check your music library", 22f, LibraryToolUi.TEXT, true))
        controls.addView(skin.text("Choose the tags you care about. Review safe changes first, then decide what to do with uncertain or missing values."))
        fieldButton = skin.button("Tag fields") { chooseFields() }
        controls.addView(fieldButton)
        fieldButton.visibility = if (genreMode) View.GONE else View.VISIBLE
        scan = skin.button("Check metadata", primary = true) { confirmScan(false) }
        genreScan = skin.button("Check genres") { confirmScan(true) }
        controls.addView(scan)
        controls.addView(genreScan)
        scan.visibility = if (genreMode) View.GONE else View.VISIBLE
        genreScan.visibility = if (genreMode) View.VISIBLE else View.GONE
        onlineControl = skin.button(onlineTitle) { lookupGenres() }
        controls.addView(onlineControl)
        onlineSetupStatus = skin.text(size=13f)
        controls.addView(onlineSetupStatus)
        onlineSetupProgress = skin.progress()
        controls.addView(onlineSetupProgress)
        status = skin.text("Ready to scan", 14f, LibraryToolUi.TEXT, true)
        controls.addView(status)
        progress = skin.progress()
        controls.addView(progress)
        cancel = skin.button("Cancel") { cancelWork() }
        controls.addView(cancel)
        openResults = skin.button(if (genreMode) "Open genre results" else "Open metadata results", primary = true) { showResults() }
        controls.addView(openResults)
        libraryActions=TagLibraryActions(this,worker,{ busy },{ label ->
            writeBusy=true
            begin(label)
            cancel.visibility=View.GONE
        },{ label,done,total ->
            status.text="$label · $done / $total"
            skin.progress(progress,done,total)
        },{ label,changed ->
            writeBusy=false
            if(changed.isNotEmpty()) {
                rows=rows.filterNot { it.track.key in changed }
                genreBaseRows=genreBaseRows.filterNot { it.track.key in changed }
                selected.removeAll { it.track in changed }
                manual.keys.removeAll { it.track in changed }
                ignored.removeAll { it.track in changed }
                aiDrafts.keys.removeAll { it.track in changed }
            }
            if("completed" in label) report("Tag library · $label")
            status.text=if("completed" in label) label else "Ready"
            setBusy(false)
            if(rows.isNotEmpty()) showResults()
        })
        toolbar.menu.add("Edit a track").setOnMenuItemClickListener {
            if(busy || testMode || rows.isEmpty()) Toast.makeText(this,"Complete a regular scan first.",Toast.LENGTH_SHORT).show()
            else findTrack()
            true
        }
        toolbar.menu.add("Undo history").setOnMenuItemClickListener { libraryActions.history(); true }
        toolbar.menu.add("Tag history backups").setOnMenuItemClickListener { libraryActions.archive(); true }
        toolbar.menu.add("Export review report").setOnMenuItemClickListener {
            if (rows.isEmpty() || busy) Toast.makeText(this, "Complete a scan first.", Toast.LENGTH_SHORT).show()
            else exportReview()
            true
        }
        toolbar.menu.add("Export Needs review for AI").setOnMenuItemClickListener {
            if (rows.isEmpty() || busy || testMode) Toast.makeText(this, "Complete a normal library scan first.", Toast.LENGTH_SHORT).show()
            else exportAiReview()
            true
        }
        toolbar.menu.add("Import AI for Needs review").setOnMenuItemClickListener {
            if (rows.isEmpty() || busy || testMode) Toast.makeText(this, "Complete a normal library scan first.", Toast.LENGTH_SHORT).show()
            else pickAiResponse()
            true
        }
        if (BuildConfig.DEBUG && !genreMode) {
            toolbar.menu.add("Edit test copies").setOnMenuItemClickListener { confirmScan(false,true); true }
            toolbar.menu.add("Test undo history").setOnMenuItemClickListener { runWriteCommand("test-history"); true }
            toolbar.menu.add("Test write and undo").setOnMenuItemClickListener { showWriteTest(false); true }
            toolbar.menu.add("Recover test copies").setOnMenuItemClickListener { showWriteTest(true); true }
        }
        controls.addView(skin.text(if (genreMode) "Check local genres first. Then compare with Last.fm in the background."
            else "Check local metadata first. Then compare with MusicBrainz in the background. Only exact recording identities are used."))
        controls.addView(skin.text("Scanning never changes your files. Select tags and use Set tags to check the actual MP3 values before confirming. Undo history is in the menu."))
        setup = ScrollView(this).apply { isFillViewport = false; addView(controls) }
        body.addView(setup, LinearLayout.LayoutParams(-1, -1))

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        summary = skin.text(size = 13f)
        results.addView(summary)
        categoryButton = CompanionActionButtons.selector(this, "Safe changes") { chooseCategory() }
        results.addView(categoryButton)
        aiActions = skin.buttonRow(
            skin.button("Export for AI") { if (!busy) exportAiReview() },
            skin.button("Import AI") { if (!busy) pickAiResponse() }
        )
        results.addView(aiActions)
        selectVisible = skin.button("Select all shown") {
            visible.flatMap { it.items }.filter(::selectable).forEach { selected.add(it.key) }
            render()
        }
        results.addView(skin.buttonRow(selectVisible, skin.button("Clear shown") {
            visible.flatMap { it.items }.forEach { selected.remove(it.key) }
            render()
        }))
        reviewSelected = skin.button("Review selected (0)") { showResults(TagReviewPolicy.Category.SELECTED) }
        setTags = skin.button("Set tags", primary = true) { prepareSetTags() }
        results.addView(skin.buttonRow(reviewSelected, setTags))
        genres = skin.button(onlineTitle) { lookupGenres() }
        results.addView(genres)
        onlineResultsStatus = skin.text(size=13f)
        results.addView(onlineResultsStatus)
        onlineResultsProgress = skin.progress()
        results.addView(onlineResultsProgress)
        selection = skin.text(size = 12f)
        results.addView(selection)
        empty = skin.text("No findings in this category.")
        results.addView(empty)
        list = ListView(this).apply {
            skin.list(this)
            choiceMode = ListView.CHOICE_MODE_NONE
            setOnItemClickListener { _, _, position, _ -> visible.getOrNull(position)?.let(::showDetails) }
        }
        results.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(results, LinearLayout.LayoutParams(-1, -1))
        results.visibility = View.GONE
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = navigateBack()
        })
        setContentView(screen)
        setBusy(false)
        updateFields()
        updateOnlineStatus()
        if (intent.getBooleanExtra("open_online_status",false)) {
            intent.removeExtra("open_online_status")
            onlineHandler.post { if (!isFinishing && !isDestroyed) lookupGenres() }
        }
    }

    override fun onResume() {
        super.onResume()
        onlineHandler.removeCallbacks(onlinePoll)
        onlineHandler.post(onlinePoll)
        // Refresh after returning from Android notification settings as well.
        if (!busy) OnlineAuditNotification.update(applicationContext,!genreMode,activeOnly=true)
    }
    override fun onPause() {
        onlineHandler.removeCallbacks(onlinePoll)
        super.onPause()
    }
    private fun updateOnlineStatus() {
        val state = runCatching { genreStore.state() }.getOrNull()
        val active = !testMode && !busy && OnlineAuditStatusPolicy.showInline(state?.status)
        val message = if (active) state?.let { providerName+" · "+it.summary() }.orEmpty() else ""
        onlineSetupStatus.text = message
        onlineResultsStatus.text = message
        for (view in listOf(onlineSetupStatus,onlineResultsStatus))
            view.visibility = if (active) View.VISIBLE else View.GONE
        for (bar in listOf(onlineSetupProgress,onlineResultsProgress)) {
            if (active && state != null && OnlineAuditStatusPolicy.showBar(state.status,state.total)) skin.progress(bar,state.done,state.total)
            else bar.visibility = View.GONE
        }
        onlineControl.visibility = if (!testMode && !busy && (genreBaseRows.isNotEmpty() || state!=null)) View.VISIBLE else View.GONE
        onlineControl.text = if (state != null && state.status != "RUNNING") "Saved online check" else onlineTitle
    }
    private fun requestProgressPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else OnlineAuditNotification.update(applicationContext,!genreMode)
    }

    private fun navigateBack() {
        if(writeBusy) { Toast.makeText(this,"Wait for the current operation to finish.",Toast.LENGTH_SHORT).show(); return }
        when {
            detail != null -> closeDetails()
            results.visibility == View.VISIBLE -> showSetup()
            busy -> AlertDialog.Builder(this).setTitle("Cancel scan?")
                .setMessage("Leaving cancels the current check.")
                .setNegativeButton("Keep checking", null)
                .setPositiveButton("Leave") { _, _ -> cancelWork(); finish() }.show()
            selected.isNotEmpty() || manual.isNotEmpty() || ignored.isNotEmpty() || aiDrafts.isNotEmpty() ->
                AlertDialog.Builder(this).setTitle("Leave review?")
                    .setMessage("This session's selected changes, manual drafts and ignored findings will be discarded. Previously written changes remain in history.")
                    .setNegativeButton("Stay", null).setPositiveButton("Leave") { _, _ -> finish() }.show()
            else -> finish()
        }
    }

    private fun showSetup() {
        removeDetail()
        results.visibility = View.GONE
        setup.visibility = View.VISIBLE
        toolbar.title = auditTitle
    }
    private fun showResults(next: TagReviewPolicy.Category = category) {
        removeDetail()
        category = next
        missingOnly = false
        setup.visibility = View.GONE
        results.visibility = View.VISIBLE
        toolbar.title = if(testMode) "Test copy review" else if (genreMode) "Genre review" else "Metadata review"
        render()
    }

    private fun updateFields() {
        fieldButton.text = "Tag fields (" + chosenFields.size + " of " + METADATA.size + ")"
        scan.isEnabled = !busy && chosenFields.isNotEmpty()
    }
    private fun chooseFields() {
        val choices = METADATA.map { it in chosenFields }.toBooleanArray()
        AlertDialog.Builder(this).setTitle("Tags to check")
            .setMultiChoiceItems(METADATA.toTypedArray(), choices) { _, i, checked -> choices[i] = checked }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                chosenFields = METADATA.filterIndexed { i, _ -> choices[i] }.toSet()
                updateFields()
                if (rows.isNotEmpty()) status.text = "Tag selection updated. Open results to review."
            }.show()
    }

    private fun confirmScan(genresOnly: Boolean, tests:Boolean = false) {
        if (busy) return
        if (selected.isNotEmpty() || manual.isNotEmpty() || ignored.isNotEmpty() || aiDrafts.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("Start a new check?")
                .setMessage("The current review selections and drafts will be discarded. Previously written changes remain in history.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start check") { _, _ -> startScan(genresOnly,tests) }.show()
        } else startScan(genresOnly,tests)
    }
    private fun startScan(genresOnly: Boolean, tests:Boolean = false) {
        testMode=tests && BuildConfig.DEBUG && !genresOnly
        genreMode = genresOnly
        genreLookupSummary = ""
        rows = emptyList()
        genreBaseRows = emptyList()
        selected.clear(); manual.clear(); ignored.clear(); aiDrafts.clear(); lookupOutcomes.clear()
        category = if(testMode) TagReviewPolicy.Category.TEST else if (genresOnly) TagReviewPolicy.Category.MISSING else TagReviewPolicy.Category.SAFE
        val token = begin("Reading current GMMP library…")
        task = worker.submit {
            try {
                val tracks = TagAuditLiveLibrary.request(applicationContext,testOnly=tests) { label, done, total ->
                    post(token) { status.text = label; skin.progress(progress, done, total) }
                }
                val evidence = TagAuditArtistEvidence(tracks)
                val recordings = TagAuditRecordingEvidence(tracks)
                val inspected = tracks.mapIndexed { index, track ->
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val local = TagAuditImportPolicy.inspect(track, evidence)
                    val audited = recordings.enrich(track, TagAuditPolicy.inspect(track, evidence, local))
                    val findings = if(!tests) audited else audited + TagApplyPolicy.fields.filter { field -> audited.none { it.field==field } }
                        .map { field ->
                            val current=if(field=="Remixer") track.rawRemixer.orEmpty() else
                                TagApplyPolicy.baseline(track)[TagApplyPolicy.indexedFields.indexOf(field)]
                            TagAuditFinding(field,current,null,"Enter a test value or keep the current tag.",TagAuditConfidence.REVIEW)
                        }
                    if (index % 250 == 0 || index == tracks.lastIndex) post(token) {
                        status.text = "Checking tags · " + (index + 1) + " / " + tracks.size
                        skin.progress(progress, index + 1, tracks.size)
                    }
                    Row(track, findings, TagAuditLookupPolicy.query(track, local, evidence))
                }
                // Keep the first view a pure local audit; online evidence is
                // applied only on an explicit refresh/start after that scan.
                post(token) {
                    genreBaseRows = inspected
                    rows = inspected
                    status.text = "Checked " + rows.size + " tracks."
                    report("Tag audit live scan: " + rows.size + " tracks; genreMode=" + genresOnly)
                    finishWork()
                }
            } catch (error: Exception) {
                post(token) { status.text = error.message ?: "GMMP library read failed."; report(status.text.toString()); finishWork() }
            }
        }
    }

    private fun inScope(item: TagReviewPolicy.Item) =
        if(testMode) true else if (genreMode) item.key.field == "Genre" else item.key.field != "Genre"
    private fun requested(item: TagReviewPolicy.Item) =
        inScope(item) && (testMode || genreMode || item.key.field in chosenFields)
    private fun activeCategory(item: TagReviewPolicy.Item): TagReviewPolicy.Category? {
        if (!inScope(item) || (item.manualOnly && item.key !in manual)) return null
        if (item.key in ignored) return TagReviewPolicy.Category.IGNORED
        if (!requested(item)) return TagReviewPolicy.Category.OPTIONAL
        aiDrafts[item.key]?.let { return it.category }
        if (item.key in manual) return TagReviewPolicy.Category.REVIEW
        return item.category
    }
    private fun proposed(item: TagReviewPolicy.Item): String? =
        manual[item.key] ?: item.finding.proposed.takeUnless { item.key in aiDrafts }
    private fun selectable(item: TagReviewPolicy.Item): Boolean =
        inScope(item) && (!item.manualOnly || item.key in manual) && item.key !in ignored && (item.key !in aiDrafts || item.key in manual) &&
            (proposed(item).isNullOrBlank() || proposed(item) != item.finding.before)

    private fun isRemoval(item: TagReviewPolicy.Item) =
        proposed(item)=="" && ((item.finding.remove && item.key !in manual) ||
            (item.key in manual && (item.key.field in setOf("Genre","Remixer") || testMode && item.key.field=="Album")))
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
        else if(category==TagReviewPolicy.Category.TEST) testMode && item.key !in ignored
        else activeCategory(item) == category

    private fun counts(): Map<TagReviewPolicy.Category, Int> {
        val counts = mutableMapOf<TagReviewPolicy.Category, Int>()
        for (row in rows) for (item in row.items) {
            val c = activeCategory(item) ?: continue
            counts[c] = (counts[c] ?: 0) + 1
        }
        counts[TagReviewPolicy.Category.SELECTED] = selected.size
        if(testMode) counts[TagReviewPolicy.Category.TEST]=rows.sumOf { row -> row.items.count { it.key !in ignored } }
        return counts
    }
    private fun categoryColor(c: TagReviewPolicy.Category): Int = when (c) {
        TagReviewPolicy.Category.SAFE -> 0xFF4CC96A.toInt()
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
    }
    private fun styledCategory(c: TagReviewPolicy.Category, suffix: String = ""): CharSequence =
        skin.reviewLabel(categorySymbol(c), c.label, categoryColor(c), suffix)

    private fun chooseCategory() {
        val categories = TagReviewPolicy.Category.values().filter {
            if (testMode) it != TagReviewPolicy.Category.AI_SOLVED else it != TagReviewPolicy.Category.TEST
        }
        val totals = counts()
        AlertDialog.Builder(this).setTitle("Filter tags")
            .setSingleChoiceItems(categories.map { styledCategory(it, " (" + (totals[it] ?: 0) + ")") }.toTypedArray(),
                categories.indexOf(category)) { dialog, index ->
                dialog.dismiss()
                showResults(categories[index])
            }.setNegativeButton("Cancel", null).show()
    }
    private fun render() {
        if (!::list.isInitialized) return
        val totals = counts()
        val safe = totals[TagReviewPolicy.Category.SAFE] ?: 0
        val review = totals[TagReviewPolicy.Category.REVIEW] ?: 0
        val missing = totals[TagReviewPolicy.Category.MISSING] ?: 0
        summary.text = if(testMode) rows.size.toString()+" disposable test copies. Tap a track to edit its tags."
        else rows.size.toString() + " tracks checked · " + safe + " safe · " +
            review + " review · " + (totals[TagReviewPolicy.Category.REMOVABLE] ?: 0) + " removable · " + missing + " no suggestion"
        val solved = totals[TagReviewPolicy.Category.AI_SOLVED] ?: 0
        if (solved > 0) summary.append(" · $solved AI solved")
        aiActions.visibility = if (!testMode && category == TagReviewPolicy.Category.REVIEW) View.VISIBLE else View.GONE
        categoryButton.text = styledCategory(category, " (" + (totals[category] ?: 0) + ")  ▾")
        visible = rows.mapNotNull { row ->
            val items = row.items.filter(::shown)
            if (items.isEmpty()) null else ReviewRow(row.track, items)
        }
        val hasSelection = category != TagReviewPolicy.Category.IGNORED
        list.adapter = skin.rows(visible,
            selected = if (hasSelection) { row: ReviewRow ->
                val eligible = row.items.filter(::selectable)
                eligible.isNotEmpty() && eligible.all { it.key in selected }
            } else null,
            onSelection = if (hasSelection) { row: ReviewRow, checked: Boolean ->
                row.items.filter(::selectable).forEach { if (checked) selected.add(it.key) else selected.remove(it.key) }
                if (category == TagReviewPolicy.Category.SELECTED) render() else updateSelection()
            } else null
        ) { row -> compactReview(row) }
        empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when (category) {
            TagReviewPolicy.Category.REMOVABLE -> "No clearly promotional " + (if (genreMode) "genre" else "album") + " values to remove."
            TagReviewPolicy.Category.AI_SOLVED -> "Import an AI response in Needs review to see resolved findings here."
            TagReviewPolicy.Category.MISSING -> "No requested tags without a suggestion."
            TagReviewPolicy.Category.SELECTED -> "No selected changes. Choose safe changes or review a tag manually."
            TagReviewPolicy.Category.OPTIONAL -> "No findings outside the requested fields."
            else -> "No findings in this category."
        }
        selectVisible.isEnabled = hasSelection && visible.any { row -> row.items.any(::selectable) }
        genres.visibility = if (!testMode && genreBaseRows.isNotEmpty()) View.VISIBLE else View.GONE
        updateSelection()
    }
    private fun updateSelection() {
        genres.isEnabled = !busy
        selection.text = visible.size.toString() + " tracks · " + selected.size +
            (if(testMode) " tags selected · test copies only" else " tags selected · review before writing")
        reviewSelected.text = "Review selected (" + selected.size + ")"
        reviewSelected.isEnabled = selected.isNotEmpty()
        setTags.isEnabled = selected.isNotEmpty()
        if (category == TagReviewPolicy.Category.SELECTED) categoryButton.text =
            styledCategory(category, " (" + selected.size + ")  ▾")
    }
    private fun before(item: TagReviewPolicy.Item) =
        if (item.key.field == "Remixer" && !testMode && item.finding.before.isBlank()) "(raw tag not read)"
        else item.finding.before.ifBlank { "(empty / unknown)" }
    private fun compactReview(row: ReviewRow): CharSequence {
        val text = android.text.SpannableStringBuilder()
        text.append(row.track.artist.ifBlank { "Unknown artist" }).append(" — ")
            .append(row.track.title.ifBlank { row.track.filename })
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
            } else text.append(" · No suggestion")
            if (value == null && item.key in aiDrafts) text.append(" · ").append(aiLabel(item))
        }
        return text
    }

    private fun showWriteTest(recover: Boolean) {
        if(busy) return
        AlertDialog.Builder(this).setTitle(if(recover) "Recover unfinished test copies" else "Test write and undo")
            .setMessage(if(recover) "Restore interrupted test operations only. Successfully applied changes can be undone through Test undo history."
                else "Use one or two disposable MP3s from Tests in your GMMP library. To check playback, play one copy and queue the other next. Close the tag editor and let playback continue without skipping. The test writes eight tags, checks the queue and restores the original files and indexed tags.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton(if(recover) "Recover" else "Run test") { _,_->runWriteCommand(if(recover) "recover-test" else "roundtrip-test") }.show()
    }

    private fun runWriteCommand(command:String, edits:List<TagApplyPolicy.Edit> = emptyList()) {
        if(busy) return
        writeBusy=true
        showSetup()
        setBusy(true)
        cancel.visibility=View.GONE
        status.text=if(command=="test-history") "Reading undo history…" else "Working on test copies…"
        worker.execute {
            val result=runCatching {
                TagAuditLiveLibrary.requestWrite(applicationContext,command,edits, summary = { summary ->
                    if(command!="test-history") runCatching { report("ID3 test · $command · $summary") }
                }) { label,done,total ->
                    runOnUiThread { if(!isFinishing && !isDestroyed && writeBusy) {
                        status.text=label
                        skin.progress(progress,done,total)
                    } }
                }
            }.getOrElse { it.message ?: "Test failed. Check log and Undo history." }
            runOnUiThread {
                if(!isFinishing && !isDestroyed) {
                    writeBusy=false
                    if(command!="test-history" && testMode) {
                        // Never let a stale scan re-authorize a committed or reverted file.
                        rows=emptyList();genreBaseRows=emptyList()
                        selected.clear();manual.clear();ignored.clear();aiDrafts.clear()
                    }
                    setBusy(false)
                    status.text=result
                    val dialog=AlertDialog.Builder(this).setTitle(if(command=="test-history") "Test undo history" else "Test result")
                        .setMessage(result).setNegativeButton("Close",null)
                    if(command=="test-history") dialog.setPositiveButton("Undo test batch") { _,_->
                        AlertDialog.Builder(this).setTitle("Undo applied test changes?")
                            .setMessage("Restore the original files and indexed tags. External changes are never overwritten.")
                            .setNegativeButton("Cancel",null)
                            .setPositiveButton("Undo") { _,_->runWriteCommand("undo-test") }.show()
                    }
                    dialog.show()
                }
            }
        }
    }

    private fun prepareSetTags() {
        val items = rows.asSequence().flatMap { it.items.asSequence() }.filter { it.key in selected && selectable(it) }.toList()
        if (items.isEmpty()) return
        val missing = items.count(::needsValue)
        if (missing > 0) {
            AlertDialog.Builder(this).setTitle("Complete missing values")
                .setMessage(missing.toString() + " selected tags need a value. Enter one or deselect the tag. Other selections are kept.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Review missing") { _, _ ->
                    showResults(TagReviewPolicy.Category.SELECTED)
                    missingOnly = true
                    render()
                }.show()
            return
        }
        if(!testMode) {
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
            return
        }
        val edits=runCatching {
            TagApplyPolicy.checked(items.groupBy { it.key.track }.map { (key,changes)->
                val track=rows.single { it.track.key==key }.track
                TagApplyPolicy.Edit(key.toLong(),track.filename,track.testWriteProof ?: error("Unsupported test file; rescan first"),
                    TagApplyPolicy.baseline(track),changes.associate { it.key.field to (proposed(it) ?: error("Missing value")) })
            })
        }.getOrElse {
            AlertDialog.Builder(this).setTitle("Cannot apply test changes").setMessage(it.message ?: "Rescan the test copies.")
                .setPositiveButton("OK",null).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Apply selected test tags?")
            .setMessage(items.size.toString()+" tags in "+edits.size+" disposable test copies. Original bytes are backed up. File names and paths stay unchanged. Playback can continue. Close the GMMP tag editor and avoid other edits until you undo the batch in Test undo history.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Set tags") { _,_->runWriteCommand("apply-test",edits) }.show()
    }

    private fun pickAiResponse() {
        aiImport.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
    }

    private fun aiCases(): List<TagAiReviewPolicy.Case> = rows.flatMap { row ->
        row.items.filter { item ->
            requested(item) && item.key !in manual && item.key !in ignored && TagAiReviewPolicy.eligible(item, aiDrafts[item.key])
        }.map { TagAiReviewPolicy.Case(row.track, it) }
    }

    private fun exportAiReview() {
        val eligible = aiCases()
        val cases = TagAiReviewPolicy.exportCases(eligible, selected)
        val scope = if (cases.size == eligible.size) "All eligible findings" else "Selected findings"
        if (cases.isEmpty() || cases.size > TagAiReviewPolicy.MAX_CASES) {
            AlertDialog.Builder(this).setTitle("Choose review findings")
                .setMessage(if (cases.isEmpty()) "No unresolved Needs review findings are available for AI export."
                    else "Select at most " + TagAiReviewPolicy.MAX_CASES + " review findings for one AI export.")
                .setPositiveButton("OK", null).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Export ${cases.size} from Needs review?")
            .setMessage("$scope from Needs review only. Other categories and manual drafts are excluded. The JSON includes a prompt, filenames and relevant tags. Share only with a trusted service. Import its response here to review the results in AI solved.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Export") { _, _ ->
                LibraryReviewExport.shareAiReview(this) { TagAiReviewJson.encode(cases) }
            }.show()
    }

    private fun importAiReview(uri: android.net.Uri) {
        val cases = aiCases()
        val token = begin("Reading AI review…")
        task = worker.submit {
            try {
                val decisions = contentResolver.openInputStream(uri)?.use(TagAiReviewJson::decode)
                    ?: error("Unable to read response")
                val result = TagAiReviewPolicy.resolve(cases, decisions)
                post(token) {
                    result.drafts.forEach { draft ->
                        aiDrafts[draft.key] = draft
                        draft.value?.let { manual[draft.key] = it }
                        selected.remove(draft.key)
                    }
                    val replacements = result.drafts.count { it.value != null }
                    val solved = result.drafts.count { it.solved }
                    val summary = "$solved AI solved ($replacements replacements, ${solved - replacements} keep). " +
                        "${result.drafts.size - solved} uncertain findings remain in Needs review. ${result.rejected} unmatched or invalid."
                    report("AI review imported: " + summary)
                    status.text = summary
                    finishWork()
                    showResults(if (solved > 0) TagReviewPolicy.Category.AI_SOLVED else TagReviewPolicy.Category.REVIEW)
                    AlertDialog.Builder(this).setTitle("AI review imported")
                        .setMessage(summary + " No tags were selected or written. Review the suggestions before choosing changes.")
                        .setPositiveButton("OK", null).show()
                }
            } catch (_: Exception) {
                post(token) {
                    status.text = "Invalid AI response. No review changes imported."
                    report("AI review import rejected")
                    finishWork()
                    AlertDialog.Builder(this).setTitle("Import failed")
                        .setMessage("Use the response JSON specified in the export prompt. Duplicate cases, oversized or malformed files are rejected.")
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
        val fields = chosenFields.toSet()
        val mode = genreMode
        val outcomes = lookupOutcomes.toMap()
        val onlineState = runCatching { genreStore.state() }.getOrNull()
        AlertDialog.Builder(this).setTitle("Export complete review?")
            .setMessage("Includes local filenames, artist/title and all reviewed tag values, selections and reasons. Only share with people you trust.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Export") { _, _ ->
                LibraryReviewExport.share(this, "tag-review") { out ->
                    fun line(obj: org.json.JSONObject) { out.write(obj.toString()); out.write("\n") }
                    line(org.json.JSONObject().put("revision", BuildConfig.GIT_REVISION)
                        .put("tracks", snapshot.size).put("genreMode", mode)
                        .put("onlineProvider",providerName).put("onlineState",onlineState?.summary() ?: org.json.JSONObject.NULL)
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
                                item.key in ignoredKeys -> "IGNORED"
                                !mode && item.key.field !in fields -> "OPTIONAL"
                                notes[item.key]?.solved == true -> TagReviewPolicy.Category.AI_SOLVED.name
                                item.key in drafts || item.key in notes -> "REVIEW"
                                else -> item.category.name
                            }
                            line(org.json.JSONObject().put("id", row.track.key)
                                .put("filename", row.track.filename).put("title", row.track.title)
                                .put("artist", row.track.artist).put("album", row.track.album)
                                .put("field", item.key.field).put("before", item.finding.before)
                                .put("proposed", item.finding.proposed ?: org.json.JSONObject.NULL)
                                .put("manual", drafts[item.key] ?: org.json.JSONObject.NULL)
                                .put("aiReviewNote", notes[item.key]?.note ?: org.json.JSONObject.NULL)
                                .put("remove", item.finding.remove && item.key !in drafts)
                                .put("reason", item.finding.reason).put("category", category)
                                .put("lookup", outcomes[row.track.key] ?: if (row.canLookup) "not searched" else "blocked by artist/title uncertainty")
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
        val input=EditText(this).apply { hint="Title, filename, artist or folder"; setSingleLine(true) }
        AlertDialog.Builder(this).setTitle("Find a scanned track").setView(input)
            .setNegativeButton("Cancel",null).setPositiveButton("Search") { _,_ ->
                val query=input.text.toString().trim()
                val matches=rows.asSequence().filter { row ->
                    val t=row.track
                    query.isNotEmpty() && (t.filename.contains(query,true) || t.title.contains(query,true) ||
                        t.artist.contains(query,true) || t.folder.contains(query,true))
                }.take(101).toList()
                if(matches.isEmpty() || matches.size>100) {
                    Toast.makeText(this,if(matches.isEmpty()) "No match. Try another search." else "More than 100 matches. Narrow your search.",Toast.LENGTH_LONG).show()
                    findTrack()
                } else AlertDialog.Builder(this).setTitle("Choose the exact file")
                    .setItems(matches.map { it.track.filename+"\n"+it.track.folder }.toTypedArray()) { _,i ->
                        val chosen=matches[i]
                        val track=chosen.track
                        val fields=if(genreMode) listOf("Genre") else METADATA
                        val all=fields.map { field ->
                            chosen.items.firstOrNull { it.key.field==field } ?: TagApplyPolicy.manualField(track,field)
                        }
                        showDetails(ReviewRow(track,all))
                    }.setNegativeButton("Cancel",null).show()
            }.show()
    }

    private fun retainManual(item:TagReviewPolicy.Item) {
        if(item.manualOnly) rows=rows.map { row ->
            if(row.track.key!=item.key.track || row.items.any { it.key==item.key }) row
            else row.copy(manualFields=row.manualFields+item)
        }
    }

    private fun showDetails(row: ReviewRow) {
        removeDetail()
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(skin.text(row.track.artist.ifBlank { "Unknown artist" } + " — " +
            row.track.title.ifBlank { row.track.filename }, 18f, LibraryToolUi.TEXT, true))
        content.addView(skin.text(row.track.filename+"\n"+row.track.folder, 12f))
        content.addView(skin.text(if(testMode) "Test copy only. Drafts are written after you confirm Set tags."
            else "These values come from GMMP. Set tags checks the files before you confirm."))
        for (item in row.items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = skin.rounded(LibraryToolUi.SURFACE)
                setPadding(skin.dp(12), skin.dp(8), skin.dp(12), skin.dp(8))
            }
            card.addView(skin.text(item.key.field, 16f, LibraryToolUi.ACCENT, true))
            card.addView(skin.text("Current: " + before(item), 14f, LibraryToolUi.TEXT))
            card.addView(skin.text("Proposed: " + displayProposal(item), 14f, LibraryToolUi.TEXT, true))
            card.addView(skin.text(item.finding.reason, 13f))
            aiDrafts[item.key]?.let { card.addView(skin.text(it.note, 13f)) }
            when {
                item.key in ignored -> card.addView(skin.button("Restore finding") {
                    ignored.remove(item.key); refreshDetails(row)
                })
                else -> {
                    if (!requested(item)) card.addView(skin.text("Not requested originally; select explicitly to include this tag."))
                    if (selectable(item)) card.addView(skin.button(
                        if (item.key in selected) "Deselect change" else "Select change"
                    ) {
                        if (!selected.add(item.key)) selected.remove(item.key)
                        refreshDetails(row)
                    })
                    if(item.manualOnly) card.addView(skin.button("Enter value") { editValue(row,item) })
                    else card.addView(skin.buttonRow(
                        skin.button("Enter value") { editValue(row, item) },
                        skin.button("Ignore") {
                            ignored.add(item.key); selected.remove(item.key); manual.remove(item.key); aiDrafts.remove(item.key)
                            refreshDetails(row)
                        }
                    ))
                    if((item.key.field in setOf("Genre","Remixer") || testMode && item.key.field=="Album") && item.finding.before.isNotBlank())
                        card.addView(skin.button("Remove tag") {
                            retainManual(item);manual[item.key]="";aiDrafts.remove(item.key);selected.add(item.key);refreshDetails(row)
                        })
                    if (item.key in manual || item.key in aiDrafts) card.addView(skin.button("Remove review draft") {
                        manual.remove(item.key); aiDrafts.remove(item.key); selected.remove(item.key); refreshDetails(row)
                    })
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
    private fun refreshDetails(row: ReviewRow) { showDetails(row) }
    private fun removeDetail() {
        detail?.let { body.removeView(it) }
        detail = null
    }
    private fun closeDetails() = showResults()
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
        val dialog = AlertDialog.Builder(this).setTitle("Enter " + item.key.field)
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

    private fun applyOnline(base: List<Row>, cache: Map<String, GenreAuditStore.Cached>): Pair<List<Row>, Map<String,String>> {
        val outcomes = mutableMapOf<String,String>()
        val combined = base.map { row ->
            val query = row.query
            val result = query?.let { cache[GenreOnlinePolicy.queryKey(it.artist,it.title)] }
            if (result == null) row else {
                val suggestions = if (genreMode) listOfNotNull(GenreOnlinePolicy.suggestion(row.track,result.tags))
                    else result.metadata?.let { MetadataOnlinePolicy.suggestions(row.track,row.findings,it) }.orEmpty()
                outcomes[row.track.key] = when {
                    suggestions.isNotEmpty() -> "suggestion"
                    result.status != "matched" -> result.status
                    genreMode && TagAuditGenrePolicy.providerGenres(result.tags).isEmpty() -> "no recognized positive genre tags"
                    else -> "no material change suggested"
                }
                val fields = suggestions.map { it.field }.toSet()
                if (suggestions.isEmpty()) row else row.copy(findings = row.findings.filterNot { it.field in fields } + suggestions)
            }
        }
        return combined to outcomes
    }

    private fun lookupGenres() {
        if (busy || testMode) return
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(skin.dp(20),skin.dp(8),skin.dp(20),skin.dp(8))
        }
        val stateText = skin.text(size = 14f, color = LibraryToolUi.TEXT, bold = true)
        val bar = skin.progress()
        content.addView(stateText)
        content.addView(bar)
        content.addView(skin.text("The check continues when you leave this screen. Only artist and full title are sent to " + providerName + ". Android may defer background work."))
        val dialog = AlertDialog.Builder(this).setTitle(onlineTitle).setView(content)
            .setNegativeButton("Close",null).create()
        val newCheck = skin.button("Start new check",primary = true) { dialog.dismiss(); chooseOnlineMode() }
        val pause = skin.button("Pause") {
            GenreAuditWorker.pause(applicationContext,metadata = !genreMode)
        }
        val resume = skin.button("Resume / retry") {
            val token = genreStore.resume()
            if (token != null) {
                GenreAuditWorker.schedule(applicationContext,token,metadata = !genreMode)
                requestProgressPermission()
            }
        }
        val refresh = skin.button("Refresh review results") {
            dialog.dismiss()
            if (genreBaseRows.isNotEmpty()) refreshOnline() else confirmScan(genreMode)
        }
        content.addView(newCheck)
        content.addView(skin.buttonRow(pause,resume))
        content.addView(refresh)
        val discard = skin.button("Clear saved check") {
            AlertDialog.Builder(this).setTitle("Clear saved check?")
                .setMessage("Remove the saved progress and pending queue. Previously cached online results are kept.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Clear") { _,_ ->
                    if (genreStore.discardInactive()) {
                        OnlineAuditNotification.clear(applicationContext,!genreMode)
                        updateOnlineStatus()
                    }
                }.show()
        }
        content.addView(discard)
        val enableNotifications = skin.button("Enable progress notifications") {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)) requestProgressPermission()
            else startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName))
        }
        content.addView(enableNotifications)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val update = object : Runnable {
            override fun run() {
                if (!dialog.isShowing || isDestroyed || isFinishing) return
                val current = genreStore.state()
                stateText.text = current?.summary() ?: "No online check started."
                if (current != null && OnlineAuditStatusPolicy.showBar(current.status,current.total)) skin.progress(bar,current.done,current.total)
                else bar.visibility = View.GONE
                discard.visibility = if (OnlineAuditStatusPolicy.canDiscard(current?.status)) View.VISIBLE else View.GONE
                pause.isEnabled = current?.status == "RUNNING"
                resume.isEnabled = current?.status in setOf("PAUSED","FAILED","RUNNING")
                resume.text = if (current?.status == "RUNNING") "Restart worker" else "Resume / retry"
                newCheck.isEnabled = current?.status != "RUNNING" && genreBaseRows.isNotEmpty()
                enableNotifications.visibility = if (OnlineAuditNotification.permitted(this@TagAuditActivity)) View.GONE else View.VISIBLE
                handler.postDelayed(this,2000)
            }
        }
        dialog.setOnDismissListener { handler.removeCallbacks(update) }
        dialog.show()
        handler.post(update)
    }

    private fun chooseOnlineMode() {
        if (genreMode && BuildConfig.LASTFM_API_KEY.isBlank()) {
            AlertDialog.Builder(this).setTitle("Online lookup unavailable")
                .setMessage("Last.fm is not configured in this build.").setPositiveButton("OK",null).show()
            return
        }
        if (genreBaseRows.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Complete the local check first")
                .setMessage("Read your current GMMP library before choosing an online check.")
                .setNegativeButton("Cancel",null).setPositiveButton("Check locally") { _,_ -> confirmScan(genreMode) }.show()
            return
        }
        val modes = if (genreMode) listOf("Missing genres","Invalid genres","All genres") else
            listOf("Missing / uncertain metadata","All metadata")
        val scope = genreBaseRows
        fun eligible(index: Int,row: Row): Boolean {
            if (genreMode) {
                val key = TagReviewPolicy.Key(row.track.key,"Genre")
                return key !in ignored && key !in manual &&
                    GenreOnlinePolicy.eligible(GenreOnlinePolicy.Mode.values()[index],row.track)
            }
            return index == 1 || row.items.any { it.key.field in chosenFields &&
                it.key !in ignored && it.key !in manual && it.category != TagReviewPolicy.Category.SAFE }
        }
        val counts = modes.indices.map { i -> scope.count { eligible(i,it) } }
        AlertDialog.Builder(this).setTitle("Choose online check")
            .setItems(modes.mapIndexed { i,m -> m + " (" + counts[i] + ")" }.toTypedArray()) { _, i ->
                val mode = modes[i]
                val targets = scope.filter { eligible(i,it) }
                val queries = targets.mapNotNull { it.query?.let { q -> GenreAuditStore.Query(q.artist,q.title) } }
                val blocked = targets.size - queries.size
                if (queries.isEmpty()) {
                    Toast.makeText(this,"No eligible tracks with a reliable artist/title.",Toast.LENGTH_LONG).show()
                } else {
                    val fresh = android.widget.CheckBox(this).apply {
                        text = "Discard cached online results and query again"
                        setTextColor(LibraryToolUi.TEXT)
                        setPadding(skin.dp(20),0,skin.dp(20),0)
                    }
                    AlertDialog.Builder(this).setTitle(mode)
                        .setMessage(queries.size.toString() + " tracks eligible; " + blocked +
                            " blocked by uncertain artist/title. Cached exact queries up to 30 days old are reused. " +
                            "A new check replaces the previous queue; cached results remain unless discarded. " +
                            providerName + " suggestions require manual review. Safe local drafts are used only for comparison; files remain unchanged.")
                        .setView(fresh)
                        .setNegativeButton("Cancel",null)
                        .setPositiveButton("Start") { _,_ -> startOnline(mode,queries,blocked,fresh.isChecked) }.show()
                }
            }.setNegativeButton("Cancel",null).show()
    }

    private fun startOnline(mode: String, queries: List<GenreAuditStore.Query>, blocked: Int, fresh: Boolean) {
        requestProgressPermission()
        val token = begin("Saving online check…")
        task = worker.submit {
            try {
                val job = genreStore.start(mode,queries,blocked,fresh)
                GenreAuditWorker.schedule(applicationContext,job,metadata = !genreMode).result.get(15,java.util.concurrent.TimeUnit.SECONDS)
                val combined = applyOnline(genreBaseRows,genreStore.cache())
                val state = genreStore.state()
                post(token) {
                    acceptOnline(combined,state)
                    status.text = "Online check scheduled. You can leave this screen."
                    finishWork()
                    lookupGenres()
                }
            } catch (e: Exception) {
                Log.w("GoneSmart","OnlineAudit | could not start "+providerName+" ("+e.javaClass.simpleName+")")
                post(token) {
                    status.text = "Could not start online check. Retry."
                    finishWork()
                    AlertDialog.Builder(this).setTitle("Could not start online check")
                        .setMessage("The saved queue can be restarted. "+e.javaClass.simpleName).setPositiveButton("OK",null).show()
                }
            }
        }
    }

    private fun acceptOnline(combined: Pair<List<Row>, Map<String,String>>, state: GenreAuditStore.State?) {
        val old = rows.associateBy { it.track.key }
        // A selected automatic proposal must never silently change on refresh.
        for (row in combined.first) {
            val fields = if (genreMode) setOf("Genre") else METADATA.toSet()
            for (field in fields) {
                val key = TagReviewPolicy.Key(row.track.key,field)
                if (key !in manual && old[row.track.key]?.findings?.filter { it.field == field } !=
                    row.findings.filter { it.field == field }) selected.remove(key)
            }
        }
        rows = combined.first.map { row ->
            val extras=old[row.track.key]?.manualFields.orEmpty().filter { it.key in manual }
            if(extras.isEmpty()) row else row.copy(manualFields=extras)
        }
        lookupOutcomes.clear(); lookupOutcomes.putAll(combined.second)
        genreLookupSummary = state?.summary().orEmpty()
    }

    private fun refreshOnline() {
        val base = genreBaseRows
        val token = begin("Loading saved online review…")
        task = worker.submit {
            try {
                val combined = applyOnline(base,genreStore.cache())
                val state = genreStore.state()
                post(token) {
                    acceptOnline(combined,state)
                    category = TagReviewPolicy.Category.REVIEW
                    status.text = "Saved online results refreshed."
                    finishWork()
                }
            } catch (_: Exception) {
                post(token) { status.text = "Could not load online results."; finishWork() }
            }
        }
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
        generation++; task?.cancel(true); task = null
        status.text = "Cancelled. No files changed."
        report("Tag audit cancelled")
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
                    TagReviewPolicy.Category.REMOVABLE, TagReviewPolicy.Category.MISSING, TagReviewPolicy.Category.OPTIONAL)
                    .firstOrNull { (totals[it] ?: 0) > 0 } ?: category
            }
            showResults()
        }
    }
    private fun setBusy(value: Boolean) {
        busy = value
        updateFields()
        genreScan.isEnabled = !busy
        onlineControl.isEnabled = !busy
        val saved = runCatching { genreStore.state() }.getOrNull()
        onlineControl.visibility = if (!busy && (genreBaseRows.isNotEmpty() || saved != null)) View.VISIBLE else View.GONE
        onlineControl.text = if (genreBaseRows.isEmpty()) "Saved online check" else onlineTitle
        fieldButton.isEnabled = !busy
        openResults.visibility = if (!busy && rows.isNotEmpty()) View.VISIBLE else View.GONE
        cancel.visibility = if (busy && !writeBusy) View.VISIBLE else View.GONE
        if (busy) skin.progress(progress, 0, 0) else progress.visibility = View.GONE
        updateOnlineStatus()
    }
    private fun report(message: String) {
        Log.i("GoneSmart", "TagAudit | revision=" + BuildConfig.GIT_REVISION + " | " + message)
        GoneSmartEventStore.record(applicationContext, GoneSmartRuntimeContract.MODE_NONE, message,
            appendEvent = true, eventOnly = true, category = GoneSmartRuntimeContract.CATEGORY_SYSTEM)
    }
    override fun onDestroy() {
        onlineHandler.removeCallbacksAndMessages(null)
        generation++; task?.cancel(true); if(writeBusy) worker.shutdown() else worker.shutdownNow()
        super.onDestroy()
    }
}
