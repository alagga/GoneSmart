# Local Library recommendation source

Local Library combines album and folder evidence with a maximum, not a sum. Explicit numbered volume series are recognized within a scoped hierarchy; unrelated artists sharing generic album names and unrelated folder trees do not match solely by basename. Broad groups are down-weighted or skipped. Smart Playlists are intentionally excluded.

Smart mode starts at 0.55 (existing sources unchanged); Custom exposes the existing weight scale and source switch. All candidates enter the normal recommendation, matching, rating, duplicate and variety pipeline. No queue writers or new native hooks are introduced.

Performance: one lazy index per existing immutable library snapshot; at most 100,000 tracks, five groups per track, 160 sampled entries per group and 80 results per seed. No all-pairs matrix, file scans, timers, network calls or persistent cache. The native library reader currently discards album titles, so a narrow read-only album projection uses the existing GMMP Room/Cursor bridge and existing track/album schema once per snapshot when enabled. Missing album evidence falls back to folder-only. Disable releases the index on the next recommendation request. Runtime log: LOCAL LIBRARY AFFINITY (index hit/rebuilt, group count, signals and elapsed time).

Device acceptance pending: verify source switch/weight persistence, numbered folders with differing original album tags, same-album and offline recommendation paths, unchanged queue transitions, and cold/warm timings on a large library. Exact-head Build workflow is required before device acceptance.

Data-driven follow-up: failed parent-relative M3U references can recover an exact, unique multi-component suffix (at least three path components). No absolute-path rewriting or fuzzy filename matching. The suffix index is lazy per parsing pass. Numbered library series need distinct editions; selective folder series retain a minimum 0.60 strength. Conflicting explicit sibling series cap album-only evidence, and placeholder albums are ignored. Existing rating, duplicate, preference and queue policies remain unchanged.

Audit: no new translations required; no new GMMP-facing wording, companion log events or tags. Existing Logcat summary reports recovered relative references. No private music data is checked in. Exact-head CI and device acceptance pending.

Local playlist/library contributions carry verified GMMP song IDs, with per-ID evidence so other recordings do not inherit local membership. Mixed recommendations retain external-only metadata matching; exact ID matches still pass normal rating, duplicate, ranking and queue policies. Existing Logcat matcher summary reports known local IDs. Device acceptance pending.
