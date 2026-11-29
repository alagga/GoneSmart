# GoneSmart roadmap

Plans are subject to feasibility and GMMP compatibility.

## 0.5.0 stable release preparation

Includes the accepted Bluetooth Audio Profiles and recommendation-provider work from v0.5.0-rc.1, the asynchronous Smart Auto-DJ / Track Auto-DJ improvements, native Playlist and Smart-Playlist folder refinements, reliability fixes and opt-in diagnostic capture. Tested target: GMMP 4.2.1. See [release notes](../RELEASE_NOTES.md) and [release audit](RELEASE_050_STABLE_AUDIT.md).

## In development: GMMP Wrapped · by GoneSmart

A visual, shareable listening recap from local GMMP play counts. The experimental feature branch uses lightweight monthly snapshots rather than continuous scrobbling, provides an immediate All-time view, and enables monthly/yearly periods only when genuine boundary snapshots exist. Includes story-sized cards and Instagram Story sharing. No fan rankings, and no reconstruction of past years without older data. See [feature design and limitations](GMMP_WRAPPED.md). **Not yet shipped**; CI and device acceptance are required.

## Further ideas

- Evaluate SoundCloud as an additional recommendation provider if safe distributed-client authentication is feasible.
- Explore Local Folder Affinity: use the local music folder structure as an additional recommendation signal for Smart Auto-DJ.
- Explore Smart Playlist Affinity: optionally include Smart Playlists as a weaker local recommendation signal.
- Continue replacing accepted-version aliases with semantic bindings where native behavior can be proved.
- Revalidate EQ layouts on future GMMP versions and consider authenticated audio-observation IPC.
