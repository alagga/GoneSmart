package io.github.alagga.gonesmart

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Explicit ordered transport works even when GMMP cannot resolve a companion provider. */
internal object AudioLookup {
    const val ACTION = "io.github.alagga.gonesmart.AUDIO_NEIGHBORS"
    private val reader by lazy { Executors.newSingleThreadExecutor() }

    fun receive(context: Context, intent: Intent, pending: BroadcastReceiver.PendingResult) {
        val settings = GoneSmartSettingsRepository(context)
        if (!settings.acceptsDashboard(intent.getStringExtra(DetailedMatchHistory.TOKEN_KEY)) ||
            !settings.read().localAudioProviderEnabled) {
            pending.finish()
            return
        }
        val seeds = intent.getStringArrayExtra("seeds").orEmpty().take(3)
        reader.execute {
            try {
                val started = System.nanoTime()
                val results = AudioIndex(context).use { it.neighbors(seeds) }
                val reply = Bundle()
                seeds.forEachIndexed { index, path ->
                    val rows = results[path].orEmpty()
                    reply.putStringArray("p$index", rows.map { it.path }.toTypedArray())
                    reply.putDoubleArray("s$index", rows.map { it.score }.toDoubleArray())
                }
                reply.putLong("ms", (System.nanoTime() - started) / 1_000_000)
                pending.setResultExtras(reply)
            } catch (_: Exception) {
                Log.w("GoneSmart", "Audio index unavailable")
            } finally { pending.finish() }
            if (!intent.getBooleanExtra("preview", false)) runCatching { AudioScanWorker.checkForNew(context, intent.getIntExtra("catalogSize", 0)) }
        }
    }

    fun request(context: Context?, token: String?, seeds: List<RecommendationSeed>,
        library: List<GmmpLibraryTrack>, weight: Double, seedWeight: (RecommendationSeed) -> Double): List<RawRecommendationContribution> {
        if (context == null || token.isNullOrBlank()) return emptyList()
        val inputs = seeds.mapNotNull { seed -> seed.track.path?.let { seed to normalize(it) } }.take(3)
        if (inputs.isEmpty()) return emptyList()
        val intent = Intent(ACTION).setClassName(BuildConfig.APPLICATION_ID, GoneSmartEventReceiver::class.java.name)
            .putExtra(DetailedMatchHistory.TOKEN_KEY, token)
            .putExtra("preview", ProviderMonitor.testing())
            .putExtra("catalogSize", library.size)
            .putExtra("seeds", inputs.map { it.second }.toTypedArray())
        val latch = CountDownLatch(1)
        var response: Bundle? = null
        context.sendOrderedBroadcast(intent, null, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                response = getResultExtras(false)
                latch.countDown()
            }
        }, Handler(Looper.getMainLooper()), 0, null, null)
        if (!latch.await(3000, TimeUnit.MILLISECONDS)) {
            Log.w("GoneSmart", "LOCAL AUDIO | lookup deadline 3000 ms")
            return emptyList()
        }
        val reply = response ?: return emptyList()
        if ((inputs.indices).all { reply.getStringArray("p$it").isNullOrEmpty() }) {
            Log.i("GoneSmart", "LOCAL AUDIO | seed unavailable or index empty")
            return emptyList()
        }
        val byPath = library.associateBy { normalize(it.track.path.orEmpty()) }
        val contributions = mutableListOf<RawRecommendationContribution>()
        inputs.forEachIndexed { i, (seed, _) ->
            val scores = reply.getDoubleArray("s$i") ?: return@forEachIndexed
            val paths = reply.getStringArray("p$i") ?: return@forEachIndexed
            for ((rank, path) in paths.withIndex()) {
                val track = byPath[path]?.track ?: continue
                val score = scores.getOrNull(rank) ?: continue
                if (score !in 0.30..1.0 || track.id == seed.track.id) continue
                contributions.add(RawRecommendationContribution(RecommendationProvider.LOCAL_AUDIO, seed,
                    track.artist ?: continue, track.title ?: continue, null, score / (1 + 0.012 * rank),
                    seedWeight(seed), 1.0, weight, track.id))
            }
        }
        Log.i("GoneSmart", "LOCAL AUDIO | seeds=${inputs.size} | matches=${contributions.size} | searchMs=${reply.getLong("ms")}")
        return contributions
    }

    fun normalize(path: String): String = if (path.startsWith("file:"))
        android.net.Uri.parse(path).path ?: path else path
}
