"""Turns Lucide SVGs (ISC licence, npm package lucide-static) into Android vector drawables.
Usage: python3 scripts/make-icons.py <lucide-static>/icons app/src/main/res/drawable"""
import re, sys, pathlib
src, out = map(pathlib.Path, sys.argv[1:3])
ICONS = """house compass library sliders-vertical refresh-cw search heart plus x chevron-down chevron-left chevron-right ellipsis-vertical
list-music mic-vocal shuffle repeat repeat-1 moon headphones bluetooth usb speaker cable download check folder-plus smartphone file-music
trash-2 share lock grip-vertical monitor-play external-link circle-alert play pause skip-back skip-forward volume-2 pencil image link gamepad-2 music timer hard-drive-download wifi-off arrow-up-down clock""".split()
FILLED = {"play", "pause", "skip-back", "skip-forward"}
def num(a, k, d=0.0): return float(a.get(k, d))
def path(tag, a):
    if tag == "path": return a["d"]
    if tag == "circle": x, y, r = num(a,"cx"), num(a,"cy"), num(a,"r"); return f"M{x-r},{y}a{r},{r} 0 1,0 {2*r},0a{r},{r} 0 1,0 {-2*r},0"
    if tag == "line": return f"M{a['x1']},{a['y1']}L{a['x2']},{a['y2']}"
    if tag in ("polyline", "polygon"): return "M" + " ".join(a["points"].split()) .replace(" ", "L", 0) + ("z" if tag == "polygon" else "")
    if tag == "rect":
        x, y, w, h = (num(a, k) for k in ("x", "y", "width", "height")); r = num(a, "rx", num(a, "ry"))
        return f"M{x+r},{y}h{w-2*r}a{r},{r} 0 0,1 {r},{r}v{h-2*r}a{r},{r} 0 0,1 {-r},{r}h{-(w-2*r)}a{r},{r} 0 0,1 {-r},{-r}v{-(h-2*r)}a{r},{r} 0 0,1 {r},{-r}z" if r else f"M{x},{y}h{w}v{h}h{-w}z"
missing = []
def write(name, d, filled):
    body = "\n".join(f'    <path android:pathData="{p}" android:strokeColor="#FFFFFF" android:strokeWidth="{1.6 if not filled else 1.4}" android:strokeLineCap="round" android:strokeLineJoin="round"' + (' android:fillColor="#FFFFFF"' if filled else '') + '/>' for p in d)
    (out / f"ic_{name.replace('-', '_')}.xml").write_text(f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">\n{body}\n</vector>\n')
for n in ICONS:
    f = src / f"{n}.svg"
    if not f.exists(): missing.append(n); continue
    d = [path(t, dict(re.findall(r'([\w-]+)="([^"]*)"', a))) for t, a in re.findall(r"<(path|circle|line|polyline|polygon|rect)\s([^>]*?)/>", f.read_text())]
    write(n, d, n in FILLED)
    if n == "heart": write("heart-filled", d, True)
print("missing:", missing)
