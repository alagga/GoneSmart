# GMMP Wrapped · by GoneSmart

Status: v0.5.1 release candidate, maintainer device-accepted 2026-12-06. Historical follow-up sections below describe iterations; the final compact media illustration and swipe-only viewer supersede earlier variants. Exact-head CI and signed publication remain separate gates.

## Purpose and interface

- The companion now has a sixth bottom tab **QoL** (Quality of Life) with a
  sparkles icon. The dedicated Wrapped page opens from its prominent card,
  not from a Home-screen Wrapped shortcut. Home has only a general QoL feature
  overview. Other library-maintenance tools are not included in v0.5.1.
- A NEW badge on the Wrapped card and a dot above the **QoL** navigation icon
  appear when a completed month/year recap is newly available. The indicator
  remains until Wrapped itself is opened, not merely until QoL is selected.
  On return from Wrapped, both indicators refresh. No service or recurring
  polling is added for the badge.
- All-time recap uses GMMP's latest saved **cumulative** play counters and is
  available as soon as a verified snapshot exists.
- The period picker lists only actually available **All time**, monthly
  and yearly recaps. The raw snapshot-to-snapshot comparisons are internal
  implementation details and are no longer selectable. No disabled, greyed-out
  or technical snapshot interval entries. Months/years with a baseline that
  begins after the first seven days (or a similarly late closing boundary)
  display **(incomplete)** in both the selector and the rendered story.
  First-week boundaries remain approximate without being presented as
  severely incomplete; the actual capture dates remain visible on the story.
  Choosing an **incomplete** calendar period opens a dismissible warning
  dialog with its actual local snapshot dates and an **OK** action. It appears
  only on user selection, not on initial All time setup or every story page,
  and makes clear that counter changes between snapshots cannot reconstruct
  plays outside the observation window.
- Story cards (1080 × 1920 pixels) show plays, favorite songs/artists/albums/
  genres, and **estimated** track minutes. They use GoneSmart visual branding:
  “GMMP Wrapped · by GoneSmart”, with user-facing attribution
  “Powered by GoneMAD Music Player.”
- The design picker contains separate **Standard** (Vibrant, Neon,
  Sunset, Midnight) and **Parody** (Not Spotify, Not Deezer, Not Apple Music)
  tabs. Parody looks use original geometry and color palettes evocative of
  streaming services without copying official UI or logos. Each tap
  selecting a Parody design (including tapping the currently selected design)
  picks one of the shared three humorous taglines at random: "No subscription
  needed", "No streaming, still winning", or "Owned not rented". The selected
  tagline stays fixed while viewing, navigating, sharing and saving cards;
  it is persisted alongside the design for subsequent opening of the screen.
  Merely switching the Standard/Parody picker tab does not reroll the tagline.
  The tagline appears on the first and last story card.
  The selected style is applied to preview, full-screen cards, sharing and
  saving, and persists across app restarts. Existing stored design names stay
  valid.
- Share exports the currently visible, completed card as PNG via Android's
  standard share sheet. There is no separate Save button in the story;
  saving depends on the installed share targets. Direct Instagram-specific
  sharing is deliberately omitted.
  Video export is intentionally **out of scope**: a single MP4 is not
  needed for this story experience, and the maintainer explicitly confirmed
  that still images for saving/sharing are sufficient.
- No fan ranking, claimed Spotify statistics, or Spotify account integration.

## Data and provenance

All observations come from GMMP's **read-only** open Room database, via the
existing semantic `GmmpReadOnlySql` bridge. The collector reads track
`playcount` and local metadata. It does not modify GMMP tables, queue, playback,
scrobbling or settings.

A process-local timer captures at the start of the next month *if GMMP remains
alive and its native read boundary is available*. On startup or a native Auto-DJ
refill, the capture retries opportunistically for a previously unseen month.
When the user opens an empty Wrapped screen, the companion also sends an
explicit package-scoped broadcast to a dynamic GMMP receiver. If the live QR
reader exists, it initiates an off-main-thread capture immediately, bypassing
the long startup-failure cooldown. The UI briefly checks local storage for the
result and refreshes automatically. If GMMP is not running, opening it from
the empty-state button activates the normal lifecycle fallback.
This timer does not keep the device or GMMP process awake. The stored timestamp
is always the **actual capture time**: no fabricated month-end timestamps.

A new snapshot is transferred in bounded groups of 40 tracks through a
companion ContentProvider, with a targeted ordered-broadcast fallback for
hosts where ContentProvider resolution fails. The provider verifies calling
UID, and Android 14+ can verify the broadcast sender UID; on Android 13, the
broadcast transport uses explicit delivery and strict bounded payloads but
does not provide the same sender identity assurance. Both transports
acknowledge each batch and writes are atomic in companion-private storage. At most the first snapshot per month is retained for
historical baseline purposes; `latest.json` tracks the last successful
capture. No new Android permissions, foreground services or periodic playback
listeners are required.

Snapshots are small relative to an audio library but are proportional to its
track count; one stored record per library track per captured month. Metadata
and file paths stay in the companion's private local app storage.

## Period accuracy / unavailable cases

**A note on yearly Wrapped:** A full annual recap is not available yet for new installations. GoneSmart needs locally saved snapshots of GMMP's play counters at the beginning of a year and the following year. Keep using GMMP normally; snapshots are collected automatically when GMMP is running. For a first installation in December 2026, the earliest 2027 recap becomes available after the January 2028 snapshot, provided both January snapshots were captured. In the meantime, All time is available after the first snapshot, and monthly recaps appear as their required snapshots become available. Past years cannot be reconstructed retroactively.

The calendar year requires January snapshots in adjacent years. A late capture is incomplete, and missing boundaries make that period unavailable. Preserve GoneSmart's saved snapshots.

- **All time:** total GMMP play counter at latest capture, not plays since
  the installation of GoneSmart. No guarantee that old plays occurred this year.
- **Actual interval:** subtract matching, unambiguous track-path counters from
  the two exact snapshot timestamps. Label dates rather than pretending these
  are calendar boundaries.
- **Calendar month:** displayed as soon as snapshots exist in the named
  month and its successor. Boundaries captured in the first week are
  treated as approximate; a later first-month baseline is clearly labeled
  **partial**. Actual capture dates are disclosed on the recap. A November
  baseline first captured on November 29 does not represent early November.
- **Calendar year:** similarly requires a January baseline for each of two
  adjacent years. A late January boundary is labeled **partial**. A rounded
  period does not prove that nothing was played in the gaps.
- **New, removed, renamed, ambiguous or reset tracks:** can't reliably be
  reconstructed from counters alone; unknown or reset tracks are excluded
  from interval deltas. All-time still reflects currently indexed library
  tracks. Library and database restoration can invalidate comparisons.
- **Estimated minutes:** summed play-count delta × total track duration.
  This is not actual listening duration and cannot account for early skips.
  Some versions may not expose a stable duration; the estimate can be low.
- No exact day-by-day replay, listening trends, top music across a deleted
  library, or retroactive reconstruction of 2026 without older snapshots.

## 2026-12-03 Device feedback: full-bleed viewer and explicit swipe onboarding

Supersedes earlier viewer navigation and genre preference details.

- A grey, centered overlay with left/right chevrons explains the natural
  swipe directions and remains until tapped. Only that explicit tap fades
  the overlay out and starts the first reveal. No timer or swipe bypass.
- Swipe left (finger right to left) advances; swipe right returns. Ordinary
  edge and center taps do not navigate. The separate Next control is removed
  to honor swipe-only navigation; swiping left after the completed outro
  exits, as does Android Back. Accessibility actions provide non-touch
  navigation. Cards still hold until an explicit gesture.
- Every new viewer starts with Top Genre visible. The completed Top 5 card
  supports direct genre taps and the plain top-right text "Tap to hide genre"
  or "Tap to show genre". No animation reset, no persistent hiding between
  viewer sessions, and no removal of the standalone genre page.
- Full-bleed canvas: the current page gradient and design decoration cover
  the actual entire window in all seven styles. A single shared viewport
  geometry fits text proportionally inside the progress/share safe area and
  maps the genre hit region back to artwork coordinates. No separate stage
  gradient or whole-canvas translation/alpha that exposes mismatched colors.
  Static exports retain exactly 1080x1920 geometry, with no viewer chrome.
- Host regression tests cover acknowledgement, swipe direction/tap rejection,
  hint labels, fixed page sequence, export identity and viewport geometry.
  Physical-device visual, gesture and accessibility acceptance remains pending.
  No GMMP hooks, permissions, background processing or translations.

## 2026-12-03 Compact design preview and static genre interaction (historical)

Clarification: the standalone genre story card is never removed. Only the
Top 5 summary genre field can be hidden or restored.

- Setup shows a 170dp crop of the selected theme's introduction artwork,
  not a Top 5 image, with no explanatory caption. Tapping the preview or
  View your story opens the full story at the beginning.
- On the completed Top 5 summary, tapping the actual genre text hides it.
  No separate Hide genre button. When hidden, a plain, softly faded
  "Tap to show genre" text appears at the top right; tapping it restores
  the genre. An accessibility action on the story surface also hides it.
- Toggle redraws only the final summary canvas; the current page, completed
  animation, progress segments, Share and Next remain unchanged. The viewer's
  page sequence is always all 12 cards, including the dedicated genre card,
  even on subsequent openings. The persisted preference affects only the
  genre field on the Top 5 summary and its exported image.
  The exported PNG uses the current visibility, without viewer chrome.
- Host tests cover preview page identity and the completed-summary-only
  toggle/hint policy. Device hit-testing, overlay legibility and accessibility
  remain pending. No new GMMP hooks, permissions, background work or translations.

## 2026-12-03 Full-window story overlay (supersedes earlier viewer chrome)

- The immersive portrait window fits the existing 9:16 artwork across its
  entire available area; progress is a top overlay, with no Close/Save header
  or reserved bottom control row. Android Back still dismisses the viewer.
- A small neutral grey "Swipe right to continue" cue appears for 1.8 seconds
  at the beginning of a normal story, fading out before its first reveal.
  It is shown once per opening, not on revisits or direct summary preview.
  A rightward finger swipe advances; a leftward swipe goes back. Side taps
  and touch-and-hold remain. Boundary gestures resume a paused reveal.
- After every completed animation the card holds indefinitely. The shared
  primary Share button fades in at the bottom center alongside a subtle
  white right-arrow with a 48dp touch target. The last arrow exits. Both
  controls disappear immediately on navigation, then fade back in only
  after the new reveal completes. No automatic advancement.
- The summary retains genre tapping and an accessible viewer-only toggle.
  The PNG renderer is unchanged: progress, hint, Share, genre toggle and
  arrow never appear in exported artwork. The obsolete direct-save code
  and legacy document callback are removed; the native share chooser remains.
- The existing integration shared button factory is adopted on the feature
  branch without importing other features. The story arrow is icon-only
  navigation, not a bespoke ordinary action button.
- JVM coverage: first-entry cue, direct-summary entry, revisit, control
  gating/reset and bounded gesture direction. Device acceptance remains
  pending for full-screen geometry (including narrow/large-font screens),
  footer/overlay readability, gestures, TalkBack and actual share targets.
  No GMMP changes, new permissions, services, translations or logging.

## 2026-12-02 Manual immersive story navigation (historical)

Following maintainer device feedback, the Wrapped storytelling UI now uses a
**manual-advance contract**: each animated chapter finishes and **holds its
final frame indefinitely**, instead of timing out into the next page. A discreet
**Next ›** control appears at the lower right only after that chapter's
count-ups and staggered reveals complete. Horizontal swipe left/right and
side-tap navigation remain available at any time (including early skip and
review), with no swipe-triggered fake play/scrobble events. The last chapter
offers **Done**; nothing auto-dismisses. A visible segmented progress bar
fills for the current card and then remains complete.

- Entire story runs in a portrait **immersive full-screen Android dialog**,
  hiding system status and navigation bars for this window. The selected
  Standard/Parody palette fills the screen around correctly fitted 9:16 artwork.
  The story artwork, buttons and progress have separate layout regions and never
  cover one another. System UI returns when the dialog is dismissed.
- The **prominent bottom Share this card** action is always available on every
  chapter. It opens Android's native chooser for an unmodified final 1080×1920
  PNG, allowing installed Instagram or other sharing targets as supported.
  Opening Share or Save before an animation has completed finishes the current
  reveal instead of pausing it indefinitely; the user can still press Next
  upon returning from the system chooser.
  **Save** remains a smaller top action so direct gallery export continues to
  work; **Close** remains at the upper left. Both Share and Save generate the
  fully revealed card with current design, period, and optional genre, never
  a transient animation frame or app chrome.
- Genre remains directly tappable on the summary and can also be toggled with
  an accessible viewer-only control; no labels or dark button overlays are
  burned into the PNG. The genre selection persists.
- Rank rows in the exported Top 5 artist/song columns now use a **98px rhythm**
  rather than the earlier oversized 134px spacing. The transition into the
  summary has original text: **"THE ARTISTS. THE TRACKS. YOUR ROTATION."**
  followed by **"Here's what you played most."**
- JVM regression tests check bounded forward/back navigation for both genre
  modes and the summary's compact text baselines. Animation completion does
  not call navigation. On-device visual verification and talkback still require
  the maintainer's device.

This is companion-only English copy; no new GMMP hooks, data collection,
permissions, background services, playback modifications, or translations.
Exact-head feature/integration CI and final APK delivery rules remain in
`AGENTS.md`.

## 2026-12-02 Storytelling, motion and artwork polish

Maintainer screenshot feedback: the setup preview had become the height of a
complete 9:16 share image; the Top 5 export had heavy grey statistic boxes and
crowded footer text; the full-screen viewer only zoomed already-complete cards;
and Close/Share/Save overlaid the artwork and covered labels.

This revision changes:

- Setup preview to the original **compact 275dp height** (tap opens full Top 5
  card); the full image and genre remain visible in the actual story/export.
- Export summary now has **no grey blocks or "hidden" placeholder text**.
  Top 5 artist/song names, estimated minutes and optional genre use the
  selected theme's own colors. Approximate date disclosure sits near the
  top, away from the genre and artwork footer. This works across all four
  Standard and three Parody designs. Genre toggle hint is an **actual
  accessible companion control outside the image**, not burned into PNG.
- Real GPU Canvas rendering for the story replaces the prior animated
  bitmap ImageView. One progress animator drives **eased count-ups** for plays,
  estimated minutes and track counts; staggered alpha/slide reveal for
  top-ranked artists, songs and albums; and word/sentence-level narrative
  reveals. Saved/shared PNGs render the exact same final composition at
  progress=100%, without chrome, overlays or animations. No dozens of
  continuously reallocated 1080x1920 bitmaps during playback.
- Three **original narrative bridge pages** between existing recaps:
  "Every play left a mark", "The soundtrack you came back to" and
  "The big picture". Total story has 12 pages (11 with genre hidden),
  reorders existing card IDs into a progressive arc, and adjusts dwell time
  for statistical vs chapter cards. Text uses only verified local summary
  information; the estimated minutes remain explicitly estimates.
- Separate Android layout areas for segmented progress, fitted 9:16 artwork,
  genre toggle and bottom action row. **No action buttons overlap the card**,
  including its footer. Tap/wipe/hold, timed navigation and direct summary
  opening remain. Genre preference persists; hiding it removes the dedicated
  genre story and excludes its value from exported art.
- Host regression tests cover complete/hidden page sequences, page durations,
  and exact monotonic count-ups. Exact-head feature AND merged integration CI
  must pass unit tests, debug, release smoke, and artifact upload. Only the
  latest **integration** APK may be delivered. Device visual and TalkBack
  review remain pending until user testing.

No new GMMP hooks, permissions, services, player state changes, logging
events or translations. No Spotify copyrighted design, official UI assets,
or online account data.

## 2026-12-02 Combined integration and build gate

- Merged `feature/gmmp-wrapped-snapshots` into `integration/feature-testing`
  with a two-parent merge commit `fdf5425c`. Integration kept its ID3,
  genre audit, Local Affinity and shared companion button system changes.
  The Wrapped setup tabs and dialog actions therefore use the integrated
  `CompanionActionButtons` UI factory rather than the old branch-local
  button styling.
- The maintainer's standing workflow is recorded in `AGENTS.md`: merge
  feature changes into integration after each feature commit, then validate
  an **exact integration head** and deliver only the verified debug APK.
  Main stays untouched. An integration build is not accepted on the strength
  of an earlier feature-branch build.
- Physical-device gesture and full-screen visual acceptance remains pending.

## 2026-12-02 Animated story viewer and shareable Top 5 card

### Implementation plan and acceptance requirements

1. **Keep setup separate from playback.** The QoL → Wrapped setup still selects
   a real available All-time/month/year period and one of the four Standard or
   three Parody designs. The preview now foregrounds a compact, shareable Top 5
   statistics card instead of the introduction. Existing incomplete-period
   warnings, badges and design/slogan persistence remain.
2. **Tell a story.** A full-screen Android viewer displays nine original
   1080×1920 artwork pages: intro, plays, top song, artists, albums, genres,
   estimated track-length minutes, Top 5 summary, and outro. Animated
   fade/slide/scale entrances and segmented progress bars accompany timed
   advancement (9.5 seconds, 13 seconds for the summary). Swipe or tap right
   to advance, tap left to revisit, touch-and-hold to pause; the last card
   stays visible. Close, Share and Save remain available.
3. **Make the summary directly interactive.** Tap its lower genre tile to
   hide/show the genre. This preference persists in GoneSmart private settings.
   When hidden, the separate genre story page is omitted too; the other pages,
   especially summary, remain visible. Toggling keeps the viewer on the
   summary and rebuilds progress indicators.
4. **Preserve all seven themes and image exports.** The existing renderer
   applies the selected theme, including Parody colors and the selected
   humorous tagline, to every page and the new summary. Share/Save export
   the current *static* card with the genre visibility the viewer currently
   shows, not a screencast or MP4.
5. **Validate.** JVM tests enforce page order/count, both genre states and
   unchanged style names. Exact-head CI must pass unit tests, Debug APK,
   unsigned Release smoke test, and artifact upload. On-device visual review
   (small screen, gestures, animation, share/save, hit testing and accessibility)
   is distinct and remains pending.

Data accuracy: cumulative GMMP play counters and their snapshot differences
are *not* full dated scrobbles. The minutes card and summary correctly say
**estimated track minutes** rather than measured listening duration.
The artist/song Top 5 comes exclusively from those same counters. No album
artwork is fabricated or fetched and no Spotify UI or logos are copied.

Audit: companion-only English content, **no new GMMP-facing translations**.
No new GMMP hooks, database writes, permissions, background services, playback
actions or companion Logs events. New UI animation only runs when the story
dialog is open; it stops on dismissal. Source and deterministic JVM tests
cover the navigation policy, but live device compatibility is not yet
verified. Existing companion design conventions continue for the setup
screen and dialog actions.

## 2026-12-01 Incomplete warning copy and boundary-specific guidance

- Device screenshot confirmed that the earlier dialog printed literal `\\n\\n`
  instead of a paragraph break and always mentioned a late ending snapshot
  even when the ending snapshot was timely.
- The warning text is now composed in a small pure policy function using
  actual newlines and the existing approximate-boundary rule separately for
  **late start** and **late end**. If the first baseline was late, explain
  missing early plays; if the next baseline was late, explain that later plays
  may be included; if both were late, include both explanations. Show actual
  locally formatted capture dates in every incomplete warning.
- The underlying snapshot and calendar selection semantics do not change.
  No new GMMP hooks, recording, permissions, background processing, or
  support log events are introduced. Companion-only English text;
  **no new GMMP translations required**.
- Added JVM regression tests for late-start-only, late-end-only, both, and
  approximate/all-time non-warning cases, including real paragraph newlines.
  Physical-device visual acceptance remains pending after exact-head CI.

## 2026-12-01 Incomplete selection confirmation

- On explicit selection of an incomplete month/year, a standard AppCompat
  alert dialog warns that the period is not fully covered. It lists the
  actual first and last snapshot dates (device-local calendar dates), rather
  than fabricated month boundaries, with a single **OK** dismissal.
- The period's summary/preview is already displayed underneath the modal.
  Programmatic initial **All time** selection and exact/first-week-approximate
  periods never warn. Dismissing the alert leaves the selected recap visible.
- This is companion-only English UI using Android's existing AlertDialog
  treatment, not an injected GMMP control. No extra permissions, DB reads,
  background listeners or diagnostics. The existing GoneSmart Logs and
  Logcat tags are unchanged; **no new GMMP-facing translations required**.
  JVM tests cover actual local date endpoints and non-warning cases.
- Source/CI checks are separate from physical-device acceptance; exact-head
  Build and on-device dialog review remain required.

## 2026-12-01 Calendar-only picker and incomplete periods

- Device screenshot confirms an exposed "snapshot interval" entry for
  2026-11-29 through 2026-12-01. It was an internal difference-of-counters
  period, not an ordinary month; it added noise and duplicated the November
  recap. The picker now uses `selectablePeriods()` to show only All time,
  month and year entries; `periods()` retains internal spans for compatibility
  and testing.
- `WrappedPeriod.incomplete` is set by the existing snapshot-boundary rule:
  a late (> first 7 days) starting/closing baseline makes that calendar recap
  incomplete. The November 29 baseline is therefore visibly
  **November 2026 (incomplete)**. This label is also printed on the story
  image to avoid misleading shared or saved cards. Early first-week snapshots
  remain approximate without the "incomplete" tag.
- The UI displays "Incomplete period" in recap details where applicable.
  No GMMP writes, new permission, background capture, hook, new Logcat
  tag or companion Logs event. No new GMMP-facing translations required;
  the affected copy is companion English. Existing shared selector and
  controls are unchanged. Screenshot-based validation is available for the
  previous picker only; updated on-device acceptance is pending.
- Added deterministic JVM tests for early vs late boundaries and hidden
  snapshot intervals; exact-head CI still required.

## 2026-11-29 Wrapped back navigation and tagline draw

- Wrapped now opens with a `MaterialToolbar` matching AudioProfilesActivity:
  `ic_arrow_back_24`, "Back" content description and `finish()` navigation
  return to the previous GoneSmart/QoL screen. This replaces the duplicate
  large in-content heading, retaining the GoneSmart attribution below.
- Parody slogans are drawn when the user selects a Parody theme, *not* on each
  story card render or image export. Each draw uses `Random.nextInt(3)` over
  the three shared lines, persisting that choice with the selected style.
  Re-selecting the same theme draws again. Existing Standard themes never
  display a parody tagline.
- The renderer accepts an explicit tagline so preview, fullscreen and saved
  or shared images match for one selection. Existing persisted style names
  remain valid. No new data collection, GMMP-facing strings or translation
  requirements. No changes to companion Logs, Logcat or injected GMMP hooks.
- Unit tests cover the three-line pool and unchanged persisted design names.
  Exact-head CI and device tests still required.

## 2026-11-29 Parody styles and QoL menu integration

- The QoL Wrapped launcher now uses the same `card()` surface, 46-dp glyph,
  text spacing, and single clickable row as GoneSmart's standard setting-group
  rows. The old custom purple stroke/background and nested button are gone.
  NEW remains a compact inline badge; its unread-dot ownership remains QoL.
- The picker uses Standard/Parody categories and avoids seven compressed labels
  on narrow phones. Original vector-drawn backgrounds, never official logos
  or exact layouts, distinguish all three parody options.
- The only changed text is companion English and exported image copy:
  **no new GMMP-facing strings or translations required**.
  There are no new runtime logs, hooks, snapshot reads, background tasks
  or permission changes. Existing companion Logs/Logcat behavior is unchanged.
- JVM tests assert category membership, tagline values and persisted style IDs.
  Exact-head CI and actual Android screen/share/save inspection still gate
  integration.

## 2026-11-29 QoL navigation move

- UI-only navigation update: added the sixth tab with the existing
  `ic_gs_sparkles` vector icon and concise bottom label `QoL`.
- Migrated the Wrapped action card, `NEW` badge and unread-dot ownership
  from Home to QoL; no change to the persisted notification keys or storage.
- No new GMMP-facing text: **no new translations required**. Companion text
  remains English. No change to GoneSmart Logs, Logcat tags, snapshot
  collection or GMMP native methods. Device check: inspect navigation spacing
  on a 360-dp-wide handset, confirm QoL badge persists until Wrapped opens,
  verify returning from Wrapped clears badge.
- Exact-head CI and on-device validation still required before integration.

## 2026-11-29 device fix: initial single-period recap

In the user's 19:52 log, WrappedActivity opens successfully, no Java fatal
exception is present, and prior private storage holds a 18,848-track snapshot.
After hiding unavailable periods, the picker only had "All time" and was
intentionally omitted from the view hierarchy. Its `onItemSelected`
callback therefore never fired. The initial `chosen` and `summary` were null;
the story preview was blank and the View Story button exited without opening.

Fix: explicitly select the first available period after preview and summary
views are initialized, regardless of whether the spinner exists. Spinner
callbacks skip duplicate selection. Added JVM regression tests for single
All-time selection and All-time priority. No new GMMP-facing strings or
translation requirements; no new diagnostics/events needed. Device acceptance
of the story preview, design variants, share/save still pending.

## Compatibility and safety audit (initial)

- **Native reuse:** read-only GMMP Room query using existing accepted bridge;
  no additional state-changing native binding.
- **Fail-closed behavior:** invalid captures, transfer failure and absent
  month boundaries do not produce invented statistics.
- **Performance:** one batch library read only for an uncaptured month, off
  GMMP's main thread. A cheap month comparison on the existing Auto-DJ
  refill callback; no song-by-song logging, thread or service.
- **Companion Logs:** one high-level “Wrapped snapshot saved” event per month;
  failures to Android Logcat under `GoneSmartWrapped`. No verbose per-track
  diagnostics. Initial device log 2026-11-29 showed that the provider transport
  was unavailable; the explicit broadcast fallback still needs device testing.
- **I18N:** no new GMMP-facing strings, **no new translations required**.
  All companion UI and story text remain English.
- **Code hygiene:** no temporary probes, workflows or experimental GMMP
  mutations. This experimental branch is not release-tagged.
- **Testing:** deterministic JVM policy tests for all-time vs intervals,
  calendar gating, reset/missing tracks and annual boundaries. **The normal
  exact-head CI and a device acceptance run must pass before integration.**
- **Device acceptance to do:** ensure the `qr` lifecycle captures while
  Smart DJ is disabled, finish a real month-boundary capture, check very large
  libraries for Binder/file-size limits, verify snapshot isolation and
  Android share-sheet/Instagram Stories output on actual devices.

## Limitation requiring explicit design decision

A guarantee of a snapshot *on every calendar month boundary*, even when GMMP
is not running, is incompatible with the requirement to avoid background work
and arbitrary direct GMMP database access. This implementation instead
presents unavailable calendar periods as unavailable. A future explicit opt-in
service or history logger should be considered only if users want more exact
recaps.

## 2026-12-03 Parody visual identities and offline comparison

Only the three parody themes have 13 story cards; all four standard themes retain the original 12. The offline gag is exclusive to parody and follows estimated track minutes; it counts those minutes down to zero streamed through GMMP local playback, then counts up estimated data not streamed at 256 kbps (1.92 decimal MB/min). The maintainer explicitly requests a playful tree punchline instead of batteries or an energy/CO2 comparison: one imaginary happy tree per 22 MB of hypothetical streaming data, rounded down, with five stylized trees fading and rising into view in sequence. This arbitrary gag scale has no scientific meaning and is documented here only; the card has no extra disclaimer or footnote for the joke. Not Spotify says 'trees probably happy about it', Not Deezer 'trees probably dancing about it', and Not Apple Music 'trees probably smiling about it'. The estimated data comparison still identifies the bitrate. No actual trees saved or emissions avoided are claimed. No network request or new permission. The three parody designs now use distinct full-bleed compositions, typography and headers (mixtape cutouts, purple audio tiles, red translucent Replay-inspired panels), without brand logos or copied assets. Standard designs, summary, sharing, and swipe gating remain unchanged. Unit tests cover sequence, countdown and conversion. Device visual acceptance remains pending.

## 2026-12-03 Full-screen onboarding scrim

The first-entry swipe instruction now occupies the entire immersive window as a translucent black scrim over the actual selected story artwork, not a grey card. Left chevron: 'Swipe right to go back'; right chevron: 'Swipe left to continue'; center: 'Tap anywhere to start'. Any stationary tap on the scrim acknowledges onboarding and fades it out before starting the first animation. Drag/multi-touch/cancel events are consumed without acknowledgement; the underlying story is inaccessible while the overlay is visible. Direct summary entry and revisits bypass onboarding as before. No change to export, themes, story sequences or GMMP state. Host tests cover tap vs drag and existing acknowledgement gating; physical-device rendering/accessibility remains pending.

## 2026-12-03 Local Music Age

Inspired by Spotify's published Listening Age method (https://newsroom.spotify.com/2025-12-03/how-your-wrapped-is-made/ and https://newsroom.spotify.com/2026-12-02/wrapped-explained-listening-receipts/), without birth dates, peer comparisons or network requests. Read verified GMMP tracks.track_year (optional schema check with NULL fallback) into backward-compatible snapshot schema 2. A one-time same-month upgrade enriches latest metadata by unique path, matching title and artist, retaining counters and timestamp; monthly baseline files stay untouched. Older snapshots may use latest matching metadata for absent release years. Missing/1900/future years are excluded. Calculate from positive play deltas; require five distinct artist/title/year tracks in a five-year window. Maximize play count, break ties by proximity to weighted mean then newer window. Age = recap year minus window midpoint plus 18. Display coverage among counted plays. Omit card if no eligible data. All seven styles can show it after genres with animated vinyl/waveform morph and vintage-to-fresh dial. Offline gag stays parody-only. No GMMP writes, new permission or extra recurring capture. Existing snapshots may require restarting GMMP and reopening Wrapped to get metadata. Unit tests cover weighting, eligibility, historical deltas and metadata upgrade. Device acceptance remains pending.

## Music Age follow-up: missing data and media timeline

Schema 3 records the release-year capture revision. The prior PRAGMA preflight could silently return NULL years and mark collection complete; direct SELECT of the verified track_year column now precedes a safe NULL fallback, with coverage logged. Older revisions get a one-time metadata-only repair preserving counters and timestamps. Explicit capture requests bypass the host monthly-success guard; the collector still skips already-current monthly data. The Wrapped tab displays Music Age and dated-play coverage or the exact eligibility failure; no unavailable story slide is inserted. Reopen Wrapped after GMMP completes the bounded transfer. Five independently revealed media illustrations (vinyl, cassette, CD, MP3 player, digital phone) replace the morph. Apple summary panels now share the text viewport, with no ribbon across the summary; title and footer are outside the panels. All other designs and story IDs stay unchanged. Device validation remains required.

## Compact preview alignment follow-up

The 170dp preview is now rendered directly into its measured landscape viewport, sharing the story's theme background but using four centered text rows and width-aware type scaling. No portrait bitmap or CENTER_CROP remains in the preview path. Tapping still opens the story. Story rendering, page IDs, and exported 9:16 images remain unchanged. Unit tests cover preview geometry at multiple aspect ratios; device visual acceptance remains pending.

## Music Age album-cover transformation

The maintainer selected a single transforming fictional album sleeve rather than the media timeline. The original sun/mountains/record motif stays in place. Old results travel from modern colour/gloss to black-and-white paper grain, worn edges and serif title; fresh results travel from vintage to clean saturated theme-accent gradients and reflection. Middle results retain a restrained partially coloured sleeve. Motion uses continuous eased interpolation, stable grain and typeface blending, not a carousel, external art or sudden cover replacement. The number and core era appear after the transformation; final PNG uses the same final state. The conditional card and calculation are unchanged. All seven styles share the centered artwork/result geometry; busy parody decorations are softened on this page and Apple uses one glass panel in the content viewport instead of two stretched panels. Host tests cover direction, final state, bounds and availability across themes. Physical-device visual acceptance remains pending.

## Music Age cover polish

Remove the duplicated story title/subtitle from the sleeve; the outer card retains both. Enlarge the sun and raise the landscape to fill the artwork-only cover. Extend the eased transform from 14% to 72% of the card, replace the two linear colour segments with a continuous quadratic colour curve, and ease grain/gloss around the midpoint. Cache stable paper grain once as a transparent bitmap instead of drawing 900 circles each frame; skip the alpha layer when fully visible. Delay the number reveal to better follow the transformation. Keep small vintage LP/STEREO marks, target era, all themes and final export behavior. Tests cover palette endpoints, framewise channel changes and smooth texture crossover. Device animation smoothness remains to be verified.

## Music Age text alignment

Match the existing story text column: title, subtitle, animated age, era and explanatory lines use the same left-aligned text renderer and 80px inset as other story pages in every theme. The cover remains centered independently. The cover animation, timing, metadata, eligibility, Apple panel and final PNG format are unchanged. Physical-device visual acceptance remains pending.

## Music Age compact media illustration (current design)

Supersedes the album-cover morph and earlier timeline. Keep the age as the focal point in the standard left-aligned text column. Show exactly one small, unframed original vector illustration alongside the age: vinyl for core-era midpoint before 1980, cassette for 1980s, CD for 1990s, MP3 player for 2000–2014, digital-audio waveform from 2015. The midpoint is taken from the actual core era, so a historical recap retains a historically meaningful medium. These buckets illustrate eras, not the listener's actual playback equipment. Icon identity and geometry never animate; only a soft opacity reveal occurs. The compact text and Apple glass surface remove the cover-sized empty space. The same renderer handles all seven themes and PNG export; no changes to calculation, snapshots, eligibility or navigation. Remove the obsolete cover renderer, motion model and cover tests. New tests cover boundaries, fade and viewport geometry. Device acceptance remains pending.

## Authenticated fallback follow-up (2026-12-07)

The previous Android 13 fallback worked on the maintainer's device. Its unauthenticated data broadcasts are superseded by a broadcast-only Binder rendezvous and per-transaction operating-system UID checks. See [WRAPPED_TRANSFER_SECURITY.md](WRAPPED_TRANSFER_SECURITY.md). Device verification of the new path remains pending; earlier snapshot and visual acceptance remain valid for the unchanged parts.
