# SPDX-License-Identifier: GPL-3.0-only
import importlib.util
from pathlib import Path
from unittest import TestCase

spec = importlib.util.spec_from_file_location('paired_report', Path(__file__).parent / 'perf' / 'compare.py')
compare = importlib.util.module_from_spec(spec)
spec.loader.exec_module(compare)


class FrameEvidence(TestCase):
    def report(self, records):
        return compare.summarize([{
            'samples_ns': {k: [1] for k in compare.COUNTS}, 'ctrl_tab_ime_reopens': 0,
            'frames_ns': {phase: records for phase in ('switch', 'ime', 'typing')},
        }])['frames']['switch']

    def test_undefined_budget_never_counts_as_a_measured_miss_or_success(self):
        row = self.report([[2, 1, 0], [3, 5, 1], [4, 0, 0], [7, -16666666, 2]])
        self.assertEqual(4, row['n'])
        self.assertEqual(2, row['positive_deadlines'])
        self.assertEqual(2, row['unclassified_deadlines'])
        self.assertEqual(1, row['missed_deadlines'])
        self.assertEqual([25, 75], row['missed_bounds_pct'])
        self.assertEqual(3, row['lost_reports'])

    def test_no_budget_means_no_rate_not_perfect_performance(self):
        row = self.report([[50_000_000, -1, 0]])
        self.assertIsNone(row['missed_pct'])
        self.assertEqual([0, 100], row['missed_bounds_pct'])
        self.assertEqual(50, row['median_ms'])

    def test_corrupt_records_still_fail(self):
        for invalid in [[-1, 80, 0], [5, None, 0], [3, 8, -1]]:
            with self.assertRaises(ValueError):
                self.report([invalid])
