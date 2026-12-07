# Core ASR Lab — Beta 6.3 / C63-ASR-01

## Scope and baseline
Base checkpoint 914730a9032a85526d0c8944e337f49a88f7f71a. Telegram paused. Codex task C63-TTS-01 (issue #2) covers dynamic TTS independently; do not modify its paths. Android verification run 47763727546 must pass before taking this as a device baseline. No ASR runtime or gate changes in this protocol.

RussianWakeGate requires exact whole-segment agreement between free and restricted decoding. RussianWakeEngine decodes freely first, then routes eligible candidates to the corresponding grammar. Keep the same allowed phrases, authorization, lock, confirmation, negative and conflict rules throughout. Never route based on a single approximate result or silence.

## Paired synthetic experiment
Extend the existing tools/fixtures/russian/manifest.json design in a separate future corpus; do not overwrite the existing tuning/holdout data. Use the five existing conditions (ordinary, slow, pause, noise, quiet_fast), eight independent seeds per condition. Fixed identical PCM for all variants, with separate tuning and holdout voice/seed families; held-out material is not used for selection. Existing corpus is focused on wake/Inbox, so a new core-command corpus is required. No new speech audio created by this checkpoint.

Initial positive cases (40 per phrase per split):
- Привет, Джарвис.
- Джарвис, сколько времени.
- Джарвис, который час.
- Джарвис, какая сегодня дата.
- Джарвис, ты здесь.

Only simulated routing; never execute phone actions in the corpus runner. Negative cases include wrong name, isolated name, quoted command, negation, conflicting intents, background speech, and paused Telegram phrases. Report the exact expected gate/route separately for each fixture. Do not label unmarked audio segments as failed commands.

Compare baseline first. Candidates only on the tuning split: VAD end silence 450/550/650 ms; bounded pre-roll as a separate factor; one change at a time. Confirm actual current settings from code/diagnostic metadata before running. Keep VAD threshold, grammar, free/restricted agreement, and security gates unchanged for these trials. No simultaneous TTS change during comparison. If a variant regresses negative results, reject it; run held-out comparison only after locking the selected candidate.

## Evidence and metrics
Per marked trial: expected action ID, condition, variant, terminal result, segment count, timing samples, whether exactly one expected route occurred. Zero/multiple routes are failures on positives; any route is failure for a negative expected to be rejected. Record no real text, PCM, names or user identifiers in diagnostic exports. Synthetic fixtures may remain in a research corpus subject to licensing. Count only the latest revision per series; report p50/p95 bucket upper bounds distinctly from exact timings. Separate VAD rejection, FREE_EMPTY, FREE_NOT_ROUTABLE, restricted mismatch/error and mic recovery. No pooled percentile from summary buckets.

## Release gates (proposed)
- Synthetic holdout: >=38/40 per positive phrase and no new false accepts relative to baseline; all explicitly rejected challenge cases remain rejected. This is a screening gate, not field accuracy.
- ARM64 device, same conditions and fixed voice/audio route: >=38/40 per phrase (including background where applicable). Test mic return, lock/stop and call interruptions. Report p50/p95 end-of-speech-to-feedback where measurable; aim <=1 s for simple commands, not a measured result yet.
- Long negative exposure: >=30 h, observed <=0.1 false accepts/h; report exposure and uncertainty (zero in 30 h has an approximately 0.10/h one-sided 95% Poisson upper bound). No permission to weaken safety rules.
- PSS, CPU, thermal and battery with matched screen/audio/network settings, separate from TTS comparison.

## Current result
Protocol only. No new corpus, ASR benchmark, Android build or performance improvement claimed. No Codex launch or contribution claimed for this task.

## Implemented comparison harness
- `tools/core-asr-lab/compare_trials.py` defines an inventory of 480 trials per split (200 positives and 280 negatives), and compares baseline/candidate route lists by trial ID. Requires matching split and declared corpus SHA-256, complete unique inventory, known route IDs and exact schema fields. Duplicate or wrong dispatches fail positive trials; any negative route fails the screening gate. A matching declared digest is not independent verification of audio provenance; corpus producer and real decoder adapter remain to be implemented.
- Local Python 3.13.5 compilation and four unittest methods passed, covering full inventory, duplicate dispatch, false accepts, and six malformed/inconsistent report cases. The exact tested Git blobs `c92b04236d49772e48c3ec5e745be829dd6268b5` and `5bbad3acb82d85403b56f097b35d58f9a16ec056` were published and refetched. Reproduction: `cd tools/core-asr-lab && python -m unittest -v`.
- No audio was synthesized or decoded. This is a simulated trial-result comparator, not a Vosk benchmark, runtime change, or proof of 95% recognition. Local Piper/Vosk/ONNX Runtime unavailable. Next: build the actual paired corpus and adapter using a separate controlled runner once the Android baseline is verified. No new CI started by this checkpoint. Codex TTS work remains separate.

## Corpus generator and host-only baseline
- `corpus.py` (`1645468ebf9273d9a84f3f9ebae5a5d902caba71`) builds two separately seeded 480-trial inventories with pinned Denis/Dmitri source models, 5 conditions, 5 positive and 7 negative phrase IDs. Seeded acoustic variants share the same rendered source for each phrase; they are not independent speakers. Resampling changes pitch as well as speed; pause inserts 360–640 ms between separately synthesized parts and has no internal pause for a one-word utterance. Each generated WAV is 16 kHz mono PCM16 with exact SHA-256 recorded in a manifest. Preserve exact PCM for paired future tests; regenerating neural audio does not guarantee identical hashes. No real user audio.
- Actual local Python compile and synthetic-tone smoke check: 480+480 WAV files, complete unique ID inventories, 200 positives per split, all hashes/formats checked, overwrite rejected, seeded transform repeatable, invalid PCM rejected. Tested blob `588d034968085a2e8cb0fb86a535a649c92155ee` matches GitHub. These 960 tone fixtures are not speech and were temporary.
- `host_baseline.py` (`d87ad7b61406db72465417eecd42dfa2c49db230`) implements the existing built-in exact free/restricted grammar decision for complete WAVs, with matching 4000-sample decoder chunks, model/corpus metadata and per-file checks, no actions or transcript output. Nine local mock-decoder assertions and compilation passed; exact blob `5755ea9866a6860e6febefba29c44ba25c40ddad` verified. Host Vosk 0.3.45 differs from Android 0.3.75; VAD, custom grammar, service and security lifecycle are not exercised. This is a diagnostic decoder-only screen, not the paired VAD baseline and not field accuracy. Local Piper/Vosk/ORT absent.
- Existing Android VAD code verified threshold 0.50, silence 450 ms, min speech 250 ms, max speech 8 s, 512 sample window. No runtime changes. New isolated host CI workflow `2ffd1bfb026284e633f3b6df8116038b99aeeec0` uses pinned model/dependencies, generates tuning split only and uploads numeric routing evidence/manifest only, no model/WAV/APK or signing. Run 47769469295 status in_progress; conclusion pending. No recognition result claimed until verified. Holdout remains unused for real speech. Codex issue #3 C63-TTS-02 is independent.

## First real host tuning baseline
- Run `47769469295` SUCCESS; all four comparator unittest methods passed. Downloaded numeric artifact `16037863460`, verified SHA-256 `28ff4c67399c53fe64697f6743b61e102db4fe0a7c1e3edd67f6dce8ef498474` locally. Manifest SHA-256 matches baseline report (`caffc0f2187e93f195f9a06ef3d228ba5414c2b9e893d89ef5f29a30f63998a5`); 480 distinct trial IDs. Raw WAVs were not retained, so audio hashes cannot be independently rechecked or reused for a paired run from this artifact alone.
- Positive outcomes: wake 0/40, time2 5/40, time3 9/40, date 16/40, ready 8/40; total 38/200 (19%). Negative false accepts 0/280. Reasons FREE_NOT_ROUTABLE 442, ROUTED 38; no restricted mismatch reported. Positive results by condition independently computed from baseline.json: ordinary 18/40, slow 17/40, pause 3/40, noise 0/40, quiet_fast 0/40. No evidence of field accuracy, VAD causality or false accepts/hour. Correlated synthetic variants and host Vosk version restrict interpretation.
- Next experiment: in a single isolated run keep identical generated PCM for all compared configurations, include clean unmodified synthetic controls and exact-source hash, classify free-name evidence and expected phrase matches using bounded labels (no transcript export), distinguish whole-utterance from VAD segmentation before tuning. Do not relax exact gate or use holdout for parameter selection. Existing tuning report is descriptive only; cannot pair new synthesis against it unless manifest and WAV hashes match. No runtime ASR change. Codex TTS issue #3 handed off by operator; no independent agent output observed at this checkpoint.
