package io.github.alagga.gonesmart

import java.nio.ByteBuffer
import java.security.MessageDigest

/** External AI output is untrusted review evidence, never Safe/write authority. */
internal object TagAiReviewPolicy {
    const val REQUEST_SCHEMA = "gonesmart.ai-review.request.v1"
    const val RESPONSE_SCHEMA = "gonesmart.ai-review.response.v1"
    data class Case(val track: TagAuditTrack, val item: TagReviewPolicy.Item) {
        // Opaque, scan-state-bound ID. Length-prefixed fields avoid delimiter
        // collisions; the native ID and any path are not exported.
        // Keep v1 IDs for existing genre exports. The former UI put these
        // cases under REVIEW even when the finding contained no proposal.
        private val wireCategory get() = if (missingGenre(item)) TagReviewPolicy.Category.REVIEW else item.category
        val id: String by lazy {
            val digest = MessageDigest.getInstance("SHA-256")
            listOf(REQUEST_SCHEMA, track.key, track.filename, track.title, track.artist,
                track.album, track.albumArtist, track.composer, track.genre, track.year.toString(),
                track.yearIndexed.toString(), item.key.field, item.finding.before,
                item.finding.proposed ?: "\u0000", item.finding.reason, wireCategory.name).forEach {
                val bytes = it.toByteArray(Charsets.UTF_8)
                digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
                digest.update(bytes)
            }
            val digits = "0123456789abcdef"
            buildString(64) {
                for (byte in digest.digest()) {
                    val n = byte.toInt() and 255
                    append(digits[n ushr 4]).append(digits[n and 15])
                }
            }
        }
    }
    data class Decision(val id: String, val action: String, val value: String?, val reason: String)
    data class Draft(val key: TagReviewPolicy.Key, val value: String?, val note: String, val solved: Boolean) {
        val keep get() = solved && value==null
        val category get() = when {
            solved -> TagReviewPolicy.Category.AI_SOLVED
            key.field=="Genre" && value==null -> TagReviewPolicy.Category.MISSING
            else -> TagReviewPolicy.Category.REVIEW
        }
    }

    fun missingGenre(item:TagReviewPolicy.Item) =
        item.key.field=="Genre" && item.category==TagReviewPolicy.Category.MISSING

    fun eligible(item: TagReviewPolicy.Item, draft: Draft?) =
        (item.category == TagReviewPolicy.Category.REVIEW || missingGenre(item)) && draft?.solved != true

    fun exportCases(cases: List<Case>, selected: Set<TagReviewPolicy.Key>): List<Case> {
        val review = cases.filter { eligible(it.item, null) }
        return review.filter { it.item.key in selected }.ifEmpty { review }
    }
    data class Result(val drafts: List<Draft>, val rejected: Int)

    fun resolve(cases: List<Case>, decisions: List<Decision>): Result =
        resolveStream(cases, {}) { accept -> decisions.forEach(accept) }

    fun resolveStream(cases:List<Case>, progress:(Int)->Unit, read:((Decision)->Unit)->Unit):Result {
        val byId = HashMap<String,Case?>()
        cases.forEachIndexed { index, case ->
            if(index%128==0) progress(index)
            val id=case.id
            byId[id]=if(byId.containsKey(id)) null else case
        }
        progress(cases.size)
        val drafts=ArrayList<Draft>()
        val seen=HashSet<String>()
        var unknownChars=0L
        read { decision ->
            val case=byId[decision.id]
            // Bound unrelated input without limiting the number of matching decisions.
            if(case==null) {
                unknownChars+=decision.id.length+64L
                require(unknownChars<=32L*1024*1024)
            }
            require(seen.add(case?.id ?: decision.id)) { "Duplicate decision" }
            if(case!=null && eligible(case.item,null)) draft(case,decision)?.let(drafts::add)
        }
        return Result(drafts,seen.size-drafts.size)
    }

    private fun draft(case:Case,decision:Decision):Draft? {
        val note = decision.reason.trim().takeIf { it.isNotBlank() && it.length <= 2048 &&
            it.none { ch -> ch.isISOControl() } } ?: return null
        return when (decision.action) {
            "replace" -> {
                val value = decision.value?.let { TagReviewPolicy.manualValue(case.item.key.field, it) }
                    ?.takeIf { it != case.item.finding.before && it.none { ch -> ch.isISOControl() } } ?: return null
                if(case.item.key.field=="Genre" && !TagAuditGenrePolicy.validAiValue(value)) return null
                Draft(case.item.key, value, "AI suggestion: " + note, solved = true)
            }
            "keep", "uncertain" -> {
                if (decision.value != null) return null
                Draft(case.item.key, null, (if (decision.action == "keep") "AI suggests keeping: " else "AI uncertain: ") + note, solved = decision.action == "keep")
            }
            else -> null
        }
    }
}
