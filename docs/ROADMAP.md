# GoneSmart roadmap

Plans are subject to feasibility and GMMP compatibility.

## 0.5.0 stable release

Includes the accepted Bluetooth Audio Profiles and recommendation-provider work from v0.5.0-rc.1, the asynchronous Smart Auto-DJ / Track Auto-DJ improvements, native Playlist and Smart-Playlist folder refinements, reliability fixes and opt-in diagnostic capture. Tested target: GMMP 4.2.1. See [v0.5.0 release notes](https://github.com/alagga/GoneSmart/releases/tag/v0.5.0) and [release audit](RELEASE_050_STABLE_AUDIT.md).

## 0.5.1: GMMP Wrapped

The QoL tab offers a local listening recap with available monthly/yearly periods and All-time, incomplete-period warnings, seven designs, Music Age and shareable still images. Maintainer accepted the device appearance on 2026-12-06. See [feature design and limitations](GMMP_WRAPPED.md). Released as [v0.5.1](https://github.com/alagga/GoneSmart/releases/tag/v0.5.1).

## In development (excluded from v0.5.1)

- Library metadata tools: read-only ID3/genre checks and Date Added Reconstruction previews in combined testing. Native writes and durable undo remain pending; see [handoff](LIBRARY_MAINTENANCE_HANDOFF.md).
- Local Library Affinity: related albums and local music folders as an additional recommendation signal, implemented in combined testing; see [development notes](LOCAL_LIBRARY_AFFINITY.md).

## Further ideas
- Evaluate SoundCloud as an additional recommendation provider if safe distributed-client authentication is feasible.
- Explore Smart Playlist Affinity: optionally include Smart Playlists as a weaker local recommendation signal.
- Continue replacing accepted-version aliases with semantic bindings where native behavior can be proved.
- Revalidate EQ layouts on future GMMP versions and consider authenticated audio-observation IPC.
