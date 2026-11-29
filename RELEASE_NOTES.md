# GoneSmart v0.5.0

A major stability, performance and usability update for GoneMAD Music Player, including all improvements from v0.5.0-rc.1.

## Highlights

- **Faster Smart Auto-DJ and Track Auto-DJ:** Start the selected song promptly while recommendations are prepared in the background. Smarter queue refills, fewer unnecessary waits and fixes for playback stalls, duplicate tracks and end-of-queue transitions.
- **Better recommendations:** Combine Local Playlist Affinity, ListenBrainz and Last.fm with Smart/Custom provider modes, improved remix and genre matching, and more efficient caching.
- **More native GMMP UI:** Smoother Playlist and Smart-Playlist folder navigation, matching theme colors and native loading/scrolling behavior. More reliable creation, moving, selection and adding tracks to multiple playlists with one confirmation.
- **Bluetooth Audio Profiles:** Automatically apply per-output EQ and Effects settings, restore Standard, and distinguish compatible same-name devices.
- **Easier troubleshooting:** Export recent logs or explicitly start a bounded diagnostic recording directly from the GoneSmart app.
- **Many bug fixes and compatibility improvements** across playback, playlist management and GMMP integration.

## Compatibility

- Tested with **GMMP 4.2.1** on the maintainer's rooted setup; Android 8.0+, libxposed API 102 (Vector 2.2+ recommended).
- LSPatch 1.2 remains experimental and untested by the maintainer. Future GMMP versions may require compatibility updates.

## What's next

- **GMMP Wrapped (working title):** a Spotify Wrapped-inspired annual listening recap.
- **Local Folder Affinity:** use the local music folder structure as an additional Smart Auto-DJ recommendation signal.
- **Smart Playlist Affinity:** optionally include Smart Playlists in Smart Auto-DJ recommendations.

These are planned explorations, not included in this release.

## Installation

Install the signed GoneSmart-v0.5.0.apk from GitHub Releases, then force-stop and reopen GMMP. Existing settings are retained when updating with the same signing key. If a problem occurs only with GoneSmart enabled, report it to GoneSmart with the exported logs.
