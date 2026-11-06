#!/usr/bin/env python3
"""把 Android vector XML 渲染成 PNG，用于上机前肉眼验形。

用法:
  python3 tools/preview_vectors.py <xml...> --out sheet.png [--scale 2] [--bg #20262e]

要点: Android 的颜色是 #AARRGGBB，SVG 是 #RRGGBB + opacity，必须转换，
     否则绿色会显示成粉色、红色直接透明（踩过）。
依赖: macOS 自带的 Microsoft Edge 无头模式（Chrome 未安装时用它）。
"""
import argparse
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

NS = "{http://schemas.android.com/apk/res/android}"
EDGE = "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"


def argb(color):
    if not color or not color.startswith("#") or len(color) != 9:
        return color or "none", "1"
    return "#" + color[3:], f"{int(color[1:3], 16) / 255:.3f}"


def to_svg(xml_path, scale):
    root = ET.parse(xml_path).getroot()
    vw = float(root.get(NS + "viewportWidth"))
    vh = float(root.get(NS + "viewportHeight"))
    out = []
    for node in root.iter():
        if node.tag != "path":
            continue
        fc, fa = argb(node.get(NS + "fillColor", "#00000000"))
        sc, sa = argb(node.get(NS + "strokeColor", "#00000000"))
        fa = float(fa) * float(node.get(NS + "fillAlpha", "1"))
        sa = float(sa) * float(node.get(NS + "strokeAlpha", "1"))
        out.append(
            f'<path d="{node.get(NS + "pathData")}" fill="{fc}" fill-opacity="{fa:.3f}" '
            f'stroke="{sc}" stroke-opacity="{sa:.3f}" stroke-width="{node.get(NS + "strokeWidth", "0")}"/>'
        )
    return vw * scale, vh * scale, out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("xml", nargs="+")
    ap.add_argument("--out", default="/tmp/preview.png")
    ap.add_argument("--scale", type=float, default=2.0)
    ap.add_argument("--bg", default="#20262e")
    a = ap.parse_args()

    cells, max_w = [], 0
    for path in a.xml:
        w, h, paths = to_svg(path, a.scale)
        cells.append((w, h, paths))
        max_w = max(max_w, w)
    gap, top = 10, 0
    W = int(sum(c[0] for c in cells) + gap * (len(cells) + 1))
    H = int(max(c[1] for c in cells) + 20)
    svg = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}">',
           f'<rect width="100%" height="100%" fill="{a.bg}"/>']
    x = gap
    for w, h, paths in cells:
        svg.append(f'<g transform="translate({x},{top + 10})">')
        svg += paths
        svg.append("</g>")
        x += w + gap
    svg.append("</svg>")

    with tempfile.NamedTemporaryFile("w", suffix=".svg", delete=False) as f:
        f.write("\n".join(svg))
        svg_path = f.name
    subprocess.run([EDGE, "--headless=new", "--disable-gpu", "--no-sandbox",
                    f"--screenshot={a.out}", f"--window-size={W},{H}", f"file://{svg_path}"],
                   check=True, capture_output=True)
    print(f"{a.out}  ({W}x{H}, {len(cells)} 个图标, scale={a.scale})")


if __name__ == "__main__":
    main()
