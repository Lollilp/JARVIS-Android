import unittest
from audit_routes import analyze


def report():
    return {'libraryVersion': 7, 'verificationMode': 'LOCAL_ONLY', 'telegramEnabled': False,
            'comparisons': 10, 'shadowActions': 0, 'shadowNetworkRequests': 0,
            'routes': {'SHOW_TIME/ACCEPT/SHOW_TIME/LOCAL_MORPHOLOGY': 3,
                       'SHOW_DATE/REJECT/NONE/LOCAL_GUARD': 1,
                       'NO_MATCH/ACCEPT/SHOW_TIME/LOCAL_SEMANTIC': 2,
                       'OTHER/REJECT/NONE/LOCAL_GUARD': 1,
                       'NO_MATCH/REJECT/NONE/LOCAL_GUARD': 2,
                       'NO_MATCH/ACCEPT/SMART_INBOX/LOCAL_SEMANTIC': 1}}


class AuditTest(unittest.TestCase):
    def test_scope(self):
        result = analyze(report())
        self.assertEqual(result['comparable_core_routes'], 4)
        self.assertEqual(result['categories']['core_shadow_only'], 2)
        self.assertEqual(result['categories']['other_not_comparable'], 1)
        self.assertEqual(result['categories']['joint_refusal_unlabeled'], 2)
        self.assertEqual(result['categories']['paused_shadow_candidate'], 1)
        self.assertFalse(result['reported_invariant_violation'])
        self.assertFalse(result['promotion_authorized'])

    def test_no_automatic_promotion(self):
        r = report()
        r['routes'] = {'SHOW_TIME/ACCEPT/SHOW_TIME/LOCAL_MORPHOLOGY': 40}
        r['comparisons'] = 40
        result = analyze(r)
        self.assertFalse(result['reported_invariant_violation'])
        self.assertFalse(result['promotion_authorized'])

    def test_counter_and_scope_validation(self):
        for key, value in [('comparisons', 9), ('shadowActions', -1), ('shadowActions', True),
                           ('telegramEnabled', True), ('libraryVersion', 6)]:
            r = report()
            r[key] = value
            with self.assertRaises(ValueError):
                analyze(r)

    def test_paused_legacy_route(self):
        r = report()
        r['routes'] = {'SMART_INBOX/ACCEPT/SMART_INBOX/LOCAL_MORPHOLOGY': 1}
        r['comparisons'] = 1
        self.assertTrue(analyze(r)['reported_invariant_violation'])

    def test_io_counter(self):
        r = report()
        r['routes'] = {}
        r['comparisons'] = 0
        r['shadowNetworkRequests'] = 1
        self.assertTrue(analyze(r)['reported_invariant_violation'])

    def test_unknown_intent_and_bad_route(self):
        r = report()
        r['routes'] = {'NO_MATCH/ACCEPT/FUTURE_INTENT/LOCAL_SEMANTIC': 1}
        r['comparisons'] = 1
        self.assertEqual(analyze(r)['categories']['unknown_intent'], 1)
        r['routes'] = {'invalid': 1}
        with self.assertRaises(ValueError):
            analyze(r)


if __name__ == '__main__':
    unittest.main()
