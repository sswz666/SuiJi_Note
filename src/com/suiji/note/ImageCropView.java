package com.suiji.note;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 换背景照片前的取景界面。
 *
 * 和设置面板一样，这是主界面里叠上来的一层 View，不是新 Activity ——
 * 新开 Activity 会把主界面推到后台、留下任务快照，透明窗口的快照恢复时会填白，
 * 那正是 3.14 白屏的成因。所以取景、缩放、拖动全在这一层里自己画。
 *
 * 裁剪框固定成卡片的比例（3:4），用户只需要缩放和拖动，
 * 不会出现「选了张竖图结果卡片中间只剩一条」的情况。
 * 输出按 {@link Look#PHOTO_W}×{@link Look#PHOTO_H} 采样，正好是框里看到的那块。
 */
class ImageCropView extends FrameLayout {

    interface OnDone {
        void onDone(Bitmap cropped);
    }

    private final CropCanvas canvas;

    ImageCropView(Activity host, Bitmap src, int accent, final OnDone done, final Runnable cancel) {
        super(host);
        setBackgroundColor(0xF2101014);
        setClickable(true);

        canvas = new CropCanvas(host, src);
        addView(canvas, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(host);
        title.setText("调整背景");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(16);
        title.setGravity(Gravity.CENTER);
        title.getPaint().setFakeBoldText(true);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 48));
        tlp.gravity = Gravity.TOP;
        tlp.topMargin = Ui.dp(host, 18);
        addView(title, tlp);

        TextView tip = new TextView(host);
        tip.setText("双指缩放 · 拖动取景");
        tip.setTextColor(0x8CFFFFFF);
        tip.setTextSize(12);
        tip.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 26));
        ilp.gravity = Gravity.TOP;
        ilp.topMargin = Ui.dp(host, 60);
        addView(tip, ilp);

        LinearLayout bar = new LinearLayout(host);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(host, 22), 0, Ui.dp(host, 22), 0);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 84));
        blp.gravity = Gravity.BOTTOM;
        blp.bottomMargin = Ui.dp(host, 10);
        addView(bar, blp);

        TextView no = new TextView(host);
        no.setText("取消");
        no.setTextColor(0xCCFFFFFF);
        no.setTextSize(15);
        no.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, Ui.dp(host, 48), 1f);
        nlp.rightMargin = Ui.dp(host, 12);
        no.setBackground(round(0x1FFFFFFF, 14, 0, 0));
        no.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                cancel.run();
            }
        });
        bar.addView(no, nlp);

        TextView yes = new TextView(host);
        yes.setText("使用");
        yes.setTextColor(0xFFFFFFFF);
        yes.setTextSize(15);
        yes.setGravity(Gravity.CENTER);
        yes.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams ylp = new LinearLayout.LayoutParams(0, Ui.dp(host, 48), 1.4f);
        yes.setBackground(round(accent, 14, 0, 0));
        yes.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                done.onDone(canvas.export());
            }
        });
        bar.addView(yes, ylp);
    }

    private android.graphics.drawable.GradientDrawable round(int color, int radiusDp,
                                                            int strokeDp, int strokeColor) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(Ui.dp(getContext(), radiusDp));
        if (strokeDp > 0) g.setStroke(Ui.dp(getContext(), strokeDp), strokeColor);
        return g;
    }

    // ------------------------------------------------------------------ 画布

    private static class CropCanvas extends View {

        private final Bitmap src;
        private final Matrix m = new Matrix();
        private final Matrix probe = new Matrix();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint dim = new Paint();
        private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF crop = new RectF();
        private final RectF mapped = new RectF();
        private final RectF srcRect = new RectF();
        private final ScaleGestureDetector scaleDetector;

        private float minScale = 1f;
        private float scaleValue = 1f;
        private float lastX, lastY;
        private boolean dragging;
        private float slop;

        CropCanvas(Context c, Bitmap src) {
            super(c);
            this.src = src;
            srcRect.set(0, 0, src.getWidth(), src.getHeight());
            slop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
            scaleDetector = new ScaleGestureDetector(c,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override
                        public boolean onScale(ScaleGestureDetector d) {
                            float next = clamp(scaleValue * d.getScaleFactor(),
                                    minScale, minScale * 5f);
                            float f = next / scaleValue;
                            scaleValue = next;
                            m.postScale(f, f, d.getFocusX(), d.getFocusY());
                            clampOffset();
                            invalidate();
                            return true;
                        }
                    });
        }

        private static float clamp(float v, float lo, float hi) {
            return v < lo ? lo : (v > hi ? hi : v);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            float barH = Ui.dp(getContext(), 96);
            float availH = Math.max(1, h - barH - Ui.dp(getContext(), 96));
            float cw = Math.min(w * 0.86f, availH * (float) Look.PHOTO_W / Look.PHOTO_H);
            float ch = cw * Look.PHOTO_H / Look.PHOTO_W;
            float cx = w / 2f;
            float cy = Ui.dp(getContext(), 96) + availH / 2f;
            crop.set(cx - cw / 2f, cy - ch / 2f, cx + cw / 2f, cy + ch / 2f);

            minScale = Math.max(cw / src.getWidth(), ch / src.getHeight());
            scaleValue = minScale;
            m.reset();
            m.postScale(minScale, minScale);
            m.postTranslate(crop.centerX() - src.getWidth() * minScale / 2f,
                    crop.centerY() - src.getHeight() * minScale / 2f);
            clampOffset();
        }

        /** 图片必须始终盖住裁剪框，否则框里会露出底色。 */
        private void clampOffset() {
            m.mapRect(mapped, srcRect);
            float dx = 0, dy = 0;
            if (mapped.left > crop.left) dx = crop.left - mapped.left;
            else if (mapped.right < crop.right) dx = crop.right - mapped.right;
            if (mapped.top > crop.top) dy = crop.top - mapped.top;
            else if (mapped.bottom < crop.bottom) dy = crop.bottom - mapped.bottom;
            if (dx != 0 || dy != 0) m.postTranslate(dx, dy);
        }

        @Override
        protected void onDraw(Canvas c) {
            c.drawBitmap(src, m, paint);

            dim.setColor(0xB4000000);
            int w = getWidth(), h = getHeight();
            c.drawRect(0, 0, w, crop.top, dim);
            c.drawRect(0, crop.bottom, w, h, dim);
            c.drawRect(0, crop.top, crop.left, crop.bottom, dim);
            c.drawRect(crop.right, crop.top, w, crop.bottom, dim);

            frame.setStyle(Paint.Style.STROKE);
            frame.setStrokeWidth(Ui.dp(getContext(), 1.5f));
            frame.setColor(0xE6FFFFFF);
            float r = Ui.dp(getContext(), 14);
            c.drawRoundRect(crop, r, r, frame);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            scaleDetector.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastX = e.getX();
                    lastY = e.getY();
                    dragging = true;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (dragging && !scaleDetector.isInProgress()) {
                        float dx = e.getX() - lastX;
                        float dy = e.getY() - lastY;
                        if (Math.abs(dx) + Math.abs(dy) > slop) {
                            m.postTranslate(dx, dy);
                            clampOffset();
                            invalidate();
                            lastX = e.getX();
                            lastY = e.getY();
                        }
                    }
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    dragging = false;
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                    // 抬起一根手指后重新对齐，避免剩下那根手指带出一段跳跃
                    lastX = e.getX();
                    lastY = e.getY();
                    dragging = true;
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    break;
                default:
                    break;
            }
            return true;
        }

        /** 把裁剪框内的画面按输出尺寸重绘一张。 */
        Bitmap export() {
            Bitmap out = Bitmap.createBitmap(Look.PHOTO_W, Look.PHOTO_H, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawColor(0xFFFDFCFF);
            probe.set(m);
            float k = Look.PHOTO_W / crop.width();
            probe.postScale(k, k);
            probe.postTranslate(-crop.left * k, -crop.top * k);
            c.drawBitmap(src, probe, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
            return out;
        }
    }
}
