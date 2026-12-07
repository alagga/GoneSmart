# Architecture

GoneSmart is an Android companion app plus a libxposed module that extends GoneMAD Music Player (GMMP). The current release line combines Smart Auto-DJ, Bluetooth Audio Profiles and GMMP-focused playlist/playback extensions in one module and companion app.

## High-level flow

```text
GMMP queue / current session
        |
        v
libxposed hook in GMMP process
        |
        v
Queue/session tracking + representative seeds
        |
        +-------------------+--------------------+
        |                   |                    |
        v                   v                    v
Local Playlist         ListenBrainz           Last.fm
  Affinity            direct recording      direct track
        |                   |                    |
        +-------------------+--------------------+
                            |
                            v
              aggregation / dedup / weights
                            |
                            v
                  local GMMP-library match
                            |
             +--------------+--------------+
             | direct local coverage low?  |
             +--------------+--------------+
                            | yes
                            v
                 bounded artist rescue
                            |
                            v
              preferences + duplicate rules
                            |
                            v
             controlled near-tie variety
                            |
                            v
                session recommendation pool
                            |
                            v
                  native GMMP Auto-DJ refill
```

GMMP remains responsible for playback, queue lifecycle and deciding when Auto-DJ needs more tracks. GoneSmart owns recommendation selection only; it does not introduce a parallel queue writer.

## Main components

### Module / hook layer

`GoneSmartModule.kt` is loaded into the GMMP target process through libxposed and owns the core Auto-DJ / playlist / playback hooks. `GoneSmartAudioProfileApplyModule` and `GoneSmartAudioModule` provide the accepted audio-profile observation/apply path without folding unrelated audio hooks into the main controller.

Because GMMP internals are obfuscated, compatibility is version-sensitive. The current accepted/tested target is GMMP 4.2.1.

### Queue and session context

`GmmpQueueReader`, `QueueSessionTracker` and `SeedSelector` build a session-aware view of what the user is listening to.

Provider traffic is intentionally bounded: up to five representative seed tracks are sent through the external recommendation pipeline rather than blindly querying every queue item.

### Provider layer

- `LocalPlaylistAffinityProvider` turns read-only normal-playlist co-occurrence into a personal local signal with cached membership and configurable large-playlist down-weighting.
- `ListenBrainzClient` prefers recording-level similarity and supports a lower-confidence artist rescue when direct local coverage is insufficient.
- `LastFmClient` prefers similar-track evidence and provides a bounded related-artist/top-track rescue.
- `RecommendationAggregator` deduplicates provider+seed evidence, applies provider weights and adds only a bounded bonus when independent providers corroborate the same logical track.
- `ControlledVarietyPolicy` shuffles only within near-equal final score neighborhoods; it never adds global random score noise.

Direct Local Playlist + recording/track evidence is matched to the local library first. Artist-level network expansion is a conditional rescue stage, not an unconditional second provider pass.

#### Recommendation read compatibility

The provider feature deliberately separates tested-version fast paths from compatibility requirements:

- `NativeAutoDjAccessorResolver` uses structural ownership/type evidence to find the live Auto-DJ instance.
- `GmmpReadOnlySql` structurally resolves the live Room database and a compatible Cursor query boundary, then caches that binding.
- `GmmpPlaylistCatalogReader` identifies the native playlist path/URI column from values instead of an obfuscated field name.
- The historical TrackDao R8 field/method can still be used as a fast path, but `GmmpLibraryReader` falls directly to the structural read-only Cursor path if that mapping is unavailable.

All of these recommendation-side database operations are read-only. Queue insertion remains the verified native GMMP Auto-DJ refill path.

### Metadata normalization and local matching

`TrackInputResolver` and `TrackMetadataNormalizer` clean up artist/title input before provider lookup and local matching.

This layer is currently especially tuned for electronic-music naming conventions such as:

- Original Mix
- Radio Edit
- Extended Mix
- Club Mix
- Remix / Rework / Edit
- featured artists
- multi-artist credits
- filename fallbacks when tags are incomplete

`LocalLibraryMatcher`, `LocalArtistFallbackMatcher`, `TrackFamilyKeyBuilder` and `LocalPreferenceRanker` then map recommendations to real local GMMP tracks and apply duplicate/version/rating/era/date-added preferences.

The final selected track must exist locally in GMMP.

## Recommendation pool

`SessionRecommendationPool` keeps multiple already-ranked local track IDs ready for upcoming Auto-DJ requests. This avoids a full network/provider round for every single song.

A queue/session change or recommendation-affecting settings change invalidates the old pool. A new queue never inherits an unrelated old session pool.


## Bluetooth Audio Profiles

Audio Profiles are deliberately separate from Smart Auto-DJ selection. The companion repository stores a **Standard** no-Bluetooth baseline plus optional Bluetooth-output overrides; GMMP remains the source of truth for Standard. `AudioRouteObserver` detects output changes, `GoneSmartAudioProfileRepository` reconstructs the effective profile and the audio modules apply only semantically proved GMMP Equalizer/Effects boundaries.

The Equalizer persists a canonical PRE + ten-point curve. `GmmpEqualizerDspLayoutResolver` observes GMMP's active 2–10-band layout and the projection policy maps canonical storage to/from that layout using the accepted center-frequency table. Native GMMP presets are imported read-only when their complete shape is proved. Unknown/ambiguous state-changing audio boundaries fail closed; there is no polling loop.

Audio Profile settings live in the English-only companion UI and add no new GMMP-facing wording. Detailed behavior is documented in [AUDIO_PROFILES.md](AUDIO_PROFILES.md).

## Companion app

The maintainer's detailed, persistent rules for GoneSmart's dark/lilac
companion UI, grouped options, exact design tokens, two-star sparkle
branding of GoneSmart-added GMMP actions and in-app/GitHub documentation
live in [DESIGN_SYSTEM.md](DESIGN_SYSTEM.md); overarching coding and
new-chat handoff rules live in [AGENTS.md](../AGENTS.md).
The companion's fixed brand palette is distinct from GMMP's live
Aesthetic/album-art-driven injected-UI palette.


The companion app provides:

- module / target status
- Smart Auto-DJ settings
- Bluetooth Audio Profiles configuration
- live settings updates
- high-level GoneSmart runtime logs
- FAQ/help
- independently enabled UI-tab extensions, including Playlist Link under Smart-Playlists
- GitHub Releases update status and Obtainium deep link
- GMMP restart shortcut
- QoL → GMMP Wrapped: local listening recaps, period/design selection and shareable stories

Settings are shared with the module through libxposed remote preferences so normal preference changes do not require restarting GMMP. Playlist Link follows the same live-settings model: its hooks stay safely registered, while the controller either performs Bridge UI/evaluation work or falls through to GMMP's persisted native compatibility rule according to the current switch.

## GMMP Wrapped (v0.5.1)

The independent Wrapped path reuses the established read-only native Room bridge. GoneSmartModule schedules opportunistic monthly capture through WrappedSnapshotCollector; no playback mutation or continuous scrobbling. WrappedTransfer delivers acknowledged batches through the UID-checked provider or authenticated Binder fallback to WrappedSnapshotEndpoint. WrappedSnapshotStore keeps private atomic monthly baselines and latest snapshot; WrappedSnapshotPolicy and WrappedMusicAge compute local recaps. WrappedNoticeStore owns unread indicators. WrappedActivity and WrappedStoryRenderer provide the setup, animated viewer and final PNG sharing. Existing Android backup rules can include snapshots; the broadcast-only rendezvous carries no statistics and the Binder checks caller UID on every data transaction. See [GMMP_WRAPPED.md](GMMP_WRAPPED.md) for current accuracy, transport and privacy limitations.

## Player indicator

`PlayerAutoDjBadgeController` overlays a small sparkle on GMMP's Auto-DJ playback-mode icon:

- green: Smart Auto-DJ is ready
- red: smart selection cannot currently supply a track / native fallback is active
- none: GMMP Auto-DJ is inactive or GoneSmart is disabled

## Optional GMMP UI integrations

All UI extensions are independently configurable from Smart DJ. They follow the same native-first rule: reuse GMMP's real data models, writers, dialogs, resources and theme signals wherever a verified native path exists; add only the behavior GMMP does not provide.

### Playlist multi-selection

`PlaylistMultiSelectController` extends GMMP's native Add to Playlist picker on the accepted 4.2.1 runtime. Selection is keyed to the native playlist path rather than a RecyclerView holder, and every selected destination is dispatched through GMMP's original `io3.r(Context, ie0)` operation. Normal one-destination taps and native playlist creation remain original GMMP behavior.

### Playlist folders

`PlaylistFolderPreviewController` builds a physical-folder view over GMMP's native playlist dataset while preserving the original playlist writer, context actions and adapter refresh path. `PlaylistFolderUiKit` and `PlaylistFolderMoveChrome` centralize shared native-looking folder rows, breadcrumb and Move chrome.

Playlist Move uses a recoverable `PlaylistMoveStager`, GMMP's original delete operation and native playlist rescan/index path. It does not directly edit GMMP's database or blindly rename the indexed original.

### Smart-Playlist folders

`SmartPlaylistFolderController` keeps GMMP's real `ls4/vs4/ws4` list visible. GoneSmart submits current-directory native `ws4` models through the original differ and adds only physical-folder chrome around the list.

Smart Move is extension-owned because no verified native physical `.spl` Move writer exists on the accepted runtime. The transaction is restricted to the configured Smart root, rolls back partial multi-moves and first scans native linked-Smart rules so an absolute-path dependency blocks a destructive move.

Both folder surfaces share `PlaylistFolderUiKit` and `PlaylistFolderMoveChrome`; visual behavior should not be reimplemented independently.

### Playlist Link

`PlaylistBridgeController` extends the original Smart-Playlist editor Link action. It obtains ordinary playlists from GMMP's native Playlist DAO, parses membership through GMMP's original playlist reader and intercepts only verified Bridge leaf compilation to return GMMP-native URI-IN predicates. Surrounding native Smart groups/order/limits remain owned by GMMP.

The V2 persisted representation temporarily substitutes boolean-neutral private native linked-`.spl` compatibility files during GMMP's original Smart-Playlist save. Disabled-module portability was originally device-verified on GMMP 4.2.0; the active Playlist Link flow and its dynamic bindings are re-accepted on 4.2.1.

### Flip and Track Auto-DJ

`QueueFlipController` reverses native queue/playlist playback order while preserving the selected native queue-entry identity and using GMMP's original queue/playback operations.

`TrackMixController` (user-facing **Track Auto-DJ**) starts the exact selected native song, establishes its verified queue/current seed state, starts a fresh recommendation session and lets GMMP's normal Auto-DJ/refill lifecycle build the configured Initial Size while the ordinary GoneSmart selection path supplies smart choices.

### Host UI / classloader boundary

GMMP and GoneSmart may load equivalent AndroidX classes through different classloaders. Host RecyclerView/AppCompat widgets therefore must not be assumed cast-compatible with module-side AndroidX types. Where required, GoneSmart observes verified original host callbacks reflectively and crosses the boundary using framework types such as `View` and `MotionEvent`.

## Update checking and distribution

`GitHubReleaseChecker` performs a lightweight asynchronous, read-only check against the latest published **stable** GitHub Release when the companion app starts. The Home tab compares the published version with `BuildConfig.VERSION_NAME` and shows newer/current/development/unavailable states. It never downloads or installs APKs. **Add to Obtainium** delegates subsequent signed APK updates to Obtainium's documented deep link.

## Tech stack

- Kotlin
- Android SDK / AndroidX
- Material Components
- libxposed API 102
- Gradle Kotlin DSL
- GitHub Actions
- Local GMMP Playlist Affinity (read-only)
- ListenBrainz / MusicBrainz recommendation infrastructure
- Last.fm API

## Design goals

GoneSmart aims to keep:

1. **GMMP in control** of playback and queue lifecycle.
2. **External traffic bounded** rather than querying every queue track indefinitely.
3. **Final selection local** so recommendations never become streaming dependencies.
4. **Fallbacks explicit** so native GMMP Auto-DJ can still take over.
5. **Session context stronger than self-generated drift**.
6. **Future features modular** so GoneSmart can grow beyond Smart Auto-DJ.


## Native GMMP reuse and localization audit (28 September 2026)

The accepted Playlist folders feature builds its hierarchy from GMMP's native complete playlist dataset, creates playlists through its original scoped writer and physical directories through GMMP's original new-folder dialog, and deletes folders through original bulk-delete/Files workflows with a verified already-empty-directory cleanup. The one/many playlist Move uses a recoverable private stage around GMMP's original native delete worker and native index scanner; the potentially reusable existing-playlist save primitive has **not** been independently shown safe for cross-folder relocation. The normal Playlists and Add picker retain original localized titles, row models, fonts, native palette and native click flows; GoneSmart's only host-specific missing-native text concepts are Move and the virtual Other Locations node, centralized in one file and resolved using the current GMMP context. GMMP-referential actions and confirmations use native localized wording; pure GoneSmart recommendation/cache notices remain English by design. See the [full feature-by-feature localization and native API audit](NATIVE_GMMP_AUDIT.md) for precisely confirmed reuse, justified extension logic and unverified candidates. The combined release closeout is recorded in [RELEASE_050_RC1_AUDIT.md](RELEASE_050_RC1_AUDIT.md).

## 0.5.0 stable integration

See [RELEASE_050_STABLE_AUDIT.md](RELEASE_050_STABLE_AUDIT.md) for the current combined source and release-gate review. The accepted async file-start Track Auto-DJ path plays the exact native seed, prepares recommendations off the UI thread, and uses verified native refill ownership and natural next-source correlation; no speculative decoder mutation. Both folder tabs share APK-verified QuickNav DiffUtil/geometry and native loading resources. Diagnostic recording is opt-in and separate from recommendation processing.
