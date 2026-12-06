# GoneSmart v0.5.1

A focused follow-up to [v0.5.0](https://github.com/alagga/GoneSmart/releases/tag/v0.5.0), which introduced major Smart Auto-DJ, playlist, Audio Profiles and stability improvements.

## What's new

- **GMMP Wrapped:** Your local listening recap with total plays, estimated listening time, favorite tracks, artists, albums and genres, plus Music Age when sufficient release-year data is available.
- **All-time, monthly and yearly recaps:** Available periods are based on local GMMP counters and snapshots; incomplete periods are clearly marked. Historical plays cannot be reconstructed before a suitable baseline exists.
- **Seven story designs:** Four Standard and three playful Parody styles, swipe-controlled animated stories and individual shareable image cards.
- **New QoL tab:** Find Wrapped in the new Quality of Life section; indicators highlight new completed recaps when available.
- **Companion design polish:** More consistent buttons, selectors, spacing and navigation.

Wrapped uses local listening data; no streaming account or continuous scrobbling is required.

## Compatibility

- Tested with **GMMP 4.2.1** on the maintainer's rooted setup; Android 8.0+, libxposed API 102 (Vector 2.2+ recommended).
- LSPatch remains experimental and maintainer-untested.

## What's next

- **Local Library Affinity** (including local music folders and related albums).
- **Library metadata tools** (ID3 and genre checks, and Date Added Reconstruction).

These are still in development and are not included in v0.5.1.

## Installation

Install the signed GoneSmart-v0.5.1.apk from GitHub Releases, then force-stop and reopen GMMP. Existing settings are retained when updating with the same signing key.
