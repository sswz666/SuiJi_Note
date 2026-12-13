package com.suiji.note;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 「全部记录」抽屉：底部面板里平铺所有卡片，点任意一张跳过去，长按删除。
 *
 * 从 MainActivity 里搬出来是为了让主界面只管「窗口 + 卡片 + 手势」，
 * 抽屉自己管自己的列表、滚动位置和限高。它不碰主界面的卡片，
 * 数据变化一律通过 Host 回调交还给主界面去重绑。
 */
final class NoteDrawer {

    /** 抽屉需要主界面提供的两样东西：主题色、可用高度，以及数据变化后的重绑。 */
    interface Host {
        int accent();

        int availableHeight();

        /** 列表里发生了切换 / 删除 / 新建：主界面重绑当前卡；fade 为真时淡入一次。 */
        void onNotesChanged(boolean fade);

        /** 删除了一张卡，震一下表示确认。 */
        void vibrate();
    }

    /** 抽屉面板最多占可用高度的 62%，剩下的留给卡片和桌面。 */
    private static final float MAX_PANEL_RATIO = 0.62f;

    /** 面板头部（把手 + 标题行）的固定高度，用来从总限高里扣掉。 */
    private static final int HEADER_DP = 14 + 4 + 16 + 30;

    private final Activity host;
    private final NoteStore store;
    private final View root;
    private final Host callbacks;

    private final View scrim;
    private final LinearLayout panel;
    private final LinearLayout panelList;
    private final ScrollView panelScroll;
    private final TextView panelCount;
    private final TextView panelAdd;

    /** 面板当前是否展开（与 close()/open() 方法区分开）。 */
    private boolean showing;

    NoteDrawer(Activity activity, NoteStore store, View root, Host callbacks) {
        this.host = activity;
        this.store = store;
        this.root = root;
        this.callbacks = callbacks;

        scrim = activity.findViewById(R.id.scrim);
        panel = (LinearLayout) activity.findViewById(R.id.panel);
        panelList = (LinearLayout) activity.findViewById(R.id.panel_list);
        panelScroll = (ScrollView) activity.findViewById(R.id.panel_scroll);
        panelCount = (TextView) activity.findViewById(R.id.panel_count);
        panelAdd = (TextView) activity.findViewById(R.id.panel_add);

        if (panelAdd != null) {
            panelAdd.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    addFromDrawer();
                }
            });
        }
        View close = activity.findViewById(R.id.panel_close);
        if (close != null) {
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    close();
                }
            });
        }
        if (scrim != null) {
            scrim.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    close();
                }
            });
        }
    }

    boolean isOpen() {
        return showing;
    }

    /** 主界面在横竖屏切换后重算限宽：抽屉不拉满整屏，居中限宽更像一张面板。 */
    void applyWidth(int screenWidth) {
        if (panel == null) return;
        int pw = Math.min(screenWidth, Ui.dp(host, 560));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panel.getLayoutParams();
        if (lp.width != pw || lp.gravity != (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL)) {
            lp.width = pw;
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            panel.setLayoutParams(lp);
        }
    }

    /** 主题色变了：列表底色是按主题色调出来的，必须重画；按钮文字色当场跟着改。 */
    void applyAccent(int color, boolean changed) {
        if (panelAdd != null) panelAdd.setTextColor(color);
        if (panelCount != null) panelCount.setTextColor(Ui.blend(color, 0xFFFFFFFF, 0.55f));
        if (changed && showing) buildTiles(false);
    }

    void open() {
        if (showing || panel == null) return;
        buildTiles(true);
        showing = true;
        panel.animate().cancel();
        int ph = panel.getHeight();
        if (ph <= 0) {
            // 面板还没显示过，高度只能先量出来
            int w = Math.max(1, root.getWidth());
            panel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            ph = panel.getMeasuredHeight();
        }
        panel.setTranslationY(ph);
        panel.setVisibility(View.VISIBLE);
        panel.animate().translationY(0f).setDuration(270)
                .setInterpolator(new DecelerateInterpolator(1.7f)).start();
        if (scrim != null) {
            scrim.setVisibility(View.VISIBLE);
            scrim.setAlpha(0f);
            scrim.animate().alpha(1f).setDuration(210).start();
        }
    }

    void close() {
        if (!showing || panel == null) return;
        showing = false;
        panel.animate().cancel();
        panel.animate().translationY(panel.getHeight()).setDuration(200)
                .setInterpolator(new AccelerateInterpolator(1.2f))
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        panel.setVisibility(View.INVISIBLE);
                    }
                }).start();
        if (scrim != null) {
            scrim.animate().alpha(0f).setDuration(180).withEndAction(new Runnable() {
                @Override
                public void run() {
                    scrim.setVisibility(View.GONE);
                }
            }).start();
        }
    }

    private void buildTiles(boolean scrollToCurrent) {
        panelList.removeAllViews();
        int n = store.size();
        panelCount.setText(n + " 条");
        for (int i = 0; i < n; i += 2) {
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = Ui.dp(host, 12);
            row.setLayoutParams(rlp);
            row.addView(makeTile(i), tileLp(true));
            if (i + 1 < n) {
                row.addView(makeTile(i + 1), tileLp(false));
            } else {
                // 奇数条：末行补一个空位，否则最后一张会被拉宽成整行
                row.addView(new View(host), tileLp(false));
            }
            panelList.addView(row);
        }
        final int curRow = store.getIndex() / 2;
        final int keepScroll = panelScroll.getScrollY();
        panelScroll.post(new Runnable() {
            @Override
            public void run() {
                if (panelScroll.getHeight() <= 0) return;
                if (scrollToCurrent) {
                    View row = panelList.getChildAt(curRow);
                    if (row != null) {
                        panelScroll.scrollTo(0, Math.max(0, row.getTop() - Ui.dp(host, 6)));
                    }
                } else {
                    panelScroll.scrollTo(0, keepScroll);
                }
            }
        });
        panelScroll.post(new Runnable() {
            @Override
            public void run() {
                int max = Math.round(callbacks.availableHeight() * MAX_PANEL_RATIO);
                if (panel.getHeight() > max) {
                    LinearLayout.LayoutParams lp =
                            (LinearLayout.LayoutParams) panelScroll.getLayoutParams();
                    lp.height = Math.max(Ui.dp(host, 160), max - Ui.dp(host, HEADER_DP));
                    panelScroll.setLayoutParams(lp);
                }
            }
        });
    }

    /**
     * 抽屉条目底：非当前页是极淡的主题色，当前页白底 + 主题色描边。
     * 以前用 bg_tile / bg_tile_now 两张固定色的 drawable，主题色一变就断层。
     */
    private GradientDrawable tileBg(boolean now) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Ui.dp(host, 16));
        int accent = callbacks.accent();
        if (now) {
            g.setColor(0xFFFFFFFF);
            g.setStroke(Math.max(1, Ui.dp(host, 1.2f)), accent);
        } else {
            g.setColor(Ui.blend(accent, 0xFFFFFFFF, 0.94f));
        }
        return g;
    }

    private LinearLayout.LayoutParams tileLp(boolean left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(host, 108), 1f);
        int gap = Ui.dp(host, 6);
        if (left) lp.rightMargin = gap;
        else lp.leftMargin = gap;
        return lp;
    }

    private View makeTile(final int idx) {
        NoteStore.Note n = store.notes().get(idx);
        boolean current = idx == store.getIndex();
        int accent = callbacks.accent();

        LinearLayout tile = new LinearLayout(host);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackground(tileBg(current));
        int p = Ui.dp(host, 14);
        tile.setPadding(p, Ui.dp(host, 12), p, Ui.dp(host, 12));
        tile.setClickable(true);
        tile.setFocusable(true);

        TextView num = new TextView(host);
        num.setText(String.valueOf(idx + 1));
        num.setTextSize(11);
        num.setTextColor(current ? accent : Ui.blend(accent, 0xFFFFFFFF, 0.55f));
        num.setLetterSpacing(0.16f);
        num.setIncludeFontPadding(false);
        tile.addView(num);

        TextView body = new TextView(host);
        boolean blank = NoteStore.isBlank(n);
        body.setText(blank ? "空白记录" : Ui.preview(n.text));
        body.setTextSize(13);
        body.setTextColor(host.getResources().getColor(blank ? R.color.hint : R.color.ink));
        body.setMaxLines(3);
        body.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.setLineSpacing(0f, 1.25f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        blp.topMargin = Ui.dp(host, 7);
        tile.addView(body, blp);

        tile.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                confirmDelete(idx);
                return true;
            }
        });
        tile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                close();
                // 切换走时当前卡仍空白：自动删除（索引会因删除而偏移，需要修正）
                int target = idx;
                int cur = store.getIndex();
                if (target != cur && NoteStore.isBlank(store.current()) && store.size() > 1) {
                    store.removeAt(cur);
                    if (target > cur) target--;
                }
                if (target != store.getIndex()) {
                    store.setIndex(target);
                    store.save();
                    callbacks.onNotesChanged(true);
                }
            }
        });
        return tile;
    }

    /** 长按某条记录：确认后直接删除该卡片。 */
    private void confirmDelete(final int idx) {
        if (store.size() <= 1) {
            Toast.makeText(host, "只剩这一条了", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            new AlertDialog.Builder(host, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("删除第 " + (idx + 1) + " 条记录？")
                    .setMessage("删除后无法恢复。")
                    .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            deleteAt(idx);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable t) {
            deleteAt(idx);          // 弹窗起不来就别拦着用户，直接删
        }
    }

    private void deleteAt(int idx) {
        int cur = store.getIndex();
        boolean deletingCurrent = idx == cur;
        store.removeAt(idx);
        if (deletingCurrent) {
            store.setIndex(Math.max(0, Math.min(idx - 1, store.size() - 1)));
        } else if (idx < cur) {
            store.setIndex(cur - 1);      // 前面少了一张，当前卡整体前移
        }
        store.save();
        callbacks.onNotesChanged(deletingCurrent);
        callbacks.vibrate();
        Toast.makeText(host, "已删除", Toast.LENGTH_SHORT).show();
        if (showing) buildTiles(false);
        else panelCount.setText(store.size() + " 条");
    }

    /** 抽屉里的「新建」：末尾追加一张空白卡并跳过去。 */
    private void addFromDrawer() {
        close();
        if (NoteStore.isBlank(store.current())) {
            // 已经站在一张空白卡上：只剩这一张就什么都不做，否则先按规则清掉它
            if (store.size() <= 1) return;
            store.removeAt(store.getIndex());
        }
        store.addNote();
        store.setIndex(store.size() - 1);
        store.save();
        callbacks.onNotesChanged(true);
    }
}
