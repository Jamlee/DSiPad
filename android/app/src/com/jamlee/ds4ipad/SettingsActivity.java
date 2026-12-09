package com.jamlee.ds4ipad;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Settings page: language, run log, save. Three items, nothing invented. */
public class SettingsActivity extends Activity {

    private static final String[] KEYS = {"auto", "zh", "en"};

    private Cfg cfg;
    private int lang = 0;
    private TextView langValue;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        Ui.hidePointer(this);
        cfg = new Cfg(this);
        L.init(cfg.lang());
        lang = cfg.lang().equals("zh") ? 1 : (cfg.lang().equals("en") ? 2 : 0);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        Ui.immersive(this);
        setContentView(build());
        Probe.track(this, "SettingsActivity");
    }

    private String langName(int i) {
        return i == 1 ? "中文" : (i == 2 ? "English" : L.s("跟随系统", "Follow system"));
    }

    private View row(String key, String value) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);

        TextView k = Ui.label(this, key, 15, Ui.TEXT, false);
        r.addView(k, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = Ui.label(this, value, 14, Ui.SUB, false);
        r.addView(v);
        TextView a = Ui.label(this, "›", 17, Ui.SUB, false);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = Ui.dp(this, 8);
        r.addView(a, alp);
        return r;
    }

    private View build() {
        LinearLayout page = Page.screen(this, L.s("设置", "Settings"));
        LinearLayout body = Page.body(this, page);

        /* language: the row itself cycles, no dropdown — same three choices, one less control */
        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 12), Ui.dp(this, 11), Ui.dp(this, 12), Ui.dp(this, 11));

        TextView head = Ui.label(this, L.s("语言", "Language"), 11.5f, Ui.SUB, false);
        card.addView(head);

        final View langRow = row(L.s("界面语言", "Language"), langName(lang));
        langValue = (TextView) ((LinearLayout) langRow).getChildAt(1);
        langRow.setClickable(true);
        langRow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                lang = (lang + 1) % 3;
                langValue.setText(langName(lang));
            }
        });
        LinearLayout.LayoutParams lrp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        lrp.topMargin = Ui.dp(this, 4);
        card.addView(langRow, lrp);

        TextView hint = Ui.label(this, L.s("跟随系统 / 中文 / English 三选一，换完重建主界面",
                "Follow system, Chinese or English - the main screen rebuilds after saving"),
                11, Ui.DIM, false);
        hint.setLineSpacing(Ui.dp(this, 2), 1f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Ui.dp(this, 2);
        card.addView(hint, hlp);
        body.addView(card);

        /* run log */
        LinearLayout card2 = Ui.card(this);
        card2.setPadding(Ui.dp(this, 12), Ui.dp(this, 11), Ui.dp(this, 12), Ui.dp(this, 11));
        View logRow = row(L.s("运行日志", "Run log"), "");
        logRow.setClickable(true);
        logRow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(SettingsActivity.this, LogActivity.class)); }
        });
        card2.addView(logRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40)));
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        c2.topMargin = Ui.dp(this, 9);
        body.addView(card2, c2);

        TextView save = Ui.button(this, L.s("保存", "Save"), true);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                /* 只写盘，不动 L：首页靠「cfg.lang() 和 L.mode() 不一样」来决定要不要整页重建，
                   这里顺手 L.init 就等于把那个判据抹平了——首页不重建，静态标签留在旧语言，
                   界面上就变成半中半英（"Theme" 和「手柄源」同屏）。 */
                cfg.setLang(KEYS[lang]);
                finish();
            }
        });
        LinearLayout.LayoutParams svp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 46));
        svp.topMargin = Ui.dp(this, 16);
        page.addView(save, svp);

        /* says out loud that this page is deliberately short */
        TextView foot = Ui.label(this, L.s("真机这一页目前只有语言、运行日志、保存三项",
                "This page has exactly three things: language, run log, save"), 10, Ui.DIM, false);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.topMargin = Ui.dp(this, 10);
        page.addView(foot, flp);

        return page;
    }
}
