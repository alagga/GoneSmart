package io.github.alagga.gonesmart

import org.json.JSONObject

/** A fill is a single sample, independent of how many rescue requests a provider made. */
internal class ProviderHealth(data: JSONObject = JSONObject()) {
    var requests = data.optInt("requests")
    var elapsed = data.optLong("elapsed")
    var fills = data.optInt("fills")
    var candidates = data.optInt("candidates")
    var matches = data.optInt("matches")
    var accepted = data.optInt("accepted")
    var unique = data.optInt("unique")
    var errors = data.optInt("errors")
    var consecutive = data.optInt("consecutive")
    var until = data.optLong("until")
    var error = data.optString("error", "")
    var recent = data.optString("recent", "")

    var learned = data.optString("learned", recent)
    var queued = data.optInt("queued")
    var queueEvidence = data.optInt("queueEvidence")

    fun resetWeights() {
        learned = ""
        queueEvidence = 0
    }

    fun resetStats() {
        requests = 0
        elapsed = 0
        fills = 0
        candidates = 0
        matches = 0
        accepted = 0
        unique = 0
        errors = 0
        queued = 0
        recent = ""
    }

    fun subtract(base: JSONObject?) {
        if (base == null) return
        requests -= base.optInt("requests")
        elapsed -= base.optLong("elapsed")
        fills -= base.optInt("fills")
        candidates -= base.optInt("candidates")
        matches -= base.optInt("matches")
        accepted -= base.optInt("accepted")
        unique -= base.optInt("unique")
        errors -= base.optInt("errors")
        queued -= base.optInt("queued")
    }

    fun save(): JSONObject = JSONObject().put("fills", fills).put("requests", requests).put("elapsed", elapsed).put("candidates", candidates)
        .put("matches", matches).put("accepted", accepted).put("unique", unique)
        .put("errors", errors).put("consecutive", consecutive).put("until", until)
        .put("learned", learned).put("queued", queued).put("queueEvidence", queueEvidence)
        .put("error", error).put("recent", recent)

    fun fail(reason: String, now: Long, retrySeconds: Long = 0) {
        errors++
        consecutive++
        error = reason
        val seconds = when {
            reason.contains("Pro") || reason.contains("key") -> 86400L
            reason.contains("429") -> 60L
            else -> 15L shl consecutive.coerceAtMost(6)
        }
        until = now + maxOf(seconds, retrySeconds.coerceIn(0, 604800)) * 1000
    }

    fun success() {
        consecutive = 0
        until = 0
        error = ""
    }

    fun sample(found: Int, local: Int, usable: Int, exclusive: Int) {
        fills++
        candidates += found
        matches += local
        accepted += usable
        unique += exclusive
        // Bounded rolling window. Avoid a feedback loop from ranking position alone.
        val sample = when {
            local == 0 -> '0'
            usable == 0 -> '1'
            exclusive > 0 -> '3'
            else -> '2'
        }
        recent = (recent + sample).takeLast(20)
        learned = (learned + sample).takeLast(20)
        queueEvidence = (queueEvidence - 1).coerceAtLeast(0)
    }

    fun verifiedAppend() {
        queued++
        queueEvidence = (queueEvidence + 3).coerceAtMost(10)
    }

    private fun remaining(now: Long): String {
        val minutes = (until - now + 59999) / 60000
        return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
    }

    fun status(now: Long): String = when {
        until > now -> "$error · retry in ${remaining(now)}"
        error.isNotEmpty() -> "$error · retry pending"
        recent.length < 5 -> "Collecting data"
        recent.takeLast(5).all { it == '0' } -> "No local matches in 5 fills"
        recent.count { it >= '2' } * 5 <= recent.length -> "Few usable results"
        else -> "Active"
    }

    fun factor(): Double {
        if (learned.length < 5) return 1.0
        val evidence = learned.sumOf { when (it) {
            '3' -> 1.0
            '2' -> 0.78
            '1' -> 0.62
            else -> 0.0
        } } / learned.length
        return 1.0 + (evidence - 0.65) * 0.45 * minOf(learned.length / 10.0, 1.0) + queueEvidence * 0.004
    }
}

internal object ProviderMonitor {
    private val preview = ThreadLocal<Boolean>()
    private val oneShot = ThreadLocal<RecommendationProvider>()
    fun consent() = if (testing()) oneShot.get() else null
    fun permits(id: RecommendationProvider) = consent() == id
    fun <T> withConsent(source: RecommendationProvider?, block: () -> T): T {
        val previous = oneShot.get()
        if (source == null) oneShot.remove() else oneShot.set(source)
        return try { isolated(block) } finally {
            if (previous == null) oneShot.remove() else oneShot.set(previous)
        }
    }
    fun testing() = preview.get() == true
    fun <T> isolated(block: () -> T): T {
        val previous = preview.get()
        preview.set(true)
        return try { block() } finally { if (previous == null) preview.remove() else preview.set(previous) }
    }

    private val states = RecommendationProvider.entries.associateWith { ProviderHealth() }.toMutableMap()
    private var loaded = false
    private var retry = ""

    private var weightReset = ""
    private var statsReset = ""
    private var revision = ""
    private var baseline = JSONObject()
    private var relationships = 0
    private val attribution = linkedMapOf<Long, Set<RecommendationProvider>>()

    @Synchronized fun relationships(count: Int) { relationships = count }

    @Synchronized fun appended(ids: List<Long>) {
        ids.forEach { track -> attribution.remove(track)?.forEach { states.getValue(it).verifiedAppend() } }
    }

    @Synchronized fun restore(json: String?, requested: String, weights: String = "",
        stats: String = "", build: String = "") {
        if (!loaded) {
            val root = runCatching { JSONObject(json ?: "{}") }.getOrNull()
            states.keys.forEach { id ->
                if (id != RecommendationProvider.LOCAL_LISTENING || root?.optInt("listeningVersion") == 2) {
                    root?.optJSONObject(id.name)?.let { states[id] = ProviderHealth(it) }
                }
            }
            retry = root?.optString("retry", "").orEmpty()
            weightReset = root?.optString("weightReset", "").orEmpty()
            statsReset = root?.optString("statsReset", "").orEmpty()
            relationships = root?.optInt("relationships") ?: 0
            revision = root?.optString("revision", "").orEmpty()
            baseline = root?.optJSONObject("baseline") ?: JSONObject()
            loaded = true
        }
        if (revision != build) {
            baseline = JSONObject()
            states.forEach { (id, state) -> baseline.put(id.name, state.save()) }
            revision = build
        }
        if (weights.isNotEmpty() && weights != weightReset) {
            states.values.forEach { it.resetWeights() }
            attribution.clear()
            weightReset = weights
        }
        if (stats.isNotEmpty() && stats != statsReset) {
            states.values.forEach { it.resetStats() }
            baseline = JSONObject()
            statsReset = stats
        }
        if (requested.isNotEmpty() && retry != requested) {
            states.values.filterNot { it.error.contains("429") }.forEach { it.until = 0 }
            retry = requested
        }
    }

    @Synchronized fun reason(id: RecommendationProvider) = states.getValue(id).error

    @Synchronized fun available(id: RecommendationProvider) =
        states.getValue(id).until <= System.currentTimeMillis()

    fun <T> timed(id: RecommendationProvider, request: () -> T): T {
        if (testing()) return request()
        val start = System.nanoTime()
        return try {
            request()
        } finally {
            synchronized(this) {
                val state = states.getValue(id)
                state.requests++
                state.elapsed += (System.nanoTime() - start) / 1_000_000L
            }
        }
    }

    @Synchronized fun fail(id: RecommendationProvider, reason: String, seconds: Long = 0) {
        if (!testing() && available(id)) states.getValue(id).fail(reason, System.currentTimeMillis(), seconds)
    }

    @Synchronized fun success(id: RecommendationProvider) {
        if (!testing() && available(id)) states.getValue(id).success()
    }

    @Synchronized fun adapt(base: RecommendationProviderPolicy): RecommendationProviderPolicy =
        if (base.mode != RecommendationMode.SMART) base else base.copy(
            providerWeights = base.providerWeights.mapValues { (id, weight) ->
                weight * states.getValue(id).factor()
            }
        )

    private val reported = mutableMapOf<RecommendationProvider, String>()
    @Synchronized fun changes(enabled: Set<RecommendationProvider>): List<String> = enabled.mapNotNull { id ->
        val state = states.getValue(id)
        val current = state.error.ifEmpty { state.status(System.currentTimeMillis()) }
        val previous = reported.put(id, current)
        when {
            previous == current || current == "Collecting data" -> null
            current == "Active" && (previous == null || previous == "Collecting data") -> null
            else -> "$id · $current"
        }
    }

    @Synchronized fun snapshot(): String {
        val root = JSONObject().put("listeningVersion", 2).put("retry", retry).put("time", System.currentTimeMillis())
        root.put("weightReset", weightReset).put("statsReset", statsReset).put("revision", revision)
            .put("baseline", baseline).put("relationships", relationships)
        states.forEach { (id, state) -> root.put(id.name, state.save()) }
        return root.toString()
    }

    @Synchronized fun record(attempted: Set<RecommendationProvider>, candidates: List<RecommendationCandidate>,
        local: List<LocalRecommendationMatch>, accepted: List<LocalRecommendationMatch>) {
        fun RecommendationCandidate.sources() = contributions.mapTo(mutableSetOf()) { it.provider }
        val found = candidates.flatMap { it.sources() }.groupingBy { it }.eachCount()
        val matched = local.distinctBy { it.track.id }.flatMap { it.recommendation.sources() }.groupingBy { it }.eachCount()
        val winners = accepted.distinctBy { it.track.id }.map { it.recommendation.sources() }
        accepted.forEach { match ->
            attribution[match.track.id] = match.recommendation.sources()
            if (attribution.size > 256) attribution.remove(attribution.keys.first())
        }
        attempted.forEach { id ->
            if (available(id)) {
                if (!RecommendationProviderRegistry.require(id).networkRequired) success(id)
                states.getValue(id).sample(found[id] ?: 0, matched[id] ?: 0,
                    winners.count { id in it }, winners.count { it.size == 1 && id in it })
            }
        }
    }
}
