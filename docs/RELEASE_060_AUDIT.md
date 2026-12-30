# GoneSmart 0.6.0 release preparation

Corrected release 0.6.0 (52), replacing build 51. Previous stable version 0.5.1 (50). Target GMMP 4.2.1, Android 8 or later. No new compatibility claim for other GMMP versions or LSPatch.

| Area | Scope | Validation |
| --- | --- | --- |
| MP3 library | Separate ID3 and genre editing, new imports, AI file exchange, backups and recovery | [Checker audit and remaining visual checks](CHECKER_AUDIT_060.md) |
| Smart DJ | Local Audio and other local sources, optional ReccoBeats, provider tests | [Device checklist](SMART_DJ_060_CHECKS.md) |
| Date Added Reconstruction | Excluded from the release, including the preview | Check compiled APK and manifest before publishing |
| Existing features | Retain Wrapped, playlist tools and audio profiles | [Previous baseline](RELEASE_051_AUDIT.md) |

## Release gates

- Use main for the signed release. The integration branch includes unreleased tools. No public release is created by a branch build. The draft mirror is retained for existing documentation links.
- Validate the exact integration commit with the normal Build workflow. A debug artifact and an unsigned smoke build are not a signed release.
- Verify update and restart on a device with the matching signing key. Never uninstall a live copy to switch signatures without safeguarding history, settings and music. Confirm the device checks above or record accepted limitations.
- After maintainer approval, merge into main preserving the current download badge, verify the new main head, then use the normal signed release workflow. Confirm tag, APK, notes and forum assets before announcing availability.
