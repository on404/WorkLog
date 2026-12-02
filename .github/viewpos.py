#!/usr/bin/env python3
"""Reads `adb shell dumpsys activity top` on stdin and prints the screen centre "x y" of the view
with the given id (e.g. mainButton). The dump gives each view's box relative to its parent and
indents children by two spaces; the parents' boxes are added up to get screen coordinates.
Exits 1 if the view isn't found."""
import re
import sys

want = sys.argv[1]
line_re = re.compile(r'^(\s*)\S+\{[0-9a-f]+ \S+ \S+ (-?\d+),(-?\d+)-(-?\d+),(-?\d+)(?: #[0-9a-f]+ ([^\s}]+))?')
stack = []          # (indent, abs_left, abs_top)
for raw in sys.stdin:
    m = line_re.match(raw.rstrip('\n'))
    if not m:
        if 'View Hierarchy' in raw or 'DecorView' in raw:
            stack = []
        continue
    indent = len(m.group(1))
    l, t, r, b = (int(m.group(i)) for i in range(2, 6))
    while stack and stack[-1][0] >= indent:
        stack.pop()
    px, py = (stack[-1][1], stack[-1][2]) if stack else (0, 0)
    ax, ay = px + l, py + t
    stack.append((indent, ax, ay))
    name = m.group(6) or ''
    if name.endswith(':id/' + want) and r > l and b > t:
        print((ax + ax + (r - l)) // 2, (ay + ay + (b - t)) // 2)
        sys.exit(0)
sys.exit(1)
