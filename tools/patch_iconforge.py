import io, re

p = 'tools/IconForge.java'
s = io.open(p, encoding='utf-8').read()

old = """        BufferedImage img = inset(ImageIO.read(src), 0.055);
        BufferedImage keyed = floodBackground(img);"""
new = """        BufferedImage raw = ImageIO.read(src);
        // 源图本来就带透明通道（插画直出）时不要再去抠底：那会连白色描边一起吃掉
        boolean alreadyTransparent = alphaExtrema(raw) == 0;
        System.out.println("already transparent: " + alreadyTransparent);

        BufferedImage img = alreadyTransparent ? raw : inset(raw, 0.055);
        BufferedImage keyed = alreadyTransparent ? withOpaqueRgb(img) : floodBackground(img);"""
assert old in s, 'anchor 1 not found'
s = s.replace(old, new)

helper = """    /** 最小 alpha 值，用来判断源图是不是已经抠好了底。 */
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

    /** 四周内缩"""
anchor2 = """    /** 四周内缩"""
assert anchor2 in s, 'anchor 2 not found'
s = s.replace(anchor2, helper, 1)

io.open(p, 'w', encoding='utf-8').write(s)
print('patched ok')
