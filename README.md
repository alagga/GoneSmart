<div align="center">
  <img src="assets/logo.png" alt="GoneSmart" width="120" />
  <h1>GoneSmart</h1>
  <p>Smart Auto-DJ, playlist tools and quality-of-life extensions for GoneMAD Music Player.</p>

  <p>
    <a href="https://github.com/alagga/GoneSmart/releases/latest"><img alt="GitHub Release" src="https://img.shields.io/github/v/release/alagga/GoneSmart?style=for-the-badge&logo=github&color=5f57b8&labelColor=151419"/></a>
    <a href="https://github.com/alagga/GoneSmart/actions/workflows/build.yml"><img alt="Build" src="https://img.shields.io/github/actions/workflow/status/alagga/GoneSmart/build.yml?branch=main&style=for-the-badge&logo=githubactions&label=build&color=5f57b8&labelColor=151419"/></a>
    <a href="https://github.com/alagga/GoneSmart/releases"><img alt="Downloads" src="https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2Falagga%2FGoneSmart%2Fmain%2Fassets%2Fbadges%2Fdownloads.json&style=for-the-badge&logo=github&labelColor=151419&label=Downloads"/></a>
    <a href="LICENSE"><img alt="License" src="https://img.shields.io/github/license/alagga/GoneSmart?style=for-the-badge&color=5f57b8&labelColor=151419"/></a>
    <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fadd%3Furl%3Dhttps%253A%252F%252Fgithub.com%252Falagga%252FGoneSmart"><img alt="Add to Obtainium" src="https://img.shields.io/badge/Add_to-Obtainium-5f57b8?style=for-the-badge&logo=android&logoColor=white&labelColor=151419"/></a>
  </p>

  <p>
    <a href="#what-is-gonesmart">What is it</a> •
    <a href="#features">Features</a> •
    <a href="#screenshots">Screenshots</a> •
    <a href="#how-it-works">How it works</a> •
    <a href="#feature-details">Feature details</a> •
    <a href="#compatibility">Compatibility</a> •
    <a href="#installation">Installation</a> •
    <a href="#faq">FAQ</a> •
    <a href="#roadmap">Roadmap</a>
  </p>
</div>

---

> [!IMPORTANT]
> **Last.fm API access temporarily unavailable (since December 1, 2026).** Last.fm now requires an active Pro subscription on the API key owner's account for recommendation and metadata read methods. GoneSmart's Last.fm requests are currently affected. We are seeking an access arrangement for this free community project; there is no confirmed restoration date. Smart Auto-DJ can still use ListenBrainz and Local Playlist Affinity (when suitable candidates exist), and native GMMP fallback remains available according to your settings. You can disable Last.fm under Smart DJ's Custom provider settings for now. GMMP Wrapped and other local extensions are unaffected. See the [official Last.fm announcement](https://support.last.fm/t/api-update-pro-will-not-be-required-to-use-scrobbling-methods/121188).

---

## What is GoneSmart?

GoneSmart is a **libxposed module and companion app for [GoneMAD Music Player](https://gonemadmusicplayer.blogspot.com/)**. It extends GMMP in three main areas:

- **Smart Auto-DJ** — session-aware music recommendations that are matched against the tracks you already keep in your local GMMP library.
- **Audio Profiles** — optional per-output GMMP Equalizer and Effects overrides for Bluetooth devices, with the normal no-Bluetooth GMMP state kept as Standard.
- **UI and workflow extensions** — optional playlist, Smart-Playlist and playback tools that add capabilities such as folders, multi-selection, Playlist Link, Queue Flip and Track Auto-DJ.

The goal is to keep **GMMP as the player** while adding focused features around it. GoneSmart does not replace GMMP's library or playback engine.

Smart Auto-DJ can combine **Local Playlist Affinity** from your normal GMMP playlists with [ListenBrainz](https://listenbrainz.org/) and [Last.fm](https://www.last.fm/) recommendation signals. Everything is matched locally against your GMMP library, so a recommendation is only playable when that track already exists on your device and in GMMP.

The matching system is especially tuned for electronic-music libraries, where Original / Radio Edit / Extended Mix / Club Mix / Remix variants, featured artists, aliases and inconsistent release naming are common. GoneSmart is not limited to electronic music, though, and feedback from other genres is welcome.

> [!NOTE]
> GoneSmart is an independent project. It is not affiliated with GoneMAD Software, Last.fm, MusicBrainz, MetaBrainz or ListenBrainz.

> [!IMPORTANT]
> If something looks like a GMMP bug, disable GoneSmart first and verify that the issue is still reproducible with normal GMMP before reporting it to the GMMP developer. Problems that only occur with GoneSmart enabled should be reported to GoneSmart instead.

---

## Features

This section is the short overview. Each major feature links directly to a more detailed explanation further down the page.

| Area | Highlights |
|---|---|
| **[Smart Auto-DJ](#smart-auto-dj)** | Session-aware recommendations, local-library matching, multiple providers, recommendation pool, rating and matching controls, GMMP fallback and player status indicator |
| **[Playlist tools](#playlist--smart-playlist-tools)** | Playlist folders, Smart-Playlist folders, multi-selection and Playlist Link |
| **[Playback tools](#playback-tools)** | Queue Flip / Play flipped and Track Auto-DJ from an individual song |
| **[Audio Profiles](#audio-profiles)** | Standard plus per-Bluetooth-output GMMP Equalizer/Effects overrides with automatic switching |
| **[GMMP Wrapped](#gmmp-wrapped)** | Local listening recap, seven story designs, Music Age and shareable cards |
| **[Companion app](#companion-app)** | Status, settings, logs, compatibility information, update checks and built-in help |

<details open>
<summary><b>✨ Smart Auto-DJ at a glance</b></summary>

<br/>

| Feature | What it does |
|---|---|
| Session-aware recommendations | Uses the current and recent user-selected tracks as musical context |
| Multiple sources | Combines Local Playlist Affinity, ListenBrainz and Last.fm recommendation signals |
| Local-library matching | Only selects tracks that actually exist in your GMMP library |
| Recommendation pool | Prepares future candidates asynchronously; coalesces overlapping refill requests to reduce waits and duplicate additions |
| Staged artist rescue | Expands to lower-confidence artist evidence only when direct local coverage is too small |
| Artist fallback | Can use another local track from a strongly related artist when the exact recording is unavailable |
| Drift control | Keeps user-selected session context stronger than GoneSmart's own previous picks |
| Rating controls | Supports minimum rating, Smart Rating, rating fallback and higher-rated-match preference |
| Matching preferences | Can consider era, recently added music, live/studio preference and version duplicates |
| GMMP integration | Keeps GMMP in charge of playback and Auto-DJ while GoneSmart supplies smarter track choices |
| Player indicator | Shows GoneSmart's Auto-DJ readiness directly on GMMP's playback-mode icon |
| Native fallback | Can hand selection back to regular GMMP Auto-DJ when GoneSmart cannot provide a suitable track |
| Offline recommendations | Local Playlist Affinity works offline, and a still-valid session pool can continue without new network requests |

</details>

<details>
<summary><b>🎛️ UI & quality-of-life at a glance</b></summary>

<br/>

| Feature | What it does |
|---|---|
| Playlist multi-selection | Add tracks to several playlists with one confirmation |
| Playlist folders | Browse, create and manage nested playlist folders |
| Smart-Playlist folders | Organize Smart Playlists in folders and move several entries together |
| Playlist Link | Use a normal playlist as a live source inside a Smart Playlist |
| Flip queue / Play flipped | Reverse the current queue or play a Playlist / Smart Playlist from end to start |
| Track Auto-DJ | Start a fresh Smart Auto-DJ session directly from an individual song |
| Audio Profiles | Remember Equalizer and Effects overrides per Bluetooth output and restore Standard automatically |
| GMMP-style UI | Added actions follow GMMP's active look, theme and available native wording where possible |
| Independent controls | UI extensions can be enabled separately from the normal Smart Auto-DJ settings |

</details>

---

## Screenshots

Click any preview to open the full-size image.

The GMMP Wrapped screenshots show v0.5.1; the other screenshots show the earlier v0.5.0-rc.1 UI. Some controls have since been refined.

<details>
<summary><b>GoneSmart companion app</b></summary>

<a href="assets/screenshots/v0.5.0-rc.1/gonesmart/module-status.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/module-status.jpg" alt="Module Status" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gonesmart/logs.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/logs.jpg" alt="Logs" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gonesmart/audio-profiles.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/audio-profiles.jpg" alt="Audio Profiles" height="220" /></a>

</details>

<details>
<summary><b>Smart DJ</b></summary>

<a href="assets/screenshots/v0.5.0-rc.1/gonesmart/smart-dj-overview.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/smart-dj-overview.jpg" alt="Smart Dj Overview" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gonesmart/smart-dj-providers.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/smart-dj-providers.jpg" alt="Smart Dj Providers" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gonesmart/smart-dj-provider-weights.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/smart-dj-provider-weights.jpg" alt="Smart Dj Provider Weights" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gonesmart/smart-dj-matching-ratings.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/smart-dj-matching-ratings.jpg" alt="Smart Dj Matching Ratings" height="220" /></a>

<a href="assets/screenshots/v0.5.0-rc.1/gonesmart/smart-dj-matching-preferences.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/smart-dj-matching-preferences.jpg" alt="Smart Dj Matching Preferences" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gonesmart/smart-dj-fallback.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/smart-dj-fallback.jpg" alt="Smart Dj Fallback" height="220" /></a>

</details>

<details>
<summary><b>UI settings</b></summary>

<a href="assets/screenshots/v0.5.0-rc.1/gonesmart/ui-audio-settings.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/ui-audio-settings.jpg" alt="Ui Audio Settings" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gonesmart/ui-playlists-settings.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/ui-playlists-settings.jpg" alt="Ui Playlists Settings" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gonesmart/ui-smart-playlists-settings.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/ui-smart-playlists-settings.jpg" alt="Ui Smart Playlists Settings" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gonesmart/ui-playback-queue-settings.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gonesmart/ui-playback-queue-settings.jpg" alt="Ui Playback Queue Settings" height="220" /></a>

</details>

<details>
<summary><b>GMMP integration</b></summary>

<a href="assets/screenshots/v0.5.0-rc.1/gmmp/navigation-drawer.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gmmp/navigation-drawer.jpg" alt="Navigation Drawer" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gmmp/now-playing-auto-dj.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gmmp/now-playing-auto-dj.jpg" alt="Now Playing Auto Dj" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gmmp/playlists-folders.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gmmp/playlists-folders.jpg" alt="Playlists Folders" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gmmp/smart-playlists-folders.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gmmp/smart-playlists-folders.jpg" alt="Smart Playlists Folders" height="220" /></a>

<a href="assets/screenshots/v0.5.0-rc.1/gmmp/smart-playlist-actions.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gmmp/smart-playlist-actions.jpg" alt="Smart Playlist Actions" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gmmp/track-auto-dj-action.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gmmp/track-auto-dj-action.jpg" alt="Track Auto Dj Action" height="220" /></a> <a href="assets/screenshots/v0.5.0-rc.1/gmmp/queue-flip-menu.jpg"><img src="assets/screenshots/v0.5.0-rc.1/previews/gmmp/queue-flip-menu.jpg" alt="Queue Flip Menu" height="220" /></a>

</details>

<details>
<summary><b>GMMP Wrapped</b></summary>

<a href="assets/screenshots/v0.5.1/gonesmart/wrapped-standard-picker.jpg"><img src="assets/screenshots/v0.5.1/previews/gonesmart/wrapped-standard-picker.jpg" alt="Standard design picker" height="220" /></a> <a href="assets/screenshots/v0.5.1/gonesmart/wrapped-parody-picker.jpg"><img src="assets/screenshots/v0.5.1/previews/gonesmart/wrapped-parody-picker.jpg" alt="Parody design picker" height="220" /></a> <a href="assets/screenshots/v0.5.1/gonesmart/wrapped-story-intro.jpg"><img src="assets/screenshots/v0.5.1/previews/gonesmart/wrapped-story-intro.jpg" alt="Wrapped story introduction" height="220" /></a> <a href="assets/screenshots/v0.5.1/gonesmart/wrapped-total-plays.jpg"><img src="assets/screenshots/v0.5.1/previews/gonesmart/wrapped-total-plays.jpg" alt="Total plays" height="220" /></a> <a href="assets/screenshots/v0.5.1/gonesmart/wrapped-music-age.jpg"><img src="assets/screenshots/v0.5.1/previews/gonesmart/wrapped-music-age.jpg" alt="Music Age" height="220" /></a>

</details>

[Browse all 25 screenshots in the full gallery](docs/SCREENSHOTS.md).

---

## How it works

### Smart Auto-DJ

1. **GMMP requests another Auto-DJ track.** GoneSmart takes over the recommendation step while GMMP remains responsible for playback and queue behavior.
2. **GoneSmart builds musical context.** The current and recent user-selected tracks form the strongest part of the session context.
3. **Local and online evidence are collected.** Normal GMMP playlist relationships are combined with direct ListenBrainz and Last.fm recommendations.
4. **Candidates are matched against your local library.** External providers suggest music; GoneSmart only plays files that already exist in GMMP.
5. **Artist rescue is conditional.** Lower-confidence artist expansion runs only when the direct local candidate reserve is too small.
6. **Your preferences and controlled variety are applied.** Ratings, era, recency, live/studio, duplicate rules and near-tie variety can influence the final order.
7. **Several recommendations are prepared ahead of time.** This reduces the need for a new network round every time GMMP needs another track.
8. **Fallback remains available.** If GoneSmart cannot provide a suitable local match, regular GMMP Auto-DJ can take over when enabled.

#### Recommendation providers

- **Local Playlists** — read-only co-occurrence in your normal GMMP playlists; this personal signal also works offline.
- **[ListenBrainz](https://listenbrainz.org/)** — recording similarity plus a lower-confidence similar-artist rescue when needed.
- **[Last.fm](https://www.last.fm/)** — similar-track data plus a bounded related-artist/top-track rescue when needed.

GoneSmart only sends the seed metadata needed for recommendation lookups. Your full GMMP library remains on-device and is matched locally.

### UI and playback extensions

GoneSmart's UI and playback features are optional extensions to existing GMMP workflows. They add controls and actions where they are useful — for example inside playlist views, Smart-Playlist views, track menus and the queue — while keeping GMMP's own library, playback and theme as the foundation.

These features are configured independently in the companion app's **UI** section. Most of them do not require Smart Auto-DJ to be enabled; **Track Auto-DJ** is the main exception because it intentionally starts a new Smart Auto-DJ session from the selected song.

---

## Feature details

### Smart Auto-DJ

Smart Auto-DJ is GoneSmart's recommendation system for local music libraries. It uses your current listening direction as context, asks recommendation providers for related music and then searches for the best usable matches already present in GMMP.

#### Matching and ranking controls

| Setting | Effect |
|---|---|
| Recommendation mode | Smart uses GoneSmart-owned defaults; Custom exposes provider switches/weights, playlist weighting and variety |
| Provider weights | Tune the ranking influence of Local Playlists, ListenBrainz and Last.fm in Custom mode |
| Large-playlist weighting | Reduces the influence of very large catch-all normal playlists |
| Recommendation variety | Rotates only among near-equal final matches; Off/Balanced/High in Custom mode |
| Minimum rating | Requires a configurable minimum rating |
| Smart Rating | Uses the current session's rating context as a dynamic threshold |
| Rating fallback | Can retry without the hard rating threshold when it would otherwise eliminate every result |
| Prefer higher-rated matches | Gives higher-rated local matches a small ranking advantage |
| Exclude 0.5-star tracks | Completely excludes half-star tracks |
| Match current music era | Gives a modest preference to music from a similar release period |
| Favor recently added tracks | Can prefer newer additions when the current session is also recent |
| Prefer studio over live | Can penalize live versions unless the session itself is live-oriented |
| Version duplicate prevention | Helps avoid back-to-back Original / Radio / Extended / Club variants of the same song family |
| Remix duplicate prevention | Optional stricter remix-vs-other-version duplicate blocking |

The current metadata/version heuristics are particularly tuned for electronic music. If another genre exposes bad matches or missing normalization rules, please open a [feature request](https://github.com/alagga/GoneSmart/issues/new/choose) with a few representative artist/title examples.

When GMMP is in Auto-DJ mode, GoneSmart adds a small sparkle to the playback-mode icon:

- 🟢 **Green sparkle** — GoneSmart is ready for the current session.
- 🔴 **Red sparkle** — GoneSmart cannot currently provide smart selection, or GMMP fallback is active.
- **No sparkle** — GoneSmart is disabled, or GMMP is not in Auto-DJ mode.

More technical provider and architecture information is available in [docs/PROVIDERS.md](docs/PROVIDERS.md) and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Playlist & Smart-Playlist tools

#### Playlist folders

Enable **UI → Playlists → Folders** to organize normal GMMP playlists in nested folders. GoneSmart adds folder navigation to the Playlists tab and the Add to Playlist picker, supports creating/deleting folders and lets you move one or several playlists to another folder.

Optional grouping controls can collect external or root playlists under **Other Locations**.

See [docs/PLAYLIST_FOLDERS.md](docs/PLAYLIST_FOLDERS.md) for the detailed behavior and current limitations.

#### Smart-Playlist folders

Enable **UI → Smart-Playlists → Folders** to organize Smart Playlists in physical folders as well. Multi-selection can be enabled separately so several Smart Playlists can be selected and moved together.

See [docs/SMART_PLAYLIST_FOLDERS.md](docs/SMART_PLAYLIST_FOLDERS.md).

#### Multi-selection

GoneSmart extends supported playlist workflows with multi-selection:

- In **Add to Playlist**, long-press a destination and select additional playlists before confirming once.
- In supported Playlist and Smart-Playlist management views, select several entries before moving them.

#### Playlist Link

**Playlist Link** extends Smart Playlists so a normal playlist can be used as a live source. When the normal playlist changes, its current membership can be reflected the next time the Smart Playlist is evaluated.

See [docs/SMART_PLAYLIST_LINKS.md](docs/SMART_PLAYLIST_LINKS.md).

### Playback tools

#### Flip queue / Play flipped

Enable **UI → Playback & Queue → Flip queue / Play flipped** to:

- reverse the current queue while keeping the currently playing/paused track and its progress;
- play a normal playlist from its last track to its first;
- play a Smart Playlist in its evaluated reverse order.

The setting is independent of Smart Auto-DJ and does not modify playlist files.

See [docs/QUEUE_FLIP_TESTING.md](docs/QUEUE_FLIP_TESTING.md) for detailed behavior and compatibility notes.

#### Track Auto-DJ

**Track Auto-DJ** appears in the context menu for individual songs. On the tested GMMP setup, the verified selected song starts promptly and the fresh Smart Auto-DJ queue is filled as recommendations become available. A cold search can still take time; playback and queue transitions remain GMMP-owned.

GMMP's configured Auto-DJ queue settings continue to determine how much music is kept around the current track, while GoneSmart supplies the smart local recommendations.

See [docs/TRACK_MIX_TESTING.md](docs/TRACK_MIX_TESTING.md) for detailed behavior and compatibility notes.

### Audio Profiles

**Audio Profiles** can apply different GMMP Equalizer and Effects settings when a remembered Bluetooth output is active. The normal no-Bluetooth GMMP configuration remains the **Standard** baseline and is restored automatically when the Bluetooth override no longer applies.

Bluetooth profiles can override the Equalizer, including GMMP presets, PRE and the currently active 2–10-band layout, plus individual Effects such as Balance, Force mono, Limiter, Bass boost, Tempo, Auto pitch correction, Virtualizer and Amplifier. Settings left on **GMMP default** continue to inherit Standard instead of creating a hidden duplicate setting.

See [docs/AUDIO_PROFILES.md](docs/AUDIO_PROFILES.md) for behavior, controls and known route limitations.

### GMMP Wrapped

Open **QoL → GMMP Wrapped** to explore your local listening history. See favorite songs, artists, albums and genres, total plays, estimated minutes and Music Age when release-year coverage supports it. Pick from four Standard and three Parody designs, swipe through the story and share individual cards as images. All-time uses cumulative GMMP counters; monthly and yearly recaps use available snapshots. Incomplete periods are marked, and plays before the first usable baseline cannot be reconstructed.

See [docs/GMMP_WRAPPED.md](docs/GMMP_WRAPPED.md) for the data model and limitations.

### Companion app

The GoneSmart companion app separates the main areas into **Home**, **Smart DJ**, **UI**, **QoL**, **Logs** and **Help**:

| Area | Purpose |
|---|---|
| Home | Module, GMMP, compatibility and update status plus a quick overview |
| Smart DJ | Recommendation, matching and fallback settings |
| UI | Playlist, Smart-Playlist and playback extensions |
| QoL | GMMP Wrapped and new-recap indicators |
| Logs | Compact high-level activity and failures, recent Logcat ZIP export and opt-in bounded diagnostic recording |
| Help | Built-in explanations for common features and settings |

Most normal setting changes apply live. A GMMP restart is mainly useful after module updates or while troubleshooting.

---

## Compatibility

| | |
|---|---|
| **Latest tested GMMP version** | `4.2.1` |
| **Android** | Android 8.0+ (`minSdk 26`) |
| **Module API** | libxposed API `102` |
| **Rooted framework** | [JingMatrix Vector](https://github.com/JingMatrix/Vector) `v2.2+` recommended |
| **No-root path** | [JingMatrix LSPatch](https://github.com/JingMatrix/LSPatch) `v1.2` — experimental / **not tested by the maintainer** |
| **Target package** | `gonemad.gmmp` |

GoneSmart depends on GMMP internals, so future GMMP updates can require compatibility work. Many hooks and lookups are intentionally dynamic to improve robustness across future versions, but versions other than the tested one should still be treated as unverified until checked.

> [!IMPORTANT]
> We recommend disabling automatic Play Store updates for GMMP and checking GoneSmart's tested GMMP version before updating GMMP manually. GoneSmart warns when it detects a GMMP version that has not already been acknowledged in the companion app.

Developer-facing compatibility details live in [docs/GMMP_COMPATIBILITY_PLAYBOOK.md](docs/GMMP_COMPATIBILITY_PLAYBOOK.md).

---

## Installation

Install the latest GoneSmart APK from [**Releases**](https://github.com/alagga/GoneSmart/releases/latest), or add the repository to [**Obtainium**](https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fadd%3Furl%3Dhttps%253A%252F%252Fgithub.com%252Falagga%252FGoneSmart) so Obtainium can track future GitHub releases.

### Rooted — Vector / modern LSPosed

> GoneSmart targets **libxposed API 102**. [Vector v2.2](https://github.com/JingMatrix/Vector/releases/tag/v2.2) introduced API 102 support and is the recommended rooted setup.

1. Install the GoneSmart APK.
2. Install/enable Vector using its official instructions for your root setup.
3. Open the Vector/LSPosed manager and enable **GoneSmart**.
4. Scope GoneSmart to **GoneMAD Music Player** (`gonemad.gmmp`).
5. Force-stop GMMP and open it again.
6. Open the GoneSmart companion app and confirm that the module/target status is active.
7. Enable GMMP's normal **Auto-DJ** mode if you want to use Smart Auto-DJ.

### No root — LSPatch (experimental / untested)

> [!WARNING]
> LSPatch is documented as a possible no-root setup, but it has **not been tested by the GoneSmart maintainer**. Patching changes the target APK signature and can affect app updates, licensing or integrity checks.

1. Install GoneSmart.
2. Install [JingMatrix LSPatch v1.2](https://github.com/JingMatrix/LSPatch/releases/tag/v1.2).
3. Patch GMMP using **Local Patch Mode** and **Inject loader dex**.
4. Install the patched GMMP APK.
5. In LSPatch → Manage → GMMP → Modules, enable GoneSmart.
6. Open GoneSmart, then force-stop/reopen GMMP if needed.

See [docs/INSTALLATION.md](docs/INSTALLATION.md) for troubleshooting and more detail.

---

## FAQ

**Does GoneSmart upload my music library?**
No. Provider requests use the seed metadata needed to find similar music. Matching against your GMMP library happens locally on the device.

**What happens if direct recommendations do not provide enough local tracks?**
GoneSmart conditionally expands to bounded artist-level provider evidence. A partial smart pool is valid; native fallback is used according to the configured zero-suitable-track policy.

**Does changing a setting require restarting GMMP?**
Normally no. Most settings apply live. Restarting GMMP is mainly useful after module updates or for troubleshooting.

**Does GoneSmart work offline?**
Yes. Local Playlist Affinity can generate recommendations offline, and a still-valid recommendation pool can continue to be consumed. Online providers are skipped until connectivity returns.

**Can I use the playlist/UI features without Smart Auto-DJ?**
Yes. Playlist folders, Smart-Playlist folders, multi-selection, Playlist Link, Queue Flip and Audio Profiles are independent features. Track Auto-DJ intentionally starts a Smart Auto-DJ session.

**What happens when I connect a Bluetooth device with an Audio Profile?**
GoneSmart reconstructs the active settings from Standard plus the enabled overrides for that output. Disconnecting or switching outputs restores Standard or the next matching profile automatically.

**Why is my Wrapped month or year missing?**
Yearly Wrapped is not available yet for new installations: it needs January snapshots in the selected year and the following year. Keep using GMMP normally to collect snapshots. Monthly recaps become available as their boundaries are captured. Incomplete periods are marked. All time reflects the latest saved GMMP counters, not a live count. Earlier years cannot be reconstructed. See [the FAQ](docs/FAQ.md#why-is-my-yearly-wrapped-not-available-yet).

**Does Wrapped upload my listening data?**
Wrapped does not send snapshots to an online service. Android-managed backup/device transfer and user-selected sharing are separate. See [Wrapped data and limitations](docs/GMMP_WRAPPED.md).

More detail: [docs/FAQ.md](docs/FAQ.md).

---

## Roadmap

### 0.5.1

GMMP Wrapped, the new Quality of Life tab and consistent companion controls. See [release notes](RELEASE_NOTES.md).

### 0.5.0

A major stability and usability update: faster asynchronous Auto-DJ, more reliable queue transitions, refined recommendations, native-style folder navigation and playlist actions, Bluetooth Audio Profiles and built-in diagnostic exports. See [v0.5.0 release notes](https://github.com/alagga/GoneSmart/releases/tag/v0.5.0) for the highlights.

### Outlook

- **Library metadata tools** — ID3 and genre checks, and Date Added Reconstruction (in development).
- **Local Folder Affinity** — explore using local music folders as an additional Smart Auto-DJ recommendation signal.
- **Smart Playlist Affinity** — explore optional Smart Playlist-based recommendations.
- Evaluate additional recommendation sources and continue improving semantic GMMP compatibility.

See [docs/ROADMAP.md](docs/ROADMAP.md) for the current roadmap.

## Development

### Tech stack

| Area | Current implementation |
|---|---|
| **Primary language** | Kotlin |
| **Platform** | Native Android app + libxposed module |
| **Hooking API** | libxposed API 102 |
| **UI** | AndroidX AppCompat + Material Components |
| **Build system** | Gradle Kotlin DSL / Android Gradle Plugin |
| **Recommendation sources** | Local Playlist Affinity + ListenBrainz + Last.fm |
| **CI / releases** | GitHub Actions, signed APK release workflow |

A more detailed component overview lives in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Building

The project currently targets:

- Android Gradle Plugin `9.4.1`
- Gradle `9.6.0`
- JDK `17`
- compile/target SDK `37`
- libxposed API/service `102.0.0`

Create a local `local.properties` in the repository root:

```properties
sdk.dir=/path/to/Android/Sdk
LASTFM_API_KEY=your_lastfm_api_key
```

Then build with Android Studio or:

```bash
./gradlew :app:assembleDebug
```

Release signing is documented in [docs/BUILDING.md](docs/BUILDING.md). Release workflow details are in [docs/RELEASING.md](docs/RELEASING.md).

### Maintainer and contributor notes

Project-specific development rules, GMMP compatibility procedures and persistent maintainer conventions live in [AGENTS.md](AGENTS.md) and the linked developer documentation. They are intentionally kept out of the user-facing introduction above.

Bug reports, reproducible compatibility findings and focused pull requests are welcome:

- [Open a bug report or feature request](https://github.com/alagga/GoneSmart/issues/new/choose).
- When reporting compatibility problems, include exact GMMP / Vector / LSPatch versions and relevant GoneSmart logs.
- Before reporting a suspected GMMP bug upstream, disable GoneSmart and verify that the problem is reproducible without it.
- Do not include API keys, keystores, account data or other secrets in issues or logs.

---

## Credits

GoneSmart builds on and integrates with work from the wider Android and music-metadata ecosystem:

- **[GoneMAD Music Player](https://gonemadmusicplayer.blogspot.com/)** by GoneMAD Software — the player GoneSmart extends.
- **[libxposed / Vector](https://github.com/JingMatrix/Vector)** and **[LSPatch](https://github.com/JingMatrix/LSPatch)** — module/runtime infrastructure.
- **[ListenBrainz](https://listenbrainz.org/)** / **[MetaBrainz](https://metabrainz.org/)** / **[MusicBrainz](https://musicbrainz.org/)** — open music metadata and recommendation infrastructure.
- **[Last.fm](https://www.last.fm/)** — similar-track recommendation data used by Smart Auto-DJ.
- **OpenAI ChatGPT** — used as an AI-assisted development tool during design, debugging, documentation and compatibility work.

Maintained by [**alagga**](https://github.com/alagga).

---

## License

See [LICENSE](LICENSE).
