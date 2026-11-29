# GMMP Wrapped · by GoneSmart (feature branch)

Status: **experimental, not released**. Developed from the stable v0.5.0 `main` line on
`feature/gmmp-wrapped-snapshots`. No merge, release or GMMP device acceptance yet.

## Purpose and interface

- Companion Home opens a dedicated Wrapped page, **not** a sixth bottom tab.
- All-time recap uses GMMP's latest saved **cumulative** play counters and is
  available as soon as a verified snapshot exists.
- Period picker has Last month, a calendar-month list, years, and real
  snapshot-to-snapshot intervals. Missing dates are disabled/greyed out.
- Story cards (1080 × 1920 pixels) show plays, favorite songs/artists/albums/
  genres, and **estimated** track minutes. They use original GoneSmart visual
  branding: “GMMP Wrapped · by GoneSmart”.
- Share exports exactly the rendered slide as a PNG to Android's share sheet
  (Instagram Stories and other apps may be chosen where supported).
- No fan ranking, claimed Spotify statistics, or Spotify account integration.

## Data and provenance

All observations come from GMMP's **read-only** open Room database, via the
existing semantic `GmmpReadOnlySql` bridge. The collector reads track
`playcount` and local metadata. It does not modify GMMP tables, queue, playback,
scrobbling or settings.

A process-local timer captures at the start of the next month *if GMMP remains
alive and its native read boundary is available*. On startup or a native Auto-DJ
refill, the capture retries opportunistically for a previously unseen month.
This timer does not keep the device or GMMP process awake. The stored timestamp
is always the **actual capture time**: no fabricated month-end timestamps.

A new snapshot is transferred in bounded groups of 40 tracks through a
companion ContentProvider that verifies the calling UID is GMMP, checks row
counts and sequence numbers, and writes complete results atomically into
companion-private storage. At most the first snapshot per month is retained for
historical baseline purposes; `latest.json` tracks the last successful
capture. No new Android permissions, foreground services or periodic playback
listeners are required.

Snapshots are small relative to an audio library but are proportional to its
track count; one stored record per library track per captured month. Metadata
and file paths stay in the companion's private local app storage.

## Period accuracy / unavailable cases

- **All time:** total GMMP play counter at latest capture, not plays since
  the installation of GoneSmart. No guarantee that old plays occurred this year.
- **Actual interval:** subtract matching, unambiguous track-path counters from
  the two exact snapshot timestamps. Label dates rather than pretending these
  are calendar boundaries.
- **Calendar month:** only available when both this month and next month's
  baseline were captured within 60 minutes of the month starting. A late
  baseline (e.g. 29 November) is not a full November.
- **Calendar year:** requires snapshots within the first hour of January 1
  in both adjacent years.
- **New, removed, renamed, ambiguous or reset tracks:** can't reliably be
  reconstructed from counters alone; unknown or reset tracks are excluded
  from interval deltas. All-time still reflects currently indexed library
  tracks. Library and database restoration can invalidate comparisons.
- **Estimated minutes:** summed play-count delta × total track duration.
  This is not actual listening duration and cannot account for early skips.
  Some versions may not expose a stable duration; the estimate can be low.
- No exact day-by-day replay, listening trends, top music across a deleted
  library, or retroactive reconstruction of 2026 without older snapshots.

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
  diagnostics.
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
