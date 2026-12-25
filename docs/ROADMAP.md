# GoneSmart roadmap

Plans are subject to feasibility and GMMP compatibility.

## 0.5.0 stable release

Includes the accepted Bluetooth Audio Profiles and recommendation-provider work from v0.5.0-rc.1, the asynchronous Smart Auto-DJ / Track Auto-DJ improvements, native Playlist and Smart-Playlist folder refinements, reliability fixes and opt-in diagnostic capture. Tested target: GMMP 4.2.1. See [v0.5.0 release notes](https://github.com/alagga/GoneSmart/releases/tag/v0.5.0) and [release audit](RELEASE_050_STABLE_AUDIT.md).

## 0.5.1: GMMP Wrapped

The QoL tab offers a local listening recap with available monthly/yearly periods and All-time, incomplete-period warnings, seven designs, Music Age and shareable still images. Maintainer accepted the device appearance on 2026-12-06. See [feature design and limitations](GMMP_WRAPPED.md). The release is gated on exact-head CI and signed publication.

## Planned for v0.6

- Discover similar songs offline by sound, tags, albums, folders and listening habits.
- Compare sources and see which ones find matches in your library.

## In development (excluded from v0.5.1)

- Library metadata tools: ID3 and genre checks, and Date Added Reconstruction.

## Further ideas
- Evaluate SoundCloud as an additional recommendation provider if safe distributed-client authentication is feasible.
- Explore Smart Playlist Affinity: optionally include Smart Playlists as a weaker local recommendation signal.
- Continue replacing accepted-version aliases with semantic bindings where native behavior can be proved.
- Revalidate EQ layouts on future GMMP versions and consider authenticated audio-observation IPC.
