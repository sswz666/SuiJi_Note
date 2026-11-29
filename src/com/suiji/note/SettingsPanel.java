package com.suiji.note;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 个性化设置面板：背景（纯色 / 插画 / 自己的照片）、背景浓度、背景虚化、文字颜色、字号、加粗。
 *
 * 这是主界面里的一层 View，不是一个 Activity —— 这是关键。
 * 之前设置是独立 Activity（还是独立 task），打开它会把主界面推到后台但保留存活，
 * 系统于是给主界面存一张「任务快照」；主界面是透明窗口，快照里透明区域在恢复时
 * 被填成白色，之后再打开卡片就先白一下。改成 View 层后主界面永远不离开前台，
 * 不产生快照，那条路径从机制上就不存在了。取景界面同理，也叠在这一层之上。
 *
 * 背景只有一处来源：要么一个纯色，要么一张图。色板和插图、照片排在同一张网格里，
 * 选哪个就是哪个，不再有「背景 · 纯色」「背景 · 图片」两段并列的重复标题。
 */
class SettingsPanel extends FrameLayout {

    /** 相册取图的请求码，由 MainActivity.onActivityResult 转回来。 */
    static final int REQ_PICK = 0x51;

    static final String ABOUT_URL = "https://github.com/sswz666/SuiJi_Note/releases/latest";

    /** 10 个底色，正好两行；最后一个是深色，配自动白字。 */
    private static final int[] CARD_COLORS = {
            0xFFFDFCFF,   // 米白（默认）
            0xFFFBF6EC,   // 象牙
            0xFFF1F1F4,   // 雾灰
            0xFFE9F0E7,   // 浅绿
            0xFFF7EADF,   // 浅杏
            0xFFE6EEF6,   // 浅蓝
            0xFFEFEAF7,   // 浅紫
            0xFFF8E9EC,   // 浅粉
            0xFFFAF3DE,   // 淡黄
            0xFF2E3440    // 墨蓝（深）
    };

    /**
     * 「自动」之外的手动色，9 个：加上「自动」正好 10 格 = 两整行。
     * 去掉的是和邻色几乎分不出来的深灰、赭石、藏蓝，留下的每个都能一眼认出来。
     * 最后两个是浅色，配深色背景用。
     */
    private static final int[] INK_COLORS = {
            0xFF1B1B1F,   // 墨黑
            0xFF4A3B2E,   // 暖棕
            0xFF7A2E38,   // 酒红
            0xFF23403A,   // 墨绿
            0xFF1F5A63,   // 深青
            0xFF33479E,   // 靛蓝
            0xFF4A2E63,   // 深紫
            0xFFF4F2EC,   // 象牙白
            0xFFC9CBD2    // 浅灰
    };

    private static final float SP_MIN = 12f;
    private static final float SP_MAX = 30f;
    private static final int PER_ROW = 5;

    private final Activity host;
    private final SharedPreferences prefs;

    private int kind = Look.SOLID;
    private int cardBg = Look.DEFAULT_BG;
    private int inkPref = Look.AUTO_INK;
    private String pattern = Patterns.NONE;
    private float sp = 17f;
    private int veilStep = 10;
    private int blurStep;
    private boolean bold = true;

    private Look look;
    private int accent = Look.DEFAULT_ACCENT;

    private LinearLayout previewCard;
    private TextView previewLabel;
    private TextView previewBody;
    private TextView previewCount;
    private LinearLayout bgRows;
    private LinearLayout inkRows;
    private TextView spValue;
    private TextView veilValue;
    private TextView blurValue;
    private TextView importBtn;
    private ImageCropView cropView;
    private View confirmLayer;

    SettingsPanel(Activity activity) {
        super(activity);
        host = activity;
        prefs = activity.getSharedPreferences(Look.PREF, Activity.MODE_PRIVATE);

        setBackgroundColor(getResources().getColor(R.color.settings_bg));
        setClickable(true);   // 吃掉点击，别透到下面的卡片

        FrameLayout content = new FrameLayout(activity);
        LayoutInflater.from(activity).inflate(R.layout.activity_settings, content, true);
        addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        Look.migrateInk(prefs);
        cardBg = prefs.getInt(Look.KEY_CARD_BG, Look.DEFAULT_BG);
        inkPref = prefs.getInt(Look.KEY_INK, Look.AUTO_INK);
        sp = prefs.getFloat(Look.KEY_SP, 17f);
        veilStep = prefs.getInt(Look.KEY_VEIL, 10);
        blurStep = prefs.getInt(Look.KEY_BLUR, 0);
        bold = prefs.getBoolean(Look.KEY_BOLD, true);
        pattern = prefs.getString(Look.KEY_PATTERN, Patterns.NONE);
        if (pattern == null) pattern = Patterns.NONE;
        kind = prefs.getInt(Look.KEY_KIND, pattern.isEmpty() ? Look.SOLID : Look.PATTERN);
        if (sp < SP_MIN) sp = SP_MIN;
        if (sp > SP_MAX) sp = SP_MAX;
        if (!contains(CARD_COLORS, cardBg)) cardBg = Look.DEFAULT_BG;
        if (inkPref != Look.AUTO_INK && !contains(INK_COLORS, inkPref)) {
            inkPref = Look.AUTO_INK;
        }
        if (!Patterns.isValid(pattern)) pattern = Patterns.NONE;
        if (kind == Look.PATTERN && pattern.isEmpty()) kind = Look.SOLID;
        if (veilStep < 0) veilStep = 0;
        if (veilStep > 20) veilStep = 20;
        if (blurStep < 0) blurStep = 0;
        if (blurStep > Look.BLUR_MAX) blurStep = Look.BLUR_MAX;

        previewCard = (LinearLayout) findViewById(R.id.preview_card);
        previewLabel = (TextView) findViewById(R.id.preview_label);
        previewBody = (TextView) findViewById(R.id.preview_body);
        previewCount = (TextView) findViewById(R.id.preview_count);
        bgRows = (LinearLayout) findViewById(R.id.bg_rows);
        inkRows = (LinearLayout) findViewById(R.id.ink_rows);
        spValue = (TextView) findViewById(R.id.sp_value);
        veilValue = (TextView) findViewById(R.id.veil_value);
        blurValue = (TextView) findViewById(R.id.blur_value);
        importBtn = (TextView) findViewById(R.id.import_action);

        findViewById(R.id.back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                close();
            }
        });
        findViewById(R.id.about_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAbout();
            }
        });
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickPhoto();
            }
        });

        TextView version = (TextView) findViewById(R.id.about_version);
        version.setText("v" + versionName() + " ›");

        syncLook(true);
        buildBackground();
        buildInks();
        setupSeek();
        setupVeil();
        setupBlur();
        setupBold();
        styleImport();
        refreshPreview();
    }

    /** 面板是全屏的，内容要让开状态栏；insets 要等 attach 之后才拿得到。 */
    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        View content = getChildAt(0);
        if (content == null) return;
        int top = 0;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsets wi = getRootWindowInsets();
            if (wi != null) {
                top = wi.getInsets(android.view.WindowInsets.Type.statusBars()).top;
            }
        }
        content.setPadding(0, top, 0, 0);
    }

    private void close() {
        if (host instanceof MainActivity) {
            ((MainActivity) host).hideSettings();
        }
    }

    private String versionName() {
        try {
            return host.getPackageManager().getPackageInfo(host.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean contains(int[] arr, int v) {
        for (int x : arr) if (x == v) return true;
        return false;
    }

    private void openAbout() {
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(ABOUT_URL)));
        } catch (Exception e) {
            Toast.makeText(host, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    // -------------------------------------------------------------- 背景

    /**
     * 把「种类 + 参数」解析成实际的图、蒙版和主题色。
     * 照片文件被删掉、图案编号失效这些情况都在这里回落成纯色，别让界面空着。
     */
    private void syncLook(boolean allowFallback) {
        if (kind == Look.PATTERN && !Patterns.isValid(pattern) && allowFallback) {
            kind = Look.SOLID;
        }
        if (kind == Look.PHOTO && !Look.hasPhoto(host) && allowFallback) {
            kind = Look.SOLID;
        }
        look = Look.of(host, kind, cardBg, inkPref, veilStep, pattern, blurStep);
        accent = look.accent;
    }

    /**
     * 一张网格装下所有背景：底色 → 34 张插画 → 自己导入的照片（排在最后）。
     * 以前分成「纯色」「图片」两段，选完还得在两处之间来回找，现在一处看完。
     */
    private void buildBackground() {
        if (bgRows == null) return;
        bgRows.removeAllViews();

        LinearLayout row = null;
        int i = 0;

        for (int c : CARD_COLORS) {
            if (i % PER_ROW == 0) {
                row = newRow();
                bgRows.addView(row);
            }
            row.addView(colorCell(c), cellLp(Ui.dp(host, 54)));
            i++;
        }

        for (String name : Patterns.NAMES) {
            if (i % PER_ROW == 0) {
                row = newRow();
                bgRows.addView(row);
            }
            row.addView(patternCell(name), cellLp(Ui.dp(host, 54)));
            i++;
        }

        // 自己导入的图排在最后：它是后加进来的，不该插在中间把插画顶下去
        if (Look.hasPhoto(host)) {
            if (i % PER_ROW == 0) {
                row = newRow();
                bgRows.addView(row);
            }
            row.addView(photoCell(), cellLp(Ui.dp(host, 54)));
            i++;
        }

        fillRest(row);
        styleImport();
    }

    private View colorCell(final int color) {
        boolean selected = kind == Look.SOLID && cardBg == color;
        View chip = new View(host);
        chip.setBackground(rounded(color, selected, Ui.dp(host, 15)));
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                kind = Look.SOLID;
                cardBg = color;
                apply(true);
            }
        });
        return chip;
    }

    /** 导入的那张图：单击选中，长按删掉。 */
    private View photoCell() {
        final boolean selected = kind == Look.PHOTO;
        Bitmap photo = Look.loadPhoto(host);
        View v = new View(host);
        int base = photo == null ? 0xFFFFFFFF : Look.avgColor(photo);
        v.setBackground(new CardBgDrawable(base,
                selected ? accent : Ui.blend(0xFF000000, base, 0.14f),
                Ui.dp(host, 15), Ui.dp(host, selected ? 2.5f : 1f),
                photo, 1f, 0xFFFFFFFF,
                photo == null ? 0f : Math.min(0.40f, Look.veilFor(photo))));
        v.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                kind = Look.PHOTO;
                apply(true);
            }
        });
        v.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View view) {
                confirmDeletePhoto();
                return true;
            }
        });
        return v;
    }

    private View patternCell(final String name) {
        boolean selected = kind == Look.PATTERN && name.equals(pattern);
        Bitmap bmp = Patterns.load(host, name, Patterns.THUMB_PX);
        int base = bmp == null ? 0xFFFFFFFF : Look.avgColor(bmp);
        View v = new View(host);
        v.setBackground(new CardBgDrawable(base,
                selected ? accent : Ui.blend(0xFF000000, base, 0.14f),
                Ui.dp(host, 15), Ui.dp(host, selected ? 2.5f : 1f),
                bmp, 1f, 0xFFFFFFFF,
                bmp == null ? 0f : Math.min(0.38f, Look.veilFor(bmp))));
        v.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                kind = Look.PATTERN;
                pattern = name;
                apply(true);
            }
        });
        return v;
    }

    private void styleImport() {
        if (importBtn == null) return;
        GradientDrawable pill = new GradientDrawable();
        pill.setShape(GradientDrawable.RECTANGLE);
        pill.setColor(0x00FFFFFF);
        pill.setCornerRadius(Ui.dp(host, 14));
        pill.setStroke(Ui.dp(host, 1.2f), accent);
        importBtn.setTextColor(accent);
        importBtn.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x33000000),
                pill, null));
    }

    /** 文字色：第一格「自动」，后面 5 个深色 + 1 个象牙白。 */
    private void buildInks() {
        inkRows.removeAllViews();
        LinearLayout row = null;
        for (int i = 0; i <= INK_COLORS.length; i++) {
            if (i % PER_ROW == 0) {
                row = newRow();
                inkRows.addView(row);
            }
            final int value = (i == 0) ? Look.AUTO_INK : INK_COLORS[i - 1];
            boolean selected = inkPref == value;

            LinearLayout cell = new LinearLayout(host);
            cell.setGravity(Gravity.CENTER);
            cell.setClickable(true);
            if (value == Look.AUTO_INK) {
                TextView auto = new TextView(host);
                auto.setText(R.string.ink_auto);
                auto.setGravity(Gravity.CENTER);
                auto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                auto.setTextColor(selected ? 0xFFFFFFFF : 0xFF6E7079);
                auto.setBackground(rounded(selected ? accent : 0xFFFFFFFF,
                        selected, Ui.dp(host, 20)));
                cell.addView(auto, new LinearLayout.LayoutParams(
                        Ui.dp(host, 44), Ui.dp(host, 40)));
            } else {
                View dot = new View(host);
                dot.setBackground(circle(value, selected));
                cell.addView(dot, new LinearLayout.LayoutParams(
                        Ui.dp(host, 40), Ui.dp(host, 40)));
            }
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    inkPref = value;
                    apply(false);
                }
            });
            row.addView(cell, cellLp(Ui.dp(host, 54)));
        }
        fillRest(row);
    }

    private void fillRest(LinearLayout row) {
        if (row == null) return;
        for (int i = row.getChildCount(); i < PER_ROW; i++) {
            row.addView(new View(host), cellLp(Ui.dp(host, 54)));
        }
    }

    private LinearLayout newRow() {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(host, 10);
        row.setLayoutParams(lp);
        return row;
    }

    private LinearLayout.LayoutParams cellLp(int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, h, 1f);
        lp.rightMargin = Ui.dp(host, 8);
        return lp;
    }

    private GradientDrawable rounded(int color, boolean selected, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(radius);
        g.setStroke(Ui.dp(host, selected ? 2.5f : 1f),
                selected ? accent : 0x1F000000);
        return g;
    }

    private GradientDrawable circle(int color, boolean selected) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        g.setStroke(Ui.dp(host, selected ? 2.5f : 1f),
                selected ? accent : 0x1F000000);
        return g;
    }

    // -------------------------------------------------------------- 浓度与虚化

    private void setupVeil() {
        SeekBar sb = (SeekBar) findViewById(R.id.veil_seek);
        sb.setMax(20);
        sb.setProgress(veilStep);
        veilValue.setText(veilLabel());
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                veilStep = progress;
                veilValue.setText(veilLabel());
                syncLook(false);
                persist();
                refreshPreview();
                if (host instanceof MainActivity) ((MainActivity) host).applyLook();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
    }

    /** 10 是「按图的明暗自动算」的基准，两边各到 40% 和 160%。 */
    private String veilLabel() {
        if (veilStep == 10) return "自动";
        int pct = Math.round((1f + (veilStep - 10) * 0.06f) * 100);
        return pct + "%";
    }

    /**
     * 虚化只在松手时算：模糊要遍历整张图的像素，拖动过程中每格都算会卡。
     * 拖的时候只更新数字，松手才真正重建背景。
     */
    private void setupBlur() {
        SeekBar sb = (SeekBar) findViewById(R.id.blur_seek);
        sb.setMax(Look.BLUR_MAX);
        sb.setProgress(blurStep);
        blurValue.setText(blurLabel());
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                blurStep = progress;
                blurValue.setText(blurLabel());
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                syncLook(false);
                persist();
                refreshPreview();
                // 卡片本体不在本面板里，让主界面重新读一遍外观
                if (host instanceof MainActivity) ((MainActivity) host).applyLook();
            }
        });
    }

    private String blurLabel() {
        return blurStep == 0 ? "关" : Math.round(blurStep * 5f) + "%";
    }

    private void setupBold() {
        Switch sw = (Switch) findViewById(R.id.bold_switch);
        sw.setChecked(bold);
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView,
                                         boolean isChecked) {
                bold = isChecked;
                persist();
                refreshPreview();
            }
        });
    }

    // -------------------------------------------------------------- 相册与取景

    private void pickPhoto() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        try {
            host.startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            Toast.makeText(host, "没有可用的相册", Toast.LENGTH_SHORT).show();
        }
    }

    /** 由 MainActivity.onActivityResult 转发；返回 true 表示这条结果由本面板消费。 */
    boolean onActivityResult(int req, int res, Intent data) {
        if (req != REQ_PICK) return false;
        if (res != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        final Uri uri = data.getData();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = Look.decodeUri(host, uri, 1600);
                host.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (bmp == null) {
                            Toast.makeText(host, "这张图读不出来", Toast.LENGTH_SHORT).show();
                        } else {
                            openCrop(bmp);
                        }
                    }
                });
            }
        }).start();
        return true;
    }

    private void openCrop(Bitmap bmp) {
        ViewGroup parent = (ViewGroup) getParent();
        if (parent == null) return;
        closeCrop();
        ImageCropView v = new ImageCropView(host, bmp, accent,
                new ImageCropView.OnDone() {
                    @Override
                    public void onDone(Bitmap cropped) {
                        closeCrop();
                        usePhoto(cropped);
                    }
                },
                new Runnable() {
                    @Override
                    public void run() {
                        closeCrop();
                    }
                });
        v.setElevation(Ui.dp(host, 200));    // 盖过设置面板(120dp)
        parent.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        cropView = v;
    }

    /** 取景层是挂在主界面 root 上的，不随本面板一起移除，这里单独收。 */
    boolean isCropping() {
        return cropView != null;
    }

    void closeCrop() {
        if (cropView == null) return;
        ViewGroup parent = (ViewGroup) cropView.getParent();
        if (parent != null) parent.removeView(cropView);
        cropView = null;
    }

    private void usePhoto(Bitmap cropped) {
        if (!Look.savePhoto(host, cropped)) {
            Toast.makeText(host, "保存失败，换个目录试试", Toast.LENGTH_SHORT).show();
            return;
        }
        kind = Look.PHOTO;
        apply(true);
        Toast.makeText(host, "已导入，长按这张图可以删掉", Toast.LENGTH_SHORT).show();
    }

    // -------------------------------------------------------------- 删除照片

    /** 删除确认走面板里的浮层，不开新窗口 —— 新窗口就是 3.14 白屏那条老路。 */
    private void confirmDeletePhoto() {
        if (confirmLayer != null) return;

        FrameLayout layer = new FrameLayout(host);
        layer.setBackgroundColor(0x66000000);
        layer.setClickable(true);

        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(0xFFFFFFFF, false, Ui.dp(host, 20)));
        int pad = Ui.dp(host, 22);
        box.setPadding(pad, Ui.dp(host, 20), pad, Ui.dp(host, 10));

        TextView title = new TextView(host);
        title.setText(R.string.delete_photo_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTextColor(getResources().getColor(R.color.ink));
        box.addView(title);

        TextView sub = new TextView(host);
        sub.setText(R.string.delete_photo_sub);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sub.setTextColor(getResources().getColor(R.color.muted));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(host, 7);
        box.addView(sub, subLp);

        LinearLayout actions = new LinearLayout(host);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = Ui.dp(host, 14);

        TextView cancel = actionText(R.string.cancel, getResources().getColor(R.color.muted));
        TextView ok = actionText(R.string.delete, 0xFFC0392B);
        actions.addView(cancel);
        actions.addView(ok, rightGap());
        box.addView(actions, actLp);

        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.gravity = Gravity.CENTER_VERTICAL;
        boxLp.leftMargin = Ui.dp(host, 30);
        boxLp.rightMargin = Ui.dp(host, 30);
        layer.addView(box, boxLp);

        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissConfirm();
            }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissConfirm();
                deletePhoto();
            }
        });

        addView(layer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        confirmLayer = layer;
    }

    private TextView actionText(int textRes, int color) {
        TextView t = new TextView(host);
        t.setText(textRes);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTextColor(color);
        int h = Ui.dp(host, 12);
        t.setPadding(h, h, h, h);
        t.setClickable(true);
        t.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x1F000000), null, null));
        return t;
    }

    private LinearLayout.LayoutParams rightGap() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(host, 6);
        return lp;
    }

    private void dismissConfirm() {
        if (confirmLayer == null) return;
        removeView(confirmLayer);
        confirmLayer = null;
    }

    /** 删掉文件，并把背景退回纯色 —— 否则卡片还是指着那张已经不存在的图。 */
    private void deletePhoto() {
        Look.deletePhoto(host);
        if (kind == Look.PHOTO) {
            kind = Look.SOLID;
            look = Look.of(host, kind, cardBg, inkPref, veilStep, pattern, blurStep);
            persist();
            if (host instanceof MainActivity) ((MainActivity) host).applyLook();
        }
        buildBackground();
        refreshPreview();
    }

    // -------------------------------------------------------------- 字号

    private void setupSeek() {
        SeekBar sb = (SeekBar) findViewById(R.id.sp_seek);
        sb.setMax((int) (SP_MAX - SP_MIN));
        sb.setProgress(Math.round(sp - SP_MIN));
        spValue.setText(fmt(sp));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                sp = SP_MIN + progress;
                spValue.setText(fmt(sp));
                refreshPreview();
                persist();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
    }

    private String fmt(float v) {
        if (Math.abs(v - Math.round(v)) < 0.05f) return Math.round(v) + " sp";
        return String.format("%.1f sp", v);
    }

    // -------------------------------------------------------------- 应用

    /** rebuild 为 true 时重建背景网格（换背景要改选中框）。 */
    private void apply(boolean rebuild) {
        syncLook(false);
        persist();
        if (rebuild) buildBackground();
        buildInks();
        refreshPreview();
        if (host instanceof MainActivity) ((MainActivity) host).applyLook();
    }

    private void persist() {
        prefs.edit()
                .putInt(Look.KEY_CARD_BG, cardBg)
                .putInt(Look.KEY_INK, inkPref)
                .putFloat(Look.KEY_SP, sp)
                .putString(Look.KEY_PATTERN, pattern)
                .putInt(Look.KEY_KIND, kind)
                .putInt(Look.KEY_VEIL, veilStep)
                .putInt(Look.KEY_BLUR, blurStep)
                .putBoolean(Look.KEY_BOLD, bold)
                .apply();
    }

    private void refreshPreview() {
        boolean hasArt = look.art != null;
        int base = hasArt ? Look.avgColor(look.art) : look.bg;
        previewCard.setBackground(new CardBgDrawable(
                base,
                Ui.blend(0xFF000000, base, hasArt ? 0.14f : 0.06f),
                Ui.dp(host, 26), Ui.dp(host, 1f),
                look.art, hasArt ? 1f : 0f,
                look.veilColor, hasArt ? look.veil : 0f));

        int textBase = look.inkLight ? look.veilColor : base;
        previewLabel.setTextColor(Ui.blend(look.ink, textBase, 0.26f));
        previewBody.setTextColor(look.ink);
        previewBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        previewBody.setTypeface(bold
                ? android.graphics.Typeface.DEFAULT_BOLD
                : android.graphics.Typeface.DEFAULT);
        previewCount.setTextColor(Ui.blend(look.ink, textBase, 0.14f));
    }
}
