# Local Audio Similarity • design proposal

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
