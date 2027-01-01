#!/usr/bin/env python3
"""Unit tests for the findings-trend graphical chart renderer."""

import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET


SCRIPT = Path(__file__).resolve().with_name("render_trend_chart.py")
SAMPLE_ROUNDS = [
    {"round": 1, "critical": 2, "high": 3, "medium": 1, "low": 0, "breaking": 2},
    {"round": 2, "critical": 1, "high": 1, "medium": 2, "low": 1, "breaking": 1},
    {"round": 3, "critical": 0, "high": 0, "medium": 1, "low": 1, "breaking": 0},
    {"round": 4, "critical": 0, "high": 0, "medium": 0, "low": 0, "breaking": 0},
]


class RenderTrendChartTests(unittest.TestCase):
    def invoke(self, *extra_args):
        return subprocess.run(
            [sys.executable, str(SCRIPT), *extra_args],
            text=True, capture_output=True, timeout=10,
        )

    def test_html_output_contains_legend_red_bars_and_all_four_series(self):
        result = self.invoke("--rounds-json", json.dumps(SAMPLE_ROUNDS), "--format", "html")
        self.assertEqual(result.returncode, 0, result.stderr)
        html = result.stdout
        self.assertIn("<!DOCTYPE html>", html)
        self.assertIn("Prod-breaking", html)
        self.assertIn("2 breaking", html)
        self.assertIn("1 breaking", html)
        self.assertEqual(html.count("<polyline "), 4)
        self.assertEqual(html.count('class="bar-breaking"'), 2)
        self.assertIn("total: 0 ✓", html)

    def test_standalone_svg_is_valid_xml(self):
        result = self.invoke("--rounds-json", json.dumps(SAMPLE_ROUNDS), "--format", "svg")
        self.assertEqual(result.returncode, 0, result.stderr)
        root = ET.fromstring(result.stdout)
        self.assertTrue(root.tag.endswith("svg"))
        self.assertIn("Prod-breaking", result.stdout)
        self.assertIn("Critical", result.stdout)

    def test_mermaid_output_contains_xychart_bars_and_four_lines(self):
        result = self.invoke("--rounds-json", json.dumps(SAMPLE_ROUNDS), "--format", "mermaid")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("```mermaid", result.stdout)
        self.assertIn("xychart-beta", result.stdout)
        self.assertIn("bar [2, 1, 0, 0]", result.stdout)
        self.assertIn("line [2, 1, 0, 0]", result.stdout)
        self.assertIn("line [3, 1, 0, 0]", result.stdout)
        self.assertIn("line [1, 2, 1, 0]", result.stdout)
        self.assertIn("line [0, 1, 1, 0]", result.stdout)

    def test_single_clean_round_and_file_io(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            inp = root / "rounds.json"
            out = root / "chart.svg"
            inp.write_text(json.dumps([{"critical": 0, "high": 0, "medium": 0, "low": 0, "breaking": 0}]))
            result = self.invoke("--input", str(inp), "--format", "svg", "--output", str(out))
            self.assertEqual(result.returncode, 0, result.stderr)
            svg = out.read_text(encoding="utf-8")
            ET.fromstring(svg)
            self.assertNotIn("<polyline ", svg)
            self.assertIn("total: 0 ✓", svg)

    def test_large_counts_scale_axis_cleanly(self):
        rounds = [
            {"round": 1, "critical": 5, "high": 14, "medium": 8, "low": 3, "breaking": 4},
            {"round": 2, "critical": 0, "high": 2, "medium": 1, "low": 0, "breaking": 0},
        ]
        result = self.invoke("--rounds-json", json.dumps(rounds), "--format", "svg")
        self.assertEqual(result.returncode, 0, result.stderr)
        ET.fromstring(result.stdout)
        self.assertIn(">15<", result.stdout)

    def test_invalid_inputs_fail_cleanly_without_traceback(self):
        for payload in ["[]", "{}", '[{"critical": -1}]', '[{"round": 0}]', "not-json"]:
            with self.subTest(payload=payload):
                result = self.invoke("--rounds-json", payload)
                self.assertEqual(result.returncode, 1)
                self.assertNotIn("Traceback", result.stderr)


if __name__ == "__main__":
    unittest.main()
