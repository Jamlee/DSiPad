package com.jamlee.ds4ipad;

import android.app.Activity;
import android.content.Intent;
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
    /* 连招执行期间的覆盖层：方向用宏的，按键与手按的叠加 */
    private volatile int macroBits, macroHatX, macroHatY;
    private volatile boolean macroActive, macroBusy;
    private PadView pad;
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
    private int sentN;                       /* 只给上面那三行诊断日志用 */
    private long lastNameMs;
    private boolean sendFailLogged;

    /* 前台时手柄事件本来就在这个窗口里，顺手接一层，和后台的无障碍通道共用同一份状态 */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (PadBus.get().onKey(e)) return true;
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        if (PadBus.get().onMotion(e)) return true;
        return super.dispatchGenericMotionEvent(e);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        Ui.hidePointer(this);
        try { startService(new Intent(this, BridgeService.class)); } catch (Exception ignored) { }
        PadBus.get().start(this);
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

        pad = new PadView(this, this, port);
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

    /** 肩键连招：整张帧表打成一个包交给 iPad，由它按本机时钟重放。
        Java 线程的 sleep 精度撑不住 17ms 一帧，发过去只会抖。 */
    @Override
    public void onMacro(int slot, boolean flip) {
        String seq = MacroStore.seq(this, port, slot);
        java.util.List<MacroStore.Step> steps = MacroStore.parse(seq);
        if (steps.isEmpty()) return;
        DatagramSocket s = sock;
        InetAddress d = dst;
        if (s == null || d == null) return;
        StringBuilder sb = new StringBuilder(320);
        sb.append("MTRIG ").append(port - 1).append(' ');
        for (int i = 0; i < steps.size(); i++) {
            MacroStore.Step st = steps.get(i);
            if (i > 0) sb.append(';');
            /* 按住 R1 触发就是镜像：只翻左右（hat 的 X），上下和按键不动 */
            int hx = flip ? -st.hatX : st.hatX;
            sb.append(hx).append(',').append(st.hatY).append(',')
              .append(Integer.toHexString(st.bits)).append(',')
              .append(st.ms + st.gap);
        }
        try {
            byte[] out = sb.toString().getBytes("UTF-8");
            /* 连发两次防丢；iPad 侧 60ms 内只认第一份 */
            DatagramPacket dp1 = new DatagramPacket(out, out.length, d, udpPort);
            s.send(dp1);
            s.send(new DatagramPacket(out, out.length, d, udpPort));
        } catch (Exception ignored) { }
    }

    private static void sleepUntil(long t0, long accNs) throws InterruptedException {
        long left = t0 + accNs - System.nanoTime();
        if (left <= 0) return;
        Thread.sleep(left / 1000000L, (int) (left % 1000000L));
    }

    private void kick() {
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

        /* 连招期间：方向由宏接管，按键与手按的叠加；
           L1/R1/L2/R2（bit4–7）在这台手机上是纯组合键，任何时候都不带给游戏 */
        int outBits = (bits & ~0xF0) | (macroActive ? macroBits : 0);
        int outHx = macroActive ? macroHatX : hatX;
        int outHy = macroActive ? macroHatY : hatY;
        float outLx = macroActive ? 0f : lx;
        float outLy = macroActive ? 0f : ly;

        StringBuilder sb = new StringBuilder(96);
        sb.append(Integer.toHexString(outBits)).append(' ');
        append3(sb, outLx).append(' ');
        append3(sb, outLy).append(' ');
        sb.append("0.000 0.000 0.000 0.000 ");
        sb.append(outHx).append(' ').append(outHy);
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
            sendFailLogged = false;
            /* 头三帧留一份原文：「iPad 上不出现这张卡」时，先要能分出是没发出去、
               发错了格式，还是对面没收下 */
            if (sentN < 3) {
                sentN++;
                android.util.Log.i("DSiPad", "vpad frame " + out.length + "B: " + msg);
            }
        } catch (Exception e) {
            /* 发不出去最容易表现成「iPad 上就是不出现这张卡」，但界面上一点提示都没有。
               只在第一次失败时记一笔，否则 30 帧/秒会把 logcat 冲干净 */
            if (!sendFailLogged) {
                sendFailLogged = true;
                android.util.Log.w("DSiPad", "vpad send failed: " + e);
            }
        }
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
                    android.util.Log.i("DSiPad", "vpad sender -> " + ip + ":" + udpPort);
                    while (running) {
                        /* 没有变化就等 33ms（心跳节拍），有变化立刻被 onState 叫醒 */
                        synchronized (wake) {
                            if (!dirty) wake.wait(33);
                            dirty = false;
                        }
                        pump();
                    }
                } catch (Exception e) {
                    /* 地址解析失败、socket 建不起来都会走到这里：以前静默吞掉，
                       表现就是「打开屏幕手柄，iPad 上什么都没有」 */
                    android.util.Log.w("DSiPad", "vpad sender died: " + e);
                }
            }
        }).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        /* 从连招页回来，肩键标签要跟着换 */
        if (pad != null) pad.refreshMacros();
    }

    @Override
    protected void onDestroy() {
        running = false;
        open.remove(port);
        synchronized (wake) { wake.notifyAll(); }
        super.onDestroy();
    }
}

