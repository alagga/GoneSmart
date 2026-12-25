# Smart DJ v0.6 checks

## Source review

- Companion controls and Help use English. No new GMMP menu or toast text requires a translation. Provider events go to diagnostics.
- The online heading uses the existing section style. Both modes show source switches. Check the Local Audio arrow, toolbar Back, folder status and compact statistics selectors at large font sizes on a phone.
- A disabled online source needs consent for a single preview. Verify Cancel leaves the selection unchanged and sends no request. A preview must leave queue, learned weights and provider settings intact.
- A normal Local Audio lookup checks the catalog size. A size change permits a refresh after 30 seconds. Check for the GMMP scanner callback and test a new song before the next refresh. A separate daily worker needs auto-scan and an installed model. A GMMP folder scan alone is insufficient.

## Device checks before publication

1. Open GMMP after updating. With auto-scan enabled, add a playable song to an allowed folder and wait for GMMP to finish importing. Immediately request a real Local Audio mix. Check the log for LOCAL AUDIO SCAN and confirm the song becomes available in a Local Audio test.
2. Remove that song from GMMP and sync a complete catalog. Confirm the entry disappears. Eject the SD card and check that missing storage does not erase its index.
3. Test offline playback, a one-time online preview, a paused provider and both reset actions. Check Home, Help and source statistics on a narrow screen.

Keep [release notes](RELEASE_060_DRAFT.md) and [forum copy](forum/v0.6.0-draft.bbcode) as drafts until the remaining features are ready.
