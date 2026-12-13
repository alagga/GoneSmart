# GMMP Wrapped · by GoneSmart

**Target release:** v0.5.1. The maintainer accepted the current feature and visual design on 2026-12-06. The final publication gate is the exact-head Build followed by the signed Release APK workflow. Historical implementation iterations are archived in [GMMP_WRAPPED_HISTORY.md](GMMP_WRAPPED_HISTORY.md); this page describes the current implementation.

## Getting started

1. Enable GoneSmart for GMMP and restart GMMP after installing/updating the module.
2. Open **QoL → GMMP Wrapped**. If no snapshot exists, open GMMP, allow the local snapshot to be collected, and reopen Wrapped.
3. Pick an available listening period and a design. The compact 170 dp preview shows the selected introduction artwork.
4. Tap the preview or **View your story**. Tap the full-window swipe instruction to begin. Swipe left for the next card or right for the previous card; completed cards hold indefinitely. The final completed card can be dismissed by swiping left; Android Back also exits.
5. After a card finishes revealing, **Share** opens Android's native chooser for its final 1080 × 1920 PNG. Available destinations depend on installed apps. No separate Save/Close/Next buttons, automatic page advance or video export.

The sixth bottom navigation tab, **QoL**, contains Wrapped. A NEW badge and navigation dot indicate newly available completed periods and are acknowledged when Wrapped is opened with data. There is no separate polling service for badges. ID3, genre and Date Added Reconstruction tools, and Local Library Affinity, are not part of v0.5.1.

## Designs and story

- Standard: Vibrant, Neon, Sunset, Midnight. Parody: Not Spotify, Not Deezer, Not Apple Music. Original artwork and no third-party logos; these are not streaming-service integrations.
- Standard has 12 cards, or 13 with Music Age; Parody has 13, or 14 with Music Age. Content includes total plays, estimated minutes, favorite tracks/artists/albums/genres, narrative bridge pages and the Top 5 summary.
- The selected design and parody tagline persist across opens. Each parody swatch selection draws one of three taglines: “No subscription needed”, “No streaming, still winning”, “Owned not rented”. Switching categories alone does not redraw it.
- Full-window gradient/decorations, proportional text safe area and one common renderer for animated viewing and static image exports. Progress, swipe onboarding, genre hint and Share are viewer-only chrome.
- Top Genre starts visible in each viewer session. On the completed Top 5 summary, tap the genre or top-right hide/show hint to toggle it, including in the shared summary PNG. The standalone genre card remains present.
- Accessibility actions provide non-touch navigation; edge taps do not navigate.

### Music Age

A playful local approximation inspired by Spotify's published Listening Age explanation, not a real age or a comparison with other listeners. No birth date, account or network request.

Valid release years are 1901 through the recap reference year. Use positively counted plays and choose the five-year window containing at least five distinct normalized artist/title/year songs with the highest summed plays. Break ties by proximity to the weighted mean year, then by the newer window. The result is reference year − window midpoint + 18. Calendar periods use their own year; All time uses the snapshot year. Coverage is the share of counted plays with valid release years, not the share of tracks.

If no eligible window exists, the setup shows the reason and the story omits Music Age. The result uses one fixed, unframed era-specific symbol to the right of the large left-aligned age: vinyl (before 1980), cassette (1980s), CD (1990s), MP3 player (2000–2014) or digital waveform (2015 onward), based on the window midpoint. Only opacity is animated; no timeline, album-cover morph or carousel. The symbols illustrate the era, not the equipment actually used.

### Parody-only offline comparison

The card counts hypothetical streamed minutes down to zero, then compares estimated data at 256 kbps (1.92 decimal MB/min). The imaginary happy-tree count is floor(MB/22), an arbitrary joke, not a scientific environmental conversion or proof of network traffic, actual emissions avoided or trees saved.

## Data collection and storage

All observations use GMMP's already-open read-only Room database via GmmpReadOnlySql: indexed non-placeholder tracks, play counters, paths, titles, artists, albums, genres, durations and optional track_year. No GMMP SQL writes, queue/player changes, scrobbling, continuous playback-history logger, extra Android permission or new foreground service.

The first successful sample per month becomes a monthly baseline. latest.json holds the latest successful snapshot. Capture runs off the main thread when the existing native reader is available. Startup and existing refill callbacks can retry; a process-local handler aims for the next month boundary while GMMP remains alive, without keeping the device awake. A missing-data or outdated-metadata Wrapped open can request collection. Normal same-month collection is skipped once the snapshot metadata revision is current. **All time is a snapshot, not a live play counter.** Repeated opens need not refresh the counters within the same month.

The collector reads release years directly and retries with NULL if that optional column is unavailable. Storage schema 3 and release-year capture version 2 permit one same-month metadata-only upgrade; unique matching path/title/artist may supply missing release years without replacing historical counters/timestamps or monthly baseline files.

Transfers use batches of 40 tracks and acknowledged BEGIN/APPEND/FINISH transactions. The provider verifies calling UID. A targeted ordered broadcast resolves a companion Binder handle when the provider is unavailable. The broadcast carries no statistics. Every Binder data transaction verifies the OS-supplied caller UID, including on Android 13 and older. Legacy data broadcasts are rejected. The separate debounced capture-request broadcast remains package-scoped and can trigger only the read-only collector. See [WRAPPED_TRANSFER_SECURITY.md](WRAPPED_TRANSFER_SECURITY.md). These endpoints are not GMMP mutation APIs. Transfer state is bounded to 100,000 rows, validated session/sequence and a ten-minute session lifetime. Snapshot files use AtomicFile; reads reject files over 50 MB. Extremely large libraries, transfer failures or unavailable readers can prevent a recap.

Snapshots are stored in the companion's private files/wrapped directory. No Wrapped snapshot data is sent to recommendation providers or a GoneSmart cloud service. Android OS backup/device transfer is separate: the existing app backup rules do not exclude Wrapped files, so they may be included in OS-managed backups. User-selected share destinations may receive exported images. Clear app data removes local snapshots and settings; do not do so merely to refresh a story. Storage grows with library size and captured months; no automatic monthly-history pruning is implemented.

## Period accuracy and limitations

**A note on yearly Wrapped:** A full annual recap is not available yet for new installations. GoneSmart needs locally saved snapshots of GMMP's play counters at the beginning of a year and the following year. Keep using GMMP normally; snapshots are collected automatically when GMMP is running. For a first installation in December 2026, the earliest 2027 recap becomes available after the January 2028 snapshot, provided both January snapshots were captured. In the meantime, All time is available after the first snapshot, and monthly recaps appear as their required snapshots become available. Past years cannot be reconstructed retroactively.

Late boundaries are marked incomplete. Keep the saved snapshot files; clearing GoneSmart's app data removes your recap history.

- **All time:** cumulative counters from the currently indexed GMMP library at the latest saved capture, not plays since GoneSmart installation and not necessarily every song ever played.
- **Month:** requires captures in that month and its immediate successor. **Year:** requires January captures for that year and the next year. Arbitrary snapshot intervals are not exposed in the period picker.
- First-week boundaries are approximate; later boundaries produce an **(incomplete)** label and selection warning showing actual observation dates. Missing periods are not selectable. No invented earlier plays or fabricated snapshot dates.
- Interval deltas count only uniquely matching nonblank paths with nondecreasing counters. Unmatched, reset or ambiguous tracks are excluded; removed tracks cannot be reconstructed. Library/database restore and path changes can affect comparability.
- Estimated minutes sum counted plays × accepted track duration, rounded down to whole minutes; these are not measured listening minutes and do not account for skips. Missing/invalid durations may lower estimates.
- Artists use the collected artist string, songs group by artist/title, albums use album name and genres split the captured comma-delimited values. Rankings are derived from counted plays rather than external popularity.
- Historical recaps cannot reconstruct missing baseline data; no global fan rankings, exact day-by-day replay or claims about streaming accounts.

## Support and validation

The companion Logs timeline records a successful snapshot as a [Wrapped] event without overwriting Smart DJ status. Detailed startup, collection, release-year coverage, transport and failure diagnostics use GoneSmartWrapped in Logcat. Use Logs → Debug Capture and review exported logs before sharing. The setup shows missing Music Age eligibility and any pending metadata refresh.

The accepted target remains GMMP 4.2.1; other GMMP versions and LSPatch remain unverified. No new GMMP-facing text, so no new host translations are required. The maintainer accepted the current visuals; host tests cover period policies, Music Age, illustration, story navigation, theme/page selection, viewport geometry and offline estimates. Full calendar-boundary behavior, all device/font-scale combinations, sender-assurance improvements and all share targets are not independently device-certified. See [WRAPPED_STORY_DEVICE_QA.md](WRAPPED_STORY_DEVICE_QA.md), [RELEASE_051_AUDIT.md](RELEASE_051_AUDIT.md) and [LOGGING.md](LOGGING.md).
