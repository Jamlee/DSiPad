package com.jamlee.ds4ipad;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/** Settings page: language, stick dead-zone, run log, save. Nothing invented. */
public class SettingsActivity extends Activity {

    private static final String[] KEYS = {"auto", "zh", "en"};

    private Cfg cfg;
    private int lang = 0;
    private TextView langValue;
    private int deadzone = 0;
    private TextView dzValue;
    private boolean assist = false;
    private TextView assistValue;
    private PadBus.Tail tail;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        Ui.hidePointer(this);
        cfg = new Cfg(this);
        L.init(cfg.lang());
        lang = cfg.lang().equals("zh") ? 1 : (cfg.lang().equals("en") ? 2 : 0);
        deadzone = cfg.deadzone();
        assist = cfg.stickFull();
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        Ui.immersive(this);
        setContentView(build());
        Probe.track(this, "SettingsActivity");
        tail = Page.leaveOnPad(this);
    }

    @Override
    protected void onDestroy() {
        PadBus.get().clearTail(tail);
        super.onDestroy();
    }

    private String dzText() {
        return String.format("%.2f", deadzone / 1000f);
    }

    private String onOff(boolean v) {
        return v ? L.s("开", "On") : L.s("关", "Off");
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
        LinearLayout holder = Page.body(this, page);
        /* The cards are taller than a short screen once the stick cards are both present: on the
           settings page body the run-log row fell past the clipped bottom, so it could not be seen
           or tapped. Scroll the cards while save and the footer stay fixed below. */
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        holder.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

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

        /* stick dead-zone: fixed band around 0, radius adjustable; 0 disables it */
        LinearLayout card3 = Ui.card(this);
        card3.setPadding(Ui.dp(this, 12), Ui.dp(this, 11), Ui.dp(this, 12), Ui.dp(this, 11));

        TextView head3 = Ui.label(this, L.s("摇杆死区", "Stick dead-zone"), 11.5f, Ui.SUB, false);
        card3.addView(head3);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setGravity(Gravity.CENTER_VERTICAL);
        TextView k3 = Ui.label(this, L.s("原点死区", "Origin band"), 15, Ui.TEXT, false);
        row3.addView(k3, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        dzValue = Ui.label(this, dzText(), 14, Ui.SUB, false);
        row3.addView(dzValue);
        LinearLayout.LayoutParams r3p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        r3p.topMargin = Ui.dp(this, 4);
        card3.addView(row3, r3p);

        SeekBar seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setProgress(deadzone);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                deadzone = progress;
                dzValue.setText(dzText());
                cfg.setDeadzone(progress);
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        card3.addView(seek);

        TextView hint3 = Ui.label(this, L.s("全局默认：没单独调过的手柄沿用；在手柄设置里可单独覆盖",
                "Global default: pads without their own band inherit this; override per pad in the pad settings"),
                11, Ui.DIM, false);
        hint3.setLineSpacing(Ui.dp(this, 2), 1f);
        LinearLayout.LayoutParams h3p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        h3p.topMargin = Ui.dp(this, 2);
        card3.addView(hint3, h3p);
        /* Same 9 dp gap the cards below already carry: without it the dead-zone card sat flush
           against the language block above */
        LinearLayout.LayoutParams dzp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dzp.topMargin = Ui.dp(this, 9);
        body.addView(card3, dzp);

        /* full-scale assist: a worn stick reads short of its own edge, so a run threshold near full
           never closes; the row is the switch, on by default */
        LinearLayout card5 = Ui.card(this);
        card5.setPadding(Ui.dp(this, 12), Ui.dp(this, 11), Ui.dp(this, 12), Ui.dp(this, 11));

        TextView head5 = Ui.label(this, L.s("满偏辅助", "Full-scale assist"), 11.5f, Ui.SUB, false);
        card5.addView(head5);

        LinearLayout fullRow = (LinearLayout) row(L.s("推满即满偏", "Lift the rim to full"), onOff(assist));
        assistValue = (TextView) fullRow.getChildAt(1);
        fullRow.setClickable(true);
        fullRow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                assist = !assist;
                assistValue.setText(onOff(assist));
                cfg.setStickFull(assist);
            }
        });
        LinearLayout.LayoutParams f5p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        f5p.topMargin = Ui.dp(this, 4);
        card5.addView(fullRow, f5p);

        TextView hint5 = Ui.label(this, L.s("旧手柄推到底也读不满，游戏就判成慢步走；开启后按这只手柄推到的最大处归一，"
                        + "推满那一下会保持住，跑到一半不会自己掉档。默认开启",
                "An old stick stops short of its own edge and the game walks instead of running. On: scale "
                        + "to the reach this pad has and hold full at the rim, so a run cannot drop by itself. On by default"),
                11, Ui.DIM, false);
        hint5.setLineSpacing(Ui.dp(this, 2), 1f);
        LinearLayout.LayoutParams h5p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        h5p.topMargin = Ui.dp(this, 2);
        card5.addView(hint5, h5p);
        LinearLayout.LayoutParams c5 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        c5.topMargin = Ui.dp(this, 9);
        body.addView(card5, c5);

        /* second-generation pads: no system driver, so pairing lives in this app */
        LinearLayout card4 = Ui.card(this);
        card4.setPadding(Ui.dp(this, 12), Ui.dp(this, 11), Ui.dp(this, 12), Ui.dp(this, 11));
        View bleRow = row(L.s("蓝牙手柄", "Bluetooth pads"),
                L.s("Joy-Con 2 / Switch 2 Pro", "Joy-Con 2 / Switch 2 Pro"));
        bleRow.setClickable(true);
        bleRow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(SettingsActivity.this, BleActivity.class)); }
        });
        card4.addView(bleRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40)));
        TextView bleHint = Ui.label(this,
                L.s("二代手柄在 Android 里没有驱动，只能在这里连；一代手柄插上就能用",
                        "Second-generation pads have no Android driver and connect here; first-generation pads work as soon as they are paired"),
                11, Ui.DIM, false);
        bleHint.setLineSpacing(Ui.dp(this, 2), 1f);
        LinearLayout.LayoutParams c4 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        c4.topMargin = Ui.dp(this, 9);
        card4.addView(bleHint);
        body.addView(card4, c4);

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
        TextView foot = Ui.label(this, L.s("真机这一页有语言、摇杆死区、满偏辅助、蓝牙手柄、运行日志、保存",
                "This page has language, stick dead-zone, full-scale assist, Bluetooth pads, run log and save"), 10, Ui.DIM, false);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.topMargin = Ui.dp(this, 10);
        page.addView(foot, flp);

        return page;
    }
}
