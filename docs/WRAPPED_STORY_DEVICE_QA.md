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
