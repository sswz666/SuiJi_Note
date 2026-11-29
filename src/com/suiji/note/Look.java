package com.suiji.note;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.ExifInterface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 卡片外观：背景（纯色 / 插画 / 照片）+ 文字色 + 蒙版 + 由背景派生的主题色。
 *
 * 背景只有一种来源，不再是「底色 + 花纹」两套设置叠加：选了纯色就是纯色，
 * 选了图就是整张图铺满。这样设置页里不会出现「选了图之后底色还有啥用」的困惑。
 *
 * 可读性是这里最麻烦的一段。深色照片配深色字必然看不清，所以：
 * 1) 文字色默认「自动」：图片平均亮度低于 0.5 就当深色卡面，自动换象牙白字；
 * 2) 蒙版方向跟着文字走：深字盖纸白（把图提亮），浅字盖墨黑（压住高光）。
 *    只往一个方向盖是不行的 —— 深色图盖白会变成灰泥，颜色全丢；
 * 3) 蒙版强度可以在设置里按倍率微调，个别很花的图自己救一下。
 * 这是「自动深浅主题 + 方向自适应蒙层」的组合，不额外铺底板，尽量不挡画面。
 */
class Look {

    static final String PREF = "suiji_prefs";
    static final String KEY_SP = "body_sp";
    static final String KEY_CARD_BG = "card_bg";
    static final String KEY_INK = "ink";
    static final String KEY_PATTERN = "card_pattern";
    static final String KEY_KIND = "bg_kind";      // 0 纯色 / 1 插画 / 2 照片
    static final String KEY_VEIL = "veil_step";    // 0–20，10 为自动基准
    static final String KEY_BLUR = "bg_blur";      // 0–20，0 为不虚化
    static final String KEY_BOLD = "bold_body";

    /** 虚化滑块步数上限；每步 2px（按 1080 宽的背景图算）。 */
    static final int BLUR_MAX = 20;

    static final int SOLID = 0;
    static final int PATTERN = 1;
    static final int PHOTO = 2;

    /** 文字色「自动」：按背景明暗决定用墨黑还是象牙白。 */
    static final int AUTO_INK = -1;

    static final int DEFAULT_BG = 0xFFFDFCFF;
    static final int DEFAULT_INK = 0xFF1B1B1F;
    static final int LIGHT_INK = 0xFFF4F2EC;
    static final int DEFAULT_ACCENT = 0xFF4759B8;

    /** 浅色字用的蒙版色：偏蓝的黑，比纯黑柔和。 */
    private static final int DARK_VEIL = 0xFF101219;

    /** 照片按卡片比例存，1080×1440，够 3x 屏用，也不至于撑爆内存。 */
    static final int PHOTO_W = 1080;
    static final int PHOTO_H = 1440;
    private static final String PHOTO_NAME = "bg_photo.jpg";

    final int kind;
    final int bg;
    final int ink;
    final int accent;
    final String pattern;
    final Bitmap art;
    /** 蒙版不透明度：深字盖纸白、浅字盖墨黑，浓度随图片亮度浮动。 */
    final float veil;
    final int veilColor;
    /** 文字是浅色（深色卡面）。 */
    final boolean inkLight;
    /** 文字色是不是「自动」。 */
    final boolean autoInk;

    private Look(int kind, int bg, int inkPref, int veilStep, String pattern, Bitmap art) {
        this.kind = kind;
        this.bg = bg;
        this.pattern = pattern;
        this.art = art;

        float lum = art != null ? lumOf(art) : lumOfColor(bg);
        this.autoInk = inkPref == AUTO_INK;
        int resolved;
        if (autoInk) {
            // 纯色底也要按底色深浅来：以前只判断「有没有图」，选个深色纯色就变成深底深字
            resolved = lum < 0.50f ? LIGHT_INK : DEFAULT_INK;
        } else {
            resolved = inkPref;
        }
        this.ink = resolved;
        this.inkLight = lumOfColor(resolved) > 0.55f;

        float mult = 1f + (clamp(veilStep, 0, 20) - 10) * 0.06f;
        if (art == null) {
            // 纯色底配浅色字：把底色压暗，否则就是白底白字
            this.veilColor = DARK_VEIL;
            this.veil = inkLight ? clamp(0.46f * mult, 0f, 0.86f) : 0f;
        } else if (inkLight) {
            // 浅字：压高光，图越暗盖得越少（暗图本来就压得住白字）
            this.veilColor = DARK_VEIL;
            this.veil = clamp((0.28f + 0.34f * (1f - lum)) * mult, 0.08f, 0.82f);
        } else {
            // 深字：提亮整张图，图越暗盖得越多
            this.veilColor = 0xFFFFFFFF;
            this.veil = clamp((0.66f - 0.50f * lum) * mult, 0f, 0.82f);
        }

        this.accent = accentFor(bg, art, kind);
    }

    boolean isPhoto() {
        return kind == PHOTO;
    }

    // ------------------------------------------------------------------ 读取

    static Look load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        migrateInk(p);
        int bg = p.getInt(KEY_CARD_BG, DEFAULT_BG);
        int inkPref = p.getInt(KEY_INK, AUTO_INK);
        int veilStep = p.getInt(KEY_VEIL, 10);
        String pattern = p.getString(KEY_PATTERN, Patterns.NONE);
        if (pattern == null) pattern = Patterns.NONE;

        int kind = p.getInt(KEY_KIND, -1);
        if (kind < 0) {
            // 4.1 及更早只存了图案名，按「有没有图案」推断
            kind = pattern.isEmpty() ? SOLID : PATTERN;
        }
        if (kind == PATTERN && !Patterns.isValid(pattern)) kind = SOLID;
        if (kind == PHOTO && !hasPhoto(c)) kind = SOLID;

        return of(c, kind, bg, inkPref, veilStep, pattern, p.getInt(KEY_BLUR, 0));
    }

    static Look of(Context c, int kind, int bg, int inkPref, int veilStep, String pattern) {
        return of(c, kind, bg, inkPref, veilStep, pattern, 0);
    }

    /** 用一组显式参数算外观：设置页的实时预览走这里，和主界面同一套逻辑。 */
    static Look of(Context c, int kind, int bg, int inkPref, int veilStep, String pattern,
                   int blurStep) {
        Bitmap art = null;
        if (kind == PATTERN && Patterns.isValid(pattern)) {
            art = Patterns.load(c, pattern, PHOTO_H);
        } else if (kind == PHOTO) {
            art = loadPhoto(c);
        }
        if (art != null && blurStep > 0) {
            art = blurOf(art, Math.round(clamp(blurStep, 0, BLUR_MAX) * 2f));
        }
        return new Look(kind, bg, inkPref, veilStep, pattern, art);
    }

    /**
     * 4.3 的一次性迁移：以前的文字色是「从 5 个深色里挑一个」，深色照片上必然看不清。
     * 统一转成「自动」，纯色卡片解析出来还是墨黑，观感不变；图片卡片才会按明暗切浅字。
     * 用标记位保证只做一次，之后用户手动选的颜色不会再被覆盖。
     */
    static void migrateInk(SharedPreferences p) {
        if (p.getBoolean("ink_auto_v43", false)) return;
        android.content.SharedPreferences.Editor e = p.edit().putBoolean("ink_auto_v43", true);
        if (p.contains(KEY_INK)) e.putInt(KEY_INK, AUTO_INK);
        e.apply();
    }

    /** 正文加粗默认开着：卡片是隔着桌面看的，粗一点更好认。 */
    static boolean isBold(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_BOLD, true);
    }

    // ------------------------------------------------------------------ 照片

    static File photoFile(Context c) {
        return new File(c.getFilesDir(), PHOTO_NAME);
    }

    static boolean hasPhoto(Context c) {
        File f = photoFile(c);
        return f.exists() && f.length() > 0;
    }

    private static Bitmap photoCache;
    private static long photoStamp;

    static Bitmap loadPhoto(Context c) {
        File f = photoFile(c);
        if (!f.exists()) return null;
        long stamp = f.lastModified() ^ f.length();
        if (photoCache != null && !photoCache.isRecycled() && stamp == photoStamp) {
            return photoCache;
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        if (b != null) {
            photoCache = b;
            photoStamp = stamp;
        }
        return b;
    }

    /** 存盘并让缓存失效；下次 {@link #loadPhoto} 会读新图。 */
    static boolean savePhoto(Context c, Bitmap b) {
        OutputStream out = null;
        try {
            out = new FileOutputStream(photoFile(c));
            b.compress(Bitmap.CompressFormat.JPEG, 88, out);
            out.flush();
            photoCache = null;
            photoStamp = 0;
            blurSrc = null;    // 虚化结果跟着作废，别把上一张图的缓存留给新图
            blurOut = null;
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (out != null) try { out.close(); } catch (Exception ignored) { }
        }
    }

    /** 删掉导入的照片；下次 {@link #hasPhoto} 就是 false，界面回落成纯色。 */
    static void deletePhoto(Context c) {
        File f = photoFile(c);
        if (f.exists()) f.delete();
        photoCache = null;
        photoStamp = 0;
        blurSrc = null;
        blurOut = null;
    }

    // ------------------------------------------------------------------ 解码

    /**
     * 从相册读取：先按 bounds 算采样率（长边最多 1600px），再按 EXIF 摆正。
     * 直接解码原图在 4000 万像素的手机上会直接 OOM，所以必须先量尺寸。
     */
    static Bitmap decodeUri(Context c, android.net.Uri uri, int maxPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        InputStream in = null;
        try {
            in = c.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, bounds);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2;

        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b;
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try {
            in = c.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            b = BitmapFactory.decodeStream(in, null, o);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
        try {
            in = c.getContentResolver().openInputStream(uri);
            if (in != null) orientation = new ExifInterface(in).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (Exception ignored) {
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }

        if (b == null) return null;
        int deg = 0;
        if (orientation == ExifInterface.ORIENTATION_ROTATE_90) deg = 90;
        else if (orientation == ExifInterface.ORIENTATION_ROTATE_180) deg = 180;
        else if (orientation == ExifInterface.ORIENTATION_ROTATE_270) deg = 270;
        if (deg == 0) return b;
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.postRotate(deg);
        Bitmap rotated = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (rotated != b) b.recycle();
        return rotated;
    }

    // ------------------------------------------------------------------ 主题色

    /** 白底上要看得清：色相保留，饱和度提到 0.44 以上，明度压到 0.55–0.58。 */
    static int accentFor(int bg, Bitmap art, int kind) {
        int seed = art != null ? dominant(art) : bg;
        if (seed == 0) return DEFAULT_ACCENT;
        float[] hsv = new float[3];
        Color.colorToHSV(seed, hsv);
        if (hsv[1] < 0.045f) return DEFAULT_ACCENT;   // 近白 / 近灰，没有可用色相
        hsv[1] = 0.44f + 0.18f * Math.min(1f, hsv[1]);
        hsv[2] = kind == SOLID ? 0.55f : 0.58f;
        return Color.HSVToColor(hsv);
    }

    /**
     * 图片主色：缩到 32×32，丢掉近白 / 近黑 / 灰的像素，
     * 按 12 个 30° 色相桶累计权重（越鲜艳、越亮权重越高），取最重的桶求平均。
     * 没有彩色像素（黑白照片）时退回全体平均色。
     */
    private static int dominant(Bitmap src) {
        int w = 32;
        int h = Math.max(1, Math.round(32f * src.getHeight() / src.getWidth()));
        Bitmap small = Bitmap.createScaledBitmap(src, w, h, false);
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != src) small.recycle();

        double[] weight = new double[12];
        double[] sumR = new double[12];
        double[] sumG = new double[12];
        double[] sumB = new double[12];
        long allR = 0, allG = 0, allB = 0;
        int allN = 0;
        float[] hsv = new float[3];

        for (int p : px) {
            int r = (p >> 16) & 0xFF;
            int g = (p >> 8) & 0xFF;
            int b = p & 0xFF;
            allR += r; allG += g; allB += b; allN++;

            Color.colorToHSV(p, hsv);
            if (hsv[2] < 0.10f) continue;                       // 近黑
            if (hsv[1] < 0.12f) continue;                       // 灰
            if (hsv[2] > 0.94f && hsv[1] < 0.22f) continue;      // 近白
            int bin = (int) (hsv[0] / 30f) % 12;
            double wgt = 0.20 + hsv[1] * hsv[2];
            weight[bin] += wgt;
            sumR[bin] += r * wgt;
            sumG[bin] += g * wgt;
            sumB[bin] += b * wgt;
        }

        int best = -1;
        double bestW = 0;
        for (int i = 0; i < 12; i++) {
            if (weight[i] > bestW) {
                bestW = weight[i];
                best = i;
            }
        }
        if (best < 0 || bestW <= 0) {
            if (allN == 0) return 0;
            return Color.rgb((int) (allR / allN), (int) (allG / allN), (int) (allB / allN));
        }
        return Color.rgb(
                (int) (sumR[best] / bestW),
                (int) (sumG[best] / bestW),
                (int) (sumB[best] / bestW));
    }

    // ------------------------------------------------------------------ 亮度

    /** 感知亮度 0–1（Rec.709 系数，不做 sRGB 线性化，判断深浅够用）。 */
    static float lumOfColor(int c) {
        int r = (c >> 16) & 0xFF;
        int g = (c >> 8) & 0xFF;
        int b = c & 0xFF;
        return (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f;
    }

    /** 缩到 24×24 求平均亮度：比逐像素便宜两个数量级，对整图判断也够准。 */
    static float lumOf(Bitmap art) {
        int w = 24;
        int h = Math.max(1, Math.round(24f * art.getHeight() / art.getWidth()));
        Bitmap small = Bitmap.createScaledBitmap(art, w, h, false);
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != art) small.recycle();
        double sum = 0;
        for (int p : px) {
            sum += 0.2126 * ((p >> 16) & 0xFF) + 0.7152 * ((p >> 8) & 0xFF)
                    + 0.0722 * (p & 0xFF);
        }
        return (float) (sum / px.length / 255.0);
    }

    /** 设置页缩略图用的固定白蒙版：小方块里要看清画的是什么，不跟卡片走。 */
    static float veilFor(Bitmap art) {
        float v = 0.66f - 0.50f * lumOf(art);
        return clamp(v, 0.20f, 0.60f);
    }

    /**
     * 整张图的平均色。卡片底色用它兜底：图片铺满之后，边缘那 1px 的抗锯齿过渡
     * 混的是这个颜色，而不是纸白 —— 深色照片边上那圈白线就是这么没的。
     */
    static int avgColor(Bitmap art) {
        if (art == null || art.isRecycled()) return 0;
        int w = 16;
        int h = Math.max(1, Math.round(16f * art.getHeight() / art.getWidth()));
        Bitmap small = Bitmap.createScaledBitmap(art, w, h, false);
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != art) small.recycle();
        long r = 0, g = 0, b = 0;
        for (int p : px) {
            r += (p >> 16) & 0xFF;
            g += (p >> 8) & 0xFF;
            b += p & 0xFF;
        }
        int n = px.length;
        return Color.rgb((int) (r / n), (int) (g / n), (int) (b / n));
    }

    // ------------------------------------------------------------------ 虚化

    private static Bitmap blurSrc;
    private static Bitmap blurOut;
    private static int blurRadius;

    /**
     * 虚化：先缩到 1/4 再模糊，最后交给着色器放大回去。
     * 肉眼等价（大半径下小图放大本来就是糊的），计算量降到 1/16，
     * 而且只算一次、结果缓存，滑块拖动时不会每帧重算。
     */
    static Bitmap blurOf(Bitmap src, int radius) {
        if (src == null || radius <= 0) return src;
        if (blurOut != null && blurSrc == src && blurRadius == radius
                && !blurOut.isRecycled()) {
            return blurOut;
        }
        int w = Math.max(2, src.getWidth() / 4);
        int h = Math.max(2, src.getHeight() / 4);
        Bitmap scaled = Bitmap.createScaledBitmap(src, w, h, true);
        Bitmap work = scaled.copy(Bitmap.Config.ARGB_8888, true);
        if (work == null) return src;
        if (scaled != work) scaled.recycle();

        int[] px = new int[w * h];
        work.getPixels(px, 0, w, 0, 0, w, h);
        int r = Math.max(1, radius / 4);
        boxBlur(px, w, h, r);
        boxBlur(px, w, h, r);
        boxBlur(px, w, h, r);   // 三遍盒式 ≈ 高斯，看不出方块
        work.setPixels(px, 0, w, 0, 0, w, h);

        blurSrc = src;
        blurOut = work;
        blurRadius = radius;
        return work;
    }

    /** 可分离盒式模糊，滑动窗口累加，复杂度与半径无关。 */
    private static void boxBlur(int[] px, int w, int h, int r) {
        int[] tmp = new int[px.length];
        int n = 2 * r + 1;

        for (int y = 0; y < h; y++) {
            int row = y * w;
            int a = 0, cr = 0, cg = 0, cb = 0;
            for (int i = -r; i <= r; i++) {
                int p = px[row + clamp(i, 0, w - 1)];
                a += p >>> 24;
                cr += (p >> 16) & 0xFF;
                cg += (p >> 8) & 0xFF;
                cb += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                tmp[row + x] = ((a / n) << 24) | ((cr / n) << 16) | ((cg / n) << 8) | (cb / n);
                int add = px[row + Math.min(w - 1, x + r + 1)];
                int sub = px[row + Math.max(0, x - r)];
                a += (add >>> 24) - (sub >>> 24);
                cr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                cg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                cb += (add & 0xFF) - (sub & 0xFF);
            }
        }

        for (int x = 0; x < w; x++) {
            int a = 0, cr = 0, cg = 0, cb = 0;
            for (int i = -r; i <= r; i++) {
                int p = tmp[clamp(i, 0, h - 1) * w + x];
                a += p >>> 24;
                cr += (p >> 16) & 0xFF;
                cg += (p >> 8) & 0xFF;
                cb += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                px[y * w + x] = ((a / n) << 24) | ((cr / n) << 16) | ((cg / n) << 8) | (cb / n);
                int add = tmp[Math.min(h - 1, y + r + 1) * w + x];
                int sub = tmp[Math.max(0, y - r) * w + x];
                a += (add >>> 24) - (sub >>> 24);
                cr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                cg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                cb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
