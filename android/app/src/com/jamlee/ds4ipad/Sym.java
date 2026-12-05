package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 面键符号手绘：✕ ○ △ □ 用同一个外接框和同一条线宽画出来。
 *
 * 以前直接用字体写这四个字，✕ 和 □ 在同一字号下体积差一大截，
 * 排成一列像没对齐；虚拟手柄那边早就改成手绘了，这里把设置页也统一过来。
 */
public class Sym extends View {

    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path PATH = new Path();
    private static final RectF RECT = new RectF();

    private final int bit;
    private final int color;
    private final int sizePx;

    public Sym(Context c, int bit, int sizeDp, int color) {
        super(c);
        this.bit = bit;
        this.sizePx = Ui.dp(c, sizeDp);
        this.color = color;
    }

    /** ✕ 0 ○ 1 △ 2 □ 3；不是这四个面键返回 -1 */
    public static int bitOf(String s) {
        if (s == null || s.length() != 1) return -1;
        switch (s.charAt(0)) {
            case '✕': case 'X': return 0;
            case '○': case 'O': return 1;
            case '△': case 'T': return 2;
            case '□': case 'S': return 3;
            default: return -1;
        }
    }

    public static boolean isFace(String s) { return bitOf(s) >= 0; }

    /**
     * 键帽：面键画手绘符号，其余（L1 / START 等）还是文字。
     * 尺寸固定，所以一列排下去四颗键是齐的。
     */
    public static class Chip extends FrameLayout {
        private final int wDp, hDp;
        private String name = "";
        private boolean accent;

        public Chip(Context c, int widthDp, int heightDp, int textSizeDp) {
            super(c);
            wDp = widthDp;
            hDp = heightDp;
            setLayoutParams(new FrameLayout.LayoutParams(Ui.dp(c, wDp), Ui.dp(c, hDp)));
            setMinimumWidth(Ui.dp(c, wDp));
            setMinimumHeight(Ui.dp(c, hDp));
            setClickable(true);
        }

        public Chip(Context c, int widthDp, int heightDp) {
            this(c, widthDp, heightDp, 0);
        }

        public void setAccent(boolean on) {
            accent = on;
            rebuild();
        }

        public void setText(CharSequence t) {
            name = t == null ? "" : t.toString();
            rebuild();
        }

        private void rebuild() {
            removeAllViews();
            int b = bitOf(name);
            setBackground(Ui.round(accent ? Ui.mix(Ui.CARD, Ui.ACCENT, 0.14) : Ui.CARD_HI, 9, getContext()));
            if (b >= 0) {
                Sym s = new Sym(getContext(), b, (int) (hDp * 0.56f),
                        accent ? Ui.ACCENT : Ui.TEXT);
                LayoutParams lp = new LayoutParams(
                        LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                lp.gravity = android.view.Gravity.CENTER;
                addView(s, lp);
            } else {
                android.widget.TextView t = Ui.label(getContext(), name, 12.5f,
                        accent ? Ui.ACCENT : Ui.TEXT, false);
                t.setGravity(android.view.Gravity.CENTER);
                LayoutParams lp = new LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
                addView(t, lp);
            }
        }
    }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(sizePx, sizePx);
    }

    @Override
    protected void onDraw(Canvas c) {
        draw(c, bit, getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()), color);
    }

    /** 与 PadView.drawGlyph 同一套比例：外形框一样大，线宽一样粗 */
    public static void draw(Canvas c, int bit, float cx, float cy, float s, int color) {
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeCap(Paint.Cap.ROUND);
        P.setStrokeJoin(Paint.Join.ROUND);
        P.setStrokeWidth(s * 0.125f);
        P.setColor(color);

        if (bit == 1) {
            c.drawCircle(cx, cy, s * 0.395f, P);
        } else if (bit == 3) {
            float h = s * 0.385f;
            RECT.set(cx - h, cy - h, cx + h, cy + h);
            float rr = s * 0.12f;
            c.drawRoundRect(RECT, rr, rr, P);
        } else if (bit == 2) {
            PATH.reset();
            PATH.moveTo(cx, cy - s * 0.405f);
            PATH.lineTo(cx + s * 0.415f, cy + s * 0.335f);
            PATH.lineTo(cx - s * 0.415f, cy + s * 0.335f);
            PATH.close();
            c.drawPath(PATH, P);
        } else {
            float d = s * 0.365f;
            c.drawLine(cx - d, cy - d, cx + d, cy + d, P);
            c.drawLine(cx + d, cy - d, cx - d, cy + d, P);
        }
        P.setStrokeCap(Paint.Cap.BUTT);
    }
}
