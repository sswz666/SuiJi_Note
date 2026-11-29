package com.suiji.note;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.IOException;
import java.io.InputStream;

/**
 * 卡片图案素材。
 *
 * 素材是构建时由 SVG 转出来的 720×720 WebP，放在 assets/patterns 下 ——
 * Android 本身不解析 SVG，与其在运行时引入矢量渲染库，不如发布前转好位图：
 * 零依赖、零解析开销、体积也小（34 张合计不到 300KB）。
 *
 * 编号 p01–p34 与原始 1.svg–34.svg 一一对应。
 */
class Patterns {

    /** 空字符串表示「不用图案」，只显示纯色。 */
    static final String NONE = "";

    static final String[] NAMES = {
            "p01", "p02", "p03", "p04", "p05", "p06", "p07", "p08", "p09", "p10",
            "p11", "p12", "p13", "p14", "p15", "p16", "p17", "p18", "p19", "p20",
            "p21", "p22", "p23", "p24", "p25", "p26", "p27", "p28", "p29", "p30",
            "p31", "p32", "p33", "p34"
    };

    private static final int SOURCE_PX = 720;
    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(12 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap b) {
                    return b.getByteCount();
                }
            };

    /** 设置页小色块用的解码尺寸（够 60dp@3x）。 */
    static final int THUMB_PX = 180;

    static boolean isValid(String name) {
        if (name == null || name.isEmpty()) return false;
        for (String n : NAMES) if (n.equals(name)) return true;
        return false;
    }

    /** 按需解码；同一张图只解一次，超出缓存上限由 LruCache 自动淘汰。 */
    static Bitmap load(Context c, String name, int reqPx) {
        if (name == null || name.isEmpty()) return null;
        int sample = 1;
        while (SOURCE_PX / (sample * 2) >= Math.max(1, reqPx)) sample *= 2;
        String key = name + "@" + sample;

        Bitmap hit = CACHE.get(key);
        if (hit != null && !hit.isRecycled()) return hit;

        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        InputStream in = null;
        try {
            in = c.getAssets().open("patterns/" + name + ".webp");
            Bitmap b = BitmapFactory.decodeStream(in, null, o);
            if (b != null) CACHE.put(key, b);
            return b;
        } catch (IOException e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }
    }
}
