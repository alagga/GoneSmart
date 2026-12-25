package io.github.alagga.gonesmart

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.util.Date
import java.text.DateFormat

internal object ProviderDashboard {
    const val ACTION = "io.github.alagga.gonesmart.PROVIDER_STATS"
    const val WEIGHTS = "provider_weight_reset"
    const val STATS = "provider_stats_reset"
    const val RETRY = "provider_retry"
    private const val KEY = "dashboard"
    private fun prefs(context: Context) = context.getSharedPreferences("gs_provider_health", Context.MODE_PRIVATE)

    fun start(context: Context?, remote: android.content.SharedPreferences?) {
        fun token(key: String) = remote?.getString(key, null).orEmpty()
        ProviderMonitor.restore(context?.let { prefs(it).getString(KEY, null) }, token(RETRY),
            token(WEIGHTS), token(STATS), BuildConfig.GIT_REVISION)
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

    fun latest(context: Context): JSONObject =
        runCatching { JSONObject(prefs(context).getString(KEY, "{}") ?: "{}") }.getOrElse { JSONObject() }

    fun name(id: RecommendationProvider) = when (id) {
        RecommendationProvider.RECCOBEATS -> "ReccoBeats"
        RecommendationProvider.LASTFM -> "Last.fm"
        RecommendationProvider.LISTENBRAINZ -> "ListenBrainz"
        else -> id.name.lowercase(java.util.Locale.ROOT).replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    fun updated(data: JSONObject): String = data.optLong("time").takeIf { it > 0 }?.let {
        "Last pool update · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
    } ?: "Start Smart Auto-DJ in GMMP to collect results."
}
