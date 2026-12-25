#!/usr/bin/env python3
"""Render a graphical findings-trend chart (HTML, SVG, or Mermaid) from per-round review counts."""

from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
import math
from pathlib import Path
import sys


SERIES = (
    ("low", "Low", "var(--info, #3b82f6)", 4.5),
    ("medium", "Medium", "var(--chart-2, #0d9488)", 4.5),
    ("high", "High", "var(--warning, #f97316)", 4.5),
    ("critical", "Critical", "var(--chart-4, #9333ea)", 5.0),
)


@dataclass(frozen=True)
class RoundPoint:
    round_num: int
    critical: int
    high: int
    medium: int
    low: int
    breaking: int

    @property
    def total(self) -> int:
        return self.critical + self.high + self.medium + self.low


def parse_rounds(raw: object) -> list[RoundPoint]:
    if not isinstance(raw, list) or not raw:
        raise ValueError("Rounds data must be a non-empty JSON list.")
    points: list[RoundPoint] = []
    for index, item in enumerate(raw, start=1):
        if not isinstance(item, dict):
            raise ValueError(f"Round entry {index} must be a JSON object.")
        round_num = item.get("round", index)
        if not isinstance(round_num, int) or isinstance(round_num, bool) or round_num < 1:
            raise ValueError(f"Round entry {index} has an invalid round number.")
        values: dict[str, int] = {}
        for key in ("critical", "high", "medium", "low", "breaking"):
            val = item.get(key, 0)
            if not isinstance(val, int) or isinstance(val, bool) or val < 0:
                raise ValueError(f"Round {round_num} field '{key}' must be a non-negative integer.")
            values[key] = val
        points.append(
            RoundPoint(
                round_num=round_num,
                critical=values["critical"],
                high=values["high"],
                medium=values["medium"],
                low=values["low"],
                breaking=values["breaking"],
            )
        )
    return points


def y_axis_scale(max_value: int) -> tuple[int, list[int]]:
    if max_value <= 3:
        top = max(3, max_value)
        return top, list(range(0, top + 1))
    if max_value <= 6:
        return max_value, list(range(0, max_value + 1))
    for step in (2, 5, 10, 20, 50, 100):
        top = math.ceil(max_value / step) * step
        if top // step <= 6:
            return top, list(range(0, top + 1, step))
    step = max(1, math.ceil(max_value / 5))
    top = step * 5
    return top, list(range(0, top + 1, step))


def render_svg_inner(points: list[RoundPoint]) -> str:
    width = 680
    height = 265
    plot_left = 52
    plot_right = 652
    plot_top = 24
    plot_bottom = 216
    plot_w = plot_right - plot_left
    plot_h = plot_bottom - plot_top

    max_val = max(
        max(p.critical, p.high, p.medium, p.low, p.breaking) for p in points
    )
    y_top, ticks = y_axis_scale(max_val)

    def y_pos(value: float) -> float:
        return plot_bottom - (value / y_top) * plot_h

    count = len(points)
    pitch = plot_w / count
    centers = [plot_left + pitch * (i + 0.5) for i in range(count)]
    bar_width = min(76.0, max(36.0, pitch * 0.5))

    lines: list[str] = [
        f'<svg viewBox="0 0 {width} {height}" role="img" aria-label="Findings trend across review rounds">'
    ]

    # Gridlines and Y ticks
    for tick in reversed(ticks):
        y = y_pos(tick)
        cls = "axis-line" if tick == 0 else "grid-line"
        lines.append(
            f'  <line class="{cls}" x1="{plot_left}" y1="{y:.1f}" x2="{plot_right}" y2="{y:.1f}" />'
        )
        lines.append(
            f'  <text class="axis-label" x="{plot_left - 10}" y="{y + 4:.1f}" text-anchor="end">{tick}</text>'
        )
    lines.append(
        f'  <line class="axis-line" x1="{plot_left}" y1="{plot_top}" x2="{plot_left}" y2="{plot_bottom}" />'
    )
    mid_y = (plot_top + plot_bottom) / 2
    lines.append(
        f'  <text class="axis-title" x="14" y="{mid_y:.1f}" text-anchor="middle" '
        f'transform="rotate(-90 14 {mid_y:.1f})">Findings</text>'
    )

    # Red bars for prod-breaking findings
    for p, cx in zip(points, centers):
        if p.breaking <= 0:
            continue
        by = y_pos(p.breaking)
        bh = plot_bottom - by
        bx = cx - bar_width / 2
        lines.append(
            f'  <rect class="bar-breaking" x="{bx:.1f}" y="{by:.1f}" '
            f'width="{bar_width:.1f}" height="{bh:.1f}" rx="6" />'
        )
        label = f"{p.breaking} breaking" if bar_width >= 68 else str(p.breaking)
        if bh >= 28:
            ly = plot_bottom - 18 if bh >= 40 else by + bh / 2 + 4
        else:
            ly = by - 6
        lines.append(
            f'  <text class="bar-label" x="{cx:.1f}" y="{ly:.1f}" text-anchor="middle">{label}</text>'
        )

    # Small vertical jitter only when multiple non-zero severity series share a value at a round
    offsets: dict[tuple[int, str], float] = {}
    series_keys = [key for key, _, _, _ in SERIES]
    for idx, p in enumerate(points):
        buckets: dict[int, list[str]] = {}
        for key in series_keys:
            val = getattr(p, key)
            if val > 0:
                buckets.setdefault(val, []).append(key)
        for shared_keys in buckets.values():
            if len(shared_keys) > 1:
                mid = (len(shared_keys) - 1) / 2
                for pos, key in enumerate(shared_keys):
                    offsets[(idx, key)] = (mid - pos) * 3.0

    # Severity lines and dots
    for key, _label, color, radius in SERIES:
        coords = [
            (centers[i], y_pos(getattr(p, key)) + offsets.get((i, key), 0.0))
            for i, p in enumerate(points)
        ]
        if len(coords) > 1:
            pts = " ".join(f"{x:.1f},{y:.1f}" for x, y in coords)
            lines.append(f'  <polyline class="series-line" stroke="{color}" points="{pts}" />')
        for x, y in coords:
            lines.append(
                f'  <circle class="dot-halo" cx="{x:.1f}" cy="{y:.1f}" r="{radius:g}" fill="{color}" />'
            )

    # X-axis labels and round totals
    for p, cx in zip(points, centers):
        total_label = f"total: {p.total} ✓" if p.total == 0 else f"total: {p.total}"
        lines.append(
            f'  <text class="axis-label" x="{cx:.1f}" y="236" text-anchor="middle">Round {p.round_num}</text>'
        )
        lines.append(
            f'  <text class="round-total" x="{cx:.1f}" y="252" text-anchor="middle">{total_label}</text>'
        )

    lines.append("</svg>")
    return "\n".join(lines)


SVG_CSS = """  .grid-line { stroke: var(--border, #e5e7eb); stroke-width: 1; stroke-dasharray: 3 3; }
  .axis-line { stroke: var(--border, #e5e7eb); stroke-width: 1.25; }
  .axis-label {
    fill: var(--muted-foreground, #6b7280);
    font-size: 11px;
    font-family: var(--font-mono, ui-monospace, SFMono-Regular, monospace);
  }
  .axis-title {
    fill: var(--muted-foreground, #6b7280);
    font-size: 11px;
    font-weight: 500;
  }
  .bar-breaking {
    fill: var(--destructive, #ef4444);
    fill-opacity: 0.20;
    stroke: var(--destructive, #ef4444);
    stroke-width: 1.5;
  }
  .bar-label {
    fill: var(--destructive, #ef4444);
    font-size: 10px;
    font-weight: 600;
    font-family: var(--font-mono, ui-monospace, SFMono-Regular, monospace);
  }
  .series-line {
    fill: none;
    stroke-width: 2.5;
    stroke-linecap: round;
    stroke-linejoin: round;
  }
  .dot-halo { stroke: var(--background, #ffffff); stroke-width: 2; }
  .round-total {
    fill: var(--muted-foreground, #6b7280);
    font-size: 10.5px;
    font-family: var(--font-mono, ui-monospace, SFMono-Regular, monospace);
  }"""

HTML_CSS = f"""  * {{ box-sizing: border-box; margin: 0; padding: 0; }}
  body {{
    font-family: var(--font-sans, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif);
    color: var(--foreground, #111827);
  }}
  .chart-wrap {{ width: 100%; }}
  .legend {{
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 14px;
    margin-bottom: 10px;
    font-size: 12px;
    color: var(--muted-foreground, #6b7280);
  }}
  .legend-item {{ display: inline-flex; align-items: center; gap: 6px; }}
  .swatch-bar {{
    width: 12px;
    height: 12px;
    border-radius: 3px;
    background: var(--destructive, #ef4444);
    opacity: 0.28;
    border: 1.5px solid var(--destructive, #ef4444);
  }}
  .swatch-line {{
    width: 16px;
    height: 2.5px;
    border-radius: 2px;
    position: relative;
  }}
  .swatch-line::after {{
    content: "";
    position: absolute;
    left: 5px;
    top: -2.25px;
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: inherit;
  }}
  svg {{ display: block; width: 100%; height: 265px; overflow: visible; }}
{SVG_CSS}"""


def render_html(points: list[RoundPoint]) -> str:
    legend_items = [
        '    <span class="legend-item"><span class="swatch-bar"></span>Prod-breaking</span>'
    ]
    for _key, label, color, _r in reversed(SERIES):
        legend_items.append(
            f'    <span class="legend-item"><span class="swatch-line" style="background: {color};"></span>{label}</span>'
        )
    svg = render_svg_inner(points)
    return (
        "<!DOCTYPE html>\n"
        '<html lang="en">\n'
        "<head>\n"
        '<meta charset="utf-8" />\n'
        "<style>\n"
        f"{HTML_CSS}\n"
        "</style>\n"
        "</head>\n"
        "<body>\n"
        '<div class="chart-wrap">\n'
        '  <div class="legend">\n'
        + "\n".join(legend_items)
        + "\n  </div>\n"
        + svg
        + "\n</div>\n"
        "</body>\n"
        "</html>\n"
    )


def render_standalone_svg(points: list[RoundPoint]) -> str:
    legend_y = 14
    legend_parts = [
        '<g font-family="-apple-system, BlinkMacSystemFont, Segoe UI, sans-serif" font-size="11.5" fill="#6b7280">'
    ]
    cursor = 52
    legend_parts.append(
        f'  <rect x="{cursor}" y="{legend_y - 9}" width="11" height="11" rx="2.5" '
        f'fill="#ef4444" fill-opacity="0.22" stroke="#ef4444" stroke-width="1.5" />'
    )
    legend_parts.append(f'  <text x="{cursor + 16}" y="{legend_y}">Prod-breaking</text>')
    cursor += 112
    for _key, label, color, _r in reversed(SERIES):
        fallback = color.split(",", 1)[1].strip().rstrip(")")
        legend_parts.append(
            f'  <line x1="{cursor}" y1="{legend_y - 4}" x2="{cursor + 16}" y2="{legend_y - 4}" '
            f'stroke="{fallback}" stroke-width="2.5" stroke-linecap="round" />'
        )
        legend_parts.append(
            f'  <circle cx="{cursor + 8}" cy="{legend_y - 4}" r="3.5" fill="{fallback}" />'
        )
        legend_parts.append(f'  <text x="{cursor + 22}" y="{legend_y}">{label}</text>')
        cursor += 22 + len(label) * 7 + 16
    legend_parts.append("</g>")

    inner = render_svg_inner(points)
    inner_body = "\n".join(inner.splitlines()[1:-1])
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 680 295" width="680" height="295" '
        'role="img" aria-label="Findings trend across review rounds">\n'
        "  <style>\n"
        f"{SVG_CSS}\n"
        "  </style>\n"
        + "\n".join("  " + line for line in legend_parts)
        + '\n  <g transform="translate(0, 26)">\n'
        + "\n".join("  " + line for line in inner_body.splitlines())
        + "\n  </g>\n"
        "</svg>\n"
    )


def render_mermaid(points: list[RoundPoint]) -> str:
    labels = ", ".join(f'"R{p.round_num}"' for p in points)
    max_val = max(
        1,
        max(max(p.critical, p.high, p.medium, p.low, p.breaking) for p in points),
    )
    y_top, _ = y_axis_scale(max_val)
    breaking = ", ".join(str(p.breaking) for p in points)
    critical = ", ".join(str(p.critical) for p in points)
    high = ", ".join(str(p.high) for p in points)
    medium = ", ".join(str(p.medium) for p in points)
    low = ", ".join(str(p.low) for p in points)
    return (
        "```mermaid\n"
        "xychart-beta\n"
        '    title "Findings Trend by Round (Bars: Prod-breaking | Lines: Critical, High, Medium, Low)"\n'
        f"    x-axis [{labels}]\n"
        f'    y-axis "Findings" 0 --> {y_top}\n'
        f"    bar [{breaking}]\n"
        f"    line [{critical}]\n"
        f"    line [{high}]\n"
        f"    line [{medium}]\n"
        f"    line [{low}]\n"
        "```\n"
    )


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--rounds-json", help="Inline JSON array of per-round finding counts.")
    source.add_argument("--input", help="Path to JSON file containing per-round finding counts.")
    parser.add_argument(
        "--format",
        choices=("html", "svg", "mermaid"),
        default="html",
        help="Output chart format (default: html).",
    )
    parser.add_argument("--output", help="Optional output file path (defaults to stdout).")
    return parser


def main() -> int:
    args = build_parser().parse_args()
    try:
        raw_text = (
            Path(args.input).expanduser().read_text(encoding="utf-8")
            if args.input
            else args.rounds_json
        )
        points = parse_rounds(json.loads(raw_text))
        if args.format == "html":
            rendered = render_html(points)
        elif args.format == "svg":
            rendered = render_standalone_svg(points)
        else:
            rendered = render_mermaid(points)
        if args.output:
            out_path = Path(args.output).expanduser()
            out_path.parent.mkdir(parents=True, exist_ok=True)
            out_path.write_text(rendered, encoding="utf-8")
        else:
            sys.stdout.write(rendered)
        return 0
    except (ValueError, OSError, json.JSONDecodeError) as error:
        print(f"Trend chart generation failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
