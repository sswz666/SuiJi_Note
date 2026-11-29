package com.suiji.note;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * 卡片底：圆角底色 + 可选图片 + 蒙版 + 内侧发丝线。
 *
 * 卡片是画在**透明窗口**里的，所以边缘每一个半透明像素都会和窗外壁纸混色。
 * 以前那一圈白线就是从这里来的，两条路径：
 * 1) 底色 rounded rect 开抗锯齿，边界像素只有半格覆盖 → 半透明 → 窗外浅色壁纸一衬就是白边；
 * 2) 描边以边界为中心画，有一半落在卡外，而描边色是「底色掺 6% 黑」，本质还是纸白。
 *
 * 现在：先用**关掉抗锯齿**的底色铺一遍，边界像素要么整格填满、要么留空，
 * 不会再有半透明像素；之后所有抗锯齿绘制都落在不透明底色上，边缘只会更实。
 * 图片铺满整张卡（不再内缩），描边整条缩进卡内半个线宽，卡外一点颜色都不留。
 *
 * 底色由调用方给成「图片平均色」时（见 NoteCardView.rebuildBackground），
 * 边缘即使有 1px 的过渡也和图同调，看不出接缝。
 */
class CardBgDrawable extends Drawable {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint image = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint veilPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF line = new RectF();
    private final Matrix matrix = new Matrix();

    private final int bg;
    private final int border;
    private final float radius;
    private final float strokeWidth;
    private final Bitmap pattern;
    private final float patternAlpha;
    private final int veil;
    private final float veilAlpha;

    private BitmapShader shader;
    private Bitmap shaderSource;
    private final Rect shaderBounds = new Rect();

    CardBgDrawable(int bg, int border, float radius, float strokeWidth,
                   Bitmap pattern, float patternAlpha) {
        this(bg, border, radius, strokeWidth, pattern, patternAlpha, 0, 0f);
    }

    CardBgDrawable(int bg, int border, float radius, float strokeWidth,
                   Bitmap pattern, float patternAlpha, int veil, float veilAlpha) {
        this.bg = bg;
        this.border = border;
        this.radius = radius;
        this.strokeWidth = strokeWidth;
        this.pattern = pattern;
        this.patternAlpha = patternAlpha;
        this.veil = veil;
        this.veilAlpha = veilAlpha;
        image.setAlpha(Math.round(255 * patternAlpha));
        veilPaint.setColor(veil);
    }

    @Override
    public void draw(Canvas c) {
        rect.set(getBounds());
        boolean hasArt = pattern != null && !pattern.isRecycled() && patternAlpha > 0f;

        fill.setColor(bg);
        // 第一遍：硬边。边界像素整格填充，卡外一格都不碰。
        fill.setAntiAlias(false);
        c.drawRoundRect(rect, radius, radius, fill);

        if (hasArt) {
            // 有图时不补第二遍抗锯齿：那一遍会把淡边画到卡外，又变成一圈晕。
            // 图的抗锯齿本身落在不透明底色上，混的是底色（= 图的平均色），看不出来。
            updateShader(rect);
            c.drawRoundRect(rect, radius, radius, image);
            if (veilAlpha > 0f) {
                veilPaint.setAlpha(Math.round(255 * veilAlpha));
                c.drawRoundRect(rect, radius, radius, veilPaint);
            }
        } else {
            // 纯色卡：补一遍抗锯齿把圆角磨顺。边缘混的是卡片自己的颜色，
            // 和整张卡同色，看不出边。
            fill.setAntiAlias(true);
            c.drawRoundRect(rect, radius, radius, fill);
        }

        // 发丝线整条缩进卡内：外沿正好贴边界，不会在透明区域留下半格
        if (strokeWidth > 0f) {
            float half = strokeWidth / 2f;
            line.set(rect);
            line.inset(half, half);
            float r = Math.max(0f, radius - half);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(strokeWidth);
            stroke.setColor(border);
            c.drawRoundRect(line, r, r, stroke);
        }
    }

    /** 尺寸或图案变化时重算缩放矩阵；平时不重复分配。 */
    private void updateShader(RectF b) {
        if (shader == null || shaderSource != pattern) {
            shader = new BitmapShader(pattern, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            shaderSource = pattern;
            image.setShader(shader);
            shaderBounds.setEmpty();
        }
        Rect ib = new Rect((int) b.left, (int) b.top, (int) b.right, (int) b.bottom);
        if (ib.equals(shaderBounds)) return;
        shaderBounds.set(ib);

        float bw = pattern.getWidth();
        float bh = pattern.getHeight();
        float scale = Math.max(b.width() / bw, b.height() / bh);
        matrix.reset();
        matrix.setScale(scale, scale);
        matrix.postTranslate(b.left + (b.width() - bw * scale) / 2f,
                b.top + (b.height() - bh * scale) / 2f);
        shader.setLocalMatrix(matrix);
    }

    /** 让 elevation 阴影跟着圆角走，而不是按矩形算。 */
    @Override
    public void getOutline(Outline o) {
        rect.set(getBounds());
        o.setRoundRect((int) Math.floor(rect.left), (int) Math.floor(rect.top),
                (int) Math.ceil(rect.right), (int) Math.ceil(rect.bottom), radius);
    }

    @Override
    public void setAlpha(int alpha) {
        // 整体透明度由窗口 / View 的 alpha 控制，这里不需要额外处理
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
    }

    @Override
    public int getOpacity() {
        return pattern == null ? PixelFormat.OPAQUE : PixelFormat.TRANSLUCENT;
    }
}
