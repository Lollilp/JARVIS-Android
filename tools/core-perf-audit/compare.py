#!/usr/bin/env python3
"""Compare opt-in numeric JARVIS performance windows offline."""
import argparse
from dataclasses import dataclass
import json
import re
from pathlib import Path
from statistics import median

MAX_INPUT_BYTES = 512 * 1024
MAX_WINDOWS = 60
MAX_INTEGER = (1 << 53) - 1
MIN_PAIRS = 3
MIN_TIMING_SAMPLES = 20
TIMINGS = ("VAD_SEGMENT_LENGTH", "VAD_END_ESTIMATE", "ASR_QUEUE", "ASR_RESULT", "TTS_RENDER", "MIC_RETURN")
BOUNDS = frozenset((-2, 10, 25, 50, 100, 200, 350, 500, 650, 800, 1000,
                    1500, 2000, 3000, 5000, 8000, 12000, 20000))
COUNTERS = ("TRIAL_MARKED", "TRIAL_NO_SEGMENT", "TRIAL_ONE_SEGMENT", "TRIAL_MULTIPLE_SEGMENTS",
            "VAD_ACCEPTED", "VAD_SHORT", "VAD_LONG", "VAD_BUSY", "ASR_SUBMITTED", "ASR_DONE",
            "ASR_ERROR", "ASR_STALE", "SOUND_RENDERED", "SOUND_STARTED", "SOUND_DONE",
            "RETURN_OK", "RETURN_TIMEOUT", "MIC_STALE_CALLBACK", "LEGACY_DISPATCHES")
BASE_METRICS = ("cpu_one_core_pct", "pss_start_kib", "pss_end_kib", "pss_change_kib",
                "pss_sampled_peak_kib", "thermal_sampled_max")
METRICS = BASE_METRICS + COUNTERS + TIMINGS


class Invalid(ValueError):
    """Error code containing no input values or paths."""


def unique_fields(pairs):
    data = {}
    for key, value in pairs:
        if key in data:
            raise Invalid("duplicate_json_key")
        data[key] = value
    return data


def reject_number(_):
    raise Invalid("non_integer_json_number")


def parse_integer(raw):
    if len(raw.removeprefix("-")) > 16:
        raise Invalid("integer_too_large")
    return int(raw)


def load(path):
    try:
        with path.open("rb") as stream:
            payload = stream.read(MAX_INPUT_BYTES + 1)
    except OSError as error:
        raise Invalid("input_unreadable") from error
    if len(payload) > MAX_INPUT_BYTES:
        raise Invalid("input_too_large")
    try:
        return json.loads(payload, object_pairs_hook=unique_fields,
                          parse_constant=reject_number, parse_float=reject_number, parse_int=parse_integer)
    except (UnicodeDecodeError, json.JSONDecodeError, RecursionError) as error:
        raise Invalid("invalid_json") from error


def fields(value, expected, label, *, partial=False):
    if not isinstance(value, dict):
        raise Invalid(label)
    keys = set(value)
    if not keys <= set(expected) or (not partial and keys != set(expected)):
        raise Invalid(label)
    return value


def enum(value, choices, label):
    if type(value) is not str or value not in choices:
        raise Invalid(label)
    return value


def integer(value, label, lower=0, upper=MAX_INTEGER, *, nullable=False):
    if value is None and nullable:
        return None
    if type(value) is not int or not lower <= value <= upper:
        raise Invalid(label)
    return value


def token(value, length, label):
    if type(value) is not str or re.fullmatch(r"[0-9a-f]{" + str(length) + "}", value) is None:
        raise Invalid(label)
    return value


def profile(value):
    p = fields(value, ("scenario", "surface", "workload", "power", "room", "display_hz",
                       "brightness_pct", "api", "abi", "shadow", "duration_ms"), "profile")
    scenario = enum(p["scenario"], ("quiet_listening", "commands", "tts", "stopped_idle"), "scenario")
    workloads = {"quiet_listening": ("none",), "commands": ("local_v1",),
                 "tts": ("date_eugene", "clock_clips", "preview_eugene"),
                 "stopped_idle": ("none",)}
    enum(p["workload"], workloads[scenario], "workload")
    enum(p["surface"], ("foreground", "background"), "surface")
    if p["surface"] == "background" and p["workload"] == "preview_eugene":
        raise Invalid("preview_requires_foreground")
    enum(p["power"], ("battery", "charging"), "power")
    enum(p["room"], ("quiet", "controlled_noise"), "room")
    enum(p["abi"], ("arm64-v8a", "x86_64"), "abi")
    integer(p["display_hz"], "display_hz", 24, 360)
    integer(p["brightness_pct"], "brightness", 0, 100)
    integer(p["api"], "api", 26, 100)
    integer(p["duration_ms"], "duration", 15_000, 1_800_000)
    if type(p["shadow"]) is not bool:
        raise Invalid("shadow")
    return p


@dataclass(frozen=True)
class Point:
    elapsed: int
    epoch: int
    diagnostics: int | None
    cpu: int | None
    pss: int | None
    thermal: int | None
    counters: dict


def point(value):
    p = fields(value, ("elapsed_ms", "process_epoch", "diagnostics_epoch", "cpu_ms",
                       "pss_kib", "thermal", "counters"), "point")
    counters = fields(p["counters"], COUNTERS, "counters", partial=True)
    for count in counters.values():
        integer(count, "counter", nullable=True)
    diagnostics = integer(p["diagnostics_epoch"], "diagnostics_epoch", 1, nullable=True)
    if diagnostics is None and any(count is not None for count in counters.values()):
        raise Invalid("counter_without_diagnostics_epoch")
    return Point(integer(p["elapsed_ms"], "elapsed_ms"), integer(p["process_epoch"], "process_epoch", 1),
                 diagnostics, integer(p["cpu_ms"], "cpu_ms", nullable=True),
                 integer(p["pss_kib"], "pss_kib", 1, nullable=True),
                 integer(p["thermal"], "thermal", 0, 6, nullable=True), counters)


def subtract(start, end, label):
    if start is None or end is None:
        return None
    if end < start:
        raise Invalid(label)
    return end - start


def measure_window(value, requested_duration):
    w = fields(value, ("pair", "order", "start", "end", "mid", "timing"), "window")
    pair = integer(w["pair"], "pair", 1, MAX_WINDOWS)
    order = enum(w["order"], ("AB", "BA"), "order")
    start, end = point(w["start"]), point(w["end"])
    elapsed = end.elapsed - start.elapsed
    if elapsed <= 0:
        raise Invalid("non_positive_elapsed")
    tolerance = max(1_000, requested_duration // 20)
    issues = []
    if abs(elapsed - requested_duration) > tolerance:
        issues.append("duration_outside_tolerance")
    if start.epoch != end.epoch:
        issues.append("process_restarted")
    timing = fields(w["timing"], TIMINGS, "timing", partial=True)
    mid_pss = mid_thermal = None
    if w["mid"] is not None:
        mid = fields(w["mid"], ("elapsed_ms", "pss_kib", "thermal"), "mid")
        offset = integer(mid["elapsed_ms"], "mid_elapsed") - start.elapsed
        if not 4 * elapsed <= 10 * offset <= 6 * elapsed:
            raise Invalid("mid_outside_interval")
        mid_pss = integer(mid["pss_kib"], "mid_pss", 1, nullable=True)
        mid_thermal = integer(mid["thermal"], "mid_thermal", 0, 6, nullable=True)
    reported = {}
    if start.epoch == end.epoch:
        cpu = subtract(start.cpu, end.cpu, "cpu_counter_decreased")
        reported.update(cpu_one_core_pct=None if cpu is None else 100 * cpu / elapsed,
                        pss_start_kib=start.pss, pss_end_kib=end.pss,
                        pss_change_kib=None if None in (start.pss, end.pss) else end.pss - start.pss)
        if None not in (start.pss, mid_pss, end.pss):
            reported["pss_sampled_peak_kib"] = max(start.pss, mid_pss, end.pss)
        if None not in (start.thermal, mid_thermal, end.thermal):
            reported["thermal_sampled_max"] = max(start.thermal, mid_thermal, end.thermal)
    valid_session = start.diagnostics is not None and start.diagnostics == end.diagnostics
    if not valid_session and (start.diagnostics is not None or end.diagnostics is not None):
        issues.append("diagnostics_reset")
    if valid_session and start.epoch == end.epoch:
        for key in COUNTERS:
            reported[key] = subtract(start.counters.get(key), end.counters.get(key), "event_counter_decreased")
    timing_status = {}
    timing_samples = {}
    for name, metric in timing.items():
        t = fields(metric, ("samples", "p95_upper_ms"), "timing_value")
        n = integer(t["samples"], "timing_samples")
        timing_samples[name] = n
        upper = t["p95_upper_ms"]
        if (n == 0 and upper is not None) or (n > 0 and (type(upper) is not int or upper not in BOUNDS)):
            raise Invalid("timing_bucket")
        if not valid_session or start.epoch != end.epoch:
            timing_status[name] = "timing_session_unavailable"
        elif n < MIN_TIMING_SAMPLES:
            timing_status[name] = "insufficient_timing_samples"
        elif upper == -2:
            timing_status[name] = "timing_overflow"
        else:
            reported[name] = upper
    return pair, {"order": order, "thermal_start": start.thermal, "elapsed_ms": elapsed,
                  "issues": issues, "metrics": reported, "timing_status": timing_status,
                  "timing_samples": timing_samples}


def parse(document):
    d = fields(document, ("schema", "origin", "batch", "build", "profile", "windows"), "report")
    integer(d["schema"], "schema", 1, 1)
    origin = enum(d["origin"], ("synthetic", "device"), "origin")
    batch = token(d["batch"], 16, "batch")
    build = token(d["build"], 40, "build")
    p = profile(d["profile"])
    if not isinstance(d["windows"], list) or len(d["windows"]) > MAX_WINDOWS:
        raise Invalid("windows")
    windows = {}
    for raw in d["windows"]:
        key, data = measure_window(raw, p["duration_ms"])
        if key in windows:
            raise Invalid("duplicate_pair")
        windows[key] = data
    return origin, batch, build, p, windows


def compare(baseline, candidate):
    origin_a, batch_a, build_a, profile_a, old = parse(baseline)
    origin_b, batch_b, build_b, profile_b, new = parse(candidate)
    if (origin_a, batch_a, profile_a) != (origin_b, batch_b, profile_b):
        raise Invalid("incompatible_profiles")
    if build_a == build_b:
        raise Invalid("same_build")
    pairs = []
    deltas = {key: [] for key in METRICS}
    for key in sorted(old.keys() | new.keys()):
        if key not in old or key not in new:
            pairs.append({"pair": key, "issues": ["unmatched_window"], "metrics": {}})
            continue
        a, b = old[key], new[key]
        issues = sorted(set(a["issues"]) | set(b["issues"]))
        tolerance = max(1_000, profile_a["duration_ms"] // 20)
        if abs(a["elapsed_ms"] - b["elapsed_ms"]) > tolerance:
            issues.append("different_window_durations")
        if a["order"] != b["order"]:
            issues.append("different_order_labels")
        if None in (a["thermal_start"], b["thermal_start"]):
            issues.append("thermal_start_unverified")
        elif a["thermal_start"] != b["thermal_start"]:
            issues.append("different_initial_thermal_status")
        a_trials = a["metrics"].get("TRIAL_MARKED")
        b_trials = b["metrics"].get("TRIAL_MARKED")
        if a_trials is not None and b_trials is not None and a_trials != b_trials:
            issues.append("different_marked_trials")
        metrics = {}
        for name in METRICS:
            av, bv = a["metrics"].get(name), b["metrics"].get(name)
            if av is None or bv is None:
                unavailable = [window["timing_status"].get(name, "missing")
                               for window, metric in ((a, av), (b, bv)) if metric is None]
                metrics[name] = {"baseline": av, "candidate": bv, "delta": None,
                                 "status": unavailable[0] if len(set(unavailable)) == 1 else "unavailable"}
            else:
                delta = bv - av
                usable = not issues or (issues == ["diagnostics_reset"] and name in BASE_METRICS)
                metrics[name] = {"baseline": av, "candidate": bv, "delta": delta,
                                 "status": "paired" if usable else "descriptive_only"}
                if usable:
                    deltas[name].append((a["order"], delta))
            if name in TIMINGS:
                metrics[name]["baseline_samples"] = a["timing_samples"].get(name)
                metrics[name]["candidate_samples"] = b["timing_samples"].get(name)
        pairs.append({"pair": key, "order": a["order"] if a["order"] == b["order"] else None,
                      "baseline_elapsed_ms": a["elapsed_ms"], "candidate_elapsed_ms": b["elapsed_ms"],
                      "issues": issues, "metrics": metrics})
    summary = {}
    for name, values in deltas.items():
        orders = {order for order, _ in values}
        status = "insufficient_pairs" if len(values) < MIN_PAIRS else "insufficient_order_balance"
        if len(values) >= MIN_PAIRS and orders == {"AB", "BA"}:
            status = "ok"
        summary[name] = {"paired_windows": len(values), "orders": sorted(orders), "status": status,
                         "median_delta": median(delta for _, delta in values) if status == "ok" else None}
    return {"schema": 1, "origin": origin_a, "scenario": profile_a["scenario"],
            "baseline_build": build_a, "candidate_build": build_b, "pairs": pairs, "summary": summary}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(compare(load(args.baseline), load(args.candidate)), indent=2, allow_nan=False))
    except Invalid as error:
        parser.exit(2, f"invalid_report: {error}\n")


if __name__ == "__main__":
    main()
