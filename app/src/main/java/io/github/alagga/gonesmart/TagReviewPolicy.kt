package io.github.alagga.gonesmart

/** Classification and drafts are field-scoped, not track-scoped.
 * No draft is authority to modify a file. */
internal object TagReviewPolicy {
    enum class Category(val label: String) {
        SAFE("Safe changes"), REVIEW("Needs review"), AI_SOLVED("AI solved"), REMOVABLE("Removable tags"), MISSING("No suggestion"),
        OPTIONAL("Not requested"), SELECTED("Selected files"), IGNORED("Ignored"), TEST("Test copies"), SOLVED("Solved"), CLEAN("No issues")
    }
    data class Key(val track: String, val field: String)
    fun canIgnore(category:Category)=category!=Category.IGNORED && category!=Category.SOLVED && category!=Category.TEST && category!=Category.CLEAN

    // A clean genre is a scan result, never a synthetic edit or an undo receipt.
    fun noGenreIssues(row:TagReviewSession.Row,manual:Set<Key>,ai:Set<Key>,ignored:Set<Key>,selected:Set<Key>):Boolean {
        if(row.written.isNotEmpty() || row.track.genre.isBlank() || TagApplyPolicy.unsupportedFormat(row.track) ||
            row.items.any { it.key.field=="Genre" && !it.manualOnly }) return false
        val key=Key(row.track.key,"Genre")
        return key !in manual && key !in ai && key !in ignored && key !in selected
    }

    // Lock the direction after touch slop. A vertical scroll must never become a dismissal.
    fun leftDrag(dx:Float,dy:Float)=dx<0 && -dx>kotlin.math.abs(dy)*1.5f
    fun dismiss(dx:Float,width:Int)=width>0 && -dx>=width*0.34f

    data class IgnoredCard(val keys:Set<Key>,val previousSelection:Set<Key>) {
        fun undo(selected:MutableSet<Key>,ignored:MutableSet<Key>) {
            for(key in keys) if(ignored.remove(key) && key in previousSelection) selected.add(key)
        }
    }

    // Ignore only findings shown in the active filter. Keep AI notes and drafts for restoration.
    fun ignoreCard(items:List<Item>,selected:MutableSet<Key>,ignored:MutableSet<Key>):IgnoredCard {
        val keys=items.mapTo(linkedSetOf()) { it.key }.apply { removeAll(ignored) }
        val previous=keys.filterTo(hashSetOf()) { selected.remove(it) }
        ignored.addAll(keys)
        return IgnoredCard(keys,previous)
    }

    fun selectedFiles(keys:Collection<Key>)=keys.mapTo(hashSetOf()) { it.track }.size

    fun <T> fileCounts(rows:List<T>, categories:(T)->Set<Category>):MutableMap<Category,Int> {
        val totals=mutableMapOf<Category,Int>()
        for(row in rows) for(category in categories(row)) totals[category]=(totals[category] ?: 0)+1
        return totals
    }
    data class Item(val key: Key, val finding: TagAuditFinding, val category: Category, val manualOnly: Boolean = false)

    fun withManualFields(audited:List<Item>, drafts:List<Item>):List<Item> {
        if(drafts.isEmpty()) return audited
        return (audited + drafts).distinctBy { it.key }
    }

    fun items(track: TagAuditTrack, findings: List<TagAuditFinding>, fields: Set<String>): List<Item> {
        val grouped = findings.groupBy { it.field }.toMutableMap()
        // Only report an indexed missing value, not an assumed missing raw tag.
        val indexed = mapOf("Title" to track.title, "Artist" to track.artist,
            "Album" to track.album, "Album artist" to track.albumArtist,
            "Composer" to track.composer, "Genre" to track.genre)
        for ((field, value) in indexed) {
            if (field !in grouped && MetadataTextRules.missing(value)) {
                grouped[field] = listOf(TagAuditFinding(field, value, null,
                    "No indexed value; manual review if wanted", TagAuditConfidence.REVIEW))
            }
        }
        return grouped.mapNotNull { (field, values) ->
            val candidates = values.mapNotNull { finding ->
                finding.proposed?.takeIf { it.isNotBlank() || (finding.remove && field in setOf("Album", "Genre") && finding.before.isNotBlank()) }
            }.distinct()
            val first = values.first()
            val candidate = candidates.singleOrNull()?.takeUnless { it.isEmpty() && values.size > 1 }
            val conflict = values.size > 1
            val proposal = first.copy(proposed = candidate?.takeUnless { it == first.before },
                reason = values.map { it.reason }.distinct().joinToString("; "),
                confidence = if (conflict) TagAuditConfidence.REVIEW else first.confidence,
                remove = !conflict && first.remove && field in setOf("Album", "Genre") && candidate == "" && first.before.isNotBlank())
            val category = when {
                field !in fields -> Category.OPTIONAL
                proposal.remove -> Category.REMOVABLE
                proposal.proposed.isNullOrBlank() -> Category.MISSING
                proposal.confidence == TagAuditConfidence.CLEAR_TEXT && !conflict -> Category.SAFE
                else -> Category.REVIEW
            }
            Item(Key(track.key, field), proposal, category)
        }
    }

    fun manualValue(field: String, input: String): String? {
        val value = input.trim()
        if (value.isBlank() || value.length > 4096 || value.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
        if (field == "Year") {
            val year = value.toIntOrNull() ?: return null
            if (value.length != 4 || year !in 1901..java.time.Year.now().value) return null
        }
        return value
    }
}
