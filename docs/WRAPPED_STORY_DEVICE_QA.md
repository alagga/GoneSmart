# GMMP Wrapped — interactive story device acceptance

This checklist verifies user-visible behavior on a real Android phone.
It is an **acceptance checklist**, not evidence that checks already passed.
Run against the newest **exact-head successful** `integration/feature-testing`
Debug APK, never an old feature-only APK. Keep the existing ID3 Tag Checker,
Local Library Affinity and all shared companion UI roles intact.

## Story control and pacing

- Open Wrapped from QoL; the setup preview remains compact (275 dp).
- Pick a period and one of the four Standard / three Parody designs. The
  selected design is preserved in the full-screen viewer and exports.
- Open the story. Android status and navigation bars are hidden **only for
  the story window**; after Close, ordinary companion screen behavior returns.
- Watch a numeric/ranking chapter through completion. Its count-up and
  staggered text reveals finish, its progress segment fills, **and the page
  stays displayed indefinitely**; it never advances without explicit input.
- The subtle **Next ›** button appears at bottom-right only at the end of
  the reveal. Tap it to move forward. The final page offers **Done**.
- Swipe left to advance and right to revisit, including while a reveal is
  playing; incidental vertical motion must not change pages. Left/right
  screen-edge taps remain usable; long-press must not auto-advance.
- Each chapter starts its own reveal on manual navigation. The three
  original narrative bridge cards appear in order.

## Share, genre and safe-area layout

- Every chapter shows a **Share this card** control below the actual artwork.
  Sharing opens Android's native chooser and offers compatible installed
  targets (including Instagram where supported); it sends one static final
  1080x1920 PNG with the selected period/design, without viewer chrome.
- Save, accessible in the top row, writes the final image. Tapping Share or
  Save during a reveal completes that reveal rather than leaving the viewer
  paused with an invisible Next control.
- On the Top 5 card, tap the genre region or its accessible toggle control.
  The selection persists, suppresses the dedicated genre story when hidden,
  and removes genre entirely from the exported Top 5 PNG.
- Top 5 artists and songs use evenly spaced compact rank rows. Check very
  long artist/song names, large play counts, and missing genre values.
- Check all screens at small/large font scale: top progress, Close/Save,
  story artwork, genre toggle, Share/Next must not overlap. The original
  attribution and incomplete-period date disclosures remain readable.
- Use Android Back, rotate attempt (companion remains portrait), leave/reopen
  the story and return from the share chooser to check lifecycle behavior.

## Technical gate

- Exact-head GitHub Actions **Build** must pass JVM tests, debug APK,
  unsigned release smoke test and debug artifact upload **on integration**.
- Verify artifact run `head_sha` equals the current integration branch head.
- Review animations and controls on device; no automated unit test claims
  to prove visual acceptance, Instagram availability or native OEM behavior.

See `docs/GMMP_WRAPPED.md`, `docs/DESIGN_SYSTEM.md` and `AGENTS.md`.
