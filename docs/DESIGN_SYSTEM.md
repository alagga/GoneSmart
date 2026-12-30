# GoneSmart design system — companion app, GMMP extensions and branding

**Status:** Maintainer-approved standing design direction, consolidated 2026-09-25 from older discussions, current code and the verified feature docs. **Read together with [AGENTS.md](../AGENTS.md)**. This document specifies what the team should preserve; it does **not** claim all still-experimental screens have passed device tests. The current implementation is the checked-out source, not an outdated screenshot or debug log.

## 1. Two related but intentionally different visual systems

**GoneSmart companion app:** Own, consistent **English-only dark Material design**, inspired by the accepted InstaEclipse reference. It has a fixed violet/lilac brand palette, large rounded cards, a rounded GMMP-inspired app icon with a GoneSmart sparkle, grouped settings and a fixed bottom navigation. **Do not repaint this app** to match the current GMMP album cover.

**GoneSmart-injected GMMP controls:** Look native to the **current GMMP theme, palette and selected view mode**, including the user's dynamic album-art colors. Use genuine native GMMP text, row layout, surfaces, spacing, ripple and menu/FAB controls. GoneSmart's **lilac two-star sparkle** identifies added GoneSmart actions without recoloring the entire native control. The **Now Playing Auto-DJ sparkle** is an explicit exception: its **green/red/absent** color encodes runtime status, not lilac branding.

The user wants a recognizable GoneSmart marker on **GoneSmart-added GMMP features/actions**, not on unrelated stock GMMP functionality. Do not cover every existing native button or replace native icons with logos.

## 2. Companion app: actual palette in MainActivity.kt

These are the **current source constants** as of 2026-09-25, not independently standardized Android Material tokens. When changing colors, update the real UI, supporting documentation and screenshots/visual checks together rather than duplicating arbitrary literals in each screen.

| Source constant | Hex | Existing purpose |
| --- | --- | --- |
| COLOR_BG | `#151419` | Main dark app background; system status bar |
| COLOR_SURFACE | `#1E1D23` | Main rounded card surfaces |
| COLOR_SURFACE_2 | `#25242B` | Secondary surface and header version badge |
| COLOR_NAV | `#202127` | Fixed bottom bar, system navigation |
| COLOR_TEXT | `#F4F2F7` | Main white/off-white text |
| COLOR_TEXT_SECONDARY | `#BEBAC5` | Card descriptions, secondary labels |
| COLOR_MUTED | `#77737E` | Muted metadata and less prominent text |
| COLOR_ACCENT | `#A39AFF` | GoneSmart lilac/violet identity, accent headings, active switch thumb, sliders, primary buttons and default feature sparkle |
| COLOR_ACCENT_DARK | `#34305F` | Selected bottom-nav pill and active switch track |
| COLOR_GREEN | `#4CC96A` | Positive/ready state |
| COLOR_RED | `#FF5C68` | Error/fallback state |
| COLOR_AMBER | `#FFC857` | Caution/fallback-related setting icon |

Other existing secondary source values: inactive switch track `#46434D`, inactive thumb `#C8C5CE`, divider `#343239`, outline button border `#5A5662`, selected primary-button text `#17151E`. Keep adequate contrast. **Green/red status colors do not replace the lilac feature-brand color** on ordinary added GMMP actions.

## 3. Companion app: actual hierarchy and appearance

Reference implementation: `MainActivity.kt`. Retain the agreed visual language as screens are added or rearranged.

- **Logo:** rounded GMMP-inspired music-player mark with GoneSmart's lilac **two-star sparkle**; no angular launcher icon or conspicuous black outline around the sparkle. Reuse `R.drawable.gonesmart_logo_round` for the header/launcher family rather than inventing unrelated logos in each section.
- **Header:** app logo at left, clear **GoneSmart** title and small rounded current-version badge. Existing header: 92 dp high, logo holder 50 dp, 48 dp logo, 29 sp title, 15 sp version badge on `COLOR_SURFACE_2`.
- **Fixed six-tab bottom navigation (v0.5.1):** **Home, Smart DJ, UI, QoL, Logs, Help**. Icon above caption; active icon/text use primary text color and the lilac-dark selected pill. Existing bar height 82 dp, icon 25 dp, caption 13 sp. QoL contains GMMP Wrapped and its unread indicator; keep the six established destinations.
- **Content:** scrollable pages between header and bottom navigation. Existing page has 24 dp horizontal padding. Page titles are 31 sp white bold; uppercase section headings are 15 sp lilac bold with letter spacing.
- **Cards:** broad dark `COLOR_SURFACE` cards with **24 dp corner radius**, no exaggerated shadow/stroke. Clear hierarchy, not a dense developer preference screen. Text labels remain off-white; explanatory descriptions are subdued but readable. Existing info-card heading 17 sp bold and body 14 sp.
- **Buttons (shared compact standard, 2026-11-30):** use `CompanionActionButtons.kt` for all companion action/selector/tab controls. The former 58 dp primary / 54 dp secondary heights and 24 dp button radius are superseded; card radii are unchanged.
- **Status:** show honest Xposed/GMMP compatibility, GoneSmart readiness, updates and the actionable **Open GMMP**, **Restart GMMP**, **Add to Obtainium**, **Check for updates** and **GitHub releases** links. No manual "Apply" requirement for ordinary live settings.
- **Loaded build:** on Home, compare the live injected Git revision against the installed companion. Reuse the wrapping player row, aggregate health and existing Restart GMMP action. Show the restart instruction in red only for a confirmed mismatch. Unanswered or indeterminate checks for a running player stay amber. Discard replies when leaving Home. Never start, stop or restart playback to check status. A mismatch goes to Logcat once per transition. The transient status already appears on Home, so it needs no persistent event in Logs. Companion-only English wording, no new translations required. Device acceptance pending for an update during playback, returning after restart and large fonts.
- **Home stays general.** The maintainer explicitly asked not to overload Home with Smart-DJ tuning. Home is for module/player status, updates, feature overview and global live-settings guidance. Smart-DJ-specific controls and explanations belong on **Smart DJ**; GMMP UI tweaks belong on **UI**; listening recaps belong on **QoL**; event history belongs on **Logs**; user-facing feature details/FAQs belong on **Help**.

### Smart DJ detail pages

Local Audio and Test recommendation sources use the same 64 dp Material toolbar, arrow, system Back behavior and 24 dp body inset as the library tools. Hide the main header and bottom navigation while either detail page is open. Back restores the original Smart DJ page and scroll position. The Local Audio row uses the same trailing chevron as Wrapped. Its status stays visible on Smart DJ. Use a single Local Audio page with the switch and a compact Music folders status row above scanning. Folder grants open in a dialog. Use the shared category controls for the statistics period, with 32 dp visible pills inside touch targets of at least 48 dp. Keep Test recommendation sources after both provider groups and immediately before Provider statistics. Device checks remain pending for narrow screens, large text and rotation.

### 3.0. Shared companion button contract (mandatory)

Current source of truth: `app/src/main/java/io/github/alagga/gonesmart/CompanionActionButtons.kt`, introduced on the library-maintenance feature branch and integrated in Build #1656 (commit `ffa32dc`, CI green; visual device acceptance pending). The v0.5.1 release uses the factory in MainActivity, Audio Profiles and Wrapped. Parallel library-tool screens remain development-only. Older parallel branches must consult the integration branch's implementation before creating or restyling controls.

| Property | Shared standard |
| --- | --- |
| Minimum height | 48 dp; wrap content, grow for accessibility |
| Label | 14 sp, bold, mixed case, centered (selectors start-aligned) |
| Corners | 18 dp |
| Button padding | 12 dp horizontal, 8 dp vertical; zero vertical Material insets |
| Paired rows | shared `row()`, equal weights, 8 dp gap, vertically centered |
| Normal page side padding | 24 dp |
| Primary | lilac #A39AFF fill, dark #17151E label, no stroke |
| Secondary | transparent, lilac label, 1 dp #5A5662 outline |
| Selector | #1E1D23 surface, off-white label, subtle outline |
| Selected / unselected tab | #34305F / #1E1D23, off-white / secondary label, outline only when unselected |
| Destructive | transparent with #FF5C68 label and translucent red outline |

Use the appropriate shared role (`primary`, `outline`, `selector`, `destructive`, `tab` / `styleTab`, `row`). Do not restyle individual instances or reintroduce a local button factory; ordinary screen-specific layout only, with matching content edges and vertical spacing. Preserve Material ripple, touch targets, accessibility, disabled state and behavior. For larger text/narrow screens prefer growing or stacking controls over clipping or shrinking text. The creative Wrapped story gradient swatches are artwork choices, not ordinary action buttons. Native injected GMMP controls keep their own live native styling.

Before every UI change, compare the actual source and relevant existing screens; after change, audit all affected consumers for geometry, text, alignment, spacing, roles, disabled/selected states, progress and navigation. Do not equate passing CI with visual acceptance. Document untested device layouts explicitly. If a design improvement is requested, update the shared factory and these docs rather than introducing another independent style.

### 3.1. How options are displayed

Treat **`settingGroup` / `settingRow`** as the present design contract:

1. One rounded dark card groups related options under an uppercase colored section heading.
2. Each row has a **colored glyph inside a small rounded/tinted 46 × 46 dp tile** on the left; the glyph color may reflect a setting's semantic meaning (lilac/green/amber/red), but should not contradict live feature state.
3. The middle column has a **short English title (currently 16 sp bold)** and **explanatory English subtitle (currently 13 sp)**. Descriptions explain *effects and dependencies*, not just repeat the title.
4. The **Material switch is right-aligned**. Its enabled thumb is GoneSmart lilac, enabled track dark lilac; disabled thumb/track use neutral muted tones. The entire row is at least 76 dp high with comfortable 16/13/14/13 dp padding. Within a setting-group card, separators are subtle and indented so they start past the glyph — these **companion-app separators are intentional**; do **not** transplant them into GMMP's own playlist rows, where the user wants **no** extra separators.
5. For a nonboolean setting, use the corresponding full-width control: **Minimum rating** has a dedicated card, a 0–5-star slider in **0.5-star steps**, and a current lilac value label; 0 is **Off**. Prefer a clear interactive slider over burying numeric preferences in a yes/no switch.
6. Respect dependencies in both **logic and visible state**. **Rating fallback** is disabled, unchecked and visually dimmed when Minimum rating is 0 and Smart rating is off; it becomes available if **either** is active. Playlist-folder suboptions are disabled/dimmed while master Playlist folders is off. Do not leave controls visually active if their effect is unavailable.
7. Normal settings changes take effect **live** through the existing repository/remote-preferences path. Preserve state on tab switches and restarts. Restart GMMP after injecting a new module build or for troubleshooting, not on every ordinary toggle.
8. Group new settings with related existing ones; do not create one oversized card containing unrelated features, scatter controls over Home or introduce a visually different layout for each addition. Use an experimental/debug explanation only for genuinely unverified debug-only features.

### 3.2. Section and option map (current development app)

**Smart DJ**: GENERAL → Enable Smart DJ. MATCHING → Minimum rating, Smart rating, Rating fallback, Prefer higher-rated matches, Exclude 0.5-star tracks, Prefer studio over live, Match current music era, Favor recently added tracks, Prevent version duplicates. FALLBACK & STATUS → Fallback when no matches exist, Show status messages, plus the explanatory Offline behavior card.

**UI**: PLAYLISTS → **Multi-selection**, **Folders**, Group external playlists and Group root playlists. SMART-PLAYLISTS → **Playlist Link**, **Multi-selection**, **Folders** and Group root Smart-Playlists. Playlist Link is independent from the folder master switch and uses the same standard setting-row layout. Both folder groups use master/suboption dependencies and intentionally share the same concise primary labels; their descriptions explain the surface-specific behavior. PLAYBACK & QUEUE → **Track Auto-DJ** and **Flip queue / Play flipped**. Do not put these switches under Smart DJ simply because their names contain playback-related terms.

**QoL**: one GMMP Wrapped launcher row, NEW badge and unread dot; no unreleased library tools in v0.5.1.

**Logs**: concise recent high-level events, category totals and **Copy/Clear**; development-only reflection/stack dumps belong to tagged Logcat, not the companion's user-facing feed.

**Help**: how Smart DJ works, where recommendation providers come from, rating behavior and fallbacks, green/red/absent Auto-DJ badge meaning, live settings, compatibility and troubleshooting; add coverage for other completed features as they are finished.

## 4. The GoneSmart sparkle: shared mark with context-specific meaning

**Standing requirement:** Add a recognizable, consistent GoneSmart **lilac/purple two-star sparkle** to newly injected GMMP features/actions so users can distinguish them from untouched GMMP functionality. Use the existing **`PlayerAutoDjBadgeController.SparkleBadgeDrawable`** geometry or a shared brand asset rather than drawing a different star for each screen.

**Normal branding color:** `#A39AFF`. It is intentional that ordinary feature sparkles stay primarily **lilac even when GMMP dynamically changes accent colors**; otherwise they become indistinguishable from stock theme icons. The sparkle has a lighter inner highlight, small white central core and soft radial glow, **without a black outline**. Make it readable on light and dark themes. If the current native FAB/background itself becomes similar to lilac and the mark loses contrast, choose a *distinct live native palette slot* as the **fallback for contrast only**; return to brand lilac when contrast permits. This is the existing multi-select FAB behavior, not a reason to replace all normal lilac sparkles with album-art colors.

**Where it already exists in code:**

| Added GMMP feature/control | Marker | Important details |
| --- | --- | --- |
| **Track Auto-DJ** native context-menu action | Lilac sparkle after localized native menu label | Existing `TrackMixController.lilacSparkleTitle`: centered 28 dp replacement span, scale 1.85. Do not expand native menu-row height. |
| **Flip Queue / Play Flipped** native actions | Existing typographic reversal arrows followed by lilac two-star sparkle | `QueueFlipController.brandedMenuTitle`: 28 dp, scale 1.85; preserve arrowheads, modest tracking and the original menu baseline/row height. |
| **Multi-playlist selection confirmation FAB** | Existing larger sparkle next to/on the native confirm tick | `PlaylistMultiSelectController`: shared drawable at scale 2 with `playlistPlacement=true`. The main star sits **below-right** of the white check/tick, small star remains near its tip. Selection bar/row/FAB use native GMMP Aesthetic colors, not static GoneSmart lilac. |
| **Full Now Playing Auto-DJ indicator** | **Green / red / absent** compact sparkle over GMMP's real headphones/Auto-DJ mode button | `PlayerAutoDjBadgeController` only on the verified Now Playing `npMediaBtn10` marker near `npMediaBtn4` / headphones. Green `#4CC96A` = available/ready, including a valid current-session offline pool. Red `#FF5C68` = no smart track/error/no usable cache/native fallback. Absent when GoneSmart/Auto-DJ is inactive or GMMP uses Shuffle/Normal. **Never** show this status sparkle on mini-player, Queue, unrelated context menus or other pages. |
| **Playlist / Smart-Playlist folders** | Thin native-tinted folder outline for navigation | Folder rows are organizational navigation, not an excuse to stamp a giant purple star on every playlist. Both surfaces share `PlaylistFolderUiKit` wherever their native data model allows. Existing folder icon preference is a **filigree outline**, not a chunky filled white icon. |

**For future GMMP extensions:** plan the sparkle **at the feature's new entry point** — its added menu action, new FAB mode, small contextual icon or status control, as appropriate. Preserve the native base label, icon silhouette and click target. Use native translations for text. A sparkle is a brand mark, not a reason to recolor an entire native list row, overwhelm the menu or introduce a permanent marker on every stock GMMP element. If the action has a **different meaning for the sparkle** (the Auto-DJ traffic-light state), document and test that exception explicitly.

**Do not** add a white decorative sparkle to the companion Smart DJ headphones setting icon just because the full Now Playing indicator has a status sparkle. The companion uses its own established icon and brand logo, and the real colored state indicator lives on the player's actual button.

## 5. Native GMMP visual parity is separate from companion branding

New UI *inside* GMMP must follow the **real current** installed player's palette and view mode, not companion-app `#151419` surfaces or `#A39AFF` everywhere. Where available, reuse GMMP's own Aesthetic view/layout/icon/color observables. Live adaptation includes album-art-driven accent/FAB and text/background/surface changes. Do not sample a single theme color on startup and freeze it.

**Color source order is strict:** sample/reuse the actual bound native GMMP control first; otherwise use the exact live GMMP Aesthetic observable that control uses (for the tested dynamic FAB/input accent path: `!mainColorAccent`). Only then use another explicitly verified native palette slot. Android framework `colorAccent`, companion-app lilac, screenshot-picked colors and guessed constants are **not** acceptable substitutes for native GMMP chrome while a real player source exists. If the native color cannot be safely resolved, leave the original/native styling intact rather than painting a fallback. This applies to dialog floating labels/underlines, ActionMode bars, selection overlays, FABs, icons, ripples, strokes and other injected GMMP UI, and it must continue following live album-art/theme changes.

Match native playlist title **font size and typeface**, title/metadata distinction, margins, item height, overflow/ripple, row spacing and background. **Prefer the actual bound GMMP View and CharSequence as the source of truth:** copy its base TextView metrics **and** MetricAffecting/TextAppearance spans, Typeface, letterSpacing, textScaleX, line spacing, includeFontPadding, maxLines/ellipsize and padding. Android font scale, device density and a different GMMP skin must therefore flow through automatically. Do **not** convert a native 30 px measurement to a guessed 45 px, or define a custom sp size merely to make one screenshot look right, when GMMP already supplies the rendered style. Do not add artificial dividing lines to native Playlists/Add rows. Do not infer the whole UI from a single GMMP skin: verify the current theme, another accent palette and a structurally different view mode before calling broad skin parity complete.

**Newest requested Playlist UI parity (implementation under device review, 2026-09-25):** use a separately fixed, horizontally scrollable breadcrumb bar as in GMMP's native Files tab, with every ancestor independently tappable and its actual native `quickNavRecyclerView` typography sampled when available. At root, display no breadcrumb and reserve no header height; once inside a folder, use GMMP's native localized `storage` string as the first tappable segment. Do not use the previous single full-path Back pseudo-row. The normal Playlists tab must also preserve the **native `rvContextMenu` three-dot button on each actual playlist** and delegate all menu actions to that exact bound native playlist; folders and the Add picker must not acquire fake per-playlist overflow controls. The dot icon, its native Aesthetic tint, ripple, context content and accessible native label should follow the current GMMP theme. Visual/runtime parity is not yet verified on-device, even though the screenshot and verified APK resources guided the implementation.

**Current experimental note, 2026-09-25:** the maintainer has now confirmed the thin outline folders, correct dark Add-picker surface, native-colored selection, visible picker FAB and two-destination multi-add on device. The proportional **30→45 px** title correction is explicitly rejected as an end-state because the injected text still looks smaller than native GMMP and would not be portable. The next implementation copies the bound native title's styled CharSequence/TextAppearance and exact runtime metrics instead. Two navigation polish items remain: avoid the brief flash of the original playlist list when opening details, and restore the originating folder when returning from playlist details. The latest attached log for this pass contains no FATAL EXCEPTION.

## 6. Documentation: GitHub and the overall GoneSmart app

The maintainer explicitly wants **both**, not one substituted for the other:

- **Developer rules and design:** update `AGENTS.md` when a standing rule changes and **this design-system document** when layout, tokens, icon geometry, sparkle semantics, options UX or brand decisions change. Keep links in `README.md` and `CONTRIBUTING.md`.
- **Public GitHub docs:** new/finished features update the README feature overview, their dedicated docs under `docs/`, `docs/FAQ.md` if applicable and **`RELEASE_NOTES.md`** for the corresponding release. Mark experimental and debug-only behavior as such; do not advertise an untested folder feature as shipped. Document option names, defaults, interdependencies, native GMMP version limits and practical behavior.
- **GoneSmart companion Help/FAQ:** the **in-app Help tab** should describe every completed publicly available feature in short, plain **English**, including when/where the feature appears in GMMP, how to enable/use it, settings dependencies, green/red/absent indicator, its distinctive GoneSmart sparkle where relevant and known limitations. Keep Help and README/FAQ factually consistent. Update Home's general **Features** overview only to name/highlight completed features; place detailed controls in Smart DJ or UI and detailed explanations in Help.
- **Code & docs in one change:** update the corresponding docs and in-app Help **in the same feature-completion work**, before calling a feature done. For purely experimental debugging, note progress in feature docs/AGENTS.md without repeatedly shipping half-working instructions into the public Help/README.
- **Proof/visual examples:** representative screenshots of at least the current native GMMP theme, one changed dynamic/accent palette and a structurally different GMMP view mode can accompany final feature docs. Screenshots are test evidence, not proof of every possible skin. Avoid user-identifying file paths, private artwork and copyrighted album art in public documentation.

## 7. Change review checklist for visual/UI features

- Mandatory shared companion button audit: verify the role, geometry, alignment, spacing, accessibility and existing consumers against section 3.0. Record device acceptance separately.

- Companion: does it still match the existing dark/lilac Material visual language, rounded cards, fixed 5-tab navigation and English-only copy? Are grouped options, short explanatory subtitles and dependencies accurately represented?
- GMMP: can users distinguish newly added GoneSmart features by a subtle shared sparkle without changing native functionality? Are translations sourced from GMMP's real currently installed resources?
- Do actual font family/size, native row height, background, text state, Aesthetic selection highlight, ripple, colors and all FAB modes follow the active GMMP theme? Does a dynamic album cover/color update work **without** a forced restart?
- Is the Now Playing green/red status badge present **only** on the genuine Auto-DJ headphones control, not on mini-player/Queue/Normal/Shuffle?
- Are the original drawer, Now Playing, playlist detail, picker and mini-player interactive? Are overlays detached safely without blocking another screen, crashing FragmentManager or leaving selection highlights stuck?
- Were GitHub docs, dedicated feature docs, in-app Help and release notes updated at the appropriate verified completion stage?
- Were related UI/logic fixes combined into a single CI-tested device build where safe, rather than producing numerous one-line APKs?

**Use the repository code to verify currently implemented details, and [AGENTS.md](../AGENTS.md) for cross-feature collaboration rules.**

**2026-09-25 interaction parity:** folder rows have the native outline icon and **no trailing arrow** after their label; the breadcrumb alone shows clickable ancestry separators. Native Files-tab quickNav style samples include the original pressed-state background where available. Swiping the breadcrumb must retain the user's horizontal offset across normal overlays/theme refreshes, while direct navigation may scroll to reveal the current folder. This interaction rule applies equally to the normal Playlists tab and Add picker.

**Breadcrumb interaction refinement (2026-09-25):** never rebuild an unchanged path row merely because the playlist list refreshed or a destination was selected. Every segment, **including the current last folder**, must have the same native touch/ripple feedback when tapped; tapping the current folder is a no-op after showing feedback. Delay ancestor navigation until the next animation frame to avoid removing the pressed-state view before its ripple renders.

**GMMP native animation parity request (2026-09-25):** when GMMP inserts a newly created playlist into its original list, it animates that addition. The GoneSmart folder browser must not make the new row appear instantaneously. Mirror the actual native RecyclerView ItemAnimator's add/move durations and default interpolation for rows inserted into the currently displayed folder; preserve the original GMMP row XML, theme and click behavior. Skip animation on first attach and folder navigation. Device-verify against GMMP's original insert animation, and inspect the runtime native animator class before claiming exact equivalence.

**Native Files quickNav timing (2026-09-25):** at first Add-picker entry the actual native Files quickNav may not yet have been instantiated. Use the measured GMMP 4.2.0 quickNav-to-native-playlist-title ratio as an interim fallback, dynamically derived from a freshly bound playlist title, and persist/replace it with the real native sample once the native Files tab is visited. An unchanged breadcrumb must not be rebuilt or invalidate a pending scroll; navigation always reveals the newest/rightmost segment. Even a two-segment breadcrumb should have Android's native short-list edge stretch when dragged past its ends.

**2026-09-26 native-mechanics requirement:** prefer *directly running* GMMP's own RecyclerView/ItemAnimator/EdgeEffectFactory rather than hand-drawn approximations. GoneSmart's path header now uses an actual AndroidX RecyclerView (matching installed GMMP 4.2.0 v1.4.0), copies the native Files-tab quickNav EdgeEffectFactory and overscroll settings once observed and retains native sampled typography/ripples. The playlist insertion path creates a separate instance of the live native playlist RecyclerView ItemAnimator's exact concrete class and runs its real animateAdd/animateMove methods on the injected native XML row views. A missing native custom constructor can trigger a logged fallback. Test on device; do not describe an untested transition as pixel-perfect.

**2026-09-26 exact native quickNav structure:** the GMMP 4.2.0 qg1 DEX alternates the original XML `rv_horiz_metadata` (full-width/native-metadata title/ripple) and `rv_horiz_separator` (native 64dp tinted chevron with 8dp padding) as separate RecyclerView items. GoneSmart now loads these host GMMP layouts directly and copies original measured list insets, sample paint, edge effects and a cloneable native quickNav ItemAnimator. True segment insert/remove operations replace a single re-bound wide row so enter/back can use RecyclerView's actual item-animation system. The previous synthetic 24dp arrow and guessed 6dp label insets are removed. This is unverified on-device until the new CI-green commit is tested.

**Automatic parity instrumentation:** the debug build observes native Files quickNav adapter change notifications and dynamically samples first-title X, real `rv_horiz_separator` width and actual font size. Once GoneSmart displays a path, it measures the same properties from its real native XML item views and emits a bounded `FOLDER QUICKNAV PARITY` comparison without logging personal folder names or paths. This reduces manual visual inspection, but CI still cannot validate touch animations on a real Android device.

**2026-09-26 corrected native sampling:** actual device logs show `qg1` attached yet the old `RecyclerView` cast returned `nativeAdapter=none`, so a supposed parity `firstX=0/0` was not a real comparison. First-title padding was then erased by applying that unbound 0px style onto genuine GMMP XML. GoneSmart now leaves native XML padding intact, samples only bound original qg1 metadata holders using a read-only classloader-aware bridge, corrects any verified small first-title X delta at scroll start, and ignores a negative X caused by ordinary horizontal scrolling. The same bridge reads GMMP's real `ItemAnimator` across AndroidX classloaders and creates a separate equivalent local `DefaultItemAnimator` with source durations if that is the original class. Other animator classes require additional source inspection; fallback remains explicit. This corrects instrumentation logic and must still be validated on device.

### 2026-09-27: Move destination visual language (maintainer-approved, device verification pending)

When the normal Playlists tab enters GoneSmart playlist MOVE destination mode, use the SAME underlying native contextual `ActionMode` top bar and back-arrow cancellation as the established Add-picker multi-selection. Its title is translated `Move/Verschieben` through `GoneSmartGmmpStrings.kt` because GMMP 4.2.0 contains no such native string. The separate confirm is a newly created instance of GMMP's own native `AestheticFab`, not an Android Button/approximate rounded rectangle. It uses the SAME `PlaylistConfirmDrawable` checkmark from GoneSmart's existing multi-selection (and the same lilac sparkle overlay). **Clicking it moves the selection into the currently displayed physical folder.** Both contextual top bar and FAB use GMMP's actual picker FAB's `!mainColorAccent` dynamic observable, not the ordinary `colorAccent` or a snapshot of the album art. The FAB is positioned above the true visible original list/miniplayer boundary. Native contextual back restores the previous playlist folder without moving any files. These exact runtime visual/lifecycle changes still require real-device confirmation.

### 2026-09-27 final user-requested placement refinements (device confirmation pending)

The independent native GMMP Move AestheticFab keeps ONLY the shared pure-white confirmation checkmark; the maintainer does not want the two-star sparkle here. The purple sparkle instead belongs on the EXISTING Playlists item in GMMP's native sliding-left `AestheticNavigationView`, **ONLY** while the GoneSmart Playlist folders option is enabled. Share the unchanged `BaselineCenteredSparkleSpan` extracted from QueueFlipController's established Play Flipped 28dp purple badge; append to native actual Playlists MenuItem title without altering its click target, icon, layout or row background. Restore the precise original menu title whenever the option is disabled, and reattach after native drawer lifecycle updates.

The first visible frame of Move FAB must start ABOVE GMMP's original persistent mini-player, not jump upwards only after entering a folder. Read the original `miniPlayerWrapper`/native visible RecyclerView screen rect before showing the independent native FAB; continue remeasuring dynamically on GMMP native layout changes. A multi-playlist Move success must not display a bare `Move/Verschieben` Toast; success state already appears through native list refresh. Use zero success popups consistently for one or multiple playlist moves; genuine errors remain visible. The new single-source missing-native-string translation file stays unchanged.


### 2026-09-28: Accepted folders and localization hardening

The maintainer accepted the tested GMMP 4.2.0 folder UI on device: the original full native Playlists drawer entry retains its 28dp lilac sparkle only while folders are enabled; the independent actual AestheticFab for Move keeps the shared pure white checkmark **without** sparkle and appears above the original native mini-player on its first visible frame. Nested picker toolbar Back navigates up one folder at a time and original playlist-list content no longer flashes during initial folder overlay load. Earlier chronological notes in this document calling these details pending or showing a lilac sparkle on the Move FAB are superseded. Neither acceptance nor source-level parity is a claim about every GMMP skin.

All new injected control descriptions and GMMP-hosted error/status Toasts should use the installed host player's current localized nouns and error terms, falling back to neutral icons if a native sentence does not exist; the English-only GoneSmart Logs can retain detailed engineering explanations. The brand-new virtual Other Locations node can use a central GoneSmart host-locale translation when no installed native equivalent exists. Physical folder/playlist names are never translated. Detailed per-view/operation results: [NATIVE_GMMP_AUDIT.md](NATIVE_GMMP_AUDIT.md).


### Native multi-select tint and first-frame dialog accent — 2026-09-29

Selected playlist/folder rows inside GMMP use a 50% overlay of the player's current live selection/accent color, not a neutral `colorPrimary` slot that may resolve gray. Both normal and Smart Add-to-Playlist surfaces share this rule.

Creation-dialog input chrome must already have GMMP's current Aesthetic accent before its first visible frame. Device logs on 2026-09-29 showed that the synchronous Aesthetic `colorAccent` getter can still return a stale red value while `!mainColorAccent` is already a different live color; follow-up device evidence on 2026-09-30 showed that Material/Aesthetic can overwrite even a correct cached live color during native `show()` and later focus-state changes. Therefore creation dialogs and Playlist/Smart selection overlays use only values actually emitted by `!mainColorAccent` (including a cached last emission from an active host-surface subscription). Creation dialogs stay transparent only through native `show()` and the first accent-corrected post-show pre-draw, then reveal immediately; a lifetime pre-draw guard keeps focused underline/cursor/actions on the live accent. Do not keep alpha at zero while waiting for window focus: on the tested Samsung runtime that delayed the focus handoff and caused the native first `showSoftInput()` call to be rejected. Retry the IME once on the same native input when the dialog gains real window focus. Input normal-state chrome comes from Android's native `colorControlNormal`, never from a stale Aesthetic background-tint default.


## 2026-09-30 creation dialog focus-state parity

Folder-creation fallback dialogs reuse MaterialDialogs' native input/action views. The GMMP/Aesthetic live `!mainColorAccent` is authoritative for focused input underline, cursor, TextInputLayout stroke, and enabled action-button text for the **entire visible lifetime** of the dialog. A bounded first-frame or N-draw correction is insufficient because Aesthetic can rewrite the focused state on a later user tap.

The Cancel action is the existing MaterialDialogs `md_button_negative` view with GMMP's current `cancel` resource text. Do not synthesize a custom button or hard-code a translation/color. Keep the library's existing negative-action listener/auto-dismiss behavior and disabled-state styling.


### Wrapped immersive viewer (v0.5.1 current contract)

The maintainer accepted the current design on 2026-12-06. The setup has a 170 dp width-aware preview of the selected intro artwork, Standard/Parody category tabs and gradient swatches. The immersive story uses the current theme's full-window artwork, proportional safe-area text and segmented progress. First-entry onboarding is a translucent scrim with plain white swipe instructions; a tap starts the story. Swipe left advances and swipe right returns; no automatic advancement, edge-tap navigation, separate Next, Close or Save button. The shared primary Share action appears only after reveal. Android Back exits. Exports are 1080 × 1920 static final artwork without viewer chrome.

Top 5 genre starts visible in each session and can be toggled directly or via the top-right hint; its standalone page stays present. Standard has 12 pages plus optional Music Age; Parody has one additional offline-joke page. All three Parody identities use original geometry and typography, not brand logos. Not Apple Music summary uses two content-aligned glass panels; Music Age uses a single content-aligned panel with no crossing ribbon.

Music Age is left-aligned like other statistics; exactly one small free-standing era symbol sits to the right of the age and fades in. No boxed icon, media timeline, cover or morph. The main age remains the focal point. All seven themes share this layout and final export. See [GMMP_WRAPPED.md](GMMP_WRAPPED.md) and [GMMP_WRAPPED_HISTORY.md](GMMP_WRAPPED_HISTORY.md) for current behavior and superseded designs respectively. Full device/font-scale and accessibility verification remains separate from the maintainer's accepted visual baseline.

### History navigation

Keep history, batch browsing and search in one full-screen tool. Keep the query and field control visible above the list. Use the same row styling for browsing and searching, text and color for status, and a separate confirmation for writes. Back clears filters before leaving a batch.

### Companion dialogs

Use `CompanionDialogBuilder` for all companion AppCompat alerts, including those created before `show()`. Use one dark SURFACE window with a single outer radius, theme margins, 24 dp inset hairlines and wrapping text. Keep list rows flat and at least 48 dp high. Draw inset separators only between adjacent menu or dialog list entries. Never draw a line above the first or below the last entry, including in bottom padding, above actions or during overscroll. Empty and single-item lists have no separators. Use the shared dialog divider for action menus, choice lists and adapter-backed lists. Check wrapped labels and scroll to both ends. Use the shared history rows with trailing chevrons for drill-down lists, text plus color for states and standard selection controls for choices. No tiled rounded cards against gray dialog chrome. Preserve Back, Cancel, keyboard focus, disabled controls and long labels. Check compact screens and large font sizes. Full-screen tools and stories keep their own layout. System pickers and GMMP-owned dialogs keep their host theme.

## Smart DJ sources

Keep local guidance in the online section heading. Use the existing detail arrow and toolbar back action for Local Audio and source tests. Keep folder access inside Local Audio, show readiness in text and place Custom sliders beside their source. Use compact period selectors in statistics and separate retry and reset actions.
