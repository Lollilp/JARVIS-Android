# JARVIS Night Shift — 6–7 December 2026

## 1. Diagnostic revision integrity (6 December, evening)

- Base: Beta 6.2, `bf735c6486a1157b979e5115833d7b22c8025d3c`. Changes confined to `jarvis-2.4-overnight-lab-20261206`.
- Initial analyzer commit: `ceb611620e06b62885c7494d4cdddc4985e51d5e`.
- Initial script verified locally against Git blob `1fbbef5470557692d7e9c2dcccf7f13d203339b5`; existing self-test passed on Python 3.13.5.
- Reproduced a defect: conflicting snapshots for a superseded revision were accepted in 4 of 6 permutations of two conflicting old snapshots and one newer snapshot.
- Fixed in `0f619c7c35b2b23e4872d411e301515e439c06d1`: reject conflicting revisions independently of input order, distinguish JSON boolean and numeric values, require integer schema version. Only the latest revision of each series contributes to totals.
- Local verification: expanded `python3 analyze-diagnostics.py --self-test` passed (six conflicting permutations rejected, six valid multi-series permutations checked, malformed schema/revision and boolean-counter conflicts rejected, original checks retained); `python3 -m py_compile analyze-diagnostics.py` passed. Published blob `dab385c1fa1cd3235925999e5cacc37ab0a1ba77` matches tested local file.
- No Android source, CI workflow, release, signing, infrastructure or Telegram operations modified. No CI manually started. Android and physical-device tests not run. Codex launch tool and CLI unavailable in this environment; no Codex contribution claimed.
- Limits: analyzer still reports aggregate counters, not recognition accuracy or physical acceptance; counters in superseded revisions are not individually validated. Future task: inspect Android diagnostics/recovery regression tests for an evidence-backed isolated improvement.

Physical acceptance: installation/compatibility 5/5; voice activation stage remains incomplete.

## 2. Recovery terminal status (7 December, 00:00 iteration)

- Audited the existing VoiceDiagnostics, WakeController, AudioProbe and TdInbox regression tests. Found a diagnostic-only defect: startReacquire recorded MIC_RECOVERY_ATTEMPT as an independent event of stage REACQUIRE, replacing the visible operation sequence of RETURN_START. Subsequent terminal events still incremented counters but could not update the stage shown in VoiceDiagnosticsPanel. The display could remain at a retry after success, timeout or cancellation.
- Fix commit `56c536c9208916c37c807632e826f46857f96bc8`: use VoiceDiagnostics.mark(metrics, MIC_RECOVERY_ATTEMPT) to associate the retry with its recovery operation; no change to microphone starts, retry limits, timing, control flow or authorization. Verified published WakeController blob `cc5f5214a3d724546ce7c748b2f74e1f8f3c820a` contains the tested call.
- Test commit `e27185101c68c49ccb290e7586fea6f48218f808`: extended the existing call-ending success and two-start timeout Robolectric tests with retry counts, visible terminal state, timing sample counts and absence of duplicate failure. Published test blob `7078532c887c2073d7bde567d42ee91f9f712b9b` verified. Full Robolectric tests NOT executed (no Android SDK/Gradle/JUnit runtime available).
- Local focused JVM reproduction: compiled unchanged actual VoiceDiagnostics.java (Git blob verified `a40cb04c7db405c4eaab828bca215c6a53239916`) using OpenJDK 21 with --release 17, a standalone harness and fail-if-used stubs for Android/JSON/HybridShadow dependencies. Harness exercised the exact old/new retry API calls, one and two attempts for each of RETURN_OK, RETURN_TIMEOUT, RETURN_CAPTURE_ERROR, RETURN_CANCELLED and RETURN_WAIT_CALL. Old call: misleading last stage in 10/10 cases; new call: 0/10. Counts and successful-return timing checked; stale operation, completed operation, reset and null-metrics cases passed. This tests diagnostic state logic, not actual WakeController integration, device capture or sound.
- Control Beta 6.2 branch compared identical to the pinned base. Only experiment branch changed; no manual CI, no APK, no infrastructure/permission/security changes. Codex launch unavailable; no Codex work claimed. Physical acceptance unchanged. Next candidate: review bounded Smart Inbox deferred-event edge cases and existing tests; do not modify behavior absent a reproducible defect.
