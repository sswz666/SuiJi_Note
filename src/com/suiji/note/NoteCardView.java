package com.suiji.note;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.text.Editable;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ClickableSpan;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 一张卡片：顶部（时间 / 编号）、正文（浏览态 TextView + 编辑态 EditText 叠放）、底部（提示 / 清除）。
 * 卡片只负责渲染与命中判定，翻页、上浮、保存等由 MainActivity 控制。
 */
public class NoteCardView extends LinearLayout {

    public interface Listener {
        void onCardTap(NoteCardView card, String linkUrl);

        void onClear(NoteCardView card);

        /** 长按清除按钮：直接删掉当前卡片 */
        void onDeleteNote(NoteCardView card);

        /** 点击正文里的网址 */
        void onLinkTap(NoteCardView card, String url);

        void onEditFocusLost(NoteCardView card);

        /** 双指开始缩放字号：主界面要把可能已经起步的翻页/长按收掉 */
        void onPinchStart();

        /** 双指缩放结束，sp 为最终字号，主界面负责持久化 */
        void onPinchEnd(float sp);
    }

    /**
     * 触摸观察者。子 View（ScrollView / TextView）会吃掉 DOWN 之后的 UP，
     * 所以在 dispatchTouchEvent 这一层统一观察，主界面才能收到完整的点击与滑动。
     */
    public interface TouchObserver {
        void onCardTouch(MotionEvent event);
    }

    // 一次手势只允许一个方向：横向翻页，或者纵向滚正文。
    // 两者同时生效时，卡片一边横移、正文一边上下滚，看着就是卡片「抽一下」。
    private static final int AXIS_NONE = 0;
    private static final int AXIS_H = 1;
    private static final int AXIS_V = 2;
    private int axis = AXIS_NONE;
    private float axisDownX, axisDownY;
    private int axisSlop;

    // 双指捏合调字号
    private static final float SP_MIN = 12f;
    private static final float SP_MAX = 30f;
    private float bodySp = 17f;
    private boolean pinching;
    private float pinchDist0;
    private float pinchStartSp;

    private TextView label;
    private TextView indexView;
    private BodyTextView view;
    private TextView hintView;
    private View clearView;
    private EditText edit;
    private ScrollView scroll;
    private android.view.ViewGroup body;
    private android.view.View header;
    private android.view.View foot;
    private LinearLayout.LayoutParams bodyLp;
    private android.view.ViewGroup.LayoutParams editLp;
    private int boundIdx = -1;   // 当前正文绑定的是第几张卡

    private Listener listener;
    private TouchObserver touchObserver;
    private int accent;
    private int ink;
    private int hint;
    private int muted;
    private int skinBg;      // 当前底色：相同就不重建背景 drawable，避免每次 onResume 都换一次
    private Bitmap art;      // 背景图（插画或照片），null 表示纯色
    private float veil;      // 蒙版浓度
    private int veilColor = 0xFFFFFFFF;   // 蒙版色：深字盖纸白，浅字盖墨黑
    private boolean photoBg;
    private boolean bold;
    private boolean bgDirty = true;

    public NoteCardView(Context c) {
        this(c, null);
    }

    public NoteCardView(Context c, AttributeSet a) {
        super(c, a);
        setOrientation(VERTICAL);
        setBackgroundResource(R.drawable.bg_card);
        setElevation(Ui.dp(c, 14));
        int p = Ui.dp(c, 22);
        setPadding(p, Ui.dp(c, 20), p, Ui.dp(c, 15));

        accent = getResources().getColor(R.color.accent);
        ink = getResources().getColor(R.color.ink);
        hint = getResources().getColor(R.color.hint);
        muted = getResources().getColor(R.color.muted);

        LayoutInflater.from(c).inflate(R.layout.card, this, true);
        // card.xml 的根是 <merge>，merge 分支不会触发 onFinishInflate，
        // 所以代码里 new NoteCardView() 时不会自动绑定子控件，这里必须补一次
        init();
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        init();      // XML 布局方式下由系统回调
    }

    /** 幂等：XML 与代码两条创建路径都会调，只绑定一次。 */
    private void init() {
        if (label != null) return;
        label = (TextView) findViewById(R.id.label);
        indexView = (TextView) findViewById(R.id.index);
        view = (BodyTextView) findViewById(R.id.view);
        hintView = (TextView) findViewById(R.id.hint);
        clearView = (View) findViewById(R.id.clear);
        edit = (EditText) findViewById(R.id.edit);
        scroll = (ScrollView) findViewById(R.id.scroll);
        body = (android.view.ViewGroup) edit.getParent();
        bodyLp = (LinearLayout.LayoutParams) body.getLayoutParams();
        header = findViewById(R.id.header);
        foot = findViewById(R.id.foot);
        editLp = edit.getLayoutParams();
        axisSlop = Math.max(1, ViewConfiguration.get(getContext()).getScaledTouchSlop());
        // 默认字号以 XML 样式为准，之后由主界面用用户设置覆盖
        bodySp = px2sp(view.getTextSize());

        clearView.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) listener.onClear(NoteCardView.this);
            }
        });
        clearView.setOnLongClickListener(new OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (listener != null) listener.onDeleteNote(NoteCardView.this);
                return true;
            }
        });

        edit.setOnFocusChangeListener(new OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus && listener != null) listener.onEditFocusLost(NoteCardView.this);
            }
        });

        edit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                refreshFoot(s.toString());
            }
        });
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setTouchObserver(TouchObserver o) {
        touchObserver = o;
    }

    /** 正文字号（sp）：浏览态与编辑框必须用同一个值，否则进出编辑会跳字号。 */
    public void setBodyTextSize(float sp) {
        bodySp = Math.max(SP_MIN, Math.min(SP_MAX, sp));
        if (view != null) view.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySp);
        if (edit != null) edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySp);
    }

    /**
     * 一次换整套外观（设置页决定）。
     *
     * 底色用自绘的圆角矩形，而不是给 bg_card 上 tint：tint 会把整张 drawable
     * 连同描边一起染色，层次就没了。时间、编号、字数这些辅助文字不写死灰色，
     * 而是按比例从墨色调向底色，换到米黄、浅蓝底上也不会发灰看不清。
     *
     * 背景图按引用比较：同一张 Bitmap 不会重复搭 shader，onResume 里反复调用也不重建。
     */
    public void setLook(int bg, int inkColor, int accentColor, Bitmap art,
                        int veilColor, float veil, boolean photo) {
        if (bg == 0) bg = getResources().getColor(R.color.card);
        if (inkColor == 0) inkColor = getResources().getColor(R.color.ink);
        int oldAccent = accent;
        ink = inkColor;
        if (accentColor != 0) accent = accentColor;

        if (bg != skinBg || this.art != art || this.veil != veil
                || this.veilColor != veilColor || photo != photoBg || bgDirty) {
            skinBg = bg;
            this.art = art;
            this.veil = veil;
            this.veilColor = veilColor;
            this.photoBg = photo;
            rebuildBackground();
        }
        applyTextShadow();   // 文字色变了阴影方向也要跟着变

        // 辅助文字的灰阶从「实际卡面」推：深色卡面时靠近墨底，否则靠近底色
        boolean lightText = Look.lumOfColor(inkColor) > 0.55f;
        int base = lightText ? veilColor : bg;
        hint = Ui.blend(inkColor, base, 0.38f);
        muted = Ui.blend(inkColor, base, 0.24f);

        if (label != null) label.setTextColor(muted);
        if (indexView != null) indexView.setTextColor(Ui.blend(inkColor, bg, 0.45f));
        if (view != null) {
            boolean empty = view.getText() == null || view.getText().length() == 0;
            view.setTextColor(empty ? hint : ink);
            view.setHintTextColor(hint);
            if (oldAccent != accent) view.invalidate();   // 链接颜色按 accent 实时画
        }
        if (edit != null) {
            edit.setTextColor(ink);
            edit.setHintTextColor(hint);
        }
        if (hintView != null) hintView.setTextColor(hint);
        if (clearView instanceof ImageView) {
            ((ImageView) clearView).setColorFilter(Ui.blend(inkColor, bg, 0.42f),
                    android.graphics.PorterDuff.Mode.SRC_IN);
        }
    }

    private void rebuildBackground() {
        bgDirty = false;
        android.content.Context c = getContext();
        boolean hasArt = art != null && !art.isRecycled();
        // 有图时底色取图的平均色：边缘那 1px 抗锯齿过渡混的是它，不是纸白，
        // 深色照片边上的白线因此消失；描边也是它的加深版，而不是纸白掺黑。
        int base = hasArt ? Look.avgColor(art) : skinBg;
        setBackground(new CardBgDrawable(
                base,
                Ui.blend(0xFF000000, base, hasArt ? 0.14f : 0.06f),
                Ui.dp(c, 26), Math.max(1, Ui.dp(c, 1)),
                art, hasArt ? 1f : 0f,
                veilColor, hasArt ? veil : 0f));
        // card.xml 里正文区那层背景默认是白色，不跟着改就会在彩卡/图案中间留一块白
        if (body != null) {
            body.setBackgroundColor(hasArt ? android.graphics.Color.TRANSPARENT : skinBg);
        }
    }

    public void setBold(boolean on) {
        if (on == bold) return;
        bold = on;
        android.graphics.Typeface tf = on
                ? android.graphics.Typeface.DEFAULT_BOLD
                : android.graphics.Typeface.DEFAULT;
        if (view != null) view.setTypeface(tf);
        if (edit != null) edit.setTypeface(tf);
    }

    /**
     * 有图时给正文加一层极淡的文字阴影：浅字配深影、深字配浅影。
     * 只补一点点，对付照片里正好在字后面的高光/暗块，不改变整体观感。
     */
    private void applyTextShadow() {
        boolean on = art != null && !art.isRecycled();
        float radius = Ui.dp(getContext(), on ? 0.9f : 0f);
        int color = Look.lumOfColor(ink) > 0.55f ? 0x66000000 : 0x40FFFFFF;
        int dy = Ui.dp(getContext(), on ? 0.5f : 0f);
        if (view != null) view.setShadowLayer(radius, 0, dy, color);
        if (edit != null) edit.setShadowLayer(radius, 0, dy, color);
    }

    /**
     * 紧凑编辑：横屏时窗口本来就矮，键盘再占掉半屏，
     * 页眉、页脚、外边距全是浪费——收起来只留正文，能多写三四行。
     */
    public void setCompactEdit(boolean compact) {
        if (header != null) header.setVisibility(compact ? GONE : VISIBLE);
        if (foot != null) foot.setVisibility(compact ? GONE : VISIBLE);
        int p = Ui.dp(getContext(), compact ? 14 : 22);
        setPadding(p, Ui.dp(getContext(), compact ? 12 : 20),
                p, Ui.dp(getContext(), compact ? 10 : 15));
        if (bodyLp != null) {
            int top = Ui.dp(getContext(), compact ? 0 : 15);
            if (bodyLp.topMargin != top) {
                bodyLp.topMargin = top;
                body.setLayoutParams(bodyLp);
            }
        }
    }

    private float px2sp(float px) {
        float d = getResources().getDisplayMetrics().scaledDensity;
        return d > 0 ? px / d : px;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();

        // 第二根手指落下 = 双指捏合调字号。整段手势由卡片接管：
        // 既不翻页也不滚正文，否则捏合时卡片会跟着横向跑、文字同时上下滚。
        if (!pinching && action == MotionEvent.ACTION_POINTER_DOWN
                && event.getPointerCount() >= 2
                && !isEditing() && !isTextSelecting()) {
            startPinch(event);
        }
        if (pinching) {
            handlePinch(event);
            return true;
        }

        // UP / CANCEL 必须在子 View 处理完之后再通知：
        // 可选中 TextView 会在抬手时把焦点抢过去，若我们先 enterEdit，
        // EditText 会立刻失焦并触发「编辑结束」，表现为点了没反应。
        boolean after = action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL;

        // 方向必须先定，观察者（主界面）拿到的判定才不会和子 View 打架
        if (action == MotionEvent.ACTION_DOWN) {
            axisDownX = event.getRawX();
            axisDownY = event.getRawY();
            axis = AXIS_NONE;
        } else if (action == MotionEvent.ACTION_MOVE) {
            updateAxis(event);
        }

        if (touchObserver != null && !after) {
            notifyTouch(event);
        }

        boolean handled;
        if (axis == AXIS_H && !isEditing()) {
            // 已经判定为横向翻页：事件到此为止，不再往下发给 ScrollView。
            // 否则用户在横滑时手指轻微上下偏一点，正文就会跟着滚，
            // 卡片一边位移一边滚字，看起来就是莫名其妙地抽一下。
            handled = true;
        } else {
            handled = super.dispatchTouchEvent(event);
        }

        if (touchObserver != null && after) {
            notifyTouch(event);
        }
        if (after) axis = AXIS_NONE;
        return handled;
    }

    /**
     * 定方向：超过一个 touchSlop 时，看横向位移是不是明显占优。
     * 斜着起步一律算纵向（滚正文），宁可少翻一页，也不要横竖一起动。
     */
    private void updateAxis(MotionEvent event) {
        if (axis != AXIS_NONE) return;
        // 编辑态交给输入框；正在拖选字手柄时交给系统，这两种都不能被抢
        if (isEditing() || isTextSelecting()) {
            axis = AXIS_V;
            return;
        }
        float dx = Math.abs(event.getRawX() - axisDownX);
        float dy = Math.abs(event.getRawY() - axisDownY);
        if (dx < axisSlop && dy < axisSlop) return;
        if (dx > dy * 1.3f) {
            axis = AXIS_H;
            cancelChildGesture(event);
        } else {
            axis = AXIS_V;
        }
    }

    /** 给子 View 补一个 CANCEL，让 ScrollView 立刻停手（否则它会保持按下/惯性状态）。 */
    private void cancelChildGesture(MotionEvent event) {
        try {
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------- 双指缩放

    private void startPinch(MotionEvent event) {
        pinching = true;
        axis = AXIS_V;                  // 这一整段手势都不再参与翻页判定
        pinchDist0 = span(event);
        pinchStartSp = bodySp;
        cancelChildGesture(event);      // 正文立刻停止滚动
        try {
            if (listener != null) listener.onPinchStart();
        } catch (Throwable t) {
            android.util.Log.e("Suiji", "pinch start failed", t);
        }
    }

    private void handlePinch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE) {
            if (event.getPointerCount() < 2 || pinchDist0 <= 1f) return;
            float ratio = span(event) / pinchDist0;
            float sp = Math.max(SP_MIN, Math.min(SP_MAX, pinchStartSp * ratio));
            sp = Math.round(sp * 2f) / 2f;              // 0.5sp 一档，减少无谓重排
            if (Math.abs(sp - bodySp) >= 0.49f) setBodyTextSize(sp);
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            notifyPinchEnd();           // 抬起一根手指就落盘，不等最后一根
        } else if (action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL) {
            pinching = false;           // 最后一根离开，手势彻底结束
            notifyPinchEnd();
        }
    }

    private void notifyPinchEnd() {
        try {
            if (listener != null) listener.onPinchEnd(bodySp);
        } catch (Throwable t) {
            android.util.Log.e("Suiji", "pinch end failed", t);
        }
    }

    /** 两指间距（像素）。 */
    private float span(MotionEvent e) {
        if (e.getPointerCount() < 2) return 0f;
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    /** 本次手势是否已锁定为横向翻页。 */
    public boolean isHorizontalGesture() {
        return axis == AXIS_H;
    }

    /** 本次手势是否已锁定为纵向滚动正文。 */
    public boolean isVerticalGesture() {
        return axis == AXIS_V;
    }

    private void notifyTouch(MotionEvent event) {
        try {
            touchObserver.onCardTouch(event);
        } catch (Throwable t) {
            // 不再静默吞掉：手势逻辑出错必须留痕，否则界面会"没反应"却查不出原因
            android.util.Log.e("Suiji", "touch handler failed", t);
        }
    }

    public boolean isEditing() {
        return edit != null && edit.getVisibility() == VISIBLE;
    }

    /** 正文是否真的选中了一段文字（折叠光标不算）。 */
    public boolean isTextSelecting() {
        try {
            return view != null && view.hasRangeSelection();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 这一下点击是不是用来「取消选区」的。
     * 是则清掉选区并返回 true，主界面不该把这下当成「点卡片进编辑」。
     */
    public boolean consumeSelectionTap() {
        if (!isTextSelecting()) return false;
        clearBodySelection();
        return true;
    }

    /** 清掉正文选区（供主界面在新手势开始时调用）。 */
    public void clearSelection() {
        clearBodySelection();
    }

    /** 清掉正文选区：进入编辑前调用，避免退出编辑后还残留高亮。 */
    private void clearBodySelection() {
        try {
            if (view != null) view.clearSelectionQuietly();
        } catch (Throwable ignored) {
        }
    }

    public EditText editText() {
        return edit;
    }

    /** 浏览态渲染。 */
    public void bind(String text, String labelText, int idx) {
        init();      // 兜底：任何创建路径都保证控件已绑定
        // 换到另一张卡片时先把正文滚回顶部：ScrollView 会保留上一张的滚动位置，
        // 新内容先按旧位置布局再被夹回边界，看起来就是文字上下抽动一下。
        if (idx != boundIdx) {
            boundIdx = idx;
            resetBodyScroll();
        }
        label.setText(labelText);
        indexView.setText(String.valueOf(idx));

        boolean blank = TextUtils.isEmpty(text) || text.trim().length() == 0;
        if (blank) {
            // 占位提示必须走 hint：用 setText 写进去就成了真实文本，
            // 会被长按选中、复制，还会被当成「有内容」
            view.setSelectable(false);
            view.setTextColor(hint);
            view.setHintTextColor(hint);
            view.setHint("记下此刻…");
            view.setText("");
            hintView.setText("");
        } else {
            view.setHint(null);
            view.setTextColor(ink);
            view.setText(linkify(text));
            view.setSelectable(true);     // 有正文才允许长按选中
            hintView.setText(count(text) + " 字");
        }
    }

    /** 正文滚回顶部（布局前后各做一次，防止测量完成后又被旧位置带偏）。 */
    private void resetBodyScroll() {
        try {
            scroll.scrollTo(0, 0);
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        scroll.scrollTo(0, 0);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * 点正文时算光标该落在哪个字符上。
     *
     * 浏览态和编辑态的正文用同一个宽度、同一个字号，所以这里量出来的偏移
     * 可以直接给 EditText 用。返回 -1 表示「不在正文范围内」，由调用方
     * 退回默认的「放到末尾」——点页眉、页脚、卡片下方空白都属于这种。
     */
    public int caretForTap(float screenX, float screenY) {
        if (view == null || view.getVisibility() != VISIBLE) return -1;
        Layout l = view.getLayout();
        if (l == null || l.getLineCount() <= 0) return -1;

        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        float x = screenX - loc[0] - view.getTotalPaddingLeft();
        float y = screenY - loc[1] - view.getTotalPaddingTop();

        // 上下留一点容差：贴着第一行上方或最后一行下方的点击仍然算「点在文字上」
        float tol = Ui.dp(getContext(), 6);
        if (y < -tol || y > l.getHeight() + tol) return -1;

        int line = l.getLineForVertical((int) Math.max(0f, Math.min(y, l.getHeight() - 1f)));
        int off = l.getOffsetForHorizontal(line, Math.max(0f, x));
        return Math.max(0, Math.min(off, view.getText().length()));
    }

    /** 进入编辑；caret 为 -1 时光标放到末尾。 */
    public void beginEdit(String text) {
        beginEdit(text, -1);
    }

    public void beginEdit(String text, int caret) {
        clearBodySelection();
        if (edit.getParent() == null) body.addView(edit, editLp);
        edit.setText(text);
        if (!TextUtils.isEmpty(text)) {
            edit.setSelection(caret < 0 ? text.length() : Math.min(caret, text.length()));
        }
        edit.setHint("记下此刻…");
        scroll.setVisibility(GONE);
        edit.setVisibility(VISIBLE);
        edit.requestFocus();
        refreshFoot(text);
    }

    public void endEdit() {
        try {
            edit.clearComposingText();
        } catch (Exception ignored) {
        }
        edit.setText("");
        edit.setVisibility(GONE);
        // 直接从视图树摘掉输入框：某些 ROM 上它转为 GONE 会在原地留下一层残影
        if (edit.getParent() != null) {
            editLp = edit.getLayoutParams();
            body.removeView(edit);
        }
        scroll.setVisibility(VISIBLE);
        // 焦点留在可选中正文上会触发 Android 8+ 的默认焦点高亮，整块正文变灰
        view.clearFocus();
        scroll.clearFocus();
        hintView.setTextColor(hint);
        body.invalidate();
        invalidate();
    }

    public void refreshFoot(String text) {
        hintView.setTextColor(isEditing() ? muted : hint);
        String t = text == null ? "" : text;
        hintView.setText(t.trim().isEmpty() ? "" : count(t) + " 字");
    }

    /**
     * 是否点上了正文里的网址；是则弹窗询问并返回 true。
     *
     * 只靠 getOffsetForHorizontal 会把范围放得很大：
     * - 点在正文下方的空白处，getLineForVertical 仍会返回最后一行；
     * - 点在某行文字右侧的空白处，光标会吸附到行末，而 off == 链接末尾时
     *   getSpans(off, off) 依然能命中该链接。
     * 所以这里补三道判定：竖向在行内、横向在行内、且落在链接字符的横向范围内。
     */
    public boolean handleLinkTap(float screenX, float screenY) {
        if (isEditing()) return false;          // 编辑态不拦点击，交给输入框
        Layout l = view.getLayout();
        if (l == null || l.getLineCount() <= 0) return false;

        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        float x = screenX - loc[0] - view.getTotalPaddingLeft();
        float y = screenY - loc[1] - view.getTotalPaddingTop();
        if (x < 0 || y < 0) return false;

        int line = l.getLineForVertical((int) y);
        if (line < 0 || line >= l.getLineCount()) return false;

        float tol = Ui.dp(getContext(), 6);
        // 1) 竖向必须真的落在这一行的高度内，正文下方的大片空白不算
        if (y < l.getLineTop(line) - tol || y > l.getLineBottom(line) + tol) return false;
        // 2) 横向必须落在这一行文字的宽度内，行尾右侧的空白不算
        float lineLo = Math.min(l.getLineLeft(line), l.getLineRight(line));
        float lineHi = Math.max(l.getLineLeft(line), l.getLineRight(line));
        if (x < lineLo - tol || x > lineHi + tol) return false;

        int off = l.getOffsetForHorizontal(line, x);
        CharSequence cs = view.getText();
        if (!(cs instanceof Spanned)) return false;
        Spanned sp = (Spanned) cs;
        ClickableSpan[] spans = sp.getSpans(off, off, ClickableSpan.class);
        for (ClickableSpan span : spans) {
            int s = sp.getSpanStart(span);
            int e = sp.getSpanEnd(span);
            if (off < s || off > e) continue;
            // 3) 光标吸附到链接末尾时，用字符的横向范围再确认一次。
            //    链接跨行时只取「落在当前行」的那一段，避免用到另一行的坐标。
            int ls = l.getLineStart(line);
            int le = l.getLineEnd(line);
            int vs = Math.max(s, ls);
            int ve = Math.min(e, le);
            if (vs >= ve) continue;         // 这一行没有链接的字符，换下一个 span
            float x1 = l.getPrimaryHorizontal(vs);
            // 关键：链接跨行时 ve 正好是本行末尾，而 getPrimaryHorizontal(ve)
            // 拿到的是「下一行行首」的坐标（≈0）。直接拿它当右边界，
            // 区间会变成 [0, 链接起点]，于是第一行的链接怎么点都不中，
            // 只有第二行能用。这里对「落到行末」的情况改用本行文字右边界。
            float x2 = ve >= le ? l.getLineRight(line) : l.getPrimaryHorizontal(ve);
            x1 = Math.max(x1, lineLo);
            x2 = Math.min(x2, lineHi);
            float lo = Math.min(x1, x2);
            float hi = Math.max(x1, x2);
            if (x < lo - tol || x > hi + tol) continue;

            if (span instanceof LinkSpan && listener != null) {
                listener.onLinkTap(this, ((LinkSpan) span).url);
            } else {
                span.onClick(view);
            }
            return true;
        }
        return false;
    }

    public boolean isClearHit(float screenX, float screenY) {
        return hit(clearView, screenX, screenY);
    }

    public boolean containsPoint(float screenX, float screenY) {
        return hit(this, screenX, screenY);
    }

    private static boolean hit(View v, float sx, float sy) {
        if (v == null || v.getVisibility() != VISIBLE) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return sx >= loc[0] && sx <= loc[0] + v.getWidth()
                && sy >= loc[1] && sy <= loc[1] + v.getHeight();
    }

    private int count(String s) {
        return s.replaceAll("\\s", "").length();
    }

    private CharSequence linkify(String text) {
        SpannableString ss = new SpannableString(text);
        for (Links.Link link : Links.find(text)) {
            ss.setSpan(new LinkSpan(link.url), link.start, link.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return ss;
    }

    private class LinkSpan extends ClickableSpan {
        private final String url;

        LinkSpan(String url) {
            this.url = url;
        }

        @Override
        public void updateDrawState(TextPaint ds) {
            ds.setColor(accent);
            ds.setUnderlineText(true);
        }

        @Override
        public void onClick(View widget) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            } catch (Exception ignored) {
            }
        }
    }
}
