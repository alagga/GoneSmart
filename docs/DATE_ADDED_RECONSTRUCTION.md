# Date Added Reconstruction (development only)

Excluded from the corrected v0.6.0 release. The following notes describe the prototype on the integration branch. Do not ship it without explicit maintainer approval.

User-initiated discovery and preview share the library foreground notification and cooperative controls. Finish GMMP delivery before pausing detection. Resume interrupted discovery on reopening. Preview remains read-only. Report export waits for the activity to resume before opening the share sheet.

See [the durable implementation contract and checklist](LIBRARY_MAINTENANCE_HANDOFF.md) for the maintainer's complete scope, personal chronology preference, evidence priority, planned native mutation and undo gates.

Read-only QoL preview, limited to the earliest dense GMMP date-added cohort: at least 30 valid dates, no gap over 15 minutes, maximum 24 hours from the first date. This is a conservative heuristic, not proof of an initial import; later groups are not considered, and ambiguous/sparse earliest cohorts fail closed. A later import within the same dense interval cannot be distinguished from the initial scan without independent evidence. No mutations are available.

Personal mode prioritizes accessible local file modification timestamps (not proven download dates), then an exact album-and-folder cohort with at least two agreeing file times within 31 days, then unambiguous year hints in album/folder names, then optional release-year fallback. Release mode uses indexed release year only, without claiming verification. Year-only estimates use January 1 in the device timezone, explicitly labelled. Candidates must precede the first import time; file/cohort hints must not precede the indexed release year if plausible. Unknown dates remain unchanged. No random date, network requests, file-time modifications, persistent logging, or extra database query; timestamp observation is limited to explicit chronology scans using the existing live GMMP reader.

Before enabling writes, prove native GMMP date-added-only writer, current track ID/path/old-date postcondition, refresh, durable pre-write journal and undo, explicit confirmation of selected initial cohort, per-track review and conflict rejection. Existing Wrapped snapshots, ratings, counts, playlists, raw tags and later added dates must remain untouched. True acquisition dates and exact recording release dates require independent evidence; indexed year is not verified. Historical backups are not yet read.

2026-11-30: dominant candidate detection and explicit confirmation added; see handoff section 9. The former earliest-only heuristic misses preserved pre-GMMP dates. Exact-folder earlier-date evidence and cancellation are preview-only.

2026-11-30 review refinement: the earliest/dominant batch is an anchor, not the only selectable group. Additional dense groups close enough to fit a 24h window with that anchor are offered with date/time and count. Only explicitly selected candidate groups are previewed; reject a combined span of 24h or more, unknown IDs and duplicates. Later independent imports are not candidates. No writes. Rotation preserves active scan and review state for the two programmatic screens.

2026-11-30: superseding detection/preview policy: find all automatically detected dense batches, with earliest qualifying batch preselected, largest annotated independently. Minimum 30 tracks and average >=30/hour, gap <=15 minutes, cohort span <24h (provisional heuristics). Explicit group selection is preview-only, not a date-range editor or write permission. Multiple selected groups retain separate reconstruction cutoffs; selected groups' original dates are excluded from historical evidence. Original import still requires user confirmation before any future mutation.

2026-11-30: candidate count minimum now scales with library size: ceil(1%), clamped 30–500 tracks, same density/gap/span checks. Earliest qualifying group remains default. For 18,848 tracks threshold is 189; prior logged batch sizes imply five qualifying groups. Threshold is provisional, not proof of original import.

2026-11-30: commercial album year alone no longer used as personal acquisition evidence. Count-based transfer and reconstruction progress; explicit Export review report includes all selected batch proposals, original indexed year and file mtime, source and batch list. No write. Device review required.

2026-12-01: report shows no pre-import mtimes among 6,171 rows. Personal collection volume year estimates use repeated indexed release-year evidence, never actual acquisition claim. Commercial folder release years no longer personal estimates; release fallback remains optional. See handoff section 18.

2026-12-01: reject placeholder 1900 in both modes, personal fallback bounded by earliest preserved library year (1980 if no anchor); explicit release chronology retains legitimate historical years. Exclude other detected bulk imports as acquisition evidence. Separate setup and full-page filtered result view shared design. No writes.

2026-12-01: whole promotional album values are excluded from same-album file-mtime grouping because they do not establish shared album identity. Individual file times and independently preserved folder evidence remain eligible. No write changes.

2026-12-01 fourth export: explicitly date-named folders shared by at least two selected tracks may contribute a validated year-only estimate (not a recovered date or verified day/month). Respect original import cutoff, release year and observed personal floor. Both result selector and filter options share ID3 color/icon styling and show counts. Device acceptance pending.
