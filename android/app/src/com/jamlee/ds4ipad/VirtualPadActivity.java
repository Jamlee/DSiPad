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

    /* 主界面靠这张表判断"哪几路屏幕手柄正开着"，据此把按钮显示成打开或关闭 */
    public static final java.util.Map<Integer, VirtualPadActivity> open =
            new java.util.HashMap<>();

    private int port;
    private String ip;
    private int udpPort;
    private volatile int bits, hatX, hatY;
    private volatile float lx, ly;
    private volatile boolean running = true;
    private final java.util.concurrent.atomic.AtomicLong seq =
            new java.util.concurrent.atomic.AtomicLong();

    /* 发送线程独占 socket；UI 线程只置 dirty 并叫醒它 */
    private volatile DatagramSocket sock;
    private volatile InetAddress dst;
    private final Object wake = new Object();
    private boolean dirty = true;
    private String lastState;
    private long lastSendMs;
    private long lastNameMs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(0xFF171121);
        getWindow().setNavigationBarColor(0xFF171121);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        port = getIntent().getIntExtra("port", 0);
        open.put(port, this);
        Cfg c = new Cfg(this);
        ip = c.ip();
        udpPort = c.port();

        FrameLayout root = new FrameLayout(this);
        /* 深紫渐变底：纯黑太死，压一层竖向渐变让键帽浮起来 */
        android.graphics.drawable.GradientDrawable bgG =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0xFF2C2144, 0xFF1C142B, 0xFF100B1A});
        root.setBackground(bgG);

        PadView pad = new PadView(this, this);
        root.addView(pad, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        /* 顶部并排：操控切换 + 退出 */
        android.widget.LinearLayout bar = new android.widget.LinearLayout(this);
        bar.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        bar.setGravity(android.view.Gravity.CENTER);

        L.init(c.lang());
        final TextView modeBtn = glassBtn(L.s("摇杆", "Stick"));
        modeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int m = pad.getMode() == PadView.MODE_STICK ? PadView.MODE_DPAD : PadView.MODE_STICK;
                pad.setMode(m);
                modeBtn.setText(m == PadView.MODE_STICK ? L.s("摇杆", "Stick") : L.s("十字", "D-pad"));
            }
        });

        TextView exit = glassBtn(L.s("退出", "Exit"));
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

    /** 顶部那两颗小按钮：深色玻璃胶囊，别在游戏画面上晃眼 */
    private TextView glassBtn(String label) {
        TextView v = new TextView(this);
        v.setText(label);
        v.setTextSize(14);
        v.setTextColor(0xFFF3EAFE);
        v.setGravity(android.view.Gravity.CENTER);
        v.setTypeface(null, android.graphics.Typeface.BOLD);
        android.graphics.drawable.GradientDrawable g =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0x40FFFFFF, 0x14FFFFFF});
        g.setCornerRadius(Ui.dp(this, 22));
        g.setStroke(Math.max(1, Ui.dp(this, 1)), 0x59FFFFFF);
        v.setBackground(g);
        return v;
    }

    @Override
    public void onState(int b, int hx, int hy, float ax, float ay) {
        bits = b; hatX = hx; hatY = hy; lx = ax; ly = ay;
        /* UI 线程只标记 + 叫醒发送线程：格式化与 socket 都搬出主线程，
           否则一次 send 的 ARP 解析就能卡掉半帧 */
        synchronized (wake) { dirty = true; wake.notifyAll(); }
    }

    /** 构造并发送当前状态；状态没变就按心跳节流。只由发送线程调用。 */
    private void pump() {
        DatagramSocket s = sock;
        InetAddress d = dst;
        if (s == null || d == null || !running) return;

        /* 名字也要告诉 iPad，否则那边卡片只有 "P1" 没有标题。
           每 5 秒补一次：丢一个不影响，iPad 重启后也能自愈 */
        long now0 = System.currentTimeMillis();
        if (now0 - lastNameMs > 5000) {
            try {
                byte[] nm = ("NAME " + port + " V 屏幕手柄").getBytes("UTF-8");
                s.send(new DatagramPacket(nm, nm.length, d, udpPort));
            } catch (Exception ignored) { }
            lastNameMs = now0;
        }

        StringBuilder sb = new StringBuilder(96);
        sb.append(Integer.toHexString(bits)).append(' ');
        append3(sb, lx).append(' ');
        append3(sb, ly).append(' ');
        sb.append("0.000 0.000 0.000 0.000 ");
        sb.append(hatX).append(' ').append(hatY);
        String state = sb.toString();

        long now = System.currentTimeMillis();
        if (state.equals(lastState) && now - lastSendMs < 33) return;

        sb.setLength(0);
        sb.append("DS4P ").append(port).append(' ').append(seq.getAndIncrement())
          .append(' ').append(state).append(' ').append('V');
        String msg = sb.toString();
        try {
            byte[] out = msg.getBytes();
            s.send(new DatagramPacket(out, out.length, d, udpPort));
        } catch (Exception ignored) { }
        lastState = state;
        lastSendMs = now;
    }

    /** 三位小数定点输出，替代 String.format("%.3f")（后者要重新解析格式串，单次 10~20µs） */
    private static StringBuilder append3(StringBuilder sb, float v) {
        int q = (int) (v * 1000f + (v >= 0 ? 0.5f : -0.5f));
        if (q < 0) { sb.append('-'); q = -q; }
        sb.append(q / 1000).append('.');
        int r = q % 1000;
        if (r < 100) sb.append('0');
        if (r < 10) sb.append('0');
        return sb.append(r);
    }

    private void startSender() {
        new Thread(new Runnable() {
            public void run() {
                try (DatagramSocket s = new DatagramSocket()) {
                    dst = InetAddress.getByName(ip);
                    sock = s;
                    while (running) {
                        /* 没有变化就等 33ms（心跳节拍），有变化立刻被 onState 叫醒 */
                        synchronized (wake) {
                            if (!dirty) wake.wait(33);
                            dirty = false;
                        }
                        pump();
                    }
                } catch (Exception ignored) { }
            }
        }).start();
    }

    @Override
    protected void onDestroy() {
        running = false;
        open.remove(port);
        synchronized (wake) { wake.notifyAll(); }
        super.onDestroy();
    }
}
