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

        TextView exit = Ui.button(this, "\u9000\u51fa", false);
        exit.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                Ui.dp(this, 108), Ui.dp(this, 40));
        elp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
        elp.topMargin = Ui.dp(this, 12);
        root.addView(exit, elp);

        setContentView(root);
        startSender();
    }

    @Override
    public void onState(int b, int hx, int hy) {
        bits = b; hatX = hx; hatY = hy;
    }

    private void startSender() {
        new Thread(new Runnable() {
            public void run() {
                try (DatagramSocket s = new DatagramSocket()) {
                    while (running) {
                        String msg = "DS4P " + port + " " + seq.getAndIncrement() + " "
                                + Integer.toHexString(bits) + " 0.000 0.000 0.000 0.000 "
                                + "0.000 0.000 " + hatX + " " + hatY;
                        byte[] out = msg.getBytes();
                        s.send(new DatagramPacket(out, out.length,
                                InetAddress.getByName(ip), udpPort));
                        Thread.sleep(16);
                    }
                } catch (Exception ignored) { }
            }
        }).start();
    }

    @Override
    protected void onDestroy() {
        running = false;
        super.onDestroy();
    }
}
