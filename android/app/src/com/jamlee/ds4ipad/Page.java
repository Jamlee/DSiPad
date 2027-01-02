package com.jamlee.ds4ipad;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 全屏子页面的壳：粉紫渐变底 + 一颗返回箭头 + 标题。设置、日志都用它。 */
public class Page {

    /**
     * Leave the page on the next pad button press or when a pad goes away. These pages are here for
     * one tap; a press means the player is back on the pad, and a page left open would sit in front
     * of the board. A pad that disappears takes the page with it — the page would be describing a
     * controller that is no longer connected, and the board is where the change is visible.
     *
     * <p>Sticks do not count — a drifting stick fires continuously. The grace window in
     * {@link com.jamlee.ds4ipad.core.PadDismiss} keeps a press that is already in flight from
     * closing the page it just opened.
     */
    public static PadBus.Tail leaveOnPad(final Activity a) {
        final long opened = android.os.SystemClock.elapsedRealtime();
        final PadBus bus = PadBus.get();
        final PadBus.Tail tail = new PadBus.Tail() {
            public void padKey(boolean down, boolean repeat) {
                if (!com.jamlee.ds4ipad.core.PadDismiss.onPress(opened,
                        android.os.SystemClock.elapsedRealtime(), down, repeat)) return;
                leave();
            }

            public void padGone() {
                leave();
            }

            /** Unregister before finishing, so a second signal cannot finish the page twice. */
            private void leave() {
                bus.clearTail(this);
                a.runOnUiThread(new Runnable() {
                    public void run() { a.finish(); }
                });
            }
        };
        bus.setTail(tail);
        return tail;
    }

    public static LinearLayout screen(final Activity a, String title) {
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackground(Ui.background(a));
        int p = Ui.dp(a, 16);
        page.setPadding(p, Ui.dp(a, 10), p, p);

        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        /* 「←」当文字画永远对不齐：字形自带左右边距和上下行高，40dp 方框里
           看起来总往右下坠，换字体换字号还会再偏一次。这里改成用 Canvas 画两笔，
           几何中心就是控件中心，跟字体无关 */
        FrameLayout back = new FrameLayout(a);
        back.setBackground(Ui.round(Ui.CARD, 12, a));
        back.setClickable(true);
        back.setContentDescription(L.s("返回", "Back"));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { a.finish(); }
        });
        back.addView(new Arrow(a), new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        bar.addView(back, new LinearLayout.LayoutParams(Ui.dp(a, 40), Ui.dp(a, 40)));

        TextView t = Ui.label(a, title, 19, Ui.TEXT, true);
        /* 和返回键同高同中：标题撑满 40dp 行高再用 CENTER_VERTICAL，
           只靠 baseline 对齐会矮半个字身 */
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(a, 40));
        tp.leftMargin = Ui.dp(a, 12);
        bar.addView(t, tp);

        page.addView(bar);
        return page;
    }

    /** 返回箭头：两条圆头线段，坐标全按控件尺寸的比例算，任何 dpi 都在正中 */
    static class Arrow extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Arrow(Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(Ui.TEXT);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            /* 左右严格对称：箭尖和两臂到中心的距离相等，包围盒中心就是控件中心。
               尺寸压到 40dp 方框里约 9dp 宽、13dp 高，比标题轻一档 */
            p.setStrokeWidth(Math.max(1.3f * getResources().getDisplayMetrics().density,
                    w * 0.032f));
            float cx = w * 0.5f, cy = h * 0.5f;
            float tipX = cx - w * 0.105f;
            float armX = cx + w * 0.105f;
            float armY = h * 0.155f;
            path.reset();
            path.moveTo(armX, cy - armY);
            path.lineTo(tipX, cy);
            path.lineTo(armX, cy + armY);
            cv.drawPath(path, p);
        }
    }

    /** 内容区：占满剩余高度，里面的卡片自己贴顶 */
    public static LinearLayout body(Activity a, LinearLayout page) {
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = Ui.dp(a, 14);
        page.addView(body, lp);
        return body;
    }
}
