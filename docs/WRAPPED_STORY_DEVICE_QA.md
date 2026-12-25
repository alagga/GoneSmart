# GMMP Wrapped — v0.5.1 device acceptance

The maintainer explicitly accepted the current Wrapped feature and design on 2026-12-06, with screenshots showing Music Age, total plays, intro, and the Standard/Parody picker previews. This is device acceptance of the supplied feature experience, not a fresh exhaustive matrix of every period, theme, font scale, or Android device.

## Current checklist

- QoL opens Wrapped; the setup preview is 170 dp and the selected Standard/Parody design persists.
- All-time, available months and years; incomplete periods carry an explicit warning and actual snapshot dates.
- First-entry overlay explains swipe gestures; tap to begin. Swipe left/right advances/revisits; no automatic advance, no edge-tap navigation, no separate Save or Close controls. Android Back exits the viewer.
- After reveal, Share uses the native share sheet with the final 1080 × 1920 image, without viewer chrome.
- Top-five summary genre visibility is interactive; standalone genre slide remains independent.
- Music Age, if available, uses one unframed era-specific symbol to the right of the left-aligned age. No album cover or morph.
- Check long names, narrow screens and font scaling; do not infer native share-target availability from host tests.
- Require the normal Build on the exact feature head and merged main head before signed publication.

See [GMMP_WRAPPED.md](GMMP_WRAPPED.md) and [DESIGN_SYSTEM.md](DESIGN_SYSTEM.md).

## Android 13 device evidence — 2026-12-07

The maintainer's exported Logcat from integration Build #1786 (`f760195d5c64`, version 0.5.0) records two successful authenticated fallback status transactions after GMMP restarts, at 23:31:17 and 23:31:28: provider unavailable, Binder handle received, Binder status accepted. Existing Wrapped stories work as before. No new BEGIN/APPEND/FINISH commit was recorded: the same-month snapshot was already available. Full new snapshot storage remains to be verified at the next genuine capture; existing baselines must not be deleted to force it. The isolated 0.5.1 candidate is based on current main plus these authenticated transfer files, not on the integration app containing other experimental features.
