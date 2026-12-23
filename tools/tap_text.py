#!/usr/bin/env python3
"""在 uiautomator dump 的 XML 中查找文本节点并通过 adb 点击其中心。"""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


def main():
    if len(sys.argv) < 3:
        print("usage: tap_text.py <ui.xml> <text>")
        sys.exit(2)
    path, target = sys.argv[1], sys.argv[2]
    with open(path, "r", encoding="utf-8") as f:
        content = f.read()
    # uiautomator dump 有时会在 XML 前输出 "UI hierchary dumped to: ..." 之类提示
    start = content.find("<?xml")
    if start < 0:
        start = content.find("<hierarchy")
    if start >= 0:
        content = content[start:]
    root = ET.fromstring(content)
    for node in root.iter("node"):
        text = node.attrib.get("text", "")
        desc = node.attrib.get("content-desc", "")
        if target in text or target in desc:
            b = node.attrib.get("bounds", "")
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b)
            if not m:
                continue
            x1, y1, x2, y2 = map(int, m.groups())
            cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
            print(f"tap '{target}' at ({cx},{cy}) bounds={b}")
            subprocess.run(["adb", "shell", "input", "tap", str(cx), str(cy)], check=False)
            return
    print(f"text not found: {target}", file=sys.stderr)
    sys.exit(1)


if __name__ == "__main__":
    main()
