#!/usr/bin/env python3
"""把 ZuiSystemUI 的电池矢量改写成指定尺寸，可选裁掉矢量自带的透明留白。

两种用法:
  # 等比放大（v2.0 用过的老路子，会连留白一起放大）
  gen_scaled_vectors.py <out_dir> --scale 1.45

  # 指定最终尺寸 + 裁留白（v2.1 起）
  gen_scaled_vectors.py <out_dir> --size 35,21.7 --crop 0,-14,66,40

--crop x,y,w,h  把 viewport 改成 w×h，并把所有路径平移 -x,-y。
                原矢量的壳体只占 66×67 里中间 36 个单位，裁掉上下留白后
                同样大的视图能画出大得多的壳。

路径、颜色、描边、alpha 一律逐字保留，只动容器尺寸/视口/平移。
"""
import re
import subprocess
import sys
from pathlib import Path

BASE = Path(__file__).resolve().parent
AAPT2 = BASE / "build-tools" / "aapt2"
APK = BASE / "zui_systemui.apk"
PREFIXES = ("stat_sys_battery_inner_", "stat_sys_battery_inner_health_", "stat_sys_battery_power_save_")

ELEM_RE = re.compile(r"^(\s*)E: ([A-Za-z._-]+) \(line=\d+\)$")
ATTR_RE = re.compile(
    r"^(\s*)A: https?://schemas\.android\.com/apk/res/android:([A-Za-z_]+)"
    r"\(0x[0-9a-fA-F]+\)=(.*)$"
)
ENUMS = {"fillType": {"1": "evenOdd", "0": "nonZero"}}


def split_value(text):
    text = text.strip()
    if " (Raw: " in text:
        text = text.split(" (Raw: ")[0]
    if text.startswith('"') and text.endswith('"'):
        return text[1:-1], False
    if text.endswith("dp"):
        return text[:-2], True
    return text, False


def esc(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace('"', "&quot;")


def dump_tree(name):
    out = subprocess.run(
        [str(AAPT2), "dump", "xmltree", "--file", f"res/drawable/{name}.xml", str(APK)],
        capture_output=True, text=True, check=True,
    ).stdout.splitlines()
    root = {"tag": None, "attrs": [], "kids": [], "indent": -1}
    stack = [root]
    for line in out:
        m = ELEM_RE.match(line)
        if m:
            indent = len(m.group(1))
            while stack[-1]["indent"] >= indent:
                stack.pop()
            node = {"tag": m.group(2), "attrs": [], "kids": [], "indent": indent}
            stack[-1]["kids"].append(node)
            stack.append(node)
            continue
        a = ATTR_RE.match(line)
        if a:
            value, is_dim = split_value(a.group(3))
            stack[-1]["attrs"].append((a.group(2), value, is_dim))
    return root["kids"][0]


def set_attrs(node, size=None, crop=None):
    for i, (k, v, is_dim) in enumerate(node["attrs"]):
        if size and k == "width":
            node["attrs"][i] = (k, size[0], True)
        elif size and k == "height":
            node["attrs"][i] = (k, size[1], True)
        elif crop and len(crop) > 3 and k == "viewportWidth":
            node["attrs"][i] = (k, crop[2], False)
        elif crop and len(crop) > 3 and k == "viewportHeight":
            node["attrs"][i] = (k, crop[3], False)


def serialize(node, depth, out, root=False):
    pad = "  " * depth
    ns = 'xmlns:android="http://schemas.android.com/apk/res/android"' if root else ""
    lines = [f"{pad}<{node['tag']}" + ("" if not ns else "\n" + pad + "  " + ns) + ''.join(
        f'\n{pad}  android:{k}="{esc(ENUMS.get(k, {}).get(v, v))}{"dp" if d else ""}"' for k, v, d in node["attrs"])]
    if not node["kids"]:
        out.append(lines[0] + " />")
        return
    out.append(lines[0] + ">")
    for kid in node["kids"]:
        serialize(kid, depth + 1, out)
    out.append(f"{pad}</{node['tag']}>")


def check_bbox(name, text, crop):
    """内容必须落在 viewport 内（含平移），否则会被裁掉 —— v2.1/v3.2 都是栽在这里。"""
    vw = float(re.search(r'viewportWidth="([\d.]+)"', text).group(1))
    vh = float(re.search(r'viewportHeight="([\d.]+)"', text).group(1))
    datas = re.findall(r'pathData="([^"]+)"', text)
    for d in datas:
        if re.search(r"[a-z]", d):
            # 原厂个别变体（inner_00_special）用了相对命令/圆弧，粗解析不可靠 → 跳过并提示
            print(f"  跳过越界校验（含相对命令）：{name}", file=sys.stderr)
            return
    nums = [float(x) for x in re.findall(r"-?\d+\.?\d*", "".join(datas))]
    if not nums:
        raise SystemExit(f"{name}: 没解析到坐标")
    dx = -float(crop[0]) if crop else 0.0
    dy = -float(crop[1]) if crop else 0.0
    xs = [v + dx for v in nums[0::2]]
    ys = [v + dy for v in nums[1::2]]
    if min(xs) < 0 or min(ys) < 0 or max(xs) > vw or max(ys) > vh:
        raise SystemExit(
            f"{name}: 几何越出视口 x[{min(xs):.1f},{max(xs):.1f}] y[{min(ys):.1f},{max(ys):.1f}] "
            f"viewport {vw:g}x{vh:g}（会被裁切）")


def convert(name, out_dir, size, crop):
    tree = dump_tree(name)
    set_attrs(tree, size, crop)
    body = []
    if crop:
        dx, dy = -float(crop[0]), -float(crop[1])
        fmt = lambda v: "0" if abs(v) < 1e-9 else f"{v:g}"
        ns = 'xmlns:android="http://schemas.android.com/apk/res/android"'
        attrs = ''.join(f'\n    android:{k}="{ENUMS.get(k, {}).get(v, v)}{"dp" if d else ""}"'
                        for k, v, d in tree["attrs"])
        body.append(f"<vector\n    {ns}{attrs}>")
        body.append(f'  <group android:translateX="{fmt(dx)}" android:translateY="{fmt(dy)}">')
        for kid in tree["kids"]:
            serialize(kid, 2, body)
        body.append("  </group>")
        body.append("</vector>")
    else:
        serialize(tree, 0, body, root=True)
    text = '<?xml version="1.0" encoding="utf-8"?>\n' + "\n".join(body) + "\n"
    check_bbox(name, text, crop)
    (out_dir / f"{name}.xml").write_text(text, encoding="utf-8")


def main():
    args = sys.argv[1:]
    if not args:
        sys.exit(__doc__)
    out_dir = Path(args[0])
    size = None
    crop = None
    scale = None
    i = 1
    while i < len(args):
        if args[i] == "--scale":
            scale = float(args[i + 1]); i += 2
        elif args[i] == "--size":
            size = args[i + 1].split(","); i += 2
        elif args[i] == "--crop":
            # 老写法：传的是"裁剪窗口原点"，内部取负做平移；容易传反（v2.1 事故）
            crop = args[i + 1].split(","); i += 2
        elif args[i] == "--translate":
            dx, dy = (float(v) for v in args[i + 1].split(","))
            crop = [f"{-dx:g}", f"{-dy:g}"]; i += 2
        else:
            sys.exit(f"未知参数 {args[i]}")

    out_dir.mkdir(parents=True, exist_ok=True)
    for old in out_dir.glob("*.xml"):
        old.unlink()

    names = sorted(
        p.stem for p in (BASE / "orig_drawable" / "res" / "drawable").glob("stat_sys_battery_*.xml")
        if p.stem.startswith(PREFIXES)
    )
    if not names:
        sys.exit("没有找到原始矢量，先解出 orig_drawable/")

    if scale and not size:
        size = [("%.4f" % (26.4 * scale)).rstrip("0").rstrip("."),
                ("%.4f" % (26.8 * scale)).rstrip("0").rstrip(".")]

    for n in names:
        if size:
            convert(n, out_dir, size, crop)
        else:
            convert(n, out_dir, None, crop)
    print(f"生成 {len(names)} 个矢量 -> {out_dir}  size={size} crop={crop}")


if __name__ == "__main__":
    main()
