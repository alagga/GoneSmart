# GoneSmart roadmap

Plans are subject to feasibility and GMMP compatibility.

## 0.5.0 stable release

Includes the accepted Bluetooth Audio Profiles and recommendation-provider work from v0.5.0-rc.1, the asynchronous Smart Auto-DJ / Track Auto-DJ improvements, native Playlist and Smart-Playlist folder refinements, reliability fixes and opt-in diagnostic capture. Tested target: GMMP 4.2.1. See [v0.5.0 release notes](https://github.com/alagga/GoneSmart/releases/tag/v0.5.0) and [release audit](RELEASE_050_STABLE_AUDIT.md).

## 0.5.1: GMMP Wrapped

The QoL tab offers a local listening recap with available monthly/yearly periods and All-time, incomplete-period warnings, seven designs, Music Age and shareable still images. Maintainer accepted the device appearance on 2026-12-06. See [feature design and limitations](GMMP_WRAPPED.md). Released as [v0.5.1](https://github.com/alagga/GoneSmart/releases/tag/v0.5.1).

## 0.6.0

- Find similar songs locally by sound, tags, albums, folders and listening habits. Compare recommendation sources and optionally enable ReccoBeats.
- Edit MP3 metadata and genres in separate checkers, review new imports and restore earlier values. Preview Date Added without changing it. See the [FAQ](FAQ.md#id3-tag-checker-and-genre-checker).

## Further ideas
- Evaluate SoundCloud as an additional recommendation provider if safe distributed-client authentication is feasible.
- Explore Smart Playlist Affinity: optionally include Smart Playlists as a weaker local recommendation signal.
- Continue replacing accepted-version aliases with semantic bindings where native behavior can be proved.
- Revalidate EQ layouts on future GMMP versions and consider authenticated audio-observation IPC.
