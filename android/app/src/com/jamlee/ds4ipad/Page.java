package com.jamlee.ds4ipad;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 全屏子页面的壳：粉紫渐变底 + 一颗返回箭头 + 标题。设置、日志都用它。 */
public class Page {

    public static LinearLayout screen(final Activity a, String title) {
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackground(Ui.background(a));
        int p = Ui.dp(a, 16);
        page.setPadding(p, Ui.dp(a, 10), p, p);

        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        TextView back = Ui.label(a, "←", 20, Ui.TEXT, true);
        back.setGravity(Gravity.CENTER);
        back.setBackground(Ui.roundStroke(Ui.CARD, Ui.LINE, 12, a, 1));
        back.setClickable(true);
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { a.finish(); }
        });
        bar.addView(back, new LinearLayout.LayoutParams(Ui.dp(a, 40), Ui.dp(a, 40)));

        TextView t = Ui.label(a, title, 19, Ui.TEXT, true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = Ui.dp(a, 12);
        bar.addView(t, tp);

        page.addView(bar);
        return page;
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
