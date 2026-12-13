# GoneSmart roadmap

Plans are subject to feasibility and GMMP compatibility.

## 0.5.0 stable release preparation

Includes the accepted Bluetooth Audio Profiles and recommendation-provider work from v0.5.0-rc.1, the asynchronous Smart Auto-DJ / Track Auto-DJ improvements, native Playlist and Smart-Playlist folder refinements, reliability fixes and opt-in diagnostic capture. Tested target: GMMP 4.2.1. See [release notes](../RELEASE_NOTES.md) and [release audit](RELEASE_050_STABLE_AUDIT.md).

## Next: GMMP Wrapped (working title)

Explore a Spotify Wrapped-inspired annual listening recap with personal listening statistics and a visual year-in-review. First establish whether GMMP exposes sufficiently complete historical data; do not promise a retroactive full-year recap or fan rankings. Avoid unnecessary continuous logging; any additional data collection would require an explicit design and user control. This is an outlook, not a shipped feature.

## Further ideas

- Evaluate SoundCloud as an additional recommendation provider if safe distributed-client authentication is feasible.
- Validate the implemented [Local Library Affinity](LOCAL_LIBRARY_AFFINITY.md) on the feature branch.
- Planned: [Adaptive Smart Mode provider weights](ADAPTIVE_SMART_MODE.md), following multi-day recommendation-history evaluation.
- Smart Playlist Affinity is deferred: do not add it without independent evidence of value beyond normal playlists and Local Library.
- Continue replacing accepted-version aliases with semantic bindings where native behavior can be proved.
- Revalidate EQ layouts on future GMMP versions and consider authenticated audio-observation IPC.

## Priority follow-up: Auto-DJ provider resilience (2026-12-13)

See [provider recovery handoff](AUTO_DJ_PROVIDER_RECOVERY.md): diagnose ListenBrainz recording/artist paths, evaluate bounded independent online discovery even with ample local matches, alternative documented algorithms and provider-specific diagnostics; retain Local Library/Playlist and native fallback. Last.fm-dependent ID3 online work deferred pending access. No runtime implementation approved in this documentation step.
