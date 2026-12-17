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

    def test_stages_keep_real_zeroes_and_do_not_fill_unavailable_gpu_time(self):
        trial = {"frames_ns": {"ime": [[1, 1, 0], [4, 3, 0]]}}
        self.assertIsNone(compare.stage_report([trial], "ime"))
        trial["frame_stages_ns"] = {"ime": [[0, 0, 12_000_000, 5, -1], [0, 1, 0, 4, -1]]}
        stages = compare.stage_report([trial], "ime")
        self.assertEqual(2, stages["input"]["n"])
        self.assertEqual(6, stages["draw"]["median_ms"])
        self.assertEqual(2, stages["gpu"]["unavailable"])
        self.assertIsNone(stages["gpu"]["median_ms"])

    def test_stages_reject_mismatched_or_corrupt_data(self):
        for rows in ([], [[1, 2, 3]], [[1, 2, 3, 4, False]]):
            with self.assertRaises(ValueError):
                compare.stage_report([{"frames_ns": {"ime": [[5, 8, 0]]}, "frame_stages_ns": {"ime": rows}}], "ime")
