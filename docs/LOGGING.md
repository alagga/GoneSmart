# GoneSmart runtime logging contract

The companion app's **Logs** tab is a high-level activity feed, not a
mirror of Android Logcat. It covers every independently enabled feature
without confusing UI activity with Smart DJ health.

## Categories and event boundaries

| Category | High-level event examples | Report at |
| --- | --- | --- |
| `[System]` | Module loaded with its real installed version; enabled feature hooks ready | Startup / readiness |
| `[Smart DJ]` | Recommendation selection, offline/native fallback, rating fallback, stopped | Existing Auto-DJ runtime-state updates |
| `[UI]` | Playlist/Smart-Playlist folder, grouping, multi-selection and Playlist Link toggles; Flip / Track Auto-DJ toggles | Actual setting changes only |
| `[Playlists]` | Native multi-add batch completed with confirmed success count, partial completion, no confirmed success or no accepted destinations | Native result callback / terminal dispatch |
| `[Flip]` | Existing queue fully reversed and verified; Playlist/Smart Playlist fully reversed and verified; native failure or rollback result | After verified outcome, never on speculative invocation |
| `[Track Mix]` | Selected song started, new Auto-DJ queue verified, initial fill incomplete or native action failed | Only after playback/queue verification or an explicit failure |
| `[Wrapped]` | Successfully stored local listening snapshot | After acknowledged snapshot commit only; no per-track events |
| `[System]` | Module/feature readiness such as Playlist Link availability | Successful hook/binding readiness, not repeated UI inflation |

**Companion-language rule:** Internal event category `[Track Mix]` remains stable for stored records, but the English-only GoneSmart companion app displays **Track Auto-DJ** in its Logs labels and Help. GMMP context menus continue using native localized resources.

**Status isolation:** `GoneSmartRuntimeReporter.report()` continues to
update the Home tab's Smart DJ readiness and fallback state.
`reportEvent(category, message)` uses an **event-only** broadcast. The
companion receiver appends it to the log without overwriting the Home
runtime status. UI and Flip features work independently of Smart DJ.

**Multiple playlist additions:** One native-confirmed [Playlists] summary
event and one combined GMMP-localized Toast per multi-destination transaction.
Identify original per-destination success Toast objects at construction time
using the exact installed-GMMP localized string, then suppress only those
identities at display time. This also covers GMMP's asynchronously posted
Toast.show() calls, without suppressing unrelated Toasts or ordinary
single-destination operations.

**Avoid duplicate success reports:** Mark an event as complete only after
native callbacks/queue verification confirm the actual result. An initial
Flip click, playlist dispatch and successful reverse are different stages.
Don't add repeated menu inflation, individual track IDs, full playlist
paths or internal reflective class names to the user-facing log.
Use `GoneSmart`, `GoneSmartCompat`, `GoneSmartPlaylist`, `GoneSmartSmartFolders`,
`GoneSmartPlaylistBridge`, `GoneSmartFlip`, `GoneSmartTrackMix`,
`GoneSmartAudioProfiles`, `GoneSmartAudioApply`, `GoneSmartWrapped` or `GoneSmartDiagnostics` in Android Logcat for those details.
`GoneSmartAudioProbe` is development-only and is not a normal support filter.

**Summary counters:** the Logs header counts **Smart DJ**, **Playlists**, **Flip**, **Track Auto-DJ**, **UI**, **System**, and **Wrapped** separately. Only legacy/unknown categories remain under **Other**. Stored category name `[Track Mix]` remains stable for backwards compatibility; the companion renders it as **Track Auto-DJ**.

**Playlist Link:** the user-facing log records high-level System readiness while enabled and one `[UI]` event when its companion switch changes. Detailed Bridge evaluation belongs in Logcat under `GoneSmartPlaylistBridge`; no playlist name, source path or track content is needed in Companion Logs. Internal path diagnostics use privacy-safe hash/extension/length output.

**Audio Profiles:** normal route/profile application is event-driven and uses detailed Logcat rather than adding a companion-history row for every output or band mutation. Support diagnostics use `GoneSmartAudioProfiles` and `GoneSmartAudioApply`; only a future user-relevant terminal failure/state category should be promoted into the persistent event timeline.

**Storage:** `GoneSmartEventStore` retains the most recent 400
timestamped lines in the companion application's existing
`gonesmart_runtime` preferences. Existing legacy lines are retained
as-is until they age out or the user clears the log. Copy exports all
current lines. The Logs tab shows category totals and puts uncategorized or unknown lines in **Other**.

**Wrapped:** successful snapshot storage creates one event-only [Wrapped] entry per committed snapshot (normally monthly; a metadata repair can also commit). Detailed collection, transport, availability and year-coverage diagnostics use GoneSmartWrapped. Failures are in Logcat, not per-track history. The existing UID-filtered Debug Capture includes these messages; the Home Smart DJ status remains independent.

## On-device detailed diagnostics (opt-in)

The companion **Logs → Debug Capture** section now offers:

- **Save available Logcat (up to 5 min):** requests the previous five minutes from the Android Logcat ring buffers, but exports only matching messages still present. `capture-info.txt` records the requested start, first/last actual captured timestamps, line count and safety truncation. The ZIP also includes `gonesmart-companion-events.txt` from the separately retained Logs history (up to 400 entries, potentially older than five minutes). An empty but successful Logcat read remains explicit rather than discarding the useful companion events. Android may already have overwritten the requested time window; use continuous recording for intermittent playback bugs.
- **Start recording / Stop recording:** starts an explicitly opted-in, visible foreground diagnostic service. Its logcat stream is filtered to the two Linux UIDs, and it rotates four 1.5 MB files under app-private storage (approximately 6 MB maximum). This remains enabled across GMMP restarts while Android allows the service to run (subject to Android 13+ access restrictions described below). It is not enabled automatically on app installation or boot.
- **Share recorded log:** exports the retained segments as a ZIP through a narrowly scoped FileProvider. Cache exports are limited to the five newest ZIPs.
- **Check current buffer sizes:** makes a single, read-only `logcat -b main,system,crash -g` query on demand and shows the reported capacities. It does not start a service, collect other apps' messages or change Android settings. The same readout is included in a five-minute snapshot's `capture-info.txt` when available, to help diagnose unexpectedly short coverage.
- **Increase main buffer to 8 MiB / Restore previous main buffer size:** an optional root-only control, separate from root-based reading and from continuous recording. Before increasing, the app reads the live original main buffer size and shows a second confirmation with the extra RAM capacity and system-wide scope. Only `main` is changed, via a bounded `logcat -b main -G SIZE` command. The original value is persisted before mutation so it can be restored through the same UI; restore verifies that `main` still matches the actual value GoneSmart last applied rather than overwriting a buffer that an external setting changed. A pre-existing buffer of at least 8 MiB is left untouched. Android/OEM behavior and reboots can reset the setting. No increase is automatic on launch, capture, reboot or permission grant; this affects future retention only and never guarantees a five-minute Logcat history.
- **OEM-clamped buffer sizes and old-build restore:** some devices report a smaller capacity than the 8 MiB requested, such as 5 MiB. The actual post-write readback is now saved separately from the original capacity and treated as a successful increase when it genuinely grew; subsequent restores verify that *actual applied* value, not the 8 MiB request. For users who already increased the buffer on a prior build, the original size is saved but the accepted size was not. In that legacy case, the companion displays both current and original sizes, warns that an external change cannot be distinguished, and requires a specific restore confirmation. It also checks that the current value has not changed between the dialog and the command. No background reset or change is performed automatically.
- **Copy:** still copies only the concise persistent event history, independent of detailed Logcat collection.

Android does not normally allow an ordinary app to read GMMP's logs. GoneSmart exposes three explicit setup choices when READ_LOGS is absent:

1. **Grant via root:** after a confirmation explaining the privileged operations, the companion asks Magisk/SuperSU to run a fixed, scoped `pm grant io.github.alagga.gonesmart android.permission.READ_LOGS` command, verifies that `id -u` returned root UID 0, and confirms the permission was actually granted. No privileged work is run until the user chooses this option. It also opts into a **root-backed Logcat reader** on later explicitly requested snapshot/recording operations; those processes still filter to GMMP and GoneSmart UIDs. The Logs tab offers **Disable root diagnostics** (stopping an active recording first), which resets this capture backend preference but does not revoke the Android permission or Magisk grant. Any user-adjusted `main` buffer remains unchanged until explicitly restored or reset by Android, even if root diagnostics are disabled.
2. **Without root, without a computer:** Android 11+ users can start **Shizuku** with Android developer settings' Wireless debugging and run the in-app copied local shell command via **aShell** with Shizuku permission. A normal app cannot perform this privileged grant itself. Shizuku setup: https://shizuku.rikka.app/guide/setup/.
3. **ADB via computer:** copy/run `adb shell pm grant io.github.alagga.gonesmart android.permission.READ_LOGS`.

To revoke Android's actual permission: `adb shell pm revoke io.github.alagga.gonesmart android.permission.READ_LOGS` (or use an equivalent user-authorized elevated shell). Disabling the root recorder in GoneSmart does **not** revoke the Android permission, and revoking the Android permission does **not** revoke Magisk's broader superuser policy: those are separate controls.

**Android 13+ caveat:** A normal `READ_LOGS` app can be asked by Android to approve access temporarily while foregrounded, and background accesses can be denied even with the development permission. Therefore long-running `READ_LOGS` captures without root are **best-effort only**, despite the foreground-service notification; the continuous mode is reliable across GMMP restarts only to the extent Android keeps its access. Explicitly opted-in root capture bypasses this app-process restriction by running narrowly filtered `logcat` as root. Neither option is guaranteed on modified/OEM ROMs until on-device tests.

The system-wide log reading capability is powerful; even though GoneSmart restricts captured output to GMMP and GoneSmart UIDs, the resulting logs and separately retained companion events may contain song names, local paths or other personal information. Users must review exported files before distributing them. No logs are sent automatically. If permission or logcat command execution fails, diagnostics fail with a user-facing explanation; an empty successful read is explicitly labeled rather than mistaken for a useful GMMP trace. This is a device-test-pending RC diagnostic tool, not a regression-tested alternative to full `adb logcat` capture on every Android ROM.

**2026-10-28 RC follow-up / duplicate-track triage:** A snapshot exported at 15:29:01 from `094a2df` contained only approximately 15:28:48–15:29:01, with no Auto-DJ/refill messages; the root/UID filter had executed but could not recover earlier matching events. The capture now states actual timestamps, bundles the companion timeline and warns about retention. The Auto-DJ hook also guards against two native selection list slots sharing one mutable object, and a verified post-refill duplicate Track ID is reported with queue-entry identities/positions and its Smart/native-fallback origin. This is a defensive fix and diagnostic improvement; without a runtime trace of the failing refill, the source of the reported occurrence remains unproven. No new GMMP-facing text or translations required.

**Logcat buffer control follow-up:** Device sizes cannot be inferred from a ZIP alone; the new on-demand inspect control makes the actual main/system/crash capacities visible before the user considers changing anything. The companion UI requires an explicit second confirmation before increasing `main` and preserves the exact prior capacity for restoration. The feature adds no runtime hook, scheduled polling or always-on recording. On-device testing of Samsung/Magisk permission prompts, OEM `-G` behavior and restore after a reboot is still required before calling this diagnostic path device-accepted. Companion-only English text; no GMMP translations required.

## Regression checklist for any new feature

1. Identify an unambiguous category in `GoneSmartRuntimeContract`.
2. Report exactly one terminal success or failure event per user action,
   with useful aggregate counts but no personal track/file metadata.
3. Do not replace Smart DJ status from a UI-only action.
4. Check that the latest events and category totals appear on the
   companion Logs tab, and that **Copy** preserves those entries.
5. Keep internal diagnostics in Logcat; don't flood the companion log
   with repeated menu openings, individual recommendation candidates
   or infrastructure callbacks. Temporary reverse-engineering probes
   should be removed after their native boundary is accepted unless they
   remain a bounded compatibility diagnostic with a documented purpose.
6. Update unit tests for `GoneSmartLogSummary`, and perform the relevant
   Android device smoke test before release.
7. After compatibility acceptance, a successful structural binding/mapping is
   logged at most once per stable runtime shape. Do not key success diagnostics
   by changing queue size/current position or recreate their de-duplication set
   per reader instance. New/ambiguous/failing runtime shapes may still emit the
   bounded rich diagnostics needed for the next compatibility investigation.

The Flip-specific native queue/order checks and on-device results are
documented in [QUEUE_FLIP_TESTING.md](QUEUE_FLIP_TESTING.md).

## Android Logcat main-buffer recovery

Android can restore a manually enlarged Logcat ring buffer to its saved
original size after reboot. GoneSmart now presents separate **Increase**
and **Restore** buttons. When Android reports exactly the original size,
the prior restore record is stale: GoneSmart may clear that record after
read-only verification and offer a new explicitly confirmed Increase.
If Android instead reports any other size, GoneSmart preserves its
restore state and refuses to overwrite an external change. Inspecting
the buffer never resizes it; the system-wide Increase/Restore operations
still require an opt-in root grant and separate confirmation.


## 2026-11-17 multi-add result confirmation after GMMP 4.2.1 remap

The 17:18 user log showed two accepted native destination clicks but
`sourceCount=0` because the old picker constructor was unavailable.
The revised multi-add path observes the installed GMMP's **localized native
Toast** as the only per-destination success receipt when the completion
callback cannot be proven, and coalesces exactly the verified results.
If no uniquely matching native text is observable, original GMMP toasts are
not swallowed and no speculative success event is appended. This retains the
existing `[Playlists]` category, existing `GoneSmartPlaylist` Logcat tag,
one terminal aggregate event and single native-locale toast; **no new
GMMP-facing translations required**. No new capture category, filter-help
entry or retained event-format migration is needed. Device verification of
the asynchronous callback/toast ordering is still required.

**2026-11-17 native Playlist page regression:** An accepted GMMP 4.2.1 log demonstrated that the old `jd(mode=4)` callback constructor was no longer available. The `j83` close guard now installs independently so one multi-add does not trigger multiple native Back transitions and lose Playlist toolbar state. Companion `[Playlists]` keeps one terminal result based on actual native Toast evidence, with the existing `GoneSmartPlaylist` Logcat tag. The folder UI no longer attempts to inspect unrelated `trackListRecyclerView` adapters. No Logs-tab count, Copy/Clear, Help/filter, persistence or new GMMP text change is required; device confirmation is still pending.

## 0.5.0 stable release audit

The existing 400-entry timeline, Copy/Clear, category separation and event-only reporting remain unchanged. The diagnostic service is explicitly started and stopped by the user, uses UID-filtered capture with bounded storage, and keeps root consent and trace files out of backup. Help now directs users to the actual Logs → Debug Capture UI rather than a removed filter hint. Deep compatibility inventories remain disabled. No listening-history collection was added. Device-specific log permissions/retention remain limitations. Exported ZIPs may include private song names and paths; review before sharing.

### Device-test follow-up

GMMP provider visibility can prevent content-resolver calls to the companion on Android 13. Detailed Match History now uses an explicit ordered broadcast to the existing companion receiver with a private framework-distributed capability, opt-in rechecked before disk append, bounded background work, and a success result only after persistence. The audio provider stays independent. Export requires a recorded batch. The Logs page updates changed text only and no longer focuses the embedded log text; the Copy action remains available. No additional runtime hooks, background service, log tags or GMMP-facing translations. Device export and scroll validation pending.
