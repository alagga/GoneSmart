# GoneSmart 0.5.1 release audit

Maintainer explicitly accepted Wrapped on 2026-12-06 and provided five screenshots. Scope: Wrapped feature branch, QoL tab, shared companion UI button polish. No ID3/genre/date-added implementation or Local Library Affinity changes. Preserve main's download badge history. GMMP 4.2.1 remains the accepted version.

- Wrapped captures read-only GMMP counters and metadata, not playback mutations. No new GMMP-facing wording, no new translations required; companion UI remains English.
- Existing capture policy, bounded transport, local snapshots and logs retained. No change to playback or recommendation hooks outside the Wrapped-specific capture code.
- Shared design factory reused for MainActivity and Audio Profiles; do not import provider settings, match history or maintenance tools from integration.
- Tests: exact feature Build, reviewed feature-to-main merge, exact main Build, signed Release APK workflow, tag and asset verification remain required. Device visual evidence is maintainer acceptance, not independent exhaustive verification.

## Final pre-publication audit — 2026-12-07

Reviewed exact main baseline f959b644c80d9bed110858275f8e63cac416afa7, including the source, manifest, current documentation, release scope and Build #1781 (all steps successful). The accepted Wrapped renderer, Music Age formula, selection, transport, capture schedule, recommendation logic and GMMP hooks are unchanged by this follow-up.

| Area | Audit outcome |
| --- | --- |
| Scope | v0.5.1 / versionCode 50 contains Wrapped, QoL navigation and shared companion design. Local Library Affinity and ID3/genre/date-added implementations remain excluded; no integration-branch wholesale merge. |
| Documentation | Current Wrapped guide consolidated; superseded iterations preserved in GMMP_WRAPPED_HISTORY.md. Six-tab design contract, architecture, FAQ, installation, roadmap, disclaimer and support documentation synchronized. Historical v0.5.0 release notes linked to its own tag. |
| UI | Accepted visual baseline and renderer unchanged; companion Help now explains Wrapped. All normal action roles remain shared. No new claim of independent font-scale, accessibility or all-device testing. |
| Diagnostics | Existing [Wrapped] success event is event-only and bounded by the existing 400-line store; failures use GoneSmartWrapped in Logcat. Add its own summary counter instead of counting it under Other. Add regression coverage and retain old constructor compatibility. |
| Localization | Companion-only English; no new GMMP-facing text, no new translations required. |
| Native compatibility | Existing read-only Room bridge; no new native writers or mutations. Capture is opportunistic, not a wall-clock guarantee; no continuous scrobbling or new foreground service. |
| Data/IPC | Provider verifies calling UID. Android 14+ broadcast fallback verifies sender UID; earlier Android lacks equivalent sender authentication, so another local app can spoof recap data or trigger a capture request. Existing limitation is explicitly documented; transport redesign is not part of this audit. Private snapshots are eligible for OS backup/device transfer under existing backup rules; no app-operated cloud upload. No backup behavior changed. |
| Screenshots / forum | 25 full images and 25 thumbnails in the tree. Release-only manifest references five new images, with no new images in the thread-start template. Build #1781 verified the generated forum copy. |
| Publication | Prior baseline Build #1781 was green; this audit changes source/help/docs and therefore requires a new exact-head Build before signed publication. No tag or release is created by the audit. |

Remaining device checks: real month/year boundaries and very large libraries, all device sizes/font scales, accessibility and sharing destinations, and Android-version-specific transport. No guarantee of exact historical listening minutes or reconstruction before the first baseline. Consider authenticated legacy transport and explicit snapshot backup policy in a separate reviewed change.

## Authenticated transfer and isolated release candidate — 2026-12-07

The previous Data/IPC limitation on legacy statistic broadcasts is superseded by the UID-checked Binder fallback. The capture-request and OS backup limitations remain. The isolated candidate retains current main (v0.5.1, versionCode 50, current docs, Help, logging, screenshots and forum copy) plus the authenticated transport files and tests, without importing integration-only features. The maintainer's Android 13 log proves rendezvous and authenticated STATUS twice; full new snapshot commit remains unverified. See [WRAPPED_TRANSFER_SECURITY.md](WRAPPED_TRANSFER_SECURITY.md). Exact-head CI is required again before merge and publication.
