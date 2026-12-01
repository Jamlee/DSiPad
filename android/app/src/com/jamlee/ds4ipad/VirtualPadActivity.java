package com.jamlee.ds4ipad;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

/** 虚拟手柄：全屏横屏，多点触控合成手柄位，60Hz 直发 iPad。 */
public class VirtualPadActivity extends Activity implements PadView.Listener {

    private int port;
    private String ip;
    private int udpPort;
    private volatile int bits, hatX, hatY;
    private volatile float lx, ly;
    private volatile boolean running = true;
    private final java.util.concurrent.atomic.AtomicLong seq =
            new java.util.concurrent.atomic.AtomicLong();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(0xFF07090C);
        getWindow().setNavigationBarColor(0xFF07090C);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        port = getIntent().getIntExtra("port", 0);
        Cfg c = new Cfg(this);
        ip = c.ip();
        udpPort = c.port();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF07090C);

        PadView pad = new PadView(this, this);
        root.addView(pad, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        /* 顶部并排：操控切换 + 退出 */
        android.widget.LinearLayout bar = new android.widget.LinearLayout(this);
        bar.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        bar.setGravity(android.view.Gravity.CENTER);

        final TextView modeBtn = Ui.button(this, "\u6447\u6746", false);
        modeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int m = pad.getMode() == PadView.MODE_STICK ? PadView.MODE_DPAD : PadView.MODE_STICK;
                pad.setMode(m);
                modeBtn.setText(m == PadView.MODE_STICK ? "\u6447\u6746" : "\u5341\u5b57");
            }
        });

        TextView exit = Ui.button(this, "\u9000\u51fa", false);
        exit.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });

        bar.addView(modeBtn, new android.widget.LinearLayout.LayoutParams(
                Ui.dp(this, 96), Ui.dp(this, 40)));
        android.widget.LinearLayout.LayoutParams gap = new android.widget.LinearLayout.LayoutParams(
                Ui.dp(this, 10), 1);
        bar.addView(new View(this), gap);
        bar.addView(exit, new android.widget.LinearLayout.LayoutParams(
                Ui.dp(this, 96), Ui.dp(this, 40)));

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this, 40));
        barLp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
        barLp.topMargin = Ui.dp(this, 12);
        root.addView(bar, barLp);

        setContentView(root);
        startSender();
    }

    @Override
    public void onState(int b, int hx, int hy, float ax, float ay) {
        bits = b; hatX = hx; hatY = hy; lx = ax; ly = ay;
    }

    private void startSender() {
        new Thread(new Runnable() {
            public void run() {
                try (DatagramSocket s = new DatagramSocket()) {
                    String lastState = null;
                    long lastMs = 0;
                    InetAddress dst = InetAddress.getByName(ip);
                    while (running) {
                        String state = Integer.toHexString(bits) + " "
                                + fmt(lx) + " " + fmt(ly) + " 0.000 0.000 0.000 0.000 "
                                + hatX + " " + hatY;
                        long now = System.currentTimeMillis();
                        /* 只在状态变化时发；静止时 1 秒一次心跳，够 iPad 判在线 */
                        if (!state.equals(lastState) || now - lastMs >= 1000) {
                            String msg = "DS4P " + port + " " + seq.getAndIncrement() + " " + state + " V";
                            byte[] out = msg.getBytes();
                            s.send(new DatagramPacket(out, out.length, dst, udpPort));
                            lastState = state;
                            lastMs = now;
                        }
                        Thread.sleep(16);
                    }
                } catch (Exception ignored) { }
            }
        }).start();
    }

    private static String fmt(float v) {
        return String.format(java.util.Locale.US, "%.3f", v);
    }

    @Override
    protected void onDestroy() {
        running = false;
        super.onDestroy();
    }
}
