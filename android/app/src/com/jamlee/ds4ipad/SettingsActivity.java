package com.jamlee.ds4ipad;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

/** 设置：全屏页面，返回箭头退出。语言换完重建主界面。 */
public class SettingsActivity extends Activity {

    private static final String[] KEYS = {"auto", "zh", "en"};
    private Cfg cfg;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = new Cfg(this);
        L.init(cfg.lang());
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        setContentView(build());
    }

    private View build() {
        LinearLayout page = Page.screen(this, L.s("设置", "Settings"));
        LinearLayout body = Page.body(this, page);

        LinearLayout card = Ui.card(this);
        card.addView(Ui.label(this, L.s("语言", "Language"), 12, Ui.SUB, false));

        final Spinner spin = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{L.s("跟随系统", "Follow system"), "中文", "English"});
        spin.setAdapter(ad);
        String cur = cfg.lang();
        spin.setSelection(cur.equals("zh") ? 1 : (cur.equals("en") ? 2 : 0));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 44));
        slp.topMargin = Ui.dp(this, 6);
        card.addView(spin, slp);
        body.addView(card);

        LinearLayout card2 = Ui.card(this);
        card2.setOrientation(LinearLayout.HORIZONTAL);
        card2.setGravity(Gravity.CENTER_VERTICAL);
        card2.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(SettingsActivity.this, LogActivity.class)); }
        });
        TextView logT = Ui.label(this, L.s("运行日志", "Run log"), 15, Ui.TEXT, false);
        card2.addView(logT, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card2.addView(Ui.label(this, "›", 18, Ui.SUB, false));
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        c2.topMargin = Ui.dp(this, 12);
        body.addView(card2, c2);

        TextView save = Ui.button(this, L.s("保存", "Save"), true);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String nl = KEYS[spin.getSelectedItemPosition()];
                cfg.setLang(nl);
                L.init(nl);
                finish();
            }
        });
        LinearLayout.LayoutParams svp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 46));
        svp.topMargin = Ui.dp(this, 20);
        page.addView(save, svp);

        return page;
    }
}
