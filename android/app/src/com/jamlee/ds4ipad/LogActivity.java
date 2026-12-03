package com.jamlee.ds4ipad;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

/** 运行日志：全屏页面，等宽字，右上角可以再拉一次。 */
public class LogActivity extends Activity {

    private TextView tv;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.init(new Cfg(this).lang());
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        setContentView(build());
        load();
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
        sc.setElevation(Ui.dp(this, 2));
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
                try (DatagramSocket s = new DatagramSocket()) {
                    s.setSoTimeout(1200);
                    byte[] q = "LOG".getBytes();
                    s.send(new DatagramPacket(q, q.length,
                            InetAddress.getByName("127.0.0.1"), 9101));
                    byte[] buf = new byte[4096];
                    DatagramPacket r = new DatagramPacket(buf, buf.length);
                    s.receive(r);
                    txt = new String(buf, 0, r.getLength());
                } catch (Exception ignored) { }
                final String got = txt;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (got == null) tv.setText(L.s("读不到原生端日志（进程没在跑）",
                                "No log from the native side (ds4net not running)"));
                        else tv.setText(got.startsWith("LOG\n") ? got.substring(4) : got);
                    }
                });
            }
        }).start();
    }
}
