package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 二次元粉紫装扮：浅色底、白卡片、粉紫渐变按钮。不依赖 appcompat。 */
public class Ui {
    /** 背景渐变的两端：淡粉 → 淡紫 */
    public static final int BG      = 0xFFFDF6FF;
    public static final int BG2     = 0xFFF1EEFF;
    public static final int CARD    = 0xFFFFFFFF;
    public static final int CARD_HI = 0xFFF8F1FF;
    public static final int TEXT    = 0xFF3B2E4F;
    public static final int SUB     = 0xFF958AA8;
    public static final int ACCENT  = 0xFFFF6FAE;
    public static final int ACCENT2 = 0xFF9B7BFF;
    /** 卡片描边，很淡的紫 */
    public static final int LINE    = 0xFFF0E4FA;
    public static final int GOOD    = 0xFF35C8A0;
    public static final int WARN    = 0xFFFFB020;
    /** 强调色块上的文字色 */
    public static final int ON_ACCENT = 0xFFFFFFFF;

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    public static GradientDrawable round(int color, int radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable roundStroke(int fill, int stroke, int radiusDp, Context c, int wDp) {
        GradientDrawable g = round(fill, radiusDp, c);
        g.setStroke(dp(c, wDp), stroke);
        return g;
    }

    /** 整屏背景：粉到紫的斜向渐变 */
    public static GradientDrawable background(Context c) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{BG, 0xFFFBF3FF, BG2});
        return g;
    }

    /** 强调色：粉到紫的水平渐变 */
    public static GradientDrawable accent(Context c, int radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFFF8FBE, 0xFFA98CFF});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(roundStroke(CARD, LINE, 20, c, 1));
        l.setElevation(dp(c, 2));
        int p = dp(c, 16);
        l.setPadding(p, p, p, p);
        return l;
    }

    public static TextView label(Context c, String text, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
        return t;
    }

    public static TextView button(Context c, String text, boolean primary) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(primary ? ON_ACCENT : TEXT);
        t.setBackground(primary
                ? accent(c, 12)
                : roundStroke(CARD, 0xFFE7DBF7, 12, c, 1));
        int h = dp(c, 40), w = dp(c, 14);
        t.setPadding(w, 0, w, 0);
        t.setMinHeight(h);
        t.setMinWidth(dp(c, 64));
        t.setClickable(true);
        return t;
    }

    /** 小标签按钮：卡片底部那排 P1 / 映射 / 关闭，越轻越好，别抢卡片的戏 */
    public static TextView chip(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(12.5f);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(TEXT);
        t.setBackground(roundStroke(0xFFF8F3FE, 0xFFEDE2FA, 10, c, 1));
        t.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        t.setMinHeight(dp(c, 32));
        t.setClickable(true);
        return t;
    }

    /** 端口号那种「当前值」的标签：粉底粉字（P空 用橙色） */
    public static void accentChip(TextView t, boolean warn, Context c) {
        t.setTextColor(warn ? WARN : ACCENT);
        t.setBackground(roundStroke(warn ? 0xFFFFF5E6 : 0xFFFFEAF4,
                warn ? 0xFFFFE0B8 : 0xFFFFD3E6, 10, c, 1));
    }
}
