package com.suiji.note;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 「随记」主界面。
 *
 * 窗口用系统 Dialog 主题（theme 里 windowIsFloating=true），因此：
 *   · 打开时不走全屏 Activity 的启动缩放，桌面背景完全不收缩；
 *   · 背景不调暗（backgroundDimEnabled=false），壁纸和其他图标都看得见；
 *   · 卡片只是一个悬浮在桌面上的白色圆角面板。
 *
 * 卡片有两种位置：静息在下半屏，编辑时升到上半屏（键盘之上）。
 */
public class MainActivity extends Activity implements NoteCardView.Listener {

    private static final float IDLE_RATIO = 0.44f;        // 静息卡片高度占比（竖屏）
    private static final float IDLE_RATIO_LAND = 0.70f;   // 横屏纵向空间紧，卡片占满大半屏

    /** 长按超过这个时长算「选字」，抬手时不再当成点卡片进编辑。 */
    private static final long LONG_PRESS_MS = 420;
    /** 进编辑后这么久之内不判定「键盘已收起」，避开弹出动画的那几帧。 */
    private static final long IME_SETTLE_MS = 350;
    /** 松手翻页：位移超过卡宽的这个比例，或横向速度够快。 */
    private static final float FLICK_RATIO = 0.3f;
    private static final float FLICK_VELOCITY = 0.55f;    // px/ms
    /** 没有相邻卡可滑时，位移只跟到这个比例，制造边界阻尼。 */
    private static final float EDGE_DAMP = 0.3f;

    /** 快捷方式「设置」经 SettingsActivity 转发过来的标记。 */
    static final String EXTRA_OPEN_SETTINGS = "open_settings";

    private SettingsPanel settingsPanel;

    private FrameLayout root;
    private NoteCardView card;
    private View pill;
    private NoteDrawer drawer;

    private NoteStore store;
    private boolean editing;
    private boolean imeShown;

    private float geo;           // 0 = 下半屏，1 = 上半屏
    private android.animation.ValueAnimator geoAnim;

    private int cardSide, idleTop, idleHeight, bottomReserve;
    private int fullH;           // 未弹键盘时的可用高度
    private int insetTop, insetBottom;
    private int imeHeight;       // 键盘高度（API30+ 由 insets 给出）
    private long editStartedAt;
    private float bodySp = 17f;  // 用户设定/捏合出来的正文字号
    private Look look;           // 当前外观：背景、字色、由背景派生的主题色
    private int accentColor = Look.DEFAULT_ACCENT;

    /** 键盘收回后延迟收卡：避免键盘弹出/收回过程中的抖动误判。 */
    private final Runnable endOnImeHidden = new Runnable() {
        @Override
        public void run() {
            if (editing && imeHeight == 0 && !imeShown) endEdit();
        }
    };

    /**
     * 键盘动画走完了才允许判定「收起」。刚进编辑的 350ms 内一律不判，
     * 否则键盘弹出过程中的第一帧会被当成「已经收起」。
     */
    private boolean imeSettled() {
        return System.currentTimeMillis() - editStartedAt > IME_SETTLE_MS;
    }

    private void markImeShown() {
        imeShown = true;
        card.removeCallbacks(endOnImeHidden);
    }

    private void scheduleEndOnImeHidden() {
        imeShown = false;
        card.removeCallbacks(endOnImeHidden);
        card.postDelayed(endOnImeHidden, 150);
    }

    private float downX, downY, lastX;
    private long lastMoveT;
    private long downT;
    private float vx;
    private boolean swiping;
    /** 本次按下已经达到长按阈值：抬手时不再当成「点卡片进编辑」。 */
    private boolean longPressFired;
    private final Runnable longPressMark = new Runnable() {
        @Override
        public void run() {
            longPressFired = true;
        }
    };
    private int touchSlop;

    private float outX, outY;

    // ---- 水平列表式翻页：相邻卡片以真实视图挂在屏幕外，跟手一起滑动 ----
    private NoteCardView peer;   // 目标卡片的替身
    private int pagerDir;        // 当前翻页方向：0 = 无，+1 下一张，-1 上一张
    private int lastIme = -1;    // 上一帧键盘高度：用于判断弹出 / 收起方向

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        noTransition(true);   // 冷启动不播系统「图标展开」缩放
        // 透明窗口的任务快照在恢复时会被填成白色，所以干脆不让系统存快照
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                setRecentsScreenshotEnabled(false);
            } catch (Throwable ignored) {
            }
        }
        try {
            store = new NoteStore(this);
            setupWindow();
            setContentView(R.layout.activity_main);
            applyWindowSize();
            bindViews();
            applyLook();
            computeMetrics();
            bindCurrent();
            setupTouch();
            root.post(new Runnable() {
                @Override
                public void run() {
                    layoutIdle();
                    styleSystemBars();
                    // 等一帧让系统转场走完，窗口此时还是透明的，画面上只有桌面
                    root.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            fadeInWindow();
                        }
                    }, 40);
                    // 从「设置」快捷方式进来：直接叠上设置面板
                    if (getIntent() != null
                            && getIntent().getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
                        showSettings();
                    }
                }
            });
            // 兜底：万一淡入没跑起来，一秒后强制显形
            root.postDelayed(new Runnable() {
                @Override
                public void run() {
                    showWindowNow();
                }
            }, 1000);
        } catch (Throwable t) {
            SuijiApp.writeCrash(this, t);
            showWindowNow();
            showFallback(t);
        }
    }

    /**
     * 关掉这个 Activity 的系统级进出转场（主题里已把 activity/task/wallpaper 转场置空，
     * 这里按调用时机再兜一层）。窗口内容自己的 card_in / card_out 不受影响。
     */
    private void noTransition(boolean opening) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                overrideActivityTransition(
                        opening ? OVERRIDE_TRANSITION_OPEN : OVERRIDE_TRANSITION_CLOSE, 0, 0);
            } else {
                overridePendingTransition(0, 0);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- window

    private void setupWindow() {
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setDimAmount(0f);

        if (Build.VERSION.SDK_INT >= 30) {
            // 高版本：自己接管系统栏与键盘占位，窗口不再被系统压缩，
            // 键盘高度从 WindowInsets 里稳定拿到，卡片位置可精确计算。
            try {
                w.setDecorFitsSystemWindows(false);
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
            } catch (Throwable ignored) {
            }
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        } else {
            // 低版本：交给系统压缩窗口（adjustResize），用根布局高度当可用高度。
            // 不要加 STATE_ALWAYS_HIDDEN，否则点开卡片后键盘弹不出来。
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        // 窗口先以全透明出现：系统的启动转场（图标展开 / 窗口缩放 / 壁纸拉近）
        // 期间画面上看不到卡片，转场走完再由我们自己淡入
        try {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.alpha = 0f;
            w.setAttributes(lp);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 卡片淡入。动的是窗口级 alpha：系统的窗口转场也会乘这个值，
     * 所以哪怕系统还在缩放窗口，看到的也只是透明。
     */
    private void fadeInWindow() {
        final Window w = getWindow();
        WindowManager.LayoutParams lp = w.getAttributes();
        if (lp.alpha >= 1f) return;
        android.animation.ValueAnimator a =
                android.animation.ValueAnimator.ofFloat(lp.alpha, 1f);
        a.setDuration(190);
        a.setInterpolator(new DecelerateInterpolator(1.8f));
        a.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(android.animation.ValueAnimator anim) {
                try {
                    WindowManager.LayoutParams p = w.getAttributes();
                    p.alpha = (Float) anim.getAnimatedValue();
                    w.setAttributes(p);
                } catch (Throwable ignored) {
                }
            }
        });
        a.start();
    }

    /** 兜底：任何情况下都不能让窗口停在透明状态。 */
    private void showWindowNow() {
        try {
            WindowManager.LayoutParams p = getWindow().getAttributes();
            if (p.alpha != 1f) {
                p.alpha = 1f;
                getWindow().setAttributes(p);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 退出卡片。必须走应用自己的 finish()：系统 back 导航会连带移除 task，
     * 下次点图标就是全新 task，必播启动展开动画。
     * 「点卡片外空白」和「按返回键」共用这一条路径。
     */
    private void exitApp() {
        noTransition(false);
        finish();
    }

    /** 编辑态卡片的顶端（根布局坐标）。 */
    private int editTopPx() {
        return insetTop + Ui.dp(this, 10);
    }

    /**
     * 必须放在 setContentView 之后：Dialog 主题的 installDecor 会把窗口尺寸重置成
     * wrap_content，如果在那之前设成 MATCH_PARENT 会被覆盖，窗口就只剩内容那么大。
     */
    private void applyWindowSize() {
        Window w = getWindow();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.width = dm.widthPixels;
        lp.height = dm.heightPixels;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.dimAmount = 0f;
        lp.horizontalMargin = 0f;
        lp.verticalMargin = 0f;
        lp.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
        try {
            w.setAttributes(lp);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 状态栏图标颜色跟着壁纸走：浅色壁纸用深色图标，深色壁纸用白色图标。
     * 全程 try/catch —— 任何一步失败都不能影响启动。
     */
    private void styleSystemBars() {
        if (Build.VERSION.SDK_INT < 30) return;
        int appearance = 0;
        try {
            if (isLightWallpaper()) {
                appearance = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
            }
        } catch (Throwable ignored) {
        }
        try {
            View decor = getWindow().getDecorView();
            android.view.WindowInsetsController c = decor.getWindowInsetsController();
            if (c != null) {
                c.setSystemBarsAppearance(appearance,
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isLightWallpaper() {
        if (Build.VERSION.SDK_INT < 27) return false;
        try {
            android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(this);
            android.app.WallpaperColors wc = wm.getWallpaperColors(android.app.WallpaperManager.FLAG_SYSTEM);
            if (wc == null || wc.getPrimaryColor() == null) return false;
            int c = wc.getPrimaryColor().toArgb();
            double lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0;
            return lum > 0.65;
        } catch (Throwable t) {
            return false;
        }
    }

    private void showFallback(Throwable t) {
        try {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackgroundColor(0xFFFDFCFF);
            box.setPadding(Ui.dp(this, 24), Ui.dp(this, 60), Ui.dp(this, 24), Ui.dp(this, 24));
            TextView tv = new TextView(this);
            tv.setTextColor(0xFF1B1B1F);
            tv.setTextSize(13);
            tv.setText("随记启动失败\n\n" + Build.MANUFACTURER + " " + Build.MODEL
                    + " / Android " + Build.VERSION.RELEASE
                    + "\n\n" + android.util.Log.getStackTraceString(t));
            box.addView(tv);
            setContentView(box);
        } catch (Throwable ignored) {
        }
    }

    // ----------------------------------------------------------------- views

    private void bindViews() {
        root = (FrameLayout) findViewById(R.id.root);
        card = (NoteCardView) findViewById(R.id.card);
        pill = findViewById(R.id.pill);
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        card.setListener(this);

        // 抽屉只通过这几个回调碰主界面：拿主题色、量高度、数据变了重绑卡片
        drawer = new NoteDrawer(this, store, root, new NoteDrawer.Host() {
            @Override
            public int accent() {
                return accentColor;
            }

            @Override
            public int availableHeight() {
                return availableH();
            }

            @Override
            public void onNotesChanged(boolean fade) {
                bindCurrent();
                if (fade) fadeInCard();
            }

            @Override
            public void vibrate() {
                Ui.haptic(card);
            }
        });

        pill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (drawer.isOpen()) return;
                if (editing) endEdit();
                drawer.open();
            }
        });
    }

    private void computeMetrics() {
        cardSide = Ui.dp(this, 16);
        // 竖屏下方要留出桌面图标的位置，胶囊抬高 84dp；横屏高度只有一半，
        // 再照搬这套留白就是白白浪费三分之一屏，所以胶囊贴底、卡片紧跟着往下长。
        boolean land = isLandscape();
        int pillBottom = insetBottom + Ui.dp(this, land ? 16 : 84);
        int pillGap = Ui.dp(this, land ? 10 : 12);
        bottomReserve = pillBottom + Ui.dp(this, 38) + pillGap;

        FrameLayout.LayoutParams plp = (FrameLayout.LayoutParams) pill.getLayoutParams();
        plp.bottomMargin = pillBottom;
        pill.setLayoutParams(plp);

        // 横屏 / 平板上抽屉不拉满整屏，居中限宽更像一张面板
        int w = root.getWidth();
        if (w <= 0) w = getResources().getDisplayMetrics().widthPixels;
        if (drawer != null) drawer.applyWidth(w);
    }

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    /** 静息态的几何：可用高度、卡片高度、卡片顶边。 */
    private void computeIdleGeometry(int h) {
        fullH = h;
        boolean land = isLandscape();
        // 横屏纵向空间本来就紧，顶部不必再留 40dp 的呼吸位
        int minTop = Ui.dp(this, land ? 20 : 40);
        // 横屏高度本就紧张：先保证卡片不压到底部胶囊，再谈高度占比。
        // 不这么夹一下，idleTop 会被 minTop 顶下去，卡片底边直接盖住胶囊。
        int room = h - bottomReserve - minTop;
        int want = Math.round(h * (land ? IDLE_RATIO_LAND : IDLE_RATIO));
        idleHeight = Math.max(Ui.dp(this, 120), Math.min(want, room));
        idleTop = Math.max(minTop, h - bottomReserve - idleHeight);
    }

    /**
     * 卡片横向摆放：竖屏几乎占满宽度；横屏把宽度收在 640dp 以内并居中，
     * 否则一张卡会被拉成横贯整屏的长条，一行几十个字，很难读。
     */
    private void applyCardBox(FrameLayout.LayoutParams lp) {
        int w = root.getWidth();
        if (w <= 0) w = getResources().getDisplayMetrics().widthPixels;
        // 横屏可以再宽一点：一行字数仍在舒适区间，卡片也不至于缩在屏中间
        int maxW = Ui.dp(this, isLandscape() ? 640 : 560);
        int cw = Math.max(1, Math.min(w - cardSide * 2, maxW));
        lp.gravity = Gravity.TOP;
        lp.width = cw;
        lp.leftMargin = Math.max(0, (w - cw) / 2);
        lp.rightMargin = 0;
    }

    private void applyInsets(int top, int bottom) {
        insetTop = top;
        insetBottom = Math.min(bottom, Ui.navBarHeight(this));
        computeMetrics();
    }

    private int availableH() {
        int h = root.getHeight();
        if (h > 0) return h;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return Math.max(320, dm.heightPixels - insetTop - insetBottom
                - Ui.statusBarHeight(this) - Ui.navBarHeight(this));
    }

    /** 静息位置：卡片贴在下半屏，下方留出「全部记录」和桌面图标的位置。 */
    private void layoutIdle() {
        if (editing) return;
        int h = availableH();
        if (h <= 0) return;
        computeIdleGeometry(h);
        placeIdleCard();
    }

    /** 把卡片摆到静息位（下半屏）。不重算胶囊留白，那由 computeMetrics 负责。 */
    private void placeIdleCard() {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
        applyCardBox(lp);
        lp.topMargin = idleTop;
        lp.height = idleHeight;
        card.setLayoutParams(lp);
        card.setTranslationY(0f);
        geo = 0f;
    }

    /**
     * 旋转 / 分屏尺寸变化后重新摆一遍（configChanges 自己处理，不重建 Activity，
     * 所以正在输入的文字和键盘都不会丢）。
     */
    private void relayoutForConfig() {
        if (card == null) return;
        int h = availableH();
        if (h <= 0) return;
        computeIdleGeometry(h);

        if (editing) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
            applyCardBox(lp);
            lp.topMargin = idleTop;
            card.setCompactEdit(isLandscape());
            // 编辑态保持「顶到状态栏下、底边贴键盘」，宽度跟着新屏幕重算
            int room = h - editTopPx() - Ui.dp(this, 20);
            lp.height = Math.max(Ui.dp(this, 180), Math.min(lp.height, room));
            card.setLayoutParams(lp);
            card.setTranslationY(editTopPx() - idleTop);
            geo = 1f;
            clampHeight(h);
        } else {
            placeIdleCard();
        }
        computeMetrics();
    }

    /** 编辑态高度：卡片顶到状态栏下方，底边贴着键盘上沿。 */
    private void clampHeight(int h) {
        if (idleHeight <= 0 || h <= 0) return;
        int top = editTopPx();
        int usable = h - imeHeight;                       // 键盘以上的可用高度
        boolean land = isLandscape();
        // 横屏时键盘占掉大半屏，不能再用竖屏那套下限，否则卡片会被顶到键盘底下
        int minH = Ui.dp(this, land ? 110 : 180);
        int gap = Ui.dp(this, land ? 10 : 40);
        int maxH = Math.max(minH, usable - top - gap);
        int target;
        if (imeHeight > 0) {
            // 知道键盘高度：铺满键盘上方，像一张真正的书写纸
            target = Math.min(Math.round(fullH * 0.7f), maxH);
        } else {
            // 拿不到键盘高度（旧系统）：保持原高度，只上移
            target = Math.min(idleHeight, maxH);
        }

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
        if (Math.abs(lp.height - target) > 2) {
            lp.height = target;
            card.setLayoutParams(lp);
        }
    }

    /**
     * 键盘高度变了。编辑态下据此决定把卡片拉高还是收起来：
     * 高度在涨说明键盘正在弹出，此时不拉高卡片——否则卡片会在下落动画
     * 开始前先「长高」，看起来像先变形再掉落。
     */
    private void onImeChanged(int ime) {
        boolean wasUp = imeHeight > 0;
        imeHeight = ime;
        if (!editing) return;
        if (ime > 0) {
            markImeShown();
            if (lastIme < 0 || ime >= lastIme) clampHeight(availableH());
        } else if ((wasUp || imeShown) && imeSettled()) {
            // 键盘被收回（按返回键等）：等同于失去焦点，收卡保存
            scheduleEndOnImeHidden();
        }
    }

    private boolean busy() {
        return geoAnim != null && geoAnim.isRunning();
    }

    private void animateGeo(final float to) {
        if (geoAnim != null) geoAnim.cancel();
        final FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
        final int fromH = lp.height;
        final int toH = (to < 0.5f && idleHeight > 0) ? idleHeight : fromH;
        geoAnim = android.animation.ValueAnimator.ofFloat(geo, to);
        geoAnim.setDuration(to > geo ? 330 : 250);
        geoAnim.setInterpolator(to > geo
                ? new DecelerateInterpolator(1.7f)
                : new AccelerateInterpolator(1.2f));
        geoAnim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(android.animation.ValueAnimator a) {
                geo = (Float) a.getAnimatedValue();
                card.setTranslationY((editTopPx() - idleTop) * geo);
                // 下落途中同步收高度，缩小与位移是同一段动画，视觉才连贯
                if (fromH != toH) {
                    int h = Math.round(fromH + (toH - fromH) * (1f - geo));
                    if (lp.height != h) {
                        lp.height = h;
                        card.setLayoutParams(lp);
                    }
                }
            }
        });
        geoAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                if (editing && imeHeight > 0) clampHeight(availableH());
            }
        });
        geoAnim.start();
    }

    // ----------------------------------------------------------------- state

    private void bindCurrent() {
        NoteStore.Note n = store.current();
        boolean blank = NoteStore.isBlank(n);
        String label = blank ? "新的记录" : Ui.timeLabel(n.updated);
        card.bind(n.text, label, store.getIndex() + 1);
    }

    /** 把翻页 / 淡入留下的位移与透明度归零，后续动画从干净状态起步。 */
    private void resetCardTransform() {
        card.setTranslationX(0f);
        card.setAlpha(1f);
    }

    /** 卡片内容整体换掉时淡入一次，避免文字「啪」地跳变。 */
    private void fadeInCard() {
        card.setAlpha(0f);
        card.animate().alpha(1f).setDuration(220).start();
    }

    /**
     * 应用设置面板的配色与字号。
     * 只动颜色和字号，不做 layoutIdle —— 在 onResume 里重排时 insets 还没刷新，
     * 卡片会先出现在错的位置再跳一下。
     */
    void applyLook() {
        look = Look.load(this);
        float sp = getSharedPreferences(Look.PREF, MODE_PRIVATE)
                .getFloat(Look.KEY_SP, 17f);

        if (Math.abs(sp - bodySp) > 0.01f) {
            bodySp = sp;
            card.setBodyTextSize(sp);
        }
        applyLookTo(card);
        if (peer != null) {
            peer.setBodyTextSize(bodySp);
            applyLookTo(peer);
        }
        applyAccent(look.accent);
    }

    /**
     * 把当前外观整份套到一张卡上（真卡或翻页替身）。
     * 两张卡必须完全一致，否则翻页时颜色会「跳」。
     */
    private void applyLookTo(NoteCardView target) {
        target.setLook(look.bg, look.ink, look.accent, look.art,
                look.veilColor, look.veil, look.isPhoto());
        target.setBold(Look.isBold(this));
    }

    /**
     * 主题色：由背景算出来（纯色取同色系加深，图片取主色），
     * 用到胶囊图标、抽屉里的当前页描边与页码、「＋ 新建」上。
     * 抽屉里的条目背景是代码生成的，改色后要重画一遍。
     */
    private void applyAccent(int c) {
        if (c == 0) c = Look.DEFAULT_ACCENT;
        boolean changed = c != accentColor;
        accentColor = c;
        if (pill instanceof android.widget.ImageView) {
            ((android.widget.ImageView) pill).setColorFilter(c, android.graphics.PorterDuff.Mode.SRC_IN);
        }
        if (drawer != null) drawer.applyAccent(c, changed);
    }

    private void enterEdit() {
        enterEdit(-1);
    }

    /**
     * 进入编辑。caret 是光标落点（-1 = 文本末尾）：
     * 点正文某处进来时会带上点击位置，光标就落在那个字上。
     */
    private void enterEdit(int caret) {
        if (editing) return;
        editing = true;
        imeShown = false;
        card.removeCallbacks(endOnImeHidden);
        editStartedAt = System.currentTimeMillis();
        card.animate().cancel();
        resetCardTransform();
        card.setCompactEdit(isLandscape());     // 横屏键盘吃掉半屏，收起页眉页脚
        card.beginEdit(store.current().text, caret);
        requestKeyboard();
        animateGeo(1f);
        showPill(false);
    }

    /**
     * 键盘不一定第一次就弹出来（透明窗口 + Dialog 主题），分两次催：
     * 70ms 后正常请求一次，650ms 后还没弹（imeHeight 仍是 0）再请求一次。
     */
    private void requestKeyboard() {
        card.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (editing) Ui.showKeyboard(card.editText());
            }
        }, 70);
        card.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (editing && imeHeight == 0) Ui.showKeyboard(card.editText());
            }
        }, 650);
    }

    /** 胶囊按钮进出：编辑时让位给键盘，收卡时回到原处。 */
    private void showPill(boolean shown) {
        pill.animate().cancel();
        pill.animate()
                .alpha(shown ? 1f : 0f)
                .translationY(shown ? 0f : Ui.dp(this, 10))
                .setDuration(shown ? 200 : 150)
                .start();
    }

    /** 把编辑框里的内容写回内存 + 落盘（不改变编辑状态）。 */
    private void saveEdit() {
        if (!editing) return;
        String txt = card.editText().getText().toString();
        NoteStore.Note n = store.current();
        if (!txt.equals(n.text)) {
            n.text = txt;
            if (!txt.trim().isEmpty()) n.updated = System.currentTimeMillis();
            store.save();
        }
    }

    /** 失去焦点 / 收起：保存并落回静息态（空白卡保留，不删除）。 */
    private void endEdit() {
        if (!editing) return;
        card.removeCallbacks(endOnImeHidden);
        String txt = card.editText().getText().toString();
        NoteStore.Note n = store.current();
        n.text = txt;
        if (!txt.trim().isEmpty()) n.updated = System.currentTimeMillis();
        store.save();

        editing = false;
        card.editText().clearFocus();
        card.endEdit();
        card.setCompactEdit(false);
        bindCurrent();          // 浏览态重新渲染（网址下划线、时间、字数）

        // 先启动下落动画：此时 busy()=true，insets 变化不会触发 layoutIdle 把卡片瞬移，
        // 高度收缩也在动画里逐帧完成，不再"先突然缩小再掉下"
        animateGeo(0f);
        Ui.hideKeyboard(card.editText());
        showPill(true);
    }

    private void clearCurrent() {
        if (editing) {
            card.editText().setText("");
            return;
        }
        store.current().text = "";
        store.save();
        bindCurrent();
        Ui.haptic(card);
    }

    // ------------------------------------------------------------ navigation

    /** 边界回弹：卡片带着跟手位移弹回原位。 */
    private void bounceBack() {
        card.animate().cancel();
        destroyPeer();
        card.animate().translationX(0f)
                .setDuration(260)
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .start();
    }

    /** 出屏所需位移：卡片宽度 + 侧边距，保证整张卡完全离开屏幕。 */
    private int pageOff() {
        return Math.max(1, card.getWidth()) + cardSide;
    }

    /** 翻页方向 dir 上是否存在可滑向的相邻卡片（末尾非空白时新建也算存在）。 */
    private boolean hasNeighbor(int dir) {
        int i = store.getIndex();
        if (dir < 0) return i > 0;
        if (i + 1 < store.size()) return true;
        return !NoteStore.isBlank(store.current());   // 末尾空白卡：拒绝再新建
    }

    /** 创建相邻卡片的替身视图，摆在屏幕外 dir 侧，等待跟手滑入。 */
    private void startPager(int dir) {
        if (peer != null || pagerDir != 0 || !hasNeighbor(dir)) return;
        try {
            int i = store.getIndex();
            peer = new NoteCardView(this);
            peer.setBodyTextSize(bodySp);          // 相邻卡与当前卡字号一致
            if (look != null) applyLookTo(peer);
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                    card.getWidth(), card.getHeight());
            plp.leftMargin = card.getLeft();       // 卡片可能居中（横屏），不能用固定边距
            plp.topMargin = card.getTop() + Math.round(card.getTranslationY());
            peer.setLayoutParams(plp);
            if (dir > 0 && i + 1 >= store.size()) {
                peer.bind("", "新的记录", i + 2);          // 即将新建的空白卡预览
            } else {
                NoteStore.Note t = store.notes().get(i + dir);
                peer.bind(t.text, NoteStore.isBlank(t) ? "新的记录" : Ui.timeLabel(t.updated),
                        i + dir + 1);
            }
            peer.setTranslationX(dir * pageOff());
            root.addView(peer, 1, plp);                    // 真卡之上、胶囊之下
            pagerDir = dir;
        } catch (Throwable t) {
            android.util.Log.e("Suiji", "startPager failed", t);
            destroyPeer();                                  // 不留下半初始化的替身
        }
    }

    private void destroyPeer() {
        if (peer != null) {
            root.removeView(peer);
            peer = null;
        }
        pagerDir = 0;
    }

    /** 松手后两卡同步滑到终点（commit）或滑回原位（回弹）。 */
    private void settle(final int dir, final boolean commit) {
        final int off = pageOff();
        card.animate().cancel();
        if (peer != null) peer.animate().cancel();
        long dur = commit ? 230 : 220;
        card.animate()
                .translationX(commit ? -dir * off : 0f)
                .setDuration(dur)
                .setInterpolator(commit
                        ? new DecelerateInterpolator(1.0f)
                        : new DecelerateInterpolator(1.8f))
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (commit) {
                            commitPage(dir);
                        } else {
                            destroyPeer();
                            card.setTranslationX(0f);
                        }
                    }
                }).start();
        if (peer != null) {
            peer.animate()
                    .translationX(commit ? 0f : dir * off)
                    .setDuration(dur)
                    .setInterpolator(commit
                            ? new DecelerateInterpolator(1.0f)
                            : new DecelerateInterpolator(1.8f))
                    .start();
        }
    }

    /** 数据层落位：切换索引 / 新建 / 删除滑走的空白卡，然后刷新真卡内容。 */
    private void commitPage(int dir) {
        final int i = store.getIndex();
        final boolean blank = NoteStore.isBlank(store.current());
        final boolean isNewNote = dir > 0 && i + 1 >= store.size() && !blank;
        int target;
        if (isNewNote) {
            store.addNote();
            target = store.size() - 1;
        } else if (blank && store.size() > 1) {
            store.removeAt(i);                         // 空白卡滑走时删除
            target = Math.max(0, Math.min(dir > 0 ? i : i - 1, store.size() - 1));
        } else {
            target = Math.max(0, Math.min(i + dir, store.size() - 1));
        }
        store.setIndex(target);
        store.save();
        destroyPeer();
        resetCardTransform();
        bindCurrent();
        // 新建后停在浏览态，等用户自己点进来写
    }

    // ----------------------------------------------------------------- touch

    private void setupTouch() {
        card.setTouchObserver(new NoteCardView.TouchObserver() {
            @Override
            public void onCardTouch(MotionEvent e) {
                handleCardTouch(e);
            }
        });


        root.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (drawer.isOpen()) return true;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        // 必须在 DOWN 就消费掉，root 才会成为触摸目标，
                        // 否则后面的 UP 永远派发不到这里，退出逻辑收不到事件
                        outX = e.getRawX();
                        outY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_UP:
                        boolean moved = Math.abs(e.getRawX() - outX) > touchSlop
                                || Math.abs(e.getRawY() - outY) > touchSlop;
                        if (moved) return true;
                        if (card.containsPoint(e.getRawX(), e.getRawY())) return true;
                        if (hitView(pill, e.getRawX(), e.getRawY())) return true;
                        // 点在卡片外的桌面上：编辑态收卡，静息态直接退出
                        if (editing) {
                            endEdit();
                        } else {
                            exitApp();
                        }
                        return true;
                    default:
                        return true;
                }
            }
        });

        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                applyInsets(top, bottom);
                int ime = 0;
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
                    } catch (Throwable ignored) {
                    }
                }
                if (ime != imeHeight) onImeChanged(ime);
                lastIme = ime;
                if (!editing && !busy()) layoutIdle();
                return insets;
            }
        });

        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int orr, int ob) {
                int h = b - t;
                if (h <= 0) return;
                if (!editing) {
                    if (h != fullH && !busy()) layoutIdle();
                    return;
                }
                clampHeight(h);
                boolean nowIme = h < fullH - Ui.dp(MainActivity.this, 80);
                if (nowIme) {
                    markImeShown();
                } else if (imeShown && imeSettled()) {
                    scheduleEndOnImeHidden();
                }
            }
        });
    }

    /**
     * 新手势开始：清掉上一轮的选区、翻页替身和半路位移，重新记起点。
     * 不清选区的话 MOVE 会一直命中「正在选字」分支，卡片从此滑不动。
     */
    private void beginGesture(MotionEvent e) {
        card.clearSelection();
        downX = e.getRawX();
        downY = e.getRawY();
        lastX = downX;
        lastMoveT = e.getEventTime();
        downT = System.currentTimeMillis();
        vx = 0f;
        swiping = false;
        longPressFired = false;
        card.removeCallbacks(longPressMark);
        card.postDelayed(longPressMark, LONG_PRESS_MS);
        destroyPeer();                      // 清掉上一次翻页可能残留的替身
        card.animate().cancel();
        // 上一次翻页动画被这一下按下打断时，卡片可能停在半路。
        // 不归位的话，后面的位移是相对这个歪掉的位置算的，看起来就是"抖一下"。
        resetCardTransform();
    }

    /** 卡片上的手势：水平列表式翻页（跟手），轻点进入编辑。 */
    private void handleCardTouch(MotionEvent e) {
        if (drawer.isOpen()) return;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (editing) {
                    downT = 0;
                    return;
                }
                beginGesture(e);
                return;

            case MotionEvent.ACTION_MOVE:
                if (editing || downT == 0) return;
                if (card.isTextSelecting()) {       // 真正选中了文字：不翻页、不拖卡片
                    return;
                }
                float mx = e.getRawX();
                float dx = mx - downX;
                float dy = e.getRawY() - downY;
                long dt = Math.max(1, e.getEventTime() - lastMoveT);
                vx = (mx - lastX) / dt;
                lastX = mx;
                lastMoveT = e.getEventTime();
                if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                    card.removeCallbacks(longPressMark);
                }

                // 方向锁：一次手势只做一件事。
                // 已经锁定为纵向（用户想看正文的上下部分）就不再翻页，
                // 否则卡片会带着横向位移跟手滑，正文又同时在滚，看着像卡片抽了一下。
                if (card.isVerticalGesture()) return;
                if (!swiping && card.isHorizontalGesture()) {
                    swiping = true;
                }
                if (!swiping) return;
                int want = dx > 0 ? -1 : 1;     // 右拖看上一张，左拖看下一张
                if (pagerDir != 0 && want != pagerDir && Math.abs(dx) > touchSlop) {
                    destroyPeer();              // 拖动中途反向：换目标卡
                }
                if (pagerDir == 0) startPager(want);
                float f = pagerDir != 0 ? 1f : EDGE_DAMP;   // 没有相邻卡时边界阻尼
                card.setTranslationX(dx * f);
                if (peer != null) {
                    peer.setTranslationX(dx * f + pagerDir * pageOff());
                }
                return;

            case MotionEvent.ACTION_UP:
                card.removeCallbacks(longPressMark);
                if (editing || downT == 0) return;
                float ddx = e.getRawX() - downX;
                float ddy = e.getRawY() - downY;
                downT = 0;

                if (swiping) {
                    int w = Math.max(1, card.getWidth());
                    boolean fast = Math.abs(vx) > FLICK_VELOCITY;
                    final int dir = pagerDir != 0 ? pagerDir : (ddx < 0 ? 1 : -1);
                    if (peer != null) {
                        boolean complete = Math.abs(ddx) > w * FLICK_RATIO || fast;
                        settle(dir, complete);
                    } else {
                        bounceBack();               // 边界：没有相邻卡可滑
                    }
                } else if (!longPressFired
                        && Math.abs(ddx) < touchSlop && Math.abs(ddy) < touchSlop) {
                    // 短按一律进编辑：不再因为「存在选区」而吞掉这次点击。
                    // 长按（>=420ms）已由 longPressFired 标记，交给系统做选字。
                    handleTap(e.getRawX(), e.getRawY());
                }
                return;

            case MotionEvent.ACTION_CANCEL:
                card.removeCallbacks(longPressMark);
                downT = 0;
                if (peer != null) {
                    settle(pagerDir, false);
                } else if (swiping) {
                    bounceBack();
                }
                return;
        }
    }

    private void handleTap(float x, float y) {
        if (busy()) return;                     // 落卡 / 翻页动画途中不响应，避免状态错乱
        if (card.isClearHit(x, y)) return;      // 让清除按钮自己处理
        if (card.handleLinkTap(x, y)) return;   // 点到网址：弹窗询问
        Ui.haptic(card);
        enterEdit(card.caretForTap(x, y));
    }

    private static boolean hitView(View v, float sx, float sy) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return sx >= loc[0] && sx <= loc[0] + v.getWidth()
                && sy >= loc[1] && sy <= loc[1] + v.getHeight();
    }

    // ------------------------------------------------------------- lifecycle

    @Override
    public void onCardTap(NoteCardView c, String linkUrl) {
        if (linkUrl == null) enterEdit();
    }

    @Override
    public void onClear(NoteCardView c) {
        clearCurrent();
    }

    /** 长按清除按钮：删掉当前卡片并退到上一张；只剩一张时忽略。 */
    @Override
    public void onDeleteNote(NoteCardView c) {
        if (editing || store.size() <= 1) return;
        int i = store.getIndex();
        store.removeAt(i);
        store.setIndex(Math.max(0, i - 1));
        store.save();
        bindCurrent();
        Ui.haptic(card);
        fadeInCard();
    }

    /** 点正文里的网址：先问一句，不直接跳浏览器。 */
    @Override
    public void onLinkTap(NoteCardView c, final String url) {
        final String[] items = {"复制链接", "在浏览器中打开"};
        try {
            new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(url)
                    .setItems(items, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int which) {
                            if (which == 0) copyLink(url);
                            else openLink(url);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable t) {
            openLink(url);          // 弹窗失败兜底：直接打开
        }
    }

    private void copyLink(String url) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("链接", url));
            android.widget.Toast.makeText(this, "已复制链接", android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private void openLink(String url) {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onEditFocusLost(NoteCardView c) {
        if (editing) endEdit();
    }

    // ------------------------------------------------------------ 双指缩放

    @Override
    public void onPinchStart() {
        // 第二根手指落下时，单指手势可能已经走了几步：把翻页、长按全部收掉
        card.removeCallbacks(longPressMark);
        downT = 0;
        swiping = false;
        card.clearSelection();
        if (peer != null) {
            settle(pagerDir, false);
        } else if (Math.abs(card.getTranslationX()) > 1f) {
            bounceBack();
        }
    }

    @Override
    public void onPinchEnd(float sp) {
        bodySp = sp;
        getSharedPreferences(Look.PREF, MODE_PRIVATE).edit().putFloat(Look.KEY_SP, sp).apply();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        try {
            if (drawer.isOpen()) drawer.close();
            if (geoAnim != null) geoAnim.cancel();
            // 旧方向下的键盘高度对新方向没有意义，先清掉，等 insets 重发
            imeHeight = 0;
            lastIme = -1;
            if (editing) editStartedAt = System.currentTimeMillis();
            applyWindowSize();
            // 新尺寸要等这一帧布局完才生效，推到下一帧再摆
            if (root != null) {
                root.post(new Runnable() {
                    @Override
                    public void run() {
                        relayoutForConfig();
                    }
                });
            }
        } catch (Throwable t) {
            android.util.Log.e("Suiji", "config change failed", t);
        }
    }

    /**
     * 把设置面板叠到主界面上。设置是主界面里的一层 View，不是第二个 Activity ——
     * 这样主界面永远不离开前台，系统不会为它存任务快照，也就不会出现
     * 「进过设置之后，每次打开卡片先白一下」。
     */
    void showSettings() {
        if (settingsPanel != null || root == null) return;
        SettingsPanel p = new SettingsPanel(this, new SettingsPanel.Host() {
            @Override
            public void onClose() {
                hideSettings();
            }

            @Override
            public void onLookChanged() {
                if (card != null) applyLook();
            }
        });
        p.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        p.setElevation(Ui.dp(this, 120));   // 盖过抽屉面板(50dp)与遮罩(40dp)
        p.setAlpha(0f);
        root.addView(p);
        settingsPanel = p;
        p.animate().alpha(1f).setDuration(160).start();
    }

    /** 关掉设置面板，并把新配色立刻应用到卡片上。 */
    void hideSettings() {
        final SettingsPanel p = settingsPanel;
        if (p == null) return;
        p.closeCrop();          // 取景层挂在 root 上，不跟着面板一起消失
        settingsPanel = null;
        p.animate().alpha(0f).setDuration(120)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (root != null) root.removeView(p);
                    }
                }).start();
        if (card != null) applyLook();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)
                && root != null) {
            root.post(new Runnable() {
                @Override
                public void run() {
                    showSettings();
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (settingsPanel != null
                && settingsPanel.onActivityResult(requestCode, resultCode, data)) {
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onBackPressed() {
        if (settingsPanel != null) {
            if (settingsPanel.isCropping()) {     // 取景中：这一下只退出取景
                settingsPanel.closeCrop();
                return;
            }
            hideSettings();
            return;
        }
        if (drawer.isOpen()) {
            drawer.close();
            return;
        }
        if (editing) {
            endEdit();
            return;
        }
        if (card.isTextSelecting()) {   // 正在选字：这一下只取消选区，不退出应用
            card.clearSelection();
            return;
        }
        // 不用 super.onBackPressed()：那走系统 back 导航，会连带移除 task
        exitApp();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从设置面板 / 桌面快捷方式回来时同步配色与字号
        if (card != null) applyLook();
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveEdit();
        store.save();
    }

    @Override
    protected void onDestroy() {
        if (geoAnim != null) geoAnim.cancel();
        saveEdit();
        store.save();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) saveEdit();
    }
}
