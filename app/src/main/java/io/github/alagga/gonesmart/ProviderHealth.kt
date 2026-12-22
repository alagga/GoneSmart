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

    fun save(): JSONObject = JSONObject().put("fills", fills).put("requests", requests).put("elapsed", elapsed).put("candidates", candidates)
        .put("matches", matches).put("accepted", accepted).put("unique", unique)
        .put("errors", errors).put("consecutive", consecutive).put("until", until)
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
        recent = (recent + when {
            local == 0 -> '0'
            usable == 0 -> '1'
            exclusive > 0 -> '3'
            else -> '2'
        }).takeLast(20)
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
        if (recent.length < 5) return 1.0
        val evidence = recent.sumOf { when (it) {
            '3' -> 1.0
            '2' -> 0.9
            '1' -> 0.55
            else -> 0.0
        } } / recent.length
        return 1.0 + (evidence - 0.65) * 0.55 * minOf(recent.length / 10.0, 1.0)
    }
}

internal object ProviderMonitor {
    private val states = RecommendationProvider.entries.associateWith { ProviderHealth() }.toMutableMap()
    private var loaded = false
    private var retry = ""

    @Synchronized fun restore(json: String?, requested: String) {
        if (!loaded) {
            val root = runCatching { JSONObject(json ?: "{}") }.getOrNull()
            states.keys.forEach { id ->
                if (id != RecommendationProvider.LOCAL_LISTENING || root?.optInt("listeningVersion") == 2) {
                    root?.optJSONObject(id.name)?.let { states[id] = ProviderHealth(it) }
                }
            }
            retry = root?.optString("retry", "").orEmpty()
            loaded = true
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
        if (available(id)) states.getValue(id).fail(reason, System.currentTimeMillis(), seconds)
    }

    @Synchronized fun success(id: RecommendationProvider) {
        if (available(id)) states.getValue(id).success()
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
        states.forEach { (id, state) -> root.put(id.name, state.save()) }
        return root.toString()
    }

    @Synchronized fun record(attempted: Set<RecommendationProvider>, candidates: List<RecommendationCandidate>,
        local: List<LocalRecommendationMatch>, accepted: List<LocalRecommendationMatch>) {
        fun RecommendationCandidate.sources() = contributions.mapTo(mutableSetOf()) { it.provider }
        val found = candidates.flatMap { it.sources() }.groupingBy { it }.eachCount()
        val matched = local.distinctBy { it.track.id }.flatMap { it.recommendation.sources() }.groupingBy { it }.eachCount()
        val winners = accepted.distinctBy { it.track.id }.map { it.recommendation.sources() }
        attempted.forEach { id ->
            if (available(id)) {
                if (!RecommendationProviderRegistry.require(id).networkRequired) success(id)
                states.getValue(id).sample(found[id] ?: 0, matched[id] ?: 0,
                    winners.count { id in it }, winners.count { it.size == 1 && id in it })
            }
        }
    }
}
