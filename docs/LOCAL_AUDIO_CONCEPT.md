# Local Audio Similarity • integration beta

## Running a device test

Open Smart DJ → Audio similarity • scan and results. Open GMMP, return to GoneSmart, select Test 200 songs and allow music access. GMMP is the only catalogue. Android music permission allows the companion to read the audio files. Wait for the example search. Check indexed count, skipped files, milliseconds per song, example neighbors and search time. The sample covers up to 200 evenly spaced music entries in GMMP ID order. Choose Scan full library while charging to include all available music. The Local Audio switch is independent of indexing and defaults to off. Enable it and start a Track Mix from an indexed song. Inspect LOCAL AUDIO diagnostics and Provider statistics. Stop scan keeps the existing index. Rerunning the scan reuses unchanged entries. Delete model and index clears both.

## Implementation and limits

* The companion downloads the [unmodified MTG model](https://essentia.upf.edu/models/feature-extractors/discogs-effnet/discogs-effnet-bsdynamic-1.onnx) on explicit scan, pins its SHA-256, and uses ONNX Runtime Android. The model is separate from the MIT app. See [credits](../CREDITS.md). No model, song or embedding upload. Device audio permission is used by the companion for local analysis.
* MediaExtractor and MediaCodec decode up to three 2.064 s mono clips around 25%, 50%, 75%. Short songs use one center clip. Windowed sinc resampling to 16 kHz, Hann windows of 512 samples at hop 256, 96 Slaney mel bands and log compression give 128 × 96 patches. Normalize each 1280-dimensional embedding and quantize the sum with a per-track scale. Cosine comparison cancels that scale. The SQLite database stores one 1280-byte vector, norm, path and change stamp per song.
* WorkManager runs bounded chunks and closes each inference session. A full scan requires charging and pauses during music playback. Test scans allow playback. At Android thermal level 3 (severe throttling), both scans continue with 100–2000 ms of rest between processed songs, proportional to the elapsed work. A session started at level 3 uses one inference thread. The pacing responds to changes between songs, and the thread count is fixed for the current session. Reported milliseconds per song include rest time. At level 4 (critical) and above both scans pause and automatically retry. Android may defer scheduled work. Pause checks occur between songs. Scan status reflects the active chunk. Current invalidation uses size and modification time. Tag edits can therefore cause reprocessing. A GMMP scan takes a read-only snapshot of local paths and IDs over the existing authenticated library transport. The companion reads the files with its own music permission. Each chunk reuses the same private snapshot. Finish tag operations first. The worker checks size and modification time around decoding and skips changing files. Rerun after file sync. A complete GMMP scan without skips prunes paths missing from both the library and storage. The preview and counts are restricted to the GMMP snapshot even if older index rows are still stored.
* The companion performs exact top-40 cosine searches for up to three seeds in one pass. No model loads during queries. Only the authenticated explicit transport exchanges paths and scores with GMMP. The recommendation worker waits at most 1200 ms for a reply. Unavailable seeds are skipped. The GMMP library and existing exclusions remain authoritative. Matching currently requires compatible local paths. The source starts at 0.70 with adaptive Smart weighting or a Custom slider.
* Host validation with a synthetic signal compared Kotlin mel processing against Essentia TensorflowInputMusiCNN and the actual ONNX model. Maximum absolute mel difference was below 0.00005 and cosine similarity after quantization exceeded 0.9998. Device latency, energy use and musical quality still require testing.

## Original design and future experiments

The following describes the initial proposal. The implementation and limits above take precedence.


## User experience

Add an optional fifth on-device source. A track with unfamiliar credits can still match the energy, rhythm and timbre of a queue anchor. Keep Local Metadata for artist and production credits and Local Listening for deliberate choices. Audio works at cold start without a listening history. No inference, model assets or scan are included in this build.

Start with a standalone benchmark in the companion. Offer a separate model download only after verifying redistribution rights for the weights, preprocessing, runtime and training-data terms. Show size, version, license and download origin. Pin the model hash in the app. No track identifiers, audio, vectors or usage statistics leave the phone. Explain how to delete model and index separately. Access audio through user-granted local media access. Report inaccessible tracks and skip them. Never use GMMP playback hooks as a decoder.

## First experiment

1. Compare a compact music embedding encoder on CPU with a simple spectral and tempo baseline. Require an offline mobile runtime, reproducible preprocessing, a stable output and a documented license. Test quantized inference against floating point on the same tracks before choosing a variant.
2. Select 200 local tracks across genres, decades, formats and lengths. Include edits, live versions, remixes, intros, long DJ mixes, quiet tracks and tracks with missing tags. Test one middle excerpt against three 8-second excerpts around 25%, 50% and 75%. Adapt to short recordings, skip silence, normalize each vector, average and normalize again. Match the encoder's actual sample rate, channels and input shape.
3. On the S20 FE measure cold start, decoder time, inference time, median and p95 seconds per song, peak memory, battery and thermal throttling over at least 30 minutes. Test playing music during a scan. Start one worker at low priority while charging and idle. Pause for playback, heat, power loss or a user request. Resume from the last committed track. Provide progress and cancellation.
4. Calculate full scan time from measured average seconds per song including decoding. For 18,862 songs, hypothetical rates of 0.25, 1 and 3 seconds per song imply about 1 h 19 min, 5 h 14 min and 15 h 43 min of active scanning. These are scenarios, not measurements. A 256-dimensional float32 matrix needs 18.42 MiB before metadata and database overhead. Int8 would use 4.60 MiB plus scales. Model size and working memory are additional.

## Storage and serving

Store versioned vectors in private companion storage. Associate GMMP track identity with a fingerprint of audio payload and model/preprocessor version. Track path, file size and modification date as hints. Skip re-inference after ID3 changes if the audio payload still matches. For unsupported containers verify again or invalidate conservatively. Handle moved files, reused IDs, removals and model upgrades. Publish only validated, atomic snapshots. Never write into GMMP's library.

First benchmark an exact cosine scan over normalized vectors. A 256-dimensional scan over 18,862 rows takes about 4.83 million component comparisons per seed. Measure latency before considering approximate indexing. Run searches in the companion off the playback thread and send only a short list of IDs, scores and index revision via a permission-checked, authenticated, bounded request. Validate the requesting GMMP identity and map IDs back to the current library. On timeout, mismatched revision, revoked consent or incomplete index continue with existing sources. No model load during playback.

## Acceptance and rollout

Compare current ranking against audio-only and blended results on the same 50 held-out seeds. Review blind top-10 pairs, same-artist concentration, unique relevant finds, latency and availability. Separate playlist and artist leakage from real gains by including unseen artists. Record skip reasons separately from verified queue insertions. Neither a test skip nor a queue insertion proves enjoyment.

Only integrate if listening quality improves and playback remains stable. Start disabled with conservative weight, independent statistics and a Custom slider. Respect exclusions, ratings, version deduplication and variety. An unindexed seed is unavailable, never a negative learning sample. No automatic download, cloud fallback or on-device training.
