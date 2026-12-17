# SPDX-License-Identifier: GPL-3.0-only
from pathlib import Path
import runpy
import tempfile
import unittest

# Some CI distributions ship a top-level "perf" extension. Resolve the
# script by path, without changing the import order of unrelated tests.
module = runpy.run_path(str(Path(__file__).parent / "perf" / "launch_report.py"))
COMPONENT, TRIALS = module["COMPONENT"], module["TRIALS"]
observe, report = module["observe"], module["report"]


class LaunchReportTest(unittest.TestCase):
    def test_only_accepted_cold_target_observations_are_retained(self):
        raw = f"Starting: internal diagnostic\r\nStatus: ok\r\nLaunchState: COLD\r\nActivity: {COMPONENT}\r\nTotalTime: 320\r\nWaitTime: 410\r\n"
        self.assertEqual(320, observe(raw))
        for item in (
            raw.replace("COLD", "WARM"), raw.replace("ok", "error"),
            raw.replace("320", "0"), raw.replace(COMPONENT, "other/.Screen"),
            raw + "TotalTime: 44\n", raw.replace("TotalTime", "Unavailable"),
        ):
            self.assertIsNone(observe(item))

    def test_incomplete_pair_never_selects_only_favorable_observations(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for trial in TRIALS:
                (root / (trial + ".launch")).write_text("100\n200\n300\n", encoding="ascii")
            self.assertIn("base n=6 median=200", report(root))
            (root / "2-head.launch").write_text("100\nunavailable\n300\n", encoding="ascii")
            self.assertIn("not measured", report(root))
