"""Prove the quality gates reject missing data, partial coverage and high-risk methods."""
import io
import runpy
import sys
import xml.etree.ElementTree as ET
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

import metrics


def counter(kind: str, covered: int, missed: int) -> str:
    return f'<counter type="{kind}" covered="{covered}" missed="{missed}"/>'


def method(body: str, complexity: int) -> str:
    return f'<method name="record">{body}{counter("COMPLEXITY", complexity, 0)}</method>'


class MetricsTest(TestCase):
    def setUp(self) -> None:
        root = Path(self.enterContext(TemporaryDirectory()))
        self.enterContext(patch.object(metrics, "REPORTS", root))
        self.coverage = root / "combinedCoverage/coverage.xml"
        self.pit = root / "pitest/mutations.xml"
        self.coverage.parent.mkdir()
        self.pit.parent.mkdir()
        self.output = self.enterContext(redirect_stdout(io.StringIO()))

    def report(self, missing: int, complexity: int) -> None:
        counters = counter("LINE", 13, 0) + counter("BRANCH", 8, missing)
        record = method(counter("LINE", 13, 0), complexity)
        xml = (f'<report><package name="app"><class name="Journal">{record}</class>'
               f"{counters}</package>{counters}</report>")
        self.coverage.write_text(xml, encoding="utf8")

    def mutations(self, *statuses: str) -> None:
        xml = "".join(f'<mutation status="{status}"><sourceFile>Sleep.kt</sourceFile>'
                      '<lineNumber>40</lineNumber></mutation>' for status in statuses)
        self.pit.write_text(f"<mutations>{xml}</mutations>", encoding="utf8")

    def test_risk_uses_line_or_instruction_fraction_and_counts_all_complexity(self) -> None:
        body = counter("LINE", 3, 1) + counter("INSTRUCTION", 2, 2)
        self.assertEqual(9, metrics.risk(ET.fromstring(method(body, 8))))
        self.assertEqual(16, metrics.risk(ET.fromstring(method(counter("INSTRUCTION", 2, 2), 8))))
        self.assertEqual(72, metrics.risk(ET.fromstring(method("", 8))))
        self.assertEqual((0, 0), metrics.measure(ET.Element("method"), "LINE"))

    def test_empty_reports_fail_and_perfect_lines_cannot_hide_missed_branches(self) -> None:
        self.coverage.write_text("<report/>", encoding="utf8")
        self.assertRaisesRegex(ValueError, "LINE", metrics.coverage)
        self.mutations()
        self.assertRaisesRegex(ValueError, "No PIT mutations", metrics.mutations)
        self.report(2, 1)
        self.assertFalse(metrics.coverage())
        self.assertIn("BRANCH: 8/10 (80.00%)", self.output.getvalue())
        self.report(0, 25)
        self.assertFalse(metrics.coverage())
        self.assertIn("25.00 Journal.record:-", self.output.getvalue())
        self.report(0, 24)
        self.assertTrue(metrics.coverage())

    def test_groups_survivors_and_requires_every_mutation_to_be_killed(self) -> None:
        self.mutations("KILLED", "SURVIVED", "SURVIVED")
        self.assertFalse(metrics.mutations())
        self.assertIn("Sleep.kt:40: 2 survived", self.output.getvalue())
        for status in ("TIMED_OUT", "NO_COVERAGE", "RUN_ERROR"):
            self.mutations(status)
            self.assertFalse(metrics.mutations())
        self.mutations("KILLED")
        self.assertTrue(metrics.mutations())

    def test_cli_runs_both_by_default_and_fails_on_either(self) -> None:
        self.report(0, 1)
        self.mutations("NO_COVERAGE")
        with patch.object(sys, "argv", ["metrics.py"]), self.assertRaises(SystemExit) as result:
            metrics.main()
        self.assertEqual(1, result.exception.code)
        self.assertIn("100.00%", self.output.getvalue())
        self.assertIn("NO_COVERAGE", self.output.getvalue())
        with patch.object(sys, "argv", ["metrics.py", "coverage"]):
            metrics.main()
        with (patch.object(sys, "argv", ["metrics.py", "missing"]), redirect_stderr(io.StringIO()),
              self.assertRaises(SystemExit) as invalid):
            metrics.main()
        self.assertEqual(2, invalid.exception.code)
        with patch.object(sys, "argv", ["metrics.py", "--help"]), self.assertRaises(SystemExit) as help_result:
            runpy.run_path(metrics.__file__, run_name="__main__")
        self.assertEqual(0, help_result.exception.code)
        self.assertIn("reports", self.output.getvalue())
