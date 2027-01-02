package com.jamlee.ds4ipad;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Theme picker as a full page, matching the proposal: back arrow, tagline,
 * a two-column grid of the 30 skins, and a footer naming the active one.
 */
public class ThemeActivity extends Activity {

    /* the grid is rebuilt on every pick; keep it so the scroll position survives */
    private ScrollView gridScroll;
    private PadBus.Tail tail;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        Ui.hidePointer(this);
        Cfg cfg = new Cfg(this);
        L.init(cfg.lang());
        paintWindow();
        setContentView(build());
        Probe.track(this, "ThemeActivity");
        tail = Page.leaveOnPad(this);
    }

    @Override
    protected void onDestroy() {
        PadBus.get().clearTail(tail);
        super.onDestroy();
    }

    /** Window chrome in the current palette. Painting it before the rebuild keeps the
        blank frame from showing up as a black flash between two skins. */
    private void paintWindow() {
        getWindow().setBackgroundDrawable(new ColorDrawable(Ui.BG));
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        Ui.immersive(this);
    }

    /** Swap the skin and redraw this page in place: no window recreation, no flash. */
    private void reSkin(int idx) {
        Ui.setIndex(this, idx);
        PadBus.get().sendTheme(Ui.THEMES[idx].key);   /* tell the iPad to follow */
        final int keep = gridScroll == null ? 0 : gridScroll.getScrollY();
        Ui.load(this);
        paintWindow();
        View page = build();
        setContentView(page);
        if (gridScroll != null) {
            gridScroll.scrollTo(0, keep);
            gridScroll.post(new Runnable() {
                public void run() { if (gridScroll != null) gridScroll.scrollTo(0, keep); }
            });
        }
    }

    private View build() {
        LinearLayout page = Page.screen(this, L.s("主题", "Theme"));
        LinearLayout body = Page.body(this, page);

        TextView tag = Ui.label(this, L.s(Ui.THEMES.length + " 套皮肤，点哪套用哪套",
                Ui.THEMES.length + " skins, tap one to apply"), 12, Ui.SUB, false);
        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tagLp.bottomMargin = Ui.dp(this, 10);
        body.addView(tag, tagLp);

        final int cur = Ui.index(this);
        int gap = Ui.dp(this, 9);
        int cellW = (getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 32) - gap) / 2;
        int cellH = cellW * 3 / 4;
        final int radius = Ui.dp(this, 13);

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);

        LinearLayout line = null;
        for (int i = 0; i < Ui.THEMES.length; i++) {
            final int idx = i;
            final Ui.Theme th = Ui.THEMES[i];
            if (i % 2 == 0) {
                line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = Ui.dp(this, 9);
                grid.addView(line, lp);
            }

            FrameLayout cell = new FrameLayout(this);
            cell.setClipToOutline(true);
            cell.setForeground(Ui.tapOver(13, this));
            cell.setOutlineProvider(new ViewOutlineProvider() {
                public void getOutline(View v, Outline o) {
                    o.setRoundRect(0, 0, cellW, cellH, radius);
                }
            });

            ImageView pic = new ImageView(this);
            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (th.bgRes != 0) pic.setImageResource(th.bgRes);
            else pic.setBackgroundColor(th.bg());
            cell.addView(pic, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            /* bottom scrim so the label stays readable on light art */
            View shade = new View(this);
            shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{0xE6000000, 0x33000000}));
            cell.addView(shade, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.START);
            nlp.leftMargin = Ui.dp(this, 10);
            nlp.bottomMargin = Ui.dp(this, 8);
            cell.addView(Ui.label(this, th.label, 14, 0xFFFFFFFF, true), nlp);

            if (i == cur) {
                View ring = new View(this);
                ring.setBackground(Ui.roundStroke(0x00000000, Ui.ACCENT_INK, 13, this, 2));
                cell.addView(ring, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.END);
                tlp.topMargin = Ui.dp(this, 7);
                tlp.rightMargin = Ui.dp(this, 7);
                TextView mark = Ui.label(this, L.s("当前", "Now"), 11, 0xFFFFFFFF, false);
                mark.setBackground(Ui.round(Ui.ACCENT, 7, this));
                mark.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));
                cell.addView(mark, tlp);
            }

            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(cellW, cellH);
            if (i % 2 == 1) cellLp.leftMargin = gap;
            cell.setClickable(true);
            cell.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    /* stay here: the picker redraws itself so you can keep flipping skins */
                    reSkin(idx);
                }
            });
            line.addView(cell, cellLp);
        }

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(grid);
        gridScroll = sv;
        body.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView foot = Ui.label(this, L.s("当前「" + Ui.THEMES[cur].label + "」· 点其它皮肤立即换肤，主界面同步",
                "Current \"" + Ui.THEMES[cur].label + "\" - tapping another skin applies it at once"),
                11, Ui.DIM, false);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.topMargin = Ui.dp(this, 10);
        body.addView(foot, flp);

        return page;
    }
}
