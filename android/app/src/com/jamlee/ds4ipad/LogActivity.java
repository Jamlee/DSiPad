package com.jamlee.ds4ipad;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 运行日志：全屏页面，等宽字，右上角可以再拉一次。 */
public class LogActivity extends Activity {

    private TextView tv;
    private PadBus.Tail tail;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        Ui.hidePointer(this);
        L.init(new Cfg(this).lang());
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        Ui.immersive(this);
        setContentView(build());
        Probe.track(this, "LogActivity");
        tail = Page.leaveOnPad(this);
        load();
    }

    @Override
    protected void onDestroy() {
        PadBus.get().clearTail(tail);
        super.onDestroy();
    }

    private View build() {
        LinearLayout page = Page.screen(this, L.s("运行日志", "Run log"));
        LinearLayout body = Page.body(this, page);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView tip = Ui.label(this, L.s("最近 200 行", "Last 200 lines"), 12, Ui.SUB, false);
        bar.addView(tip, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView again = Ui.button(this, L.s("刷新", "Reload"), false);
        again.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { load(); }
        });
        bar.addView(again, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34)));
        body.addView(bar);

        tv = Ui.label(this, L.s("读取中…", "Loading…"), 12, Ui.TEXT, false);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(Ui.dp(this, 3), 1f);

        ScrollView sc = new ScrollView(this);
        sc.setBackground(Ui.roundStroke(Ui.CARD, Ui.LINE, 20, this, 1));
        int p = Ui.dp(this, 14);
        sc.setPadding(p, p, p, p);
        sc.addView(tv);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = Ui.dp(this, 10);
        body.addView(sc, slp);

        return page;
    }

    private void load() {
        tv.setText(L.s("读取中…", "Loading…"));
        new Thread(new Runnable() {
            public void run() {
                String txt = null;
                try {
                    /* 读本进程自己的 logcat：不需要 root，也不用再问原生端（那个进程已撤）。
                       有些 ROM 上 logcat 会一直挂着不退出（缓冲区被别人占住时尤其明显），
                       所以这里自己掐表：读够时间就 destroy，绝不留一个还活着的子进程。 */
                    Process p = Runtime.getRuntime().exec(
                            new String[]{"logcat", "-d", "-t", "200", "-v", "time"});
                    final Process kill = p;
                    new Thread(new Runnable() {
                        public void run() {
                            try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
                            try { kill.destroy(); } catch (Throwable ignored) { }
                        }
                    }).start();
                    java.io.BufferedReader r = new java.io.BufferedReader(
                            new java.io.InputStreamReader(p.getInputStream()));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = r.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                    r.close();
                    try { p.waitFor(); } catch (InterruptedException ignored) { }
                    txt = sb.toString();
                } catch (Throwable ignored) { }
                final String got = txt;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (got == null || got.length() == 0) {
                            tv.setText(L.s("读不到系统日志", "No log available"));
                        } else {
                            tv.setText(got);
                        }
                    }
                });
            }
        }).start();
    }
}

