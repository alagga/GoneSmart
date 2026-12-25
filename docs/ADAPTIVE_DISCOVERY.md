# Smart Auto-DJ integration test

Smart keeps the established weights as a starting point. Local Metadata (0.65) and Local Listening (0.85) start enabled. Under Online sources each provider requires an independent opt-in, shared by Smart and Custom. Previous default-on ListenBrainz and Last.fm preferences are ignored. An explicit ReccoBeats opt-in is retained. The ID3 online audit has its own confirmation. Custom uses fixed sliders. Disable Local Listening in either mode to stop learning. No audio leaves the device.

* Local Metadata uses individual artist and composer links and remix credits from the title. A close year and a shared local genre can strengthen a relationship. Genre alone cannot recommend a track. A missing SQL projection falls back to track fields. No file writes or re-tagging.
* Local Listening samples up to twelve adjacent past/current transitions at pool fills. Both must be user queue entries. The destination must also have appeared as a single upcoming insertion with the same current entry and all previous IDs still present. A queue rebuild, bulk addition, passive playlist order or unknown source is insufficient. Individual insertions by external controllers can look like manual additions. Aggregate GMMP play and skip counts and ratings modulate the learned score. They do not prove completion of a particular play. Version 1 relationships and their statistics are no longer consulted. A queue entry counts once per session within the bounded observation window. This is not a continuous play or skip log. Up to 4,096 pairs of IDs and path fingerprints are kept in private GMMP preferences. Changing a file path or library identity can break the association.
* ReccoBeats receives title and artist via its search API and an exact result ID for recommendations. Core metadata originates from Spotify. See https://reccobeats.com/docs/documentation/terms-of-service . Only the first two direct seeds are eligible. No broad version substitution.
* ListenBrainz Radio is a last artist rescue when similar artists yield no local tracks. The first seed can trigger this rescue after empty recording results even when local sources fill the pool. It receives the verified or recovered artist MBID. Variety chooses easy, medium or hard. The returned artist names are expanded against local music. Radio does not count as a second independent vote. New GET responses share a 64-entry, 30-minute memory cache.
* Provider statistics are totals per completed fill, including prewarm. Each source receives credit for each supported candidate, so totals overlap. Exclusive counts use a single supporting provider. Accepted means passed the quality gate, not played. The dashboard shares only aggregate counts, mean request times, status and fill time with the companion through the existing authenticated transport. Detailed match history stays optional. The expandable cards show totals for local and online sources. A paused switch remains checked and displays its temporary status until another fill succeeds or consent is revoked.
* Smart uses up to 20 fills per source. After five observations it gradually adjusts the multiplier using local hit, acceptance and exclusive contribution. No local matches in five fills or at most 20% of fills with accepted results triggers a warning. Failed requests back off independently. Last.fm error 33 pauses that source for a day. Retry on next fill releases cooldowns except HTTP 429. No automatic probe is sent from the settings screen.

## Replay and device acceptance

Run the following locally with a private backup. The temporary file contains track metadata and must stay outside the repository.

```sh
fixture=$(mktemp)
trap 'rm -f "$fixture"' EXIT
python3 scripts/replay_discovery.py "$backup" > "$fixture"
GS_DISCOVERY_FIXTURE="$fixture" ./gradlew :app:testDebugUnitTest --tests '*DiscoveryReplayTest' --rerun-tasks
```

This checks local candidate coverage for 500 reproducible seeds before queue exclusions and ranking. It cannot establish musical precision. On device, compare cold and warm pool timings and review the dashboard after five fills. Check offline playback, switching Smart/Custom, failed source recovery, repeated queue entries, generated tracks, track mix fallback and persistence across GMMP restarts. Confirm statistics with detailed history off. Android UI and playback acceptance pending.

## Integration follow-up

Both modes expose all source switches and Variety. Only Custom exposes manual weights. Balanced and High prefer at most three and two appearances per primary artist in a rolling ten within the ranked batch, respectively. Prefer gaps between repeated albums and artists where scores are close. Sparse pools keep all otherwise eligible tracks. Off preserves score order. Regular playlist evidence receives a small bounded adjustment from artist and genre concentration when coverage is sufficient.

All online rounds share one 5 second wait budget per fill. Completed parallel results remain usable. This does not bound library reads, local matching or time spent suspended by Android. Timeout requests are cancelled best effort. A worker may still be completing a socket operation.

Smart reduces the gap between a local hit and an accepted result, retains exclusive credit and gives verified additions a small decaying bonus (at most 0.04). Queued means a verified queue insertion with recent source attribution, never a play or a like. Counts overlap across sources. The dashboard defaults to this Git revision, with totals since last counter reset available separately. Status, saved listening links and next weight are current state in either period. Reset adaptive weights clears rolling ranking evidence. Reset statistics clears both counter periods and low-yield history. Neither action releases cooldowns, edits Custom weights or deletes listening links. Both apply at the next pool calculation.

For a listening check use an existing playing user queue, add one song as next, allow a queue observation while the previous song is still current, then advance. Look for individual=1 and LOCAL LISTENING result=learned in a subsequent observation. A fresh Track Mix or bulk playlist is not a single insertion. Stopping history recording preserves previous segments. Share, clear and re-enable for a fresh recording.

See [Local Audio Similarity](LOCAL_AUDIO_CONCEPT.md) for the separate experiment proposal.

### Playlist diagnostics and audio

With Record match history enabled, a fill with Local Playlists adds a separate PLAYLIST_COLUMNS and PLAYLIST_WEIGHT report for usable playlists. Names are included in this private export. Each row gives the count of mapped tracks, size weight, cohesion multiplier, score for one playlist alone, number of seeds in it and size mode. Combined evidence saturates across multiple shared playlists. The report has its own trace byte limit. A broad ListenBrainz search retains completed recording matches on timeout.

See [Local Audio Similarity](LOCAL_AUDIO_CONCEPT.md) for indexing, consent and lookup details.

### Curated playlist size and manual controls

Balanced keeps a size factor of 1 through 100 matched tracks, then uses (100 / size) raised to 0.15 with a 0.65 floor. Strong retains the original steeper curve. Off ignores size. The separate cohesion adjustment still applies. These are evidence factors before saturation, corroboration and provider weighting. In Custom, enabled sources show a compact slider under the switch. Switching off a source hides its slider and preserves the saved value.
