# GoneSmart 0.5.0 stable release-preparation audit — 2026-11-29

## Scope and evidence

Maintainer accepted device baseline `c7fde9eb91bf1013a50509aab7b8cddd7f066eb3` (Build #1547: unit tests, debug APK, unsigned release smoke, artifact upload). Minor first-folder appearance mismatch explicitly accepted; no further animation redesign. Source review of the release delta (125 commits ahead of common integration base) against AGENTS.md, FEATURE_AUDIT_CHECKLIST.md, GMMP_COMPATIBILITY_PLAYBOOK.md, I18N and previous feature evidence. Includes v0.5.0-rc.1 features plus subsequent fixes. Private original GMMP 4.2.1 APK resource inventory: 77 locale codes. No proprietary APK/source bundled. This is source/contract and existing device-evidence review, not a fresh exhaustive device matrix or certification of future versions.

## Feature and contract review

| Area | Current native boundary / verification | Remaining limitation |
| --- | --- | --- |
| Smart Auto-DJ / providers / matching | Native qr.z selection/refill and local GMMP library; semantic Room/Cursor readers cached, background pool, bounded rescue and weights, single-flight coalescing with 10 s fail-closed join, zero-match fallback distinct from partial smart coverage. Preserve accepted provider/queue behavior. | Cold cache/network can still wait; no blanket zero-latency claim. Renamed refill/mutation boundaries require native evidence. |
| Track Auto-DJ | Exact selected target and native Play, verified seed/session/queue, asynchronous native file refill and natural next-source setter correlation; bounded optional recovery only after native append. | Exact player/next-source alias and predecoder races are version-sensitive. Not all device/codec/EOF/headset permutations re-tested. |
| Flip / Play flipped | Original native menu/play/queue writer; unique Current and postconditions, ambiguity blocked. | Unknown writer/playlist source must be proved again, not guessed. |
| Playlist / Smart Playlist folders | Real native model and holder correlation, cached runtime bindings, shared bounded first-frame masking and native projection; native resource QuickNav and ordinary DiffUtil with layout/scroll ownership. | GoneSmart-specific hidden root appearance accepted; other themes/devices not independently exercised. Smart legacy aliases remain version-specific. |
| Creation, move, deletion | Original GMMP creation shell/worker/scan and verified file/index postconditions; private recoverable move staging, no direct SQL writes. Main/picker creation exact typed callback chain; native overflow checked on user action. | 4.2.0/4.2.1 callback/worker aliases are not arbitrary future-version discovery. Unknown/ambiguous mutation fails closed. |
| Multi-add / multi-selection | Original native actions and exact localized success Toast identity; one aggregate result, native theme. Shared dynamic FAB resolver replaces obsolete oy0 path. | Combined native grammar/RTL and the small palette cleanup require ordinary device confirmation. |
| Playlist Link | Native parser/evaluator and serializer, semantic source ID/URI mapping and neutral persisted fallback; disabled module remains native-readable. | New native rule ABI requires revalidation. |
| Bluetooth Audio Profiles | Accepted normalized device identity, Standard restoration, protected active profile, EQ layout/field contracts; saved-route tombstones and native read/apply. | 4.2.1 EQ table and Android route selection remain device/version-sensitive; existing explicit observation receiver IPC limitation documented. |
| Diagnostics / companion | Explicit permission/root consent, fixed scoped commands, UID filter, bounded files and timeline, notification/Stop; no automatic log sharing. | OEM/Android log retention and permissions vary; exported files can contain personal metadata. |

## Audit changes

- Localization: 77 actual 4.2.1 resource languages, including Filipino (`fil`) routed to existing `tl` for all central fallback tables. Full coverage regression; no new custom GMMP phrases. Companion and pure GoneSmart notices remain English. Native-language grammar/RTL not fully verified.
- Compatibility: one shared verified dynamic Aesthetic resolver for picker FAB, shape-only self-test corrected to match actual qy0.i; preserve exact fast paths when semantic mutation proof cannot be generalized. Do not infer unknown R8 writer identity from shape alone.
- Performance: verified menu capture cached per attachment, still reconciles live overflow before original menu presentation; no repeating hierarchy discovery for known attachment. Deep compatibility inventories remain disabled, existing bounded caches/single-flight kept. No new scan/poll or provider calls. No new risky queue/animation changes.
- Logging: existing 400-line event store, categories, deduplication, Copy/Clear reviewed; UID-filtered capture and Stop process publication hardened; Help points to Debug Capture, docs include GoneSmartDiagnostics. Existing detailed Logcat can contain personal metadata. No new category or routine companion event.
- Hygiene: remove stale duplicate dynamic FAB resolver/probe alias; no temporary branch, helper workflow, proprietary resource dump or signing secret. Accepted version remains 4.2.1; LSPatch experimental and maintainer-untested.
- Docs: version 0.5.0 / versionCode 49; short end-user release notes and forum copy, README, roadmap, feature completion and I18N/Logs/compatibility notes refreshed. GMMP Wrapped is exploration only. Nonconflicting current main screenshots, original forum logo, download-count badge and automation integrated into feature branch without replacing main history.

## Release gates

- Device acceptance of base UI and existing combined behavior: maintainer confirmed, remaining limitations documented. Small audit changes compile/test and should receive normal-use confirmation, not an exhaustive new device campaign.
- Exact-head normal Build: required after this commit (generated forum copy, JVM, debug, unsigned release smoke, artifact). Record actual workflow result on PR; do not infer success from previous head.
- Review feature → main PR; exact merged-main Build green; signed Release APK workflow from main; verify tag v0.5.0 and signed APK + generated forum assets. Release preparation does not create a tag or a public signed release.
