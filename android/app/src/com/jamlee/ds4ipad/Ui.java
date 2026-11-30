package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 极简暗色样式：卡片、主按钮、次按钮、状态点。不依赖 appcompat。 */
public class Ui {
    public static final int BG      = 0xFF0E1116;
    public static final int CARD    = 0xFF171C24;
    public static final int CARD_HI = 0xFF1F2733;
    public static final int TEXT    = 0xFFE7ECF3;
    public static final int SUB     = 0xFF8A94A6;
    public static final int ACCENT  = 0xFF4C8DFF;
    public static final int GOOD    = 0xFF3ECF8E;
    public static final int WARN    = 0xFFF2A33C;
    /** 强调色块上的文字色 */
    public static final int ON_ACCENT = 0xFF0E1116;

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

    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(CARD, 16, c));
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
        t.setTextColor(primary ? 0xFFFFFFFF : TEXT);
        t.setBackground(primary
                ? round(ACCENT, 12, c)
                : roundStroke(CARD_HI, 0xFF2C3543, 12, c, 1));
        int h = dp(c, 40), w = dp(c, 14);
        t.setPadding(w, 0, w, 0);
        t.setMinHeight(h);
        t.setMinWidth(dp(c, 64));
        t.setClickable(true);
        return t;
    }
}
