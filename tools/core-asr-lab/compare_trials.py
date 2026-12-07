#!/usr/bin/env python3
"""Compare paired simulated ASR trials; never execute an action or ingest speech."""
import argparse
import json
from collections import Counter
from pathlib import Path

PHRASES = ('wake', 'time2', 'time3', 'date', 'ready')
CONDITIONS = ('ordinary', 'slow', 'pause', 'noise', 'quiet_fast')
NEGATIVES = ('wrong_name', 'name_only', 'quoted', 'negation', 'conflict', 'background', 'telegram_paused')
ROUTES = frozenset((*PHRASES, 'other'))
SEEDS = range(8)


def inventory():
    return {f'{phrase}:{condition}:{seed}': phrase if phrase in PHRASES else None
            for phrase in (*PHRASES, *NEGATIVES) for condition in CONDITIONS for seed in SEEDS}


def parse(report):
    if set(report) != {'schema', 'split', 'variant', 'corpus_sha256', 'trials'} or report['schema'] != 1:
        raise ValueError('Unexpected report schema')
    if report['split'] not in ('tuning', 'holdout') or report['variant'] not in ('baseline', 'candidate'):
        raise ValueError('Invalid split or variant')
    digest = report['corpus_sha256']
    if not isinstance(digest, str) or len(digest) != 64 or any(c not in '0123456789abcdef' for c in digest):
        raise ValueError('Invalid corpus digest')
    expected = inventory()
    trials = {}
    for row in report['trials']:
        if set(row) != {'id', 'routes'} or row['id'] not in expected or row['id'] in trials:
            raise ValueError('Unknown or duplicate trial')
        routes = row['routes']
        if not isinstance(routes, list) or len(routes) > 64 or any(type(r) is not str or r not in ROUTES for r in routes):
            raise ValueError('Invalid simulated routes')
        trials[row['id']] = routes
    if trials.keys() != expected.keys():
        raise ValueError('Incomplete trial inventory')
    return trials


def compare(base, candidate):
    if base.get('variant') != 'baseline' or candidate.get('variant') != 'candidate':
        raise ValueError('Expected baseline and candidate in that order')
    if base.get('split') != candidate.get('split') or base.get('corpus_sha256') != candidate.get('corpus_sha256'):
        raise ValueError('Trials must use the same corpus and split')
    a, b = parse(base), parse(candidate)
    expected = inventory()
    summary = {p: {'baseline': 0, 'candidate': 0, 'total': 40} for p in PHRASES}
    negatives = {'total': 280, 'baseline_false_accepts': 0, 'candidate_false_accepts': 0, 'new_false_accepts': 0}
    transitions = Counter()
    for key, phrase in expected.items():
        if phrase is None:
            negatives['baseline_false_accepts'] += bool(a[key])
            negatives['candidate_false_accepts'] += bool(b[key])
            negatives['new_false_accepts'] += not a[key] and bool(b[key])
        else:
            old, new = a[key] == [phrase], b[key] == [phrase]
            summary[phrase]['baseline'] += old
            summary[phrase]['candidate'] += new
            transitions['recovered' if new and not old else 'regressed' if old and not new else 'unchanged'] += 1
    return {'split': base['split'], 'positives': summary, 'negatives': negatives,
            'paired_positive_transitions': dict(transitions),
            'screening_gate_pass': all(row['candidate'] >= 38 for row in summary.values()) and negatives['candidate_false_accepts'] == 0,
            'limitations': 'Simulated routing only; not field accuracy or false activations/hour.'}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('baseline', type=Path)
    p.add_argument('candidate', type=Path)
    a = p.parse_args()
    print(json.dumps(compare(json.loads(a.baseline.read_text()), json.loads(a.candidate.read_text())), indent=2))


if __name__ == '__main__':
    main()
