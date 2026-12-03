package com.jamlee.ds4ipad;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 全屏按钮映射页：左边手柄按下的键，右边 iPad 上报告的按钮，点一行就地改。
 * 和设置、日志同一套壳，不再用系统对话框 + 十二个下拉框。
 */
public class MapActivity extends Activity {

    static final String[] NAMES = {"✕", "○", "△", "□", "L1", "R1", "L2", "R2",
            "L3", "R3", "START", "SELECT"};

    private int pad;
    private Cfg cfg;
    private final int[] cur = new int[12];
    private final TextView[] vals = new TextView[12];

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        pad = getIntent().getIntExtra("pad", 0);
        cfg = new Cfg(this);

        String[] parts = cfg.map(pad).split(",");
        for (int i = 0; i < 12; i++) {
            try { cur[i] = Integer.parseInt(parts[i].trim()); } catch (Exception e) { cur[i] = i; }
        }

        LinearLayout page = Page.screen(this, "P" + (pad + 1) + L.s(" 按钮映射", " mapping"));
        LinearLayout body = Page.body(this, page);

        TextView hint = Ui.label(this,
                L.s("左列是手柄按下的键，右列是 iPad 认到的按钮。点一行就地改。",
                        "Left: pad button. Right: what the iPad reports. Tap a row to change."),
                12, Ui.SUB, false);
        hint.setLineSpacing(Ui.dp(this, 3), 1f);
        body.addView(hint);

        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = Ui.dp(this, 10);
        body.addView(sc, slp);

        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 4));
        sc.addView(card, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        for (int i = 0; i < 12; i++) {
            card.addView(row(i));
            if (i < 11) {
                View line = new View(this);
                line.setBackgroundColor(Ui.LINE);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.5f)));
                card.addView(line, llp);
            }
        }

        TextView save = Ui.button(this, L.s("保存", "Save"), true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 50));
        blp.topMargin = Ui.dp(this, 14);
        page.addView(save, blp);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { save(); }
        });

        setContentView(page);
    }

    private View row(final int i) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setMinimumHeight(Ui.dp(this, 46));
        l.setPadding(0, Ui.dp(this, 7), 0, Ui.dp(this, 7));
        l.setClickable(true);
        l.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pick(i); }
        });

        TextView k = Ui.label(this, NAMES[i], 15, Ui.TEXT, true);
        l.addView(k, new LinearLayout.LayoutParams(Ui.dp(this, 74),
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView s = Ui.label(this, "→", 13, 0xFFC9B9DC, false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        sp.leftMargin = Ui.dp(this, 6);
        sp.rightMargin = Ui.dp(this, 10);
        s.setGravity(Gravity.END);
        l.addView(s, sp);

        TextView v = Ui.chip(this, NAMES[cur[i]]);
        Ui.accentChip(v, false, this);
        v.setMinHeight(Ui.dp(this, 30));
        v.setMinWidth(Ui.dp(this, 54));
        vals[i] = v;
        l.addView(v);
        return l;
    }

    /** 底部选择面板：12 个目标按钮，四列，点了即改 */
    private void pick(final int i) {
        final Dialog d = new Dialog(this, R.style.AppDialog);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.round(Ui.CARD, 24, this));
        int p = Ui.dp(this, 18);
        panel.setPadding(p, Ui.dp(this, 10), p, Ui.dp(this, 18));

        View grip = new View(this);
        grip.setBackground(Ui.round(0xFFE3D2F6, 3, this));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        panel.addView(grip, glp);

        TextView title = Ui.label(this, NAMES[i] + L.s(" 映射到哪个按钮", " maps to"), 15, Ui.TEXT, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dp(this, 14);
        tlp.bottomMargin = Ui.dp(this, 12);
        panel.addView(title, tlp);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        for (int j = 0; j < 12; j++) {
            boolean on = (j == cur[i]);
            final int target = j;
            TextView t = Ui.chip(this, NAMES[j]);
            t.setGravity(Gravity.CENTER);
            t.setTextSize(14);
            if (on) Ui.accentChip(t, false, this);
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    cur[i] = target;
                    vals[i].setText(NAMES[target]);
                    Ui.accentChip(vals[i], false, MapActivity.this);
                    d.dismiss();
                }
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.height = Ui.dp(this, 46);
            lp.columnSpec = GridLayout.spec(j % 4, 1f);
            lp.setMargins(Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3));
            grid.addView(t, lp);
        }
        panel.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView cancel = Ui.label(this, L.s("取消", "Cancel"), 13, Ui.SUB, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setClickable(true);
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { d.dismiss(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        clp.topMargin = Ui.dp(this, 10);
        panel.addView(cancel, clp);

        d.setContentView(panel);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
    }

    private void save() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            if (i > 0) sb.append(',');
            sb.append(cur[i]);
        }
        cfg.setMap(pad, sb.toString());
        /* 回主界面 onResume 会自动推一份配置给原生端，这里不用重复发 */
        finish();
    }
}
