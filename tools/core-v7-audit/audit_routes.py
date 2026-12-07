#!/usr/bin/env python3
"""Summarize V7 shadow routing evidence without executing or authorizing actions."""
import argparse
import json
from collections import Counter
from pathlib import Path

CORE = frozenset(('SHOW_TIME', 'SHOW_DATE'))
LEGACY = CORE | {'NO_MATCH', 'SMART_INBOX', 'OTHER'}
DECISIONS = {'ACCEPT', 'REJECT', 'CLARIFICATION_REQUIRED', 'NEEDS_CLOUD'}
INTENTS = CORE | {'NONE', 'SMART_INBOX', 'BATTERY_STATUS'}
REASONS = {'LOCAL_MORPHOLOGY', 'LOCAL_SEMANTIC', 'LOCAL_CLARIFICATION', 'LOCAL_GUARD',
           'CONTEXT_RESOLVED', 'CONTEXT_CLARIFICATION', 'CONTEXT_REFUSED', 'SEMANTIC_REVIEW'}


def count(value):
    if type(value) is not int or value < 0:
        raise ValueError('Invalid counter')
    return value


def analyze(report):
    if report.get('libraryVersion') != 7 or report.get('verificationMode') != 'LOCAL_ONLY':
        raise ValueError('Expected V7 local shadow report')
    if report.get('telegramEnabled') is not False:
        raise ValueError('Expected explicitly paused Telegram profile')
    total = count(report['comparisons'])
    actions = count(report['shadowActions'])
    network = count(report['shadowNetworkRequests'])
    routes = report['routes']
    if not isinstance(routes, dict):
        raise ValueError('Invalid route histogram')
    categories = Counter()
    for key, raw in routes.items():
        if not isinstance(key, str):
            raise ValueError('Invalid route key')
        parts = key.split('/')
        if len(parts) != 4:
            raise ValueError('Invalid route key')
        legacy, decision, intent, reason = parts
        if legacy not in LEGACY or decision not in DECISIONS or reason not in REASONS:
            raise ValueError('Unknown route label')
        n = count(raw)
        if intent not in INTENTS:
            categories['unknown_intent'] += n
        elif legacy == 'SMART_INBOX':
            categories['paused_legacy_route'] += n
        elif intent == 'SMART_INBOX' and decision == 'ACCEPT':
            categories['paused_shadow_candidate'] += n
        elif legacy in CORE:
            categories['core_agreement' if decision == 'ACCEPT' and intent == legacy else 'core_disagreement'] += n
        elif legacy == 'OTHER':
            categories['other_not_comparable'] += n
        elif decision == 'ACCEPT' and intent in CORE:
            categories['core_shadow_only'] += n
        elif decision == 'REJECT':
            categories['joint_refusal_unlabeled'] += n
        else:
            categories['other_shadow_evidence'] += n
    if sum(categories.values()) != total:
        raise ValueError('Route totals do not match comparisons')
    return {'comparisons': total, 'categories': dict(sorted(categories.items())),
            'comparable_core_routes': categories['core_agreement'] + categories['core_disagreement'],
            'reported_shadow_actions': actions, 'reported_shadow_network_requests': network,
            'reported_invariant_violation': actions != 0 or network != 0 or categories['paused_legacy_route'] != 0,
            'promotion_authorized': False,
            'limitations': 'Unlabeled shadow evidence; zero counters are not independent I/O proof. Never enables dispatch.'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('report', type=Path)
    args = parser.parse_args()
    print(json.dumps(analyze(json.loads(args.report.read_text(encoding='utf-8'))), indent=2))


if __name__ == '__main__':
    main()
