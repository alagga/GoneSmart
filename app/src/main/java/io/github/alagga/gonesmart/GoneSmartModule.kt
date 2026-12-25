package io.github.alagga.gonesmart

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.View
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.io.File
import java.lang.ref.WeakReference
import java.util.ArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class GoneSmartModule : XposedModule() {

    companion object {

        private const val TAG =
            "GoneSmart"

        private const val GMMP_PACKAGE =
            "gonemad.gmmp"

        private const val PLAYLIST_BRIDGE_TAG =
            "GoneSmartPlaylistBridge"

        private const val COMPAT_PROBE_REVISION =
            "gmmp421-final-audit"


        // Broad reflection/recycler inventories were needed while 4.2.1
        // was unknown. Keep the machinery for a future compatibility
        // investigation, but do not flood normal accepted-version logs.
        private const val ENABLE_DEEP_COMPAT_DIAGNOSTICS = false
        // r14 retires the deep Playlist/Smart-list inventories: their
        // 4.2.1 adapter/holder/model ownership is device-proven and encoded
        // in semantic resolvers/tests. Keep only still-open boundaries here;
        // the normal runtime surface hooks below remain installed regardless
        // of this diagnostic allow-list.
        private val COMPAT_RELEVANT_RECYCLER_IDS =
            setOf(
                "smartRuleListRecyclerView",
                "queueRecyclerView"
            )

        private const val MAX_COMPAT_RECYCLER_SURFACES =
            64

        private const val MAX_RECORDING_MATCHES_TO_TRY =
            5

        private const val LASTFM_RESULT_LIMIT =
            50

        private const val BROAD_LASTFM_RESULT_LIMIT =
            150

        private const val BROAD_LISTENBRAINZ_MAX_RECORDING_MATCHES =
            8

        private const val BROAD_LISTENBRAINZ_IDENTITIES_TO_USE =
            3

        private const val LISTENBRAINZ_ARTIST_FALLBACK_PENALTY =
            0.72

        private const val SMART_PREPARE_TIMEOUT_SECONDS =
            60L

        private const val TRACK_MIX_SMART_REMAINDER_WAIT_SECONDS =
            60L

        // Track Auto-DJ must never strand playback on the isolated seed while
        // the network recommendation pipeline takes many seconds. Once the
        // seed is isolated, the native Initial Size refill is immediate;
        // recommendation preparation may continue only in the background.

        private const val RECENT_DUPLICATE_HISTORY_LIMIT =
            8

        private const val STARTUP_PREWARM_STATUS_DELAY_MS =
            700L

        private const val STARTUP_PREWARM_MAX_ATTEMPTS =
            20

        private const val STARTUP_PREWARM_RETRY_DELAY_MS =
            400L

        /*
         * Weak local results are worse than waiting online.
         * Build 33's Rock test selected Mood with a score around
         * 0.24 simply because only three local matches existed.
         */
        private const val MIN_POOL_RECOMMENDATION_SCORE =
            0.35

        private const val MIN_POOL_LOCAL_MATCH_SCORE =
            0.90

        private val CUSTOM_NUMBERED_EDIT_SUFFIX_REGEX =
            Regex(
                pattern =
                    """(?i)\s*[\(\[]\s*edit\s*\d*\s*[\)\]]\s*$"""
            )
    }

    @Volatile
    private var options =
        GoneSmartOptions()

    private val compatibilityRecyclerProbeSurfaces =
        java.util.Collections.synchronizedSet(
            mutableSetOf<String>()
        )

    private val compatibilityStaticProbeStarted =
        AtomicBoolean(false)

    private val compatibilityRecyclerSnapshots =
        java.util.Collections.synchronizedSet(
            mutableSetOf<String>()
        )

    private val compatibilityRecyclerHolderSnapshots =
        java.util.Collections.synchronizedSet(
            mutableSetOf<String>()
        )

    private val compatibilityNestedHolderSnapshots =
        java.util.Collections.synchronizedSet(
            mutableSetOf<String>()
        )

    private val compatibilityRuntimeInstanceSnapshots =
        java.util.Collections.synchronizedSet(
            mutableSetOf<String>()
        )

    private val compatibilityRuntimeNestedSnapshots =
        java.util.Collections.synchronizedSet(
            mutableSetOf<String>()
        )

    private var remoteSettingsPreferences:
            SharedPreferences? =
        null

    private val remoteSettingsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->

            val previous =
                options

            options =
                GoneSmartOptions.fromPreferences(
                    preferences
                )

            if (
                key == GoneSmartSettingsKeys.KEY_PLAYLIST_FOLDERS ||

                    key == GoneSmartSettingsKeys.KEY_GROUP_EXTERNAL_PLAYLISTS ||
                    key == GoneSmartSettingsKeys.KEY_GROUP_ROOT_PLAYLISTS
            ) {
                val next = options
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    playlistFolderPreview.setOptions(
                        next.playlistFoldersEnabled,
                        next.groupExternalPlaylists,
                        next.groupRootPlaylists
                    )
                    playlistNavigationBadgeController.setOptions(
                        next.playlistFoldersEnabled,
                        next.smartPlaylistFoldersEnabled
                    )
                }
            }
            if (
                key == GoneSmartSettingsKeys.KEY_SMART_PLAYLIST_FOLDERS ||
                key == GoneSmartSettingsKeys.KEY_SMART_MULTI_PLAYLIST ||
                key == GoneSmartSettingsKeys.KEY_SMART_GROUP_ROOT_PLAYLISTS
            ) {
                val next = options
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    smartPlaylistFolderController.setOptions(
                        next.smartPlaylistFoldersEnabled,
                        next.smartGroupRootPlaylists,
                        next.smartMultiPlaylistEnabled
                    )
                    playlistFolderPreview.setSmartFolderBadgeEnabled(
                        next.smartPlaylistFoldersEnabled
                    )
                    playlistNavigationBadgeController.setOptions(
                        next.playlistFoldersEnabled,
                        next.smartPlaylistFoldersEnabled
                    )
                }
            }

            val uiToggle = when (key) {
                GoneSmartSettingsKeys.KEY_PLAYLIST_FOLDERS ->
                    "Playlist folders" to
                        (previous.playlistFoldersEnabled to options.playlistFoldersEnabled)
                GoneSmartSettingsKeys.KEY_GROUP_EXTERNAL_PLAYLISTS ->
                    "Group external playlists" to
                        (previous.groupExternalPlaylists to options.groupExternalPlaylists)
                GoneSmartSettingsKeys.KEY_GROUP_ROOT_PLAYLISTS ->
                    "Group root playlists" to
                        (previous.groupRootPlaylists to options.groupRootPlaylists)
                GoneSmartSettingsKeys.KEY_SMART_PLAYLIST_FOLDERS ->
                    "Smart-Playlist folders" to
                        (previous.smartPlaylistFoldersEnabled to
                            options.smartPlaylistFoldersEnabled)
                GoneSmartSettingsKeys.KEY_PLAYLIST_BRIDGE ->
                    "Playlist Link" to
                        (previous.playlistBridgeEnabled to options.playlistBridgeEnabled)
                GoneSmartSettingsKeys.KEY_SMART_MULTI_PLAYLIST ->
                    "Smart-Playlist multi-selection" to
                        (previous.smartMultiPlaylistEnabled to
                            options.smartMultiPlaylistEnabled)
                GoneSmartSettingsKeys.KEY_SMART_GROUP_ROOT_PLAYLISTS ->
                    "Group root Smart-Playlists" to
                        (previous.smartGroupRootPlaylists to
                            options.smartGroupRootPlaylists)
                else -> null
            }
            uiToggle?.let { (label, state) ->
                if (state.first != state.second) {
                    runtimeReporter.reportEvent(
                        GoneSmartRuntimeContract.CATEGORY_UI,
                        "$label ${if (state.second) "enabled." else "disabled."}"
                    )
                }
            }

            if (key == GoneSmartSettingsKeys.KEY_PLAYLIST_BRIDGE) {
                playlistBridgeController.setEnabled(options.playlistBridgeEnabled)
            }

            if (key == GoneSmartSettingsKeys.KEY_MULTI_PLAYLIST) {
                playlistController.setEnabled(options.multiPlaylistEnabled)
                if (previous.multiPlaylistEnabled != options.multiPlaylistEnabled) {
                    runtimeReporter.reportEvent(
                        GoneSmartRuntimeContract.CATEGORY_UI,
                        "Playlist multi-selection " +
                            if (options.multiPlaylistEnabled) "enabled." else "disabled."
                    )
                }
            }
            if (key == GoneSmartSettingsKeys.KEY_TRACK_MIX) {
                trackMixController.setEnabled(options.trackMixEnabled)
                if (previous.trackMixEnabled != options.trackMixEnabled) {
                    runtimeReporter.reportEvent(
                        GoneSmartRuntimeContract.CATEGORY_UI,
                        if (options.trackMixEnabled)
                            "Track Mix enabled." else "Track Mix disabled."
                    )
                }
            }
            if (key == GoneSmartSettingsKeys.KEY_FLIP_QUEUE) {
                queueFlipController.setEnabled(options.flipQueueEnabled)
                if (previous.flipQueueEnabled != options.flipQueueEnabled) {
                    runtimeReporter.reportEvent(
                        GoneSmartRuntimeContract.CATEGORY_UI,
                        "Flip queue / Play flipped " +
                            if (options.flipQueueEnabled) "enabled." else "disabled."
                    )
                }
            }

            if (
                key != GoneSmartSettingsKeys.KEY_SHOW_STATUS_MESSAGES &&
                key != GoneSmartSettingsKeys.KEY_DETAILED_MATCH_HISTORY &&
                key != ProviderDashboard.STATS &&
                key != ProviderDashboard.WEIGHTS &&
                key != GoneSmartSettingsKeys.KEY_MULTI_PLAYLIST &&
                key != GoneSmartSettingsKeys.KEY_PLAYLIST_FOLDERS &&
                key != GoneSmartSettingsKeys.KEY_SMART_PLAYLIST_FOLDERS &&
                key != GoneSmartSettingsKeys.KEY_SMART_MULTI_PLAYLIST &&
                key != GoneSmartSettingsKeys.KEY_PLAYLIST_BRIDGE &&
                key != GoneSmartSettingsKeys.KEY_SMART_GROUP_ROOT_PLAYLISTS &&
                key != GoneSmartSettingsKeys.KEY_GROUP_EXTERNAL_PLAYLISTS &&
                key != GoneSmartSettingsKeys.KEY_GROUP_ROOT_PLAYLISTS &&
                key != GoneSmartSettingsKeys.KEY_FLIP_QUEUE &&
                key != GoneSmartSettingsKeys.KEY_TRACK_MIX &&
                // Persisting Track Mix's already-active Smart DJ switch
                // must not discard its first live recommendation pool.
                !(key == GoneSmartSettingsKeys.KEY_ENABLED &&
                    previous.enabled == options.enabled)
            ) {

                pipelineGeneration
                    .incrementAndGet()

                recommendationPool
                    .reset(
                        newSessionId = -1L,
                        newTargetSize = 1
                    )
            }

            if (
                previous.enabled &&
                !options.enabled
            ) {

                playerBadgeController
                    .setMode(
                        PlayerAutoDjBadgeController.Mode.NONE
                    )

                runtimeReporter.report(
                    mode = GoneSmartRuntimeContract.MODE_NONE,
                    message = "GoneSmart disabled. GMMP Auto-DJ is selecting tracks normally.",
                    appendEvent = true
                )

            } else if (
                options.enabled
            ) {

                updatePlayerBadgeReadiness(
                    appendRuntimeEvent =
                        !previous.enabled
                )
            }

            Log.i(
                TAG,
                "GoneSmart settings updated | key=$key | options=$options"
            )
        }

    private val queueReader =
        GmmpQueueReader()

    private val queueSessionTracker =
        QueueSessionTracker()

    private val seedSelector =
        SeedSelector(
            historyLimit = 3,
            upcomingLimit = 2,
            maxTotalSeeds = 5
        )

    private val listenBrainzClient =
        ListenBrainzClient { options.listenBrainzProviderEnabled || ProviderMonitor.permits(RecommendationProvider.LISTENBRAINZ) }

    private val lastFmClient =
        LastFmClient(
            apiKey =
                BuildConfig.LASTFM_API_KEY,
            permitted = { options.lastFmProviderEnabled || ProviderMonitor.permits(RecommendationProvider.LASTFM) }
        )

    private val artistCatalog =
        GmmpArtistCatalog()

    private val trackInputResolver =
        TrackInputResolver()

    private val metadataNormalizer =
        TrackMetadataNormalizer(
            knownAmpersandArtistsProvider = {

                artistCatalog
                    .getKnownAmpersandArtists()
            }
        )

    private val matchSelector =
        ListenBrainzMatchSelector(
            metadataNormalizer =
                metadataNormalizer
        )

    private val recommendationAggregator =
        RecommendationAggregator(
            metadataNormalizer =
                metadataNormalizer
        )

    private val gmmpLibraryReader =
        GmmpLibraryReader()

    // Wrapped observes an existing GMMP library read boundary only. It never
    // changes queue/playback state and runs independently of Smart DJ's switch.
    private val wrappedCaptureExecutor =
        Executors.newSingleThreadExecutor { work ->
            Thread(work, "GoneSmart-Wrapped").apply { isDaemon = true }
        }
    private val tagAuditExecutor = Executors.newSingleThreadExecutor { work ->
        Thread(work, "GoneSmart-TagAudit").apply { isDaemon = true }
    }
    private val wrappedCaptureBusy = AtomicBoolean(false)
    @Volatile private var wrappedAttemptMonth: String? = null
    @Volatile private var wrappedSuccessfulMonth: String? = null
    @Volatile private var wrappedAttemptElapsedMs = 0L
    private val wrappedMonthHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var wrappedBoundaryTask: Runnable? = null
    private var wrappedBoundaryKey: String? = null
    private val wrappedRequestAction =
        "io.github.alagga.gonesmart.action.REQUEST_WRAPPED_SNAPSHOT"
    private val wrappedRequestRegistered = AtomicBoolean(false)

    /*
     * The companion must be able to request a missing initial snapshot even
     * when GMMP's qr constructor ran long before the Wrapped screen opened.
     * This observer is only registered inside the running GMMP process; it
     * has no playback hook, polling loop or background Android service.
     * Incoming requests never mutate GMMP or return its library to callers.
     */
    private val wrappedRequestReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == SimilarityPreview.ACTION) {
                previewRequest(context, intent)
                return
            }
            if (intent.action == TagAuditLiveLibrary.REQUEST) {
                TagAuditLiveLibrary.dispatch(context, intent, trackMixAutoDj?.get(), tagAuditExecutor) {
                    trackMixAutoDj?.get()?.let(::readQueueContext)
                }
                return
            }
            if (intent.action != wrappedRequestAction) return
            val autoDj = trackMixAutoDj?.get()
            if (autoDj != null) {
                Log.i("GoneSmartWrapped", "Wrapped on-demand request | native reader available")
                maybeCaptureWrapped(autoDj, userRequested = true)
            } else {
                Log.w("GoneSmartWrapped", "Wrapped on-demand request deferred | native reader not ready")
                wrappedCaptureRequested = true
            }
        }
    }

    @Volatile private var wrappedCaptureRequested = false

    private fun ensureWrappedRequestReceiver(context: Context) {
        if (!wrappedRequestRegistered.compareAndSet(false, true)) return
        runCatching {
            val filter = IntentFilter(wrappedRequestAction).apply {
                addAction(TagAuditLiveLibrary.REQUEST)
                addAction(SimilarityPreview.ACTION)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(
                    wrappedRequestReceiver, filter, Context.RECEIVER_EXPORTED
                )
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(wrappedRequestReceiver, filter)
            }
            Log.i("GoneSmartWrapped", "Wrapped request receiver ready")
        }.onFailure {
            wrappedRequestRegistered.set(false)
            Log.w("GoneSmartWrapped", "Wrapped request receiver unavailable", it)
        }
    }

    /**
     * Runs only while the existing GMMP process is alive. This is not an
     * alarm/background service: if Android suspends GMMP or the phone is off,
     * the next observed runtime will capture with its real (possibly late)
     * timestamp, never a fabricated month-end boundary.
     */
    private fun scheduleWrappedBoundary(autoDjInstance: Any) {
        val zone = java.time.ZoneId.systemDefault()
        val next = java.time.YearMonth.now(zone).plusMonths(1)
        val key = next.toString()
        synchronized(this) {
            if (wrappedBoundaryKey == key) return
            wrappedBoundaryTask?.let(wrappedMonthHandler::removeCallbacks)
            val weak = WeakReference(autoDjInstance)
            val due = next.atDay(1).atStartOfDay(zone).toInstant()
                .toEpochMilli() + 2_000L
            val delay = (due - System.currentTimeMillis()).coerceAtLeast(1_000L)
            val task = Runnable {
                synchronized(this) {
                    wrappedBoundaryTask = null
                    wrappedBoundaryKey = null
                }
                weak.get()?.let {
                    maybeCaptureWrapped(it)
                    scheduleWrappedBoundary(it)
                }
            }
            wrappedBoundaryKey = key
            wrappedBoundaryTask = task
            wrappedMonthHandler.postDelayed(task, delay)
        }
    }

    private fun maybeCaptureWrapped(
        autoDjInstance: Any,
        userRequested: Boolean = false
    ) {
        val month = WrappedSnapshotPolicy.monthKey(System.currentTimeMillis())
        if (wrappedSuccessfulMonth == month && !userRequested) return
        val now = SystemClock.elapsedRealtime()
        // Manual recap opens must not be blocked by the old 20-minute
        // startup-failure gate; debounce repeated opens for 12 seconds.
        val cooldown = if (userRequested) 12_000L else 5L * 60_000L
        if (wrappedAttemptMonth == month &&
            now - wrappedAttemptElapsedMs < cooldown
        ) return
        if (!wrappedCaptureBusy.compareAndSet(false, true)) return
        wrappedCaptureRequested = false
        wrappedAttemptMonth = month
        wrappedAttemptElapsedMs = now
        Log.i("GoneSmartWrapped", "Wrapped collection started | reason=" +
            if (userRequested) "recap-open" else "monthly")
        wrappedCaptureExecutor.execute {
            try {
                val app = gmmpAppContext ?: return@execute
                // The native Room DB can still be initializing when qr appears.
                repeat(5) { attempt ->
                    if (WrappedSnapshotCollector.collect(app, autoDjInstance)) {
                        wrappedSuccessfulMonth = WrappedSnapshotPolicy.monthKey(
                            System.currentTimeMillis()
                        )
                        return@execute
                    }
                    if (attempt < 4) Thread.sleep(1_000L)
                }
            } catch (failure: Throwable) {
                Log.w("GoneSmartWrapped", "Monthly snapshot deferred", failure)
            } finally {
                wrappedCaptureBusy.set(false)
            }
        }
    }

    private val localPlaylistAffinityProvider =
        LocalPlaylistAffinityProvider()

    private val discoveryClient = DiscoveryClient(permitted = { id ->
        RecommendationProviderPolicy.from(options).isEnabled(id) || ProviderMonitor.permits(id)
    })
    private val localDiscovery = LocalDiscovery()
    private val localLibraryAffinityProvider = LocalLibraryAffinityProvider()

    private val localArtistSignalExpander =
        LocalArtistSignalExpander()

    private val localLibraryMatcher =
        LocalLibraryMatcher(
            metadataNormalizer =
                metadataNormalizer,

            trackInputResolver =
                trackInputResolver
        )

    private val localArtistFallbackMatcher =
        LocalArtistFallbackMatcher()

    private val trackFamilyKeyBuilder =
        TrackFamilyKeyBuilder(
            metadataNormalizer =
                metadataNormalizer,

            trackInputResolver =
                trackInputResolver
        )

    private val localPreferenceRanker =
        LocalPreferenceRanker(
            trackFamilyKeyBuilder =
                trackFamilyKeyBuilder
        )

    private val networkStateReader =
        NetworkStateReader()

    private val gmmpAutoDjSettingsReader =
        GmmpAutoDjSettingsReader()

    private val statusNotifier =
        GoneSmartStatusNotifier()

    private val runtimeReporter =
        GoneSmartRuntimeReporter()

    private val playerBadgeController =
        PlayerAutoDjBadgeController()

    private val playlistController =
        PlaylistMultiSelectController()

    private val playlistFolderPreview =
        PlaylistFolderPreviewController(playlistController)

    private val playlistNavigationBadgeController =
        PlaylistNavigationBadgeController()

    private val smartPlaylistFolderController =
        SmartPlaylistFolderController(playlistController, playlistFolderPreview)

    private val smartPlaylistSaveRedirectDepth =
        ThreadLocal.withInitial { 0 }

    private val smartPlaylistSaveHookKeys =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private val zeroPoolSourceBatchHookKeys =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private val zeroPoolSourceBatchBindings =
        java.util.Collections.synchronizedMap(
            java.util.WeakHashMap<Any, GmmpQueueSourceBatchBinding>()
        )

    private val nativePlaylistDestinationScope =
        NativePlaylistDestinationScope()

    private val playlistBridgeController =
        PlaylistBridgeController(
            libraryPathIndexProvider = {
                gmmpLibraryReader.cachedPathIndexSnapshot()
            }
        )

    private val playlistBridgeSmartChooserTitleDepth =
        ThreadLocal.withInitial { 0 }

    private val playlistBridgeRuleBindHookKeys =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private val queueFlipController = QueueFlipController()

    // Track Mix is always available from single-song context menus,
    // even while Smart DJ is disabled. Clicking it explicitly enables
    // Smart DJ and uses GMMP's documented native Auto-DJ command.
    private val trackMixController = TrackMixController(
        enableSmartDj = { context -> enableSmartDjForTrackMix(context) },
        requestNativeRefill = { autoDj, count ->
            requestNativeTrackMixRefill(autoDj, count)
        },
        nativePositionWriterProvider = { autoDj ->
            queueFlipController.verifiedPositionWriter(autoDj)
        },
        nativeTrackMixPositionWriterProvider = { autoDj, currentQueuePosition ->
            queueFlipController.trackMixPositionWriter(
                autoDj,
                currentQueuePosition
            )
        },
        resolvePrePlayTarget = { autoDj, roots ->
            resolveTrackMixPrePlayTarget(autoDj, roots)
        },
        preparePrePlaySmartPool = { autoDj, track, count ->
            prepareTrackMixPrePlaySmartPool(autoDj, track, count)
        },
        adoptNativeRefillSession = { autoDj, preparedSession, seedId, entryId ->
            adoptTrackMixNativeRefillSession(autoDj, preparedSession, seedId, entryId)
        },
        refreshInitialNextSource = { autoDj, service, expectedEntry ->
            refreshTrackMixNativeNextSource(autoDj, service, expectedEntry)
        },
        allowNativeFallback = {
            options.fallbackToNativeAutoDjWhenNoSuitableTracks
        },
        ensureZeroPoolSourceBatchHooks = { autoDj ->
            installZeroPoolSourceBatchHooks(autoDj)
        },
        resetRecommendationSession = { autoDj, selectedTrackId, selectedEntryId ->
            resetTrackMixRecommendationSession(
                autoDjInstance = autoDj,
                selectedTrackId = selectedTrackId,
                selectedEntryId = selectedEntryId
            )
        }
    )

    private fun adoptTrackMixNativeRefillSession(
        autoDj: Any,
        preparedSessionId: Long,
        seedTrackId: Long,
        seedEntryId: Long
    ): Long? = runCatching {
        // PLAY_FILE / manual queue updates can leave GMMP 4.2.1's
        // structural CURRENT marker ambiguous. Use the verified hint.
        val context = readQueueContext(autoDj)
            ?: error("Native file Track Mix has no verified queue")
        check(context.items.any { it.track.id == seedTrackId &&
            it.queueEntryId == seedEntryId }) {
            "Native file Track Mix lost its original queue entry"
        }
        val session = queueSessionTracker.forceNewSession(
            context, "native-file Track Mix seed"
        )
        val sizing = gmmpAutoDjSettingsReader.calculatePoolSizing(
            gmmpAutoDjSettingsReader.read()
        )
        check(recommendationPool.rebindPreparedSession(
            expectedSessionId = preparedSessionId,
            newSessionId = session.sessionId,
            newTargetSize = sizing.targetSize
        )) { "Native file Track Mix prepared recommendation pool changed" }
        Log.i(TAG, "MIX NATIVE FILE SESSION | prepared=$preparedSessionId | " +
            "session=${session.sessionId} | retained=true | " +
            "currentResolver=${context.currentResolutionSource}")
        session.sessionId
    }.onFailure {
        Log.e(TAG, "MIX NATIVE FILE SESSION | verified=false", it)
    }.getOrNull()

    private fun resetTrackMixRecommendationSession(
        autoDjInstance: Any,
        selectedTrackId: Long,
        selectedEntryId: Long
    ): Boolean = runCatching {
        val context = queueReader.read(
            autoDjInstance,
            currentQueueEntryIdHint = selectedEntryId
        ) ?: error("Track Mix queue context unavailable for session reset")
        val current = context.currentItem
            ?: error("Track Mix Current unavailable for session reset")
        check(
            context.items.size == 1 &&
                current.queueEntryId == selectedEntryId &&
                current.track.id == selectedTrackId &&
                current.queuePosition == 1 &&
                context.currentQueuePosition == 1
        ) {
            "Track Mix session reset requires one verified position-1 Current seed"
        }

        val session = queueSessionTracker.forceNewSession(
            context = context,
            reason = "explicit Track Auto-DJ seed"
        )
        val settings = gmmpAutoDjSettingsReader.read()
        val sizing = gmmpAutoDjSettingsReader.calculatePoolSizing(settings)
        resetRecommendationPoolForSession(session, sizing)
        Log.i(
            TAG,
            "TRACK MIX SESSION RESET | session=${session.sessionId} | " +
                "seed=$selectedTrackId | entry=$selectedEntryId | " +
                "anchors=${session.userAnchorTracks.map { it.id }} | verified=true"
        )
        true
    }.onFailure {
        Log.e(TAG, "TRACK MIX SESSION RESET | verified=false", it)
    }.getOrDefault(false)

    private fun installZeroPoolSourceBatchHooks(autoDj: Any): Boolean =
        runCatching {
            val binding = GmmpQueueMutationBridge(
                autoDj = autoDj,
                verifiedPositionWriter = queueFlipController.verifiedPositionWriter(autoDj)
            ).sourceBatchBinding()
            synchronized(zeroPoolSourceBatchBindings) {
                zeroPoolSourceBatchBindings[binding.dao] = binding
            }
            val methods = GmmpReflectionPolicy.concreteMethods(binding.dao.javaClass)
                .filter { method ->
                    !java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                        method.parameterCount == 1 &&
                        method.returnType == Void.TYPE &&
                        (java.util.List::class.java.isAssignableFrom(
                            method.parameterTypes[0]
                        ) || method.parameterTypes[0].isArray)
                }
                .distinctBy { method ->
                    method.declaringClass.name + "|" + method.name + "|" +
                        method.parameterTypes[0].name
                }
            check(methods.isNotEmpty()) {
                "Verified Queue DAO exposes no concrete batch mutation methods"
            }

            methods.forEach { method ->
                val key = method.declaringClass.name + "|" + method.name + "|" +
                    method.parameterTypes[0].name
                if (zeroPoolSourceBatchHookKeys.add(key)) {
                    method.isAccessible = true
                    try {
                        hook(method).intercept { chain ->
                            val receiver = chain.getThisObject()
                            val liveBinding = synchronized(zeroPoolSourceBatchBindings) {
                                zeroPoolSourceBatchBindings.values.firstOrNull { candidate ->
                                    candidate.dao === receiver
                                }
                            }
                            if (liveBinding != null) {
                                trackMixController.guardZeroPoolSourceBatchBeforeOriginal(
                                    binding = liveBinding,
                                    method = method,
                                    payload = chain.getArg(0)
                                )
                            }
                            chain.proceed()
                        }
                    } catch (failure: Throwable) {
                        zeroPoolSourceBatchHookKeys.remove(key)
                        throw failure
                    }
                }
            }
            Log.i(
                "GoneSmartTrackMix",
                "MIX ZERO-POOL SOURCE BATCH HOOKS | ready=true | dao=" +
                    binding.dao.javaClass.name + " | methods=" +
                    methods.joinToString(",") {
                        it.declaringClass.name + "." + it.name +
                            "(" + it.parameterTypes[0].name + ")"
                    }
            )
            true
        }.onFailure {
            Log.e(
                "GoneSmartTrackMix",
                "MIX ZERO-POOL SOURCE BATCH HOOKS | ready=false; fail closed",
                it
            )
        }.getOrDefault(false)

    @Volatile
    private var trackMixAutoDj: WeakReference<Any>? = null

    private val trackMixPrePlayTargetResolver = TrackMixPrePlayTargetResolver()
    private val trackMixBootstrapSessionIds = AtomicLong(-1_000_000L)

    private data class TrackMixBootstrapSelectionWindow(
        val sessionId: Long,
        val trackIds: List<Long>,
        val appliedTrackIds: MutableList<Long> = arrayListOf()
    )

    private val trackMixBootstrapSelectionWindow =
        ThreadLocal<TrackMixBootstrapSelectionWindow?>()

    private val recommendationPool =
        SessionRecommendationPool()

    private val autoDjSelectionWindow =
        ThreadLocal<SelectionWindowContext?>()

    private val autoDjRefillSingleFlight =
        AutoDjRefillSingleFlight()

    // A missing host Context always disables synthetic playback continuation.
    @Volatile private var gmmpAppContext: Context? = null

    /*
     * Keep one overall pool-fill pipeline per session so queue state and
     * recommendation aggregation stay deterministic. Independent network
     * providers are parallelized inside that pipeline; provider priority is a
     * ranking weight, never an artificial request-order delay.
     */
    private val pipelineExecutor =
        Executors.newSingleThreadExecutor()

    // Native refill may occur inside the playback transition. Do not wait
    // for a cold recommendation pool on that GMMP call stack.
    private val deferredAutoDjExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "GoneSmart-DeferredAutoDJ").apply { isDaemon = true }
        }

    // Passive playback diagnostics only at a verified queue-tail transition.
    // Never poll providers, seek, skip, start audio or alter native queue.
    private val audioTransitionProbeExecutor =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "GoneSmart-AudioProbe").apply { isDaemon = true }
        }
    private val audioTransitionProbeLock = Any()
    private var lastAudioTransitionProbeKey: String? = null

    private data class DeferredAutoDjRefill(
        val autoDj: Any,
        val sessionId: Long,
        val currentEntryId: Long,
        val originalEntryIds: Set<Long>,
        val hadNoUpcomingAtRequest: Boolean,
        val poolFill: Future<Boolean>,
        val scheduledAt: Long,
        var requestedTracks: Int,
        var waiter: Future<*>? = null,
        var replayNextPresses: Int = 0,
        var nextCommandContext: Context? = null,
        val endedQueueCurrentEntryId: Long? = null,
        var nativeRefillStarted: Boolean = false,
        var observedNullNextSource: Boolean = false,
        var nativeNextSourceRecovered: Boolean = false,
        var nativeSourceService: WeakReference<Any>? = null
    )

    private val deferredAutoDjLock = Any()
    private var pendingDeferredAutoDjRefill: DeferredAutoDjRefill? = null
    private val nativeNextCommandScope = ThreadLocal.withInitial { false }
    private val nativeNextCommandAtQueueEnd = ThreadLocal.withInitial { false }
    private val performingDeferredAutoDjRefill = ThreadLocal.withInitial { false }
    private val performingNextSourceRefresh = ThreadLocal.withInitial { false }
    private data class NativeNextSourceWindow(
        val refill: DeferredAutoDjRefill?,
        val phase: String,
        var nullSourceObserved: Boolean = false,
        var nonNullSourceObserved: Boolean = false
    )
    private data class NextSourceRefreshCapture(
        val sawNull: Boolean,
        val nativeRecovered: Boolean,
        val service: Any?,
        val pendingManualNext: Int
    )
    private val nativeNextSourceWindow = ThreadLocal<NativeNextSourceWindow?>()
    @Volatile private var verifiedNativeNextSourceRefresh: Method? = null
    // Shape discovery alone is not authority for source mutation.
    // Learn the exact setter relationship from a natural GMMP callback.
    @Volatile private var nativeNextSourceBoundaryObserved = false
    // Captured only after the accepted GMMP native refill boundary is hooked.
    // The delayed worker must never resolve a second, independently guessed writer.
    @Volatile private var verifiedNativeAutoDjRefill: Method? = null

    private val providerExecutor =
        Executors.newFixedThreadPool(3) { runnable ->
            Thread(runnable, "GoneSmart-Provider").apply { isDaemon = true }
        }

    private val startupExecutor =
        Executors.newSingleThreadExecutor()

    private val compatibilityExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "GoneSmart-Compat").apply { isDaemon = true }
        }

    private val poolFillLock =
        Any()

    @Volatile
    private var activePoolFillFuture:
            Future<Boolean>? =
        null

    @Volatile
    private var activePoolFillSessionId =
        -1L

    private val pipelineGeneration =
        AtomicLong(
            0L
        )

    private val startupPrewarmStarted =
        AtomicBoolean(
            false
        )

    private val startupPrewarmRunning =
        AtomicBoolean(
            false
        )

    private val shownSessionNotices =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<String>()

    override fun onModuleLoaded(
        param: ModuleLoadedParam
    ) {

        Log.i(
            TAG,
            "GoneSmart module loaded"
        )

        log(
            Log.INFO,
            TAG,
            "GoneSmart module loaded"
        )
    }

    override fun onPackageReady(
        param: PackageReadyParam
    ) {

        if (
            !param.isFirstPackage
        ) {

            return
        }

        if (
            param.packageName !=
            GMMP_PACKAGE
        ) {

            return
        }

        // PackageReady runs during GMMP's ClassLoader creation, before its
        // Application is attached. Capture the process Context even if the
        // player service starts and plays music without opening MainActivity.
        // The older onResume-only capture missed that headless case (R85).
        runCatching {
            installGmmpApplicationContextHook()
        }.onFailure { error ->
            Log.w(TAG, "GMMP APP CONTEXT | Application.attach hook unavailable", error)
        }

        initializeRemoteSettings()
        trackMixController.setEnabled(options.trackMixEnabled)

        Log.i(
            TAG,
            "GoneSmart v${BuildConfig.VERSION_NAME} injected into GoneMAD Music Player"
        )

        Log.i(
            "GoneSmartCompat",
            "GMMP COMPAT PROBE | revision=$COMPAT_PROBE_REVISION" +
                " | moduleVersion=${BuildConfig.VERSION_NAME}" +
                " | git=${BuildConfig.GIT_REVISION}" +
                " | buildDebug=${BuildConfig.DEBUG}"
        )
        compatibilityExecutor.execute {
            if (ENABLE_DEEP_COMPAT_DIAGNOSTICS) {
                logCompatibilityStaticInventory(param.classLoader)
            }
            logCompatibilitySelfTest(param.classLoader)
        }

        runtimeReporter.report(
            mode = GoneSmartRuntimeContract.MODE_NONE,
            message = "GoneSmart v${BuildConfig.VERSION_NAME} loaded in GoneMAD Music Player.",
            appendEvent = true
        )

        Log.i(
            TAG,
            "Last.fm configured = " +
                lastFmClient.isConfigured()
        )

        Log.i(
            TAG,
            "GoneSmart options = $options"
        )

        log(
            Log.INFO,
            TAG,
            "GoneSmart v${BuildConfig.VERSION_NAME} injected into GoneMAD Music Player"
        )

        try {

            var smartDjCoreHooksHealthy = true

            runCatching {
                installAutoDjRefillHook(
                    param
                )
            }.onFailure { refillHookError ->
                smartDjCoreHooksHealthy = false
                Log.w(
                    TAG,
                    "Auto-DJ refill hook unavailable; continuing with independent GoneSmart features",
                    refillHookError
                )
                runtimeReporter.report(
                    mode = GoneSmartRuntimeContract.MODE_FALLBACK,
                    message = "GoneSmart Smart DJ refill hook is unavailable for this GMMP build. Independent UI features can still load.",
                    appendEvent = true
                )
            }

            runCatching {
                installAutoDjSelectionHook(
                    param
                )
            }.onFailure { selectionHookError ->
                smartDjCoreHooksHealthy = false
                Log.w(
                    TAG,
                    "Auto-DJ selection hook unavailable; continuing with independent GoneSmart features",
                    selectionHookError
                )
                runtimeReporter.report(
                    mode = GoneSmartRuntimeContract.MODE_FALLBACK,
                    message = "GoneSmart Smart DJ selection hook is unavailable for this GMMP build. Independent UI features can still load.",
                    appendEvent = true
                )
            }

            runCatching {
                installDeferredAutoDjNextHook(param)
            }.onFailure { error ->
                Log.w(TAG, "SMART DJ DEFERRED NEXT | native click observer unavailable", error)
            }

            runCatching {
                installNativeNextSourceRefreshHook(param)
            }.onFailure { error ->
                Log.w(TAG, "SMART DJ NEXT SOURCE REFRESH | native source hook unavailable", error)
            }

            try {

                installPlayerBadgeHook(
                    param
                )

            } catch (playerBadgeHookError: Throwable) {

                Log.w(
                    TAG,
                    "Player badge hook could not be installed",
                    playerBadgeHookError
                )
            }

            try {

                installStartupPrewarmHook(
                    param
                )

            } catch (prewarmHookError: Throwable) {

                Log.w(
                    TAG,
                    "Startup cache prewarm hook could not be installed",
                    prewarmHookError
                )
            }

            // Native playlist UI is opt-in through the companion app and
            // remains independent of the Smart Auto-DJ recommendation mode.
            // Hook registration is available in release builds too.
            playlistController.setEnabled(options.multiPlaylistEnabled)
            val multiPlaylistHooksReady =
                runCatching {
                    installPlaylistMultiSelectHooks(param)
                }.onFailure { playlistHookError ->
                    Log.w(
                        TAG,
                        "Playlist multi-selection hooks unavailable; continuing with independent Playlist features",
                        playlistHookError
                    )
                }.getOrDefault(false)

            // fo3's create callback also operates without Multi-selection or
            // Playlist folders. A remapped picker lifecycle must never prevent
            // native playlist creation/folder-create routing from registering.
            runCatching {
                installNativePlaylistCreationHooks(param)
            }.onFailure { createHookError ->
                Log.w(
                    TAG,
                    "Native playlist creation hooks unavailable; continuing with independent Playlist features",
                    createHookError
                )
            }

            if (options.multiPlaylistEnabled && multiPlaylistHooksReady) {
                runtimeReporter.reportEvent(
                    GoneSmartRuntimeContract.CATEGORY_SYSTEM,
                    "Playlist multi-selection is available."
                )
            }

            // Playlist Bridge passed the dedicated GMMP 4.2.0 device flow,
            // including save/reopen, dynamic source updates and disabled-
            // module compatibility. Hooks stay installed so its own UI
            // switch can take effect live; the controller becomes a no-op
            // when disabled and native V2 compatibility rules stay neutral.
            playlistBridgeController.setEnabled(options.playlistBridgeEnabled)
            runCatching {
                installPlaylistBridgeHooks(param)
            }.onFailure {
                Log.w(
                    PLAYLIST_BRIDGE_TAG,
                    "BRIDGE HOOKS UNAVAILABLE | native GMMP behavior unchanged",
                    it
                )
            }

            // Accepted folder functionality is available in debug AND
            // future release builds; optional diagnostics remain debug-only.
            // GMMP's original adapter still owns every native action.
            try {
                run {
                    playlistFolderPreview.setOptions(
                        options.playlistFoldersEnabled,
                        options.groupExternalPlaylists,
                        options.groupRootPlaylists
                    )
                    playlistFolderPreview.setNativeFolderCreator(param.classLoader)
                    playlistFolderPreview.setNativePlaylistMover(param.classLoader)

                    smartPlaylistFolderController.setModelWriterHookInstaller {
                        method -> installSmartPlaylistSaveMethodHook(method)
                    }
                    smartPlaylistFolderController.configure(param.classLoader)
                    smartPlaylistFolderController.setNativeFolderCreator(
                        param.classLoader
                    )
                    smartPlaylistFolderController.setOptions(
                        options.smartPlaylistFoldersEnabled,
                        options.smartGroupRootPlaylists,
                        options.smartMultiPlaylistEnabled
                    )
                    playlistFolderPreview.setSmartFolderBadgeEnabled(
                        options.smartPlaylistFoldersEnabled
                    )
                    playlistNavigationBadgeController.setOptions(
                        options.playlistFoldersEnabled,
                        options.smartPlaylistFoldersEnabled
                    )
                    installPlaylistNavigationBadgeHook(param)
                    installSmartPlaylistFolderFeatureHooks(param)

                    // py0.b() shows its native MaterialDialog synchronously.
                    // Observe the ORIGINAL show() after it returns; alter
                    // only the already-rendered path label for this thread's
                    // verified GoneSmart folder deletion, never the dialog
                    // buttons or the native delete worker.
                    runCatching {
                        val nativeDialog = param.classLoader.loadClass(
                            "com.afollestad.materialdialogs.MaterialDialog"
                        )
                        // The exact private GMMP 4.2.0 DEX has a declared
                        // MaterialDialog.show():void (v3, not v0.9). Hook
                        // precisely that method, not an inherited/overloaded
                        // reflection candidate. Ordinary folder-delete and
                        // host dialogs still proceed through GMMP untouched.
                        val nativeShow = nativeDialog.getDeclaredMethod("show")
                            .apply { isAccessible = true }
                        hook(nativeShow).intercept { chain ->
                            val originalDialog = chain.getThisObject()
                                ?.takeIf(nativeDialog::isInstance)
                                as? android.app.Dialog
                            if (originalDialog != null &&
                                playlistFolderPreview
                                    .onOriginalPlaylistMoveDialogBeforeShow(
                                        originalDialog
                                    )
                            ) {
                                // The original v3 positive-action dispatcher
                                // was already invoked on THIS exact dialog,
                                // on THIS verified staged move's thread.
                                // No second visible GMMP delete prompt.
                                null
                            } else {
                                val creationKind = originalDialog?.let {
                                    NativeGmmpFolderCreator.classifyBeforeShow(it)
                                } ?: NativeGmmpFolderCreator.DialogKind.NONE

                                when (creationKind) {
                                    NativeGmmpFolderCreator.DialogKind.PLAYLIST_SHELL ->
                                        originalDialog?.let {
                                            // Text only. Native GMMP owns all
                                            // colors/focus/IME behavior.
                                            NativeGmmpCreationDialogLocalizer
                                                .localizeFolderShellTextOnly(it)
                                        }
                                    NativeGmmpFolderCreator.DialogKind.LEGACY_FOLDER ->
                                        originalDialog?.let {
                                            NativeGmmpCreationDialogLocalizer
                                                .prepareBeforeShow(it)
                                        }
                                    NativeGmmpFolderCreator.DialogKind.NONE -> Unit
                                }

                                val result = chain.proceed()
                                originalDialog?.let {
                                    when (creationKind) {
                                        NativeGmmpFolderCreator.DialogKind.PLAYLIST_SHELL -> {
                                            NativeGmmpFolderCreator
                                                .onPlaylistShellShown(it)
                                        }
                                        NativeGmmpFolderCreator.DialogKind.LEGACY_FOLDER -> {
                                            NativeGmmpCreationDialogLocalizer
                                                .finishAfterShow(it)
                                            NativeGmmpCreationDialogLocalizer
                                                .localizeWhenReady(it)
                                        }
                                        NativeGmmpFolderCreator.DialogKind.NONE -> Unit
                                    }
                                    playlistFolderPreview
                                        .onOriginalFolderDeleteDialogShown(it)
                                    smartPlaylistFolderController
                                        .onOriginalFolderDeleteDialogShown(it)
                                }
                                result
                            }
                        }
                        Log.i(
                            "GoneSmartPlaylist",
                            "FOLDER DELETE DIALOG | v3 native show observer ready; " +
                                "scoped pre-show playlist move dispatch ready"
                        )
                    }.onFailure {
                        Log.w(
                            "GoneSmartPlaylist",
                            "FOLDER DELETE DIALOG | original show observer unavailable",
                            it
                        )
                    }
                    installPlaylistSurfaceHooks(param)
                }
            } catch (folderDiscoveryError: Throwable) {
                Log.w(
                    "GoneSmartPlaylist",
                    "FOLDER SURFACE | RecyclerView observer unavailable",
                    folderDiscoveryError
                )
            }

            // Native queue and reverse-playlist playback hooks are
            // independently controlled by the companion UI setting.
            // Install even while disabled so it can be enabled live.
            try {
                queueFlipController.setEnabled(options.flipQueueEnabled)
                installQueueFlipHooks(param)
            } catch (flipHookError: Throwable) {
                Log.w(
                    TAG,
                    "Queue Flip hooks unavailable; native menus unaffected",
                    flipHookError
                )
                runtimeReporter.reportEvent(
                    GoneSmartRuntimeContract.CATEGORY_FLIP,
                    "Flip unavailable: GMMP hooks could not be installed."
                )
            }

            if (smartDjCoreHooksHealthy) {
                Log.i(
                    TAG,
                    "GoneSmart hook registration pass completed; " +
                        "GMMP compatibility remains feature-scoped"
                )
            } else {
                Log.w(
                    TAG,
                    "GoneSmart loaded with degraded Smart DJ hooks; independent UI hooks were still attempted"
                )
            }

            Log.i(
                "GoneSmartCompat",
                "GMMP COMPAT PROBE | revision=$COMPAT_PROBE_REVISION" +
                    " | hookRegistration=complete" +
                    " | buildDebug=${BuildConfig.DEBUG}"
            )

        } catch (t: Throwable) {

            Log.e(
                TAG,
                "Failed to install GoneSmart hooks",
                t
            )
        }
    }

    /**
     * GMMP 4.2.0 menu resources verified from its own APK:
     * - menu_gm_queue: Queue overflow; Remove duplicates is the anchor.
     * - menu_gm_context_playlist_list: playlist three-dot popup.
     * - menu_gm_context_smart: Smart Playlist three-dot popup.
     *
     * Fully implemented queue and reverse-playlist playback; companion
     * settings control these hooks independently of Smart DJ.
     */
    private fun enableSmartDjForTrackMix(
        context: android.content.Context
    ): Boolean {
        return runCatching {
            if (!options.enabled) {
                // Immediate activation in this GMMP process: don't wait
                // for a cross-process preferences notification to let
                // the very first auto-DJ refill select GoneSmart songs.
                options = options.copy(enabled = true)
                runtimeReporter.reportEvent(
                    GoneSmartRuntimeContract.CATEGORY_UI,
                    "Smart DJ enabled by song-based Auto-DJ."
                )
                val intent = android.content.Intent(
                    GoneSmartRuntimeContract.ACTION_ENABLE_SMART_DJ_FOR_MIX
                ).setClassName(
                    "io.github.alagga.gonesmart",
                    "io.github.alagga.gonesmart.GoneSmartEventReceiver"
                )
                context.applicationContext.sendBroadcast(intent)
            }
            trackMixAutoDj?.get()?.let { startStartupPrewarm(it) }
            true
        }.onFailure {
            Log.e(TAG, "Track Mix could not enable Smart DJ", it)
        }.getOrDefault(false)
    }

    private fun requestNativeTrackMixRefill(
        manager: Any,
        count: Int
    ): Boolean {
        if (count <= 0) return true
        if (manager.javaClass.name != "qr") {
            Log.e(
                TAG,
                "Track Mix native refill rejected non-Auto-DJ receiver: " +
                    manager.javaClass.name
            )
            return false
        }
        return runCatching {
            manager.javaClass.getDeclaredMethod(
                "z", Int::class.javaPrimitiveType
            ).apply { isAccessible = true }
                .invoke(manager, count)
            Log.i(
                "GoneSmartTrackMix",
                "MIX REQUEST REFILL | receiver=qr | requested=$count"
            )
            true
        }.onFailure {
            Log.e(TAG, "Track Mix native refill unavailable", it)
        }.getOrDefault(false)
    }

    private fun installQueueFlipHooks(param: PackageReadyParam) {
        // GMMP 4.2.1: ActionMenuView.showOverflowMenu delegates to the
        // ActionMenuPresenter's boolean showOverflowMenu(). The presenter
        // reads its own mMenu.getNonActionItems() immediately. Reconcile the
        // exact menu just before that read, including native menu rebuilds.
        runCatching {
            val presenter = param.classLoader.loadClass(
                "androidx.appcompat.widget.ActionMenuPresenter"
            )
            val base = param.classLoader.loadClass(
                "androidx.appcompat.view.menu.BaseMenuPresenter"
            )
            require(base.isAssignableFrom(presenter))
            val method = presenter.getDeclaredMethod("showOverflowMenu")
            require(method.returnType == Boolean::class.javaPrimitiveType)
            val menuField = base.getDeclaredField("mMenu").apply { isAccessible = true }
            val viewField = base.getDeclaredField("mMenuView").apply { isAccessible = true }
            require(android.view.Menu::class.java.isAssignableFrom(menuField.type))
            val actionMenuView = param.classLoader.loadClass(
                "androidx.appcompat.widget.ActionMenuView"
            )
            require(viewField.type.isAssignableFrom(actionMenuView))
            hook(method).intercept { chain ->
                runCatching {
                    val owner = chain.getThisObject()
                    val menu = menuField.get(owner) as? android.view.Menu
                    val view = viewField.get(owner) as? android.view.View
                    if (menu != null && view != null && actionMenuView.isInstance(view)) {
                        playlistFolderPreview.onNativePlaylistOverflowOpening(menu, view)
                    }
                }.onFailure {
                    Log.w("GoneSmartPlaylist", "FOLDER CREATE MENU | overflow reconciliation unavailable", it)
                }
                chain.proceed()
            }
        }.onFailure {
            Log.w("GoneSmartPlaylist", "FOLDER CREATE MENU | native overflow boundary unavailable", it)
        }
        val menuInflaterClasses = listOf(
            android.view.MenuInflater::class.java,
            param.classLoader.loadClass(
                "androidx.appcompat.view.SupportMenuInflater"
            )
        )
        var installed = 0
        for (inflaterClass in menuInflaterClasses) {
            runCatching {
                val method = inflaterClass.getDeclaredMethod(
                    "inflate",
                    Int::class.javaPrimitiveType,
                    android.view.Menu::class.java
                ).apply { isAccessible = true }
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    try {
                        queueFlipController.onMenuInflated(
                            chain.getArg(0) as? Int ?: 0,
                            chain.getArg(1) as? android.view.Menu,
                            chain.getThisObject()
                        )
                    } catch (error: Throwable) {
                        Log.e(TAG, "Flip menu observation failed", error)
                    }
                    try {
                        trackMixController.onMenuInflated(
                            chain.getArg(0) as? Int ?: 0,
                            chain.getArg(1) as? android.view.Menu,
                            chain.getThisObject()
                        )
                    } catch (error: Throwable) {
                        Log.e(TAG, "Track Mix menu insertion failed", error)
                    }
                    runCatching {
                        playlistBridgeController.onMenuInflated(
                            chain.getArg(0) as? Int ?: 0,
                            chain.getArg(1) as? android.view.Menu,
                            chain.getThisObject()
                        )
                    }.onFailure {
                        Log.w(
                            PLAYLIST_BRIDGE_TAG,
                            "BRIDGE MENU FAILED | native menu untouched",
                            it
                        )
                    }
                    runCatching {
                            playlistFolderPreview.onMenuInflated(
                                chain.getArg(0) as? Int ?: 0,
                                chain.getArg(1) as? android.view.Menu,
                                chain.getThisObject()
                            )
                            smartPlaylistFolderController.onMenuInflated(
                                chain.getArg(0) as? Int ?: 0,
                                chain.getArg(1) as? android.view.Menu,
                                chain.getThisObject()
                            )
                        }.onFailure {
                            Log.w(
                                "GoneSmartPlaylist",
                                "FOLDER NATIVE MENU | observer failed",
                                it
                            )
                        }
                    result
                }
                installed++
            }.onFailure { error ->
                Log.w(
                    TAG,
                    "Flip menu inflater hook unavailable: " +
                        inflaterClass.name,
                    error
                )
            }
        }

        runCatching {
            val queueClass = param.classLoader.loadClass("ex3")

            val constructor = queueClass.declaredConstructors.firstOrNull {
                it.parameterCount == 1 &&
                    it.parameterTypes[0] == android.content.Context::class.java
            }
            if (constructor != null) {
                hook(constructor.apply { isAccessible = true })
                    .intercept { chain ->
                        val result = chain.proceed()
                        queueFlipController.captureNativeQueue(
                            chain.getThisObject()
                        )
                        trackMixController.captureNativeQueue(
                            chain.getThisObject()
                        )
                        result
                    }
            }

            // Fallback if GMMP constructed its queue before hooks were
            // registered. This method is observed during normal queue UI.
            val queuePosition = queueClass.getDeclaredMethod("D")
                .apply { isAccessible = true }
            hook(queuePosition).intercept { chain ->
                queueFlipController.captureNativeQueue(
                    chain.getThisObject()
                )
                trackMixController.captureNativeQueue(
                    chain.getThisObject()
                )
                chain.proceed()
            }
            Log.i(
                "GoneSmartFlip",
                "FLIP QUEUE READY | native ex3 capture installed"
            )
        }.onFailure {
            Log.w(TAG, "Flip queue capture hooks unavailable", it)
            runCatching {
                val queueClass = param.classLoader.loadClass("ex3")
                Log.w(
                    "GoneSmartFlip",
                    "FLIP QUEUE MAPPING | hierarchy=" +
                        GmmpReflectionDiagnostics.hierarchy(queueClass) +
                        " | interfaces=" +
                        GmmpReflectionDiagnostics.interfaces(queueClass) +
                        " | constructors=" +
                        GmmpReflectionDiagnostics.constructors(
                            queueClass,
                            limit = 20
                        ) +
                        " | fields=" +
                        GmmpReflectionDiagnostics.fields(
                            queueClass,
                            limit = 40
                        )
                )
                Log.w(
                    "GoneSmartFlip",
                    "FLIP QUEUE METHODS | noArgMethods=" +
                        GmmpReflectionDiagnostics.methods(
                            type = queueClass,
                            limit = 32
                        ) {
                            it.parameterTypes.isEmpty()
                        } +
                        " | declaredMethods=" +
                        GmmpReflectionDiagnostics.methods(
                            type = queueClass,
                            limit = 64
                        ) {
                            it.declaringClass == queueClass
                        }
                )
            }
        }

        // Native playback from ordinary track lists may replace the
        // queue through ex3.w(List), while Play on an existing queue
        // row may only seek to a new absolute position via ex3.b2().
        // These are passive, short-circuit-free notifications for the
        // ONE pending Track Mix request, never global queue mutations.
        runCatching {
            val queueClass = param.classLoader.loadClass("ex3")
            val queueWrite = queueClass.declaredMethods.firstOrNull {
                it.name == "w" &&
                    it.parameterCount == 1 &&
                    java.util.List::class.java.isAssignableFrom(
                        it.parameterTypes[0]
                    )
            }
            if (queueWrite != null) {
                hook(queueWrite.apply { isAccessible = true })
                    .intercept { chain ->
                        val result = chain.proceed()
                        trackMixController.captureNativeQueue(
                            chain.getThisObject()
                        )
                        trackMixController.onNativePlaybackQueueUpdated(
                            "ex3.w"
                        )
                        result
                    }
            } else {
                Log.w(TAG, "Track Mix ex3.w observer unavailable")
            }
            val positionSet = queueClass.getDeclaredMethod(
                "b2", Int::class.javaPrimitiveType
            ).apply { isAccessible = true }
            hook(positionSet).intercept { chain ->
                val result = chain.proceed()
                trackMixController.captureNativeQueue(
                    chain.getThisObject()
                )
                trackMixController.onNativePlaybackQueueUpdated(
                    "ex3.b2"
                )
                result
            }
            Log.i(
                "GoneSmartTrackMix",
                "MIX QUEUE OBSERVERS READY | queue-write and position"
            )
        }.onFailure {
            Log.w(TAG, "Track Mix native queue observers unavailable", it)
            runCatching {
                val queueClass = param.classLoader.loadClass("ex3")
                Log.w(
                    "GoneSmartTrackMix",
                    "MIX QUEUE MAPPING | intMethods=" +
                        GmmpReflectionDiagnostics.methods(
                            type = queueClass,
                            limit = 24
                        ) {
                            it.parameterTypes.size == 1 &&
                                it.parameterTypes[0] == Integer.TYPE
                        } +
                        " | listMethods=" +
                        GmmpReflectionDiagnostics.methods(
                            type = queueClass,
                            limit = 24
                        ) {
                            it.parameterTypes.size == 1 &&
                                java.util.List::class.java
                                    .isAssignableFrom(it.parameterTypes[0])
                        }
                )
            }
        }

        // Accepted 4.2.1 playback-position observation is passive: service
        // events and Auto-DJ child writers are wrapped only when GMMP invokes
        // them naturally. No candidate is invoked for discovery.
        // Bundle service-event and Auto-DJ child
        // writer observation in one device pass. No candidate is invoked by
        // discovery; every hook only wraps a call GMMP makes naturally.
        runCatching {
            val serviceClass = param.classLoader.loadClass(
                "gonemad.gmmp.playback.service.MusicService"
            )
            val methodKey: (Method) -> String = { method ->
                method.declaringClass.name + "|" + method.name + "|" +
                    method.parameterTypes.joinToString(",") { it.name } + "|" +
                    method.returnType.name
            }

            val positionCandidates = GmmpReflectionPolicy
                .callableMethods(serviceClass)
                .filter { method ->
                    method.declaringClass == serviceClass &&
                        !java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                        !java.lang.reflect.Modifier.isAbstract(method.modifiers) &&
                        method.parameterCount == 1 &&
                        (method.parameterTypes[0] == Integer.TYPE ||
                            method.parameterTypes[0] == Integer::class.java) &&
                        method.returnType == Void.TYPE
                }
                .distinctBy(methodKey)
            positionCandidates.forEach { method ->
                method.isAccessible = true
                hook(method).intercept { chain ->
                    val service = chain.getThisObject()
                    val value = (chain.getArg(0) as? Number)?.toInt()
                    trackMixController.observeNativePositionCommand(
                        service = service,
                        method = method,
                        value = value
                    )
                    queueFlipController.aroundNativePositionCommand(
                        service = service,
                        method = method,
                        value = value
                    ) {
                        chain.proceed()
                    }
                }
            }

            val positionKeys = positionCandidates.map(methodKey).toSet()
            val playbackCandidates = NativeQueuePlaybackDiagnostics
                .playbackMethods(serviceClass)
                .filter { methodKey(it) !in positionKeys }
            playbackCandidates.forEach { method ->
                method.isAccessible = true
                hook(method).intercept { chain ->
                    val args = (0 until method.parameterCount).map { index ->
                        chain.getArg(index)
                    }
                    queueFlipController.aroundNativePlaybackTransition(
                        service = chain.getThisObject(),
                        method = method,
                        args = args
                    ) {
                        chain.proceed()
                    }
                }
            }

            val autoDjClass = param.classLoader.loadClass("qr")
            val stateWriterCandidates = NativeQueuePlaybackDiagnostics
                .stateWriterMethods(autoDjClass)
            stateWriterCandidates.forEach { method ->
                method.isAccessible = true
                hook(method).intercept { chain ->
                    val receiver = chain.getThisObject()
                    // stateWriterCandidates are methods on Auto-DJ child/state hosts.
                    // Their receiver is not the controller-owned Auto-DJ instance and must
                    // never replace the independently captured refill/service owner.
                    queueFlipController.aroundNativeStatePositionCommand(
                        receiver = receiver,
                        method = method,
                        value = (chain.getArg(0) as? Number)?.toInt()
                    ) {
                        chain.proceed()
                    }
                }
            }

            Log.i(
                "GoneSmartFlip",
                "QUEUE PLAYBACK OBSERVER READY | serviceInt=" +
                    positionCandidates.size +
                    " | playback=" + playbackCandidates.size +
                    " | stateWriters=" + stateWriterCandidates.size +
                    " | writerSignatures=" +
                    NativeQueuePlaybackDiagnostics.signatures(
                        stateWriterCandidates
                    ).ifBlank { "none" }
            )
        }.onFailure { error ->
            Log.w(
                "GoneSmartFlip",
                "QUEUE PLAYBACK OBSERVER UNAVAILABLE | passive discovery disabled",
                error
            )
        }

        // Playlist and Smart Playlist both use MusicService.w1(action=0)
        // to replace the queue with a fully resolved list of native rm3
        // tracks. Invoke GMMP's normal Play listener on the selected row,
        // then reverse THAT list synchronously at its native entry point,
        // before any queue reset or first-track playback can occur.
        runCatching {
            val serviceClass = param.classLoader.loadClass(
                "gonemad.gmmp.playback.service.MusicService"
            )
            val candidates = GmmpReflectionPolicy
                .callableMethods(serviceClass)
                .filter { method ->
                    val p = method.parameterTypes
                    !java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                        method.returnType == java.lang.Void.TYPE &&
                        p.size == 3 &&
                        p.count { it == Int::class.javaPrimitiveType } == 1 &&
                        p.count {
                            java.util.List::class.java.isAssignableFrom(it)
                        } == 1 &&
                        p.count { !it.isPrimitive } == 2
                }
            val playListMethod = candidates.singleOrNull {
                it.name == "w1"
            } ?: candidates.singleOrNull()
                ?: error(
                    "GMMP playlist playback boundary is not unique: " +
                        candidates.joinToString(",") { it.name }
                )
            playListMethod.isAccessible = true
            val actionIndex = playListMethod.parameterTypes.indexOfFirst {
                it == Int::class.javaPrimitiveType
            }
            val listIndex = playListMethod.parameterTypes.indexOfFirst {
                java.util.List::class.java.isAssignableFrom(it)
            }
            hook(playListMethod).intercept { chain ->
                val action = chain.getArg(actionIndex) as? Int
                val originalList = chain.getArg(listIndex) as? List<*>
                val reversed = queueFlipController
                    .consumeReversePlaylistForNativePlay(
                        action,
                        originalList
                    )
                val replacementList: List<*>? = reversed?.tracks
                if (replacementList == null) {
                    val result = chain.proceed()
                    trackMixController.onNativePlaybackMethodFinished(action)
                    result
                } else {
                    val args = Array<Any?>(playListMethod.parameterCount) {
                        chain.getArg(it)
                    }
                    args[listIndex] = replacementList
                    if (reversed != null) {
                        Log.i(
                            "GoneSmartFlip",
                            "FLIP SERVICE | method=" + playListMethod.name +
                                " | action=" + action +
                                " | originalCount=" + originalList?.size +
                                " | reversedCount=" + reversed.tracks.size
                        )
                    }
                    val result = playListMethod.invoke(
                        chain.getThisObject(),
                        *args
                    )
                    if (reversed != null) {
                        queueFlipController.verifyNativePlaylistPlayback(
                            reversed.tracks,
                            reversed.sourceKind
                        )
                    }
                    trackMixController.onNativePlaybackMethodFinished(action)
                    result
                }
            }
            queueFlipController.setNativePlaylistInterceptorReady(true)
            Log.i(
                "GoneSmartFlip",
                "FLIP PLAY HOOK READY | MusicService.w1 native reversed list"
            )
        }.onFailure { error ->
            queueFlipController.setNativePlaylistInterceptorReady(false)
            Log.e(TAG, "Flip native Playlist Play hook unavailable", error)
            runCatching {
                val serviceClass = param.classLoader.loadClass(
                    "gonemad.gmmp.playback.service.MusicService"
                )
                Log.w(
                    "GoneSmartFlip",
                    "FLIP SERVICE MAPPING | hierarchy=" +
                        GmmpReflectionDiagnostics.hierarchy(serviceClass) +
                        " | interfaces=" +
                        GmmpReflectionDiagnostics.interfaces(serviceClass) +
                        " | fields=" +
                        GmmpReflectionDiagnostics.fields(
                            serviceClass,
                            limit = 48
                        )
                )
                Log.w(
                    "GoneSmartFlip",
                    "FLIP SERVICE CANDIDATES | intOrListMethods=" +
                        GmmpReflectionDiagnostics.methods(
                            type = serviceClass,
                            limit = 64
                        ) { method ->
                            method.declaringClass == serviceClass &&
                                (
                                    method.parameterTypes.any { parameter ->
                                        parameter == Integer.TYPE ||
                                            java.util.List::class.java
                                                .isAssignableFrom(parameter)
                                    } ||
                                        method.returnType == Integer.TYPE ||
                                        java.util.List::class.java
                                            .isAssignableFrom(
                                                method.returnType
                                            )
                                    )
                        } +
                        " | threeArgDeclared=" +
                        GmmpReflectionDiagnostics.methods(
                            type = serviceClass,
                            limit = 64
                        ) {
                            it.declaringClass == serviceClass &&
                                it.parameterTypes.size == 3
                        }
                )
            }
        }

        Log.i(
            "GoneSmartFlip",
            "FLIP READY | menuInflaters=$installed | " +
                "enabled=${options.flipQueueEnabled} | " +
                "phase=native-flip"
        )
        if (options.flipQueueEnabled) {
            runtimeReporter.reportEvent(
                GoneSmartRuntimeContract.CATEGORY_SYSTEM,
                "Flip Queue and reverse playlist playback are available."
            )
        }
        Log.i(
            "GoneSmartTrackMix",
            "MIX READY | menuInflaters=$installed | " +
                "scope=individual-track-menus | initialSize=GMMP"
        )
        if (installed > 0) {
            runtimeReporter.reportEvent(
                GoneSmartRuntimeContract.CATEGORY_SYSTEM,
                "Song-based Auto-DJ is available in song menus."
            )
        }
    }

    private fun logCompatibilitySelfTest(
        loader: ClassLoader
    ) {
        fun result(block: () -> String): String =
            runCatching(block).getOrElse {
                "UNRESOLVED(" + it.javaClass.simpleName + ")"
            }

        fun fields(type: Class<*>): List<Field> =
            generateSequence<Class<*>>(type) { it.superclass }
                .flatMap { it.declaredFields.asSequence() }
                .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
                .toList()

        fun methods(type: Class<*>): List<Method> =
            generateSequence<Class<*>>(type) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { !java.lang.reflect.Modifier.isAbstract(it.modifiers) }
                .toList()

        fun smartModelShape(type: Class<*>): Boolean {
            val fs = fields(type)
            val ctor = type.declaredConstructors.any {
                val p = it.parameterTypes
                p.size == 6 &&
                    p[0] == String::class.java &&
                    p[1] == Integer.TYPE &&
                    p[2] == Integer.TYPE &&
                    p[3] == Integer.TYPE &&
                    java.util.ArrayList::class.java.isAssignableFrom(p[4]) &&
                    p[5] == Integer.TYPE
            }
            val reader = methods(type).count {
                it.parameterCount == 1 &&
                    it.parameterTypes[0] == File::class.java &&
                    it.returnType == java.lang.Void.TYPE
            } == 1
            return ctor && reader &&
                fs.count { File::class.java.isAssignableFrom(it.type) } == 1 &&
                fs.count { it.type == String::class.java } == 1
        }

        fun cursorBoundaries(type: Class<*>): List<java.lang.reflect.Method> =
            GmmpReflectionPolicy.callableMethods(type).filter {
                it.parameterCount == 1 &&
                    (
                        android.database.Cursor::class.java
                            .isAssignableFrom(it.returnType) ||
                            it.returnType.name == "android.database.Cursor"
                    )
            }

        fun hasReadOnlyQueryFactory(query: Class<*>): Boolean =
            GmmpReadOnlyQueryShape.supported(query)

        val checks = linkedMapOf<String, String>()

        checks["autoDjRefill"] = result {
            val type = loader.loadClass("qr")
            require(type.declaredMethods.any {
                it.parameterCount == 1 &&
                    it.parameterTypes[0] == Integer.TYPE &&
                    it.returnType == java.lang.Void.TYPE
            })
            "READY"
        }

        checks["queueReader"] = result {
            val legacy = runCatching {
                val queueType = loader.loadClass("ex3")
                queueType.declaredMethods.any {
                    it.name == "D" && it.parameterCount == 0
                }
            }.getOrDefault(false)
            if (legacy) {
                "READY_LEGACY"
            } else {
                val db = loader.loadClass("f94")
                val cursorMethods = cursorBoundaries(db)
                require(cursorMethods.size == 1)
                val query = cursorMethods.single().parameterTypes.single()
                require(hasReadOnlyQueryFactory(query))
                "READY_CURSOR_RUNTIME_POINTER"
            }
        }

        checks["libraryReader"] = result {
            val dao = loader.loadClass("kr")
            val objectArray = arrayOfNulls<Any>(0).javaClass
            val raw = GmmpReflectionPolicy.concreteMethods(dao).filter { method ->
                method.parameterCount == 1 &&
                    java.util.List::class.java
                        .isAssignableFrom(method.returnType) &&
                    runCatching {
                        method.parameterTypes[0].getDeclaredConstructor(
                            String::class.java,
                            objectArray
                        )
                    }.isSuccess
            }
            if (raw.size == 1) {
                "READY_STRUCTURAL"
            } else {
                val db = loader.loadClass("f94")
                val cursorMethods = cursorBoundaries(db)
                require(cursorMethods.size == 1)
                val query = cursorMethods.single().parameterTypes.single()
                require(hasReadOnlyQueryFactory(query))
                "READY_CURSOR_STRUCTURAL"
            }
        }

        checks["playlistFolders"] = result {
            val adapter = loader.loadClass("ao3")
            require(
                GmmpPlaylistAdapterPolicy.isVerified(adapter.name) &&
                    GmmpPlaylistAdapterPolicy.hasVerifiedModelSource(adapter.name)
            )
            "READY_RUNTIME_MODEL"
        }

        checks["playlistCreate"] = result {
            val creator = loader.loadClass(
                "com.afollestad.materialdialogs.files.DialogFileChooserExtKt"
            )
            val candidates = creator.declaredMethods.filter { method ->
                val p = method.parameterTypes
                java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                    p.size == 4 &&
                    File::class.java.isAssignableFrom(p[1]) &&
                    (p[2] == Integer::class.java || p[2] == Integer.TYPE) &&
                    p[3].isInterface
            }
            require(
                candidates.count { it.name == "showNewFolderCreator" } == 1 ||
                    candidates.size == 1
            )
            val unitType = loader.loadClass("uf5")
            require(unitType.declaredFields.count {
                java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    unitType.isAssignableFrom(it.type)
            } == 1)
            "READY_STRUCTURAL"
        }

        checks["playlistMove"] = result {
            val delete = loader.loadClass("py0").declaredMethods.filter {
                java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterCount == 2 &&
                    android.content.Context::class.java
                        .isAssignableFrom(it.parameterTypes[0]) &&
                    java.util.List::class.java
                        .isAssignableFrom(it.parameterTypes[1])
            }
            require(delete.isNotEmpty())
            val scanner = loader.loadClass("t6").declaredMethods.filter {
                java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterCount == 2 &&
                    android.content.Context::class.java
                        .isAssignableFrom(it.parameterTypes[0]) &&
                    it.parameterTypes[1].isArray &&
                    it.parameterTypes[1].componentType == String::class.java
            }
            require(scanner.size == 1 || scanner.any { it.name == "f" })
            "READY_STRUCTURAL"
        }

        checks["smartFolders"] = result {
            val models = listOf("ws4", "ts4").mapNotNull { name ->
                runCatching { loader.loadClass(name) }.getOrNull()
            }.filter(::smartModelShape)
            require(models.size == 1)
            val adapters = listOf("ls4", "is4").mapNotNull { name ->
                runCatching { loader.loadClass(name) }.getOrNull()
            }
            val hasDifferField = adapters.any { type ->
                generateSequence<Class<*>>(type) { it.superclass }
                    .flatMap { it.declaredFields.asSequence() }
                    .any { field ->
                        !java.lang.reflect.Modifier.isStatic(field.modifiers) &&
                            field.type.name.startsWith(
                                "androidx.recyclerview.widget."
                            )
                    }
            }
            require(hasDifferField)
            "RUNTIME_ROW_DIFFER"
        }

        checks["smartWriter"] = result {
            val models = listOf("ws4", "ts4").mapNotNull { name ->
                runCatching { loader.loadClass(name) }.getOrNull()
            }.filter(::smartModelShape)
            val model = models.single()
            val readers = methods(model).filter {
                it.parameterCount == 1 &&
                    it.parameterTypes[0] == File::class.java &&
                    it.returnType == java.lang.Void.TYPE
            }
            val writers = methods(model).filter {
                it.parameterCount == 1 &&
                    it.parameterTypes[0] == File::class.java &&
                    (it.returnType == java.lang.Boolean.TYPE ||
                        it.returnType == java.lang.Boolean::class.java)
            }
            require(readers.size == 1 && writers.size == 1)
            "READY_STRUCTURAL"
        }

        checks["playlistLink"] = result {
            val resolver = PlaylistBridgeReflectionResolver
            val playlistDao = resolver.loadClass(
                loader = loader,
                candidateNames = listOf("ho3", "ko3"),
                description = "native Playlist DAO"
            ) { type ->
                resolver.matchesPlaylistDaoType(type)
            }
            val database = loader.loadClass(
                "gonemad.gmmp.data.database.GMDatabase"
            )
            val daoAccessors = resolver.methods(database).filter { method ->
                method.parameterCount == 0 &&
                    playlistDao.isAssignableFrom(method.returnType)
            }
            require(
                daoAccessors.count { it.name == "E" } == 1 ||
                    daoAccessors.size == 1
            )

            val presenter = loader.loadClass("as4")
            val baseRule = loader.loadClass("dt4")
            val addRule = resolver.methods(presenter).filter { method ->
                resolver.matchesDeclaredPresenterRuleAction(
                    method = method,
                    presenterClass = presenter,
                    baseRuleClass = baseRule
                )
            }
            require(addRule.size == 1)
            "READY_STRUCTURAL"
        }

        checks["flipQueue"] = "OPEN_CURRENT_POSITION_WRITER"

        checks["playlistPlayback"] = result {
            val service = loader.loadClass(
                "gonemad.gmmp.playback.service.MusicService"
            )
            val candidates = GmmpReflectionPolicy.callableMethods(service)
                .filter { method ->
                    val p = method.parameterTypes
                    !java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                        method.returnType == java.lang.Void.TYPE &&
                        p.size == 3 &&
                        p.count { it == Integer.TYPE } == 1 &&
                        p.count {
                            java.util.List::class.java.isAssignableFrom(it)
                        } == 1 &&
                        p.count { !it.isPrimitive } == 2
                }
            require(
                candidates.count { it.name == "w1" } == 1 ||
                    candidates.size == 1
            )
            "READY_STRUCTURAL"
        }

        checks["trackMix"] = result {
            val type = loader.loadClass("qr")
            require(type.declaredMethods.any {
                it.parameterCount == 1 &&
                    it.parameterTypes[0] == Integer.TYPE &&
                    it.returnType == java.lang.Void.TYPE
            })
            "READY_REFILL"
        }

        checks["liveAccent"] = result {
            require(NativeGmmpAccent.hasVerifiedDynamicResolver(loader))
            "VERIFIED_RESOLVER_SHAPE"
        }

        Log.i(
            "GoneSmartCompat",
            "COMPAT SELF TEST | revision=$COMPAT_PROBE_REVISION | " +
                checks.entries.joinToString(" | ") {
                    it.key + "=" + it.value
                }
        )
    }

    private fun logCompatibilityStaticInventory(
        loader: ClassLoader
    ) {
        if (!compatibilityStaticProbeStarted.compareAndSet(false, true)) {
            return
        }

        listOf(
            "bo3",
            "go3",
            "ho3",
            "io3",
            "zn3",
            "ao3",
            "qp3",
            "op3",
            "tp3",
            "eo3",
            "co3",
            "ft4",
            "ds4",
            "os2",
            "ws4",
            "ss4",
            "os4",
            "ls4",
            "is4",
            "ps4",
            "vs4",
            "ou4",
            "nt4",
            "zr4",
            "tr4",
            "sr4",
            "ex3",
            "fx3",
            "ey3",
            "s6",
            "as4",
            // r8: focused unresolved 4.2.1 boundaries only.
            "d85",
            "p94",
            "f94",
            "py0",
            "th1",
            "t6",
            "qs4",
            "ns4",
            "tx4",
            "rx4",
            "zu4",
            "ct4",
            "vw3",
            "qw3",
            "uf5",
            "qr",
            "kr",
            "fn",
            "gonemad.gmmp.playback.service.MusicService"
        ).forEach { requestedName ->
            runCatching {
                val type = loader.loadClass(requestedName)
                logCompatibilityClassStructure(
                    marker = "GMMP COMPAT CLASS",
                    requestedName = requestedName,
                    type = type
                )
            }.onFailure { error ->
                Log.w(
                    "GoneSmartCompat",
                    "GMMP COMPAT CLASS | requested=$requestedName" +
                        " | unavailable=${error.javaClass.simpleName}"
                )
            }
        }
    }

    private fun logCompatibilityClassStructure(
        marker: String,
        requestedName: String,
        type: Class<*>,
        instance: Any? = null
    ) {
        Log.i(
            "GoneSmartCompat",
            "$marker | requested=$requestedName" +
                " | runtime=${type.name}" +
                " | hierarchy=${GmmpReflectionDiagnostics.hierarchy(type)}" +
                " | interfaces=${GmmpReflectionDiagnostics.interfaces(type)}"
        )
        Log.i(
            "GoneSmartCompat",
            "$marker CTORS | requested=$requestedName | " +
                GmmpReflectionDiagnostics.constructors(
                    type = type,
                    limit = 20
                )
        )
        Log.i(
            "GoneSmartCompat",
            "$marker FIELDS | requested=$requestedName | " +
                GmmpReflectionDiagnostics.fields(
                    type = type,
                    limit = 40
                )
        )
        if (instance != null) {
            Log.i(
                "GoneSmartCompat",
                "$marker RUNTIME FIELDS | requested=$requestedName | " +
                    GmmpReflectionDiagnostics.runtimeFieldTypes(
                        instance = instance,
                        limit = 40
                    )
            )
        }
        Log.i(
            "GoneSmartCompat",
            "$marker METHODS | requested=$requestedName | " +
                GmmpReflectionDiagnostics.methods(
                    type = type,
                    limit = 64
                ) {
                    it.declaringClass == type
                }
        )
    }

    private fun logCompatibilityRuntimeInstance(
        marker: String,
        instance: Any?
    ) {
        instance ?: return
        val fields = GmmpReflectionDiagnostics.runtimeFieldTypes(
            instance = instance,
            limit = 48
        )
        val collections =
            GmmpReflectionDiagnostics.runtimeCollectionElementTypes(
                instance = instance,
                limitFields = 24,
                limitTypesPerField = 8
            )
        val key = marker + "|" + instance.javaClass.name + "|" +
            fields + "|" + collections
        val shouldLog = synchronized(compatibilityRuntimeInstanceSnapshots) {
            compatibilityRuntimeInstanceSnapshots.add(key)
        }
        if (!shouldLog) return

        Log.i(
            "GoneSmartCompat",
            marker + " | runtime=" + instance.javaClass.name +
                " | hierarchy=" +
                GmmpReflectionDiagnostics.hierarchy(instance.javaClass) +
                " | runtimeFields=" + fields +
                " | collections=" + collections
        )
    }

    private fun logCompatibilityRuntimeNestedObjects(
        marker: String,
        instance: Any?
    ) {
        instance ?: return
        generateSequence<Class<*>>(instance.javaClass) { it.superclass }
            .flatMap { owner -> owner.declaredFields.asSequence() }
            .filter {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    !it.isSynthetic
            }
            .mapNotNull { field ->
                val value = runCatching {
                    field.isAccessible = true
                    field.get(instance)
                }.getOrNull() ?: return@mapNotNull null
                if (isCompatibilityPlatformType(value.javaClass) ||
                    value.javaClass.name ==
                        "gonemad.gmmp.data.database.GMDatabase_Impl"
                ) {
                    return@mapNotNull null
                }
                field to value
            }
            .distinctBy { it.second.javaClass.name }
            .take(6)
            .forEach { (field, value) ->
                val key = marker + "|" + instance.javaClass.name + "|" +
                    field.declaringClass.name + "." + field.name + "|" +
                    value.javaClass.name
                val shouldLog = synchronized(
                    compatibilityRuntimeNestedSnapshots
                ) {
                    compatibilityRuntimeNestedSnapshots.add(key)
                }
                if (!shouldLog) return@forEach
                Log.i(
                    "GoneSmartCompat",
                    "$marker NESTED | owner=" + instance.javaClass.name +
                        " | field=" + field.declaringClass.name +
                        "." + field.name +
                        " | runtime=" + value.javaClass.name +
                        " | runtimeFields=" +
                        GmmpReflectionDiagnostics.runtimeFieldTypes(
                            value,
                            limit = 32
                        ) +
                        " | collections=" +
                        GmmpReflectionDiagnostics.runtimeCollectionElementTypes(
                            value,
                            limitFields = 16,
                            limitTypesPerField = 6
                        )
                )
                logCompatibilityClassStructure(
                    marker = "$marker NESTED CLASS",
                    requestedName = value.javaClass.name,
                    type = value.javaClass,
                    instance = value
                )
            }
    }

    private fun scheduleCompatibilityRuntimeInstance(
        marker: String,
        instance: Any?
    ) {
        if (!ENABLE_DEEP_COMPAT_DIAGNOSTICS) return
        instance ?: return
        val weak = WeakReference(instance)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        listOf(0L, 400L, 1_200L, 3_000L).forEach { delay ->
            handler.postDelayed({
                val current = weak.get()
                logCompatibilityRuntimeInstance(marker, current)
                if (marker == "GMMP QUEUE RUNTIME" ||
                    marker == "GMMP TRACK DAO RUNTIME"
                ) {
                    logCompatibilityRuntimeNestedObjects(marker, current)
                }
            }, delay)
        }
    }

    private fun isCompatibilityPlatformType(type: Class<*>): Boolean {
        val name = type.name
        return name.startsWith("java.") ||
            name.startsWith("javax.") ||
            name.startsWith("android.") ||
            name.startsWith("androidx.") ||
            name.startsWith("kotlin.") ||
            name.startsWith("kotlinx.") ||
            name.startsWith("com.google.") ||
            name.startsWith("com.afollestad.")
    }

    private fun logCompatibilityHolderNestedObjects(
        holder: Any,
        adapterClassName: String,
        resourceName: String
    ) {
        val candidates =
            generateSequence<Class<*>>(holder.javaClass) { it.superclass }
                .flatMap { owner -> owner.declaredFields.asSequence() }
                .filter {
                    !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                        !it.isSynthetic
                }
                .mapNotNull { field ->
                    val value = runCatching {
                        field.isAccessible = true
                        field.get(holder)
                    }.getOrNull() ?: return@mapNotNull null
                    if (isCompatibilityPlatformType(value.javaClass)) {
                        return@mapNotNull null
                    }
                    val holderOwned = field.declaringClass == holder.javaClass
                    val collectionCarrier =
                        generateSequence<Class<*>>(value.javaClass) {
                            it.superclass
                        }.flatMap { it.declaredFields.asSequence() }
                            .any {
                                !java.lang.reflect.Modifier.isStatic(
                                    it.modifiers
                                ) && (
                                    java.util.Collection::class.java
                                        .isAssignableFrom(it.type) ||
                                        java.util.Map::class.java
                                            .isAssignableFrom(it.type) ||
                                        it.type.isArray
                                )
                            }
                    if (!holderOwned && !collectionCarrier) {
                        return@mapNotNull null
                    }
                    Triple(field, value, holderOwned)
                }
                .take(4)
                .toList()

        candidates.forEach { (field, value, holderOwned) ->
            val role =
                if (holderOwned) "holder-owned" else "collection-carrier"
            val key = resourceName + "|" + adapterClassName + "|" +
                holder.javaClass.name + "|" + field.declaringClass.name +
                "." + field.name + "|" + value.javaClass.name + "|" + role
            val shouldLog = synchronized(compatibilityNestedHolderSnapshots) {
                compatibilityNestedHolderSnapshots.add(key)
            }
            if (!shouldLog) return@forEach

            Log.i(
                "GoneSmartCompat",
                "GMMP RECYCLER NESTED | resource=" + resourceName +
                    " | adapter=" + adapterClassName +
                    " | holder=" + holder.javaClass.name +
                    " | role=" + role +
                    " | field=" + field.declaringClass.name +
                    "." + field.name +
                    " | runtime=" + value.javaClass.name +
                    " | runtimeFields=" +
                    GmmpReflectionDiagnostics.runtimeFieldTypes(
                        instance = value,
                        limit = 36
                    ) +
                    " | collections=" +
                    GmmpReflectionDiagnostics.runtimeCollectionElementTypes(
                        instance = value,
                        limitFields = 24,
                        limitTypesPerField = 8
                    )
            )
            logCompatibilityClassStructure(
                marker = "GMMP RECYCLER NESTED CLASS",
                requestedName = value.javaClass.name,
                type = value.javaClass,
                instance = value
            )
        }
    }

    private fun logCompatibilityRecyclerHolder(
        view: android.view.View,
        adapterClassName: String,
        resourceName: String
    ) {
        val group = view as? android.view.ViewGroup ?: return
        if (group.childCount <= 0) return
        val child = group.getChildAt(0) ?: return
        val holder = runCatching {
            view.javaClass.methods
                .firstOrNull { method ->
                    method.name == "getChildViewHolder" &&
                        method.parameterCount == 1 &&
                        android.view.View::class.java.isAssignableFrom(
                            method.parameterTypes[0]
                        )
                }
                ?.invoke(view, child)
        }.getOrNull() ?: return

        val key = resourceName + "|" + adapterClassName + "|" +
            holder.javaClass.name
        val shouldLog = synchronized(compatibilityRecyclerHolderSnapshots) {
            compatibilityRecyclerHolderSnapshots.add(key)
        }
        if (!shouldLog) return

        Log.i(
            "GoneSmartCompat",
            "GMMP RECYCLER HOLDER | resource=" + resourceName +
                " | adapter=" + adapterClassName +
                " | holder=" + holder.javaClass.name +
                " | runtimeFields=" +
                GmmpReflectionDiagnostics.runtimeFieldTypes(
                    instance = holder,
                    limit = 48
                ) +
                " | collections=" +
                GmmpReflectionDiagnostics.runtimeCollectionElementTypes(
                    instance = holder,
                    limitFields = 24,
                    limitTypesPerField = 8
                )
        )
        logCompatibilityClassStructure(
            marker = "GMMP RECYCLER HOLDER CLASS",
            requestedName = holder.javaClass.name,
            type = holder.javaClass,
            instance = holder
        )
        logCompatibilityHolderNestedObjects(
            holder = holder,
            adapterClassName = adapterClassName,
            resourceName = resourceName
        )

        if (resourceName == "playlistListRecyclerView") {
            val adapter = runCatching {
                view.javaClass.methods
                    .firstOrNull {
                        it.name == "getAdapter" &&
                            it.parameterCount == 0
                    }
                    ?.invoke(view)
            }.getOrNull()
            if (adapter != null) {
                val resolved =
                    NativePlaylistRuntimeBinding.observeBoundRow(
                        adapter = adapter,
                        holder = holder
                    )
                if (resolved != null) {
                    val itemCount = runCatching {
                        adapter.javaClass.methods
                            .firstOrNull {
                                it.name == "getItemCount" &&
                                    it.parameterCount == 0
                            }
                            ?.invoke(adapter) as? Int
                    }.getOrNull() ?: -1
                    val complete =
                        if (itemCount > 0) {
                            NativePlaylistRuntimeBinding.readAll(
                                adapter,
                                itemCount
                            )?.size
                        } else {
                            null
                        }
                    Log.i(
                        "GoneSmartCompat",
                        "GMMP PLAYLIST MODEL SOURCE | resolved=true" +
                            " | adapter=" + resolved.adapterClass +
                            " | holder=" + resolved.holderClass +
                            " | model=" + resolved.modelClass +
                            " | getter=" + resolved.getter +
                            " | holderField=" + resolved.holderField +
                            " | pathField=" + resolved.pathField +
                            " | titleField=" + resolved.titleField +
                            " | pathKind=" + resolved.samplePathKind +
                            " | rows=" + itemCount +
                            " | completeRows=" + (complete ?: -1)
                    )
                } else {
                    Log.w(
                        "GoneSmartCompat",
                        "GMMP PLAYLIST MODEL SOURCE | resolved=false" +
                            " | adapter=" + adapterClassName +
                            " | holder=" + holder.javaClass.name
                    )
                }
            }
        }
    }

    private fun scheduleCompatibilityRecyclerSnapshots(
        view: android.view.View,
        expectedAdapter: Any,
        resourceName: String
    ) {
        if (resourceName !in COMPAT_RELEVANT_RECYCLER_IDS) return
        val weakView = WeakReference(view)
        val expectedClassName = expectedAdapter.javaClass.name
        // One early and one settled snapshot are enough once a surface has
        // already been structurally identified. The former four-pass probe
        // caused visible frame skips in debug builds.
        listOf(300L, 1_200L).forEach { delay ->
            view.postDelayed({
                val current = weakView.get() ?: return@postDelayed
                val adapter = runCatching {
                    current.javaClass.methods
                        .firstOrNull {
                            it.name == "getAdapter" &&
                                it.parameterCount == 0
                        }
                        ?.invoke(current)
                }.getOrNull() ?: return@postDelayed
                if (adapter.javaClass.name != expectedClassName) {
                    return@postDelayed
                }
                val itemCount = runCatching {
                    adapter.javaClass.methods
                        .firstOrNull {
                            it.name == "getItemCount" &&
                                it.parameterCount == 0
                        }
                        ?.invoke(adapter)
                }.getOrNull()?.toString() ?: "unknown"
                val collections =
                    GmmpReflectionDiagnostics.runtimeCollectionElementTypes(
                        instance = adapter,
                        limitFields = 24,
                        limitTypesPerField = 8
                    )
                val key = resourceName + "|" + expectedClassName + "|" +
                    itemCount + "|" + collections
                val shouldLog = synchronized(compatibilityRecyclerSnapshots) {
                    compatibilityRecyclerSnapshots.add(key)
                }
                if (shouldLog) {
                    Log.i(
                        "GoneSmartCompat",
                        "GMMP RECYCLER SNAPSHOT | resource=" + resourceName +
                            " | adapter=" + expectedClassName +
                            " | itemCount=" + itemCount +
                            " | collections=" + collections
                    )
                }
                if (itemCount != "0" && itemCount != "unknown") {
                    logCompatibilityRecyclerHolder(
                        view = current,
                        adapterClassName = expectedClassName,
                        resourceName = resourceName
                    )
                }
            }, delay)
        }
    }

    private fun compatibilityResourceName(
        view: android.view.View
    ): String {
        if (view.id == android.view.View.NO_ID) {
            return "none"
        }
        return runCatching {
            view.resources.getResourceEntryName(view.id)
        }.getOrElse {
            "id:" + view.id
        }
    }

    private fun compatibilityViewPath(
        view: android.view.View,
        limit: Int = 6
    ): String {
        val path = ArrayList<String>()
        var current: android.view.View? = view
        repeat(limit) {
            val node = current ?: return@repeat
            path.add(
                node.javaClass.name + "#" +
                    compatibilityResourceName(node)
            )
            current = node.parent as? android.view.View
        }
        return path.joinToString(">")
    }

    private fun logCompatibilityRecyclerAdapter(
        view: android.view.View?,
        adapterHint: Any?,
        source: String
    ) {
        if (!ENABLE_DEEP_COMPAT_DIAGNOSTICS) return
        if (view == null) {
            return
        }

        val adapter = adapterHint ?: runCatching {
            view.javaClass.methods
                .firstOrNull {
                    it.name == "getAdapter" &&
                        it.parameterCount == 0
                }
                ?.invoke(view)
        }.getOrNull() ?: return

        val resourceName = compatibilityResourceName(view)
        if (resourceName !in COMPAT_RELEVANT_RECYCLER_IDS) {
            return
        }
        val surfaceKey = adapter.javaClass.name + "|" + resourceName
        val shouldLog = synchronized(compatibilityRecyclerProbeSurfaces) {
            if (compatibilityRecyclerProbeSurfaces.size >=
                MAX_COMPAT_RECYCLER_SURFACES
            ) {
                false
            } else {
                compatibilityRecyclerProbeSurfaces.add(surfaceKey)
            }
        }
        if (!shouldLog) {
            return
        }

        val itemCount = runCatching {
            adapter.javaClass.methods
                .firstOrNull {
                    it.name == "getItemCount" &&
                        it.parameterCount == 0
                }
                ?.invoke(adapter)
        }.getOrNull()?.toString() ?: "unknown"

        Log.i(
            "GoneSmartCompat",
            "GMMP RECYCLER ADAPTER | source=$source" +
                " | view=${view.javaClass.name}" +
                " | resource=$resourceName" +
                " | path=${compatibilityViewPath(view)}" +
                " | adapter=${adapter.javaClass.name}" +
                " | itemCount=$itemCount"
        )
        logCompatibilityClassStructure(
            marker = "GMMP RECYCLER ADAPTER CLASS",
            requestedName = adapter.javaClass.name,
            type = adapter.javaClass,
            instance = adapter
        )

        scheduleCompatibilityRecyclerSnapshots(
            view = view,
            expectedAdapter = adapter,
            resourceName = resourceName
        )
    }

    /**
     * GMMP 4.2.1: native op3 is the main Playlist page, native ls4 is the
     * Smart Playlist page. Both inherit the AndroidX Fragment's ORIGINAL
     * performCreateView(LayoutInflater,ViewGroup,Bundle):void boundary.
     *
     * IMPORTANT: performCreateView returns void on the verified GMMP 4.2.1
     * APK. The native Fragment stores its result as mView, exposed by its
     * concrete getView(): View method. Returning View was a real regression
     * which prevented the first-frame hook from installing.
     *
     * RecyclerView.setAdapter and onAttachedToWindow are sometimes TOO LATE
     * to prevent the very first raw native tab frame. Observe the created
     * root from getView() of the verified native tab fragment *before*
     * FragmentManager attaches it to the window. Only locate its exact
     * native RecyclerView resource; never suppress drawing for other tabs
     * or run a view-tree walk on every frame.
     */
    private fun installNativePlaylistFragmentFirstFrameHook(
        param: PackageReadyParam
    ) {
        val loader = param.classLoader
        val playlistFragment = loader.loadClass("op3")
        val smartFragment = loader.loadClass("ls4")
        val candidates = generateSequence<Class<*>>(smartFragment) {
            it.superclass
        }.mapNotNull { owner ->
            runCatching {
                owner.getDeclaredMethod(
                    "performCreateView",
                    android.view.LayoutInflater::class.java,
                    android.view.ViewGroup::class.java,
                    android.os.Bundle::class.java
                )
            }.getOrNull()
        }.toList()
        val createView = candidates.singleOrNull()
            ?: error("GMMP native Fragment.performCreateView is ambiguous")
        // Both signatures are independently verified in the actual host
        // APK: androidx.fragment.app.f.performCreateView(...): void and
        // androidx.fragment.app.f.getView(): android.view.View.
        val getView = createView.declaringClass.getDeclaredMethod("getView")
        require(
            NativeFragmentViewLifecyclePolicy.accepts(
                createView.returnType,
                getView.returnType,
                android.view.View::class.java
            )
        ) {
            "GMMP native Fragment lifecycle method signature unavailable"
        }
        createView.isAccessible = true
        getView.isAccessible = true
        hook(createView).intercept { chain ->
            val result = chain.proceed()
            runCatching {
                val fragment = chain.getThisObject()
                val tab = when {
                    playlistFragment.isInstance(fragment) -> "playlist"
                    smartFragment.isInstance(fragment) -> "smart"
                    else -> null
                } ?: return@runCatching
                val root = getView.invoke(fragment) as? android.view.View
                if (root == null) {
                    Log.w(
                        "GoneSmartPlaylist",
                        "FOLDER FRAGMENT MASK | $tab root not created yet; " +
                            "native RecyclerView fallback retained"
                    )
                    return@runCatching
                }
                val list = NativePlaylistFragmentList.find(
                    root,
                    if (tab == "playlist") "playlistListRecyclerView"
                    else "smartListRecyclerView"
                )
                if (list == null) {
                    Log.w(
                        "GoneSmartPlaylist",
                        "FOLDER FRAGMENT MASK | $tab native RecyclerView " +
                            "not in fragment root; fallback retained"
                    )
                    return@runCatching
                }
                if (tab == "playlist") {
                    playlistFolderPreview.onNativePlaylistFragmentInflated(list)
                } else {
                    smartPlaylistFolderController.onNativeSmartFragmentInflated(list)
                }
                if (BuildConfig.DEBUG) {
                    Log.i(
                        "GoneSmartPlaylist",
                        "FOLDER FRAGMENT MASK | verified $tab surface " +
                            "at native view creation | alpha=" + list.alpha
                    )
                }
            }.onFailure {
                Log.w(
                    "GoneSmartPlaylist",
                    "FOLDER FRAGMENT MASK | native pre-attach unavailable",
                    it
                )
            }
            result
        }
        Log.i(
            "GoneSmartPlaylist",
            "FOLDER FRAGMENT MASK | native Playlist/Smart before first attach ready"
        )
    }

    /**
     * Observe the host RecyclerView lifecycle used by both folder surfaces.
     * The original native methods always run; GoneSmart only attaches its
     * already-verified folder chrome to the matching visible surface.
     */
    private fun installPlaylistSurfaceHooks(
        param: PackageReadyParam
    ) {
        runCatching {
            installNativePlaylistFragmentFirstFrameHook(param)
        }.onFailure {
            Log.w(
                "GoneSmartPlaylist",
                "FOLDER FRAGMENT MASK | install unavailable; RecyclerView fallback retained",
                it
            )
        }
        val recycler = param.classLoader.loadClass(
            "androidx.recyclerview.widget.RecyclerView"
        )
        val setAdapter = recycler.declaredMethods.firstOrNull {
            it.name == "setAdapter" && it.parameterCount == 1
        } ?: throw NoSuchMethodException("RecyclerView.setAdapter")
        setAdapter.isAccessible = true
        hook(setAdapter).intercept { chain ->
            runCatching {
                playlistFolderPreview.onNativePlaylistRecyclerPreparing(
                    chain.getThisObject() as? android.view.View,
                    chain.getArg(0)
                )
                smartPlaylistFolderController.onNativeSmartRecyclerPreparing(
                    chain.getThisObject() as? android.view.View,
                    chain.getArg(0)
                )
            }.onFailure {
                Log.w("GoneSmartSmartFolders", "SMART EARLY MASK | preparation unavailable", it)
            }
            val result = chain.proceed()
            runCatching {
                val list = chain.getThisObject() as? android.view.View
                logCompatibilityRecyclerAdapter(
                    view = list,
                    adapterHint = chain.getArg(0),
                    source = "setAdapter"
                )
                playlistFolderPreview.onNativeRecyclerObserved(list)
                smartPlaylistFolderController.onNativeRecyclerObserved(list)
            }.onFailure {
                Log.w("GoneSmartPlaylist", "FOLDER SURFACE | adapter observation failed", it)
            }
            result
        }

        val attach = recycler.declaredMethods.firstOrNull {
            it.name == "onAttachedToWindow" && it.parameterCount == 0
        } ?: throw NoSuchMethodException("RecyclerView.onAttachedToWindow")
        attach.isAccessible = true
        hook(attach).intercept { chain ->
            runCatching {
                playlistFolderPreview.onNativePlaylistRecyclerPreparing(
                    chain.getThisObject() as? android.view.View
                )
                smartPlaylistFolderController.onNativeSmartRecyclerAttaching(
                    chain.getThisObject() as? android.view.View
                )
            }.onFailure {
                Log.w(
                    "GoneSmartSmartFolders",
                    "SMART EARLY MASK | attach preparation unavailable", it
                )
            }
            val result = chain.proceed()
            runCatching {
                val list = chain.getThisObject() as? android.view.View
                logCompatibilityRecyclerAdapter(
                    view = list,
                    adapterHint = null,
                    source = "attach"
                )
                playlistFolderPreview.onNativeRecyclerObserved(list)
                smartPlaylistFolderController.onNativeRecyclerObserved(list)
            }.onFailure {
                Log.w("GoneSmartPlaylist", "FOLDER SURFACE | attach observation failed", it)
            }
            result
        }

        // The host and module can load AndroidX RecyclerView through separate
        // classloaders. Observe GMMP's ORIGINAL host callbacks here instead
        // of adding module RecyclerView listeners that can never attach to
        // the native AestheticRecyclerView instance.
        runCatching {
            val onScrolled = recycler.declaredMethods.firstOrNull {
                it.name == "onScrolled" &&
                    it.parameterCount == 2 &&
                    it.parameterTypes.all { type ->
                        type == Int::class.javaPrimitiveType
                    }
            } ?: throw NoSuchMethodException("RecyclerView.onScrolled(int,int)")
            onScrolled.isAccessible = true
            hook(onScrolled).intercept { chain ->
                val result = chain.proceed()
                smartPlaylistFolderController.onNativeRecyclerScrolled(
                    chain.getThisObject() as? android.view.View,
                    chain.getArg(1) as? Int ?: 0
                )
                result
            }

            val onTouch = recycler.declaredMethods.firstOrNull {
                it.name == "onTouchEvent" &&
                    it.parameterCount == 1 &&
                    android.view.MotionEvent::class.java.isAssignableFrom(
                        it.parameterTypes[0]
                    )
            } ?: throw NoSuchMethodException("RecyclerView.onTouchEvent(MotionEvent)")
            onTouch.isAccessible = true
            hook(onTouch).intercept { chain ->
                smartPlaylistFolderController.onNativeRecyclerTouch(
                    chain.getThisObject() as? android.view.View,
                    chain.getArg(0) as? android.view.MotionEvent
                )
                chain.proceed()
            }
            Log.i(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOST RECYCLER | onScrolled/onTouchEvent hooks ready"
            )
        }.onFailure {
            Log.w(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOST RECYCLER | hooks unavailable",
                it
            )
        }
        // DEX-confirmed on the supplied GMMP 4.2.0 APK, not a guess:
        // zn3 -> bw -> zw -> yw -> RecyclerView$h (native Adapter).
        // Hook ONLY the actual native Adapter's existing notification
        // methods and observe zn3 instances. This does not mutate GMMP
        // model lists, force refresh, or manufacture a fake UI event.
        runCatching {
            installNativePlaylistAdapterChangeHooks(param)
        }.onFailure {
            Log.w(
                "GoneSmartPlaylist",
                "FOLDER NATIVE ADAPTER EVENT | hooks unavailable;" +
                    " keeping pre-draw fallback",
                it
            )
        }

        // APK-proven: native playlist ActionMode callback yn3 extends n3.
        // Original n3.onDestroyActionMode invokes its own native reset.
        // Observe AFTER the original callback returns to clear our
        // presentation-only selection mirror on toolbar Back, Android
        // Back and completed original bulk actions alike.
        runCatching {
            val nativeBase = param.classLoader.loadClass("n3")
            val nativePlaylistMode = param.classLoader.loadClass("yn3")
            val nativeActionMode = param.classLoader.loadClass(
                "androidx.appcompat.view.ActionMode"
            )
            // Capture the actual host ActionMode so GoneSmart's newly
            // added Move menu can close GMMP's original selection without
            // leaving an orphan contextual toolbar. A native callback may
            // be inherited from n3; never instantiate a synthetic mode.
            listOf("onCreateActionMode", "onPrepareActionMode").forEach { name ->
                runCatching {
                    val observed = nativeBase.declaredMethods.firstOrNull {
                        it.name == name && it.parameterCount == 2 &&
                            it.parameterTypes[0] == nativeActionMode
                    } ?: return@runCatching
                    observed.isAccessible = true
                    hook(observed).intercept { chain ->
                        val original = chain.proceed()
                        if (nativePlaylistMode.isInstance(chain.getThisObject())) {
                            playlistFolderPreview.observeNativePlaylistActionMode(
                                chain.getArg(0)
                            )
                        }
                        original
                    }
                }.onFailure {
                    Log.w(
                        "GoneSmartPlaylist",
                        "PLAYLIST MOVE | native ActionMode capture unavailable: " +
                            name, it
                    )
                }
            }
            val destroy = nativeBase.getDeclaredMethod(
                "onDestroyActionMode", nativeActionMode
            ).apply { isAccessible = true }
            hook(destroy).intercept { chain ->
                val playlistSelection =
                    nativePlaylistMode.isInstance(chain.getThisObject())
                val result = chain.proceed()
                if (playlistSelection) {
                    playlistFolderPreview.onNativeMainActionModeDestroyed()
                }
                result
            }
            Log.i("GoneSmartPlaylist", "FOLDER MAIN SELECT | native finish hook ready")
        }.onFailure {
            Log.w(
                "GoneSmartPlaylist",
                "FOLDER MAIN SELECT | native finish hook unavailable",
                it
            )
        }

        Log.i(
            "GoneSmartPlaylist",
            "FOLDER SURFACE READY | native RecyclerView setAdapter/attach hooks"
        )
    }


    /**
     * Native GMMP RecyclerView's R8-renamed Adapter class is
     * androidx.recyclerview.widget.RecyclerView$h in the supplied
     * GMMP 4.2.0 APK. Its original public final notify* methods send
     * real update events, including when the player is idle and no
     * PreDraw callback runs for many seconds. Observing their RETURN is
     * safer than guessed polling intervals or synthetic notifications.
     */
    private fun installNativePlaylistAdapterChangeHooks(
        param: PackageReadyParam
    ) {
        val adapterBase = param.classLoader.loadClass(
            "androidx.recyclerview.widget.RecyclerView\$h"
        )
        val nativePlaylistClasses =
            GmmpPlaylistAdapterPolicy.verifiedClassNames.mapNotNull { name ->
                runCatching {
                    param.classLoader.loadClass(name)
                }.getOrNull()?.takeIf(adapterBase::isAssignableFrom)
            }
        check(nativePlaylistClasses.isNotEmpty()) {
            "No verified GMMP playlist Adapter candidate is available"
        }
        var installed = 0
        for ((name, argCount) in NativePlaylistAdapterEventPolicy.nativeMethods) {
            val method = adapterBase.declaredMethods.firstOrNull {
                it.name == name && it.parameterCount == argCount
            } ?: continue
            method.isAccessible = true
            hook(method).intercept { chain ->
                val result = chain.proceed()
                val instance = chain.getThisObject()
                if (nativePlaylistClasses.any { it.isInstance(instance) }) {
                    runCatching {
                        playlistFolderPreview.onNativePlaylistAdapterEvent(
                            instance, name
                        )
                    }.onFailure {
                        Log.w(
                            "GoneSmartPlaylist",
                            "FOLDER NATIVE ADAPTER EVENT | observer failed",
                            it
                        )
                    }
                } else if (BuildConfig.DEBUG &&
                    (instance.javaClass.simpleName == "pg1" ||
                        instance.javaClass.simpleName == "qg1")
                ) {
                    runCatching {
                        playlistFolderPreview.onNativeQuickNavAdapterEvent(
                            instance, name,
                            if (argCount >= 1) chain.getArg(0) as? Int else null,
                            if (argCount >= 2) chain.getArg(1) as? Int else
                                if (argCount == 1) 1 else null
                        )
                    }
                }
                result
            }
            installed++
        }
        if (installed != NativePlaylistAdapterEventPolicy.nativeMethods.size) {
            Log.w(
                "GoneSmartPlaylist",
                "FOLDER NATIVE ADAPTER EVENT | installed=" + installed +
                    "/" + NativePlaylistAdapterEventPolicy.nativeMethods.size +
                    "; pre-draw fallback still active"
            )
        } else {
            Log.i(
                "GoneSmartPlaylist",
                "FOLDER NATIVE ADAPTER EVENT | hooks installed=" + installed
            )
        }
    }

    /**
     * GMMP's verified vp3 lazy delegate resolves the configured
     * playlist_saveLocation via the version's preference getValue().
     * Unlike changing the global
     * setting or moving a newly-written M3U, a targeted thread-local
     * override affects ONLY the original create lambda's File(parent,name).
     * File writing (hp3.d) and GMMP's own rescan (t6.f) run untouched.
     */
    private fun aroundNativePhysicalCreation(
        surface: String,
        nativeLambda: Any,
        layout: NativePlaylistCreateBinding.Layout,
        nativeUnit: Any,
        proceed: () -> Any?
    ): Any? {
        val picker = surface == "picker"
        val target = playlistFolderPreview.physicalCreationTarget(picker)
            ?: return proceed()
        fun cancel(): Any? {
            playlistFolderPreview.blockUnsafeNativeCreation(picker)
            return nativeUnit
        }
        if (!playlistFolderPreview.nativeCreateRedirectReady(picker) ||
            !File(target.destination).isDirectory
        ) return cancel()

        val delegate = NativePlaylistCreateBinding.resolveDelegate(
            nativeLambda, layout
        ) ?: run {
            Log.w(
                "GoneSmartPlaylist",
                "FOLDER CREATE | configured root delegate unavailable | layout=$layout"
            )
            return cancel()
        }

        val originalRoot = runCatching {
            delegate.javaClass.getDeclaredMethod("getValue")
                .apply { isAccessible = true }
                .invoke(delegate) as? String
        }.getOrNull() ?: return cancel()
        if (originalRoot.contains("://") ||
            runCatching { File(originalRoot).canonicalPath }
                .getOrNull() != target.nativeRoot
        ) {
            Log.w(
                "GoneSmartPlaylist",
                "FOLDER CREATE | actual GMMP root differs from indexed root"
            )
            return cancel()
        }

        // Check that the precisely targeted native getter is REALLY hooked,
        // before executing the original callback that would write a file.
        val probe = nativePlaylistDestinationScope.withDestination(
            delegate, originalRoot, target.destination
        ) {
            delegate.javaClass.getDeclaredMethod("getValue")
                .apply { isAccessible = true }.invoke(delegate)
        }
        if (probe.value != target.destination || probe.substitutions == 0) {
            Log.w("GoneSmartPlaylist", "FOLDER CREATE | getter probe failed")
            return cancel()
        }

        val operation = nativePlaylistDestinationScope.withDestination(
            delegate, originalRoot, target.destination, proceed
        )
        if (operation.substitutions == 0) {
            // Not a false success: investigate if the native create callback
            // changes in a future GMMP version. Never move the file after.
            Log.e(
                "GoneSmartPlaylist",
                "FOLDER CREATE | native callback did not read intended delegate"
            )
        } else {
            Log.i(
                "GoneSmartPlaylist",
                "FOLDER CREATE | native destination substituted | surface=" +
                    surface
            )
        }
        return operation.value
    }

    /**
     * APK-verified GMMP 4.2.0/4.2.1 native create hooks. Both presenters each
     * construct File(parent, name + ".m3u") inside the original lambda. Do not
     * redirect either destination before both native transactions are known.
     * No user-entered name, path or playlist contents are logged.
     */
    private fun installNativePlaylistCreationHooks(
        param: PackageReadyParam
    ) {
        val layout = NativePlaylistCreateBinding.resolveLayout(param.classLoader)
        if (layout == null) {
            Log.w(
                "GoneSmartPlaylist",
                "NATIVE CREATE | no APK-verified playlist writer/getter layout; " +
                    "native root creation remains untouched"
            )
            playlistFolderPreview.setNativeCreateRedirectReady(false, false)
            return
        }
        val kotlinUnit = NativePlaylistCreateBinding.nativeUnit(
            param.classLoader, layout
        ) ?: run {
            Log.w("GoneSmartPlaylist", "NATIVE CREATE | Unit mapping unavailable")
            playlistFolderPreview.setNativeCreateRedirectReady(false, false)
            return
        }

        runCatching {
            val presenterType = param.classLoader.loadClass("tp3")
            val constructors = presenterType.declaredConstructors
            require(constructors.isNotEmpty()) {
                "tp3 has no declared constructors"
            }
            constructors.forEach { constructor ->
                constructor.isAccessible = true
                hook(constructor).intercept { chain ->
                    val result = chain.proceed()
                    NativeGmmpFolderCreator.observeMainPlaylistPresenter(
                        chain.getThisObject()
                    )
                    result
                }
            }

            // Secondary only. The device showed y2 alone can miss the live
            // presenter even though tp3 is already serving the Playlist tab.
            runCatching {
                val lifecycle = presenterType.getDeclaredMethod("y2")
                    .apply { isAccessible = true }
                hook(lifecycle).intercept { chain ->
                    NativeGmmpFolderCreator.observeMainPlaylistPresenter(
                        chain.getThisObject()
                    )
                    chain.proceed()
                }
            }

            Log.i(
                "GoneSmartPlaylist",
                "FOLDER CREATE SHELL | tp3 constructor observer installed" +
                    " | constructors=" + constructors.size
            )
        }.onFailure {
            Log.w(
                "GoneSmartPlaylist",
                "FOLDER CREATE SHELL | tp3 constructor observer unavailable",
                it
            )
        }

        val getterReady = runCatching {
            val nativeGetter = param.classLoader.loadClass(layout.preferenceGetter)
                .getDeclaredMethod("getValue").apply { isAccessible = true }
            hook(nativeGetter).intercept { chain ->
                nativePlaylistDestinationScope.overrideNativeGetter(
                    chain.getThisObject()
                ) { chain.proceed() }
            }
            Log.i(
                "GoneSmartPlaylist",
                "FOLDER CREATE | scoped native getter hook installed"
            )
            true
        }.onFailure {
            Log.e(
                "GoneSmartPlaylist",
                "FOLDER CREATE | scoped native getter unavailable",
                it
            )
        }.getOrDefault(false)
        val installedSurfaces = mutableSetOf<String>()
        listOf("sp3" to "main", layout.pickerCallback to "picker")
            .forEach { (name, surface) ->
            runCatching {
                val native = param.classLoader.loadClass(name)
                // Both APK-verified versions' create callbacks are Kotlin
                // Function2, with two Object arguments and one Object return.
                val invoke = native.getDeclaredMethod(
                    "invoke",
                    Any::class.java,
                    Any::class.java
                ).apply { isAccessible = true }
                hook(invoke).intercept { chain ->
                    Log.i(
                        "GoneSmartPlaylist",
                        "NATIVE CREATE | surface=$surface | entered"
                    )
                    try {
                        if (surface == "main" &&
                            NativeGmmpFolderCreator
                                .interceptNativeMainPlaylistCreate(
                                    chain.getThisObject(),
                                    chain.getArg(0),
                                    chain.getArg(1)
                                )
                        ) {
                            Log.i(
                                "GoneSmartPlaylist",
                                "NATIVE CREATE | surface=main | " +
                                    "consumed by folder shell"
                            )
                            return@intercept kotlinUnit
                        }

                        val createOnly = surface == "picker" &&
                            playlistController.canCreatePlaylistWithoutAdding()
                        val result = aroundNativePhysicalCreation(
                            surface, chain.getThisObject(), layout, kotlinUnit
                        ) {
                        if (!createOnly) {
                            chain.proceed()
                        } else {
                            // Both accepted picker callbacks copy their
                            // source selection into the native playlist writer.
                            // Temporarily substitute an
                            // empty source-list for THIS synchronous original
                            // GMMP create transaction and restore in finally.
                            // This preserves hp3.d, t6.f and GMMP's own
                            // filename validation / DB registration.
                            val target =
                                NativePlaylistCreateBinding.resolvePickerSelectedList(
                                    chain.getThisObject(), layout
                                )

                            if (target == null) {
                                Log.w(
                                    "GoneSmartPlaylist",
                                    "PICKER CREATE ONLY | selected-source unresolved; " +
                                        "create-only cancelled safely"
                                )
                                kotlinUnit
                            } else {
                                val (source, field, original) = target
                                val substituted = runCatching {
                                    field.set(source, emptyList<Any>())
                                    (field.get(source) as? List<*>)?.isEmpty() == true
                                }.getOrElse {
                                    Log.w(
                                        "GoneSmartPlaylist",
                                        "PICKER CREATE ONLY | source substitution blocked",
                                        it
                                    )
                                    false
                                }
                                if (!substituted) {
                                    runCatching { field.set(source, original) }
                                    Log.w(
                                        "GoneSmartPlaylist",
                                        "PICKER CREATE ONLY | source substitution rejected; " +
                                            "create-only cancelled safely"
                                    )
                                    kotlinUnit
                                } else {
                                    Log.i(
                                        "GoneSmartPlaylist",
                                        "PICKER CREATE ONLY | native source emptied for create"
                                    )
                                    try {
                                        playlistController.aroundPickerCreateOnly {
                                            chain.proceed()
                                        }
                                    } finally {
                                        runCatching {
                                            field.set(source, original)
                                        }.onFailure {
                                            Log.e(
                                                "GoneSmartPlaylist",
                                                "PICKER CREATE ONLY | restore source selection",
                                                it
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        }
                        Log.i(
                            "GoneSmartPlaylist",
                            "NATIVE CREATE | surface=$surface | returned"
                        )
                        result
                    } catch (error: Throwable) {
                        Log.w(
                            "GoneSmartPlaylist",
                            "NATIVE CREATE | surface=$surface | native exception",
                            error
                        )
                        throw error
                    }
                }
                installedSurfaces.add(surface)
                Log.i(
                    "GoneSmartPlaylist",
                    "NATIVE CREATE | surface=$surface | hook installed"
                )
            }.onFailure { error ->
                Log.w(
                    "GoneSmartPlaylist",
                    "NATIVE CREATE | surface=$surface | unavailable",
                    error
                )
            }
        }
        playlistFolderPreview.setNativeCreateRedirectReady(
            main = getterReady && "main" in installedSurfaces,
            picker = getterReady && "picker" in installedSurfaces
        )
    }

    private fun installSmartPlaylistFolderFeatureHooks(
        param: PackageReadyParam
    ) {
        val loader = param.classLoader

        runCatching {
            val presenter = loader.loadClass("ss4")
            val view = loader.loadClass("fo2")
            val method = presenter.getDeclaredMethod("P1", view)
                .apply { isAccessible = true }
            hook(method).intercept { chain ->
                smartPlaylistFolderController.capturePresenter(
                    chain.getThisObject()
                )
                chain.proceed()
            }
            Log.i(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOOK READY | ss4.P1 presenter capture"
            )
        }.onFailure {
            Log.w(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOOK MISSING | ss4.P1",
                it
            )
        }

        runCatching {
            // Native item path proven from GMMP 4.2.0:
            // ss4 -> j7 -> os4.j2(List<ws4>) -> ls4.y differ.b(List).
            // ls4.U(List) is List<t23> metadata configuration instead.
            val fragment = loader.loadClass("os4")
            val method = fragment.getDeclaredMethod(
                "j2",
                java.util.List::class.java
            ).apply { isAccessible = true }
            val canSuppressRootSubmit =
                method.returnType == java.lang.Void.TYPE
            hook(method).intercept { chain ->
                if (canSuppressRootSubmit &&
                    smartPlaylistFolderController
                        .shouldSuppressNativeSmartRootSubmission()
                ) {
                    smartPlaylistFolderController
                        .onNativeSmartRootSubmissionSuppressed()
                    null
                } else {
                    smartPlaylistFolderController.onNativeSmartListSubmitting()
                    val result = chain.proceed()
                    smartPlaylistFolderController.onNativeSmartListSubmitted()
                    result
                }
            }
            Log.i(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOOK READY | os4.j2 native ws4 submit"
            )
        }.onFailure {
            Log.w(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOOK MISSING | os4.j2",
                it
            )
        }

        runCatching {
            // r24: GMMP 4.2.1 can bypass os4.j2 on detail->Back and write its
            // physical Smart root straight into is4.x's AsyncListDiffer.
            // Hook only List->void boundaries owned by the AndroidX differ
            // field types of is4; runtime identity filtering in the controller
            // means unrelated AsyncListDiffer instances always proceed.
            val adapter = loader.loadClass("is4")
            val differTypes =
                generateSequence<Class<*>>(adapter) { it.superclass }
                    .flatMap { it.declaredFields.asSequence() }
                    .map { it.type }
                    .filter {
                        it.name.startsWith("androidx.recyclerview.widget.")
                    }
                    .distinct()
                    .toList()
            val submitMethods = differTypes.flatMap { type ->
                GmmpReflectionPolicy.callableMethods(type).filter {
                    !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                        it.parameterCount == 1 &&
                        java.util.List::class.java
                            .isAssignableFrom(it.parameterTypes[0]) &&
                        it.returnType == java.lang.Void.TYPE
                }
            }.distinctBy {
                it.declaringClass.name + "|" + it.name + "|" +
                    it.parameterTypes[0].name
            }
            require(submitMethods.isNotEmpty()) {
                "Smart AsyncListDiffer submit boundary unavailable"
            }
            submitMethods.forEach { submit ->
                submit.isAccessible = true
                hook(submit).intercept { chain ->
                    val incoming =
                        (chain.getArg(0) as? java.util.List<*>)
                            ?.toList()
                    if (incoming != null &&
                        smartPlaylistFolderController
                            .shouldSuppressNativeSmartDifferSubmission(
                                chain.getThisObject(),
                                incoming
                            )
                    ) {
                        smartPlaylistFolderController
                            .onNativeSmartDifferSubmissionSuppressed(
                                chain.getThisObject(),
                                incoming.size
                            )
                        null
                    } else {
                        chain.proceed()
                    }
                }
            }
            Log.i(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOOK READY | direct differ submit guard=" +
                    submitMethods.joinToString(",") {
                        it.declaringClass.name + "." + it.name
                    }
            )
        }.onFailure {
            Log.w(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOOK MISSING | direct differ submit guard",
                it
            )
        }

        runCatching {
            val callback = loader.loadClass("ss4\$b")
            val method = callback.getDeclaredMethod("invoke")
                .apply { isAccessible = true }
            hook(method).intercept { chain ->
                smartPlaylistFolderController.markNativeCreateRequested()
                chain.proceed()
            }
            Log.i(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOOK READY | original Smart add destination"
            )
        }.onFailure {
            Log.w(
                "GoneSmartSmartFolders",
                "SMART FOLDERS HOOK MISSING | ss4\$b.invoke",
                it
            )
        }

        runCatching {
            // APK-proven Smart context dispatch: nt4.c(Context, zn0, MenuItem)
            // receives the exact vs4 holder and therefore its exact ws4 model.
            val behavior = loader.loadClass("nt4")
            val holderBase = loader.loadClass("zn0")
            val method = behavior.getDeclaredMethod(
                "c",
                android.content.Context::class.java,
                holderBase,
                android.view.MenuItem::class.java
            ).apply { isAccessible = true }
            hook(method).intercept { chain ->
                if (smartPlaylistFolderController.interceptNativeContextMove(
                        chain.getArg(0) as? android.content.Context,
                        chain.getArg(1),
                        chain.getArg(2) as? android.view.MenuItem
                    )
                ) {
                    true
                } else {
                    chain.proceed()
                }
            }
            Log.i(
                "GoneSmartSmartFolders",
                "SMART MOVE HOOK READY | nt4.c native context dispatch"
            )
        }.onFailure {
            Log.w(
                "GoneSmartSmartFolders",
                "SMART MOVE HOOK MISSING | nt4.c",
                it
            )
        }

        runCatching {
            // APK-proven generic native selection: n3 stores selected ws4
            // models in s3.c -> s3$a.b and calls onActionItemClicked.
            val base = loader.loadClass("n3")
            val nativeMode = loader.loadClass(
                "androidx.appcompat.view.ActionMode"
            )
            val create = base.getDeclaredMethod(
                "onCreateActionMode",
                nativeMode,
                android.view.Menu::class.java
            ).apply { isAccessible = true }
            hook(create).intercept { chain ->
                val result = chain.proceed()
                smartPlaylistFolderController.onNativeSmartActionModeCreated(
                    chain.getThisObject(),
                    chain.getArg(1) as? android.view.Menu
                )
                result
            }
            val click = base.getDeclaredMethod(
                "onActionItemClicked",
                nativeMode,
                android.view.MenuItem::class.java
            ).apply { isAccessible = true }
            hook(click).intercept { chain ->
                if (smartPlaylistFolderController
                        .interceptNativeSmartActionModeMove(
                            chain.getThisObject(),
                            chain.getArg(0),
                            chain.getArg(1) as? android.view.MenuItem
                        )
                ) {
                    true
                } else {
                    chain.proceed()
                }
            }
            Log.i(
                "GoneSmartSmartFolders",
                "SMART MOVE HOOK READY | native n3 ActionMode selection"
            )
        }.onFailure {
            Log.w(
                "GoneSmartSmartFolders",
                "SMART MOVE HOOK MISSING | native n3 ActionMode",
                it
            )
        }
    }

    /**
     * Single writer hook for both independently-scoped features:
     * Smart-Playlist folders may retarget ONLY a brand-new root save,
     * then Playlist Bridge temporarily rewrites Bridge q-values for stock
     * GMMP compatibility. Re-entry is bounded and the native writer remains
     * the only code that serializes .spl files.
     */
    private fun installSmartPlaylistSaveMethodHook(
        method: Method
    ) {
        require(
            method.parameterCount == 1 &&
                method.parameterTypes[0] == File::class.java
        ) {
            "Resolved Smart writer does not accept exactly one File"
        }
        require(
            method.returnType == java.lang.Boolean.TYPE ||
                method.returnType == java.lang.Boolean::class.java ||
                method.returnType == java.lang.Void.TYPE
        ) {
            "Resolved Smart writer has unexpected return type"
        }
        method.isAccessible = true
        val key = method.declaringClass.name + "|" + method.name + "|" +
            method.returnType.name
        if (!smartPlaylistSaveHookKeys.add(key)) return

        runCatching {
            hook(method).intercept { chain ->
                val originalDestination = chain.getArg(0) as? File
                val depth = smartPlaylistSaveRedirectDepth.get()

                if (depth == 0) {
                    val redirected = smartPlaylistFolderController
                        .consumeRedirectedSaveDestination(originalDestination)
                    if (redirected != null &&
                        originalDestination != null &&
                        redirected.path != originalDestination.path
                    ) {
                        smartPlaylistSaveRedirectDepth.set(1)
                        try {
                            return@intercept method.invoke(
                                chain.getThisObject(),
                                redirected
                            )
                        } finally {
                            smartPlaylistSaveRedirectDepth.set(0)
                        }
                    }
                }

                val token = runCatching {
                    playlistBridgeController.preparePortableSave(
                        chain.getThisObject(),
                        originalDestination
                    )
                }.onFailure {
                    Log.w(
                        PLAYLIST_BRIDGE_TAG,
                        "BRIDGE SAVE | current Smart model mapping unavailable; " +
                            "native writer continues",
                        it
                    )
                }.getOrNull()
                try {
                    chain.proceed()
                } finally {
                    if (token != null) {
                        playlistBridgeController.restorePortableSave(token)
                    }
                }
            }

            Log.i(
                "GoneSmartSmartFolders",
                "SMART FOLDERS SAVE READY | writer=" +
                    method.declaringClass.name + "." + method.name +
                    " | return=" + method.returnType.name
            )
        }.onFailure {
            smartPlaylistSaveHookKeys.remove(key)
            throw it
        }
    }

    private fun installPlaylistBridgeHooks(
        param: PackageReadyParam
    ) {
        val loader = param.classLoader
        val bindingsReady = playlistBridgeController.configure(loader)
        var installed = 0
        installed += installPlaylistBridgeEditorHooks(loader)
        installed += installPlaylistBridgeEvaluationHook(loader)
        installed += installPlaylistBridgeRuleRowHooks(loader)

        playlistBridgeInfo(
            "BRIDGE READY | hooks=$installed | bindings=$bindingsReady" +
                " | enabled=${playlistBridgeController.isEnabled()}" +
                " | git=${BuildConfig.GIT_REVISION}"
        )
        if (bindingsReady && playlistBridgeController.isEnabled()) {
            runtimeReporter.reportEvent(
                GoneSmartRuntimeContract.CATEGORY_SYSTEM,
                "Playlist Link is available in the Smart-Playlist editor."
            )
        }
    }

    private fun installPlaylistBridgeEditorHooks(
        loader: ClassLoader
    ): Int {
        val targets = playlistBridgeController.hookTargets() ?: run {
            playlistBridgeWarn(
                "Smart editor hook targets unavailable",
                IllegalStateException("Playlist Bridge bindings missing")
            )
            return 0
        }
        var installed = 0

        runCatching {
            hook(targets.presenterConstructor).intercept { chain ->
                val context = chain.getArg(0) as? android.content.Context
                val result = chain.proceed()
                playlistBridgeController.capturePresenter(
                    chain.getThisObject(),
                    context
                )
                result
            }
            installed++
        }.onFailure {
            playlistBridgeWarn("Smart editor presenter hook unavailable", it)
        }

        runCatching {
            val performClick = android.view.View::class.java
                .getDeclaredMethod("performClick")
                .apply { isAccessible = true }
            hook(performClick).intercept { chain ->
                playlistBridgeController.observeNativeToolbarLinkClick(
                    chain.getThisObject() as? android.view.View
                )
                chain.proceed()
            }
            installed++
        }.onFailure {
            playlistBridgeWarn("Smart editor menuLink click observer unavailable", it)
        }

        targets.presenterLinkSmartPlaylist?.let { method ->
            runCatching {
                hook(method).intercept { chain ->
                    if (playlistBridgeController.shouldBypassNativeLinkHook()) {
                        return@intercept chain.proceed()
                    }
                    val edit = chain.getArg(0) as? Boolean == true
                    if (
                        playlistBridgeController.interceptNativeLinkAction(
                            chain.getThisObject(),
                            edit
                        )
                    ) {
                        null
                    } else {
                        chain.proceed()
                    }
                }
                installed++
            }.onFailure {
                playlistBridgeWarn("Smart link chooser hook unavailable", it)
            }
        }

        targets.chooserConsumerAccept?.let { method ->
            runCatching {
                hook(method).intercept { chain ->
                    // GMMP 4.2.1: this exact callback is the passively proven
                    // action boundary from the real native dialog stack.
                    if (
                        targets.presenterLinkSmartPlaylist == null &&
                        !playlistBridgeController.shouldBypassNativeLinkHook() &&
                        playlistBridgeController.interceptNativeChooserCallback(
                            chain.getThisObject(),
                            chain.getArg(0)
                        )
                    ) {
                        return@intercept null
                    }

                    val previous = playlistBridgeSmartChooserTitleDepth.get()
                    playlistBridgeSmartChooserTitleDepth.set(previous + 1)
                    try {
                        chain.proceed()
                    } finally {
                        playlistBridgeSmartChooserTitleDepth.set(previous)
                    }
                }
                installed++
            }.onFailure {
                playlistBridgeWarn("Smart chooser callback hook unavailable", it)
            }
        }

        // This native resource accessor is stable outside the remapped Smart
        // editor family. Keep it optional: title polish must never gate Link.
        runCatching {
            val basePresenterClass = loader.loadClass("bx")
            val method = basePresenterClass
                .getDeclaredMethod("K0", Integer.TYPE)
                .apply { isAccessible = true }
            hook(method).intercept { chain ->
                if (playlistBridgeSmartChooserTitleDepth.get() > 0) {
                    val id = chain.getArg(0) as? Int ?: 0
                    val context = playlistBridgeController.currentContext()
                    val resourceName = context?.takeIf {
                        NativeResourceIdPolicy.canResolveEntryName(id)
                    }?.let {
                        runCatching {
                            it.resources.getResourceEntryName(id)
                        }.getOrNull()
                    }
                    if (resourceName == "link_playlist") {
                        playlistBridgeController
                            .nativeSmartPlaylistLinkTitle()
                            ?.let { return@intercept it }
                    }
                }
                chain.proceed()
            }
            installed++
        }.onFailure {
            playlistBridgeWarn("Smart chooser title hook unavailable", it)
        }

        targets.ruleLabelFormatters.forEach { method ->
            runCatching {
                hook(method).intercept { chain ->
                    val original = chain.proceed() as? String
                    val rewritten =
                        playlistBridgeController.rewriteNativeSmartPlaylistRuleLabel(
                            chain.getArg(0),
                            original
                        )
                    if (rewritten != original) {
                        playlistBridgeInfo(
                            "BRIDGE RULE LABEL | formatter=" +
                                method.declaringClass.name + "." + method.name +
                                " | original=" + original +
                                " | rewritten=" + rewritten
                        )
                    }
                    rewritten
                }
                installed++
            }.onFailure {
                playlistBridgeWarn(
                    "Smart rule label hook unavailable: " +
                        method.declaringClass.name + "." + method.name,
                    it
                )
            }
        }

        return installed
    }


    private fun installPlaylistBridgeRuleRowHooks(loader: ClassLoader): Int {
        return runCatching {
            val recycler = loader.loadClass("androidx.recyclerview.widget.RecyclerView")
            val setAdapter = recycler.declaredMethods.firstOrNull {
                it.name == "setAdapter" && it.parameterCount == 1
            } ?: throw NoSuchMethodException("RecyclerView.setAdapter")
            setAdapter.isAccessible = true
            hook(setAdapter).intercept { chain ->
                val result = chain.proceed()
                val list = chain.getThisObject() as? android.view.View
                val adapter = chain.getArg(0)
                if (list != null && adapter != null &&
                    compatibilityResourceName(list) == "smartRuleListRecyclerView"
                ) {
                    installPlaylistBridgeConcreteRuleBindHooks(adapter)
                }
                result
            }
            playlistBridgeInfo(
                "BRIDGE RULE ROW | smartRuleListRecyclerView adapter observer ready"
            )
            1
        }.getOrElse {
            playlistBridgeWarn("Smart rule RecyclerView observer unavailable", it)
            0
        }
    }

    private fun installPlaylistBridgeConcreteRuleBindHooks(adapter: Any) {
        val methods = GmmpReflectionPolicy.callableMethods(adapter.javaClass)
            .filter { method ->
                !java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                    method.name == "onBindViewHolder" &&
                    method.returnType == Void.TYPE &&
                    method.parameterCount in 2..3 &&
                    method.parameterTypes.getOrNull(1) == Integer.TYPE
            }
            .distinctBy { method ->
                method.declaringClass.name + "|" + method.name + "|" +
                    method.parameterTypes.joinToString(",") { it.name }
            }
        methods.forEach { method ->
            val key = method.declaringClass.name + "|" + method.name + "|" +
                method.parameterTypes.joinToString(",") { it.name }
            if (!playlistBridgeRuleBindHookKeys.add(key)) return@forEach
            runCatching {
                method.isAccessible = true
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    val holder = chain.getArg(0)
                    val position = (chain.getArg(1) as? Number)?.toInt() ?: -1
                    val changed = runCatching {
                        playlistBridgeController.rewriteBoundNativeSmartRuleLabel(
                            chain.getThisObject(),
                            holder,
                            position
                        )
                    }.onFailure {
                        playlistBridgeWarn("Smart rule row label rewrite failed", it)
                    }.getOrDefault(false)
                    if (changed) {
                        playlistBridgeInfo(
                            "BRIDGE RULE ROW LABEL | adapter=" +
                                adapter.javaClass.name +
                                " | position=$position | rewritten=true"
                        )
                    }
                    result
                }
                playlistBridgeInfo(
                    "BRIDGE RULE ROW HOOK | adapter=" + adapter.javaClass.name +
                        " | method=" + method.declaringClass.name + "." + method.name
                )
            }.onFailure {
                playlistBridgeRuleBindHookKeys.remove(key)
                playlistBridgeWarn("Smart rule row bind hook unavailable", it)
            }
        }
    }

    private fun installPlaylistBridgeEvaluationHook(
        loader: ClassLoader
    ): Int {
        val method = playlistBridgeController.hookTargets()?.evaluationMethod
            ?: return 0
        return runCatching {
            hook(method).intercept { chain ->
                val rule = chain.getThisObject()
                if (!playlistBridgeController.isBridgeRule(rule) ||
                    !playlistBridgeController.isEnabled()
                ) {
                    return@intercept chain.proceed()
                }

                val started = SystemClock.elapsedRealtimeNanos()
                val result = runCatching {
                    playlistBridgeController.compile(rule)
                }.onFailure {
                    playlistBridgeWarn(
                        "Bridge rule compilation failed; using false predicate",
                        it
                    )
                }.getOrNull()
                    ?: playlistBridgeController.failClosedPredicate()
                    ?: throw IllegalStateException(
                        "Playlist Bridge fail-closed predicate unavailable"
                    )

                playlistBridgeInfo(
                    "RULE COMPILED | result=" + result.javaClass.name +
                        " | elapsedMs=" +
                        ((SystemClock.elapsedRealtimeNanos() - started) /
                            1_000_000L)
                )
                result
            }
            1
        }.getOrElse {
            playlistBridgeWarn("Bridge evaluation hook unavailable", it)
            0
        }
    }

    private fun playlistBridgeInfo(message: String) {
        Log.i(PLAYLIST_BRIDGE_TAG, message)
    }

    private fun playlistBridgeWarn(
        message: String,
        error: Throwable
    ) {
        Log.w(PLAYLIST_BRIDGE_TAG, message, error)
    }

    private fun installPlaylistMultiSelectHooks(
        param: PackageReadyParam
    ): Boolean {
        val pickerClass = param.classLoader.loadClass("bo3")

        val installedPickerMethods = mutableSetOf<String>()
        listOf("I3", "k2", "D1").forEach { name ->
            val method = pickerClass.declaredMethods
                .firstOrNull {
                    it.name == name && it.parameterCount == 0
                }

            if (method == null) {
                Log.w(
                    "GoneSmartPlaylist",
                    "PLAYLIST PICKER MAPPING | missing=bo3.$name()" +
                        " | noArgMethods=" +
                        GmmpReflectionDiagnostics.methods(
                            type = pickerClass,
                            limit = 28
                        ) {
                            it.parameterTypes.isEmpty()
                        }
                )
                return@forEach
            }

            method.isAccessible = true
            hook(method).intercept { chain ->
                if (name == "I3") {
                    playlistController.beginPicker(
                        chain.getThisObject()
                    )
                }

                val result = chain.proceed()
                try {
                    when (name) {
                        "k2" -> (result as? android.view.View)?.let {
                            playlistController.onFabFound(it)
                        }
                        "D1" -> (result as? android.view.View)?.let {
                            playlistController.onListFound(it)
                        }
                    }
                } catch (error: Throwable) {
                    Log.w(TAG, "Playlist $name observer failed", error)
                }
                result
            }
            installedPickerMethods.add(name)
        }

        val missingPickerMethods =
            listOf("I3", "k2", "D1")
                .filterNot(installedPickerMethods::contains)
        if (missingPickerMethods.isNotEmpty()) {
            Log.w(
                "GoneSmartPlaylist",
                "PLAYLIST PICKER MAPPING SUMMARY | missing=" +
                    missingPickerMethods.joinToString(",") +
                    " | hierarchy=" +
                    GmmpReflectionDiagnostics.hierarchy(pickerClass) +
                    " | constructors=" +
                    GmmpReflectionDiagnostics.constructors(
                        pickerClass,
                        limit = 20
                    ) +
                    " | fields=" +
                    GmmpReflectionDiagnostics.fields(
                        pickerClass,
                        limit = 40
                    ) +
                    " | declaredMethods=" +
                    GmmpReflectionDiagnostics.methods(
                        type = pickerClass,
                        limit = 64
                    ) {
                        it.declaringClass == pickerClass
                    }
            )
        }

        // go3.y2() constructs this native handler using the original
        // source selection (ho3). Capture it during picker startup. Keep this
        // independent from the remapped bo3 lifecycle so one missing boundary
        // cannot hide the rest of the 4.2.1 compatibility evidence.
        val nativeHandlerReady =
            runCatching {
                val handlerClass = param.classLoader.loadClass("io3")
                val nativeConstructor = handlerClass.declaredConstructors
                    .firstOrNull {
                        it.parameterTypes.size == 2 &&
                            it.parameterTypes[0].name == "ho3" &&
                            it.parameterTypes[1] == Boolean::class.javaPrimitiveType
                    } ?: throw NoSuchMethodException("io3(ho3, boolean)")

                nativeConstructor.isAccessible = true
                hook(nativeConstructor).intercept { chain ->
                    val result = chain.proceed()
                    playlistController.onNativeHandler(
                        chain.getThisObject()
                    )
                    result
                }
                true
            }.onFailure { error ->
                Log.w(
                    "GoneSmartPlaylist",
                    "PLAYLIST PICKER HANDLER MAPPING | io3(ho3,boolean) unavailable" +
                        " | constructors=" +
                        runCatching {
                            GmmpReflectionDiagnostics.constructors(
                                param.classLoader.loadClass("io3")
                            )
                        }.getOrDefault("class unavailable"),
                    error
                )
            }.getOrDefault(false)

        // 4.2.1: the native completion-callback constructor was remapped.
        // Install the j83 event-bus guard independently. Otherwise one
        // changed callback ABI silently disables the ENTIRE navigation
        // guard, letting a multi-add navigate back multiple times and
        // corrupt the visible Playlist toolbar/page stack.
        runCatching {
            val eventBusClass = param.classLoader.loadClass("f2")
            val emitEvent = eventBusClass.getDeclaredMethod(
                "b", Any::class.java
            ).apply { isAccessible = true }
            hook(emitEvent).intercept { chain ->
                val event = chain.getArg(0)
                if (playlistController.shouldSuppressPickerCreateCloseEvent(event) ||
                    playlistController.shouldSuppressNativeCloseEvent(event)
                ) null else chain.proceed()
            }
            playlistController.setPickerCloseGuardReady(true)
            Log.i(
                "GoneSmartPlaylist",
                "MULTI NAV READY | bounded native j83 close-event guard"
            )
        }.onFailure { error ->
            playlistController.setPickerCloseGuardReady(false)
            Log.e(TAG, "Playlist native close-event guard unavailable", error)
        }

        // Optional historical per-callback proof. If GMMP renamed the
        // constructor, the bounded active multi-add event guard above still
        // protects the UI, while native Toast identity remains the authority
        // for the completed destination count.
        runCatching {
            val callbackClass = param.classLoader.loadClass("jd")
            val constructor = callbackClass.declaredConstructors.singleOrNull {
                it.parameterTypes.size == 3 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            val invoke = callbackClass.declaredMethods.singleOrNull {
                it.name == "invoke" && it.parameterTypes.contentEquals(
                    arrayOf(Any::class.java)
                )
            }
            if (constructor == null || invoke == null) {
                Log.i(
                    "GoneSmartPlaylist",
                    "MULTI NAV | old callback ABI unavailable; " +
                        "event-bus guard and native-toast verification retained"
                )
            } else {
                constructor.isAccessible = true
                invoke.isAccessible = true
                hook(constructor).intercept { chain ->
                    val result = chain.proceed()
                    playlistController.onNativeResultCallbackConstructed(
                        chain.getThisObject(), chain.getArg(0)
                    )
                    result
                }
                hook(invoke).intercept { chain ->
                    playlistController.aroundNativeResultCallback(
                        chain.getThisObject()
                    ) { chain.proceed() }
                }
                Log.i(
                    "GoneSmartPlaylist",
                    "MULTI NAV | native callback evidence active"
                )
            }
        }.onFailure {
            Log.i(
                "GoneSmartPlaylist",
                "MULTI NAV | optional native callback observer unavailable"
            )
        }

        // Track GMMP's native 0-file message at Toast.makeText() only
        // when an EMPTY playlist was intentionally created in our picker.
        // The actual Toast.show() suppression stays identity-scoped so
        // unrelated native messages and normal playlist adds are untouched.
        runCatching {
            val nativeMakeText = android.widget.Toast::class.java
                .getDeclaredMethod(
                    "makeText",
                    android.content.Context::class.java,
                    CharSequence::class.java,
                    Int::class.javaPrimitiveType
                ).apply { isAccessible = true }
            hook(nativeMakeText).intercept { chain ->
                val result = chain.proceed()
                playlistController.onNativeToastConstructed(
                    result as? android.widget.Toast,
                    chain.getArg(0) as? android.content.Context,
                    chain.getArg(1) as? CharSequence
                )
                result
            }
            Log.i(
                "GoneSmartPlaylist",
                "PICKER CREATE ONLY | localized toast observer ready"
            )
        }.onFailure {
            Log.w(
                "GoneSmartPlaylist",
                "PICKER CREATE ONLY | native Toast construction unavailable",
                it
            )
        }

        // GMMP displays a native Toast for each playlist completion.
        // Hide only those Toast.show() calls made INSIDE the jd(mode=4)
        // callbacks tagged during GoneSmart multi-add. The controller
        // posts one aggregated Toast using GMMP's own app context once
        // all successful native completions have been observed.
        // The normal GMMP one-playlist operation is never affected.
        runCatching {
            val nativeToastShow = android.widget.Toast::class.java
                .getDeclaredMethod("show")
                .apply { isAccessible = true }
            hook(nativeToastShow).intercept { chain ->
                if (playlistController.shouldSuppressNativeResultToast(
                        chain.getThisObject() as? android.widget.Toast
                    )
                ) {
                    null
                } else if (trackMixController.shouldSuppressNativeToast(
                        chain.getThisObject() as? android.widget.Toast
                    )
                ) {
                    null
                } else {
                    chain.proceed()
                }
            }
            Log.i(
                "GoneSmartPlaylist",
                "MULTI TOAST READY | native results scoped to one summary"
            )
        }.onFailure { error ->
            Log.e(
                TAG,
                "Playlist native result Toast hook unavailable",
                error
            )
        }

        // GMMP can display the Auto-DJ rules-changed notification as a
        // Material Snackbar, not only as an Android Toast. Hide only its
        // short Track Mix transition window. Ordinary settings changes
        // and all notifications outside that window are untouched.
        runCatching {
            val snackClass = param.classLoader.loadClass(
                "com.google.android.material.snackbar.BaseTransientBottomBar"
            )
            val show = snackClass.getDeclaredMethod("show")
                .apply { isAccessible = true }
            hook(show).intercept { chain ->
                if (trackMixController.shouldSuppressNativeSnackbar()) {
                    Log.i(
                        "GoneSmartTrackMix",
                        "MIX POPUP | intermediate GMMP snackbar hidden"
                    )
                    null
                } else {
                    chain.proceed()
                }
            }
            Log.i("GoneSmartTrackMix", "MIX POPUP | snackbar guard ready")
        }.onFailure {
            Log.i(
                "GoneSmartTrackMix",
                "MIX POPUP | GMMP has no compatible snackbar hook"
            )
        }

        // 4.2.0 fast paths. These class names are explicitly optional:
        // a 4.2.1 R8 rename must NOT abort installation of the semantic
        // View dispatch hooks below.
        runCatching {
            val clickClass = param.classLoader.loadClass("xj5\$a")
            val clickMethod = clickClass.getDeclaredMethod(
                "onClick",
                android.view.View::class.java
            )
            clickMethod.isAccessible = true
            hook(clickMethod).intercept { chain ->
                val view = chain.getArg(0) as? android.view.View
                val intercepted = runCatching {
                    playlistFolderPreview.interceptPickerOverlayClick(view) ||
                        playlistController.onClick(view) ||
                        playlistFolderPreview.interceptNativePickerFabClick(view)
                }.getOrElse { error ->
                    Log.e(TAG, "Playlist click interception failed", error)
                    false
                }
    
                if (intercepted) null else chain.proceed()
            }
    
            val longClickClass = param.classLoader.loadClass("rk5\$a")
            val longClickMethod = longClickClass.getDeclaredMethod(
                "onLongClick",
                android.view.View::class.java
            )
            longClickMethod.isAccessible = true
            hook(longClickMethod).intercept { chain ->
                val view = chain.getArg(0) as? android.view.View
                val intercepted = runCatching {
                    playlistFolderPreview.interceptPickerOverlayLongClick(view) ||
                        playlistController.onLongClick(view)
                }.getOrElse { error ->
                    Log.e(TAG, "Playlist long-click interception failed", error)
                    false
                }
    
                if (intercepted) true else chain.proceed()
            }
    
    
        }.onFailure {
            Log.i(
                "GoneSmartPlaylist",
                "PLAYLIST INPUT MAPPING | legacy listener names unavailable; " +
                    "using semantic View dispatch"
            )
        }

        // 4.2.1 remapped the concrete OnClick/OnLongClick listener
        // classes. Hook Android's semantic dispatch boundary as a fallback:
        // the controller immediately rejects unrelated Views, while the
        // native listener still runs unchanged when GoneSmart returns false.
        runCatching {
            val performClick = android.view.View::class.java
                .getDeclaredMethod("performClick")
                .apply { isAccessible = true }
            hook(performClick).intercept { chain ->
                val view = chain.getThisObject() as? android.view.View
                val intercepted = runCatching {
                    playlistFolderPreview.interceptPickerOverlayClick(view) ||
                        playlistController.onClick(view) ||
                        playlistFolderPreview
                            .interceptNativePickerFabClick(view)
                }.getOrElse { error ->
                    Log.e(
                        TAG,
                        "Playlist semantic click interception failed",
                        error
                    )
                    false
                }
                if (intercepted) {
                    true
                } else {
                    val result = chain.proceed()
                    runCatching {
                        playlistFolderPreview
                            .onNativeActionModeClickCompleted(view)
                    }.onFailure { error ->
                        Log.w(
                            TAG,
                            "Playlist ActionMode click teardown failed",
                            error
                        )
                    }
                    result
                }
            }

            val performLongClick = android.view.View::class.java
                .getDeclaredMethod("performLongClick")
                .apply { isAccessible = true }
            hook(performLongClick).intercept { chain ->
                val view = chain.getThisObject() as? android.view.View
                val intercepted = runCatching {
                    playlistFolderPreview.interceptPickerOverlayLongClick(view) ||
                        playlistController.onLongClick(view)
                }.getOrElse { error ->
                    Log.e(
                        TAG,
                        "Playlist semantic long-click interception failed",
                        error
                    )
                    false
                }
                if (intercepted) true else chain.proceed()
            }
            Log.i(
                "GoneSmartPlaylist",
                "PLAYLIST INPUT MAPPING | semantic View dispatch hooks ready"
            )
        }.onFailure {
            Log.e(
                TAG,
                "Playlist semantic input hooks unavailable",
                it
            )
        }

        // GMMP reuses PlaylistAdd row views while scrolling. Refresh the
        // tint AFTER a native bind so no selected background can leak onto
        // an unrelated playlist occupying the same RecyclerView holder.
        runCatching {
            var bindHookCount = 0
            val boundAdapterNames = arrayListOf<String>()
            GmmpPlaylistAdapterPolicy.verifiedClassNames.forEach { className ->
                val adapterClass = runCatching {
                    param.classLoader.loadClass(className)
                }.getOrNull() ?: return@forEach
                val bindMethods = adapterClass.declaredMethods.filter { method ->
                    method.name == "N0" && method.parameterCount >= 1
                }
                bindMethods.forEach { method ->
                    method.isAccessible = true
                    hook(method).intercept { chain ->
                        val result = chain.proceed()
                        val args = (0 until method.parameterCount)
                            .map { index -> chain.getArg(index) }
                        val holder = args.firstOrNull {
                            it?.javaClass?.name == "jo3"
                        }
                        if (holder != null) {
                            playlistController.onRowBound(holder)
                        }
                        result
                    }
                    bindHookCount++
                }
                if (bindMethods.isNotEmpty()) {
                    boundAdapterNames += className
                }
            }
            Log.i(
                "GoneSmartPlaylist",
                "MULTI ROW BIND | native adapters=" +
                    boundAdapterNames.joinToString(",") +
                    " | N0 hooks=" + bindHookCount
            )
        }.onFailure { error ->
            Log.w(
                TAG,
                "Native row-bind hook unavailable; scroll observer remains active",
                error
            )
        }

        // The native FAB normally disappears while scrolling. Suppress
        // its hide animation only while GoneSmart multi-select is active.
        runCatching {
            val fabClass = param.classLoader.loadClass(
                "com.google.android.material.floatingactionbutton.FloatingActionButton"
            )
            fabClass.declaredMethods
                .filter {
                    it.name == "hide" &&
                        it.returnType == Void.TYPE
                }
                .forEach { method ->
                    method.isAccessible = true
                    hook(method).intercept { chain ->
                        if (
                            playlistController.shouldBlockFabHide(
                                chain.getThisObject()
                            )
                        ) {
                            null
                        } else {
                            chain.proceed()
                        }
                    }
                }
        }.onFailure { error ->
            Log.w(TAG, "FAB hide hook unavailable; layout pin remains", error)
        }

        // The Add-to-Playlist toolbar's own navigation button can bypass
        // OnBackPressedDispatcher. Preserve its original click everywhere
        // except inside an actual nested GoneSmart picker folder.
        runCatching {
            val performClick = android.view.View::class.java
                .getDeclaredMethod("performClick").apply {
                    isAccessible = true
                }
            hook(performClick).intercept { chain ->
                val clicked = chain.getThisObject() as? android.view.View
                if (clicked != null &&
                    playlistFolderPreview.consumePickerToolbarBack(clicked)
                ) true else chain.proceed()
            }
        }.onFailure {
            Log.w(TAG, "Picker native toolbar back hook unavailable", it)
        }

        runCatching {
            val backClass = param.classLoader.loadClass(
                "androidx.activity.OnBackPressedDispatcher"
            )
            val backMethod = backClass.getDeclaredMethod("onBackPressed")
            backMethod.isAccessible = true
            hook(backMethod).intercept { chain ->
                if (
                    playlistController.consumeBack() ||
                    playlistFolderPreview.consumeBack() ||
                    smartPlaylistFolderController.consumeBack()
                ) {
                    null
                } else {
                    chain.proceed()
                }
            }
        }.onFailure { error ->
            // GMMP's optimized APK may not ship the public AndroidX
            // dispatcher class. Fall back to the platform callback,
            // scoped to this injected GMMP process, so nested folder
            // navigation and multi-selection can still consume Back.
            Log.i(
                TAG,
                "Playlist AndroidX back dispatcher unavailable; " +
                    "trying Activity.onBackPressed"
            )
            runCatching {
                val method = android.app.Activity::class.java
                    .getDeclaredMethod("onBackPressed").apply {
                        isAccessible = true
                    }
                hook(method).intercept { chain ->
                    if (
                        playlistController.consumeBack() ||
                        playlistFolderPreview.consumeBack() ||
                        smartPlaylistFolderController.consumeBack()
                    ) null else chain.proceed()
                }
                Log.i(TAG, "Playlist platform back hook ready")
            }.onFailure {
                Log.w(TAG, "Playlist platform back hook unavailable", it)
            }
        }

        val pickerCoreReady =
            installedPickerMethods.containsAll(
                listOf("I3", "k2", "D1")
            ) && nativeHandlerReady

        Log.i(
            "GoneSmartPlaylist",
            "MULTI READY | native playlist multi-selection hooks" +
                " | ready=$pickerCoreReady" +
                " | pickerMethods=" +
                installedPickerMethods.sorted().joinToString(",")
                    .ifBlank { "none" } +
                " | nativeHandler=$nativeHandlerReady"
        )
        return pickerCoreReady
    }

    private fun initializeRemoteSettings() {

        try {

            val preferences =
                getRemotePreferences(
                    GoneSmartSettingsKeys.GROUP
                )

            remoteSettingsPreferences
                ?.unregisterOnSharedPreferenceChangeListener(
                    remoteSettingsListener
                )

            remoteSettingsPreferences =
                preferences

            options =
                GoneSmartOptions.fromPreferences(
                    preferences
                )

            preferences.registerOnSharedPreferenceChangeListener(
                remoteSettingsListener
            )

            Log.i(
                TAG,
                "Remote GoneSmart settings connected"
            )

        } catch (throwable: Throwable) {

            options =
                GoneSmartOptions()

            Log.w(
                TAG,
                "Remote GoneSmart settings unavailable; using defaults",
                throwable
            )
        }
    }

    private fun installPlaylistNavigationBadgeHook(
        param: PackageReadyParam
    ) {
        val activityClass =
            param.classLoader.loadClass(
                "gonemad.gmmp.ui.main.MainActivity"
            )
        val resumeMethod =
            findNoArgMethod(
                type = activityClass,
                name = "onResume"
            ).apply { isAccessible = true }

        hook(resumeMethod).intercept { chain ->
            val result = chain.proceed()
            (chain.getThisObject() as? Activity)?.let {
                playlistNavigationBadgeController.attach(it)
            }
            result
        }
        Log.i(
            "GoneSmartPlaylist",
            "FOLDER NAV BADGE | MainActivity observer ready"
        )
    }

    // Explicit, debug-only disposable-copy diagnostic. No production Apply or
    // write to an original path by the module. Native UI owns the requested edit.
    private val tagWriteObservationInstalled = AtomicBoolean(false)
    private data class TagTestFile(
        val file: File,
        val before: TagDiagnosticId3.Snapshot?,
        val mtime: Long,
        val indexBefore: TagTestIndex?,
        var optedIn: Boolean = false,
        var factory: TagDiagnosticProbe.Factory? = null
    )
    private data class TagTestIndex(val id: Long, val titleMarker: Boolean, val rating: Long,
        val played: Long, val skipped: Long, val added: Long)

    private fun tagTestIndex(file: File): TagTestIndex? = runCatching {
        val owner = trackMixAutoDj?.get() ?: return null
        // The direct 4.2.1 read-only carrier supports parameter-free SQL only.
        val path = file.path.replace("'", "''")
        GmmpReadOnlySql.query(owner, "SELECT song_id, track_name, song_rating, playcount, skipcount, track_date_added FROM tracks WHERE track_placeholder=0 AND track_uri='$path'") { c ->
            if (!c.moveToFirst()) return@query null
            val row = TagTestIndex(c.getLong(0), c.getString(1) == TagDiagnosticId3.MARKER,
                c.getLong(2), c.getLong(3), c.getLong(4), c.getLong(5))
            if (c.moveToNext()) null else row
        }
    }.getOrNull()

    private fun installTagWriteObservation(context: Context) {
        if (!BuildConfig.DEBUG || !tagWriteObservationInstalled.compareAndSet(false, true)) return
        val revision = BuildConfig.GIT_REVISION
        fun log(message: String) = Log.i(TAG, "TagWriteDiagnostic | revision=$revision | $message")
        runCatching {
            @Suppress("DEPRECATION")
            val version = context.packageManager.getPackageInfo(GMMP_PACKAGE, 0)
            if (version.versionName != GmmpCompatibilityPolicy.TESTED_VERSION || version.versionCode != 95618) return
            val loader = context.classLoader
            val worker = Class.forName("gonemad.gmmp.work.tag.TagEditWorker", false, loader)
            val boundary = TagWriteObservation.resolve(worker) ?: error("Unknown native editor shape")
            val factoryType = Class.forName("gonemad.gmmp.audioengine.GmaeTagFactory", false, loader)
            val factoryMethod = factoryType.declaredMethods.singleOrNull { m ->
                m.name == "createWriteableTag" && !Modifier.isStatic(m.modifiers) &&
                    m.parameterTypes.contentEquals(arrayOf<Class<*>>(Int::class.javaPrimitiveType!!, String::class.java, Boolean::class.javaPrimitiveType!!)) &&
                    m.returnType == boundary.tagType
            } ?: error("Unknown factory shape")
            val saveMethods = listOf("gonemad.gmmp.audioengine.Tag", "w91").map { name ->
                val type = Class.forName(name, false, loader)
                check(boundary.tagType.isAssignableFrom(type))
                TagWriteObservation.save(type)?.takeIf { it.declaringClass == type }
                    ?: error("Unknown native save shape")
            }
            val current = ThreadLocal<TagTestFile>()
            val session = ThreadLocal<TagWriteObservation.Session>()
            val claimedPaths = mutableSetOf<String>()
            // Capture the exact native factory receiver and parameters during a real save.
            hook(factoryMethod).intercept { chain ->
                val result = chain.proceed()
                val file = current.get()
                if (file != null && result != null && boundary.tagType.isInstance(result)) runCatching {
                    val receiver = chain.getThisObject() ?: return@runCatching
                    val type = chain.getArg(1) as? String ?: return@runCatching
                    val flag = chain.getArg(2) as? Boolean ?: return@runCatching
                    file.factory = TagDiagnosticProbe.Factory(receiver, factoryMethod, type, flag)
                }
                result
            }
            hook(boundary.field).intercept { chain ->
                if (current.get() != null) {
                    val key = chain.getArg(1) as? String
                    session.get()?.field(key, chain.getArg(0)?.javaClass)
                    if (key == "trackname" && chain.getArg(2) == TagDiagnosticId3.MARKER) current.get()?.optedIn = true
                }
                chain.proceed()
            }
            saveMethods.forEach { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    if (current.get() != null) session.get()?.saved(result)
                    result
                }
            }
            hook(boundary.file).intercept { chain ->
                val file = TagDiagnosticId3.eligible(chain.getArg(0) as? String)
                    ?: return@intercept chain.proceed()
                if (synchronized(claimedPaths) { claimedPaths.size >= 2 || file.path in claimedPaths }) return@intercept chain.proceed()
                val before = runCatching { TagDiagnosticId3.read(file) }.getOrNull()
                val test = TagTestFile(file, before, file.lastModified(), tagTestIndex(file))
                val observed = TagWriteObservation.Session().apply { file() }
                current.set(test)
                session.set(observed)
                var returned = false
                try {
                    val result = chain.proceed()
                    returned = true
                    result
                } finally {
                    current.remove()
                    session.remove()
                    if (test.optedIn && synchronized(claimedPaths) { claimedPaths.size < 2 && claimedPaths.add(file.path) }) runCatching {
                        val number = synchronized(claimedPaths) { claimedPaths.size }
                        log("copy=$number | native manual edit returned=$returned | ${observed.summary()} | factoryObserved=${test.factory != null}")
                        val after = runCatching { TagDiagnosticId3.read(file) }.getOrNull()
                        if (before == null || after == null) log("copy=$number | raw comparison unavailable (unsupported ID3 structure or access)")
                        else log("copy=$number | manual raw titleMarker=${after.text("TIT2") == TagDiagnosticId3.MARKER} | version=${before.version}->${after.version} | tailSame=${before.unchangedTail(after)} | changedFrames=${before.changedFrames(after)} | mtimeSame=${test.mtime == file.lastModified()}")
                        // The caller's native work must not wait for additional tests or index refresh.
                        tagAuditExecutor.execute {
                            if (before != null) runCatching {
                                TagDiagnosticProbe.run(context, before, test.factory, boundary.tagType) { log("copy=$number | $it") }
                            }.onFailure { log("copy=$number | isolated probe failed: ${it.javaClass.simpleName}") }
                            else log("copy=$number | isolated probe skipped: raw baseline unavailable")
                            log("copy=$number | indexBefore=${test.indexBefore != null}")
                            for (attempt in 1..3) {
                                try { Thread.sleep(2000L) } catch (_: InterruptedException) { break }
                                val now = tagTestIndex(file)
                                val old = test.indexBefore
                                log("copy=$number | indexAttempt=$attempt | found=${now != null} | titleMarker=${now?.titleMarker} | idSame=${old?.let { now?.id == it.id }} | ratingSame=${old?.let { now?.rating == it.rating }} | playcountSame=${old?.let { now?.played == it.played }} | skipcountSame=${old?.let { now?.skipped == it.skipped }} | addedSame=${old?.let { now?.added == it.added }}")
                                if (now?.titleMarker == true) break
                            }
                            log("copy=$number | diagnostic complete")
                            runCatching { runtimeReporter.reportEvent(GoneSmartRuntimeContract.CATEGORY_SYSTEM,
                                "Native test-copy diagnostic complete. Export the diagnostic log.") }
                        }
                    }.onFailure { log("diagnostic scheduling failed: ${it.javaClass.simpleName}") }
                }
            }
            log("ready | edit title to '${TagDiagnosticId3.MARKER}' in Tests folder (max two MP3s)")
        }.onFailure {
            Log.w(TAG, "TagWriteDiagnostic | revision=$revision | unavailable: " + it.javaClass.simpleName)
        }
    }

    // Restrict the optional notification to the unique manifest scanner service.
    // Never intercept the Service base class or inspect per-file callbacks.
    @Suppress("DEPRECATION")
    private fun observeScannerEnd(base: Context) {
        val service = base.packageManager.getPackageInfo(GMMP_PACKAGE,
            android.content.pm.PackageManager.GET_SERVICES).services.orEmpty()
            .singleOrNull { it.name.substringAfterLast('.') == "ScannerService" } ?: return
        val type = base.classLoader.loadClass(service.name)
        if (!android.app.Service::class.java.isAssignableFrom(type)) return
        val destroy = type.getDeclaredMethod("onDestroy")
        hook(destroy).intercept { chain ->
            val result = chain.proceed()
            tagAuditExecutor.execute {
                runCatching {
                    gmmpLibraryReader.clearCache()
                    val token = remoteSettingsPreferences?.getString(DetailedMatchHistory.TOKEN_KEY, null)
                    if (!token.isNullOrBlank()) {
                        base.sendBroadcast(Intent(AudioLookup.IMPORT)
                            .setClassName(BuildConfig.APPLICATION_ID, GoneSmartEventReceiver::class.java.name)
                            .putExtra(DetailedMatchHistory.TOKEN_KEY, token))
                    }
                }.onFailure { Log.w(TAG, "LOCAL AUDIO | import notification unavailable") }
            }
            result
        }
        Log.i(TAG, "LOCAL AUDIO | GMMP scanner callback ready")
    }

    private fun installGmmpApplicationContextHook() {
        val attach = Application::class.java.getDeclaredMethod(
            "attach", Context::class.java
        ).apply { isAccessible = true }
        hook(attach).intercept { chain ->
            val base = (chain.getArg(0) as? Context)
                ?.takeIf { it.packageName == GMMP_PACKAGE }
            val result = chain.proceed()
            if (base != null) {
                // The base Context is already attached; Application's
                // applicationContext can still be null at this lifecycle step.
                gmmpAppContext = base
                ensureWrappedRequestReceiver(base)
                runCatching { observeScannerEnd(base) }
                    .onFailure { Log.i(TAG, "LOCAL AUDIO | scanner callback unavailable") }
                installTagWriteObservation(base)
                Log.i(TAG, "GMMP APP CONTEXT | source=Application.attach" +
                    " | available=true")
            }
            result
        }
    }

    private fun installPlayerBadgeHook(
        param: PackageReadyParam
    ) {

        val activityClass =
            param.classLoader.loadClass(
                "gonemad.gmmp.ui.main.MainActivity"
            )

        val resumeMethod =
            findNoArgMethod(
                type = activityClass,
                name = "onResume"
            )

        resumeMethod.isAccessible =
            true

        hook(
            resumeMethod
        ).intercept { chain ->

            val result =
                chain.proceed()

            val activity =
                chain.getThisObject()
                    as? Activity

            if (
                activity != null
            ) {

                gmmpAppContext = activity.applicationContext
                ensureWrappedRequestReceiver(activity.applicationContext)
                trackMixAutoDj?.get()?.let { autoDj ->
                    maybeCaptureWrapped(autoDj, userRequested = wrappedCaptureRequested)
                }
                statusNotifier.attachHostActivity(activity)
                playerBadgeController
                    .attach(
                        activity
                    )

                updatePlayerBadgeReadiness(
                    appendRuntimeEvent = false
                )
            }

            result
        }

        Log.i(
            TAG,
            "Player Auto-DJ badge hook installed successfully"
        )
    }

    private fun installStartupPrewarmHook(
        param: PackageReadyParam
    ) {

        val autoDjClass =
            param.classLoader.loadClass(
                "qr"
            )

        val constructor =
            autoDjClass
                .declaredConstructors
                .firstOrNull {
                    it.parameterTypes.size ==
                        2
                }
                ?: throw NoSuchMethodException(
                    "qr constructor with 2 parameters"
                )

        constructor.isAccessible =
            true

        hook(
            constructor
        ).intercept { chain ->

            val result =
                chain.proceed()

            chain
                .getThisObject()
                ?.let { autoDjInstance ->
                    trackMixAutoDj = WeakReference(autoDjInstance)
                    trackMixController.captureNativeAutoDj(
                        autoDjInstance
                    )
                    queueFlipController.captureNativeAutoDj(
                        autoDjInstance
                    )
                    scheduleCompatibilityRuntimeInstance(
                        marker = "GMMP AUTO DJ RUNTIME",
                        instance = autoDjInstance
                    )
                    startStartupPrewarm(
                        autoDjInstance
                    )
                    maybeCaptureWrapped(
                        autoDjInstance, userRequested = wrappedCaptureRequested
                    )
                    scheduleWrappedBoundary(autoDjInstance)
                }

            result
        }

        Log.i(
            TAG,
            "Startup cache prewarm hook installed successfully"
        )
    }

    private fun startStartupPrewarm(
        autoDjInstance: Any
    ) {

        if (
            !options.enabled
        ) {

            return
        }

        if (
            !startupPrewarmStarted.compareAndSet(
                false,
                true
            )
        ) {

            return
        }

        startupPrewarmRunning.set(
            true
        )

        val startedAt =
            SystemClock.elapsedRealtime()

        statusNotifier.showNativeDelayed(
            noticeKey = "cache-preparing",
            delayMs =
                STARTUP_PREWARM_STATUS_DELAY_MS,
            shouldShow = {
                startupPrewarmRunning.get()
            }
        )

        startupExecutor.execute {

            var success =
                false

            try {

                for (
                    attempt in
                    1..STARTUP_PREWARM_MAX_ATTEMPTS
                ) {

                    if (
                        !isAutoDjLibraryReady(
                            autoDjInstance
                        )
                    ) {

                        Thread.sleep(
                            STARTUP_PREWARM_RETRY_DELAY_MS
                        )

                        continue
                    }

                    try {

                        artistCatalog.ensureLoaded(
                            autoDjInstance
                        )

                        val library =
                            gmmpLibraryReader
                                .read(
                                    autoDjInstance
                                )

                        if (
                            library.isEmpty()
                        ) {
                            if (
                                gmmpLibraryReader
                                    .hasDeterministicMappingFailure()
                            ) {
                                Log.w(
                                    TAG,
                                    "STARTUP PREWARM STOPPED | GMMP library mapping unavailable for this build"
                                )
                                break
                            }

                            Thread.sleep(
                                STARTUP_PREWARM_RETRY_DELAY_MS
                            )

                            continue
                        }

                        val preparationResult =
                            localLibraryMatcher
                                .prepareLibrary(
                                    library
                                )

                        Log.i(
                            TAG,
                            "STARTUP PREWARM READY | " +
                                "library=${library.size} | " +
                                "index=$preparationResult"
                        )

                        scheduleInitialRecommendationPoolPrewarm(
                            autoDjInstance
                        )

                        success =
                            true

                        break

                    } catch (t: Throwable) {

                        Log.w(
                            TAG,
                            "Startup prewarm attempt $attempt failed",
                            t
                        )

                        Thread.sleep(
                            STARTUP_PREWARM_RETRY_DELAY_MS
                        )
                    }
                }

            } finally {

                startupPrewarmRunning.set(
                    false
                )

                val elapsedMs =
                    SystemClock.elapsedRealtime() -
                        startedAt

                if (
                    success &&
                    elapsedMs >=
                    STARTUP_PREWARM_STATUS_DELAY_MS
                ) {

                    statusNotifier.showNative("cache-ready")
                }

                if (
                    !success
                ) {

                    startupPrewarmStarted.set(
                        false
                    )

                    Log.w(
                        TAG,
                        "STARTUP PREWARM NOT READY | " +
                            "will retry on demand"
                    )
                }
            }
        }
    }

    private fun scheduleInitialRecommendationPoolPrewarm(
        autoDjInstance: Any
    ) {
        if (!options.enabled) return
        // Prewarm only during the existing once-per-startup cache phase.
        // A natural queue position change must never launch new provider calls.

        startupExecutor.execute {
            val startedAt = SystemClock.elapsedRealtime()
            val queueContext = readQueueContext(autoDjInstance) ?: return@execute
            val session = queueSessionTracker.observe(queueContext)
            val settings = gmmpAutoDjSettingsReader.read()
            val sizing = gmmpAutoDjSettingsReader.calculatePoolSizing(settings)

            if (
                session.isNewSession ||
                !recommendationPool.isForSession(session.sessionId)
            ) {
                resetRecommendationPoolForSession(session, sizing)
            } else {
                recommendationPool.configureTarget(
                    expectedSessionId = session.sessionId,
                    newTargetSize = sizing.targetSize
                )
            }

            if (
                recommendationPool.hasEnough(
                    expectedSessionId = session.sessionId,
                    count = 1,
                    excludedTrackIds = queueContext.items.map { it.track.id }.toSet()
                )
            ) {
                return@execute
            }

            val seeds = seedSelector.select(session)
            if (seeds.isEmpty()) return@execute

            Log.i(
                TAG,
                "SMART DJ INITIAL POOL PREWARM | session=${session.sessionId} | " +
                    "target=${sizing.targetSize} | seeds=${seeds.size}"
            )
            startPoolFill(
                seeds = seeds,
                autoDjInstance = autoDjInstance,
                queueContext = queueContext,
                session = session,
                sizing = sizing,
                background = true
            )
            Log.i(
                TAG,
                "SMART DJ INITIAL POOL PREWARM SCHEDULED | ms=" +
                    (SystemClock.elapsedRealtime() - startedAt)
            )
        }
    }

    private fun isAutoDjLibraryReady(
        autoDjInstance: Any
    ): Boolean {

        return try {

            val trackDaoField =
                findField(
                    type = autoDjInstance.javaClass,
                    name = "r"
                )

            trackDaoField.isAccessible =
                true

            trackDaoField.get(
                autoDjInstance
            ) != null

        } catch (
            _: Throwable
        ) {

            false
        }
    }

    private fun readQueueContext(autoDjInstance: Any): QueueContext? {
        val verifiedPosition = queueFlipController
            .verifiedPositionWriter(autoDjInstance)
            ?.read()
        return queueReader.read(autoDjInstance, verifiedPosition)
    }

    /**
     * Observes a real GMMP fallback without modifying any of its choices.
     * Failure/partial insertion is logged, never silently treated as success.
     */
    private fun auditNativeFallbackQueue(
        before: QueueContext?,
        after: QueueContext?,
        requested: Int,
        reason: String
    ) {
        fun rows(queue: QueueContext?) = queue?.items?.map {
            AutoDjNativeFallbackAuditPolicy.Row(
                entryId = it.queueEntryId,
                trackId = it.track.id,
                position = it.queuePosition
            )
        }
        val audit = AutoDjNativeFallbackAuditPolicy.audit(
            before = rows(before),
            after = rows(after),
            beforeCurrentEntryId = before?.currentItem?.queueEntryId,
            afterCurrentEntryId = after?.currentItem?.queueEntryId,
            requested = requested
        )
        Log.i(TAG, "SMART DJ NATIVE FALLBACK VERIFY | " +
            "trigger=$reason | verified=${audit.verified}" +
            " | status=${audit.status} | requested=$requested" +
            " | added=${audit.addedTrackIds.size}" +
            " | trackIds=${audit.addedTrackIds.joinToString(",")}" +
            " | beforeSize=${before?.items?.size ?: -1}" +
            " | afterSize=${after?.items?.size ?: -1}" +
            " | currentBefore=${before?.currentItem?.queueEntryId ?: -1L}" +
            " | currentAfter=${after?.currentItem?.queueEntryId ?: -1L}")
        if (!audit.verified) {
            Log.w(TAG, "SMART DJ NATIVE FALLBACK | native queue not verified" +
                " | reason=${audit.status} | trigger=$reason")
        }
    }

    /**
     * Bounded, passive check after a real queue-tail CURRENT transition.
     * The R86 device log proved that GMMP appended the correct next track
     * and returned a non-null AudioSource, but not that audio started.
     *
     * Probe once after 1.8 s; only if music is inactive and CURRENT is
     * unchanged, confirm once more after another 2.5 s. Neither probe
     * changes playback or causes a provider/queue request.
     */
    private fun scheduleAutoDjAudioTransitionProbe(
        autoDj: Any,
        currentPosition: Int,
        currentEntryId: Long
    ) {
        if (!options.enabled || currentPosition <= 0 || currentEntryId <= 0L) return
        val key = "${System.identityHashCode(autoDj)}:$currentEntryId"
        synchronized(audioTransitionProbeLock) {
            if (lastAudioTransitionProbeKey == key) return
            lastAudioTransitionProbeKey = key
        }
        val startedAt = SystemClock.elapsedRealtime()
        fun measureMainLoop(phase: String) {
            // A non-blocking main-looper acknowledgement distinguishes an
            // unresponsive UI thread from an internally stalled player.
            // No queue read or native API call runs on the main thread.
            val postedAt = SystemClock.elapsedRealtime()
            val acknowledged = AtomicBoolean(false)
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            val posted = mainHandler.post {
                acknowledged.set(true)
                Log.i(TAG, "SMART DJ UI LOOP PROBE | phase=$phase" +
                    " | acknowledged=true" +
                    " | latencyMs=${SystemClock.elapsedRealtime() - postedAt}")
            }
            if (!posted) {
                Log.w(TAG, "SMART DJ UI LOOP PROBE | phase=$phase" +
                    " | post-rejected=true")
                return
            }
            audioTransitionProbeExecutor.schedule({
                if (!acknowledged.get()) {
                    Log.w(TAG, "SMART DJ UI LOOP PROBE | phase=$phase" +
                        " | acknowledged=false | thresholdMs=1500" +
                        " | possible-main-loop-stall=true")
                }
            }, 1_500L, TimeUnit.MILLISECONDS)
        }
        fun snapshot(phase: String): Boolean {
            measureMainLoop(phase)
            val queue = readQueueContext(autoDj)
            val liveCurrent = queue?.currentItem
            val sameCurrent = liveCurrent?.queueEntryId == currentEntryId &&
                queue?.currentQueuePosition == currentPosition
            val audioActive = gmmpAppContext
                ?.let { isAudioInactive(it)?.not() }
            val status = AutoDjPlaybackTransitionProbePolicy.status(
                currentStillPlaying = sameCurrent,
                audioActive = audioActive
            )
            Log.i(TAG, "SMART DJ AUDIO TRANSITION PROBE | phase=$phase" +
                " | elapsedMs=${SystemClock.elapsedRealtime() - startedAt}" +
                " | currentExpected=$currentEntryId" +
                " | currentActual=${liveCurrent?.queueEntryId ?: -1L}" +
                " | trackId=${liveCurrent?.track?.id ?: -1L}" +
                " | queuePosition=${queue?.currentQueuePosition ?: -1}" +
                " | upcoming=${queue?.upcomingItems?.size ?: -1}" +
                " | audioActive=$audioActive | status=$status")
            return AutoDjPlaybackTransitionProbePolicy.shouldRecheck(
                currentStillPlaying = sameCurrent,
                audioActive = audioActive
            )
        }
        audioTransitionProbeExecutor.schedule({
            try {
                if (snapshot("initial-1800ms")) {
                    audioTransitionProbeExecutor.schedule({
                        runCatching { snapshot("confirm-4300ms") }
                            .onFailure {
                                Log.w(TAG, "SMART DJ AUDIO TRANSITION PROBE | " +
                                    "confirmation unavailable", it)
                            }
                    }, 2_500L, TimeUnit.MILLISECONDS)
                }
            } catch (failure: Throwable) {
                Log.w(TAG, "SMART DJ AUDIO TRANSITION PROBE | unavailable", failure)
            }
        }, 1_800L, TimeUnit.MILLISECONDS)
    }

    private fun isAudioInactive(context: Context): Boolean? = runCatching {
        (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
            ?.isMusicActive
            ?.not()
    }.getOrNull()

    private fun proceedNativeRefill(
        autoDjInstance: Any,
        proceed: () -> Any?
    ): Any? {
        val result = proceed()
        trackMixController.normalizeManagedQueueAfterNativeRefill(autoDjInstance)
        return result
    }

    /**
     * GMMP 4.2.1 APK inspection proves that MusicService.E2(service) computes
     * CURRENT+1 and passes its AudioSource to hn3.h0(sq,z). During a deferred
     * cold refill the original call can pass null before native insertion.
     * Observe that exact null assignment without delaying the native call.
     */
    private fun installNativeNextSourceRefreshHook(param: PackageReadyParam) {
        val serviceType = param.classLoader.loadClass(
            "gonemad.gmmp.playback.service.MusicService"
        )
        val playerType = param.classLoader.loadClass("hn3")
        val nativeBinding = NativeNextSourceBoundary.resolve(
            serviceType, playerType
        ) ?: error("No unique GMMP native next-source method shape")
        val nativeSourceSetter = nativeBinding.setter
        val nativeSourceRefresh = nativeBinding.refresh
        nativeNextSourceBoundaryObserved = false

        hook(nativeSourceSetter).intercept { chain ->
            nativeNextSourceWindow.get()?.let { window ->
                if (chain.getArg(0) == null) window.nullSourceObserved = true
                else window.nonNullSourceObserved = true
                if (!performingNextSourceRefresh.get() &&
                    !nativeNextSourceBoundaryObserved
                ) {
                    nativeNextSourceBoundaryObserved = true
                    Log.i(TAG, "SMART DJ NEXT SOURCE | natural setter correlation proven")
                }
            }
            chain.proceed()
        }
        hook(nativeSourceRefresh).intercept { chain ->
            val service = chain.getArg(0) ?: return@intercept chain.proceed()
            val sourceWindow = if (performingNextSourceRefresh.get()) {
                nativeNextSourceWindow.get()?.takeIf {
                    it.phase == "track-mix-refresh"
                } ?: NativeNextSourceWindow(refill = null, phase = "after-native-append")
            } else if (trackMixController.isWaitingForNativeFileNextSource() &&
                serviceType.isInstance(service)
            ) {
                // The first PLAY_FILE source calculation can happen before
                // the selected-seed provider search finishes. Observe its
                // real native null/nonnull result without holding playback.
                NativeNextSourceWindow(refill = null, phase = "track-mix-initial")
            } else {
                val observed = synchronized(deferredAutoDjLock) {
                    pendingDeferredAutoDjRefill?.takeIf {
                        options.enabled && it.hadNoUpcomingAtRequest
                    }?.let { it to it.nativeRefillStarted }
                }
                if (observed != null && serviceType.isInstance(service)) {
                    NativeNextSourceWindow(
                        refill = observed.first,
                        phase = if (observed.second) {
                            "native-after-cold-refill"
                        } else "initial-native-lookup"
                    )
                } else null
            }
            if (sourceWindow == null) return@intercept chain.proceed()
            val prior = nativeNextSourceWindow.get()
            nativeNextSourceWindow.set(sourceWindow)
            try {
                chain.proceed()
            } finally {
                nativeNextSourceWindow.set(prior)
                if (sourceWindow.phase == "track-mix-initial") {
                    trackMixController.observeNativeFileNextSource(
                        service,
                        wasNull = sourceWindow.nullSourceObserved,
                        wasNonNull = sourceWindow.nonNullSourceObserved
                    )
                } else if (sourceWindow.phase == "after-native-append") {
                    Log.i(TAG, "SMART DJ NEXT SOURCE REFRESH | " +
                        "nativeSourceNonNull=${sourceWindow.nonNullSourceObserved}" +
                        " | nativeSourceNull=${sourceWindow.nullSourceObserved}")
                } else if (sourceWindow.phase == "native-after-cold-refill" &&
                    sourceWindow.nonNullSourceObserved
                ) {
                    val pending = sourceWindow.refill
                    synchronized(deferredAutoDjLock) {
                        if (pending != null && pendingDeferredAutoDjRefill === pending) {
                            pending.nativeNextSourceRecovered = true
                        }
                    }
                } else if (sourceWindow.nullSourceObserved &&
                    sourceWindow.phase == "initial-native-lookup"
                ) {
                    val pending = sourceWindow.refill
                    synchronized(deferredAutoDjLock) {
                        if (pending != null &&
                            pendingDeferredAutoDjRefill === pending &&
                            !pending.nativeRefillStarted
                        ) {
                            pending.observedNullNextSource = true
                            pending.nativeSourceService = WeakReference(service)
                            Log.i(TAG, "SMART DJ NEXT SOURCE NULL OBSERVED | " +
                                "session=${pending.sessionId} | current=${pending.currentEntryId}")
                        }
                    }
                }
            }
        }
        verifiedNativeNextSourceRefresh = nativeSourceRefresh
        Log.i(TAG, "SMART DJ NEXT SOURCE REFRESH OBSERVING | " +
            "boundary=${nativeSourceRefresh.name}->${nativeSourceSetter.name}" +
            " | strategy=natural-callback-proof")
    }

    /** Refresh only CURRENT+1 after real GMMP insertion; never block Next. */
    private fun refreshNativeNextSourceAfterAppend(
        refill: DeferredAutoDjRefill,
        queueVerified: Boolean,
        afterNative: QueueContext?
    ) {
        val callback = verifiedNativeNextSourceRefresh
        val captured = synchronized(deferredAutoDjLock) {
            if (pendingDeferredAutoDjRefill !== refill) return
            NextSourceRefreshCapture(
                sawNull = refill.observedNullNextSource,
                nativeRecovered = refill.nativeNextSourceRecovered,
                service = refill.nativeSourceService?.get(),
                pendingManualNext = refill.replayNextPresses
            )
        }
        val context = gmmpAppContext
        val boundaryProven = nativeNextSourceBoundaryObserved
        val audioActive = context?.let { isAudioInactive(it)?.not() }
        val eligible = AutoDjNextSourceRefreshPolicy.shouldRefresh(
            hadNoUpcomingAtRequest = refill.hadNoUpcomingAtRequest,
            nativeNullSourceObserved = captured.sawNull,
            nativeSourceAlreadyRecovered = captured.nativeRecovered,
            nativeAppendVerified = queueVerified,
            originalCurrentEntryId = refill.currentEntryId,
            liveCurrentEntryId = afterNative?.currentItem?.queueEntryId,
            liveUpcomingCount = afterNative?.upcomingItems?.size ?: 0,
            audioActive = audioActive,
            pendingManualNextPresses = captured.pendingManualNext,
            sourceCallbackAvailable = callback != null && captured.service != null &&
                callback.parameterTypes[0].isInstance(captured.service),
            verifiedNativeSourceBoundary = boundaryProven
        )
        if (!eligible) {
            if (captured.sawNull) {
                Log.i(TAG, "SMART DJ NEXT SOURCE REFRESH | skipped=true" +
                    " | verified=$queueVerified | sameCurrent=" +
                    (afterNative?.currentItem?.queueEntryId == refill.currentEntryId) +
                    " | upcoming=${afterNative?.upcomingItems?.size ?: 0}" +
                    " | audioActive=$audioActive | manualNext=${captured.pendingManualNext}" +
                    " | sourceAvailable=${captured.service != null}" +
                    " | nativeRecovered=${captured.nativeRecovered}" +
                    " | nativeBoundaryProven=$boundaryProven")
            }
            return
        }
        try {
            performingNextSourceRefresh.set(true)
            Log.i(TAG, "SMART DJ NEXT SOURCE REFRESH | requested=true" +
                " | session=${refill.sessionId} | current=${refill.currentEntryId}")
            callback!!.invoke(null, captured.service)
        } catch (failure: Throwable) {
            Log.w(TAG, "SMART DJ NEXT SOURCE REFRESH | native calculation failed", failure)
        } finally {
            performingNextSourceRefresh.remove()
        }
    }

    /**
     * Resume only GMMP's *already proven* E2 next-source calculation after
     * qr.z has materialized a verified initial Track Mix follower. Nothing
     * blocks native Play or invokes a second provider/refill/play command.
     */
    private fun refreshTrackMixNativeNextSource(
        autoDj: Any,
        service: Any,
        currentEntryId: Long
    ): Boolean {
        val callback = verifiedNativeNextSourceRefresh
        val before = readQueueContext(autoDj)
        val appContext = gmmpAppContext
        val audioActive = appContext?.let { isAudioInactive(it)?.not() }
        val boundaryProven = nativeNextSourceBoundaryObserved
        val eligible = AutoDjNextSourceRefreshPolicy.shouldRefresh(
            hadNoUpcomingAtRequest = true,
            nativeNullSourceObserved = true,
            nativeSourceAlreadyRecovered = false,
            nativeAppendVerified = before?.currentItem?.queueEntryId == currentEntryId,
            originalCurrentEntryId = currentEntryId,
            liveCurrentEntryId = before?.currentItem?.queueEntryId,
            liveUpcomingCount = before?.upcomingItems?.size ?: 0,
            audioActive = audioActive,
            pendingManualNextPresses = 0,
            sourceCallbackAvailable = callback != null &&
                callback.parameterTypes.singleOrNull()?.isInstance(service) == true,
            verifiedNativeSourceBoundary = boundaryProven
        )
        if (!eligible) {
            Log.w(TAG, "MIX NATIVE FILE SOURCE REFRESH | eligible=false" +
                " | sameCurrent=${before?.currentItem?.queueEntryId == currentEntryId}" +
                " | upcoming=${before?.upcomingItems?.size ?: 0}" +
                " | audioActive=$audioActive | callback=${callback != null}" +
                " | nativeBoundaryProven=$boundaryProven")
            return false
        }
        val sourceWindow = NativeNextSourceWindow(
            refill = null, phase = "track-mix-refresh"
        )
        val previous = nativeNextSourceWindow.get()
        nativeNextSourceWindow.set(sourceWindow)
        performingNextSourceRefresh.set(true)
        return try {
            callback!!.invoke(null, service)
            val after = readQueueContext(autoDj)
            val queueUnchanged = after?.currentItem?.queueEntryId == currentEntryId &&
                before?.items?.map { it.queueEntryId to it.track.id } ==
                    after?.items?.map { it.queueEntryId to it.track.id }
            val verified = sourceWindow.nonNullSourceObserved &&
                !sourceWindow.nullSourceObserved && queueUnchanged
            Log.i(TAG, "MIX NATIVE FILE SOURCE REFRESH | verified=$verified" +
                " | nativeSourceNonNull=${sourceWindow.nonNullSourceObserved}" +
                " | nativeSourceNull=${sourceWindow.nullSourceObserved}" +
                " | queueUnchanged=$queueUnchanged")
            verified
        } catch (failure: Throwable) {
            Log.w(TAG, "MIX NATIVE FILE SOURCE REFRESH | native E2 failed", failure)
            false
        } finally {
            performingNextSourceRefresh.remove()
            nativeNextSourceWindow.set(previous)
        }
    }

    /**
     * One user Next intent per cold refill. The original GMMP event is never
     * held or replaced. Both the confirmed native command and any verified UI
     * click use this same coalescing boundary; the toast is posted to main.
     */
    private fun rememberDeferredAutoDjNext(context: Context?, source: String) {
        if (context == null) return
        val showNotice = synchronized(deferredAutoDjLock) {
            val pending = pendingDeferredAutoDjRefill?.takeIf {
                options.enabled && it.hadNoUpcomingAtRequest && !it.nativeRefillStarted
            } ?: return
            val first = pending.replayNextPresses == 0
            pending.replayNextPresses = DeferredAutoDjNextPolicy.increment(
                pending.replayNextPresses
            )
            pending.nextCommandContext = context.applicationContext
            Log.i(TAG, "SMART DJ DEFERRED NEXT | queued=${pending.replayNextPresses}" +
                " | coalesced=${!first} | source=$source | session=${pending.sessionId}")
            first
        }
        if (showNotice && options.showStatusMessages) {
            statusNotifier.showNative("searching-next")
        }
    }

    /**
     * GMMP 4.2.1 APK: its native command handler MusicService.l1(m63)
     * invokes MusicService.B1(boolean) for the end-of-queue Next path.
     * The device trace corroborates this command's `End of queue reached`
     * log followed by qr.z. Observe that path passively, and remember the
     * command only if qr.z then actually defers a cold empty-tail refill.
     * The View.performClick observer remains a harmless fallback for other
     * native player controls; neither path delays or replays a command here.
     */
    private fun installDeferredAutoDjNextHook(param: PackageReadyParam) {
        runCatching {
            val serviceType = param.classLoader.loadClass(
                "gonemad.gmmp.playback.service.MusicService"
            )
            val commandType = param.classLoader.loadClass("m63")
            val nativeCommand = serviceType.getDeclaredMethod("l1", commandType)
            val nativeQueueEnd = serviceType.getDeclaredMethod("B1", java.lang.Boolean.TYPE)
            require(nativeCommand.returnType == Void.TYPE &&
                nativeQueueEnd.returnType == java.lang.Boolean.TYPE &&
                !Modifier.isStatic(nativeCommand.modifiers) &&
                !Modifier.isStatic(nativeQueueEnd.modifiers)
            ) { "Native GMMP 4.2.1 Next command shape not verified" }
            nativeCommand.isAccessible = true
            nativeQueueEnd.isAccessible = true
            hook(nativeCommand).intercept { chain ->
                val priorScope = nativeNextCommandScope.get()
                val priorQueueEnd = nativeNextCommandAtQueueEnd.get()
                nativeNextCommandScope.set(true)
                nativeNextCommandAtQueueEnd.set(false)
                try {
                    chain.proceed()
                } finally {
                    nativeNextCommandScope.set(priorScope)
                    nativeNextCommandAtQueueEnd.set(priorQueueEnd)
                }
            }
            hook(nativeQueueEnd).intercept { chain ->
                if (nativeNextCommandScope.get()) nativeNextCommandAtQueueEnd.set(true)
                chain.proceed()
            }
        }.onFailure {
            Log.w(TAG, "SMART DJ DEFERRED NEXT | native command observer unavailable", it)
        }

        val click = View::class.java.getDeclaredMethod("performClick")
        hook(click).intercept { chain ->
            val pending = synchronized(deferredAutoDjLock) {
                pendingDeferredAutoDjRefill?.takeIf { options.enabled }
            }
            if (pending == null) return@intercept chain.proceed()

            val view = chain.getThisObject() as? View
                ?: return@intercept chain.proceed()
            if (view.context.packageName != GMMP_PACKAGE || !view.isShown) {
                return@intercept chain.proceed()
            }
            val entryName = runCatching {
                view.resources.getResourceEntryName(view.id)
            }.getOrNull()
            if (!DeferredAutoDjNextPolicy.isNativeNextButton(entryName)) {
                return@intercept chain.proceed()
            }

            val clicked = chain.proceed()
            if (clicked == true) {
                rememberDeferredAutoDjNext(view.context, "nativeButton=$entryName")
            }
            clicked
        }
    }

    private fun installAutoDjRefillHook(
        param: PackageReadyParam
    ) {

        val autoDjClass =
            param.classLoader.loadClass(
                "qr"
            )

        val refillMethod =
            autoDjClass.getDeclaredMethod(
                "z",
                Integer.TYPE
            )

        // The accepted R8 alias is evidence only. A remapped method with
        // the same name/argument but a different contract is not a refill.
        require(AutoDjNativeMethodShapePolicy.isRefill(refillMethod)) {
            "GMMP native Auto-DJ refill method shape is unverified"
        }

        refillMethod.isAccessible =
            true

        hook(
            refillMethod
        ).intercept { chain ->

            val requestedTracks =
                (chain.getArg(
                    0
                ) as? Int)
                    ?.coerceAtLeast(
                        1
                    )
                    ?: 1

            val refillStartedAt = SystemClock.elapsedRealtime()
            var timingCheckpoint = refillStartedAt
            fun logRefillTiming(phase: String) {
                val now = SystemClock.elapsedRealtime()
                Log.i(
                    TAG,
                    "SMART DJ TIMING | phase=$phase | deltaMs=" +
                        (now - timingCheckpoint) +
                        " | totalMs=" + (now - refillStartedAt) +
                        " | requested=$requestedTracks"
                )
                timingCheckpoint = now
            }

            val autoDjInstance =
                chain.getThisObject()

            if (autoDjInstance != null) {
                trackMixAutoDj = WeakReference(autoDjInstance)
                trackMixController.captureNativeAutoDj(autoDjInstance)
                queueFlipController.captureNativeAutoDj(autoDjInstance)
                maybeCaptureWrapped(
                    autoDjInstance, userRequested = wrappedCaptureRequested
                )
                scheduleWrappedBoundary(autoDjInstance)
                scheduleCompatibilityRuntimeInstance(
                    marker = "GMMP AUTO DJ RUNTIME",
                    instance = autoDjInstance
                )
                runCatching {
                    val queueField = findField(
                        type = autoDjInstance.javaClass,
                        name = "q"
                    ).apply { isAccessible = true }
                    scheduleCompatibilityRuntimeInstance(
                        marker = "GMMP QUEUE RUNTIME",
                        instance = queueField.get(autoDjInstance)
                    )
                    val trackDaoField = findField(
                        type = autoDjInstance.javaClass,
                        name = "r"
                    ).apply { isAccessible = true }
                    scheduleCompatibilityRuntimeInstance(
                        marker = "GMMP TRACK DAO RUNTIME",
                        instance = trackDaoField.get(autoDjInstance)
                    )
                }
                val zeroPoolBoundary =
                    trackMixController.prepareZeroPoolAtNativeRefill(
                        autoDj = autoDjInstance,
                        requestedTracks = requestedTracks
                    )
                if (zeroPoolBoundary != null) {
                    val zeroPoolResult = chain.proceed()
                    val completed = trackMixController.completeZeroPoolAtNativeRefill(
                        autoDj = autoDjInstance,
                        boundary = zeroPoolBoundary
                    )
                    if (!completed) {
                        Log.e(
                            "GoneSmartTrackMix",
                            "MIX ZERO-POOL REFILL BOUNDARY | completion failed after native qr.z"
                        )
                    }
                    return@intercept zeroPoolResult
                }

                val trackMixBootstrap =
                    trackMixController.bootstrapSelectionForNativeRefill(
                        autoDj = autoDjInstance,
                        requested = requestedTracks
                    )
                if (trackMixBootstrap != null) {
                    val beforeBootstrap = readQueueContext(autoDjInstance)
                    beforeBootstrap?.let { queueSessionTracker.observe(it) }
                    val bootstrapWindow = TrackMixBootstrapSelectionWindow(
                        sessionId = trackMixBootstrap.sessionId,
                        trackIds = trackMixBootstrap.trackIds
                    )
                    trackMixBootstrapSelectionWindow.set(bootstrapWindow)
                    val bootstrapResult = try {
                        chain.proceed()
                    } finally {
                        trackMixBootstrapSelectionWindow.remove()
                    }
                    val applied = bootstrapWindow.appliedTrackIds.toList()
                    trackMixController.onBootstrapNativeRefillFinished(applied)
                    val afterBootstrap = readQueueContext(autoDjInstance)
                    if (beforeBootstrap != null && afterBootstrap != null) {
                        val appended = queueSessionTracker.commitGeneratedAdditions(
                            beforeContext = beforeBootstrap,
                            afterContext = afterBootstrap,
                            origin = if (applied.isNotEmpty()) {
                                QueueEntryOrigin.GONESMART
                            } else {
                                QueueEntryOrigin.NATIVE_AUTO_DJ
                            }
                        )
                        if (applied.isNotEmpty() && appended.sortedBy { it.queuePosition }
                                .take(applied.size).map { it.track.id } == applied) {
                            ProviderMonitor.appended(applied)
                            pipelineExecutor.execute { publishProviderUpdate() }
                        }
                        logNewAutoDjQueueDuplicates(
                            beforeBootstrap, afterBootstrap,
                            if (applied.isNotEmpty()) QueueEntryOrigin.GONESMART
                            else QueueEntryOrigin.NATIVE_AUTO_DJ
                        )
                    }
                    Log.i(
                        "GoneSmartTrackMix",
                        "MIX PREPLAY NATIVE REFILL | requested=$requestedTracks | " +
                            "smartApplied=${applied.size} | nativeRemainder=" +
                            (requestedTracks - applied.size).coerceAtLeast(0)
                    )
                    return@intercept bootstrapResult
                }

                when (trackMixController.nativeRefillAction()) {
                    TrackMixInitialFillPolicy.NativeRefillAction.PASS_NATIVE -> {
                        // Before 4.2.1 seed isolation, GMMP still owns playback
                        // continuity. Do not route this natural refill through
                        // GoneSmart recommendation preparation and do not hold it:
                        // GMMP can query next/current+1 within tens of ms.
                        Log.i(
                            "GoneSmartTrackMix",
                            "MIX AUTO-DJ CONTINUITY | stage=WAIT_PLAY | " +
                                "native refill pass-through | requested=$requestedTracks"
                        )
                        return@intercept chain.proceed()
                    }
                    TrackMixInitialFillPolicy.NativeRefillAction.SUPPRESS -> {
                        return@intercept null
                    }
                    TrackMixInitialFillPolicy.NativeRefillAction.NORMAL -> Unit
                }
            }

            // The deferred cold-pool request itself coalesces while waiting.
            // Once a pool is available, this separate native single-flight
            // guard still protects against two simultaneous qr.z callers
            // selecting the same pending Track ID before either commits it.
            // Special Track Mix continuity/bootstrap paths have returned above.
            val guardSmartRefill = autoDjInstance != null && options.enabled
            if (guardSmartRefill && !autoDjRefillSingleFlight.tryEnter()) {
                // Another *native writer*, not a provider lookup, already
                // owns the refill. On a GMMP playback worker wait for its
                // actual completion, with a bounded fail-closed liveness wait.
                // The main thread must never wait for a competing worker.
                val joinResult = if (android.os.Looper.myLooper() ==
                    android.os.Looper.getMainLooper()
                ) null else autoDjRefillSingleFlight.joinActive()
                Log.i(
                    TAG,
                    "SMART DJ REFILL COALESCED | requested=$requestedTracks | " +
                        "another native refill already pending" +
                        " | join=${joinResult?.name ?: "main-thread-skipped"}"
                )
                return@intercept null
            }

            try {
                if (autoDjInstance != null &&
                    trackMixController.isNativeFileFallbackInitialRefill(autoDjInstance)
                ) {
                    Log.i(TAG, "SMART DJ NATIVE FILE FALLBACK PREFILL | " +
                        "direct-native=true | requested=$requestedTracks")
                    // No second provider search and no cold deferred refill:
                    // only GMMP's real fallback selections are appended.
                    return@intercept proceedNativeRefill(autoDjInstance) {
                        chain.proceed()
                    }
                }
                if (guardSmartRefill) {
                    trackMixController.onNativeAutoDjRefillRequested(requestedTracks)
                }

            Log.i(
                TAG,
                "========================================"
            )

            Log.i(
                TAG,
                "Auto-DJ requested $requestedTracks track(s)"
            )

            if (
                autoDjInstance == null
            ) {

                Log.w(
                    TAG,
                    "SMART DJ SUPPRESSED | Auto-DJ instance unavailable"
                )

                playerBadgeController
                    .setMode(
                        PlayerAutoDjBadgeController.Mode.FALLBACK
                    )

                Log.i(
                    TAG,
                    "========================================"
                )

                return@intercept null
            }

            if (
                !options.enabled
            ) {

                playerBadgeController
                    .setMode(
                        PlayerAutoDjBadgeController.Mode.NONE
                    )

                runtimeReporter.report(
                    mode = GoneSmartRuntimeContract.MODE_NONE,
                    message = "GoneSmart disabled. GMMP Auto-DJ is selecting tracks normally.",
                    appendEvent = false
                )

                return@intercept proceedNativeRefill(autoDjInstance) { chain.proceed() }
            }

            if (
                !startupPrewarmStarted.get()
            ) {

                startStartupPrewarm(
                    autoDjInstance
                )
            }

            val beforeContext =
                readQueueContext(autoDjInstance)
            logRefillTiming("queue-read-before")

            if (
                beforeContext == null
            ) {

                val state =
                    networkStateReader
                        .getState()

                val useNativeFallback =
                    state == GoneSmartNetworkState.OFFLINE ||
                        options.fallbackToNativeAutoDjWhenNoSuitableTracks

                playerBadgeController
                    .setMode(
                        PlayerAutoDjBadgeController.Mode.FALLBACK
                    )

                if (useNativeFallback) {
                    autoDjSelectionWindow.set(null)
                    val reason =
                        if (state == GoneSmartNetworkState.OFFLINE) {
                            "offline"
                        } else {
                            "queue mapping unavailable"
                        }
                    Log.i(
                        TAG,
                        "SMART DJ NATIVE FALLBACK | " +
                            "$reason; using original GMMP Auto-DJ"
                    )
                    runtimeReporter.report(
                        mode = GoneSmartRuntimeContract.MODE_FALLBACK,
                        message =
                            "Using GMMP Auto-DJ fallback while GoneSmart " +
                                "cannot read this queue.",
                        appendEvent = true
                    )
                    val result = proceedNativeRefill(autoDjInstance) { chain.proceed() }
                    auditNativeFallbackQueue(
                        before = null,
                        after = readQueueContext(autoDjInstance),
                        requested = requestedTracks,
                        reason = "queue-unavailable-$reason"
                    )
                    Log.i(
                        TAG,
                        "========================================"
                    )
                    return@intercept result
                }

                Log.w(
                    TAG,
                    "SMART DJ SUPPRESSED | queue context unavailable; " +
                        "native fallback disabled by GoneSmart settings"
                )

                Log.i(
                    TAG,
                    "========================================"
                )

                return@intercept null
            }

            val session =
                queueSessionTracker
                    .observe(
                        beforeContext
                    )

            logQueueSession(session)
            if (options.localListeningProviderEnabled && session.individualAdditions.isNotEmpty()) {
                pipelineExecutor.execute {
                    if (options.localListeningProviderEnabled) runCatching {
                        if (localDiscovery.observe(gmmpAppContext, session)) publishProviderUpdate()
                    }.onFailure { Log.w(TAG, "LOCAL LISTENING | observation unavailable") }
                }
            }

            val gmmpSettings =
                gmmpAutoDjSettingsReader
                    .read()

            val poolSizing =
                gmmpAutoDjSettingsReader
                    .calculatePoolSizing(
                        gmmpSettings
                    )

            if (
                session.isNewSession ||
                !recommendationPool.isForSession(
                    session.sessionId
                )
            ) {

                resetRecommendationPoolForSession(
                    session = session,
                    sizing = poolSizing
                )

            } else {

                recommendationPool
                    .configureTarget(
                        expectedSessionId = session.sessionId,
                        newTargetSize = poolSizing.targetSize
                    )
            }

            if (trackMixController.shouldDeferInitialSmartShortfall(
                    autoDj = autoDjInstance,
                    sessionId = session.sessionId,
                    queue = beforeContext
                )
            ) {
                // An accepted partial Track Mix is not a zero-match start.
                // Let its verified smart followers play before GMMP tries to
                // fill the remaining initial-size slot with native random
                // tracks. The next genuine Current change releases this gate.
                Log.i(TAG, "SMART DJ INITIAL SHORTFALL | " +
                    "native-padding=suppressed | session=${session.sessionId}" +
                    " | upcoming=${beforeContext.upcomingItems.size}")
                return@intercept null
            }

            Log.i(
                TAG,
                "GMMP AUTO-DJ SETTINGS | " +
                    "initial=${gmmpSettings.initialQueueSize} | " +
                    "upcoming=${gmmpSettings.upcomingTrackCount} | " +
                    "source=${gmmpSettings.source} | " +
                    "poolTarget=${poolSizing.targetSize} | " +
                    "lowWater=${poolSizing.lowWaterMark} | " +
                    "rescueTarget=${poolSizing.rescueCandidateTarget}"
            )

            val queueTrackIds =
                beforeContext
                    .items
                    .map {
                        it.track.id
                    }
                    .toSet()

            val networkState =
                networkStateReader
                    .getState()

            Log.i(
                TAG,
                "NETWORK STATE = $networkState"
            )

            val poolAlreadyReady =
                recommendationPool
                    .hasEnough(
                        expectedSessionId = session.sessionId,
                        count = 1,
                        excludedTrackIds = queueTrackIds
                    )

            updatePlayerBadgeReadiness(
                networkStateOverride = networkState,
                poolAvailableOverride = poolAlreadyReady,
                appendRuntimeEvent = false
            )

            // Offline no longer means immediate native fallback: give the
            // local Playlist Affinity provider one bounded background-pipeline
            // attempt first. The later failure branch still falls back natively.

            val seeds =
                seedSelector
                    .select(
                        session = session
                    )

            logSeeds(
                seeds
            )

            if (
                !poolAlreadyReady &&
                seeds.isEmpty()
            ) {

                playerBadgeController
                    .setMode(
                        PlayerAutoDjBadgeController.Mode.FALLBACK
                    )

                Log.w(
                    TAG,
                    "SMART DJ SUPPRESSED | " +
                        "no usable current-session seeds"
                )

                showSessionNoticeOnce(
                    sessionId = session.sessionId,
                    noticeKey = "no-seeds",
                    message = "GoneSmart could not build a recommendation context for this queue."
                )

                Log.i(
                    TAG,
                    "========================================"
                )

                return@intercept null
            }

            val poolReady =
                if (
                    poolAlreadyReady
                ) {

                    Log.i(
                        TAG,
                        "SMART DJ POOL HIT | " +
                            recommendationPool.describe(
                                session.sessionId
                            )
                    )

                    true

                } else if (performingDeferredAutoDjRefill.get()) {
                    // Already waited off-thread: use the completed pool or
                    // the normal native fallback/stop rule, without a repeat.
                    false

                } else {

                    if (deferColdAutoDjRefill(
                            autoDjInstance = autoDjInstance,
                            requestedTracks = requestedTracks,
                            seeds = seeds,
                            queueContext = beforeContext,
                            session = session,
                            sizing = poolSizing
                        )) {
                        if (DeferredAutoDjNextPolicy.shouldRememberNativeNext(
                                commandReachedQueueEnd = nativeNextCommandAtQueueEnd.get(),
                                hadNoUpcomingAtRequest = beforeContext.upcomingItems.isEmpty(),
                                nativeRefillStarted = synchronized(deferredAutoDjLock) {
                                    pendingDeferredAutoDjRefill?.nativeRefillStarted == true
                                }
                            )) {
                            rememberDeferredAutoDjNext(
                                gmmpAppContext, "native-MusicService-command"
                            )
                        }
                        logRefillTiming("cold-pool-deferred")
                        // The source/transport callback must return now. A
                        // synchronous hold here delayed real Next commands
                        // by 14-17 s in the R86 device recording.
                        Log.i(TAG, "SMART DJ DEFERRED REFILL | " +
                            "native transition released immediately")
                        return@intercept null
                    }

                    ensureRecommendationPoolReady(
                        seeds = seeds,
                        autoDjInstance = autoDjInstance,
                        queueContext = beforeContext,
                        session = session,
                        sizing = poolSizing,
                        requestedTracks = requestedTracks
                    )
                }

            logRefillTiming(
                if (poolAlreadyReady) "pool-hit" else "pool-ready-after-fill"
            )

            if (
                !poolReady
            ) {

                val stateAfterFailure =
                    networkStateReader
                        .getState()

                val shouldUseNativeFallback =
                    stateAfterFailure ==
                        GoneSmartNetworkState.OFFLINE ||
                        options.fallbackToNativeAutoDjWhenNoSuitableTracks

                if (
                    shouldUseNativeFallback
                ) {

                    val offline =
                        stateAfterFailure ==
                            GoneSmartNetworkState.OFFLINE

                    val reason =
                        if (offline) {
                            "connection unavailable while preparing recommendations"
                        } else {
                            "no sufficiently good GoneSmart library matches"
                        }

                    Log.i(
                        TAG,
                        "SMART DJ NATIVE FALLBACK | $reason"
                    )

                    showSessionNoticeOnce(
                        sessionId = session.sessionId,
                        noticeKey = if (offline) {
                            "offline-native-fallback"
                        } else {
                            "no-matches-native-fallback"
                        },
                        message = if (offline) {
                            "GoneSmart is offline. Using GMMP Auto-DJ fallback."
                        } else {
                            "GoneSmart found no suitable library matches. Using GMMP Auto-DJ fallback."
                        }
                    )

                    autoDjSelectionWindow.set(
                        null
                    )

                    playerBadgeController
                        .setMode(
                            PlayerAutoDjBadgeController.Mode.FALLBACK
                        )

                    runtimeReporter.report(
                        mode = GoneSmartRuntimeContract.MODE_FALLBACK,
                        message = if (offline) {
                            "Offline: using GMMP Auto-DJ fallback."
                        } else {
                            "No suitable GoneSmart match: using GMMP Auto-DJ fallback."
                        },
                        appendEvent = true
                    )

                    val result =
                        proceedNativeRefill(autoDjInstance) { chain.proceed() }

                    val afterContext =
                        readQueueContext(autoDjInstance)

                    auditNativeFallbackQueue(
                        before = beforeContext,
                        after = afterContext,
                        requested = requestedTracks,
                        reason = if (offline) "offline" else "confirmed-no-matches"
                    )

                    if (
                        afterContext != null
                    ) {

                        queueSessionTracker
                            .commitGeneratedAdditions(
                                beforeContext = beforeContext,
                                afterContext = afterContext,
                                origin = QueueEntryOrigin.NATIVE_AUTO_DJ
                            )

                        logAddedTracks(
                            beforeContext = beforeContext,
                            afterContext = afterContext,
                            origin = QueueEntryOrigin.NATIVE_AUTO_DJ
                        )
                    }

                    Log.i(
                        TAG,
                        "========================================"
                    )

                    return@intercept result
                }

                Log.w(
                    TAG,
                    "SMART DJ SUPPRESSED | " +
                        "no sufficiently good GoneSmart selection available; " +
                        "native online fallback disabled by GoneSmart settings"
                )

                showSessionNoticeOnce(
                    sessionId = session.sessionId,
                    noticeKey = "no-matches-stopped",
                    message = "GoneSmart found no suitable tracks in your library. Auto-DJ stopped."
                )

                playerBadgeController
                    .setMode(
                        PlayerAutoDjBadgeController.Mode.FALLBACK
                    )

                runtimeReporter.report(
                    mode = GoneSmartRuntimeContract.MODE_STOPPED,
                    message = "GoneSmart found no suitable local tracks and fallback is disabled.",
                    appendEvent = true
                )

                Log.i(
                    TAG,
                    "========================================"
                )

                return@intercept null
            }

            val selectionWindow = SelectionWindowContext(
                sessionId = session.sessionId,
                excludedTrackIds = queueTrackIds
            )
            val result =
                try {

                    autoDjSelectionWindow.set(selectionWindow)

                    proceedNativeRefill(autoDjInstance) { chain.proceed() }

                } finally {

                    autoDjSelectionWindow.set(
                        null
                    )
                }
            logRefillTiming("native-refill")

            val afterContext =
                readQueueContext(autoDjInstance)
            logRefillTiming("queue-read-after")

            if (
                afterContext != null
            ) {
                val previousEntryIds = beforeContext.items.mapTo(hashSetOf()) {
                    it.queueEntryId
                }
                val materialized = afterContext.items
                    .filter { it.queueEntryId !in previousEntryIds }
                    .sortedBy { it.queuePosition }
                    .map { it.track.id }
                if (materialized.isNotEmpty() && materialized == selectionWindow.selectedTrackIds) {
                    ProviderMonitor.appended(materialized)
                    pipelineExecutor.execute { publishProviderUpdate() }
                }
                if (selectionWindow.selectedTrackIds.isNotEmpty()) {
                    Log.i(TAG, "SMART DJ SELECT QUEUE VERIFY | " +
                        "matched=${materialized == selectionWindow.selectedTrackIds}" +
                        " | selected=${selectionWindow.selectedTrackIds}" +
                        " | appended=$materialized" +
                        " | session=${session.sessionId}")
                }

                queueSessionTracker
                    .commitGeneratedAdditions(
                        beforeContext = beforeContext,
                        afterContext = afterContext,
                        origin = QueueEntryOrigin.GONESMART
                    )

                logAddedTracks(
                    beforeContext = beforeContext,
                    afterContext = afterContext,
                    origin = QueueEntryOrigin.GONESMART
                )

                // Observe a real GMMP-owned last-song refill, not a
                // synthetic early qr.z() invocation. This is read-only and
                // can diagnose the decoder without changing playback.
                val lastCurrent = beforeContext.currentItem
                if (beforeContext.upcomingItems.isEmpty() &&
                    lastCurrent != null &&
                    AutoDjQueueAppendPolicy.confirmed(
                        before = beforeContext.items.map {
                            it.queueEntryId to it.queuePosition
                        },
                        after = afterContext.items.map {
                            it.queueEntryId to it.queuePosition
                        },
                        currentEntryId = lastCurrent.queueEntryId,
                        afterCurrentEntryId = afterContext.currentItem?.queueEntryId,
                        requested = requestedTracks
                    )
                ) {
                    scheduleAutoDjAudioTransitionProbe(
                        autoDj = autoDjInstance,
                        currentPosition = lastCurrent.queuePosition,
                        currentEntryId = lastCurrent.queueEntryId
                    )
                }

                val updatedSession =
                    queueSessionTracker
                        .observe(
                            afterContext
                        )

                maybeScheduleBackgroundPoolRefill(
                    autoDjInstance = autoDjInstance,
                    queueContext = afterContext,
                    session = updatedSession,
                    sizing = poolSizing
                )
            }

            Log.i(
                TAG,
                "SMART DJ POOL STATE | " +
                    recommendationPool.describe(
                        session.sessionId
                    )
            )
            logRefillTiming("complete")

            Log.i(
                TAG,
                "========================================"
            )

                result
            } finally {
                if (guardSmartRefill) {
                    autoDjRefillSingleFlight.leave()
                }
            }
        }

        Log.i(
            TAG,
            "Auto-DJ refill hook installed successfully"
        )
        verifiedNativeAutoDjRefill = refillMethod
    }

    /**
     * GMMP 4.2.0 exposes the verified Auto-DJ selection boundary as
     * kr.F1(int). New GMMP builds can reshuffle R8 names even when the
     * underlying feature barely changes. Never guess a replacement hook:
     * emit a bounded, signature-only diagnostic and fail closed so the rest
     * of GoneSmart can continue loading.
     */
    private fun resolveAutoDjSelectionMethod(
        autoDjDaoClass: Class<*>
    ): java.lang.reflect.Method {
        runCatching {
            autoDjDaoClass.getDeclaredMethod(
                "F1",
                Integer.TYPE
            )
        }.getOrNull()?.takeIf {
            AutoDjNativeMethodShapePolicy.isSelection(it)
        }?.let {
            return it
        }

        val intMethods =
            GmmpReflectionPolicy.concreteMethods(
                autoDjDaoClass
            )
                .filter {
                    it.parameterTypes.size == 1 &&
                        it.parameterTypes[0] == Integer.TYPE
                }
                .sortedBy { it.name }

        val listReturning = intMethods.filter {
            java.util.List::class.java.isAssignableFrom(it.returnType)
        }

        fun signature(method: java.lang.reflect.Method): String =
            method.declaringClass.name + "." +
                method.name + "(int):" + method.returnType.name

        val structural =
            GmmpReflectionPolicy.uniqueConcreteMethod(
                autoDjDaoClass
            ) {
                it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Integer.TYPE &&
                    java.util.List::class.java
                        .isAssignableFrom(it.returnType)
            }

        if (structural != null) {
            Log.w(
                TAG,
                "AUTO DJ SELECTION MAPPING | expected=kr.F1(int) unavailable" +
                    " | structurally resolved=" +
                    signature(structural)
            )
            return structural
        }

        Log.w(
            TAG,
            "AUTO DJ SELECTION MAPPING | expected=kr.F1(int) unavailable" +
                " | listCandidates=" +
                listReturning.take(8).joinToString(",") {
                    signature(it)
                }.ifBlank { "none" } +
                " | intMethods=" +
                intMethods.take(12).joinToString(",") {
                    signature(it)
                }.ifBlank { "none" } +
                " | intMethodCount=" + intMethods.size
        )

        throw NoSuchMethodException(
            "kr.F1(int) is unavailable; GMMP internal mapping is unverified"
        )
    }

    private fun installAutoDjSelectionHook(
        param: PackageReadyParam
    ) {

        val autoDjDaoClass =
            param.classLoader.loadClass(
                "kr"
            )

        val selectionMethod =
            resolveAutoDjSelectionMethod(
                autoDjDaoClass
            )

        selectionMethod.isAccessible =
            true

        hook(
            selectionMethod
        ).intercept { chain ->

            val requestedTracks =
                chain.getArg(
                    0
                ) as? Int ?: -1

            val nativeResult =
                chain.proceed()

            val bootstrapWindow = trackMixBootstrapSelectionWindow.get()
            if (bootstrapWindow != null) {
                val bootstrapRows = nativeResult as? List<*>
                if (bootstrapRows.isNullOrEmpty()) {
                    Log.w(
                        "GoneSmartTrackMix",
                        "SMART DJ TRACK MIX BOOTSTRAP | native selection returned no rows"
                    )
                    return@intercept nativeResult
                }
                val desired = if (requestedTracks > 0) {
                    minOf(requestedTracks, bootstrapRows.size)
                } else {
                    bootstrapRows.size
                }
                if (AutoDjSelectionIdentityPolicy.uniqueRows(bootstrapRows.take(desired)).size != desired) {
                    // This path must return GMMP's original list. Mutating an
                    // aliased object would corrupt more than one native slot.
                    Log.w(
                        "GoneSmartTrackMix",
                        "SMART DJ TRACK MIX BOOTSTRAP | aliased native rows; skipping smart retarget"
                    )
                    return@intercept nativeResult
                }
                val ids = bootstrapWindow.trackIds.take(desired)
                var applied = 0
                ids.forEachIndexed { index, trackId ->
                    val row = bootstrapRows[index] ?: return@forEachIndexed
                    runCatching {
                        setAutoDjTrackId(row, trackId)
                    }.onSuccess {
                        bootstrapWindow.appliedTrackIds += trackId
                        applied++
                    }.onFailure { error ->
                        Log.e(
                            "GoneSmartTrackMix",
                            "SMART DJ TRACK MIX BOOTSTRAP | slot=${index + 1} failed",
                            error
                        )
                    }
                }
                if (applied > 0) {
                    recommendationPool.commitSelected(
                        expectedSessionId = bootstrapWindow.sessionId,
                        selectedTrackIds = bootstrapWindow.appliedTrackIds
                    )
                }
                if (desired > 0 && applied == desired) {
                    playerBadgeController.setMode(
                        PlayerAutoDjBadgeController.Mode.SMART
                    )
                    runtimeReporter.report(
                        mode = GoneSmartRuntimeContract.MODE_SMART,
                        message = "GoneSmart Track Mix is using prepared smart recommendations.",
                        appendEvent = false
                    )
                }
                Log.i(
                    "GoneSmartTrackMix",
                    "SMART DJ TRACK MIX BOOTSTRAP | applied=$applied/$desired | " +
                        "nativeRemainder=${(desired - applied).coerceAtLeast(0)}"
                )
                return@intercept nativeResult
            }

            val selectionContext =
                autoDjSelectionWindow.get()

            if (
                selectionContext == null
            ) {

                return@intercept nativeResult
            }

            val rows =
                nativeResult as? List<*>

            if (
                rows.isNullOrEmpty()
            ) {

                Log.w(
                    TAG,
                    "SMART DJ SUPPRESSED | GMMP returned no Auto-DJ rows"
                )

                playerBadgeController
                    .setMode(
                        PlayerAutoDjBadgeController.Mode.FALLBACK
                    )

                return@intercept ArrayList<Any>()
            }

            val desiredCount =
                if (
                    requestedTracks > 0
                ) {

                    minOf(
                        requestedTracks,
                        rows.size
                    )

                } else {

                    rows.size
                }

            val uniqueNativeRows =
                AutoDjSelectionIdentityPolicy.uniqueRows(rows.take(desiredCount))
            if (uniqueNativeRows.size != desiredCount) {
                Log.w(
                    TAG,
                    "SMART DJ NATIVE ROW ALIAS | requested=$desiredCount | " +
                        "distinct=${uniqueNativeRows.size} | avoiding repeated Track-ID mutation"
                )
            }

            val smartTrackIds =
                recommendationPool
                    .peek(
                        expectedSessionId = selectionContext.sessionId,
                        count = uniqueNativeRows.size,
                        excludedTrackIds = selectionContext.excludedTrackIds
                    )

            if (
                smartTrackIds.isEmpty()
            ) {

                Log.w(
                    TAG,
                    "SMART DJ SUPPRESSED | " +
                        "needed=$desiredCount | poolAvailable=0"
                )

                playerBadgeController
                    .setMode(
                        PlayerAutoDjBadgeController.Mode.FALLBACK
                    )

                return@intercept ArrayList<Any>()
            }

            val appliedRows =
                ArrayList<Any>()

            val appliedTrackIds =
                mutableListOf<Long>()

            smartTrackIds
                .forEachIndexed { index, trackId ->

                    val row =
                        uniqueNativeRows.getOrNull(index)
                            ?: return@forEachIndexed

                    try {

                        setAutoDjTrackId(
                            row = row,
                            trackId = trackId
                        )

                        appliedRows +=
                            row

                        appliedTrackIds +=
                            trackId

                        Log.i(
                            TAG,
                            "SMART DJ SELECT | " +
                                "slot=${index + 1} | " +
                                "trackId=$trackId"
                        )

                    } catch (t: Throwable) {

                        Log.e(
                            TAG,
                            "Failed to replace Auto-DJ row " +
                                "at slot ${index + 1}",
                            t
                        )
                    }
                }

            if (
                appliedRows.isEmpty()
            ) {

                Log.w(
                    TAG,
                    "SMART DJ SUPPRESSED | no native row could be replaced"
                )

                playerBadgeController
                    .setMode(
                        PlayerAutoDjBadgeController.Mode.FALLBACK
                    )

                return@intercept ArrayList<Any>()
            }

            selectionContext.selectedTrackIds.addAll(appliedTrackIds)
            recommendationPool
                .commitSelected(
                    expectedSessionId = selectionContext.sessionId,
                    selectedTrackIds = appliedTrackIds
                )

            if (
                appliedRows.size <
                desiredCount
            ) {

                Log.i(
                    TAG,
                    "SMART DJ PARTIAL | " +
                        "requested=$desiredCount | " +
                        "applied=${appliedRows.size} | " +
                        "deferred=${desiredCount - appliedRows.size} | " +
                        "nativePadding=false"
                )

                if (
                    options.showStatusMessages &&
                    desiredCount > 1 &&
                    appliedRows.isNotEmpty()
                ) {
                    statusNotifier.show(
                        "Only ${appliedRows.size} of $desiredCount suitable tracks found"
                    )
                }
            }

            Log.i(
                TAG,
                "SMART DJ APPLIED | " +
                    "${appliedRows.size}/$desiredCount track(s) replaced | " +
                    recommendationPool.describe(
                        selectionContext.sessionId
                    )
            )

            playerBadgeController
                .setMode(
                    PlayerAutoDjBadgeController.Mode.SMART
                )

            runtimeReporter.report(
                mode = GoneSmartRuntimeContract.MODE_SMART,
                message = "GoneSmart selected ${appliedRows.size} track(s) from the current session pool.",
                // Keep current Smart-DJ status fresh without adding one Logs-row
                // for every routine pool delivery.
                appendEvent = false
            )

            appliedRows
        }

        Log.i(
            TAG,
            "Auto-DJ selection hook installed successfully"
        )
    }

    private fun updatePlayerBadgeReadiness(
        networkStateOverride: GoneSmartNetworkState? = null,
        poolAvailableOverride: Boolean? = null,
        appendRuntimeEvent: Boolean = false
    ) {

        if (
            !options.enabled
        ) {

            playerBadgeController
                .setMode(
                    PlayerAutoDjBadgeController.Mode.NONE
                )

            return
        }

        val networkState =
            networkStateOverride
                ?: networkStateReader
                    .getState()

        val cachedPoolAvailable =
            poolAvailableOverride
                ?: recommendationPool
                    .hasAnyPending()

        val ready =
            networkState == GoneSmartNetworkState.ONLINE ||
                cachedPoolAvailable

        playerBadgeController
            .setMode(
                if (ready) {
                    PlayerAutoDjBadgeController.Mode.SMART
                } else {
                    PlayerAutoDjBadgeController.Mode.FALLBACK
                }
            )

        runtimeReporter.report(
            mode = if (ready) {
                GoneSmartRuntimeContract.MODE_SMART
            } else {
                GoneSmartRuntimeContract.MODE_STOPPED
            },
            message = if (ready) {
                "GoneSmart enabled and ready."
            } else {
                "GoneSmart enabled, but no network or cached session pool is currently available."
            },
            appendEvent = appendRuntimeEvent
        )
    }

    private fun resetRecommendationPoolForSession(
        session: QueueSessionSnapshot,
        sizing: SmartPoolSizing
    ) {

        pipelineGeneration
            .incrementAndGet()

        synchronized(
            poolFillLock
        ) {

            activePoolFillFuture
                ?.cancel(
                    true
                )

            activePoolFillFuture =
                null

            activePoolFillSessionId =
                -1L
        }

        recommendationPool
            .reset(
                newSessionId = session.sessionId,
                newTargetSize = sizing.targetSize
            )

        Log.i(
            TAG,
            "SMART DJ POOL RESET | " +
                "session=${session.sessionId} | " +
                "target=${sizing.targetSize}"
        )
    }

    private fun resolveTrackMixPrePlayTarget(
        autoDjInstance: Any,
        roots: List<Any>
    ): TrackMixPrePlayTargetResolution? {
        val startedAt = SystemClock.elapsedRealtime()
        val library = gmmpLibraryReader.read(autoDjInstance)
            .map { it.track }
        val libraryMs = SystemClock.elapsedRealtime() - startedAt
        val result = trackMixPrePlayTargetResolver.resolve(roots, library)
            ?: if (options.localAudioProviderEnabled && library.isNotEmpty()) {
                // A just-imported song can be absent from an otherwise valid snapshot.
                val fresh = gmmpLibraryReader.read(autoDjInstance, forceRefresh = true).map { it.track }
                trackMixPrePlayTargetResolver.resolve(roots, fresh)
            } else null
        Log.i(
            TAG,
            "SMART DJ TRACK MIX TARGET | library=${library.size} | " +
                "libraryMs=$libraryMs | " +
                "resolverMs=${SystemClock.elapsedRealtime() - startedAt - libraryMs} | " +
                "resolved=${result != null}"
        )
        return result
    }

    private fun prepareTrackMixPrePlaySmartPool(
        autoDjInstance: Any,
        selectedTrack: TrackInfo,
        requestedTracks: Int
    ): TrackMixPreparedInitialPool {
        if (requestedTracks <= 0) return TrackMixPreparedInitialPool.EMPTY
        val sessionId = trackMixBootstrapSessionIds.decrementAndGet()
        val syntheticEntryId = sessionId
        val selected = QueueItemInfo(
            orderIndex = 0,
            queuePosition = 1,
            shufflePosition = 1,
            queueEntryId = syntheticEntryId,
            track = selectedTrack,
            state = QueueItemState.CURRENT
        )
        val queueContext = QueueContext(
            currentQueuePosition = 1,
            items = listOf(selected)
        )
        val session = QueueSessionSnapshot(
            sessionId = sessionId,
            isNewSession = false,
            reason = "track-mix pre-play bootstrap",
            currentItem = selected,
            pastItems = emptyList(),
            upcomingItems = emptyList(),
            manualUpcomingItems = emptyList(),
            sessionItems = listOf(selected),
            userAnchorTracks = listOf(selectedTrack),
            recentGeneratedTracks = emptyList(),
            originsByEntryId = mapOf(syntheticEntryId to QueueEntryOrigin.USER_QUEUE)
        )
        val settings = gmmpAutoDjSettingsReader.read()
        val sizing = gmmpAutoDjSettingsReader.calculatePoolSizing(settings)
        resetRecommendationPoolForSession(session, sizing)
        val seeds = listOf(
            RecommendationSeed(
                track = selectedTrack,
                type = SeedType.CURRENT,
                recency = 0,
                weightMultiplier = 1.0
            )
        )
        Log.i(
            TAG,
            "SMART DJ TRACK MIX PREPLAY | start | session=$sessionId | " +
                "selected=${selectedTrack.id} | requested=$requestedTracks"
        )
        val future = startPoolFill(
            seeds = seeds,
            autoDjInstance = autoDjInstance,
            queueContext = queueContext,
            session = session,
            sizing = sizing,
            background = false
        )
        try {
            future.get(TRACK_MIX_SMART_REMAINDER_WAIT_SECONDS, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            Log.w(
                TAG,
                "SMART DJ TRACK MIX PREPLAY | bounded wait timed out | " +
                    "poolFill=continuing"
            )
        } catch (failure: Throwable) {
            Log.w(TAG, "SMART DJ TRACK MIX PREPLAY | pool preparation failed", failure)
        }
        val preparedIds = recommendationPool.peek(
            expectedSessionId = sessionId,
            count = requestedTracks,
            excludedTrackIds = setOf(selectedTrack.id)
        )
        Log.i(
            TAG,
            "SMART DJ TRACK MIX PREPLAY | complete | requested=$requestedTracks | " +
                "prepared=${preparedIds.size} | " + recommendationPool.describe(sessionId)
        )
        if (preparedIds.isEmpty()) {
            // Keep v0.3.2/4.2.0 semantics: zero GoneSmart matches are not a
            // successful smart pool. r44 incorrectly promoted native random
            // candidates to a prepared Track Mix pool, which made the badge
            // green and enabled post-materialization queue retargeting.
            playerBadgeController.setMode(
                PlayerAutoDjBadgeController.Mode.FALLBACK
            )
            runtimeReporter.report(
                mode = GoneSmartRuntimeContract.MODE_FALLBACK,
                message =
                    "No suitable GoneSmart match for Track Mix. " +
                        "Using GMMP Auto-DJ fallback.",
                appendEvent = true
            )
        }
        return TrackMixPreparedInitialPool(sessionId, preparedIds)
    }

    /**
     * Let the native transition finish immediately. Later invoke the exact
     * same GMMP refill boundary, only for the still-current queue session.
     */
    private fun deferColdAutoDjRefill(
        autoDjInstance: Any,
        requestedTracks: Int,
        seeds: List<RecommendationSeed>,
        queueContext: QueueContext,
        session: QueueSessionSnapshot,
        sizing: SmartPoolSizing
    ): Boolean {
        if (trackMixController.isExplicitInitialRefill()) return false
        val originalIds = queueContext.items.map { it.queueEntryId }.toSet()
        if (originalIds.isEmpty()) return false
        val currentEntryId = queueContext.currentItem?.queueEntryId ?: return false

        // Only an already-inactive final track can require continuation:
        // an actively playing last song must never be skipped by an async fill.
        val appContext = gmmpAppContext
        val idleTailCurrentId = queueContext.currentItem
            ?.takeIf { queueContext.upcomingItems.isEmpty() &&
                appContext != null && isAudioInactive(appContext) == true }
            ?.queueEntryId

        return synchronized(deferredAutoDjLock) {
            val pending = pendingDeferredAutoDjRefill
            if (pending != null && pending.autoDj === autoDjInstance &&
                pending.sessionId == session.sessionId
            ) {
                pending.requestedTracks = maxOf(pending.requestedTracks, requestedTracks)
                Log.i(TAG, "SMART DJ DEFERRED REFILL | coalesced=true | " +
                    "session=${session.sessionId} | requested=${pending.requestedTracks}")
                true
            } else {
                pending?.waiter?.cancel(true)
                val poolFill = startPoolFill(
                    seeds = seeds, autoDjInstance = autoDjInstance,
                    queueContext = queueContext, session = session,
                    sizing = sizing, background = true
                )
                val refill = DeferredAutoDjRefill(
                    autoDj = autoDjInstance,
                    sessionId = session.sessionId,
                    currentEntryId = currentEntryId,
                    originalEntryIds = originalIds,
                    hadNoUpcomingAtRequest = queueContext.upcomingItems.isEmpty(),
                    poolFill = poolFill,
                    scheduledAt = SystemClock.elapsedRealtime(),
                    requestedTracks = requestedTracks,
                    nextCommandContext = if (idleTailCurrentId != null) appContext else null,
                    endedQueueCurrentEntryId = idleTailCurrentId
                )
                if (idleTailCurrentId != null) {
                    Log.i(TAG, "SMART DJ DEFERRED EOF | candidate=true | " +
                        "session=${session.sessionId} | current=$idleTailCurrentId")
                } else if (queueContext.upcomingItems.isEmpty()) {
                    Log.i(TAG, "SMART DJ DEFERRED EOF | candidate=false | " +
                        "context=${appContext != null} | " +
                        "audioInactive=${appContext?.let(::isAudioInactive)} | " +
                        "current=${queueContext.currentItem?.queueEntryId}")
                }
                pendingDeferredAutoDjRefill = refill
                refill.waiter = deferredAutoDjExecutor.submit {
                    resumeDeferredAutoDjRefill(refill)
                }
                Log.i(TAG, "SMART DJ DEFERRED REFILL | scheduled=true | " +
                    "session=${session.sessionId} | requested=$requestedTracks")
                true
            }
        }
    }

    private fun resumeDeferredAutoDjRefill(refill: DeferredAutoDjRefill) {
        try {
            try {
                // This worker is already off GMMP's playback thread. A slow
                // provider search is not a zero-match result: never turn a
                // pending GoneSmart search into a random native fallback.
                // A newer queue session cancels this waiter, so stale results
                // cannot be applied to the next playback session.
                refill.poolFill.get()
                Log.i(TAG, "SMART DJ DEFERRED REFILL | pool completed" +
                    " | waitedMs=" +
                    (SystemClock.elapsedRealtime() - refill.scheduledAt))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } catch (failure: Exception) {
                // An interrupted/failed pipeline is not evidence that the
                // user's library lacks smart matches.
                Log.w(TAG, "SMART DJ DEFERRED REFILL | " +
                    "pool failed; refusing unverified native fallback", failure)
                return
            }

            val currentQueue = readQueueContext(refill.autoDj)
            if (currentQueue == null) {
                Log.i(TAG, "SMART DJ DEFERRED REFILL | cancelled=queue-unavailable")
                return
            }
            val observedSession = queueSessionTracker.observe(currentQueue)
            val stillValid = DeferredAutoDjRefillPolicy.canResume(
                expectedSessionId = refill.sessionId,
                observedSessionId = observedSession.sessionId,
                originalEntryIds = refill.originalEntryIds,
                observedEntryIds = currentQueue.items.map { it.queueEntryId }.toSet(),
                recommendationSessionIsCurrent = recommendationPool.isForSession(refill.sessionId),
                smartDjEnabled = options.enabled
            )
            if (!stillValid || trackMixController.nativeRefillAction() !=
                TrackMixInitialFillPolicy.NativeRefillAction.NORMAL
            ) {
                Log.i(TAG, "SMART DJ DEFERRED REFILL | cancelled=stale-session-or-track-mix")
                return
            }
            val beforeNativeEntryIds = currentQueue.items.map { it.queueEntryId }.toSet()

            // Serialize ownership/lease checks only. Invoking GMMP native
            // refill under deferredAutoDjLock could deadlock its own UI Next
            // callback if GMMP waits for that thread while it needs our lock.
            val nativeRequest = synchronized(deferredAutoDjLock) {
                if (pendingDeferredAutoDjRefill !== refill) return
                val nativeRefill = verifiedNativeAutoDjRefill
                    ?.takeIf { it.declaringClass.isInstance(refill.autoDj) }
                if (nativeRefill == null) {
                    Log.w(TAG, "SMART DJ DEFERRED REFILL | cancelled=native-method-unverified")
                    return
                }
                refill.nativeRefillStarted = true
                val requested = refill.requestedTracks
                Log.i(TAG, "SMART DJ DEFERRED REFILL | resuming-native=true | " +
                    "requested=$requested | waitMs=" +
                    (SystemClock.elapsedRealtime() - refill.scheduledAt))
                nativeRefill to requested
            }
            performingDeferredAutoDjRefill.set(true)
            try {
                nativeRequest.first.invoke(refill.autoDj, nativeRequest.second)
            } finally {
                performingDeferredAutoDjRefill.remove()
            }
            val afterNative = readQueueContext(refill.autoDj)
            val queueVerified = AutoDjQueueAppendPolicy.confirmed(
                before = currentQueue.items.map { it.queueEntryId to it.queuePosition },
                after = afterNative?.items?.map {
                    it.queueEntryId to it.queuePosition
                } ?: emptyList(),
                currentEntryId = refill.currentEntryId,
                afterCurrentEntryId = afterNative?.currentItem?.queueEntryId,
                requested = nativeRequest.second
            )
            Log.i(TAG, "SMART DJ DEFERRED QUEUE VERIFY | verified=$queueVerified" +
                " | requested=${nativeRequest.second}" +
                " | current=${refill.currentEntryId}" +
                " | beforeSize=${currentQueue.items.size}" +
                " | afterSize=${afterNative?.items?.size ?: -1}")
            refreshNativeNextSourceAfterAppend(
                refill = refill,
                queueVerified = queueVerified,
                afterNative = afterNative
            )
            val replayRequest = synchronized(deferredAutoDjLock) {
                if (pendingDeferredAutoDjRefill !== refill) return
                refill.nextCommandContext?.let { context ->
                    context to refill.replayNextPresses
                }
            }
            if (replayRequest != null && replayRequest.second > 0) {
                replayDeferredAutoDjNext(
                    refill = refill,
                    context = replayRequest.first,
                    count = replayRequest.second,
                    beforeNativeEntryIds = beforeNativeEntryIds
                )
            } else if (refill.endedQueueCurrentEntryId != null &&
                replayRequest != null
            ) {
                // Allow GMMP a short grace period to resume on its own.
                SystemClock.sleep(250L)
                val liveQueue = readQueueContext(refill.autoDj)
                val audioInactive = isAudioInactive(replayRequest.first) == true
                if (DeferredAutoDjNextPolicy.shouldResumeEndedQueue(
                        hadNoUpcoming = true,
                        audioInactiveAtRequest = true,
                        audioInactiveAfterRefill = audioInactive,
                        originalCurrentEntryId = refill.endedQueueCurrentEntryId,
                        liveCurrentEntryId = liveQueue?.currentItem?.queueEntryId,
                        pendingManualNextPresses = replayRequest.second
                    )
                ) {
                    Log.i(TAG, "SMART DJ DEFERRED EOF | resume=one-native-next | " +
                        "session=${refill.sessionId}")
                    replayDeferredAutoDjNext(
                        refill = refill,
                        context = replayRequest.first,
                        count = 1,
                        beforeNativeEntryIds = beforeNativeEntryIds
                    )
                    // Observe native acknowledgement; never replay twice.
                    SystemClock.sleep(800L)
                    val observedCurrent = readQueueContext(refill.autoDj)
                        ?.currentItem?.queueEntryId
                    Log.i(TAG, "SMART DJ DEFERRED EOF | " +
                        "currentAdvanced=${observedCurrent != null &&
                            observedCurrent != refill.endedQueueCurrentEntryId} | " +
                        "audioActive=${isAudioInactive(replayRequest.first) == false}")
                } else {
                    Log.i(TAG, "SMART DJ DEFERRED EOF | cancelled=playback-or-current-changed")
                }
            }
        } catch (failure: Throwable) {
            Log.e(TAG, "SMART DJ DEFERRED REFILL | native retry failed", failure)
        } finally {
            synchronized(deferredAutoDjLock) {
                if (pendingDeferredAutoDjRefill === refill) {
                    pendingDeferredAutoDjRefill = null
                }
            }
        }
    }

    /**
     * A real GMMP Next click while the last song is playing can return at the
     * end of the queue, before the asynchronously selected native rows exist.
     * Replay only those extra UI clicks, through GMMP's public NEXT command,
     * after a fresh queue snapshot proves the same session still owns playback.
     * Each observed transition is bounded; a new playback session aborts replay.
     */
    private fun replayDeferredAutoDjNext(
        refill: DeferredAutoDjRefill,
        context: Context,
        count: Int,
        beforeNativeEntryIds: Set<Long>
    ) {
        for (index in 0 until count.coerceAtMost(DeferredAutoDjNextPolicy.MAX_PENDING_SKIPS)) {
            if (Thread.currentThread().isInterrupted ||
                synchronized(deferredAutoDjLock) { pendingDeferredAutoDjRefill !== refill }
            ) break
            val queue = readQueueContext(refill.autoDj) ?: break
            val currentId = queue.currentItem?.queueEntryId ?: break
            val sessionId = queueSessionTracker.observe(queue).sessionId
            val entryIds = queue.items.map { it.queueEntryId }.toSet()
            if (!DeferredAutoDjNextPolicy.canReplay(
                    initialSessionId = refill.sessionId,
                    liveSessionId = sessionId,
                    originalEntryIds = refill.originalEntryIds,
                    liveEntryIds = entryIds,
                    hasNext = queue.upcomingItems.isNotEmpty(),
                    enabled = options.enabled
                ) || (index == 0 && (currentId !in refill.originalEntryIds ||
                    !DeferredAutoDjNextPolicy.hasNativeQueueAddition(
                        beforeNativeEntryIds, entryIds
                    )))
            ) {
                Log.i(TAG, "SMART DJ DEFERRED NEXT | cancelled=queue-changed | step=${index + 1}")
                break
            }

            Log.i(TAG, "SMART DJ DEFERRED NEXT | replay=${index + 1}/$count | " +
                "session=${refill.sessionId}")
            context.sendBroadcast(
                Intent("gonemad.gmmp.command.NEXT").setPackage(GMMP_PACKAGE)
            )

            // Only another explicitly queued click may be replayed. Require
            // GMMP to acknowledge the preceding one via native CURRENT state.
            if (index + 1 < count) {
                var advanced = false
                for (delayMs in listOf(350L, 850L)) {
                    if (Thread.currentThread().isInterrupted) break
                    SystemClock.sleep(delayMs)
                    val nextQueue = readQueueContext(refill.autoDj) ?: break
                    val nextId = nextQueue.currentItem?.queueEntryId
                    advanced = nextId != null && nextId != currentId &&
                        queueSessionTracker.observe(nextQueue).sessionId == refill.sessionId
                    if (advanced) break
                }
                if (!advanced) {
                    Log.i(TAG, "SMART DJ DEFERRED NEXT | stopped=no-native-advance")
                    break
                }
            }
        }
    }

    private fun ensureRecommendationPoolReady(
        seeds: List<RecommendationSeed>,
        autoDjInstance: Any,
        queueContext: QueueContext,
        session: QueueSessionSnapshot,
        sizing: SmartPoolSizing,
        requestedTracks: Int
    ): Boolean {

        val queueTrackIds =
            queueContext
                .items
                .map {
                    it.track.id
                }
                .toSet()

        if (
            recommendationPool
                .hasEnough(
                    expectedSessionId = session.sessionId,
                    count = requestedTracks,
                    excludedTrackIds = queueTrackIds
                )
        ) {

            return true
        }

        val future =
            startPoolFill(
                seeds = seeds,
                autoDjInstance = autoDjInstance,
                queueContext = queueContext,
                session = session,
                sizing = sizing,
                background = false
            )

        val waitForSmartPool =
            TrackMixInitialFillPolicy.shouldWaitForSmartPoolAfterSeedIsolation(
                explicitInitialRefill = trackMixController.isExplicitInitialRefill()
            )

        if (!waitForSmartPool) {
            // The queue now contains only the selected Track Mix seed.
            // GMMP may request queue_position=2 immediately for its
            // next/gapless decoder. Never block that native Initial Size
            // refill on the network recommendation pipeline. The already
            // started pool fill deliberately keeps running for later
            // ordinary Auto-DJ refills.
            Log.i(
                TAG,
                "SMART DJ INITIAL CONTINUITY | native refill immediately" +
                    " | poolFill=continuing"
            )
            return false
        }

        Log.i(
            TAG,
            "SMART DJ WAIT | " +
                "pool empty/insufficient - preparing session pool"
        )

        val waitTimeoutMs =
            TimeUnit.SECONDS.toMillis(SMART_PREPARE_TIMEOUT_SECONDS)

        return try {
            future.get(
                waitTimeoutMs,
                TimeUnit.MILLISECONDS
            )

            val ready =
                recommendationPool
                    .hasEnough(
                        expectedSessionId = session.sessionId,
                        count = 1,
                        excludedTrackIds = queueTrackIds
                    )

            Log.i(
                TAG,
                "SMART DJ WAIT END | ready=$ready | " +
                    recommendationPool.describe(
                        session.sessionId
                    )
            )

            ready

        } catch (timeoutException: TimeoutException) {

            pipelineGeneration
                .incrementAndGet()

            future.cancel(
                true
            )

            Log.w(
                TAG,
                "SMART DJ WAIT TIMEOUT | native online fallback disabled"
            )

            false

        } catch (throwable: Throwable) {

            Log.e(
                TAG,
                "SMART DJ pool preparation failed; " +
                    "native online fallback disabled",
                throwable
            )

            false
        }
    }

    private fun maybeScheduleBackgroundPoolRefill(
        autoDjInstance: Any,
        queueContext: QueueContext,
        session: QueueSessionSnapshot,
        sizing: SmartPoolSizing
    ) {

        // Do not gate background refill on connectivity: the local
        // Playlist Affinity provider remains productive offline. Network
        // providers are gated inside collectSeedContributions().

        if (
            !recommendationPool
                .shouldRefill(
                    expectedSessionId = session.sessionId,
                    sizing = sizing
                )
        ) {

            return
        }

        val seeds =
            seedSelector
                .select(
                    session = session
                )

        if (
            seeds.isEmpty()
        ) {

            return
        }

        Log.i(
            TAG,
            "SMART DJ BACKGROUND REFILL | " +
                recommendationPool.describe(
                    session.sessionId
                )
        )

        startPoolFill(
            seeds = seeds,
            autoDjInstance = autoDjInstance,
            queueContext = queueContext,
            session = session,
            sizing = sizing,
            background = true
        )
    }

    private fun startPoolFill(
        seeds: List<RecommendationSeed>,
        autoDjInstance: Any,
        queueContext: QueueContext,
        session: QueueSessionSnapshot,
        sizing: SmartPoolSizing,
        background: Boolean
    ): Future<Boolean> {

        synchronized(
            poolFillLock
        ) {

            val existing =
                activePoolFillFuture

            if (
                existing != null &&
                !existing.isDone &&
                activePoolFillSessionId ==
                session.sessionId
            ) {

                return existing
            }

            val generation =
                pipelineGeneration
                    .get()

            val future =
                pipelineExecutor
                    .submit<Boolean> {

                        val candidateTrackIds =
                            runRecommendationPipeline(
                                seeds = seeds,
                                autoDjInstance = autoDjInstance,
                                queueContext = queueContext,
                                session = session,
                                generation = generation,
                                targetPoolSize = sizing.targetSize,
                                rescueCandidateTarget =
                                    sizing.rescueCandidateTarget
                            )

                        if (
                            generation !=
                            pipelineGeneration.get()
                        ) {

                            Log.i(
                                TAG,
                                "SMART DJ POOL FILL DISCARDED | stale generation"
                            )

                            return@submit false
                        }

                        val added =
                            recommendationPool
                                .mergeCandidates(
                                    expectedSessionId = session.sessionId,
                                    candidateTrackIds = candidateTrackIds,
                                    newTargetSize = sizing.targetSize
                                )

                        recommendationPool.recordRefillResult(
                            expectedSessionId = session.sessionId,
                            addedCount = added
                        )

                        Log.i(
                            TAG,
                            "SMART DJ POOL FILL END | " +
                                "background=$background | " +
                                "candidates=${candidateTrackIds.size} | " +
                                "added=$added | " +
                                recommendationPool.describe(
                                    session.sessionId
                                )
                        )

                        added > 0
                    }

            activePoolFillFuture =
                future

            activePoolFillSessionId =
                session.sessionId

            return future
        }
    }

    private fun runRecommendationPipeline(
        seeds: List<RecommendationSeed>,
        autoDjInstance: Any,
        queueContext: QueueContext,
        session: QueueSessionSnapshot,
        generation: Long,
        targetPoolSize: Int,
        rescueCandidateTarget: Int
    ): List<Long> {

        val trace = if (options.detailedMatchHistory) MatchHistoryTrace(
            "${android.os.Process.myPid()}-${System.nanoTime()}"
        ) else null
        trace?.row("BATCH", System.currentTimeMillis(), BuildConfig.GIT_REVISION,
            session.sessionId, generation, targetPoolSize)
        if (trace != null) seeds.forEach {
            trace.row("SEED", it.track.id, it.type, it.recency, seedWeight(it), it.track.artist, it.track.title)
        }
        var traceOutcome = "empty_or_cancelled"

        return try {

            artistCatalog.ensureLoaded(
                autoDjInstance
            )

            Log.i(
                TAG,
                "========== GONESMART AGGREGATION START =========="
            )

            val library =
                gmmpLibraryReader
                    .read(autoDjInstance)

            Log.i(TAG, "LOCAL LIBRARY TRACK COUNT = ${library.size}")

            if (library.isEmpty()) {
                return emptyList()
            }

            runCatching { ProviderDashboard.start(gmmpAppContext, remoteSettingsPreferences) }
            val providerPolicy = ProviderMonitor.adapt(RecommendationProviderPolicy.from(options))
            providerPolicy.enabledProviders.filterTo(providerPolicy.attempted) {
                !RecommendationProviderRegistry.require(it).networkRequired
            }
            if (providerPolicy.isEnabled(RecommendationProvider.LASTFM) && !lastFmClient.isConfigured()) {
                ProviderMonitor.fail(RecommendationProvider.LASTFM, "Missing API key")
            }
            fun finishStats(candidates: List<RecommendationCandidate>, matches: List<LocalRecommendationMatch>,
                accepted: List<LocalRecommendationMatch>) {
                runCatching {
                    ProviderMonitor.record(providerPolicy.attempted, candidates, matches, accepted)
                    providerPolicy.attempted.forEach { id ->
                        val problem = ProviderMonitor.reason(id)
                        if (problem.isNotEmpty()) Log.w(TAG, "PROVIDER FAILURE | $id | $problem")
                    }
                    ProviderMonitor.changes(providerPolicy.enabledProviders).forEach { notice ->
                        Log.i(TAG, "PROVIDER HEALTH | $notice")
                        runtimeReporter.reportEvent(GoneSmartRuntimeContract.CATEGORY_SMART_DJ, notice)
                    }
                    ProviderDashboard.publish(gmmpAppContext,
                        remoteSettingsPreferences?.getString(DetailedMatchHistory.TOKEN_KEY, null))
                }.onFailure { Log.w(TAG, "Provider statistics unavailable") }
            }
            trace?.row("POLICY", providerPolicy.mode, providerPolicy.playlistSizeWeighting,
                providerPolicy.enabledProviders.joinToString(",") { "${it.name}=${providerPolicy.weight(it)}" })

            Log.i(
                TAG,
                "SMART DJ PROVIDER POLICY | mode=${providerPolicy.mode} | " +
                    "enabled=${providerPolicy.enabledProviders.sortedBy { it.name }} | " +
                    "weights=LB:${formatScore(providerPolicy.weight(RecommendationProvider.LISTENBRAINZ))}," +
                    "LASTFM:${formatScore(providerPolicy.weight(RecommendationProvider.LASTFM))}," +
                    "PLAYLIST:${formatScore(providerPolicy.weight(RecommendationProvider.LOCAL_PLAYLIST))}," +
                    "LIBRARY:${formatScore(providerPolicy.weight(RecommendationProvider.LOCAL_LIBRARY))} | " +
                    "playlistSize=${providerPolicy.playlistSizeWeighting}"
            )

            val playlistAffinityBatch =
                if (providerPolicy.isEnabled(RecommendationProvider.LOCAL_PLAYLIST)) {
                    val report = if (trace != null) MatchHistoryTrace("playlists-${session.sessionId}-${System.nanoTime()}") else null
                    runCatching { localPlaylistAffinityProvider.collect(
                        autoDjInstance = autoDjInstance,
                        seeds = seeds,
                        library = library,
                        playlistSizeWeighting = providerPolicy.playlistSizeWeighting,
                        maxResultsPerSeed = (targetPoolSize * 3).coerceAtLeast(24),
                        report = report
                    ).also {
                        if (report != null) DetailedMatchHistory.publish(gmmpAppContext, report.finish(),
                            remoteSettingsPreferences?.getString(DetailedMatchHistory.TOKEN_KEY, null))
                    } }.getOrElse {
                        ProviderMonitor.fail(RecommendationProvider.LOCAL_PLAYLIST, "Playlists unavailable")
                        PlaylistAffinityBatch(emptyList(), PlaylistAffinityMetrics())
                    }
                } else {
                    PlaylistAffinityBatch(emptyList(), PlaylistAffinityMetrics())
                }

            val rawContributions =
                mutableListOf<RawRecommendationContribution>()

            rawContributions +=
                playlistAffinityBatch.signals.mapNotNull { signal ->
                    val artist = signal.libraryTrack.track.artist?.trim().orEmpty()
                    val title = signal.libraryTrack.track.title?.trim().orEmpty()
                    if (artist.isBlank() || title.isBlank()) {
                        null
                    } else {
                        RawRecommendationContribution(
                            provider = RecommendationProvider.LOCAL_PLAYLIST,
                            seed = signal.seed,
                            artist = artist,
                            title = title,
                            mbid = null,
                            providerSimilarity = signal.score,
                            seedWeight = seedWeight(signal.seed),
                            identityConfidence = 1.0,
                            providerWeight = providerPolicy.weight(RecommendationProvider.LOCAL_PLAYLIST),
                            localTrackId = signal.libraryTrack.track.id
                        )
                    }
                }

            if (providerPolicy.isEnabled(RecommendationProvider.LOCAL_LIBRARY)) {
                // Worker-side only; no queue or playback ownership changes.
                val librarySignals = runCatching {
                    localLibraryAffinityProvider.collect(
                        autoDjInstance = autoDjInstance,
                        seeds = seeds,
                        library = library,
                        maxResultsPerSeed = (targetPoolSize * 3).coerceIn(24, 80)
                    )
                }.getOrElse {
                    ProviderMonitor.fail(RecommendationProvider.LOCAL_LIBRARY, "Library unavailable")
                    Log.w(TAG, "LOCAL LIBRARY AFFINITY | source unavailable", it)
                    emptyList()
                }
                rawContributions += librarySignals.mapNotNull { signal ->
                    val artist = signal.libraryTrack.track.artist?.trim().orEmpty()
                    val title = signal.libraryTrack.track.title?.trim().orEmpty()
                    if (artist.isBlank() || title.isBlank()) null else RawRecommendationContribution(
                        provider = RecommendationProvider.LOCAL_LIBRARY,
                        seed = signal.seed,
                        artist = artist,
                        title = title,
                        mbid = null,
                        providerSimilarity = signal.score,
                        seedWeight = seedWeight(signal.seed),
                        identityConfidence = 1.0,
                        providerWeight = providerPolicy.weight(RecommendationProvider.LOCAL_LIBRARY),
                        localTrackId = signal.libraryTrack.track.id
                    )
                }
            } else {
                localLibraryAffinityProvider.clear()
            }

            runCatching {
                localDiscovery.collect(gmmpAppContext, library, seeds, session, providerPolicy) {
                    runCatching { readDiscoveryTags(autoDjInstance) }.getOrElse {
                        Log.w(TAG, "Local Metadata | using track fields only")
                        emptyMap()
                    }
                }
            }.onFailure {
                for (id in listOf(RecommendationProvider.LOCAL_METADATA, RecommendationProvider.LOCAL_LISTENING)) {
                    if (providerPolicy.isEnabled(id)) ProviderMonitor.fail(id, "Local index unavailable")
                }
            }.getOrNull()?.forEach { (id, signals) ->
                if (id == RecommendationProvider.LOCAL_LISTENING && signals.isEmpty()) {
                    providerPolicy.attempted.remove(id)
                }
                rawContributions += signals.mapNotNull { signal ->
                    val track = signal.libraryTrack.track
                    val artist = track.artist?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val title = track.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    RawRecommendationContribution(id, signal.seed, artist, title, null, signal.score,
                        seedWeight(signal.seed), 1.0, providerPolicy.weight(id), track.id)
                }
            }

            val audioId = RecommendationProvider.LOCAL_AUDIO
            if (providerPolicy.isEnabled(audioId)) {
                val audioRows = try {
                    AudioLookup.request(gmmpAppContext,
                        remoteSettingsPreferences?.getString(DetailedMatchHistory.TOKEN_KEY, null),
                        seeds, library, providerPolicy.weight(audioId), ::seedWeight)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return emptyList()
                } catch (_: Exception) {
                    ProviderMonitor.fail(audioId, "Audio lookup unavailable")
                    emptyList()
                }
                if (audioRows.isEmpty()) providerPolicy.attempted.remove(audioId)
                rawContributions += audioRows
            }

            seeds.forEachIndexed { seedIndex, seed ->

                val seedNumber =
                    seedIndex + 1

                val resolvedInput =
                    trackInputResolver
                        .resolve(
                            seed.track
                        )

                if (
                    resolvedInput.source !=
                    TrackInputSource.TAGS
                ) {

                    Log.i(
                        TAG,
                        "GS INPUT FALLBACK $seedNumber | " +
                            "source=${resolvedInput.source} | " +
                            "rawArtist=${seed.track.artist} | " +
                            "rawTitle=${seed.track.title} | " +
                            "resolvedArtist=${resolvedInput.track.artist} | " +
                            "resolvedTitle=${resolvedInput.track.title}"
                    )
                }

                val metadata =
                    metadataNormalizer
                        .normalize(
                            resolvedInput.track
                        )

                logNormalizedMetadata(
                    seedNumber = seedNumber,
                    metadata = metadata
                )

                if (
                    metadata.searchArtist.isBlank() ||
                    metadata.searchTitle.isBlank()
                ) {

                    return@forEachIndexed
                }

                var seedContributions =
                    collectSeedContributions(
                        seedNumber = seedNumber,
                        seed = seed,
                        metadata = metadata,
                        library = library,
                        providerPolicy = providerPolicy
                    )

                if (
                    seedContributions.isEmpty() &&
                    resolvedInput.source !=
                    TrackInputSource.TAGS
                ) {

                    val providerFallbackTrack =
                        buildProviderFallbackTrack(
                            resolvedInput.track
                        )

                    if (
                        providerFallbackTrack != null
                    ) {

                        val fallbackMetadata =
                            metadataNormalizer
                                .normalize(
                                    providerFallbackTrack
                                )

                        if (
                            fallbackMetadata.searchArtist.isNotBlank() &&
                            fallbackMetadata.searchTitle.isNotBlank()
                        ) {

                            Log.i(
                                TAG,
                                "GS PROVIDER TITLE FALLBACK $seedNumber | " +
                                    "artist=${fallbackMetadata.searchArtist} | " +
                                    "title=${fallbackMetadata.searchTitle}"
                            )

                            seedContributions =
                                collectSeedContributions(
                                    seedNumber = seedNumber,
                                    seed = seed,
                                    metadata = fallbackMetadata,
                                    library = library,
                                    providerPolicy = providerPolicy
                                )
                        }
                    }
                }

                rawContributions +=
                    seedContributions
            }

            if (
                generation !=
                pipelineGeneration.get()
            ) {

                return emptyList()
            }

            var broadSearchPerformed =
                false

            var merged =
                recommendationAggregator
                    .aggregate(
                        rawContributions
                    )

            logProviderBlendMetrics(
                rawContributions = rawContributions,
                merged = merged,
                playlistMetrics = playlistAffinityBatch.metrics
            )

            if (
                merged.isEmpty()
            ) {

                Log.i(
                    TAG,
                    "SMART DJ BROAD SEARCH START | " +
                        "reason=no-provider-recommendations | " +
                        "seeds=${seeds.size}"
                )

                broadSearchPerformed =
                    true

                val broadContributions =
                    collectBroadSeedContributions(
                        seeds = seeds,
                        library = library,
                        providerPolicy = providerPolicy
                    )

                if (
                    generation !=
                    pipelineGeneration.get()
                ) {

                    return emptyList()
                }

                rawContributions += broadContributions

                merged =
                    recommendationAggregator
                        .aggregate(
                            broadContributions
                        )

                Log.i(
                    TAG,
                    "SMART DJ BROAD SEARCH EXTERNAL END | " +
                        "broadContributions=${broadContributions.size} | " +
                        "merged=${merged.size}"
                )
            }

            if (
                merged.isEmpty()
            ) {

                Log.w(
                    TAG,
                    "SMART DJ PIPELINE | no provider recommendations after broad search"
                )
                finishStats(emptyList(), emptyList(), emptyList())

                return emptyList()
            }

            val poolSeenTrackIds =
                recommendationPool
                    .allSeenTrackIds(
                        session.sessionId
                    )

            val excludedTrackIds =
                buildSet {

                    addAll(
                        queueContext
                            .items
                            .map {
                                it.track.id
                            }
                    )

                    addAll(
                        poolSeenTrackIds
                    )
                }

            var activeRecommendations =
                merged

            var directLocalMatches =
                localLibraryMatcher
                    .match(
                        recommendations = activeRecommendations,
                        library = library,
                        excludedTrackIds = excludedTrackIds,
                        diagnostic = trace
                    )

            var directLocalTrackCount =
                directLocalMatches
                    .map { it.track.id }
                    .distinct()
                    .size

            // A versioned remix may have plenty of *local* genre peers even
            // when Last.fm returns only one recording available on device.
            // Expand the remixer's external genre artist chart into local
            // tracks before admitting generic artist-only fallbacks. This is
            // independent of whether the broad provider round already ran.
            if (directLocalTrackCount < rescueCandidateTarget &&
                networkStateReader.getState() == GoneSmartNetworkState.ONLINE
            ) {
                val remixGenreContributions = boundedGenreRescue(providerPolicy) {
                    collectRemixGenreLibraryContributions(seeds, library, excludedTrackIds, providerPolicy)
                }
                if (generation != pipelineGeneration.get()) return emptyList()
                if (remixGenreContributions.isNotEmpty()) {
                    rawContributions += remixGenreContributions
                    activeRecommendations = recommendationAggregator.aggregate(rawContributions)
                    directLocalMatches = localLibraryMatcher.match(
                        recommendations = activeRecommendations,
                        library = library,
                        excludedTrackIds = excludedTrackIds,
                        diagnostic = trace
                    )
                    directLocalTrackCount = directLocalMatches.map { it.track.id }
                        .distinct().size
                }
            }

            val shouldRunArtistRescue =
                !broadSearchPerformed &&
                    networkStateReader.getState() ==
                        GoneSmartNetworkState.ONLINE &&
                    directLocalTrackCount <
                        rescueCandidateTarget

            Log.i(
                TAG,
                "SMART DJ ARTIST RESCUE GATE | " +
                    "localDirect=$directLocalTrackCount | " +
                    "target=$rescueCandidateTarget | " +
                    "action=${if (shouldRunArtistRescue) "run" else "skip"}"
            )

            if (
                shouldRunArtistRescue
            ) {

                val rescueContributions =
                    collectArtistRescueContributions(
                        seeds = seeds,
                        library = library,
                        providerPolicy = providerPolicy
                    )

                if (
                    generation !=
                    pipelineGeneration.get()
                ) {

                    return emptyList()
                }

                if (
                    rescueContributions.isNotEmpty()
                ) {

                    rawContributions +=
                        rescueContributions

                    val rescueMerged =
                        recommendationAggregator
                            .aggregate(
                                rawContributions
                            )

                    if (
                        rescueMerged.isNotEmpty()
                    ) {

                        activeRecommendations =
                            rescueMerged

                        directLocalMatches =
                            localLibraryMatcher
                                .match(
                                    recommendations = activeRecommendations,
                                    library = library,
                                    excludedTrackIds = excludedTrackIds,
                        diagnostic = trace
                                )

                        directLocalTrackCount =
                            directLocalMatches
                                .map { it.track.id }
                                .distinct()
                                .size
                    }
                }

                Log.i(
                    TAG,
                    "SMART DJ ARTIST RESCUE END | " +
                        "contributions=${rescueContributions.size} | " +
                        "localDirect=$directLocalTrackCount | " +
                        "target=$rescueCandidateTarget"
                )
            }

            /*
             * External services recommend tracks globally, but the user can
             * only play files that exist in the local GMMP library. When the
             * exact recommended recordings are missing, expand cautiously to
             * other local songs by strongly recommended artists and by the
             * current session's seed artists. This is intentionally a lower-
             * scored fallback and therefore cannot outrank a strong exact
             * track match.
             *
             * The artist fallback also understands acronym identities such as
             * "Machine Gun Kelly" <-> "MGK".
             */
            var artistFallbackMatches =
                if (
                    directLocalMatches.size <
                    targetPoolSize
                ) {

                    localArtistFallbackMatcher
                        .match(
                            recommendations = activeRecommendations,
                            seeds = remixerPreferredFallbackSeeds(seeds),
                            library = library,
                            excludedTrackIds = excludedTrackIds,
                            maxResults =
                                targetPoolSize * 2
                        )

                } else {

                    emptyList()
                }

            var rawLocalMatches =
                directLocalMatches +
                    artistFallbackMatches

            Log.i(
                TAG,
                "LOCAL MATCH COMBINED | " +
                    "direct=${directLocalMatches.size} | " +
                    "artistFallback=${artistFallbackMatches.size} | " +
                    "total=${rawLocalMatches.size}"
            )

            /*
             * Build 45: exactly one broader provider round is allowed, and
             * only when the normal provider round produced recommendations
             * but not a single local-library candidate (including the local
             * artist fallback). This keeps the common case cheap while giving
             * sparse/local libraries one additional chance.
             *
             * The seed cap remains unchanged. The broad round widens only the
             * provider result breadth: Last.fm asks for more similar tracks,
             * while ListenBrainz may use several accepted recording identities
             * instead of stopping after the first useful one.
             */
            if (
                rawLocalMatches.isEmpty() &&
                !broadSearchPerformed
            ) {

                broadSearchPerformed =
                    true

                Log.i(
                    TAG,
                    "SMART DJ BROAD SEARCH START | " +
                        "reason=no-local-matches | " +
                        "initialRecommendations=${merged.size} | " +
                        "seeds=${seeds.size}"
                )

                val broadContributions =
                    collectBroadSeedContributions(
                        seeds = seeds,
                        library = library,
                        providerPolicy = providerPolicy
                    )

                if (
                    generation !=
                    pipelineGeneration.get()
                ) {

                    return emptyList()
                }

                if (
                    broadContributions.isNotEmpty()
                ) {

                    val broadMerged =
                        recommendationAggregator
                            .aggregate(
                                rawContributions +
                                    broadContributions
                            )

                    if (
                        broadMerged.isNotEmpty()
                    ) {

                        activeRecommendations =
                            broadMerged

                        directLocalMatches =
                            localLibraryMatcher
                                .match(
                                    recommendations = activeRecommendations,
                                    library = library,
                                    excludedTrackIds = excludedTrackIds,
                        diagnostic = trace
                                )

                        artistFallbackMatches =
                            if (
                                directLocalMatches.size <
                                targetPoolSize
                            ) {

                                localArtistFallbackMatcher
                                    .match(
                                        recommendations = activeRecommendations,
                                        seeds = remixerPreferredFallbackSeeds(seeds),
                                        library = library,
                                        excludedTrackIds = excludedTrackIds,
                                        maxResults =
                                            targetPoolSize * 2
                                    )

                            } else {

                                emptyList()
                            }

                        rawLocalMatches =
                            directLocalMatches +
                                artistFallbackMatches

                        Log.i(
                            TAG,
                            "SMART DJ BROAD SEARCH END | " +
                                "broadContributions=${broadContributions.size} | " +
                                "merged=${activeRecommendations.size} | " +
                                "direct=${directLocalMatches.size} | " +
                                "artistFallback=${artistFallbackMatches.size} | " +
                                "totalLocal=${rawLocalMatches.size}"
                        )
                    }
                }

                if (
                    rawLocalMatches.isEmpty()
                ) {

                    Log.i(
                        TAG,
                        "SMART DJ BROAD SEARCH EXHAUSTED | no local matches"
                    )
                }
            }

            val duplicateContextTracks =
                buildDuplicateContextTracks(
                    session = session,
                    library = library,
                    additionalTrackIds = poolSeenTrackIds
                )

            val currentOptions =
                options

            if (trace != null) {
                trace.row("COUNTS", activeRecommendations.size, directLocalMatches.size,
                    artistFallbackMatches.size, rawLocalMatches.size, excludedTrackIds.size)
                // Final output and matched tracks are logged before the larger
                // provider candidate inventory, so a cap never hides the result.
            }

            val ratingProfile =
                localPreferenceRanker
                    .ratingThresholdProfile(
                        seeds = seeds,
                        library = library,
                        options = currentOptions
                    )

            trace?.row("RATING", ratingProfile.minimumRatingStars,
                ratingProfile.smartMedianRatingStars, ratingProfile.effectiveRatingStars)
            val rankedLocalMatches =
                localPreferenceRanker
                    .rank(
                        matches = rawLocalMatches,
                        library = library,
                        seeds = seeds,
                        duplicateContextTracks = duplicateContextTracks,
                        options = currentOptions,
                        diagnostic = trace
                    )

            var qualityMatches =
                applyPoolQualityGate(
                    matches = rankedLocalMatches,
                    targetPoolSize = targetPoolSize,
                    mode = "rating"
                )

            if (
                qualityMatches.isEmpty() &&
                ratingProfile.active &&
                currentOptions.fallbackWithoutRatingRestrictions
            ) {

                Log.i(
                    TAG,
                    "SMART DJ RATING FALLBACK START | " +
                        "minimum=${formatScore(ratingProfile.minimumRatingStars)} | " +
                        "smartMedian=${ratingProfile.smartMedianRatingStars?.let { formatScore(it) } ?: "off"} | " +
                        "effective=${formatScore(ratingProfile.effectiveRatingStars)}"
                )

                val fallbackOptions =
                    currentOptions.copy(
                        minimumRatingStars = 0.0,
                        smartRatingEnabled = false
                    )

                val fallbackRankedMatches =
                    localPreferenceRanker
                        .rank(
                            matches = rawLocalMatches,
                            library = library,
                            seeds = seeds,
                            duplicateContextTracks = duplicateContextTracks,
                            options = fallbackOptions,
                            diagnostic = trace
                        )

                val fallbackQualityMatches =
                    applyPoolQualityGate(
                        matches = fallbackRankedMatches,
                        targetPoolSize = targetPoolSize,
                        mode = "rating-fallback"
                    )

                if (
                    fallbackQualityMatches.isNotEmpty()
                ) {

                    qualityMatches =
                        fallbackQualityMatches

                    Log.i(
                        TAG,
                        "SMART DJ RATING FALLBACK APPLIED | " +
                            "accepted=${qualityMatches.size}"
                    )

                    showSessionNoticeOnce(
                        sessionId = session.sessionId,
                        noticeKey = "rating-fallback",
                        message = "No suitable tracks met the current rating rules. GoneSmart is temporarily ignoring Minimum Rating and Smart Rating for this recommendation pool."
                    )

                    runtimeReporter.report(
                        mode = GoneSmartRuntimeContract.MODE_SMART,
                        message = "Rating fallback active: Minimum Rating and Smart Rating were ignored for the current recommendation pool.",
                        appendEvent = true
                    )
                }
            }

            if (
                generation !=
                pipelineGeneration.get()
            ) {

                return emptyList()
            }

            finishStats(activeRecommendations, rawLocalMatches, qualityMatches)
            traceOutcome = if (qualityMatches.isEmpty()) "no_accepted_matches" else "pool_candidates"
            if (trace != null) {
                // Actual pool candidates, not a claim that the track played.
                qualityMatches.forEachIndexed { index, match ->
                    trace.match("ACCEPTED", match, index + 1)
                }
                rawLocalMatches.forEach { match ->
                    trace.match("MATCH", match, null)
                }
                rankedLocalMatches.forEachIndexed { index, match ->
                    trace.match("RANKED", match, index + 1)
                }
                activeRecommendations.take(120).forEach { recommendation ->
                    trace.row("CANDIDATE", recommendation.artist, recommendation.title,
                        recommendation.totalScore, recommendation.localTrackContributions.keys.joinToString(","))
                    recommendation.contributions.forEach { contribution ->
                        trace.row("SOURCE", recommendation.artist, recommendation.title,
                            contribution.provider, contribution.seed.track.id,
                            contribution.providerSimilarity, contribution.seedWeight,
                            contribution.identityConfidence, contribution.weightedScore)
                    }
                }
                if (activeRecommendations.size > 120) trace.row("CANDIDATE_LIMIT", activeRecommendations.size, 120)
            }
            qualityMatches
                .map {
                    it.track.id
                }
                .distinct()

        } catch (throwable: Throwable) {

            traceOutcome = "error"
            trace?.row("ERROR", throwable.javaClass.simpleName)
            Log.e(
                TAG,
                "Recommendation aggregation failed",
                throwable
            )

            emptyList()

        } finally {

            if (trace != null && options.detailedMatchHistory) {
                runCatching {
                    trace.row("END", traceOutcome, System.currentTimeMillis())
                    DetailedMatchHistory.publish(gmmpAppContext, trace.finish(),
                        remoteSettingsPreferences?.getString(DetailedMatchHistory.TOKEN_KEY, null))
                }.onFailure { Log.w(TAG, "MATCH HISTORY | unable to publish diagnostic batch") }
            }
            Log.i(
                TAG,
                "========== GONESMART AGGREGATION END =========="
            )
        }
    }

    private fun applyPoolQualityGate(
        matches: List<LocalRecommendationMatch>,
        targetPoolSize: Int,
        mode: String
    ): List<LocalRecommendationMatch> {

        val accepted =
            matches
                .filter { match ->

                    RecommendationQualityPolicy.accepts(
                        match,
                        MIN_POOL_RECOMMENDATION_SCORE,
                        MIN_POOL_LOCAL_MATCH_SCORE
                    )
                }
                .take(
                    targetPoolSize
                )

        Log.i(
            TAG,
            "SMART DJ QUALITY GATE | " +
                "mode=$mode | " +
                "input=${matches.size} | " +
                "accepted=${accepted.size} | " +
                "minRecommendation=$MIN_POOL_RECOMMENDATION_SCORE | " +
                "minLocalMatch=$MIN_POOL_LOCAL_MATCH_SCORE"
        )

        return accepted
    }

    private fun buildDuplicateContextTracks(
        session: QueueSessionSnapshot,
        library: List<GmmpLibraryTrack>,
        additionalTrackIds: Set<Long>
    ): List<TrackInfo> {

        val result =
            mutableListOf<TrackInfo>()

        session
            .currentItem
            ?.let {
                result +=
                    it.track
            }

        session
            .pastItems
            .sortedByDescending {
                it.queuePosition
            }
            .take(
                RECENT_DUPLICATE_HISTORY_LIMIT
            )
            .forEach {
                result +=
                    it.track
            }

        session
            .upcomingItems
            .forEach {
                result +=
                    it.track
            }

        result +=
            session.userAnchorTracks

        result +=
            session.recentGeneratedTracks

        if (
            additionalTrackIds.isNotEmpty()
        ) {

            library
                .asSequence()
                .filter {
                    it.track.id in
                        additionalTrackIds
                }
                .forEach {
                    result +=
                        it.track
                }
        }

        return result
            .distinctBy {
                it.id
            }
    }

    private fun setAutoDjTrackId(
        row: Any,
        trackId: Long
    ) {

        val field =
            findField(
                type = row.javaClass,
                name = "a"
            )

        field.isAccessible =
            true

        when (
            field.type
        ) {

            java.lang.Long.TYPE -> {

                field.setLong(
                    row,
                    trackId
                )
            }

            java.lang.Integer.TYPE -> {

                field.setInt(
                    row,
                    trackId.toInt()
                )
            }

            else -> {

                field.set(
                    row,
                    trackId
                )
            }
        }
    }

    private val previewExecutor = Executors.newSingleThreadExecutor()
    private val previewActive = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun previewRequest(context: Context, intent: Intent) {
        val token = remoteSettingsPreferences?.getString(DetailedMatchHistory.TOKEN_KEY, null)
        if (token.isNullOrBlank() || token != intent.getStringExtra(DetailedMatchHistory.TOKEN_KEY)) return
        val nonce = intent.getStringExtra("nonce")?.takeIf { it.length == 36 } ?: return
        fun reply(rows: List<String>) = SimilarityPreview.respond(context, nonce, rows)
        if (!previewActive.compareAndSet(false, true)) {
            reply(listOf("Another test is running. Please retry shortly."))
            return
        }
        previewExecutor.execute {
            try {
                val owner = trackMixAutoDj?.get()
                if (owner == null) reply(listOf("Open the GMMP player first."))
                else {
                    val once = RecommendationProvider.entries.firstOrNull {
                        it.name == intent.getStringExtra("source") && it.name == intent.getStringExtra("allowOnce") &&
                            RecommendationProviderRegistry.require(it).networkRequired
                    }
                    reply(ProviderMonitor.withConsent(once) { previewRanking(owner, intent) })
                }
            } catch (e: Exception) {
                Log.w(TAG, "Similarity test failed: ${e.javaClass.simpleName}")
                reply(listOf("Could not read recommendations. Refresh GMMP and retry."))
            } finally { previewActive.set(false) }
        }
    }

    private fun previewRanking(owner: Any, intent: Intent): List<String> {
        val selection = intent.getStringExtra("source")
        val single = RecommendationProvider.entries.firstOrNull { it.name == selection }
        if (single == null && selection != "ALL") return listOf("Unknown provider.")
        // Preview can be the first request after a GMMP restart.
        ProviderDashboard.start(gmmpAppContext, remoteSettingsPreferences)
        val allowed = intent.getStringArrayExtra("enabled").orEmpty().toSet()
        val base = RecommendationProviderPolicy.from(options)
        val requested = if (single == null) base.enabledProviders.filter { it.name in allowed }.toSet() else setOf(single)
        val sources = requested.filterTo(mutableSetOf()) {
            !RecommendationProviderRegistry.require(it).networkRequired ||
                (((it.name in allowed && base.isEnabled(it)) || ProviderMonitor.permits(it)) && ProviderMonitor.available(it))
        }
        if (sources.isEmpty()) return listOf(single?.let { ProviderMonitor.reason(it).takeIf { s -> s.isNotBlank() } }
            ?: "Source paused or disabled. Check Smart DJ settings in GMMP.")
        val policy = if (single == null) ProviderMonitor.adapt(base).copy(enabledProviders = sources)
            else base.copy(enabledProviders = sources, providerWeights = mapOf(single to 1.0))
        artistCatalog.ensureLoaded(owner)
        val library = gmmpLibraryReader.read(owner)
        val id = intent.getLongExtra("seed", -1)
        val track = library.firstOrNull { it.track.id == id &&
            AudioLookup.normalize(it.track.path.orEmpty()) == intent.getStringExtra("path") }?.track
            ?: return listOf("Song unavailable. Refresh the GMMP catalog.")
        val seed = RecommendationSeed(track, SeedType.CURRENT, 0)
        val seeds = listOf(seed)
        val raw = mutableListOf<RawRecommendationContribution>()
        fun add(source: RecommendationProvider, row: GmmpLibraryTrack, score: Double) {
            val t = row.track
            raw.add(RawRecommendationContribution(source, seed, t.artist ?: return, t.title ?: return,
                null, score, 1.0, 1.0, policy.weight(source), t.id))
        }
        val playlist = RecommendationProvider.LOCAL_PLAYLIST
        val albums = RecommendationProvider.LOCAL_LIBRARY
        val audio = RecommendationProvider.LOCAL_AUDIO
        if (playlist in sources) LocalPlaylistAffinityProvider().collect(owner, seeds, library,
            policy.playlistSizeWeighting, 60).signals.forEach { add(playlist, it.libraryTrack, it.score) }
        if (albums in sources) LocalLibraryAffinityProvider().collect(owner, seeds, library, 60)
            .forEach { add(albums, it.libraryTrack, it.score) }
        LocalDiscovery().collect(gmmpAppContext, library, seeds, null, policy) {
            runCatching { readDiscoveryTags(owner) }.getOrDefault(emptyMap())
        }.forEach { (source, signals) -> signals.forEach { add(source, it.libraryTrack, it.score) } }
        if (audio in sources) raw += AudioLookup.request(gmmpAppContext,
            remoteSettingsPreferences?.getString(DetailedMatchHistory.TOKEN_KEY, null),
            seeds, library, policy.weight(audio), ::seedWeight)
        if (sources.any { RecommendationProviderRegistry.require(it).networkRequired }) {
            val metadata = metadataNormalizer.normalize(trackInputResolver.resolve(track).track)
            raw += collectSeedContributions(1, seed, metadata, library, policy)
        }
        val candidates = RecommendationAggregator(metadataNormalizer).aggregate(raw)
        val matches = LocalLibraryMatcher(metadataNormalizer, trackInputResolver)
            .match(candidates, library, setOf(id)).sortedByDescending { it.finalScore }
            .distinctBy { it.libraryTrack.track.id }.take(20)
        val rows = matches.mapIndexed { i, match ->
            val t = match.libraryTrack.track
            val names = match.recommendation.contributions.map { it.provider }.distinct()
                .joinToString(" + ") { ProviderDashboard.name(it) }
            "${i+1}. ${t.artist} • ${t.title}\n$names"
        }
        if (rows.isEmpty() && single == RecommendationProvider.LOCAL_LISTENING)
            return listOf("No learned links for this song yet.")
        if (single != null && RecommendationProviderRegistry.require(single).networkRequired) {
            if (networkStateReader.getState() != GoneSmartNetworkState.ONLINE)
                return listOf("Offline • connect to test this provider.")
            val shown = matches.mapTo(hashSetOf()) { it.recommendation }
            val extra = candidates.filterNot { it in shown }.take(20 - rows.size)
            val note = "${candidates.size} candidates • ${rows.size} local results shown"
            return listOf(note) + rows + extra.map { "${it.artist} • ${it.title}\nNot matched in GMMP" }
        }
        return listOf("${candidates.size} candidates • ${rows.size} local results shown") + rows
    }

    private fun submitProvider(work: () -> List<RawRecommendationContribution>): Future<List<RawRecommendationContribution>> {
        val test = ProviderMonitor.testing()
        val consent = ProviderMonitor.consent()
        return providerExecutor.submit<List<RawRecommendationContribution>> {
            if (test) ProviderMonitor.withConsent(consent, work) else work()
        }
    }

    private fun collectSeedContributions(
        seedNumber: Int,
        seed: RecommendationSeed,
        metadata: NormalizedTrackMetadata,
        library: List<GmmpLibraryTrack>,
        providerPolicy: RecommendationProviderPolicy,
        broadSearch: Boolean = false,
        allowArtistFallback: Boolean = false,
        artistFallbackOnly: Boolean = false
    ): List<RawRecommendationContribution> {
        if (networkStateReader.getState() != GoneSmartNetworkState.ONLINE) {
            return emptyList()
        }

        val startedNs = System.nanoTime()
        if (providerPolicy.remainingNs() == 0L) return emptyList()
        val tasks = mutableListOf<Pair<RecommendationProvider, Future<List<RawRecommendationContribution>>>>()

        val completedRecordings = java.util.concurrent.atomic.AtomicReference<List<RawRecommendationContribution>>(emptyList())
        if (providerPolicy.isEnabled(RecommendationProvider.LISTENBRAINZ) &&
            ProviderMonitor.available(RecommendationProvider.LISTENBRAINZ)) {
            tasks += RecommendationProvider.LISTENBRAINZ to
                submitProvider {
                    collectListenBrainzContributions(
                        completed = { completedRecordings.set(it) },
                        seedNumber = seedNumber,
                        seed = seed,
                        metadata = metadata,
                        library = library,
                        broadSearch = broadSearch,
                        // Allow a bounded artist rescue even when local providers fill the pool.
                        allowArtistFallback = allowArtistFallback || (!broadSearch && seedNumber == 1),
                        artistFallbackOnly = artistFallbackOnly
                    )
                }
        }
        if (providerPolicy.isEnabled(RecommendationProvider.LASTFM) &&
            ProviderMonitor.available(RecommendationProvider.LASTFM)) {
            tasks += RecommendationProvider.LASTFM to
                submitProvider {
                    collectLastFmContributions(
                        seedNumber = seedNumber,
                        seed = seed,
                        metadata = metadata,
                        broadSearch = broadSearch,
                        allowArtistFallback = allowArtistFallback,
                        artistFallbackOnly = artistFallbackOnly
                    )
                }
        }

        if (!broadSearch && !artistFallbackOnly && seedNumber <= 2 &&
            providerPolicy.isEnabled(RecommendationProvider.RECCOBEATS) &&
            ProviderMonitor.available(RecommendationProvider.RECCOBEATS)) {
            tasks += RecommendationProvider.RECCOBEATS to submitProvider {
                monitored(RecommendationProvider.RECCOBEATS) {
                    discoveryClient.recommendations(metadata).also { rows ->
                        Log.i(TAG, "RECCOBEATS | seed=$seedNumber | results=${rows.size}")
                    }.mapIndexed { rank, row ->
                        RawRecommendationContribution(RecommendationProvider.RECCOBEATS, seed,
                            row.artists.joinToString("; "), row.title, null, 0.88 / (1 + 0.025 * rank),
                            seedWeight(seed), 0.9)
                    }
                }
            }
        }
        providerPolicy.attempted.addAll(tasks.map { it.first })
        if (tasks.isEmpty()) return emptyList()

        val result = mutableListOf<RawRecommendationContribution>()
        for ((provider, future) in tasks) {
            val contributions = try {
                future.get(providerPolicy.remainingNs(), java.util.concurrent.TimeUnit.NANOSECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                future.cancel(true)
                val partial = if (provider == RecommendationProvider.LISTENBRAINZ)
                    completedRecordings.get() else emptyList()
                if (partial.isEmpty()) ProviderMonitor.fail(provider, "Online time budget exceeded")
                Log.w(TAG, "$provider | seed=$seedNumber | online deadline reached | retained=${partial.size}")
                partial
            } catch (interrupted: InterruptedException) {
                tasks.forEach { it.second.cancel(true) }
                Thread.currentThread().interrupt()
                return emptyList()
            } catch (throwable: Throwable) {
                if (RecommendationProviderPolicy.from(options).isEnabled(provider)) {
                    ProviderMonitor.fail(provider, "Request failed")
                    Log.w(TAG, "$provider | seed=$seedNumber | failure=${ProviderMonitor.reason(provider)}")
                }
                emptyList()
            }

            val providerWeight = providerPolicy.weight(provider)
            result += contributions.map { it.copy(providerWeight = providerWeight) }
        }

        Log.i(
            TAG,
            "SMART DJ PROVIDER ROUND | seed=$seedNumber | " +
                "stage=${when {
                    artistFallbackOnly -> "artist-rescue"
                    broadSearch -> "broad"
                    else -> "direct"
                }} | " +
                "enabled=${tasks.map { it.first }} | contributions=${result.size} | " +
                "elapsedMs=${(System.nanoTime() - startedNs) / 1_000_000L}"
        )
        return result
    }

    private fun collectArtistRescueContributions(
        seeds: List<RecommendationSeed>,
        library: List<GmmpLibraryTrack>,
        providerPolicy: RecommendationProviderPolicy
    ): List<RawRecommendationContribution> {
        if (networkStateReader.getState() != GoneSmartNetworkState.ONLINE) {
            return emptyList()
        }

        val result =
            mutableListOf<RawRecommendationContribution>()

        seeds.forEachIndexed { seedIndex, seed ->
            val seedNumber = seedIndex + 1
            val resolvedInput = trackInputResolver.resolve(seed.track)
            val metadata = metadataNormalizer.normalize(resolvedInput.track)
            if (metadata.searchArtist.isBlank() || metadata.searchTitle.isBlank()) {
                return@forEachIndexed
            }

            var contributions =
                collectSeedContributions(
                    seedNumber = seedNumber,
                    seed = seed,
                    metadata = metadata,
                    library = library,
                    providerPolicy = providerPolicy,
                    allowArtistFallback = true,
                    artistFallbackOnly = true
                )

            if (
                contributions.isEmpty() &&
                resolvedInput.source != TrackInputSource.TAGS
            ) {
                val fallbackTrack =
                    buildProviderFallbackTrack(
                        resolvedInput.track
                    )
                if (fallbackTrack != null) {
                    val fallbackMetadata =
                        metadataNormalizer
                            .normalize(
                                fallbackTrack
                            )
                    if (
                        fallbackMetadata.searchArtist.isNotBlank() &&
                        fallbackMetadata.searchTitle.isNotBlank()
                    ) {
                        contributions =
                            collectSeedContributions(
                                seedNumber = seedNumber,
                                seed = seed,
                                metadata = fallbackMetadata,
                                library = library,
                                providerPolicy = providerPolicy,
                                allowArtistFallback = true,
                                artistFallbackOnly = true
                            )
                    }
                }
            }

            result +=
                contributions
        }

        return result
    }

    private fun collectBroadSeedContributions(
        seeds: List<RecommendationSeed>,
        library: List<GmmpLibraryTrack>,
        providerPolicy: RecommendationProviderPolicy
    ): List<RawRecommendationContribution> {
        if (networkStateReader.getState() != GoneSmartNetworkState.ONLINE) {
            return emptyList()
        }

        val result = mutableListOf<RawRecommendationContribution>()
        seeds.forEachIndexed { seedIndex, seed ->
            val seedNumber = seedIndex + 1
            val resolvedInput = trackInputResolver.resolve(seed.track)
            val metadata = metadataNormalizer.normalize(resolvedInput.track)
            if (metadata.searchArtist.isBlank() || metadata.searchTitle.isBlank()) {
                return@forEachIndexed
            }

            var contributions = collectSeedContributions(
                seedNumber = seedNumber,
                seed = seed,
                metadata = metadata,
                library = library,
                providerPolicy = providerPolicy,
                broadSearch = true,
                allowArtistFallback = true
            )

            if (contributions.isEmpty() && resolvedInput.source != TrackInputSource.TAGS) {
                val fallbackTrack = buildProviderFallbackTrack(resolvedInput.track)
                if (fallbackTrack != null) {
                    val fallbackMetadata = metadataNormalizer.normalize(fallbackTrack)
                    if (fallbackMetadata.searchArtist.isNotBlank() &&
                        fallbackMetadata.searchTitle.isNotBlank()
                    ) {
                        contributions = collectSeedContributions(
                            seedNumber = seedNumber,
                            seed = seed,
                            metadata = fallbackMetadata,
                            library = library,
                            providerPolicy = providerPolicy,
                            broadSearch = true
                        )
                    }
                }
            }
            result += contributions
        }
        return result
    }

    private fun remixerPreferredFallbackSeeds(
        seeds: List<RecommendationSeed>
    ): List<RecommendationSeed> = seeds.map { seed ->
        runCatching {
            val resolved = trackInputResolver.resolve(seed.track)
            val metadata = metadataNormalizer.normalize(resolved.track)
            RemixSourcePriorityPolicy.localFallbackSeed(
                seed, metadata, metadataNormalizer::comparisonKey
            )
        }.getOrDefault(seed)
    }

    /**
     * A genre is read from Last.fm's community artist tags, never from the
     * device's potentially wrong ID3 genre. Matching the *genre's artists*
     * against the local catalog reaches songs omitted by top-track charts.
     * Only explicit remix producers can authorize this special rescue path.
     */
    private fun boundedGenreRescue(policy: RecommendationProviderPolicy,
        work: () -> List<RawRecommendationContribution>): List<RawRecommendationContribution> {
        val id = RecommendationProvider.LASTFM
        if (!policy.isEnabled(id) || !ProviderMonitor.available(id) || policy.remainingNs() == 0L) return emptyList()
        val task = providerExecutor.submit<List<RawRecommendationContribution>> { work() }
        return try {
            task.get(policy.remainingNs(), java.util.concurrent.TimeUnit.NANOSECONDS)
        } catch (_: InterruptedException) {
            task.cancel(true)
            Thread.currentThread().interrupt()
            emptyList()
        } catch (_: java.util.concurrent.TimeoutException) {
            task.cancel(true)
            ProviderMonitor.fail(id, "Online time budget exceeded")
            emptyList()
        } catch (_: java.util.concurrent.ExecutionException) {
            ProviderMonitor.fail(id, "Genre lookup failed")
            emptyList()
        }
    }

    private fun collectRemixGenreLibraryContributions(
        seeds: List<RecommendationSeed>,
        library: List<GmmpLibraryTrack>,
        excludedTrackIds: Set<Long>,
        providerPolicy: RecommendationProviderPolicy
    ): List<RawRecommendationContribution> {
        if (!providerPolicy.isEnabled(RecommendationProvider.LASTFM) ||
            !lastFmClient.isConfigured() || !ProviderMonitor.available(RecommendationProvider.LASTFM)
        ) return emptyList()

        val results = mutableListOf<RawRecommendationContribution>()
        val observedRemixers = mutableSetOf<String>()
        for (seed in seeds) {
            val metadata = runCatching {
                metadataNormalizer.normalize(trackInputResolver.resolve(seed.track).track)
            }.getOrNull() ?: continue
            val remixers = RemixSourcePriorityPolicy.remixArtists(
                metadata, metadataNormalizer::comparisonKey
            )
            for (remixer in remixers) {
                if (observedRemixers.size >= 2) break
                if (!observedRemixers.add(metadataNormalizer.comparisonKey(remixer))) continue
                val tags = runCatching { lastFmClient.getArtistGenreTags(remixer) }
                    .onFailure { Log.w(TAG, "REMIX GENRE TAGS failed | remixer=$remixer", it) }
                    .getOrDefault(emptyList())
                val styles = ExternalGenrePolicy.select(tags, limit = 2)
                Log.i(TAG, "SMART DJ REMIX GENRE | remixer=$remixer | " +
                    "tags=${tags.size} | recognized=$styles")
                for (style in styles) {
                    val artists = runCatching { lastFmClient.getGenreTopArtists(style) }
                        .onFailure { Log.w(TAG, "REMIX GENRE ARTISTS failed | genre=$style", it) }
                        .getOrDefault(emptyList())
                    val signals = artists.map { artist -> ListenBrainzSimilarArtist(
                        artistMbid = "",
                        artistName = artist.name,
                        score = artist.match,
                        referenceMbid = null
                    ) }
                    val local = localArtistSignalExpander.expand(
                        artists = signals,
                        library = library,
                        excludedTrackIds = excludedTrackIds + seed.track.id,
                        maxArtists = 50,
                        maxTracksPerArtist = 3
                    )
                    Log.i(TAG, "SMART DJ REMIX GENRE LOCAL | remixer=$remixer | " +
                        "genre=$style | remoteArtists=${artists.size} | " +
                        "localTracks=${local.size}")
                    results += local.mapNotNull { match ->
                        val track = match.libraryTrack.track
                        val artist = track.artist?.trim().orEmpty()
                        val title = track.title?.trim().orEmpty()
                        if (artist.isBlank() || title.isBlank()) null else
                            RawRecommendationContribution(
                                provider = RecommendationProvider.LASTFM,
                                seed = seed,
                                artist = artist,
                                title = title,
                                mbid = null,
                                providerSimilarity = match.providerScore,
                                seedWeight = seedWeight(seed),
                                identityConfidence = 0.90,
                                providerWeight = providerPolicy.weight(RecommendationProvider.LASTFM)
                            )
                    }
                }
            }
        }
        return results
    }

    private fun buildProviderFallbackTrack(
        track: TrackInfo
    ): TrackInfo? {

        val title =
            track.title
                ?.trim()
                .orEmpty()

        if (
            title.isBlank()
        ) {

            return null
        }

        val fallbackTitle =
            CUSTOM_NUMBERED_EDIT_SUFFIX_REGEX
                .replace(
                    title,
                    ""
                )
                .trim()

        if (
            fallbackTitle.isBlank() ||
            fallbackTitle ==
            title
        ) {

            return null
        }

        return track.copy(
            title = fallbackTitle
        )
    }

    private fun collectListenBrainzContributions(
        completed: (List<RawRecommendationContribution>) -> Unit,
        seedNumber: Int,
        seed: RecommendationSeed,
        metadata: NormalizedTrackMetadata,
        library: List<GmmpLibraryTrack>,
        broadSearch: Boolean = false,
        allowArtistFallback: Boolean = false,
        artistFallbackOnly: Boolean = false
    ): List<RawRecommendationContribution> {
        val broadContributions = mutableListOf<RawRecommendationContribution>()
        var identitiesUsed = 0

        try {
            val matches = listenBrainzClient.searchRecording(
                artist = metadata.searchArtist,
                title = metadata.searchTitle
            )
            val evaluations = matchSelector.evaluateAll(metadata, matches)
                .filter { it.accepted }
                .take(
                    if (broadSearch) BROAD_LISTENBRAINZ_MAX_RECORDING_MATCHES
                    else MAX_RECORDING_MATCHES_TO_TRY
                )

            if (!artistFallbackOnly) {
                for (evaluation in evaluations) {
                    val similar = try {
                    listenBrainzClient.getSimilarRecordings(evaluation.match.recordingMbid)
                } catch (_: Throwable) {
                    emptyList()
                }
                if (similar.isEmpty()) continue

                val highest = similar.maxOfOrNull { it.score }
                    ?.takeIf { it > 0.0 } ?: 1.0
                val mapped = similar.map { item ->
                    RawRecommendationContribution(
                        provider = RecommendationProvider.LISTENBRAINZ,
                        seed = seed,
                        artist = item.artistName,
                        title = item.recordingName,
                        mbid = item.recordingMbid,
                        providerSimilarity = (item.score / highest).coerceIn(0.0, 1.0),
                        seedWeight = seedWeight(seed),
                        identityConfidence = evaluation.totalScore.coerceIn(0.0, 1.0)
                    )
                }

                Log.i(
                    TAG,
                    (if (broadSearch) "LB BROAD" else "LB") +
                        " TRACK CONTRIBUTIONS seed=$seedNumber | results=${mapped.size} | " +
                        "identityConfidence=${formatScore(evaluation.totalScore)}"
                )

                if (!broadSearch) return mapped
                broadContributions += mapped
                completed(broadContributions.distinctBy { Triple(it.artist, it.title, it.mbid) })
                identitiesUsed++
                    if (identitiesUsed >= BROAD_LISTENBRAINZ_IDENTITIES_TO_USE) break
                }

                if (broadContributions.isNotEmpty()) {
                    return broadContributions.distinctBy {
                        Triple(it.artist, it.title, it.mbid)
                    }
                }
            }

            if (!allowArtistFallback) {
                return emptyList()
            }

            // A bootleg's original artist is not evidence of the bootleg's
            // sound. Without a version-matched recording, the original's
            // similar-artists graph would turn Re-Style into Armin trance.
            // Last.fm's remixer-first genre/artist rescue covers this case.
            if (!RemixSourcePriorityPolicy.allowUnverifiedOriginalArtistFallback(
                    metadata.remixArtists.isNotEmpty()
                )) {
                Log.i(TAG, "LB ARTIST FALLBACK SKIPPED | seed=$seedNumber | " +
                    "reason=remix-version-not-verified")
                return emptyList()
            }

            // Recording graph exhausted: use ListenBrainz's official
            // similar-artists dataset as a lower-confidence signal and expand
            // it only to tracks that are already in the local GMMP library.
            // A sparse/new track may have no accepted recording identity even
            // though recording search still returned a reliable artist MBID.
            // Recover only that artist identity; never treat the rejected
            // recording row itself as a track recommendation.
            val fallbackEvaluation = evaluations.firstOrNull {
                it.match.artistMbids.isNotEmpty()
            }
            val acceptedArtistMbid =
                fallbackEvaluation?.match?.artistMbids?.firstOrNull()
            val recoveredArtistIdentity =
                if (acceptedArtistMbid.isNullOrBlank()) {
                    ListenBrainzArtistIdentityPolicy.select(
                        metadata = metadata,
                        matches = matches,
                        comparisonKey = metadataNormalizer::comparisonKey,
                        artistMbidsForRecording = { match ->
                            if (match.artistMbids.isNotEmpty()) {
                                match.artistMbids
                            } else {
                                try {
                                    listenBrainzClient.getArtistMbidsForRecording(
                                        match.recordingMbid
                                    )
                                } catch (t: Throwable) {
                                    Log.w(
                                        TAG,
                                        "LB ARTIST ID LOOKUP FAILED seed=$seedNumber | " +
                                            "recording=${match.recordingMbid} | " +
                                            "${t.javaClass.simpleName}: ${t.message}"
                                    )
                                    emptyList()
                                }
                            }
                        }
                    )
                } else {
                    null
                }
            val artistMbid = acceptedArtistMbid ?: recoveredArtistIdentity?.artistMbid
            val fallbackConfidence =
                fallbackEvaluation?.totalScore?.coerceIn(0.0, 1.0)
                    ?: recoveredArtistIdentity?.confidence?.coerceIn(0.0, 1.0)
                    ?: 0.0

            if (recoveredArtistIdentity != null) {
                Log.i(
                    TAG,
                    "LB ARTIST IDENTITY FALLBACK seed=$seedNumber | " +
                        "artist=${recoveredArtistIdentity.artistName} | " +
                        "confidence=${formatScore(recoveredArtistIdentity.confidence)}"
                )
            } else if (acceptedArtistMbid.isNullOrBlank()) {
                Log.i(
                    TAG,
                    "LB ARTIST FALLBACK UNAVAILABLE seed=$seedNumber | " +
                        "recordingMatches=${matches.size}"
                )
            }

            if (!artistMbid.isNullOrBlank() && fallbackConfidence > 0.0) {
                val artists = try {
                    listenBrainzClient.getSimilarArtists(
                        artistMbid = artistMbid,
                        limit = if (broadSearch) 20 else 12
                    )
                } catch (_: Throwable) {
                    emptyList()
                }
                fun expandLocal(rows: List<ListenBrainzSimilarArtist>) = localArtistSignalExpander.expand(
                    artists = rows, library = library, excludedTrackIds = setOf(seed.track.id),
                    maxArtists = if (broadSearch) 20 else 12, maxTracksPerArtist = 3
                )
                var expanded = expandLocal(artists)
                if (expanded.isEmpty() && seedNumber <= 2 && ProviderMonitor.available(RecommendationProvider.LISTENBRAINZ)) {
                    val radio = monitored(RecommendationProvider.LISTENBRAINZ) {
                        discoveryClient.radio(artistMbid, RecommendationProviderPolicy.from(options).variety)
                    }
                    expanded = expandLocal(radio)
                    Log.i(TAG, "LB RADIO | artists=${radio.size} | local=${expanded.size}")
                }
                if (expanded.isNotEmpty()) {
                    Log.i(
                        TAG,
                        "LB ARTIST FALLBACK seed=$seedNumber | artists=${artists.size} | " +
                            "localTracks=${expanded.size} | identityConfidence=${formatScore(fallbackConfidence)}"
                    )
                    return expanded.mapNotNull { item ->
                        val artist = item.libraryTrack.track.artist?.trim().orEmpty()
                        val title = item.libraryTrack.track.title?.trim().orEmpty()
                        if (artist.isBlank() || title.isBlank()) null else
                            RawRecommendationContribution(
                                provider = RecommendationProvider.LISTENBRAINZ,
                                seed = seed,
                                artist = artist,
                                title = title,
                                mbid = null,
                                providerSimilarity = (
                                    item.providerScore * LISTENBRAINZ_ARTIST_FALLBACK_PENALTY
                                ).coerceIn(0.0, 1.0),
                                seedWeight = seedWeight(seed),
                                identityConfidence = fallbackConfidence
                            )
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "ListenBrainz contribution collection failed for seed $seedNumber", t)
        }
        return emptyList()
    }

    private fun collectLastFmContributions(
        seedNumber: Int,
        seed: RecommendationSeed,
        metadata: NormalizedTrackMetadata,
        broadSearch: Boolean = false,
        allowArtistFallback: Boolean = false,
        artistFallbackOnly: Boolean = false
    ): List<RawRecommendationContribution> {
        if (!lastFmClient.isConfigured()) return emptyList()

        // Version producers are stronger musical identity evidence than the
        // original's credited singer/composer. Never use the original's
        // track similarity until both remixer-specific routes fail.
        val remixArtists = RemixSourcePriorityPolicy.remixArtists(
            metadata, metadataNormalizer::comparisonKey
        )
        if (remixArtists.isNotEmpty()) {
            for (remixer in remixArtists) {
                if (!artistFallbackOnly) {
                    val title = metadata.searchTitle
                    val remixIdentity = try {
                        lastFmClient.resolveTrack(remixer, title)
                    } catch (_: Throwable) {
                        null
                    }
                    if (remixIdentity != null) {
                        val similar = try {
                            lastFmClient.getSimilarTracksDirect(
                                remixIdentity,
                                if (broadSearch) BROAD_LASTFM_RESULT_LIMIT else LASTFM_RESULT_LIMIT
                            )
                        } catch (_: Throwable) {
                            emptyList()
                        }
                        if (similar.isNotEmpty()) {
                            Log.i(TAG, "LASTFM REMIX DIRECT | seed=$seedNumber | " +
                                "artist=$remixer | results=${similar.size}")
                            return mapLastFmContributions(similar, seed, 0.95)
                        }
                    }
                }

                if (allowArtistFallback) {
                    val genre = collectLastFmGenreContributions(
                        seedNumber = seedNumber, seed = seed, artist = remixer,
                        identityConfidence = 0.93
                    )
                    if (genre.isNotEmpty()) return genre

                    val similarArtists = try {
                        lastFmClient.getArtistFallbackTracks(
                            remixer,
                            if (broadSearch) BROAD_LASTFM_RESULT_LIMIT else LASTFM_RESULT_LIMIT
                        )
                    } catch (_: Throwable) {
                        emptyList()
                    }
                    if (similarArtists.isNotEmpty()) {
                        Log.i(TAG, "LASTFM REMIX ARTIST | seed=$seedNumber | " +
                            "artist=$remixer | results=${similarArtists.size}")
                        return mapLastFmContributions(similarArtists, seed, 0.88)
                    }
                }
            }
            if (!allowArtistFallback) return emptyList()
        }

        val queryCandidates = buildLastFmQueryCandidates(metadata)
        val testedIdentityKeys = mutableSetOf<String>()
        var fallbackIdentity: LastFmTrackIdentity? = null
        var fallbackConfidence = 0.0

        for (candidate in queryCandidates) {
            val identity = try {
                lastFmClient.resolveTrack(candidate.artist, candidate.title)
            } catch (_: Throwable) {
                null
            } ?: continue

            val identityKey = buildLastFmIdentityKey(identity)
            if (!testedIdentityKeys.add(identityKey)) continue

            val identityConfidence = RemixSourcePriorityPolicy.originalIdentityConfidence(
                lastFmIdentityConfidence(metadata, candidate), remixArtists.isNotEmpty()
            )
            if (identityConfidence > fallbackConfidence) {
                fallbackIdentity = identity
                fallbackConfidence = identityConfidence
            }

            if (artistFallbackOnly) {
                continue
            }

            val similar = try {
                lastFmClient.getSimilarTracksDirect(
                    identity = identity,
                    limit = if (broadSearch) BROAD_LASTFM_RESULT_LIMIT else LASTFM_RESULT_LIMIT
                )
            } catch (_: Throwable) {
                emptyList()
            }
            if (similar.isEmpty()) continue

            Log.i(
                TAG,
                (if (broadSearch) "LASTFM BROAD" else "LASTFM") +
                    " TRACK CONTRIBUTIONS seed=$seedNumber | results=${similar.size} | " +
                    "identityConfidence=${formatScore(identityConfidence)} | " +
                    "source=${candidate.artist} - ${candidate.title}"
            )
            return mapLastFmContributions(similar, seed, identityConfidence)
        }

        if (!allowArtistFallback) {
            return emptyList()
        }

        if (remixArtists.isEmpty()) {
            val genre = collectLastFmGenreContributions(
                seedNumber = seedNumber, seed = seed,
                artist = fallbackIdentity?.artistName ?: metadata.searchArtist,
                identityConfidence = 0.80
            )
            if (genre.isNotEmpty()) return genre
        }

        val identity = fallbackIdentity ?: return emptyList()
        val fallback = try {
            lastFmClient.getArtistFallbackTracks(
                artist = identity.artistName,
                limit = if (broadSearch) BROAD_LASTFM_RESULT_LIMIT else LASTFM_RESULT_LIMIT
            )
        } catch (_: Throwable) {
            emptyList()
        }
        if (fallback.isEmpty()) return emptyList()

        Log.i(
            TAG,
            (if (broadSearch) "LASTFM BROAD" else "LASTFM") +
                " ARTIST FALLBACK seed=$seedNumber | results=${fallback.size} | " +
                "artist=${identity.artistName}"
        )
        return mapLastFmContributions(fallback, seed, fallbackConfidence)
    }

    private fun collectLastFmGenreContributions(
        seedNumber: Int,
        seed: RecommendationSeed,
        artist: String,
        identityConfidence: Double
    ): List<RawRecommendationContribution> {
        if (artist.isBlank()) return emptyList()
        val tags = try {
            lastFmClient.getArtistGenreTags(artist)
        } catch (_: Throwable) {
            emptyList()
        }
        // One well-supported style avoids a multi-request genre fan-out.
        val genre = ExternalGenrePolicy.select(tags).firstOrNull()
            ?: return emptyList()
        val tracks = try {
            lastFmClient.getGenreTopTracks(genre)
        } catch (_: Throwable) {
            emptyList()
        }
        if (tracks.isEmpty()) return emptyList()
        Log.i(TAG, "LASTFM GENRE FALLBACK | seed=$seedNumber | " +
            "artist=$artist | genre=$genre | results=${tracks.size}")
        return mapLastFmContributions(tracks, seed, identityConfidence)
    }

    private fun mapLastFmContributions(
        tracks: List<LastFmSimilarTrack>,
        seed: RecommendationSeed,
        identityConfidence: Double
    ): List<RawRecommendationContribution> =
        tracks.map { item ->
            RawRecommendationContribution(
                provider = RecommendationProvider.LASTFM,
                seed = seed,
                artist = item.artistName,
                title = item.trackName,
                mbid = item.mbid,
                providerSimilarity = item.match.coerceIn(0.0, 1.0),
                seedWeight = seedWeight(seed),
                identityConfidence = identityConfidence.coerceIn(0.0, 1.0)
            )
        }

    private fun seedWeight(
        seed: RecommendationSeed
    ): Double {

        val baseWeight =
            when (
                seed.type
            ) {

                SeedType.CURRENT ->
                    1.0

                SeedType.HISTORY ->
                    when (
                        seed.recency
                    ) {

                        1 -> 0.85
                        2 -> 0.72
                        3 -> 0.60
                        else -> 0.50
                    }

                SeedType.UPCOMING ->
                    when (
                        seed.recency
                    ) {

                        1 -> 0.75
                        else -> 0.65
                    }

                SeedType.ANCHOR ->
                    0.85

                SeedType.GENERATED ->
                    1.0
            }

        return (
            baseWeight *
                seed.weightMultiplier
            )
            .coerceIn(
                0.0,
                1.0
            )
    }

    private fun lastFmIdentityConfidence(
        metadata: NormalizedTrackMetadata,
        candidate: LastFmQueryCandidate
    ): Double {

        val exactTitle =
            metadataNormalizer
                .comparisonKey(
                    candidate.title
                ) ==
                metadataNormalizer
                    .comparisonKey(
                        metadata.searchTitle
                    )

        return if (
            exactTitle
        ) {

            1.0

        } else {

            0.75
        }
    }

    private fun buildLastFmQueryCandidates(
        metadata: NormalizedTrackMetadata
    ): List<LastFmQueryCandidate> {

        val remixKeys =
            metadata
                .remixArtists
                .map {
                    metadataNormalizer
                        .comparisonKey(
                            it
                        )
                }
                .toSet()

        val coreArtists =
            metadata
                .artists
                .filter { artist ->

                    metadataNormalizer
                        .comparisonKey(
                            artist
                        ) !in
                        remixKeys
                }
                .ifEmpty {
                    metadata.artists
                }

        val artistCandidates =
            linkedSetOf<String>()

        val primaryArtist =
            coreArtists
                .firstOrNull()
                ?.trim()
                .orEmpty()

        if (
            primaryArtist.isNotBlank()
        ) {

            artistCandidates +=
                primaryArtist
        }

        if (
            coreArtists.size > 1
        ) {

            artistCandidates +=
                coreArtists
                    .joinToString(
                        " & "
                    )
        }

        if (
            primaryArtist.isNotBlank() &&
            metadata.featuredArtists.isNotEmpty()
        ) {

            val featured =
                metadata
                    .featuredArtists
                    .joinToString(
                        " & "
                    )

            artistCandidates +=
                "$primaryArtist feat. $featured"

            if (
                coreArtists.size > 1
            ) {

                artistCandidates +=
                    coreArtists
                        .joinToString(
                            " & "
                        ) +
                        " feat. " +
                        featured
            }
        }

        val titleCandidates =
            linkedSetOf<String>()

        if (
            metadata.searchTitle.isNotBlank()
        ) {

            titleCandidates +=
                metadata.searchTitle
        }

        if (
            metadata.baseTitle.isNotBlank()
        ) {

            titleCandidates +=
                metadata.baseTitle
        }

        val result =
            mutableListOf<LastFmQueryCandidate>()

        artistCandidates
            .forEach { artist ->

                titleCandidates
                    .forEach { title ->

                        result +=
                            LastFmQueryCandidate(
                                artist = artist,
                                title = title
                            )
                    }
            }

        return result
            .distinctBy {

                metadataNormalizer
                    .comparisonKey(
                        it.artist
                    ) +
                    "|" +
                    metadataNormalizer
                        .comparisonKey(
                            it.title
                        )
            }
    }

    private fun buildLastFmIdentityKey(
        identity: LastFmTrackIdentity
    ): String {

        if (
            !identity.mbid.isNullOrBlank()
        ) {

            return "mbid:" +
                identity.mbid
                    .lowercase(
                        java.util.Locale.ROOT
                    )
        }

        return "text:" +
            metadataNormalizer
                .comparisonKey(
                    identity.artistName
                ) +
            "|" +
            metadataNormalizer
                .comparisonKey(
                    identity.trackName
                )
    }

    private fun publishProviderUpdate() {
        runCatching {
            ProviderDashboard.publish(gmmpAppContext,
                remoteSettingsPreferences?.getString(DetailedMatchHistory.TOKEN_KEY, null))
        }.onFailure { Log.w(TAG, "Provider update unavailable") }
    }

    private fun logQueueSession(
        session: QueueSessionSnapshot
    ) {

        Log.i(
            TAG,
            "QUEUE SESSION | " +
                "id=${session.sessionId} | " +
                "new=${session.isNewSession} | " +
                "reason=${session.reason} | " +
                "items=${session.sessionItems.size} | " +
                "past=${session.pastItems.size} | " +
                "upcoming=${session.upcomingItems.size} | " +
                "manualUpcoming=${session.manualUpcomingItems.size} | " +
                "individual=${session.individualAdditions.size} | " +
                "userAnchors=${session.userAnchorTracks.size} | " +
                "generatedContext=${session.recentGeneratedTracks.size}"
        )
    }

    private fun logProviderBlendMetrics(
        rawContributions: List<RawRecommendationContribution>,
        merged: List<RecommendationCandidate>,
        playlistMetrics: PlaylistAffinityMetrics
    ) {
        val counts = rawContributions
            .groupingBy { it.provider }
            .eachCount()
        val corroborated = merged.count { candidate ->
            candidate.contributions.map { it.provider }.distinct().size >= 2
        }
        Log.i(
            TAG,
            "SMART DJ PROVIDER METRICS | contributions=$counts | " +
                "merged=${merged.size} | multiProvider=$corroborated | " +
                "playlistUsable=${playlistMetrics.usablePlaylists} | " +
                "playlistMemberships=${playlistMetrics.memberships} | " +
                "playlistSeedHits=${playlistMetrics.seedsMatched} | " +
                "playlistSignals=${playlistMetrics.signals}"
        )
    }

    private fun logNormalizedMetadata(
        seedNumber: Int,
        metadata: NormalizedTrackMetadata
    ) {

        Log.i(
            TAG,
            "GS NORMALIZED $seedNumber | " +
                "confidence=${metadata.confidence} | " +
                "artists=${metadata.artists} | " +
                "featured=${metadata.featuredArtists} | " +
                "remixArtists=${metadata.remixArtists} | " +
                "baseTitle=${metadata.baseTitle} | " +
                "versionType=${metadata.versionType} | " +
                "versionLabel=${metadata.versionLabel} | " +
                "searchArtist=${metadata.searchArtist} | " +
                "searchTitle=${metadata.searchTitle}"
        )
    }

    private fun formatScore(
        score: Double
    ): String {

        return String.format(
            java.util.Locale.US,
            "%.3f",
            score
        )
    }

    private fun logSeeds(
        seeds: List<RecommendationSeed>
    ) {

        Log.i(
            TAG,
            "========== GONESMART SEEDS START =========="
        )

        seeds.forEachIndexed { index, seed ->

            Log.i(
                TAG,
                "SEED ${index + 1} | " +
                    "type=${seed.type} | " +
                    "recency=${seed.recency} | " +
                    "weight=${formatScore(seedWeight(seed))} | " +
                    "trackId=${seed.track.id} | " +
                    "artist=${seed.track.artist} | " +
                    "title=${seed.track.title}"
            )
        }

        Log.i(
            TAG,
            "========== GONESMART SEEDS END =========="
        )
    }

    private fun logAddedTracks(
        beforeContext: QueueContext,
        afterContext: QueueContext,
        origin: QueueEntryOrigin
    ) {

        logNewAutoDjQueueDuplicates(beforeContext, afterContext, origin)

        val previousEntryIds =
            beforeContext
                .items
                .map {
                    it.queueEntryId
                }
                .toSet()

        val addedTracks =
            afterContext
                .items
                .filter {
                    it.queueEntryId !in
                        previousEntryIds
                }

        Log.i(
            TAG,
            "GMMP added ${addedTracks.size} track(s)"
        )

        if (options.detailedMatchHistory && addedTracks.isNotEmpty()) {
            runCatching {
                val trace = MatchHistoryTrace("${android.os.Process.myPid()}-${System.nanoTime()}")
                trace.row("QUEUE_APPEND", System.currentTimeMillis(), BuildConfig.GIT_REVISION, origin, addedTracks.size)
                addedTracks.forEach { item ->
                    trace.row("QUEUED", item.track.id, item.queueEntryId, item.queuePosition,
                        item.track.artist, item.track.title)
                }
                DetailedMatchHistory.publish(gmmpAppContext, trace.finish(),
                        remoteSettingsPreferences?.getString(DetailedMatchHistory.TOKEN_KEY, null))
            }.onFailure { Log.w(TAG, "MATCH HISTORY | unable to publish queue observation") }
        }

        addedTracks.forEach { item ->

            Log.i(
                TAG,
                "GMMP ADDED | " +
                    "position=${item.queuePosition} | " +
                    "trackId=${item.track.id} | " +
                    "artist=${item.track.artist} | " +
                    "title=${item.track.title}"
            )
        }
    }

    private fun logNewAutoDjQueueDuplicates(
        beforeContext: QueueContext,
        afterContext: QueueContext,
        origin: QueueEntryOrigin
    ) {
        val duplicates = AutoDjQueueDuplicatePolicy.newDuplicateTrackIds(
            beforeContext, afterContext
        )
        if (duplicates.isEmpty()) return
        for (trackId in duplicates) {
            val matching = afterContext.items.filter { it.track.id == trackId }
            Log.w(
                TAG,
                "SMART DJ QUEUE DUPLICATE | origin=$origin | trackId=$trackId | " +
                    "entries=${matching.joinToString(",") { it.queueEntryId.toString() }} | " +
                    "positions=${matching.joinToString(",") { it.queuePosition.toString() }}"
            )
            runtimeReporter.reportEvent(
                GoneSmartRuntimeContract.CATEGORY_SMART_DJ,
                "Auto-DJ appended a repeated Track ID $trackId ($origin)."
            )
        }
    }

    private fun showSessionNoticeOnce(
        sessionId: Long,
        noticeKey: String,
        message: String
    ) {

        if (
            !options.showStatusMessages
        ) {

            return
        }

        val uniqueKey =
            "$sessionId:$noticeKey"

        if (
            shownSessionNotices.add(
                uniqueKey
            )
        ) {

            // The detailed explanation remains in GoneSmart Logs/Logcat;
            // an in-player Toast must use installed GMMP vocabulary.
            Log.i(TAG, "SMART DJ NOTICE | key=" + noticeKey +
                " | companionDetail=" + message)
            val routedThroughTrackMix =
                noticeKey == "no-matches-native-fallback" &&
                    trackMixController.showOwnedStatusNotice(noticeKey)
            if (!routedThroughTrackMix) {
                statusNotifier.showNative(noticeKey)
            }
        }
    }

    private fun findNoArgMethod(
        type: Class<*>,
        name: String
    ): Method {

        var current:
                Class<*>? =
            type

        while (
            current != null
        ) {

            try {

                return current
                    .getDeclaredMethod(
                        name
                    )

            } catch (
                _: NoSuchMethodException
            ) {

                current =
                    current.superclass
            }
        }

        throw NoSuchMethodException(
            "$name() in ${type.name}"
        )
    }

    private fun findField(
        type: Class<*>,
        name: String
    ): Field {

        var current:
                Class<*>? =
            type

        while (
            current != null
        ) {

            try {

                return current
                    .getDeclaredField(
                        name
                    )

            } catch (
                _: NoSuchFieldException
            ) {

                current =
                    current.superclass
            }
        }

        throw NoSuchFieldException(
            "${type.name}.$name"
        )
    }

    private data class SelectionWindowContext(
        val sessionId: Long,
        val excludedTrackIds: Set<Long>,
        val selectedTrackIds: MutableList<Long> = mutableListOf()
    )

    private data class LastFmQueryCandidate(
        val artist: String,
        val title: String
    )
}
