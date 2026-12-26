package io.github.alagga.gonesmart

import java.nio.ByteBuffer
import java.security.MessageDigest

/** External AI output is untrusted review evidence, never Safe/write authority. */
internal object TagAiReviewPolicy {
    const val REQUEST_SCHEMA = "gonesmart.ai-review.request.v1"
    const val RESPONSE_SCHEMA = "gonesmart.ai-review.response.v1"
    const val MAX_CASES = 2000
    const val MAX_BYTES = 8 * 1024 * 1024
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
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
    data class Decision(val id: String, val action: String, val value: String?, val reason: String)
    data class Draft(val key: TagReviewPolicy.Key, val value: String?, val note: String, val solved: Boolean) {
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

    fun resolve(cases: List<Case>, decisions: List<Decision>): Result {
        require(decisions.size <= MAX_CASES)
        // Reject duplicate responses rather than accepting whichever came last.
        require(decisions.map { it.id }.distinct().size == decisions.size)
        val byId = cases.groupBy { it.id }
        val drafts = decisions.mapNotNull { decision ->
            val case = byId[decision.id]?.singleOrNull()?.takeIf {
                eligible(it.item, null)
            } ?: return@mapNotNull null
            val note = decision.reason.trim().takeIf { it.isNotBlank() && it.length <= 2048 &&
                it.none { ch -> ch.isISOControl() } } ?: return@mapNotNull null
            when (decision.action) {
                "replace" -> {
                    val value = decision.value?.let { TagReviewPolicy.manualValue(case.item.key.field, it) }
                        ?.takeIf { it != case.item.finding.before && it.none { ch -> ch.isISOControl() } } ?: return@mapNotNull null
                    if(case.item.key.field=="Genre" && !TagAuditGenrePolicy.validAiValue(value)) return@mapNotNull null
                    Draft(case.item.key, value, "AI suggestion: " + note, solved = true)
                }
                "keep", "uncertain" -> {
                    if (decision.value != null) return@mapNotNull null
                    Draft(case.item.key, null, (if (decision.action == "keep") "AI suggests keeping: " else "AI uncertain: ") + note, solved = decision.action == "keep")
                }
                else -> null
            }
        }
        return Result(drafts, decisions.size - drafts.size)
    }
}
