# GoneSmart FAQ

## Is GoneSmart only an Auto-DJ project?

No. GoneSmart is meant to extend GMMP with smart and quality-of-life features in general. Smart Auto-DJ is the current main focus and the first major feature.

Within Smart Auto-DJ, GoneSmart replaces only GMMP's track-selection step. GMMP continues to control playback, the queue and when Auto-DJ requests more songs.

## Where do recommendations come from?

Start with local sources. Local Playlist uses regular playlists, Local Library uses albums and folders, and Local Metadata compares tags. Local Listening learns from individual queue additions and ignores playlist order. Local Audio finds songs that sound alike. Only music in GMMP can enter the queue.

## How do I add new songs to Local Audio?

Open GMMP and wait for the import to finish. In **Smart DJ → Local Audio**, download the model, grant access to the listed folders and scan your library. Audio analysis stays on your device.

Enable **Auto-scan new songs**. GoneSmart checks after a supported GMMP scan finishes and daily. With Local Audio enabled, starting a mix can analyze a new starting song on demand. Allow a few extra seconds. If the import is incomplete, finish it in GMMP and tap **Scan missing & retry**.

## How can I compare sources?

Choose **Test recommendation sources**, pick a GMMP song and compare your setup with individual sources. Approving a single online test leaves the source switched off. Cancel to stay on the test screen without sending anything.

## What are Smart and Custom recommendation modes?

Choose sources in either mode. **Smart** adjusts their influence as you listen. **Custom** lets you set weights below each source. **Provider statistics** shows how many results matched your library and which sources are paused. Resetting statistics keeps learned weights. Use **Reset adaptive weights** under Smart weighting to start learning again.

## What do provider weights actually do?

Weights change the contribution of that provider's evidence before aggregation; they are not quotas and do not force a fixed percentage of selected tracks to come from each service. A strong Local Playlist-only candidate may still win, while a logical track independently supported by several sources receives a small bounded corroboration bonus.

## What is Recommendation variety?

Balanced and High space out repeated artists and albums when scores are close. High allows a wider score gap. Off keeps score order. All three options are available in both modes.

## Are Smart Playlists used as recommendation evidence?

Not currently. Normal playlists are often deliberately curated, while rule-based Smart Playlists can be much broader or dynamic. A future opt-in may allow Smart Playlists to contribute a deliberately weaker affinity signal.

## Is Smart Auto-DJ only for electronic music?

No, but the current matching heuristics are especially tuned for electronic-music libraries. That is where naming differences such as Original Mix, Radio Edit, Extended Mix, Club Mix, Remix, Rework, Edit, featured artists and multi-artist credits show up particularly often.

Other genres should work too. If rock, metal, hip-hop, pop, classical or another library exposes bad matching behavior, please open a feature request with a few representative artist/title/version examples and explain which tracks should or should not be treated as the same song family.

## How many queue tracks are used?

GoneSmart uses up to five representative provider seeds. The current and recent tracks receive the strongest weight. The broader session still informs local ranking and drift control without causing an API request for every item in a long queue.

## What if there are too few matches?

Try a different source or check **Provider statistics** for a pause. Smart DJ can broaden its search with enabled sources. Your rating and GMMP fallback settings still apply.

## Why not keep searching indefinitely?

Unbounded retries would increase API traffic, battery/network use and Auto-DJ latency without guaranteeing a local match. GoneSmart therefore uses bounded direct evidence, one conditional rescue stage and a reusable recommendation pool. A partial smart pool is valid; native GMMP fallback is reserved for the configured zero-suitable-track case.

## How does the recommendation pool work?

A successful pipeline produces multiple ranked local track IDs. GMMP then consumes those selections as Auto-DJ needs them. A refill is prepared only when the pool becomes low, the queue session changes, or recommendation-related settings invalidate the old pool.

## Minimum rating vs. Smart rating

- **Minimum rating** is a fixed 0–5 star floor in 0.5-star steps.
- **Smart rating** derives a dynamic floor from the median rating of the current recommendation context.
- If both are enabled, the stricter threshold wins.

## What does Rating fallback do?

The **Rating fallback** switch is available only when Minimum rating is above zero or Smart rating is enabled. If neither threshold is active, the switch is greyed out and reset to off. When hard Minimum/Smart rating filters are the reason no suitable track remains, GoneSmart can retry the same recommendation candidates without those two filters. Other rules, including Exclude 0.5-star tracks, still apply. A status message is shown when this fallback is used.

## What does the native GMMP fallback do?

If GoneSmart cannot supply a smart track and native fallback is enabled, regular GMMP Auto-DJ is allowed to choose. The player sparkle turns red while fallback/problem state is active.

## What happens offline?

Local sources work offline. Download the model once to set up Local Audio.

## What does the sparkle mean?

- Green: GMMP Auto-DJ is active and GoneSmart is ready.
- Red: GoneSmart cannot currently provide smart selection, or regular GMMP Auto-DJ fallback is active.
- None: GoneSmart is disabled or GMMP is in Normal/Shuffle rather than Auto-DJ.

## What do online sources receive?

ListenBrainz, Last.fm and ReccoBeats are optional. Enabling one or approving a one-time test shares artist and title. ListenBrainz and Last.fm can also receive music IDs, and Last.fm can receive tags. Your audio files and full library stay on your device.

## Why can another GMMP version break GoneSmart?

GoneSmart integrates with obfuscated GMMP internals, so structural details can change even when the visible GMMP feature does not. The current accepted/tested target is **GMMP 4.2.1**.

The recommendation feature deliberately avoids treating one R8 name as semantic identity: the live Auto-DJ owner, read-only Room/Cursor query boundary and playlist path/URI data are resolved structurally/semantically, with tested names used only as optional fast paths where appropriate. This improves forward robustness, but a new GMMP version is still unverified until the compatibility workflow has been run.

## Does changing settings require a restart?

**Home → Settings** explains the shared live behavior for both feature tabs. No restart is needed for ordinary **Smart DJ** or **UI** setting changes: both are sent to the running GMMP process. Recommendation-related changes invalidate the current pool so the next refill uses the new settings without interrupting playback. UI tweaks can be switched on or off independently of Smart DJ. Restart GMMP after installing or updating the module, changing its scope, or when troubleshooting hook state.

## How do I add several tracks to several playlists?

Enable **UI → Playlists → Multi-selection**. In GMMP's Add to Playlist dialog, long-press the first destination and tap further destinations. The confirmation checkmark adds all original source files to each selected playlist using GMMP's own playlist writer. The confirmation appears once, with the number of files and successfully updated destinations. Press Back to cancel selection without dismissing the picker.

The selected rows and action bar follow GMMP's dynamic colors. GoneSmart reuses GMMP's own localized strings for this feature; another GMMP language does not require a separate GoneSmart translation. Normal taps and GMMP's create-playlist plus button remain unchanged.

## Can I use the UI feature without Smart DJ?

Yes. Playlist/Smart-Playlist folders, both multi-selection options, Playlist Link, Flip and Track Auto-DJ are UI extensions that do not require Smart DJ to be enabled unless the feature itself explicitly starts Smart DJ (Track Auto-DJ).

## How does Track Auto-DJ work, and can I turn it off?

**Track Auto-DJ** appears after **Play next** in an individual song's three-dot menu. It starts the verified selected song, enables Smart DJ if necessary and lets GMMP Auto-DJ build a fresh queue using its configured Initial Size. On the tested async file-start path, recommendations are prepared in the background after playback starts; a cold search can temporarily leave only the seed or a partial queue. Turn this feature on or off independently under **GoneSmart → UI → Track Auto-DJ**. It is enabled by default for existing users.

After a successful, verified mix, GoneSmart displays just **one short confirmation**. GMMP's intermediate Play/Auto-DJ Toasts and Snackbars—including delayed Auto-DJ-rules-changed status UI—are suppressed only during the bounded Track Auto-DJ startup window. A genuine error still produces one warning and detailed information in the Logs tab. If Auto-DJ starts refilling the old queue while a mix is being prepared, GoneSmart temporarily defers further old-session refills, then atomically removes the other native queue entries by their unique queue IDs. No repeated asynchronous queue-clearing commands are needed; the selected song and native playback pointer are verified before filling.

## Why does the GoneSmart app say “Track Auto-DJ” when GMMP is German?

GoneSmart's companion app remains English: its UI, Logs and Help always call the feature **Track Auto-DJ**. The action inside GMMP uses **GMMP's own localized strings** for *track* and *Auto-DJ*, so German GMMP shows **Titel Auto-DJ** and English GMMP shows **Track Auto-DJ**. Other GMMP languages use their existing translations, including any in-player language override. For the sole success confirmation, GoneSmart uses GMMP's translated *started* string if available; otherwise it keeps the fully native action label and adds only a language-neutral checkmark. No copied GMMP translations are maintained in GoneSmart.

## How are GoneSmart updates handled?

The companion app checks the latest published stable GitHub Release at launch and shows the result on **Home → Updates**, without downloading APKs. **Add to Obtainium** opens GoneSmart's GitHub repository in Obtainium; Obtainium then handles notifications, downloads and future APK installation. Prerelease and locally built versions may display as development builds or not compare with stable releases.


## How do I capture a sporadic bug without keeping a PC connected?

Open **GoneSmart → Logs → Debug Capture** and tap **Save available Logcat (up to 5 min)** as soon as the bug occurs. The ZIP reports the earliest/latest included Logcat timestamps, so you can see whether the intended period actually survived Android's ring buffer. It also includes the separately retained GoneSmart Logs timeline, which may contain older events. A snapshot cannot retrieve overwritten messages. For intermittent bugs, tap **Start recording** *before* listening and later **Share recorded log**; that opt-in recorder keeps up to approximately 6 MB of trace data, with a visible notification and a Stop action.

When you first try to capture logs, choose an explicit permission-setup method:

- **Grant via root:** rooted devices (e.g. Magisk) can grant `READ_LOGS` directly after confirmation. This also enables an explicitly approved, GMMP/GoneSmart-UID-filtered root Logcat backend for longer recordings. The root backend can be disabled independently in the Logs tab.
- **Without root or PC:** on Android 11+, configure **Shizuku** with Wireless debugging and use **aShell** to run the copied `pm grant io.github.alagga.gonesmart android.permission.READ_LOGS` command. This needs those other apps but no computer.
- **With a computer:** use `adb shell pm grant io.github.alagga.gonesmart android.permission.READ_LOGS`.

On **Android 13+**, a non-root READ_LOGS recorder can require additional one-time Android access approval and cannot reliably keep reading after the app goes into the background. For long recordings, explicitly authorized root Logcat is more reliable. Behavior on individual ROMs must still be tested.

The existing **Copy** button copies only GoneSmart's concise event history. Logs may include private file paths and track names; inspect them before sharing. Recording never starts automatically and traces are not uploaded without user action.

## What are Audio Profiles?

Audio Profiles let GoneSmart remember optional GMMP Equalizer and Effects overrides for Bluetooth outputs. **Standard** is the normal no-Bluetooth GMMP state and remains GMMP-owned. A Bluetooth profile only replaces the groups you explicitly enable; everything else continues to inherit Standard.

## What happens when I connect, disconnect or switch Bluetooth outputs?

GoneSmart rebuilds the effective audio state from Standard plus the enabled overrides for the active remembered output. Disconnecting restores Standard; switching to another remembered output applies that output's overrides. The normal one-active-Bluetooth-output case is the accepted path. Devices with the same model name have separate profiles when Android exposes their distinct Bluetooth addresses. If Android hides the address, an identical product name still falls back to a shared identity.

## How can I remove an old or duplicate Bluetooth profile?

In **Audio Profiles**, select the saved output and choose **Delete saved Bluetooth profile** at the bottom. Confirm to remove that output and its saved Equalizer/Effects overrides from GoneSmart. Disconnect an active output before deleting it. This does not unpair the Bluetooth device or change Standard. A device reconnected later gets a new default profile.

## What happens if I change the Equalizer band count in GMMP?

GoneSmart stores one canonical curve and projects it onto GMMP's currently active 2–10-band layout using the verified center frequencies. Existing shared frequency anchors stay exact and intermediate bands are interpolated. Editing the visible layout expands the result back into canonical storage, so changing the band count does not discard the remembered profile.

## Do Audio Profiles add new translated text inside GMMP?

No. Audio Profiles are configured in the English-only GoneSmart companion app and apply GMMP's own audio state; they do not inject a new audio-profile menu or provider label into GMMP.

## How do Playlist folders work?

Enable **UI → Playlists → Folders**. GMMP's original Playlists navigation entry gains a lilac GoneSmart sparkle. Both the main Playlists tab and Add to Playlist picker show real nested physical folders before loose playlists. **Group external playlists** and **Group root playlists** independently determine which entries appear in the virtual **Other Locations** folder; a real physical directory of the same name is independent. The main tab remembers its folder, while every newly opened Add picker starts in root. Android Back and the picker's top-left Back button navigate up one folder at a time before closing the picker from root.

## Where are new playlists and folders created?

GoneSmart reuses GMMP's original creation and native playlist-writing functionality. The current physical folder is the new playlist's destination. With **Group root playlists** on, root playlists are created from virtual Other Locations; with that option off, they are created directly from the root view. Folder creation/deletion operates on supported physical folders, not on the virtual grouping node. The main tab hides only its native **Add** menu entry when the location forbids creating a playlist, while leaving the other overflow actions intact. The Add picker offers native-styled new-playlist and new-folder choices while keeping multi-selection confirmation available.

## Can I move several playlists between folders?

Yes. In the main Playlists tab, long-press the first playlist and select additional playlists, choose **Move**, navigate to an eligible destination and tap the white checkmark. The destination FAB follows GMMP's native theme and stays above the mini-player. GoneSmart stages originals privately, uses GMMP's original playlist deletion and library-scan operations, verifies the native playlist index and can recover from a partially completed operation. It does not perform a blind file rename or direct database manipulation. Successful moves update the native list without an extra Toast; genuine errors remain visible. Use disposable playlists when testing a new GMMP version.

## How do Smart-Playlist folders work?

Enable **UI → Smart-Playlists → Folders**. GMMP's original Smart-Playlist rows remain native; GoneSmart adds the physical-folder header, breadcrumb and folder actions. **Group root Smart-Playlists** optionally places root `.spl` files in virtual **Other Locations**.

Enable **Multi-selection** in the same section to long-press one native Smart-Playlist row, select more rows and move them together. This selection mode is provided by GoneSmart on the accepted GMMP 4.2.1 runtime because native Smart-row long press does not provide the multi-move workflow GoneSmart needs.

## Can I move Smart-Playlists between folders?

Yes. Use **Move** from an individual Smart-Playlist menu or select several Smart-Playlists with **UI → Smart-Playlists → Multi-selection**. GoneSmart restricts moves to verified `.spl` files inside the configured Smart root, never overwrites an existing destination and rolls earlier files back if a later multi-move fails.

Before moving, GoneSmart checks native linked-Smart rules across the Smart root. If another native Smart-Playlist references a selected source by absolute path, the move is blocked instead of silently breaking that link.

## What is Playlist Link?

Enable **UI → Smart-Playlists → Playlist Link**. Playlist Link extends the Smart-Playlist editor's existing Link action. Choose **Playlist** to use the current membership of an ordinary GMMP playlist as a Smart-rule source. GoneSmart reads that source through GMMP's native playlist parser and compiles it through GMMP's native Smart query predicates, so changing the ordinary playlist changes later Smart-Playlist results without copying a snapshot.

## What happens to existing Playlist Link rules if Playlist Link or GoneSmart is disabled?

Saved Playlist Link rules are not deleted. They remain visible inside the Smart-Playlist, and GMMP can still open and use that Smart-Playlist. The persisted V2 Playlist Link representation contains a native boolean-neutral linked-`.spl` compatibility rule, so while **UI → Smart-Playlists → Playlist Link** is off — or when GoneSmart itself is unavailable — the Link leaves stop contributing membership instead of breaking the Smart-Playlist. The remaining native rules continue to work. Re-enabling Playlist Link restores live membership from the ordinary playlists.

The disabled-GoneSmart compatibility and separate live Playlist Link switch were first confirmed on GMMP 4.2.0, and the repaired Playlist Link flow is now re-accepted on GMMP 4.2.1. With Playlist Link enabled, a missing, empty or unreadable ordinary source still fails closed and matches nothing.

## Does Playlist Link survive moving or renaming its source playlist?

Playlist Link identifies the ordinary source by its stored path. If that source is moved or renamed outside a Playlist-Link-aware migration, GoneSmart does not guess a replacement from the display name; the source is treated as unavailable and the Link rule fails closed. Edit the Link rule and choose the intended source again.

## Why does Move have a separate translation table?

GMMP 4.2.0 has localized resources for its built-in playlist/folder actions, but no suitable native **Move** resource for GoneSmart's new playlist relocation action. GoneSmart resolves other injected player text from the installed GMMP's resources and uses one central host-locale translation for **Move**, covering the known GMMP 4.2.0 language codes. The additional feature-owned virtual **Other Locations** name also has host-language fallbacks when no installed native translation exists. Unknown future languages fall back to English. This is distinct from the **English-only** GoneSmart companion UI; these custom translations still need independent native-speaker review before broader release claims.

## Why not Spotify, YouTube or YouTube Music?

GoneSmart prefers stable, documented recommendation APIs that can be used safely by a distributed Android module.

- **Spotify:** current Web API Development Mode is intentionally restricted for broad distribution, and new development use cases no longer receive the former Recommendations/Related Artists functionality. A private WebPlayer/GraphQL integration would be too brittle for a normal provider.
- **YouTube:** the documented Data API no longer offers the former related-video search parameter, so there is no direct stable related-track equivalent.
- **YouTube Music:** there is no suitable public recommendation API. An InnerTube/private integration would be undocumented and too experimental for GoneSmart's normal compatibility contract.

These choices can be reevaluated if stable public APIs become available.

## Is SoundCloud planned?

SoundCloud is a strong candidate for investigation in the 0.6 timeframe because the official API exposes related-track recommendations. The blocker is not recommendation quality but safe credential/authentication design for a distributed Android client; GoneSmart will not embed a shared confidential client secret.

## How do I open GMMP Wrapped?

Go to **QoL → GMMP Wrapped**. If no snapshot is available, open GMMP and reopen Wrapped after local collection. Pick an available period and design, then tap View your story. Tap the swipe instructions to start; swipe left/right to navigate. Share a completed card using Android's share chooser. Wrapped does not require Smart DJ or a streaming account.

## Why is my listening period incomplete or unavailable?

All time uses cumulative GMMP counters from the latest saved snapshot, normally refreshed at most once per month. Monthly and yearly recaps need suitable baseline snapshots at both boundaries. Later boundaries are marked incomplete and actual capture dates are disclosed. Plays before the first baseline cannot be reconstructed. Counter resets, changed paths and deleted tracks can affect totals. Estimated minutes are track duration times counted plays, not measured listening time.

## Why is my yearly Wrapped not available yet?

A full annual recap is not available yet for new installations. GoneSmart needs locally saved snapshots of GMMP's play counters at the beginning of a year and the following year. Keep using GMMP normally; snapshots are collected automatically when GMMP is running. For a first installation in December 2026, the earliest 2027 recap becomes available after the January 2028 snapshot, provided both January snapshots were captured. In the meantime, All time is available after the first snapshot, and monthly recaps appear as their required snapshots become available. Past years cannot be reconstructed retroactively. Late boundary captures are marked incomplete. Keep GoneSmart's app data to retain your saved history.

## What does Music Age mean?

It is a playful estimate based on your most-played eligible five-year release era, not your actual age. At least five distinct dated songs in a five-year window are required; the setup explains missing data and shows release-year coverage. If an old snapshot needs metadata refresh, open GMMP and reopen Wrapped. The icon illustrates the era rather than your actual playback equipment.

## Does Wrapped upload my listening history?

No Wrapped data is sent to recommendation providers or a GoneSmart cloud service. Snapshots are kept in private app storage, though Android-managed backups/device transfers may include them. Sharing a card sends the selected image to the destination you choose. The Binder fallback authenticates caller UID independently of Android's broadcast sender APIs; see [the feature documentation](GMMP_WRAPPED.md).


## ID3 Tag Checker and Genre Checker

**Does a scan edit files?** No. Both checks run locally. ID3 reviews metadata and Genre Checker focuses on genre. Safe changes are deterministic corrections. Needs review shows proposed corrections. No suggestion lists missing, placeholder or unusable genre values. The No issues filter shows tracks that passed the local genre check, including plausible custom genres. Tap a track to edit its genre. Solved and Ignored stay separate. Separately listed genres in your GMMP library can help identify possible splits for manual review. Removable tags flags promotional values. Selected counts files once. Swipe left to ignore the displayed findings and use Undo to restore them. Tap Set tags to write selected edits. Open Solved for verified history and file-level undo.

**How do I use AI check?** Export the full scan as a ZIP or use JSON for Needs review. In Genre Checker this also includes No suggestion. Both checkers can share all eligible findings in one JSON file. Select a subset first if your AI service limits uploads. Share only with a trusted service. The export contains filenames and metadata, not audio. Import the response in the same checker and scan. Review AI solved before selecting changes. A keep decision leaves the file alone.

**Can I check only new music?** Enable New imports in each checker you want to use. The initial list excludes existing music. After a GMMP scan, new writable MP3s qualify for Safe changes. Automatically apply “Removable tags” also allows clearing promotional album text in ID3 or promotional genres in Genre Checker. A doubtful change holds the file for review. The counts on the two cards open separate lists. Use Check for new imports now if a scan event was missed.

**Can I retry an interrupted write?** Select the file and tap Set tags again. GoneSmart checks the MP3 and GMMP first. An inconsistent file is skipped. Open Undo history and use Recover for that case. Accept current state lets you compare the saved and current values and keep a consistent state without rewriting the music. An archived entry preserves the original backup.
