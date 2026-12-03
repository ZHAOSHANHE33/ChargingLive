"""把矢量路径渲染成 PNG，用于在编译前先目视检查图标造型。

坐标按 108x108 的自适应图标画布写，内部按 size/108 放大渲染。
只支持 M / L / C / Z，够画图标用。
"""
import math
import struct
import sys
import zlib

BASE = 108.0


def parse(path):
    tokens = path.replace(",", " ").split()
    i = 0
    cur = []
    subs = []
    pen = (0.0, 0.0)
    start = pen
    while i < len(tokens):
        cmd = tokens[i]
        i += 1
        if cmd == "M":
            if len(cur) > 1:
                subs.append(cur)
            pen = (float(tokens[i]), float(tokens[i + 1]))
            i += 2
            start = pen
            cur = [pen]
        elif cmd == "L":
            pen = (float(tokens[i]), float(tokens[i + 1]))
            i += 2
            cur.append(pen)
        elif cmd == "C":
            p1 = (float(tokens[i]), float(tokens[i + 1]))
            p2 = (float(tokens[i + 2]), float(tokens[i + 3]))
            p3 = (float(tokens[i + 4]), float(tokens[i + 5]))
            i += 6
            p0 = pen
            for s in range(1, 33):
                t = s / 32.0
                mt = 1 - t
                cur.append((
                    (mt ** 3) * p0[0] + 3 * (mt ** 2) * t * p1[0] + 3 * mt * t * t * p2[0] + t ** 3 * p3[0],
                    (mt ** 3) * p0[1] + 3 * (mt ** 2) * t * p1[1] + 3 * mt * t * t * p2[1] + t ** 3 * p3[1],
                ))
            pen = p3
        elif cmd == "Z":
            if len(cur) > 1:
                if cur[0] != cur[-1]:
                    cur.append(cur[0])
                subs.append(cur)
            cur = []
            pen = start
        else:
            raise ValueError(cmd)
    if len(cur) > 1:
        subs.append(cur)
    return subs


class Canvas:
    def __init__(self, size, bg, height=None):
        self.w = size
        self.h = height if height else size
        self.n = self.w
        self.k = self.w / BASE
        self.buf = [list(bg) for _ in range(self.w * self.h)]

    def fill(self, path, color):
        n = self.n
        subs = 4
        edges = []
        ymin, ymax = 1e9, -1e9
        for pts in parse(path):
            pts = [(x * self.k, y * self.k) for x, y in pts]
            for j in range(len(pts) - 1):
                x0, y0 = pts[j]
                x1, y1 = pts[j + 1]
                if y0 != y1:
                    edges.append((x0, y0, x1, y1))
                ymin = min(ymin, y0, y1)
                ymax = max(ymax, y0, y1)
        if not edges:
            return
        ymin = max(0, int(math.floor(ymin)))
        ymax = min(n - 1, int(math.ceil(ymax)))
        r, g, b, a = color

        for py in range(ymin, ymax + 1):
            acc = [0.0] * (n + 1)
            for s in range(subs):
                sy = py + (s + 0.5) / subs
                xs = []
                for (x0, y0, x1, y1) in edges:
                    if (y0 <= sy < y1) or (y1 <= sy < y0):
                        xs.append(x0 + (sy - y0) / (y1 - y0) * (x1 - x0))
                if len(xs) < 2:
                    continue
                xs.sort()
                for j in range(0, len(xs) - 1, 2):
                    xa, xb = xs[j], xs[j + 1]
                    if xb <= 0 or xa >= n:
                        continue
                    xa = max(0.0, xa)
                    xb = min(float(n), xb)
                    ia = int(math.floor(xa))
                    ib = int(math.floor(xb - 1e-9))
                    if ia == ib:
                        if ia < n:
                            acc[ia] += (xb - xa) / subs
                        continue
                    acc[ia] += (ia + 1 - xa) / subs
                    for px in range(ia + 1, ib):
                        acc[px] += 1.0 / subs
                    if ib < n:
                        acc[ib] += (xb - ib) / subs
            row = py * n
            for px in range(n):
                cov = acc[px]
                if cov <= 0:
                    continue
                alpha = min(1.0, cov) * a
                dst = self.buf[row + px]
                dst[0] = dst[0] * (1 - alpha) + r * alpha
                dst[1] = dst[1] * (1 - alpha) + g * alpha
                dst[2] = dst[2] * (1 - alpha) + b * alpha

    def circle(self, cx, cy, r, color, segments=72):
        pts = [(cx + r * math.cos(2 * math.pi * j / segments),
                cy + r * math.sin(2 * math.pi * j / segments)) for j in range(segments)]
        path = " ".join(("M " if j == 0 else "L ") + f"{p[0]:.4f},{p[1]:.4f}"
                        for j, p in enumerate(pts)) + " Z"
        self.fill(path, color)

    def paste(self, src, ox, oy):
        for y in range(src.h):
            if not (0 <= oy + y < self.h):
                continue
            for x in range(src.w):
                if 0 <= ox + x < self.w:
                    self.buf[(oy + y) * self.w + ox + x] = list(src.buf[y * src.w + x])

    def save(self, path):
        n = self.w
        raw = bytearray()
        for y in range(self.h):
            raw.append(0)
            for px in self.buf[y * n:(y + 1) * n]:
                raw.extend(int(max(0, min(255, round(c)))) for c in px[:3])

        def chunk(tag, data):
            return (struct.pack(">I", len(data)) + tag + data
                    + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

        png = b"\x89PNG\r\n\x1a\n"
        png += chunk(b"IHDR", struct.pack(">IIBBBBB", self.w, self.h, 8, 2, 0, 0, 0))
        png += chunk(b"IDAT", zlib.compress(bytes(raw), 9))
        png += chunk(b"IEND", b"")
        with open(path, "wb") as f:
            f.write(png)


# ── 配色 ─────────────────────────────────────────────────────────────────
BLUE = (77, 107, 254, 1.0)
DEEP = (52, 74, 214, 1.0)
WHITE = (255, 255, 255, 1.0)
INK = (22, 33, 80, 1.0)
BG = (245, 246, 250, 1.0)

# ── 几何：108 画布，最后整体缩到 75% 居中，任何蒙版都不会切到 ─────────────
BODY = ("M 23,65 C 23,50 32,39 47,36 C 61,33 72,39 77,48 "
        "C 82,57 80,67 74,73 C 67,80 53,83 43,80 C 32,77 23,73 23,65 Z")
TAIL_UP = "M 72,50 C 79,42 87,34 91,29 C 93,41 90,54 83,59 Z"
TAIL_DOWN = "M 78,59 C 86,64 90,73 91,85 C 83,81 77,71 73,62 Z"
MOUTH = "M 25,66 C 30,72 38,73 43,70 C 37,75 28,73 23,68 Z"

SCALE = 0.75
PIVOT_X, PIVOT_Y = 56.0, 57.0
SHIFT_X, SHIFT_Y = 54.0 - PIVOT_X, 54.0 - PIVOT_Y


def pt(x, y):
    return (x * SCALE + PIVOT_X * (1 - SCALE) + SHIFT_X,
            y * SCALE + PIVOT_Y * (1 - SCALE) + SHIFT_Y)


def tx(path):
    """把路径按 group 的缩放 + 平移换算到最终画布坐标。"""
    tokens = path.replace(",", " ").split()
    counts = {"M": 1, "L": 1, "C": 3, "Z": 0}
    i = 0
    res = []
    while i < len(tokens):
        cmd = tokens[i]
        res.append(cmd)
        i += 1
        for _ in range(counts[cmd]):
            x, y = pt(float(tokens[i]), float(tokens[i + 1]))
            res.append(f"{x:.3f},{y:.3f}")
            i += 2
    return " ".join(res)


def whale(c, mono=False):
    body = WHITE if mono else BLUE
    tail = WHITE if mono else DEEP
    eye_bg = (24, 26, 32, 1.0) if mono else WHITE
    c.fill(tx(TAIL_UP), tail)
    c.fill(tx(TAIL_DOWN), tail)
    c.fill(tx(BODY), body)
    ex, ey = pt(35.0, 52.0)
    c.circle(ex, ey, 3.2 * SCALE, eye_bg)
    c.circle(ex + 0.6 * SCALE, ey + 0.2 * SCALE, 1.6 * SCALE, INK)
    c.circle(ex + 1.2 * SCALE, ey - 0.3 * SCALE, 0.55 * SCALE, eye_bg)
    c.fill(tx(MOUTH), tail)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "whale.png"
    sheet = Canvas(216 * 3, (255, 255, 255, 1.0), height=216)

    big = Canvas(216, BG)
    whale(big)
    sheet.paste(big, 0, 0)

    # 小尺寸：图标在桌面上实际也就这么大，用来看辨识度
    small = Canvas(216, BG)
    mini = Canvas(80, BG)
    whale(mini)
    small.paste(mini, 68, 68)
    sheet.paste(small, 216, 0)

    mono = Canvas(216, (24, 26, 32, 1.0))
    whale(mono, mono=True)
    sheet.paste(mono, 432, 0)

    sheet.save(out)
    print("saved", out)


if __name__ == "__main__":
    main()
