#!/usr/bin/env python3
"""按统一模板重画电池壳：四边等粗（2.5 单位）、大圆角、细描边。

为什么重画：原厂描边 4 单位（≈4.7px），上下各吃掉 4.7px，而布局只给约 45px 可见高度，
41px 的壳 + 描边必然越界 → 底边被裁、上下不均。

**资源清单从 orig_drawable/ 的原始文件名推导**（不手写），
凡是不认识的名字直接报错 —— v3.0 就是手写清单漏了 *_dark，导致系统回落原厂壳。

用法:
  python3 gen_shell_vectors.py <out_dir> [--shift-y 0] [--check]

  --shift-y N   壳整体下移 N 单位（≈N px），用于对齐文字中心
  --check       生成后校验几何是否越出视口（默认也校验，越界即失败）

配色逐条对照原厂 dump（_dark = 浅色壁纸/深色图标）：
  inner          填充白 0.2  描边白 0.8  凸点白 0.8
  inner_dark     填充黑 0.2  描边黑 0.7  凸点黑 0.7
  inner_health   填充黑 0.2  描边绿 #18ad74
  inner_health_dark 填充白 0.2  描边绿
  power_save     填充橙 #cc8e47  描边白 0.8
  power_save_dark 填充橙  描边黑 0.7
  inner_00_special 红壳 + 感叹号
"""
import re
import sys
from pathlib import Path

BASE = Path(__file__).resolve().parent
SRC_DIR = BASE / "orig_drawable" / "res" / "drawable"
FAMILY_PREFIXES = ("inner_", "inner_health_", "power_save_")

# 1 单位 ≈ 1 设备像素：density 374dpi / 160 = 2.3375 px/dp
DENSITY = 374 / 160
VP_W, VP_H = 80, 44
STROKE = 2.5
R_OUT = 8.0
NUB_W, NUB_H = 3.25, 14.0
FILL_INSET, FILL_R = 1.0, 6.0
EDGE_INSET = 2.25          # 外壳外沿到视口边的最小留白

WHITE = dict(fill="#ffffffff", fill_a=0.2, stroke="#ffffffff", stroke_a=0.8, nub_a=0.8)
BLACK = dict(fill="#ff000000", fill_a=0.2, stroke="#ff000000", stroke_a=0.7, nub_a=0.7)
HEALTH = dict(fill="#ff000000", fill_a=0.2, stroke="#ff18ad74", stroke_a=1.0, nub_a=1.0)
HEALTH_DARK = dict(fill="#ffffffff", fill_a=0.2, stroke="#ff18ad74", stroke_a=1.0, nub_a=1.0)
POWER = dict(fill="#ffcc8e47", fill_a=1.0, stroke="#ffffffff", stroke_a=0.8, nub_a=0.8)
POWER_DARK = dict(fill="#ffcc8e47", fill_a=1.0, stroke="#ff000000", stroke_a=0.7, nub_a=0.7)
SPECIAL = dict(fill="#00000000", fill_a=0.0, stroke="#ffff0000", stroke_a=0.8, nub_a=0.8)


def parse_name(name):
    """'inner_health_50_dark' -> (50, HEALTH_DARK, False)；不认识的直接抛错。"""
    if name == "inner_00_special":
        return 0, SPECIAL, True
    m = re.fullmatch(r"(inner_health|power_save|inner)_(\d{2,3})(_dark)?", name)
    if not m:
        raise ValueError(f"不认识的资源名：{name}")
    prefix, level, dark = m.group(1), int(m.group(2)), bool(m.group(3))
    table = {("inner", False): WHITE, ("inner", True): BLACK,
             ("inner_health", False): HEALTH, ("inner_health", True): HEALTH_DARK,
             ("power_save", False): POWER, ("power_save", True): POWER_DARK}
    return level, table[(prefix, dark)], False


def stock_names():
    if not SRC_DIR.is_dir():
        sys.exit("找不到 orig_drawable/，先把 ZuiSystemUI.apk 里的电池矢量解出来")
    names = sorted(p.stem[len("stat_sys_battery_"):] for p in SRC_DIR.glob("stat_sys_battery_*.xml"))
    names = [n for n in names if n.startswith(FAMILY_PREFIXES)]
    if not names:
        sys.exit("orig_drawable/ 里没有 inner_/power_save_ 系列的矢量")
    return names


def rounded_rect(x0, y0, x1, y1, r):
    r = max(0.5, min(r, (x1 - x0) / 2, (y1 - y0) / 2))
    return (
        f"M{x0 + r:.3f},{y0:.3f}L{x1 - r:.3f},{y0:.3f}"
        f"C{x1 - r * 0.35:.3f},{y0:.3f} {x1:.3f},{y0 + r * 0.35:.3f} {x1:.3f},{y0 + r:.3f}"
        f"L{x1:.3f},{y1 - r:.3f}"
        f"C{x1:.3f},{y1 - r * 0.35:.3f} {x1 - r * 0.35:.3f},{y1:.3f} {x1 - r:.3f},{y1:.3f}"
        f"L{x0 + r:.3f},{y1:.3f}"
        f"C{x0 + r * 0.35:.3f},{y1:.3f} {x0:.3f},{y1 - r * 0.35:.3f} {x0:.3f},{y1 - r:.3f}"
        f"L{x0:.3f},{y0 + r:.3f}"
        f"C{x0:.3f},{y0 + r * 0.35:.3f} {x0 + r * 0.35:.3f},{y0:.3f} {x0 + r:.3f},{y0:.3f}Z"
    )


def nub_path(o_l, o_r, o_t, o_b):
    x0 = o_r - 0.4
    x1 = o_r + NUB_W
    y0 = (o_t + o_b) / 2 - NUB_H / 2
    y1 = y0 + NUB_H
    r = 1.5
    return (
        f"M{x0:.3f},{y0:.3f}L{x1 - r:.3f},{y0:.3f}"
        f"C{x1 - r * 0.3:.3f},{y0:.3f} {x1:.3f},{y0 + r * 0.3:.3f} {x1:.3f},{y0 + r:.3f}"
        f"L{x1:.3f},{y1 - r:.3f}"
        f"C{x1:.3f},{y1 - r * 0.3:.3f} {x1 - r * 0.3:.3f},{y1:.3f} {x1 - r:.3f},{y1:.3f}"
        f"L{x0:.3f},{y1:.3f}Z"
    )


def fill_path(level, o_l, o_r, o_t, o_b):
    if level <= 0:
        return ""
    ix0 = o_l + STROKE + FILL_INSET
    ix1 = o_r - STROKE - FILL_INSET
    iy0 = o_t + STROKE + FILL_INSET
    iy1 = o_b - STROKE - FILL_INSET
    w = (ix1 - ix0) * level / 100.0
    return rounded_rect(ix0, iy0, ix0 + w, iy1, min(FILL_R, w / 2))


def build(level, colors, special, shift_y):
    o_l, o_r = EDGE_INSET, VP_W - EDGE_INSET - NUB_W
    o_t, o_b = 2.0 + shift_y, 42.0 + shift_y
    paths = []
    if special:
        for y0, h in ((o_t + 10, 14), (o_t + 28, 4)):
            paths.append('  <path android:fillColor="%s" android:fillAlpha="0.9" android:strokeColor="#00000000"'
                         ' android:strokeWidth="1" android:pathData="M38,%.3fL42,%.3fL42,%.3fL38,%.3fZ" />'
                         % (colors["stroke"], y0, y0, y0 + h, y0 + h))
    else:
        fp = fill_path(level, o_l, o_r, o_t, o_b)
        if fp:
            paths.append('  <path android:fillColor="%s" android:fillAlpha="%g" android:strokeColor="#00000000"'
                         ' android:strokeWidth="1" android:pathData="%s" />'
                         % (colors["fill"], colors["fill_a"], fp))
    paths.append('  <path android:fillColor="#00000000" android:strokeColor="%s" android:strokeAlpha="%g"'
                 ' android:strokeWidth="%g" android:pathData="%s" />'
                 % (colors["stroke"], colors["stroke_a"], STROKE,
                    rounded_rect(o_l + STROKE / 2, o_t + STROKE / 2,
                                 o_r - STROKE / 2, o_b - STROKE / 2, R_OUT)))
    paths.append('  <path android:fillColor="%s" android:fillAlpha="%g" android:strokeColor="#00000000"'
                 ' android:strokeWidth="1" android:pathData="%s" />'
                 % (colors["stroke"], colors["nub_a"], nub_path(o_l, o_r, o_t, o_b)))
    head = ['<?xml version="1.0" encoding="utf-8"?>',
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
            f'    android:width="{VP_W / DENSITY:.4f}dp"',
            f'    android:height="{VP_H / DENSITY:.4f}dp"',
            f'    android:viewportWidth="{VP_W}"',
            f'    android:viewportHeight="{VP_H}">']
    return "\n".join(head + paths + ["</vector>"]) + "\n"


def check_geometry(xml_text, name, shift_y):
    """粗校验：所有坐标必须落在视口内（留 stroke/2 余量）。越界即视为会被裁。"""
    datas = re.findall(r'pathData="([^"]+)"', xml_text)
    for d in datas:
        if re.search(r"[a-z]", d):
            raise ValueError(f"{name}: pathData 含相对命令，无法做越界校验（生成器请只用绝对坐标）")
    nums = [float(x) for x in re.findall(r"-?\d+\.?\d*", "".join(datas))]
    if not nums:
        raise ValueError(f"{name}: 没有解析到任何坐标")
    xs, ys = nums[0::2], nums[1::2]
    # 路径里含 h/v 相对命令（感叹号那个），只做量级检查
    margin = STROKE / 2
    problems = []
    if min(ys) < -0.001:
        problems.append(f"y 最小 {min(ys):.2f} < 0")
    if max(ys) > VP_H - margin + 0.001:
        problems.append(f"y 最大 {max(ys):.2f} 超过视口 {VP_H}-{margin}")
    if min(xs) < -0.001:
        problems.append(f"x 最小 {min(xs):.2f} < 0")
    if max(xs) > VP_W - margin + 0.001:
        problems.append(f"x 最大 {max(xs):.2f} 超过视口 {VP_W}-{margin}")
    if problems:
        raise ValueError(f"{name}: 几何越界 → " + "；".join(problems))


def main():
    args = sys.argv[1:]
    if not args:
        sys.exit(__doc__)
    out = Path(args[0])
    shift_y = 0.0
    if "--shift-y" in args:
        shift_y = float(args[args.index("--shift-y") + 1])

    names = stock_names()
    out.mkdir(parents=True, exist_ok=True)
    for f in out.glob("*.xml"):
        f.unlink()

    families = {}
    for name in names:
        level, colors, special = parse_name(name)
        text = build(level, colors, special, shift_y)
        check_geometry(text, name, shift_y)
        (out / f"stat_sys_battery_{name}.xml").write_text(text, encoding="utf-8")
        key = re.sub(r"_\d+.*$", "", name)
        families[key] = families.get(key, 0) + 1

    print(f"生成 {len(names)} 个矢量 -> {out}  shift_y={shift_y:g}")
    print("   " + "  ".join(f"{k}×{v}" for k, v in sorted(families.items())))


if __name__ == "__main__":
    main()
