import copy
import unittest
from compare_trials import compare, inventory


def report(variant):
    return {'schema': 1, 'split': 'holdout', 'variant': variant, 'corpus_sha256': 'a' * 64,
            'trials': [{'id': k, 'routes': [v] if v else []} for k, v in inventory().items()]}


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        self.a, self.b = report('baseline'), report('candidate')

    def test_full_inventory(self):
        self.assertEqual(len(inventory()), 480)
        r = compare(self.a, self.b)
        self.assertTrue(r['screening_gate_pass'])
        self.assertEqual(r['paired_positive_transitions'], {'unchanged': 200})

    def test_duplicate_dispatch_counts_as_failure(self):
        for row in self.b['trials'][:3]:
            row['routes'] = ['wake', 'wake']
        r = compare(self.a, self.b)
        self.assertEqual(r['positives']['wake']['candidate'], 37)
        self.assertFalse(r['screening_gate_pass'])

    def test_new_false_accept(self):
        self.b['trials'][-1]['routes'] = ['other']
        r = compare(self.a, self.b)
        self.assertEqual(r['negatives']['new_false_accepts'], 1)
        self.assertFalse(r['screening_gate_pass'])

    def test_pairing_and_schema_rejections(self):
        for mutate in (lambda x: x['trials'].pop(), lambda x: x['trials'].append(x['trials'][0]),
                       lambda x: x.update(split='tuning'), lambda x: x.update(corpus_sha256='b'*64),
                       lambda x: x['trials'][0].update(routes=['unknown']),
                       lambda x: x['trials'][0].update(text='not allowed')):
            bad = copy.deepcopy(self.b)
            mutate(bad)
            with self.assertRaises(ValueError):
                compare(self.a, bad)


if __name__ == '__main__':
    unittest.main()
