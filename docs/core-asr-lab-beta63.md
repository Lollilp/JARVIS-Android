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
