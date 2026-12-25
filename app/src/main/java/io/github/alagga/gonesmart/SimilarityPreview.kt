package io.github.alagga.gonesmart

import android.content.*
import android.os.Build
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Request a read-only ranking for one library ID. The reply never targets the sender's package. */
internal object SimilarityPreview {
    const val ACTION = "io.github.alagga.gonesmart.TEST_SIMILARITY"

    fun request(app: Context, song: AudioSong, provider: RecommendationProvider?, allowOnce: RecommendationProvider?): List<String> {
        val settings = GoneSmartSettingsRepository(app)
        val token = settings.previewToken() ?: return listOf("Connect GoneSmart to the framework first.")
        val enabled = RecommendationProviderPolicy.from(settings.read()).enabledProviders
        if (provider != null && RecommendationProviderRegistry.require(provider).networkRequired && provider !in enabled && provider != allowOnce)
            return listOf("Enable ${ProviderDashboard.name(provider)} in Smart DJ to allow sharing track details.")
        val nonce = UUID.randomUUID().toString()
        val latch = CountDownLatch(1)
        var rows = listOf("No response. Open GMMP and retry.")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                rows = intent.getStringArrayExtra("rows")?.take(24) ?: return
                latch.countDown()
            }
        }
        val filter = IntentFilter("$ACTION.$nonce")
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else @Suppress("DEPRECATION") app.registerReceiver(receiver, filter)
        try {
            app.sendBroadcast(Intent(ACTION).setPackage("gonemad.gmmp")
                .putExtra("nonce", nonce).putExtra(DetailedMatchHistory.TOKEN_KEY, token)
                .putExtra("seed", song.id).putExtra("path", song.path)
                .putExtra("source", provider?.name ?: "ALL")
                .putExtra("allowOnce", allowOnce?.takeIf { it == provider }?.name)
                .putExtra("enabled", enabled.map { it.name }.toTypedArray()))
            latch.await(35, TimeUnit.SECONDS)
            return rows
        } finally { app.unregisterReceiver(receiver) }
    }

    fun respond(context: Context, nonce: String, rows: List<String>) {
        context.sendBroadcast(Intent("$ACTION.$nonce").setPackage(BuildConfig.APPLICATION_ID)
            .putExtra("rows", rows.take(24).map { it.take(512) }.toTypedArray()))
    }
}
