package io.github.alagga.gonesmart

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.util.Date
import java.text.DateFormat

internal object ProviderDashboard {
    const val ACTION = "io.github.alagga.gonesmart.PROVIDER_STATS"
    const val RETRY = "provider_retry"
    private const val KEY = "dashboard"
    private fun prefs(context: Context) = context.getSharedPreferences("gs_provider_health", Context.MODE_PRIVATE)

    fun start(context: Context?, retry: String) {
        ProviderMonitor.restore(context?.let { prefs(it).getString(KEY, null) }, retry)
    }

    fun publish(context: Context?, token: String?) {
        context ?: return
        val data = ProviderMonitor.snapshot()
        prefs(context).edit().putString(KEY, data).apply()
        if (!token.isNullOrEmpty()) context.sendBroadcast(Intent(ACTION)
            .setClassName(BuildConfig.APPLICATION_ID, GoneSmartEventReceiver::class.java.name)
            .putExtra(DetailedMatchHistory.TOKEN_KEY, token).putExtra(KEY, data))
    }

    fun receive(context: Context, intent: Intent) {
        if (!GoneSmartSettingsRepository(context).acceptsDashboard(intent.getStringExtra(DetailedMatchHistory.TOKEN_KEY))) return
        val data = intent.getStringExtra(KEY) ?: return
        if (data.length < 16000) prefs(context).edit().putString(KEY, data).apply()
    }

    fun describe(context: Context, options: GoneSmartOptions): String {
        val policy = RecommendationProviderPolicy.from(options)
        val root = runCatching { JSONObject(prefs(context).getString(KEY, "{}") ?: "{}") }.getOrNull()
        val stamp = root?.optLong("time") ?: 0
        if (stamp == 0L) return "Start Smart Auto-DJ in GMMP. Results appear after a completed pool fill."
        return "Updated " + DateFormat.getDateTimeInstance().format(Date(stamp)) +
            "\nPool results count accepted candidates, not plays. Weights apply to the next fill.\n\n" +
            RecommendationProvider.entries.joinToString("\n\n") { id ->
                val h = ProviderHealth(root?.optJSONObject(id.name) ?: JSONObject())
                val status = if (policy.isEnabled(id)) h.status(System.currentTimeMillis()) else "Off"
                val factor = if (policy.mode == RecommendationMode.SMART) h.factor() else 1.0
                val name = when (id) {
                    RecommendationProvider.RECCOBEATS -> "ReccoBeats"
                    RecommendationProvider.LASTFM -> "Last.fm"
                    RecommendationProvider.LISTENBRAINZ -> "ListenBrainz"
                    else -> id.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
                }
                val timing = if (h.requests > 0) "\n${h.requests} requests · ${h.elapsed / h.requests} ms avg" else ""
                "$name · $status\nWeight %.2f · %d fills · %d errors".format(
                    (policy.weight(id) * factor).coerceIn(0.25, 1.5), h.fills, h.errors) +
                    "\n${h.candidates} suggested · ${h.matches} local · ${h.accepted} accepted · ${h.unique} exclusive$timing"
            }
    }
}
