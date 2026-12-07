#!/usr/bin/env python3
"""Offline, aggregate-only analysis of JARVIS Beta 6.2 diagnostic schema 3."""
import argparse
import json
from itertools import permutations
from pathlib import Path
from collections import Counter


def unique_object(pairs):
    """Reject duplicate JSON keys at every nesting level without echoing input."""
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON object key")
        result[key] = value
    return result


def parse_report(raw):
    return json.loads(raw, object_pairs_hook=unique_object)


def count(value, field):
    if type(value) is not int or value < 0:
        raise ValueError("Invalid non-negative integer: " + field)
    return value


TIMING_NAMES = (
    "VAD_END_ESTIMATE", "VAD_SEGMENT_LENGTH", "ASR_QUEUE", "ASR_RESULT",
    "CONTROLLER_QUEUE", "TTS_RENDER", "SOUND_START", "SOUND_PLAYBACK", "MIC_RETURN",
)
TIMING_BOUNDS_MS = (10, 25, 50, 100, 200, 350, 500, 650, 800, 1000,
                    1500, 2000, 3000, 5000, 8000, 12000, 20000)


def timing_entries(report):
    """Validate fixed schema-3 timing summaries, never export arbitrary keys."""
    timing = report.get("timing", {})
    if not isinstance(timing, dict):
        raise ValueError("Invalid timing map")
    for name in TIMING_NAMES:
        if name not in timing:
            continue
        entry = timing[name]
        if not isinstance(entry, dict):
            raise ValueError("Invalid timing entry")
        samples = count(entry.get("samples"), "timing samples")
        p50, p95 = entry.get("p50UpperMs"), entry.get("p95UpperMs")
        bounds = TIMING_BOUNDS_MS + (-2,)
        if (not samples or type(p50) is not int or type(p95) is not int
                or p50 not in bounds or p95 not in bounds
                or bounds.index(p50) > bounds.index(p95)
                or (samples == 1 and p50 != p95)):
            raise ValueError("Invalid timing percentile summary")
        yield name, samples, p50, p95


def add_timing_summary(totals, report):
    # Counts of series by reported percentile bucket, NOT pooled percentiles.
    for name, samples, p50, p95 in timing_entries(report):
        entry = totals.setdefault(name, {"samples": 0, "series": 0,
                                         "p50SeriesByUpperMs": {}, "p95SeriesByUpperMs": {}})
        entry["samples"] += samples
        entry["series"] += 1
        for field, value in (("p50SeriesByUpperMs", p50), ("p95SeriesByUpperMs", p95)):
            bucket = "overflow" if value == -2 else str(value)
            entry[field][bucket] = entry[field].get(bucket, 0) + 1


def cumulative_counts(report):
    """All counters in these schema-3 fields belong to one cumulative session."""
    counters = {}
    for field in ("shadowActions", "shadowNetworkRequests", "droppedTraceEvents"):
        counters[(field, "")] = count(report.get(field), field)
    for field in ("events", "outcomes"):
        values = report.get(field)
        if not isinstance(values, dict):
            raise ValueError("Missing event or outcome map")
        for key, value in values.items():
            counters[(field, key)] = count(value, field + " counter")
    for name, samples, _, _ in timing_entries(report):
        counters[("timing", name)] = samples
    return counters


def latest_reports(reports):
    latest = {}
    seen = {}
    histories = {}
    for report in reports:
        if (not isinstance(report, dict) or type(report.get("schemaVersion")) is not int
                or report["schemaVersion"] != 3):
            raise ValueError("Expected diagnostic schema 3")
        series = report.get("seriesId")
        if not isinstance(series, str) or not series:
            raise ValueError("Missing seriesId")
        revision = count(report.get("revision"), "revision")
        # Detect conflicts even if a newer revision was already encountered.
        # JSON comparison distinguishes booleans and numbers unlike dict equality.
        key = (series, revision)
        canonical = json.dumps(report, sort_keys=True, separators=(",", ":"), allow_nan=False)
        if key in seen and seen[key] != canonical:
            raise ValueError("Conflicting snapshots at the same revision")
        seen[key] = canonical
        histories.setdefault(series, {})[revision] = (
            cumulative_counts(report),
            {name: (samples, p50, p95) for name, samples, p50, p95 in timing_entries(report)})
        previous = latest.get(series)
        if previous is None or revision > previous["revision"]:
            latest[series] = report
    # A reset opens a new seriesId. Within a series, omitted counters mean zero;
    # no newer revision may erase a recorded event or earlier safety evidence.
    for revisions in histories.values():
        previous = {}
        previous_timing = {}
        for revision in sorted(revisions):
            current, current_timing = revisions[revision]
            if any(current.get(key, 0) < value for key, value in previous.items()):
                raise ValueError("Cumulative counter decreased within a series")
            # A fixed cumulative histogram cannot change its percentiles unless
            # new samples have been added to that timing category.
            for name, values in current_timing.items():
                old = previous_timing.get(name)
                if old is not None and old[0] == values[0] and old != values:
                    raise ValueError("Timing percentiles changed without new samples")
            previous, previous_timing = current, current_timing
    return list(latest.values())


def summarize(reports):
    totals, alerts, routes = Counter(), Counter(), Counter()
    warnings = Counter()
    timing = {}
    for report in latest_reports(reports):
        add_timing_summary(timing, report)
        totals["series"] += 1
        for field in ("shadowActions", "shadowNetworkRequests"):
            totals[field] += count(report.get(field), field)
        if report.get("verificationMode") != "LOCAL_ONLY":
            warnings["verification_mode_not_local"] += 1
        dropped = count(report.get("droppedTraceEvents"), "droppedTraceEvents")
        totals["droppedTraceEvents"] += dropped
        if dropped:
            warnings["trace_truncated"] += 1
        events = report.get("events")
        outcomes = report.get("outcomes")
        if not isinstance(events, dict) or not isinstance(outcomes, dict):
            raise ValueError("Missing event or outcome map")
        marked = count(events.get("TRIAL_MARKED", 0), "TRIAL_MARKED")
        finished = sum(count(events.get(k, 0), k) for k in
                       ("TRIAL_NO_SEGMENT", "TRIAL_ONE_SEGMENT", "TRIAL_MULTIPLE_SEGMENTS"))
        totals["trials_marked"] += marked
        totals["trials_finished"] += finished
        if finished > marked:
            warnings["inconsistent_trial_counts"] += 1
        elif finished < marked:
            warnings["unfinished_trials"] += 1
        # ASR terminal events close one submitted operation. A positive balance
        # can be normal when a report is exported before decoding has finished.
        submitted = events.get("ASR_SUBMITTED", 0)
        terminal = sum(events.get(k, 0) for k in ("ASR_DONE", "ASR_ERROR", "ASR_STALE"))
        totals["asr_unfinished"] += max(0, submitted - terminal)
        if terminal > submitted:
            warnings["inconsistent_asr_counts"] += 1
        elif submitted > terminal:
            warnings["unfinished_asr"] += 1
        # Keep the producer's fixed event vocabulary across all diagnostic stages.
        # RETURN_WAIT_CALL is also emitted without RETURN_START, so do not infer
        # a recovery success rate or a pending count from these event totals.
        for key in ("TRIAL_NO_SEGMENT", "TRIAL_ONE_SEGMENT", "TRIAL_MULTIPLE_SEGMENTS",
                    "MIC_START", "MIC_FIRST_FRAME", "MIC_MIN_BUFFER", "MIC_INIT_ERROR",
                    "MIC_START_ERROR", "MIC_READ_ERROR", "MIC_PERMISSION", "MIC_ERROR",
                    "MIC_STOP", "MIC_STALE_CALLBACK", "MIC_RECOVERY_ATTEMPT",
                    "VAD_ACCEPTED", "VAD_SHORT", "VAD_LONG", "VAD_BUSY", "VAD_ERROR",
                    "ASR_SUBMITTED", "ASR_RUNNING", "ASR_DONE", "ASR_ERROR", "ASR_STALE",
                    "FREE_START", "FREE_EMPTY", "FREE_TEXT", "FREE_ERROR",
                    "GRAMMAR_START", "GRAMMAR_EMPTY", "GRAMMAR_TEXT", "GRAMMAR_ERROR",
                    "MIC_RELEASED", "MIC_RELEASE_PENDING", "RETURN_START", "RETURN_WAIT_CALL",
                    "RETURN_OK", "RETURN_CAPTURE_ERROR", "RETURN_TIMEOUT", "RETURN_CANCELLED",
                    "GATE_CANDIDATE", "GATE_MATCH", "GATE_MISMATCH", "GATE_NO_RULE",
                    "HIT_IGNORED", "HIT_REPEAT", "HIT_STANDBY", "HIT_EVAL", "HIT_CALL",
                    "HIT_ACCEPTED", "INBOX_EXACT", "INBOX_FALLBACK", "INBOX_REJECTED",
                    "INBOX_CONFLICT", "INBOX_PHRASE_UNAVAILABLE", "INBOX_DISPATCH",
                    "INBOX_ALLOWED", "INBOX_DISABLED", "INBOX_LOCKED", "INBOX_SERVICE",
                    "INBOX_CONTROLLER", "INBOX_TDLIB", "INBOX_SYNC", "INBOX_PARTIAL",
                    "INBOX_READY", "SOUND_INBOX", "SOUND_NEURAL", "SOUND_CLIP",
                    "SOUND_ARRIVAL_CLIP", "SOUND_DISABLED", "SOUND_SILENT",
                    "SOUND_UNAVAILABLE", "SOUND_RENDER_ERROR", "SOUND_RENDER_TIMEOUT",
                    "SOUND_RENDERED", "SOUND_ASSET_ERROR", "SOUND_FOCUS_DENIED",
                    "SOUND_FOCUS_LOST", "SOUND_TRACK_INIT", "SOUND_TRACK_WRITE",
                    "SOUND_STARTED", "SOUND_DONE", "SOUND_INTERRUPTED", "SOUND_REPORT_CHANGED",
                    "SOUND_TIMEOUT", "SOUND_ERROR", "SOUND_UNKNOWN"):
            totals[key] += count(events.get(key, 0), key)
        for key in ("segments/MARKED", "segments/UNMARKED"):
            totals[key] += count(outcomes.get(key, 0), key)
        for key in ("FOREGROUND", "BACKGROUND", "DEFERRED_AUDIO", "DEFERRED_DRAFT",
                    "DEFERRED_RATE", "COALESCED", "REVOKED", "EXPIRED", "SKIPPED_STANDBY",
                    "SKIPPED_CALL", "ATTEMPTED", "TTS_UNAVAILABLE", "CAPACITY",
                    "NO_LONGER_UNREAD", "PLAYED", "SOUND_SUPPRESSED", "FOCUS_REJECTED",
                    "SOUND_FAILED"):
            alerts[key] += count(outcomes.get("alert/" + key, 0), "alert counter")
        for kind in ("COMMAND", "ACTIVATION", "NAME_ONLY", "UNCLASSIFIED",
                     "DICTATION", "INBOX_COMMAND", "INBOX_WITHOUT_NAME"):
            for name in ("FIRST", "AFTER_GREETING", "ELSEWHERE", "MISSING",
                         "NO_TEXT", "NOT_INSPECTED"):
                for route in ("ROUTED", "FREE_EMPTY", "FREE_NOT_ROUTABLE",
                              "RESTRICTED_EMPTY", "RESTRICTED_MISMATCH", "RESTRICTED_ERROR",
                              "INBOX_CONFLICT", "DICTATION_READY", "DICTATION_REFUSED", "ASR_ERROR"):
                    value = count(outcomes.get(f"speech/{kind}/{name}/{route}", 0), "speech counter")
                    if value:
                        routes[f"{kind}/{name}/{route}"] += value
    if totals["shadowActions"] or totals["shadowNetworkRequests"]:
        warnings["shadow_side_effects"] += 1
    return {"totals": dict(totals), "alerts": dict(alerts), "speech": dict(routes),
            "warnings": dict(warnings), "timing": timing,
            "limitations": "Counters are not command success rates. Truncated trace is not complete; no physical acceptance inferred."}


def self_test():
    base = dict(schemaVersion=3, seriesId="synthetic", revision=1,
                shadowActions=0, shadowNetworkRequests=0, verificationMode="LOCAL_ONLY",
                droppedTraceEvents=0, events={"TRIAL_MARKED": 1},
                outcomes={"segments/MARKED": 1})
    newer = dict(base, revision=2, events={"TRIAL_MARKED": 1, "TRIAL_ONE_SEGMENT": 1},
                 droppedTraceEvents=3)
    result = summarize([newer, base, newer])
    assert result["totals"]["series"] == 1
    assert result["totals"]["trials_finished"] == 1
    assert result["totals"]["segments/MARKED"] == 1
    assert result["warnings"] == {"trace_truncated": 1}
    assert summarize([base])["warnings"]["unfinished_trials"] == 1
    # Check all permutations, including conflicts at superseded revisions.
    for order in permutations([base, dict(base, events={}), newer]):
        try:
            summarize(order)
        except ValueError:
            pass
        else:
            raise AssertionError("Conflicting snapshot accepted")
    for invalid in (dict(base, schemaVersion=3.0), dict(base, schemaVersion=True),
                    dict(base, revision=True)):
        try:
            summarize([invalid])
        except ValueError:
            pass
        else:
            raise AssertionError("Invalid schema or revision accepted")
    # bool and int compare equal as Python values but are distinct in JSON.
    try:
        summarize([base, dict(base, events={"TRIAL_MARKED": True})])
    except ValueError:
        pass
    else:
        raise AssertionError("Conflicting counter type accepted")
    other = dict(base, seriesId="synthetic-2")
    for order in permutations([newer, base, other]):
        totals = summarize(order)["totals"]
        assert totals["series"] == 2
        assert totals["trials_marked"] == 2
        assert totals["trials_finished"] == 1
    try:
        summarize([dict(base, shadowActions=-1)])
    except ValueError:
        pass
    else:
        raise AssertionError("Negative counter accepted")
    assert summarize([dict(base, shadowActions=1)])["warnings"]["shadow_side_effects"] == 1
    # A newer valid snapshot must not hide malformed or decreasing counters.
    for invalid in (dict(base, shadowActions=1), dict(base, shadowNetworkRequests=1),
                    dict(base, droppedTraceEvents=4),
                    dict(base, events={"TRIAL_MARKED": 2}),
                    dict(base, outcomes={"segments/MARKED": 2}),
                    dict(base, outcomes={"segments/MARKED": -1}),
                    dict(base, events={"MIC_READ_ERROR": True})):
        for order in permutations([invalid, newer]):
            try:
                summarize(order)
            except ValueError:
                pass
            else:
                raise AssertionError("Invalid cumulative history accepted")
    # Missing zero counters are fine, a new series can start from zero, and
    # non-consecutive revisions need not contain every intermediate snapshot.
    earlier = dict(base, events={"TRIAL_MARKED": 1, "MIC_READ_ERROR": 0})
    later = dict(newer, revision=9)
    reset = dict(base, seriesId="reset", events={}, outcomes={})
    for order in permutations([earlier, later, reset]):
        assert summarize(order)["totals"]["trials_marked"] == 1
    # Preserve stage counters even when no speech route was produced.
    lifecycle = dict(base, events={"ASR_SUBMITTED": 3, "ASR_RUNNING": 2,
                                   "ASR_DONE": 1, "ASR_STALE": 1, "RETURN_START": 1,
                                   "RETURN_WAIT_CALL": 2, "MIC_RELEASE_PENDING": 1,
                                   "MIC_START_ERROR": 1, "VAD_BUSY": 1})
    lifecycle_result = summarize([lifecycle])
    for key, value in lifecycle["events"].items():
        assert lifecycle_result["totals"][key] == value
    assert lifecycle_result["totals"]["asr_unfinished"] == 1
    assert lifecycle_result["warnings"] == {"unfinished_asr": 1}
    # A newer revision completes the operation; older exports must not add counts.
    completed = dict(lifecycle, revision=2, events=dict(lifecycle["events"], ASR_ERROR=1))
    for order in permutations([lifecycle, completed, completed]):
        result = summarize(order)
        assert result["totals"]["ASR_SUBMITTED"] == 3
        assert result["totals"]["ASR_ERROR"] == 1
        assert result["totals"]["asr_unfinished"] == 0
        assert result["warnings"] == {}
    # Separate series must not cancel out each other's missing terminal events.
    inconsistent = dict(base, seriesId="inconsistent", events={"ASR_DONE": 1})
    for order in permutations([lifecycle, inconsistent]):
        result = summarize(order)
        assert result["totals"]["asr_unfinished"] == 1
        assert result["warnings"] == {"unfinished_asr": 1, "inconsistent_asr_counts": 1}
    assert summarize([dict(base, events={"RETURN_WAIT_CALL": 1})])["warnings"] == {}
    # Gate, Inbox and playback events have their own counters; a route or
    # alert outcome with a similar name is not interchangeable with an event.
    gate_sound_events = (
        "GATE_CANDIDATE GATE_MATCH GATE_MISMATCH GATE_NO_RULE HIT_IGNORED HIT_REPEAT "
        "HIT_STANDBY HIT_EVAL HIT_CALL HIT_ACCEPTED INBOX_EXACT INBOX_FALLBACK "
        "INBOX_REJECTED INBOX_CONFLICT INBOX_PHRASE_UNAVAILABLE INBOX_DISPATCH "
        "INBOX_ALLOWED INBOX_DISABLED INBOX_LOCKED INBOX_SERVICE INBOX_CONTROLLER "
        "INBOX_TDLIB INBOX_SYNC INBOX_PARTIAL INBOX_READY SOUND_INBOX SOUND_NEURAL "
        "SOUND_CLIP SOUND_ARRIVAL_CLIP SOUND_DISABLED SOUND_SILENT SOUND_UNAVAILABLE "
        "SOUND_RENDER_ERROR SOUND_RENDER_TIMEOUT SOUND_RENDERED SOUND_ASSET_ERROR "
        "SOUND_FOCUS_DENIED SOUND_FOCUS_LOST SOUND_TRACK_INIT SOUND_TRACK_WRITE "
        "SOUND_STARTED SOUND_DONE SOUND_INTERRUPTED SOUND_REPORT_CHANGED SOUND_TIMEOUT "
        "SOUND_ERROR SOUND_UNKNOWN").split()
    event_counts = {key: i + 1 for i, key in enumerate(gate_sound_events)}
    route_key = "INBOX_COMMAND/FIRST/INBOX_CONFLICT"
    populated = dict(base, events=dict(event_counts, UNKNOWN_SYNTHETIC_EVENT=9),
                     outcomes={"speech/" + route_key: 3, "alert/PLAYED": 4})
    later = dict(populated, revision=2, events={key: value + 1 for key, value in populated["events"].items()})
    separate = dict(populated, seriesId="sound-control", events={"SOUND_DONE": 2}, outcomes={})
    for order in permutations([populated, later, later, separate]):
        result = summarize(order)
        for key, value in event_counts.items():
            assert result["totals"][key] == value + 1 + (2 if key == "SOUND_DONE" else 0)
        assert result["speech"][route_key] == 3
        assert result["alerts"]["PLAYED"] == 4
        assert "UNKNOWN_SYNTHETIC_EVENT" not in result["totals"]
        assert result["warnings"] == {}
    assert all(summarize([base])["totals"][key] == 0 for key in gate_sound_events)
    # JSON's default last-key-wins behavior can conceal earlier evidence.
    raw = json.dumps(base)
    assert parse_report(raw) == base
    valid_nested = dict(base, trace=[{"code": "SYNTHETIC", "ms": 1},
                                     {"code": "SYNTHETIC", "ms": 2}])
    assert parse_report(json.dumps(valid_nested)) == valid_nested
    for invalid_raw in (
            raw.replace('"shadowActions": 0', '"shadowActions": 1, "shadowActions": 0'),
            raw.replace('"revision": 1', '"revision": 1, "revision": 1'),
            raw.replace('"events": {"TRIAL_MARKED": 1}',
                        '"events": {"MIC_READ_ERROR": 1}, "events": {"TRIAL_MARKED": 1}'),
            raw.replace('"TRIAL_MARKED": 1', '"TRIAL_MARKED": -1, "TRIAL_MARKED": 1'),
            raw.replace('"segments/MARKED": 1', '"segments/MARKED": 2, "segments/MARKED": 1'),
            raw[:-1] + ', "trace": [{"code": "SYNTHETIC", "code": "SYNTHETIC"}]}',
            raw.replace('"revision": 1', r'"revi\u0073ion": 0, "revision": 1')):
        try:
            parse_report(invalid_raw)
        except ValueError as error:
            assert str(error) == "Duplicate JSON object key"
        else:
            raise AssertionError("Duplicate JSON key accepted")
    # Timing is exported as per-series percentile bounds, not full histograms.
    # Never pool or average those bounds across independent series.
    def measurement(samples, p50, p95):
        return dict(samples=samples, p50UpperMs=p50, p95UpperMs=p95)
    timed = dict(base, timing={name: measurement(3, 800, -2) for name in TIMING_NAMES})
    newer_timed = dict(timed, revision=2,
                       timing={name: measurement(4, 500, 800) for name in TIMING_NAMES})
    independent = dict(base, seriesId="timing-control",
                       timing={"ASR_RESULT": measurement(1, -2, -2),
                               "UNKNOWN_SYNTHETIC_TIMING": measurement(1, 10, 10)})
    for order in permutations([timed, newer_timed, newer_timed, independent]):
        result = summarize(order)["timing"]
        assert set(result) == set(TIMING_NAMES)
        for name in TIMING_NAMES:
            expected = dict(samples=4, series=1, p50SeriesByUpperMs={"500": 1},
                            p95SeriesByUpperMs={"800": 1})
            if name == "ASR_RESULT":
                expected = dict(samples=5, series=2, p50SeriesByUpperMs={"500": 1, "overflow": 1},
                                p95SeriesByUpperMs={"800": 1, "overflow": 1})
            assert result[name] == expected
    assert summarize([base])["timing"] == {}
    assert summarize([timed])["timing"]["MIC_RETURN"]["p95SeriesByUpperMs"] == {"overflow": 1}
    for invalid in (None, [], {"ASR_RESULT": []},
                    {"ASR_RESULT": measurement(0, 10, 10)},
                    {"ASR_RESULT": measurement(True, 10, 10)},
                    {"ASR_RESULT": measurement(3, 10.0, 10)},
                    {"ASR_RESULT": measurement(3, 11, 50)},
                    {"ASR_RESULT": measurement(3, -1, 50)},
                    {"ASR_RESULT": measurement(3, -2, 50)},
                    {"ASR_RESULT": measurement(3, 100, 50)},
                    {"ASR_RESULT": measurement(3, 10, None)}):
        for order in permutations([dict(base, timing=invalid), newer_timed]):
            try:
                summarize(order)
            except ValueError:
                pass
            else:
                raise AssertionError("Invalid timing summary accepted")
    for regressed in (dict(newer_timed, timing={}),
                      dict(newer_timed, timing={name: measurement(2, 10, 50) for name in TIMING_NAMES})):
        for order in permutations([timed, regressed]):
            try:
                summarize(order)
            except ValueError:
                pass
            else:
                raise AssertionError("Timing sample count decreased")
    # The producer only increments histogram bins. With one sample both ranks
    # are identical; with unchanged sample count the histogram is unchanged.
    fixed = dict(base, timing={"ASR_RESULT": measurement(4, 100, 200)})
    next_sample = dict(fixed, revision=7, events=dict(fixed["events"], MIC_START=1),
                       timing={"ASR_RESULT": measurement(5, 100, 200)})
    for changed in (measurement(4, 50, 200), measurement(4, 100, 350),
                    measurement(4, 100, -2)):
        middle = dict(fixed, revision=3, timing={"ASR_RESULT": changed})
        for order in permutations([fixed, middle, next_sample]):
            try:
                summarize(order)
            except ValueError:
                pass
            else:
                raise AssertionError("Timing changed without new samples")
    for p50, p95 in ((10, 25), (10, -2)):
        try:
            summarize([dict(base, timing={"ASR_RESULT": measurement(1, p50, p95)})])
        except ValueError:
            pass
        else:
            raise AssertionError("Conflicting single-sample percentiles accepted")
    unchanged = dict(fixed, revision=3, events=dict(fixed["events"], MIC_START=1))
    for order in permutations([fixed, unchanged, next_sample]):
        assert summarize(order)["timing"]["ASR_RESULT"]["samples"] == 5
    separate_fixed = dict(fixed, seriesId="timing-independent",
                          timing={"ASR_RESULT": measurement(4, 50, 200)})
    assert summarize([fixed, separate_fixed])["timing"]["ASR_RESULT"]["samples"] == 8
    assert summarize([dict(base, timing={"ASR_RESULT": measurement(1, -2, -2)})])["timing"]["ASR_RESULT"]["samples"] == 1
    print("Self-test passed (synthetic data only)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reports", nargs="*", type=Path)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    if not args.reports:
        parser.error("Supply diagnostic JSON files or --self-test")
    try:
        reports = [parse_report(path.read_text(encoding="utf-8")) for path in args.reports]
        print(json.dumps(summarize(reports), indent=2, ensure_ascii=False))
    except (OSError, ValueError, TypeError):
        parser.exit(2, "Invalid or unreadable diagnostic report; no raw data printed.\n")


if __name__ == "__main__":
    main()
