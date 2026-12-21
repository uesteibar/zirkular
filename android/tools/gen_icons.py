#!/usr/bin/env python3
"""Generate ZkIcons.kt from the web's icon set, so both clients draw the same icons.

Reads web/src/ui/icon-paths.ts and icons-more.tsx (Lucide, ISC license) and the
agent glyphs in icons.tsx, plus the few Lucide icons only the phone needs (EXTRA),
and writes Compose ImageVectors that keep the web names.

Run from the android folder:  python3 tools/gen_icons.py
"""

import re
import sys
from pathlib import Path

ANDROID = Path(__file__).resolve().parent.parent
WEB_UI = ANDROID.parent / "web" / "src" / "ui"
OUT = ANDROID / "app/src/main/java/com/uesteibar/zirkular/ui/icons/ZkIcons.kt"

# Lucide icons (ISC license) the web does not use yet.
EXTRA = {
    "calendar-check": '<path d="M8 2v4"/><path d="M16 2v4"/><rect width="18" height="18" x="3" y="4" rx="2"/>'
    '<path d="M3 10h18"/><path d="m9 16 2 2 4-4"/>',
    "calendar-days": '<path d="M8 2v4"/><path d="M16 2v4"/><rect width="18" height="18" x="3" y="4" rx="2"/>'
    '<path d="M3 10h18"/><path d="M8 14h.01"/><path d="M12 14h.01"/><path d="M16 14h.01"/>'
    '<path d="M8 18h.01"/><path d="M12 18h.01"/><path d="M16 18h.01"/>',
    "calendar-search": '<path d="M8 2v4"/><path d="M16 2v4"/>'
    '<path d="M21 11.5V6a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h7"/>'
    '<path d="M3 10h18"/><circle cx="18" cy="18" r="3"/><path d="m22 22-1.9-1.9"/>',
    "calendar-x": '<path d="M8 2v4"/><path d="M16 2v4"/><rect width="18" height="18" x="3" y="4" rx="2"/>'
    '<path d="M3 10h18"/><path d="m14 14-4 4"/><path d="m10 14 4 4"/>',
    # Recurring issues; the web adds them with ZIR-173, and the same paths then come from there.
    "repeat": '<path d="m17 2 4 4-4 4"/><path d="M3 11v-1a4 4 0 0 1 4-4h14"/><path d="m7 22-4-4 4-4"/>'
    '<path d="M21 13v1a4 4 0 0 1-4 4H3"/>',
    "circle-alert": '<circle cx="12" cy="12" r="10"/><line x1="12" x2="12" y1="8" y2="12"/>'
    '<line x1="12" x2="12.01" y1="16" y2="16"/>',
    "chevrons-up-down": '<path d="m7 15 5 5 5-5"/><path d="m7 9 5-5 5 5"/>',
    "scan-line": '<path d="M3 7V5a2 2 0 0 1 2-2h2"/><path d="M17 3h2a2 2 0 0 1 2 2v2"/>'
    '<path d="M21 17v2a2 2 0 0 1-2 2h-2"/><path d="M7 21H5a2 2 0 0 1-2-2v-2"/><path d="M7 12h10"/>',
    "camera": '<path d="M14.5 4h-5L7 7H4a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-3l-2.5-3z"/>'
    '<circle cx="12" cy="13" r="3"/>',
    "wifi-off": '<path d="M12 20h.01"/><path d="M8.5 16.429a5 5 0 0 1 7 0"/><path d="M5 12.859a10 10 0 0 1 5.17-2.69"/>'
    '<path d="M19 12.859a10 10 0 0 0-2.007-1.523"/><path d="M2 8.82a15 15 0 0 1 4.177-2.643"/>'
    '<path d="M22 8.82a15 15 0 0 0-11.288-3.764"/><path d="m2 2 20 20"/>',
}

TAG = re.compile(r"<(path|circle|rect|line|polyline|polygon|ellipse)\b([^>]*?)/?>")
ATTR = re.compile(r'([\w-]+)="([^"]*)"')


def read_record(text: str, name: str) -> dict[str, str]:
    """The string entries of `const <name> ... = { ... }` in a TS source."""
    start = text.index(name)
    body = text[text.index("{", start) + 1 : text.index("\n}", start)]
    entries = {}
    pattern = re.compile(r"""(?:^|\n)\s*(?:(["'])([\w-]+)\1|([\w-]+))\s*:\s*(?:\n\s*)?(["'])(.*?)(?<!\\)\4\s*,?""", re.S)
    for m in pattern.finditer(body):
        key = m.group(2) or m.group(3)
        entries[key] = m.group(5).replace('\\"', '"')
    return entries


def num(v: float) -> str:
    s = f"{v:.4f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def to_path(tag: str, a: dict[str, str]) -> str:
    f = lambda k, d=0.0: float(a.get(k, d))
    if tag == "path":
        return a["d"]
    if tag == "circle":
        cx, cy, r = f("cx"), f("cy"), f("r")
        return f"M{num(cx - r)},{num(cy)}a{num(r)},{num(r)} 0 1,0 {num(2 * r)},0a{num(r)},{num(r)} 0 1,0 {num(-2 * r)},0"
    if tag == "ellipse":
        cx, cy, rx, ry = f("cx"), f("cy"), f("rx"), f("ry")
        return f"M{num(cx - rx)},{num(cy)}a{num(rx)},{num(ry)} 0 1,0 {num(2 * rx)},0a{num(rx)},{num(ry)} 0 1,0 {num(-2 * rx)},0"
    if tag == "rect":
        x, y, w, h = f("x"), f("y"), f("width"), f("height")
        rx = f("rx", a.get("ry", 0))
        ry = f("ry", rx)
        if rx == 0:
            return f"M{num(x)},{num(y)}h{num(w)}v{num(h)}h{num(-w)}z"
        return (
            f"M{num(x + rx)},{num(y)}h{num(w - 2 * rx)}a{num(rx)},{num(ry)} 0 0 1 {num(rx)},{num(ry)}"
            f"v{num(h - 2 * ry)}a{num(rx)},{num(ry)} 0 0 1 {num(-rx)},{num(ry)}h{num(-(w - 2 * rx))}"
            f"a{num(rx)},{num(ry)} 0 0 1 {num(-rx)},{num(-ry)}v{num(-(h - 2 * ry))}a{num(rx)},{num(ry)} 0 0 1 {num(rx)},{num(-ry)}z"
        )
    if tag == "line":
        return f"M{num(f('x1'))},{num(f('y1'))}L{num(f('x2'))},{num(f('y2'))}"
    if tag in ("polyline", "polygon"):
        pts = [float(p) for p in re.split(r"[\s,]+", a["points"].strip())]
        pairs = [f"{num(pts[i])},{num(pts[i + 1])}" for i in range(0, len(pts), 2)]
        return "M" + "L".join(pairs) + ("z" if tag == "polygon" else "")
    raise ValueError(tag)


def paths(markup: str, default_stroke: float | None) -> list[str]:
    """Kotlin `P(...)` calls for each shape in an SVG fragment."""
    out = []
    for tag, attrs in TAG.findall(markup):
        a = dict(ATTR.findall(attrs))
        fill = a.get("fill") == "currentColor"
        stroke_attr = a.get("stroke")
        width = a.get("stroke-width")
        if stroke_attr == "none":
            stroke = None
        elif width is not None:
            stroke = float(width)
        elif default_stroke is not None:
            # Lucide strokes every shape from the <svg> root, filled dots too.
            stroke = default_stroke
        elif stroke_attr == "currentColor":
            stroke = 1.0
        else:
            stroke = None
        args = [f'"{to_path(tag, a)}"']
        if stroke is None:
            args.append("stroke = 0f")
        elif stroke != default_stroke:
            args.append(f"stroke = {num(stroke)}f")
        if fill:
            args.append("fill = true")
        out.append(f"P({', '.join(args)})")
    if not out:
        raise ValueError(f"no shapes in {markup!r}")
    return out


def camel(name: str) -> str:
    return "".join(part[:1].upper() + part[1:] for part in re.split(r"[-_]", name))


def main() -> int:
    icons = read_record((WEB_UI / "icon-paths.ts").read_text(), "export const ICONS")
    more = read_record((WEB_UI / "icons-more.tsx").read_text(), "const MORE")
    glyphs = read_record((WEB_UI / "icons.tsx").read_text(), "export const GLYPHS")
    merged = {**icons, **{k: v for k, v in more.items() if k not in icons}, **EXTRA}

    lines = [
        "// Generated by android/tools/gen_icons.py from web/src/ui/icon-paths.ts, icons-more.tsx and",
        "// icons.tsx (Lucide icons, ISC license). Do not edit: change the web set or EXTRA and rerun.",
        "package com.uesteibar.zirkular.ui.icons",
        "",
        "import androidx.compose.ui.graphics.vector.ImageVector",
        "",
        "/** Line icons on a 24 by 24 box, named as on the web. */",
        "object ZkIcons {",
    ]
    for name in sorted(merged):
        body = ", ".join(paths(merged[name], 1.75))
        lines.append(f'    val {camel(name)}: ImageVector by lazy {{ icon("{name}", {body}) }}')
    lines += [
        "",
        "    /** Every icon by its web name, for the gallery. */",
        "    val all: List<Pair<String, ImageVector>> by lazy {",
        "        listOf(",
    ]
    lines += [f'            "{name}" to {camel(name)},' for name in sorted(merged)]
    lines += ["        )", "    }", "}", "", "/** Agent avatars on a 20 by 20 box, named as on the web. */", "object ZkGlyphs {"]
    for name in sorted(glyphs):
        body = ", ".join(paths(glyphs[name], None))
        lines.append(f'    val {camel(name)}: ImageVector by lazy {{ glyph("{name}", {body}) }}')
    lines += ["", "    /** The glyph an agent's `avatar` names, or the fallback star (as on the web). */", "    fun named(name: String): ImageVector = when (name) {"]
    lines += [f'        "{name}" -> {camel(name)}' for name in sorted(glyphs)]
    lines += ["        else -> Star", "    }", "}", ""]
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(lines))
    print(f"{len(merged)} icons, {len(glyphs)} glyphs -> {OUT.relative_to(ANDROID)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
