import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayDeque;

/**
 * 图标工厂：把一张插画源图加工成 Android 自适应图标所需的全套位图。
 *
 * 只用 JDK 自带的 ImageIO，不引第三方依赖 —— 这台机器上没有 PIL / ImageMagick。
 *
 * 用法：
 *   java tools/IconForge.java inspect <src.png>
 *   java tools/IconForge.java build   <src.png> <resDir>
 */
public final class IconForge {

    /** 自适应图标画布是 108dp，内容安全区是居中的 66dp 圆。 */
    private static final int CANVAS_DP = 108;

    /** 人物可占的最大高度（dp）。低于 66 会很空，高于 76 会被圆角切到脚。 */
    private static final double CONTENT_DP = 66.0;

    private static final int[][] DENSITIES = {
            {1, 108}, {2, 162}, {3, 216}, {4, 324}, {6, 432},
    };
    private static final String[] DENSITY_DIRS = {
            "mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi", "mipmap-xxhdpi", "mipmap-xxxhdpi",
    };

    public static void main(String[] args) throws Exception {
        if (args.length >= 2 && args[0].equals("inspect")) {
            inspect(new File(args[1]));
            return;
        }
        if (args.length >= 3 && args[0].equals("build")) {
            build(new File(args[1]), new File(args[2]));
            return;
        }
        System.err.println("usage: inspect <png> | build <png> <resDir>");
        System.exit(2);
    }

    // ── 检查 ──────────────────────────────────────────────────────────────────

    private static void inspect(File src) throws Exception {
        BufferedImage img = ImageIO.read(src);
        int w = img.getWidth(), h = img.getHeight();
        System.out.println("size: " + w + "x" + h);

        System.out.println("corners: " + rgba(img, 0, 0) + " " + rgba(img, w - 1, 0)
                + " " + rgba(img, 0, h - 1) + " " + rgba(img, w - 1, h - 1));
        System.out.println("center:  " + rgba(img, w / 2, h / 2));

        // 外圈平均：判断是不是有一层卡片边框
        long r = 0, g = 0, b = 0, a = 0;
        int n = 0;
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < 2; y++) {
                int p = img.getRGB(x, y);
                a += (p >>> 24) & 0xFF; r += (p >> 16) & 0xFF; g += (p >> 8) & 0xFF; b += p & 0xFF;
                n++;
            }
        }
        System.out.println("top ring avg: a=" + a / n + " rgb=" + r / n + "," + g / n + "," + b / n);

        // alpha 包围盒
        int minX = w, minY = h, maxX = -1, maxY = -1, opaque = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int alpha = (img.getRGB(x, y) >>> 24) & 0xFF;
                if (alpha > 8) {
                    opaque++;
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                }
            }
        }
        System.out.println("alpha bbox: " + minX + "," + minY + " -> " + maxX + "," + maxY
                + "  (" + (maxX - minX + 1) + "x" + (maxY - minY + 1) + ")");
        System.out.println("opaque px: " + opaque + " / " + (w * h)
                + String.format(" (%.1f%%)", opaque * 100.0 / (w * h)));
    }

    private static String rgba(BufferedImage img, int x, int y) {
        int p = img.getRGB(x, y);
        return String.format("#%02X%02X%02X a=%d", (p >> 16) & 0xFF, (p >> 8) & 0xFF, p & 0xFF,
                (p >>> 24) & 0xFF);
    }

    // ── 生成 ──────────────────────────────────────────────────────────────────

    private static void build(File src, File resDir) throws Exception {
        BufferedImage raw = ImageIO.read(src);
        // 源图本来就带透明通道（插画直出）时不要再去抠底：那会连白色描边一起吃掉
        boolean alreadyTransparent = alphaExtrema(raw) == 0;
        System.out.println("already transparent: " + alreadyTransparent);

        BufferedImage img = alreadyTransparent ? raw : inset(raw, 0.055);
        BufferedImage keyed = alreadyTransparent ? withOpaqueRgb(img) : floodBackground(img);
        System.out.println("after key: " + java.util.Arrays.toString(alphaBox(keyed)));
        keyed = largestComponent(keyed);
        keyed = despeckle(keyed);
        keyed = thinFilter(keyed);
        System.out.println("after thin: " + java.util.Arrays.toString(alphaBox(keyed)));
        BufferedImage art = trim(keyed, denseBox(keyed, 4));
        System.out.println("art: " + art.getWidth() + "x" + art.getHeight());

        // 按"高度占 CONTENT_DP"缩放到 108dp 画布中央
        double scale = CONTENT_DP / Math.max(art.getWidth(), art.getHeight());

        for (int i = 0; i < DENSITIES.length; i++) {
            int px = DENSITIES[i][1];
            BufferedImage canvas = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = canvas.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            double targetW = art.getWidth() * scale * px / CANVAS_DP;
            double targetH = art.getHeight() * scale * px / CANVAS_DP;
            double dx = (px - targetW) / 2.0;
            double dy = (px - targetH) / 2.0 - px * 0.01;
            g.drawImage(art, (int) Math.round(dx), (int) Math.round(dy),
                    (int) Math.round(targetW), (int) Math.round(targetH), null);
            g.dispose();

            // 放大之后再锐化，否则先锐化会被插值糊掉
            BufferedImage sharp = sharpen(canvas);

            File dir = new File(resDir, DENSITY_DIRS[i]);
            dir.mkdirs();
            ImageIO.write(sharp, "png", new File(dir, "ic_launcher_foreground.png"));
            ImageIO.write(monochrome(sharp), "png", new File(dir, "ic_launcher_monochrome.png"));
            System.out.println("wrote " + DENSITY_DIRS[i] + " @ " + px + "px");

            if (px == 432) preview(sharp, new File("tools/icon_preview.png"));
        }
    }

    /** 最小 alpha 值，用来判断源图是不是已经抠好了底。 */
    private static int alphaExtrema(BufferedImage img) {
        int min = 255;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                min = Math.min(min, (img.getRGB(x, y) >>> 24) & 0xFF);
                if (min == 0) return 0;
            }
        }
        return min;
    }

    /** 把透明像素的 RGB 清成 0，避免插值时把杂色拖进轮廓。 */
    private static BufferedImage withOpaqueRgb(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = src.getRGB(x, y);
                int a = (p >>> 24) & 0xFF;
                out.setRGB(x, y, a == 0 ? 0 : (0xFF000000 | (p & 0x00FFFFFF)));
            }
        }
        return out;
    }

    /** 四周内缩：卡片那圈圆角描边永远贴在最外层，先切掉一圈省得后面跟它纠缠。 */
    private static BufferedImage inset(BufferedImage src, double fraction) {
        int pad = (int) Math.round(Math.min(src.getWidth(), src.getHeight()) * fraction);
        int w = src.getWidth() - pad * 2, h = src.getHeight() - pad * 2;
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, -pad, -pad, null);
        g.dispose();
        return out;
    }

    /** 出一张"桌面会长成什么样"的预览：底色 + 圆形遮罩，用来肉眼验收。 */
    private static void preview(BufferedImage fg, File out) throws Exception {
        int px = fg.getWidth();
        BufferedImage canvas = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0xEA, 0xF1, 0xFB));
        g.fillRect(0, 0, px, px);
        g.drawImage(fg, 0, 0, null);
        g.dispose();

        BufferedImage masked = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
        Graphics2D m = masked.createGraphics();
        m.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        m.setClip(new java.awt.geom.Ellipse2D.Float(px * 0.06f, px * 0.06f,
                px * 0.88f, px * 0.88f));
        m.drawImage(canvas, 0, 0, null);
        m.dispose();
        ImageIO.write(masked, "png", out);
        System.out.println("preview -> " + out.getPath());
    }

    /**
     * 从四边向内做区域生长，抠掉卡片底色。
     *
     * 纯色阈值抠不干净的原因：卡片底色是一条浅蓝→白的渐变，单点比较会把
     * 远离取样点的部分留在图里。区域生长只看"相邻像素差多少"，渐变每步都很小
     * 所以能一路走到底，而浅色描边碰到白色蕾丝时色差 20 级以上，自然就停下了。
     */
    private static BufferedImage floodBackground(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getRGB(0, 0, w, h, px, 0, w);

        boolean[] bg = new boolean[w * h];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int x = 0; x < w; x++) {
            push(queue, bg, x, 0, w);
            push(queue, bg, x, h - 1, w);
        }
        for (int y = 0; y < h; y++) {
            push(queue, bg, 0, y, w);
            push(queue, bg, w - 1, y, w);
        }

        while (!queue.isEmpty()) {
            int idx = queue.poll();
            int x = idx % w, y = idx / w;
            int here = px[idx];
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int[] d : dirs) {
                int nx = x + d[0], ny = y + d[1];
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                int nIdx = ny * w + nx;
                if (bg[nIdx]) continue;
                if (colorDist(here, px[nIdx]) <= 8) {
                    bg[nIdx] = true;
                    queue.add(nIdx);
                }
            }
        }

        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        out.setRGB(0, 0, w, h, px, 0, w);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int idx = y * w + x;
                int p = px[idx];
                if (bg[idx]) {
                    out.setRGB(x, y, p & 0x00FFFFFF);
                } else if (touchesBg(bg, x, y, w, h)) {
                    // 边缘一像素做半透明，缩放后不会出现锯齿硬边
                    int a = ((p >>> 24) & 0xFF) * 3 / 4;
                    out.setRGB(x, y, (a << 24) | (p & 0x00FFFFFF));
                } else {
                    out.setRGB(x, y, p | 0xFF000000);
                }
            }
        }
        return out;
    }

    private static void push(ArrayDeque<Integer> q, boolean[] bg, int x, int y, int w) {
        int idx = y * w + x;
        if (!bg[idx]) {
            bg[idx] = true;
            q.add(idx);
        }
    }

    private static boolean touchesBg(boolean[] bg, int x, int y, int w, int h) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx, ny = y + dy;
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                if (bg[ny * w + nx]) return true;
            }
        }
        return false;
    }

    private static int colorDist(int p, int q) {
        int r = ((p >> 16) & 0xFF) - ((q >> 16) & 0xFF);
        int g = ((p >> 8) & 0xFF) - ((q >> 8) & 0xFF);
        int b = (p & 0xFF) - (q & 0xFF);
        return (int) Math.sqrt(r * r + g * g + b * b);
    }

    private static BufferedImage chromaKey(BufferedImage src, int bg) {
        int br = (bg >> 16) & 0xFF, bg8 = (bg >> 8) & 0xFF, bb = bg & 0xFF;
        int w = src.getWidth(), h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = src.getRGB(x, y);
                int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
                double d = Math.sqrt((r - br) * (r - br) + (g - bg8) * (g - bg8) + (b - bb) * (b - bb));
                int alpha;
                if (d <= 9) alpha = 0;
                else if (d >= 24) alpha = 255;
                else alpha = (int) Math.round((d - 9) / 15.0 * 255);
                out.setRGB(x, y, (alpha << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return out;
    }

    /**
     * 细线过滤：5×5 邻域内不透明像素占比太低的，一律判为非主体。
     *
     * 卡片那圈圆角描边宽度只有 1px，区域生长和连通域都杀不掉它（它会贴着人物连成一片），
     * 但它的"稠密度"极低，一刀就能切干净。
     */
    private static BufferedImage thinFilter(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = src.getRGB(x, y);
                if (((p >>> 24) & 0xFF) <= 8) {
                    out.setRGB(x, y, p);
                    continue;
                }
                int hit = 0, total = 0;
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                        total++;
                        if (((src.getRGB(xx, yy) >>> 24) & 0xFF) > 8) hit++;
                    }
                }
                boolean keep = total > 0 && hit >= total * 0.44;
                out.setRGB(x, y, keep ? p : (p & 0x00FFFFFF));
            }
        }
        return out;
    }

    /**
     * 只保留最大的一块连通不透明区域。
     *
     * 卡片那圈圆角描边被区域生长切成若干条独立的弧线，和人物本体不连通，
     * 这一步把它们整条丢掉 —— 比按颜色过滤更可靠，也不会误伤白色蕾丝。
     */
    private static BufferedImage largestComponent(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        boolean[] seen = new boolean[w * h];
        int[] best = null;
        ArrayDeque<Integer> queue = new ArrayDeque<>();

        for (int start = 0; start < w * h; start++) {
            if (seen[start]) continue;
            if (((src.getRGB(start % w, start / w) >>> 24) & 0xFF) <= 8) continue;

            ArrayDeque<Integer> members = new ArrayDeque<>();
            seen[start] = true;
            queue.add(start);
            while (!queue.isEmpty()) {
                int idx = queue.poll();
                members.add(idx);
                int x = idx % w, y = idx / w;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                        int nIdx = ny * w + nx;
                        if (seen[nIdx]) continue;
                        if (((src.getRGB(nx, ny) >>> 24) & 0xFF) <= 8) continue;
                        seen[nIdx] = true;
                        queue.add(nIdx);
                    }
                }
            }
            if (best == null || members.size() > best.length) {
                best = new int[members.size()];
                int i = 0;
                for (int idx : members) best[i++] = idx;
            }
        }

        boolean[] keep = new boolean[w * h];
        if (best != null) for (int idx : best) keep[idx] = true;

        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = src.getRGB(x, y);
                out.setRGB(x, y, keep[y * w + x] ? p : (p & 0x00FFFFFF));
            }
        }
        return out;
    }

    /**
     * 稠密包围盒：只统计"某一列/某一行有足够多不透明像素"的位置。
     *
     * 源图是画廊卡片截图，四周有一圈 1px 的圆角描边，抠底色抠不掉。
     * 描边在任意一列最多占 2 个像素，所以拿阈值 4 一过就消失了。
     */
    private static int[] denseBox(BufferedImage img, int minCount) {
        int w = img.getWidth(), h = img.getHeight();
        int[] col = new int[w], row = new int[h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (((img.getRGB(x, y) >>> 24) & 0xFF) > 8) {
                    col[x]++;
                    row[y]++;
                }
            }
        }
        int minX = 0, maxX = w - 1, minY = 0, maxY = h - 1;
        while (minX < w && col[minX] < minCount) minX++;
        while (maxX > minX && col[maxX] < minCount) maxX--;
        while (minY < h && row[minY] < minCount) minY++;
        while (maxY > minY && row[maxY] < minCount) maxY--;
        if (maxX <= minX || maxY <= minY) return alphaBox(img);
        return new int[]{minX, minY, maxX, maxY};
    }

    /** 去掉抠图残留的孤立噪点：四周没有邻居的孤点直接判为背景。 */
    private static BufferedImage despeckle(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = src.getRGB(x, y);
                if (((p >>> 24) & 0xFF) <= 8) {
                    out.setRGB(x, y, p);
                    continue;
                }
                int near = 0;
                for (int dy = -1; dy <= 1 && near < 3; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0) continue;
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                        if (((src.getRGB(xx, yy) >>> 24) & 0xFF) > 8) near++;
                    }
                }
                out.setRGB(x, y, near >= 3 ? p : (p & 0x00FFFFFF));
            }
        }
        return out;
    }

    /** 全透明包围盒，用来裁掉四周留白。 */
    private static int[] alphaBox(BufferedImage img) {        int w = img.getWidth(), h = img.getHeight();
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (((img.getRGB(x, y) >>> 24) & 0xFF) > 8) {
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < 0) return new int[]{0, 0, w - 1, h - 1};
        return new int[]{minX, minY, maxX, maxY};
    }

    private static BufferedImage trim(BufferedImage img, int[] box) {
        int w = box[2] - box[0] + 1, h = box[3] - box[1] + 1;
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(img, -box[0], -box[1], null);
        g.dispose();
        return out;
    }

    /**
     * 轻度锐化：源图只有 130 多像素，放大后边缘会发虚，补一点锐度。
     *
     * 透明像素的 RGB 是 0，直接参与卷积会在轮廓上拉出一圈黑边，
     * 所以碰到 alpha=0 的邻居就退回中心像素（edge extend）。
     */
    private static BufferedImage sharpen(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        double[] k = {0, -0.35, 0, -0.35, 2.4, -0.35, 0, -0.35, 0};
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int center = src.getRGB(x, y);
                int a = (center >>> 24) & 0xFF;
                if (a == 0) {
                    out.setRGB(x, y, center);
                    continue;
                }
                int cr = (center >> 16) & 0xFF, cg = (center >> 8) & 0xFF, cb = center & 0xFF;
                double r = 0, g = 0, b = 0;
                int idx = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = Math.min(w - 1, Math.max(0, x + dx));
                        int yy = Math.min(h - 1, Math.max(0, y + dy));
                        int p = src.getRGB(xx, yy);
                        int pr, pg, pb;
                        if (((p >>> 24) & 0xFF) == 0) {
                            pr = cr; pg = cg; pb = cb;
                        } else {
                            pr = (p >> 16) & 0xFF; pg = (p >> 8) & 0xFF; pb = p & 0xFF;
                        }
                        r += pr * k[idx];
                        g += pg * k[idx];
                        b += pb * k[idx];
                        idx++;
                    }
                }
                out.setRGB(x, y, (a << 24) | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b));
            }
        }
        return out;
    }

    private static int clamp(double v) {
        return (int) Math.max(0, Math.min(255, Math.round(v)));
    }

    /** 主题图标层：只要轮廓，纯白填充，靠 alpha 保留形状。 */
    private static BufferedImage monochrome(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int a = (src.getRGB(x, y) >>> 24) & 0xFF;
                // 细线（发丝、蕾丝）在纯轮廓里会糊掉，用 96 做阈值保留主体
                int alpha = a > 96 ? 255 : 0;
                out.setRGB(x, y, (alpha << 24) | 0xFFFFFF);
            }
        }
        return out;
    }
}
