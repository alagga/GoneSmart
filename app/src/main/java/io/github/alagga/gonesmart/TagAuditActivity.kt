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

/** Read-only review, with field-scoped decisions and draft values. */
class TagAuditActivity : AppCompatActivity() {
    private companion object {
        val METADATA = listOf("Title", "Artist", "Album", "Album artist", "Composer", "Remixer", "Year")
        val ALL_FIELDS = (METADATA + "Genre").toSet()
    }
    private data class Row(val track: TagAuditTrack, val findings: List<TagAuditFinding>, val canLookup: Boolean) {
        val items = TagReviewPolicy.items(track, findings, ALL_FIELDS)
    }
    private data class ReviewRow(val track: TagAuditTrack, val items: List<TagReviewPolicy.Item>)
    private val worker = Executors.newSingleThreadExecutor()
    private var task: Future<*>? = null
    private var generation = 0
    private var busy = false
    private var rows = emptyList<Row>()
    private var visible = emptyList<ReviewRow>()
    private val selected = mutableSetOf<TagReviewPolicy.Key>()
    private val ignored = mutableSetOf<TagReviewPolicy.Key>()
    private val manual = mutableMapOf<TagReviewPolicy.Key, String>()
    private val lookedUp = mutableSetOf<String>()
    private var category = TagReviewPolicy.Category.SAFE
    private var genreMode = false
    private var chosenFields = METADATA.toSet()
    private val skin by lazy { LibraryToolUi(this) }
    private val lastFm by lazy { LastFmClient(BuildConfig.LASTFM_API_KEY) }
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
    private lateinit var fieldButton: MaterialButton
    private lateinit var openResults: MaterialButton
    private lateinit var categoryButton: MaterialButton
    private lateinit var selectSafe: MaterialButton
    private lateinit var selectVisible: MaterialButton
    private lateinit var reviewSelected: MaterialButton
    private lateinit var genres: MaterialButton
    private lateinit var cancel: MaterialButton
    private lateinit var progress: LinearProgressIndicator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen = skin.root("ID3 Tag Checker") { navigateBack() }
        toolbar = screen.getChildAt(0) as MaterialToolbar
        body = skin.body(screen)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        controls.addView(skin.text("Check your music library", 22f, LibraryToolUi.TEXT, true))
        controls.addView(skin.text("Choose the tags you care about. Review safe changes first, then decide what to do with uncertain or missing values."))
        fieldButton = skin.button("Tag fields") { chooseFields() }
        controls.addView(fieldButton)
        scan = skin.button("Check metadata", primary = true) { confirmScan(false) }
        genreScan = skin.button("Check genres") { confirmScan(true) }
        controls.addView(scan)
        controls.addView(genreScan)
        status = skin.text("Ready to scan", 14f, LibraryToolUi.TEXT, true)
        controls.addView(status)
        progress = skin.progress()
        controls.addView(progress)
        cancel = skin.button("Cancel") { cancelWork() }
        controls.addView(cancel)
        openResults = skin.button("Open results", primary = true) { showResults() }
        controls.addView(openResults)
        controls.addView(skin.text("Preview only: values come from the GMMP index. File tags are not changed."))
        setup = ScrollView(this).apply { isFillViewport = false; addView(controls) }
        body.addView(setup, LinearLayout.LayoutParams(-1, -1))

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        summary = skin.text(size = 13f)
        results.addView(summary)
        categoryButton = CompanionActionButtons.selector(this, "Safe changes") { chooseCategory() }
        results.addView(categoryButton)
        selectSafe = skin.button("Select all safe", primary = true) {
            for (row in rows) for (item in row.items) {
                if (activeCategory(item) == TagReviewPolicy.Category.SAFE) selected.add(item.key)
            }
            showResults(TagReviewPolicy.Category.SELECTED)
        }
        selectVisible = skin.button("Select shown") {
            visible.flatMap { it.items }.filter(::selectable).forEach { selected.add(it.key) }
            render()
        }
        results.addView(skin.buttonRow(selectSafe, selectVisible))
        reviewSelected = skin.button("Review selected (0)") { showResults(TagReviewPolicy.Category.SELECTED) }
        results.addView(skin.buttonRow(reviewSelected, skin.button("Clear selection") { selected.clear(); render() }))
        genres = skin.button("Look up next 100 genres") { lookupGenres() }
        results.addView(genres)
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
    }

    private fun navigateBack() {
        when {
            detail != null -> closeDetails()
            results.visibility == View.VISIBLE -> showSetup()
            busy -> AlertDialog.Builder(this).setTitle("Cancel scan?")
                .setMessage("Leaving cancels the current check.")
                .setNegativeButton("Keep checking", null)
                .setPositiveButton("Leave") { _, _ -> cancelWork(); finish() }.show()
            selected.isNotEmpty() || manual.isNotEmpty() || ignored.isNotEmpty() ->
                AlertDialog.Builder(this).setTitle("Leave review?")
                    .setMessage("This session's selected changes, manual drafts and ignored findings will be discarded. No tags have been written.")
                    .setNegativeButton("Stay", null).setPositiveButton("Leave") { _, _ -> finish() }.show()
            else -> finish()
        }
    }

    private fun showSetup() {
        removeDetail()
        results.visibility = View.GONE
        setup.visibility = View.VISIBLE
        toolbar.title = "ID3 Tag Checker"
    }
    private fun showResults(next: TagReviewPolicy.Category = category) {
        removeDetail()
        category = next
        setup.visibility = View.GONE
        results.visibility = View.VISIBLE
        toolbar.title = if (genreMode) "Genre review" else "Metadata review"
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
                if (!genreMode) selected.removeAll { it.field !in chosenFields }
                updateFields()
                if (rows.isNotEmpty()) status.text = "Tag selection updated. Open results to review."
            }.show()
    }

    private fun confirmScan(genresOnly: Boolean) {
        if (busy) return
        if (selected.isNotEmpty() || manual.isNotEmpty() || ignored.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("Start a new check?")
                .setMessage("The current review selections and drafts will be discarded. No tags have been written.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start check") { _, _ -> startScan(genresOnly) }.show()
        } else startScan(genresOnly)
    }
    private fun startScan(genresOnly: Boolean) {
        genreMode = genresOnly
        rows = emptyList()
        selected.clear(); manual.clear(); ignored.clear(); lookedUp.clear()
        category = if (genresOnly) TagReviewPolicy.Category.MISSING else TagReviewPolicy.Category.SAFE
        val token = begin("Reading current GMMP library…")
        task = worker.submit {
            try {
                val tracks = TagAuditLiveLibrary.request(applicationContext) { label, done, total ->
                    post(token) { status.text = label; skin.progress(progress, done, total) }
                }
                val evidence = TagAuditArtistEvidence(tracks)
                val inspected = tracks.mapIndexed { index, track ->
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val local = TagAuditImportPolicy.inspect(track, evidence)
                    val findings = TagAuditPolicy.inspect(track, evidence, local)
                    if (index % 250 == 0 || index == tracks.lastIndex) post(token) {
                        status.text = "Checking tags · " + (index + 1) + " / " + tracks.size
                        skin.progress(progress, index + 1, tracks.size)
                    }
                    Row(track, findings, TagAuditPolicy.canLookup(track, evidence, local))
                }
                post(token) {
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
        if (genreMode) item.key.field == "Genre" else item.key.field != "Genre"
    private fun requested(item: TagReviewPolicy.Item) =
        inScope(item) && (genreMode || item.key.field in chosenFields)
    private fun activeCategory(item: TagReviewPolicy.Item): TagReviewPolicy.Category? {
        if (!inScope(item)) return null
        if (!requested(item)) return TagReviewPolicy.Category.OPTIONAL
        if (item.key in ignored) return TagReviewPolicy.Category.IGNORED
        if (item.key in manual) return TagReviewPolicy.Category.REVIEW
        return item.category
    }
    private fun proposed(item: TagReviewPolicy.Item): String? =
        manual[item.key] ?: item.finding.proposed
    private fun selectable(item: TagReviewPolicy.Item): Boolean =
        requested(item) && item.key !in ignored && !proposed(item).isNullOrBlank() &&
            proposed(item) != item.finding.before
    private fun shown(item: TagReviewPolicy.Item) =
        if (category == TagReviewPolicy.Category.SELECTED) item.key in selected && selectable(item)
        else activeCategory(item) == category

    private fun counts(): Map<TagReviewPolicy.Category, Int> {
        val counts = mutableMapOf<TagReviewPolicy.Category, Int>()
        for (row in rows) for (item in row.items) {
            val c = activeCategory(item) ?: continue
            counts[c] = (counts[c] ?: 0) + 1
        }
        counts[TagReviewPolicy.Category.SELECTED] = selected.size
        return counts
    }
    private fun chooseCategory() {
        val categories = TagReviewPolicy.Category.values()
        val totals = counts()
        AlertDialog.Builder(this).setTitle("Filter tags")
            .setSingleChoiceItems(categories.map { it.label + " (" + (totals[it] ?: 0) + ")" }.toTypedArray(),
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
        summary.text = rows.size.toString() + " tracks checked · " + safe + " safe · " +
            review + " review · " + missing + " no suggestion"
        categoryButton.text = category.label + " (" + (totals[category] ?: 0) + ")  ▾"
        visible = rows.mapNotNull { row ->
            val items = row.items.filter(::shown)
            if (items.isEmpty()) null else ReviewRow(row.track, items)
        }
        val hasSelection = category == TagReviewPolicy.Category.SAFE ||
            category == TagReviewPolicy.Category.REVIEW || category == TagReviewPolicy.Category.SELECTED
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
            TagReviewPolicy.Category.MISSING -> "No requested tags without a suggestion."
            TagReviewPolicy.Category.SELECTED -> "No selected changes. Choose safe changes or review a tag manually."
            TagReviewPolicy.Category.OPTIONAL -> "No findings outside the requested fields."
            else -> "No findings in this category."
        }
        selectSafe.isEnabled = safe > 0
        selectVisible.isEnabled = hasSelection && visible.any { row -> row.items.any(::selectable) }
        genres.visibility = if (genreMode) View.VISIBLE else View.GONE
        updateSelection()
    }
    private fun updateSelection() {
        selection.text = visible.size.toString() + " tracks · " + selected.size +
            " tags selected · preview only"
        reviewSelected.text = "Review selected (" + selected.size + ")"
        reviewSelected.isEnabled = selected.isNotEmpty()
        if (category == TagReviewPolicy.Category.SELECTED) categoryButton.text = category.label + " (" + selected.size + ")  ▾"
    }
    private fun before(item: TagReviewPolicy.Item) =
        if (item.key.field == "Remixer") "(raw tag not read)"
        else item.finding.before.ifBlank { "(empty / unknown)" }
    private fun compactReview(row: ReviewRow): String = buildString {
        append(row.track.artist.ifBlank { "Unknown artist" })
        append(" — ")
        append(row.track.title.ifBlank { row.track.filename })
        row.items.forEach { item ->
            append("\n")
            append(item.key.field)
            append(": ")
            append(before(item))
            val value = proposed(item)
            if (value != null) {
                append(" → "); append(value)
                if (item.key in manual) append(" · Manual")
                else if (activeCategory(item) == TagReviewPolicy.Category.REVIEW) append(" · Review")
            } else append(" · No suggestion")
            if (item.key in selected) append(" ✓")
        }
    }

    private fun showDetails(row: ReviewRow) {
        removeDetail()
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(skin.text(row.track.artist.ifBlank { "Unknown artist" } + " — " +
            row.track.title.ifBlank { row.track.filename }, 18f, LibraryToolUi.TEXT, true))
        content.addView(skin.text(row.track.filename, 12f))
        content.addView(skin.text("Preview only. Values are from GMMP, not verified raw file tags."))
        for (item in row.items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = skin.rounded(LibraryToolUi.SURFACE)
                setPadding(skin.dp(12), skin.dp(8), skin.dp(12), skin.dp(8))
            }
            card.addView(skin.text(item.key.field, 16f, LibraryToolUi.ACCENT, true))
            card.addView(skin.text("Current: " + before(item), 14f, LibraryToolUi.TEXT))
            card.addView(skin.text("Proposed: " + (proposed(item) ?: "No suggestion"), 14f, LibraryToolUi.TEXT, true))
            card.addView(skin.text(item.finding.reason, 13f))
            when {
                !requested(item) -> card.addView(skin.text("Not requested. Change Tag fields on the check screen to include it."))
                item.key in ignored -> card.addView(skin.button("Restore finding") {
                    ignored.remove(item.key); refreshDetails(row)
                })
                else -> {
                    if (selectable(item)) card.addView(skin.button(
                        if (item.key in selected) "Deselect change" else "Select change"
                    ) {
                        if (!selected.add(item.key)) selected.remove(item.key)
                        refreshDetails(row)
                    })
                    card.addView(skin.buttonRow(
                        skin.button("Enter value") { editValue(row, item) },
                        skin.button("Ignore") {
                            ignored.add(item.key); selected.remove(item.key); manual.remove(item.key)
                            refreshDetails(row)
                        }
                    ))
                    if (item.key in manual) card.addView(skin.button("Remove manual draft") {
                        manual.remove(item.key); selected.remove(item.key); refreshDetails(row)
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
                    manual[item.key] = value; selected.add(item.key); dialog.dismiss(); refreshDetails(row)
                }
            }
        }
        dialog.show()
    }

    private fun lookupGenres() {
        if (!lastFm.isConfigured()) {
            Toast.makeText(this, "Last.fm API key is not configured in this build.", Toast.LENGTH_LONG).show()
            return
        }
        val candidates = rows.filter { it.track.key !in lookedUp && it.canLookup }.take(100)
        if (candidates.isEmpty()) {
            Toast.makeText(this, "No remaining eligible tracks. Suspect Artist/Title tags are skipped.", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Look up genres on Last.fm?")
            .setMessage("Send artist and full track title for up to " + candidates.size +
                " tracks. No filenames or audio are sent. Suggestions need review.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Look up") { _, _ -> runGenreLookup(candidates) }.show()
    }
    private fun runGenreLookup(candidates: List<Row>) {
        val token = begin("Looking up track genres…")
        task = worker.submit {
            val updates = mutableMapOf<String, TagAuditFinding?>()
            var failure = false
            for ((index, row) in candidates.withIndex()) {
                if (Thread.currentThread().isInterrupted) return@submit
                try {
                    val tags = lastFm.getTrackGenreTagsForAudit(row.track.artist, row.track.title)
                    updates[row.track.key] = TagAuditPolicy.genreSuggestion(row.track, tags)
                    if (index < candidates.lastIndex) Thread.sleep(1100)
                } catch (_: InterruptedException) { return@submit }
                catch (_: Exception) { failure = true; break }
                if (index % 5 == 0) post(token) {
                    status.text = "Looked up " + (index + 1) + " of " + candidates.size
                    skin.progress(progress, index + 1, candidates.size)
                }
            }
            post(token) {
                lookedUp.addAll(updates.keys)
                rows = rows.map { row ->
                    val suggestion = updates[row.track.key]
                    if (suggestion == null) row else row.copy(findings = row.findings.filterNot { it.field == "Genre" } + suggestion)
                }
                status.text = "Looked up " + updates.size + " tracks; " + updates.values.count { it != null } +
                    " suggestions." + if (failure) " Provider failed; retry remaining tracks." else ""
                report("Tag audit genre lookup: " + updates.size + " tracks; failed=" + failure)
                category = TagReviewPolicy.Category.REVIEW
                finishWork()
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
                    TagReviewPolicy.Category.MISSING, TagReviewPolicy.Category.OPTIONAL)
                    .firstOrNull { (totals[it] ?: 0) > 0 } ?: category
            }
            showResults()
        }
    }
    private fun setBusy(value: Boolean) {
        busy = value
        updateFields()
        genreScan.isEnabled = !busy
        fieldButton.isEnabled = !busy
        openResults.visibility = if (!busy && rows.isNotEmpty()) View.VISIBLE else View.GONE
        cancel.visibility = if (busy) View.VISIBLE else View.GONE
        if (busy) skin.progress(progress, 0, 0) else progress.visibility = View.GONE
    }
    private fun report(message: String) {
        Log.i("GoneSmart", "TagAudit | revision=" + BuildConfig.GIT_REVISION + " | " + message)
        GoneSmartEventStore.record(applicationContext, GoneSmartRuntimeContract.MODE_NONE, message,
            appendEvent = true, eventOnly = true, category = GoneSmartRuntimeContract.CATEGORY_SYSTEM)
    }
    override fun onDestroy() {
        generation++; task?.cancel(true); worker.shutdownNow()
        super.onDestroy()
    }
}
