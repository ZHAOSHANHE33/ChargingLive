"""出图标预览：方形蒙版 + 圆形蒙版 + 桌面小尺寸。"""
import math
import sys

sys.path.insert(0, r"C:\Users\18062\WorkBuddy\2026-11-28-01-00-05\charging-live\tools")
from render_icon import Canvas, whale, BG, WHITE

TILE = 240
SHEET = Canvas(TILE * 3, (255, 255, 255, 1.0), height=TILE)


def make(masked: bool, size: int = TILE) -> Canvas:
    c = Canvas(size, (255, 255, 255, 1.0))
    # 先铺一层白色圆角卡片底，模拟桌面白色图标底
    c.fill(
        "M 4,4 L 104,4 C 106,4 107,5 107,7 L 107,101 C 107,103 106,104 104,104 "
        "L 4,104 C 2,104 1,103 1,101 L 1,7 C 1,5 2,4 4,4 Z",
        WHITE,
    )
    whale(c)
    if masked:
        cx, cy, r = 54.0, 54.0, 50.0
        k = c.k
        for y in range(c.h):
            for x in range(c.w):
                dx = (x + 0.5) / k - cx
                dy = (y + 0.5) / k - cy
                if math.hypot(dx, dy) > r:
                    c.buf[y * c.w + x] = [255, 255, 255]
    return c


SHEET.paste(make(False), 0, 0)
SHEET.paste(make(True), TILE, 0)

small = Canvas(TILE, (255, 255, 255, 1.0))
mini = make(True, 56)
small.paste(mini, 92, 92)
SHEET.paste(small, TILE * 2, 0)

out = sys.argv[1] if len(sys.argv) > 1 else "icon_preview.png"
SHEET.save(out)
print("saved", out)
