# Local Audio Similarity • integration beta

## Running a device test

Open GMMP and tap the Local Audio row in Smart DJ. The row shows readiness and a trailing chevron. On the detail page, Use Local Audio controls recommendations independently of model download and indexing. The Scan page shows Discogs-EffNet installation and index status. Folders lists suggested grants by volume and checks one sample for each saved grant. Confirm access in Android. Run Test 200 or Full scan. Auto-scan requests daily updates via WorkManager after model installation. GMMP must be running to answer the catalog request. Updates can be deferred by Android.

Each complete nonempty GMMP catalog sync removes absent paths on mounted volumes from the private index and failure list. Incomplete catalogs and unavailable volumes are protected. Removed files must disappear from GMMP first. Storage pages are reused by SQLite. Only the explicit Delete operation removes the model.

Smart DJ → Test recommendation sources loads the catalog and compares one song with the current source mix or a single source. The direct audio test uses cosine similarity. Other previews rank direct contributions after local matching, before queue-specific rescue and playback filters. Online sources require consent. Tests do not enqueue tracks, learn listening edges or train adaptive weights. Verify source switching, Back navigation, unavailable seeds and cooldowns. Test on a removable card both mounted and absent.

## Implementation and limits

* The companion downloads the [unmodified MTG model](https://essentia.upf.edu/models/feature-extractors/discogs-effnet/discogs-effnet-bsdynamic-1.onnx) on explicit scan, pins its SHA-256, and uses ONNX Runtime Android. The model is separate from the MIT app. See [credits](../CREDITS.md). No model, song or embedding upload. Audio access uses persisted read-only grants for selected local storage trees or direct read-only file descriptors when permitted. No folder enumeration is performed. A valid GMMP path and readable file metadata do not guarantee read access. The decoder receives an open descriptor rather than a path. The private failure list distinguishes access issues, decode errors and changing files.
* MediaExtractor and MediaCodec decode up to three 2.064 s mono clips around 25%, 50%, 75%. Short songs use one center clip. Windowed sinc resampling to 16 kHz, Hann windows of 512 samples at hop 256, 96 Slaney mel bands and log compression give 128 × 96 patches. Normalize each 1280-dimensional embedding and quantize the sum with a per-track scale. Cosine comparison cancels that scale. The SQLite database stores one 1280-byte vector, norm, path and change stamp per song.
* WorkManager runs bounded chunks and closes each inference session. All scans support battery power and simultaneous playback. At Android thermal level 3 (severe throttling), both scans continue with 100–2000 ms of rest between processed songs, proportional to the elapsed work. A session started at level 3 uses one inference thread. The pacing responds to changes between songs, and the thread count is fixed for the current session. Reported milliseconds per song include rest time. At level 4 (critical) and above both scans pause and automatically retry. Android may defer scheduled work. Pause checks occur between songs. Counters and a cursor span continuations. Changed stamps trigger decoding. New vectors store a digest of the decoded clips to skip inference after metadata changes. Legacy rows keep their vectors and acquire a digest on first reanalysis. A GMMP scan takes a read-only snapshot of local paths, artist, title and IDs over the existing authenticated library transport. The companion reads the files with its own music permission. Each chunk reuses the same private snapshot. Finish tag operations first. The worker checks size and modification time around decoding and skips changing files. Rerun after file sync. Catalog reconciliation happens before file decoding. The preview and counts are restricted to the GMMP snapshot even if older index rows are still stored.
* The companion performs exact top-40 cosine searches for up to three seeds in one pass. No model loads during queries. Only the authenticated explicit transport exchanges paths and scores with GMMP. The recommendation worker waits at most 3000 ms for a reply. Unavailable seeds are skipped. The GMMP library and existing exclusions remain authoritative. Matching currently requires compatible local paths. The source starts at 0.70 with adaptive Smart weighting or a Custom slider.
* Host validation with a synthetic signal compared Kotlin mel processing against Essentia TensorflowInputMusiCNN and the actual ONNX model. Maximum absolute mel difference was below 0.00005 and cosine similarity after quantization exceeded 0.9998. Device latency, energy use and musical quality still require testing.

## Original design and future experiments

The following describes the initial proposal. The implementation and limits above take precedence.


## User experience

Add an optional fifth on-device source. A track with unfamiliar credits can still match the energy, rhythm and timbre of a queue anchor. Keep Local Metadata for artist and production credits and Local Listening for deliberate choices. Audio works at cold start without a listening history. No inference, model assets or scan are included in this build.

Start with a standalone benchmark in the companion. Offer a separate model download only after verifying redistribution rights for the weights, preprocessing, runtime and training-data terms. Show size, version, license and download origin. Pin the model hash in the app. No track identifiers, audio, vectors or usage statistics leave the phone. Explain how to delete model and index separately. Access audio through user-granted local media access. Report inaccessible tracks and skip them. Never use GMMP playback hooks as a decoder.

## First experiment

1. Compare a compact music embedding encoder on CPU with a simple spectral and tempo baseline. Require an offline mobile runtime, reproducible preprocessing, a stable output and a documented license. Test quantized inference against floating point on the same tracks before choosing a variant.
2. Select 200 local tracks across genres, decades, formats and lengths. Include edits, live versions, remixes, intros, long DJ mixes, quiet tracks and tracks with missing tags. Test one middle excerpt against three 8-second excerpts around 25%, 50% and 75%. Adapt to short recordings, skip silence, normalize each vector, average and normalize again. Match the encoder's actual sample rate, channels and input shape.
3. On the S20 FE measure cold start, decoder time, inference time, median and p95 seconds per song, peak memory, battery and thermal throttling over at least 30 minutes. Test playing music during a scan. Test on battery and while charging. Pause for critical heat or a user request. Resume from the last committed track. Provide progress and cancellation.
4. Calculate full scan time from measured average seconds per song including decoding. For 18,862 songs, hypothetical rates of 0.25, 1 and 3 seconds per song imply about 1 h 19 min, 5 h 14 min and 15 h 43 min of active scanning. These are scenarios, not measurements. A 256-dimensional float32 matrix needs 18.42 MiB before metadata and database overhead. Int8 would use 4.60 MiB plus scales. Model size and working memory are additional.

## Storage and serving

Store versioned vectors in private companion storage. Associate GMMP track identity with a fingerprint of audio payload and model/preprocessor version. Track path, file size and modification date as hints. Skip re-inference after ID3 changes if the audio payload still matches. For unsupported containers verify again or invalidate conservatively. Handle moved files, reused IDs, removals and model upgrades. Publish only validated, atomic snapshots. Never write into GMMP's library.

First benchmark an exact cosine scan over normalized vectors. A 256-dimensional scan over 18,862 rows takes about 4.83 million component comparisons per seed. Measure latency before considering approximate indexing. Run searches in the companion off the playback thread and send only a short list of IDs, scores and index revision via a permission-checked, authenticated, bounded request. Validate the requesting GMMP identity and map IDs back to the current library. On timeout, mismatched revision, revoked consent or incomplete index continue with existing sources. No model load during playback.

## Acceptance and rollout

Compare current ranking against audio-only and blended results on the same 50 held-out seeds. Review blind top-10 pairs, same-artist concentration, unique relevant finds, latency and availability. Separate playlist and artist leakage from real gains by including unseen artists. Record skip reasons separately from verified queue insertions. Neither a test skip nor a queue insertion proves enjoyment.

Only integrate if listening quality improves and playback remains stable. Start disabled with conservative weight, independent statistics and a Custom slider. Respect exclusions, ratings, version deduplication and variety. An unindexed seed is unavailable, never a negative learning sample. No automatic download, cloud fallback or on-device training.
