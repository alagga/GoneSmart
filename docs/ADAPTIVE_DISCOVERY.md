# Smart Auto-DJ integration test

Smart keeps the established weights as a starting point. Local Metadata (0.65) and Local Listening (0.85) are enabled. ReccoBeats (0.75) requires opting in under Recommendation sources, including in Smart mode. Custom uses fixed sliders. Disable Local Listening in Custom to stop learning. No audio leaves the device.

* Local Metadata uses the individual artist links and a remix credit from the title. A close year and a shared local genre can strengthen a relationship. Genre alone cannot recommend a track. A missing SQL projection falls back to track fields. No file writes or re-tagging.
* Local Listening samples up to twelve adjacent past/current transitions at pool fills. Both must be user queue entries. A queue entry counts once per session within the bounded observation window. User queue can include playlists. This is not a continuous play or skip log. Up to 4,096 pairs of IDs and path fingerprints are kept in private GMMP preferences. Changing a file path or library identity can break the association.
* ReccoBeats receives title and artist via its search API and an exact result ID for recommendations. Core metadata originates from Spotify. See https://reccobeats.com/docs/documentation/terms-of-service . Only the first two direct seeds are eligible. No broad version substitution.
* ListenBrainz Radio is a last artist rescue when similar artists yield no local tracks. It receives the verified or recovered artist MBID. Variety chooses easy, medium or hard. The returned artist names are expanded against local music. Radio does not count as a second independent vote. New GET responses share a 64-entry, 30-minute memory cache.
* Provider statistics are totals per completed fill, including prewarm. Each source receives credit for each supported candidate, so totals overlap. Exclusive counts use a single supporting provider. Accepted means passed the quality gate, not played. The dashboard shares only aggregate counts, mean request times, status and fill time with the companion through the existing authenticated transport. Detailed match history stays optional.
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
