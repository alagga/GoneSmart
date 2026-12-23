package io.github.alagga.gonesmart

/**
 * User-facing recommendation policy. SMART stays deliberately conservative:
 * every stable provider is enabled and weights remain under GoneSmart's
 * control so defaults can improve without forcing users to retune settings.
 */
enum class RecommendationMode(val preferenceValue: String) {
    SMART("smart"),
    CUSTOM("custom");

    companion object {
        fun fromPreference(value: String?): RecommendationMode =
            entries.firstOrNull { it.preferenceValue == value } ?: SMART
    }
}

enum class PlaylistSizeWeighting(val preferenceValue: String) {
    OFF("off"),
    BALANCED("balanced"),
    STRONG("strong");

    companion object {
        fun fromPreference(value: String?): PlaylistSizeWeighting =
            entries.firstOrNull { it.preferenceValue == value } ?: BALANCED
    }
}

enum class RecommendationVariety(val preferenceValue: String) {
    OFF("off"),
    BALANCED("balanced"),
    HIGH("high");

    companion object {
        fun fromPreference(value: String?): RecommendationVariety =
            entries.firstOrNull { it.preferenceValue == value } ?: BALANCED
    }
}

object RecommendationSourceSelectionPolicy {
    fun canDisable(
        provider: RecommendationProvider,
        options: GoneSmartOptions
    ): Boolean {
        if (!isEnabled(provider, options)) return true

        return RecommendationProvider.entries
            .count { isEnabled(it, options) } > 1
    }

    internal fun isEnabled(
        provider: RecommendationProvider,
        options: GoneSmartOptions
    ): Boolean = when (provider) {
        RecommendationProvider.LISTENBRAINZ -> options.listenBrainzProviderEnabled
        RecommendationProvider.LASTFM -> options.lastFmProviderEnabled
        RecommendationProvider.LOCAL_PLAYLIST -> options.localPlaylistProviderEnabled
        RecommendationProvider.LOCAL_LIBRARY -> options.localLibraryProviderEnabled
        RecommendationProvider.LOCAL_METADATA -> options.localMetadataProviderEnabled
        RecommendationProvider.LOCAL_LISTENING -> options.localListeningProviderEnabled
        RecommendationProvider.LOCAL_AUDIO -> options.localAudioProviderEnabled
        RecommendationProvider.RECCOBEATS -> options.reccoBeatsProviderEnabled
    }
}

data class RecommendationProviderPolicy(
    val mode: RecommendationMode,
    val enabledProviders: Set<RecommendationProvider>,
    val providerWeights: Map<RecommendationProvider, Double>,
    val playlistSizeWeighting: PlaylistSizeWeighting,
    val variety: RecommendationVariety
) {
    internal val attempted = mutableSetOf<RecommendationProvider>()

    // A single deadline covers all seeds, fallback rounds and tag rescue.
    private val deadline by lazy { System.nanoTime() + 5_000_000_000L }
    internal fun remainingNs() = (deadline - System.nanoTime()).coerceAtLeast(0L)

    fun isEnabled(provider: RecommendationProvider): Boolean =
        provider in enabledProviders

    fun weight(provider: RecommendationProvider): Double =
        providerWeights[provider]
            ?.coerceIn(MIN_PROVIDER_WEIGHT, MAX_PROVIDER_WEIGHT)
            ?: 1.0

    companion object {
        const val MIN_PROVIDER_WEIGHT = 0.25
        const val MAX_PROVIDER_WEIGHT = 1.50

        const val SMART_LISTENBRAINZ_WEIGHT = 1.00
        const val SMART_LASTFM_WEIGHT = 0.95
        const val SMART_LOCAL_PLAYLIST_WEIGHT = 1.00
        const val SMART_LOCAL_LIBRARY_WEIGHT = 0.55
        const val SMART_LOCAL_METADATA_WEIGHT = 0.65
        const val SMART_LOCAL_LISTENING_WEIGHT = 0.85
        const val SMART_LOCAL_AUDIO_WEIGHT = 0.70
        const val SMART_RECCOBEATS_WEIGHT = 0.75

        fun defaultWeights(): Map<RecommendationProvider, Double> = mapOf(
            RecommendationProvider.LISTENBRAINZ to SMART_LISTENBRAINZ_WEIGHT,
            RecommendationProvider.LASTFM to SMART_LASTFM_WEIGHT,
            RecommendationProvider.LOCAL_PLAYLIST to SMART_LOCAL_PLAYLIST_WEIGHT,
            RecommendationProvider.LOCAL_LIBRARY to SMART_LOCAL_LIBRARY_WEIGHT,
            RecommendationProvider.LOCAL_METADATA to SMART_LOCAL_METADATA_WEIGHT,
            RecommendationProvider.LOCAL_LISTENING to SMART_LOCAL_LISTENING_WEIGHT,
            RecommendationProvider.LOCAL_AUDIO to SMART_LOCAL_AUDIO_WEIGHT,
            RecommendationProvider.RECCOBEATS to SMART_RECCOBEATS_WEIGHT
        )

        internal fun defaultWeightPreferences(): Map<String, Float> =
            defaultWeights().mapKeys { weightKey(it.key) }.mapValues { it.value.toFloat() }

        internal fun weightKey(provider: RecommendationProvider): String =
            when (provider) {
                RecommendationProvider.LISTENBRAINZ -> GoneSmartSettingsKeys.KEY_PROVIDER_LISTENBRAINZ_WEIGHT
                RecommendationProvider.LASTFM -> GoneSmartSettingsKeys.KEY_PROVIDER_LASTFM_WEIGHT
                RecommendationProvider.LOCAL_PLAYLIST -> GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_PLAYLIST_WEIGHT
                RecommendationProvider.LOCAL_LIBRARY -> GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LIBRARY_WEIGHT
                RecommendationProvider.LOCAL_METADATA -> GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_METADATA_WEIGHT
                RecommendationProvider.LOCAL_LISTENING -> GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_LISTENING_WEIGHT
                RecommendationProvider.LOCAL_AUDIO -> GoneSmartSettingsKeys.KEY_PROVIDER_LOCAL_AUDIO_WEIGHT
                RecommendationProvider.RECCOBEATS -> GoneSmartSettingsKeys.KEY_PROVIDER_RECCOBEATS_WEIGHT
            }

        fun from(options: GoneSmartOptions): RecommendationProviderPolicy {
            if (options.recommendationMode == RecommendationMode.SMART) {
                return RecommendationProviderPolicy(
                    mode = RecommendationMode.SMART,
                    enabledProviders = RecommendationProvider.entries.filterTo(mutableSetOf()) {
                        RecommendationSourceSelectionPolicy.isEnabled(it, options)
                    },
                    providerWeights = defaultWeights(),
                    playlistSizeWeighting = PlaylistSizeWeighting.BALANCED,
                    variety = options.recommendationVariety
                )
            }

            val enabled = buildSet {
                if (options.listenBrainzProviderEnabled) add(RecommendationProvider.LISTENBRAINZ)
                if (options.lastFmProviderEnabled) add(RecommendationProvider.LASTFM)
                if (options.localPlaylistProviderEnabled) add(RecommendationProvider.LOCAL_PLAYLIST)
                if (options.localLibraryProviderEnabled) add(RecommendationProvider.LOCAL_LIBRARY)
                if (options.localMetadataProviderEnabled) add(RecommendationProvider.LOCAL_METADATA)
                if (options.localListeningProviderEnabled) add(RecommendationProvider.LOCAL_LISTENING)
                if (options.localAudioProviderEnabled) add(RecommendationProvider.LOCAL_AUDIO)
                if (options.reccoBeatsProviderEnabled) add(RecommendationProvider.RECCOBEATS)
            }

            return RecommendationProviderPolicy(
                mode = RecommendationMode.CUSTOM,
                enabledProviders = enabled,
                providerWeights = mapOf(
                    RecommendationProvider.LISTENBRAINZ to options.listenBrainzProviderWeight,
                    RecommendationProvider.LASTFM to options.lastFmProviderWeight,
                    RecommendationProvider.LOCAL_PLAYLIST to options.localPlaylistProviderWeight,
                    RecommendationProvider.LOCAL_LIBRARY to options.localLibraryProviderWeight,
                    RecommendationProvider.LOCAL_METADATA to options.localMetadataProviderWeight,
                    RecommendationProvider.LOCAL_LISTENING to options.localListeningProviderWeight,
                    RecommendationProvider.LOCAL_AUDIO to options.localAudioProviderWeight,
                    RecommendationProvider.RECCOBEATS to options.reccoBeatsProviderWeight
                ),
                playlistSizeWeighting = options.playlistSizeWeighting,
                variety = options.recommendationVariety
            )
        }
    }
}
