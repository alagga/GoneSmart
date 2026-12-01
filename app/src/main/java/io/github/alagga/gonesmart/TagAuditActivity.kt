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
    private data class Row(val track: TagAuditTrack, val findings: List<TagAuditFinding>, val query: TagAuditLookupPolicy.Query?) {
        val canLookup get() = query != null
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
    private val lookupOutcomes = mutableMapOf<String, String>()
    private var category = TagReviewPolicy.Category.SAFE
    private var genreMode = false
    private var genreLookupSummary = ""
    private var chosenFields = METADATA.filterNot { it == "Composer" }.toSet()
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
    private lateinit var selectVisible: MaterialButton
    private lateinit var reviewSelected: MaterialButton
    private lateinit var setTags: MaterialButton
    private var missingOnly = false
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
        toolbar.menu.add("Export review report").setOnMenuItemClickListener {
            if (rows.isEmpty() || busy) Toast.makeText(this, "Complete a scan first.", Toast.LENGTH_SHORT).show()
            else exportReview()
            true
        }
        controls.addView(skin.text("Check genres reviews local genre tags. Online lookup can suggest missing genres using Last.fm; suggestions need review. No file tags are changed."))
        setup = ScrollView(this).apply { isFillViewport = false; addView(controls) }
        body.addView(setup, LinearLayout.LayoutParams(-1, -1))

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        summary = skin.text(size = 13f)
        results.addView(summary)
        categoryButton = CompanionActionButtons.selector(this, "Safe changes") { chooseCategory() }
        results.addView(categoryButton)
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
        genres = skin.button("Find missing genres online") { lookupGenres() }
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
        missingOnly = false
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
        genreLookupSummary = ""
        rows = emptyList()
        selected.clear(); manual.clear(); ignored.clear(); lookedUp.clear(); lookupOutcomes.clear()
        category = if (genresOnly) TagReviewPolicy.Category.MISSING else TagReviewPolicy.Category.SAFE
        val token = begin("Reading current GMMP library…")
        task = worker.submit {
            try {
                val tracks = TagAuditLiveLibrary.request(applicationContext) { label, done, total ->
                    post(token) { status.text = label; skin.progress(progress, done, total) }
                }
                val evidence = TagAuditArtistEvidence(tracks)
                val recordings = TagAuditRecordingEvidence(tracks)
                val inspected = tracks.mapIndexed { index, track ->
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val local = TagAuditImportPolicy.inspect(track, evidence)
                    val findings = recordings.enrich(track, TagAuditPolicy.inspect(track, evidence, local))
                    if (index % 250 == 0 || index == tracks.lastIndex) post(token) {
                        status.text = "Checking tags · " + (index + 1) + " / " + tracks.size
                        skin.progress(progress, index + 1, tracks.size)
                    }
                    Row(track, findings, TagAuditLookupPolicy.query(track, local, evidence))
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
        if (item.key in ignored) return TagReviewPolicy.Category.IGNORED
        if (!requested(item)) return TagReviewPolicy.Category.OPTIONAL
        if (item.key in manual) return TagReviewPolicy.Category.REVIEW
        return item.category
    }
    private fun proposed(item: TagReviewPolicy.Item): String? =
        manual[item.key] ?: item.finding.proposed
    private fun selectable(item: TagReviewPolicy.Item): Boolean =
        inScope(item) && item.key !in ignored &&
            (proposed(item).isNullOrBlank() || proposed(item) != item.finding.before)

    private fun isRemoval(item: TagReviewPolicy.Item) =
        item.finding.remove && item.key !in manual && proposed(item) == ""
    private fun displayProposal(item: TagReviewPolicy.Item): String =
        if (isRemoval(item)) "(remove tag)" else proposed(item) ?: "No suggestion"

    private fun needsValue(item: TagReviewPolicy.Item) =
        (proposed(item).isNullOrBlank() && !isRemoval(item)) || proposed(item) == item.finding.before
    private fun shown(item: TagReviewPolicy.Item) =
        if (category == TagReviewPolicy.Category.SELECTED) item.key in selected && selectable(item) &&
            (!missingOnly || needsValue(item))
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
    private fun categoryColor(c: TagReviewPolicy.Category): Int = when (c) {
        TagReviewPolicy.Category.SAFE -> 0xFF4CC96A.toInt()
        TagReviewPolicy.Category.REVIEW -> 0xFFFFC857.toInt()
        TagReviewPolicy.Category.REMOVABLE -> LibraryToolUi.ACCENT
        TagReviewPolicy.Category.MISSING -> 0xFFFF5C68.toInt()
        TagReviewPolicy.Category.SELECTED -> LibraryToolUi.ACCENT
        else -> LibraryToolUi.SECONDARY
    }
    private fun categorySymbol(c: TagReviewPolicy.Category): String = when (c) {
        TagReviewPolicy.Category.SAFE -> "✓"
        TagReviewPolicy.Category.REVIEW -> "!"
        TagReviewPolicy.Category.REMOVABLE -> "⌫"
        TagReviewPolicy.Category.MISSING -> "?"
        TagReviewPolicy.Category.OPTIONAL -> "−"
        TagReviewPolicy.Category.SELECTED -> "✓"
        TagReviewPolicy.Category.IGNORED -> "⊘"
    }
    private fun styledCategory(c: TagReviewPolicy.Category, suffix: String = ""): CharSequence {
        val text = categorySymbol(c) + "  " + c.label + suffix
        return android.text.SpannableString(text).apply {
            setSpan(android.text.style.ForegroundColorSpan(categoryColor(c)), 0, text.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun chooseCategory() {
        val categories = TagReviewPolicy.Category.values()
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
        summary.text = rows.size.toString() + " tracks checked · " + safe + " safe · " +
            review + " review · " + (totals[TagReviewPolicy.Category.REMOVABLE] ?: 0) + " removable · " + missing + " no suggestion" + if (genreMode && genreLookupSummary.isNotBlank()) "\n" + genreLookupSummary else ""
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
            TagReviewPolicy.Category.REMOVABLE -> "No clearly promotional album values to remove."
            TagReviewPolicy.Category.MISSING -> "No requested tags without a suggestion."
            TagReviewPolicy.Category.SELECTED -> "No selected changes. Choose safe changes or review a tag manually."
            TagReviewPolicy.Category.OPTIONAL -> "No findings outside the requested fields."
            else -> "No findings in this category."
        }
        selectVisible.isEnabled = hasSelection && visible.any { row -> row.items.any(::selectable) }
        genres.visibility = if (genreMode) View.VISIBLE else View.GONE
        if (genreMode) {
            val eligible = genreCandidates().size
            genres.text = "Find genres online (" + minOf(100, eligible) + " of " + eligible + ")"
            genres.isEnabled = eligible > 0
        }
        updateSelection()
    }
    private fun updateSelection() {
        selection.text = visible.size.toString() + " tracks · " + selected.size +
            " tags selected · preview only"
        reviewSelected.text = "Review selected (" + selected.size + ")"
        reviewSelected.isEnabled = selected.isNotEmpty()
        setTags.isEnabled = selected.isNotEmpty()
        if (category == TagReviewPolicy.Category.SELECTED) categoryButton.text =
            styledCategory(category, " (" + selected.size + ")  ▾")
    }
    private fun before(item: TagReviewPolicy.Item) =
        if (item.key.field == "Remixer") "(raw tag not read)"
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
                if (item.key in manual) text.append(" · Manual")
                else if (c == TagReviewPolicy.Category.REVIEW) text.append(" · Review")
            } else text.append(" · No suggestion")
        }
        return text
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
        // Never silently pretend to write. Native writer and durable undo gate.
        AlertDialog.Builder(this).setTitle("Selected tags ready")
            .setMessage(items.size.toString() + " selected changes are ready, including " + items.count(::isRemoval) + " tag removals. " +
                "Writing is not enabled in this test build: native tag writer and permanent undo are not verified. Nothing has changed.")
            .setPositiveButton("OK", null).show()
    }

    private fun exportReview() {
        val snapshot = rows
        val selectedKeys = selected.toSet()
        val ignoredKeys = ignored.toSet()
        val drafts = manual.toMap()
        val fields = chosenFields.toSet()
        val mode = genreMode
        val outcomes = lookupOutcomes.toMap()
        AlertDialog.Builder(this).setTitle("Export complete review?")
            .setMessage("Includes local filenames, artist/title and all reviewed tag values, selections and reasons. Only share with people you trust.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Export") { _, _ ->
                LibraryReviewExport.share(this, "tag-review") { out ->
                    fun line(obj: org.json.JSONObject) { out.write(obj.toString()); out.write("\n") }
                    line(org.json.JSONObject().put("revision", BuildConfig.GIT_REVISION)
                        .put("tracks", snapshot.size).put("genreMode", mode)
                        .put("requested", org.json.JSONArray(fields.toList())))
                    for (row in snapshot) {
                        for (item in row.items) {
                            if (mode != (item.key.field == "Genre")) continue
                            val category = when {
                                item.key in ignoredKeys -> "IGNORED"
                                !mode && item.key.field !in fields -> "OPTIONAL"
                                item.key in drafts -> "REVIEW"
                                else -> item.category.name
                            }
                            line(org.json.JSONObject().put("id", row.track.key)
                                .put("filename", row.track.filename).put("title", row.track.title)
                                .put("artist", row.track.artist).put("album", row.track.album)
                                .put("field", item.key.field).put("before", item.finding.before)
                                .put("proposed", item.finding.proposed ?: org.json.JSONObject.NULL)
                                .put("manual", drafts[item.key] ?: org.json.JSONObject.NULL)
                                .put("remove", item.finding.remove && item.key !in drafts)
                                .put("reason", item.finding.reason).put("category", category)
                                .put("lookup", if (!mode) "not applicable" else
                                    outcomes[row.track.key] ?: if (row.canLookup) "not searched" else "blocked by artist/title uncertainty")
                                .put("lookupArtist", if (mode) row.query?.artist ?: org.json.JSONObject.NULL else org.json.JSONObject.NULL)
                                .put("lookupTitle", if (mode) row.query?.title ?: org.json.JSONObject.NULL else org.json.JSONObject.NULL)
                                .put("lookupEvidence", if (mode) row.query?.evidence ?: org.json.JSONObject.NULL else org.json.JSONObject.NULL)
                                .put("selected", item.key in selectedKeys))
                        }
                    }
                }
            }.show()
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
            card.addView(skin.text("Proposed: " + displayProposal(item), 14f, LibraryToolUi.TEXT, true))
            card.addView(skin.text(item.finding.reason, 13f))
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

    private fun genreCandidates(): List<Row> {
        val chosenTracks = selected.filter { it.field == "Genre" }.map { it.track }.toHashSet()
        return rows.filter { row ->
            (chosenTracks.isEmpty() || row.track.key in chosenTracks) &&
                row.track.key !in lookedUp && row.canLookup &&
                row.items.any { it.key.field == "Genre" && it.key !in ignored &&
                    it.finding.proposed == null && it.key !in manual }
        }
    }

    private fun lookupGenres() {
        if (!lastFm.isConfigured()) {
            AlertDialog.Builder(this).setTitle("Online genre lookup unavailable").setMessage("Last.fm is not configured in this build.").setPositiveButton("OK", null).show()
            return
        }
        val candidates = genreCandidates().take(100)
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
        skin.progress(progress, 0, candidates.size)
        task = worker.submit {
            val updates = mutableMapOf<String, TagAuditFinding?>()
            val outcomes = mutableMapOf<String, String>()
            var failure: String? = null
            var failedTrack: String? = null
            for ((index, row) in candidates.withIndex()) {
                if (Thread.currentThread().isInterrupted) return@submit
                try {
                    val query = row.query ?: continue
                    val lookup = lastFm.getTrackGenreAuditResult(query.artist, query.title)
                    val suggestion = TagAuditPolicy.genreSuggestion(row.track, lookup.tags)
                    updates[row.track.key] = suggestion
                    outcomes[row.track.key] = when {
                        suggestion != null -> "suggestion"
                        lookup.status != "matched" -> lookup.status
                        TagAuditGenrePolicy.providerGenres(lookup.tags).isEmpty() -> "no recognized positive genre tags"
                        else -> "existing genre matches"
                    }
                    if (index < candidates.lastIndex) Thread.sleep(1100)
                } catch (_: InterruptedException) { return@submit }
                catch (error: Exception) {
                    failure = lastFm.genreAuditFailure(error)
                    failedTrack = row.track.key
                    break
                }
                post(token) {
                    status.text = "Looked up " + (index + 1) + " of " + candidates.size
                    skin.progress(progress, index + 1, candidates.size)
                }
            }
            post(token) {
                lookedUp.addAll(updates.keys)
                lookupOutcomes.putAll(outcomes)
                failedTrack?.let { lookupOutcomes[it] = "provider failure: " + failure }
                rows = rows.map { row ->
                    val suggestion = updates[row.track.key]
                    if (suggestion == null) row else row.copy(findings = row.findings.filterNot { it.field == "Genre" } + suggestion)
                }
                val suggestions = updates.values.count { it != null }
                genreLookupSummary = updates.size.toString() + " checked · " + suggestions + " online suggestions" +
                    if (failure != null) " · lookup interrupted" else ""
                status.text = genreLookupSummary
                report("Tag audit genre lookup: " + updates.size + " completed; suggestions=" + suggestions +
                    "; outcomes=" + outcomes.values.groupingBy { it }.eachCount() + "; failure=" + (failure ?: "none"))
                category = if (suggestions > 0) TagReviewPolicy.Category.REVIEW else TagReviewPolicy.Category.MISSING
                finishWork()
                AlertDialog.Builder(this).setTitle(if (failure != null) "Online lookup interrupted" else "Online lookup complete")
                    .setMessage(updates.size.toString() + " of " + candidates.size + " tracks checked.\n" +
                        suggestions + " genre suggestions (Needs review).\n" +
                        (updates.size - suggestions) + " checked without a new genre." +
                        if (failure != null) "\n\n" + failure + ". You can retry the remaining tracks." else "")
                    .setPositiveButton("OK", null).show()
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
