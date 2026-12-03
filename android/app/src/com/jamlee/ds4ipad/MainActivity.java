package com.jamlee.ds4ipad;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 主界面。
 * 手柄源 = 实体手柄（连上自动出现，失联 N 秒后消失）+ 虚拟手柄（点按钮添加）。
 * 每张卡片可以把「自己」指到 P1–P4 中任一位，互斥；端口与映射按手柄名缓存。
 */
public class MainActivity extends Activity {

    private static final String[] SRC_NAMES = {
            "✕", "○", "△", "□", "L1", "R1", "L2", "R2",
            "L3", "R3", "START", "SELECT"
    };

    private Cfg cfg;
    private EditText ipField, portField;
    private LinearLayout padsBox, ipRow, scanBox, bindBox;
    private TextView bindName, bindSub, connBtn;
    private TextView dot, empty, addBtn, backBtn;
    private PullRefresh pull;
    private boolean refreshing;

    /** 手柄名 → 最后一次被原生端报告的时间 */
    private final Map<String, Long> seen = new HashMap<>();
    /** 记着「本地说已关闭、原生端却一直在线」多久了，超过宽限期就清掉这条脏记录 */
    private final Map<String, Long> offOnlineSince = new HashMap<>();
    /** 卡片状态文字，key = "phys:<名>" / "virt:<port>" */
    private final Map<String, TextView> stateViews = new HashMap<>();
    /** 卡片左下角那个「P1 / P空」小按钮：静音时它自己变成 P空，状态位只管在不在线 */
    private final Map<String, TextView> portViews = new HashMap<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private String lastSig = "";
    private boolean alive;
    private boolean pollOn;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = new Cfg(this);
        L.init(cfg.lang());
        cfg.dedupeOwners();   /* 历史数据里同一台设备占多槽时先清干净 */
        cfg.setOffId("虚拟手柄", "虚拟手柄", false);   /* 屏幕手柄曾被误写进关闭名单，启动时清一次 */
        /* 「关闭」会把这个 id 钉进关闭名单，原生端从此扫到也不抓——表现就是"插着却扫不到"。
           既然它已经有端口（说明早先被正常接管过），这份关闭记录就是残留，启动时清掉 */
        for (String id : cfg.offIds()) {
            if (cfg.portOf(id) > 0) cfg.setOffId(id, cfg.nameOf(id), false);
        }
        trimVirtual();                   /* 屏幕手柄全机只留一路 */
        startService(new Intent(this, BridgeService.class));
        ensureRelay(true);   /* 转发器内置在 APK 里，打开 App 就把自己拉起来 */
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);

        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, Ui.dp(this, 36));
        sc.addView(root);

        /* ---- 顶栏 ---- */
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = Ui.label(this, "DSiPad", 26, Ui.TEXT, true);
        titleRow.addView(name, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        dot = Ui.label(this, "●", 12, Ui.SUB, false);
        titleRow.addView(dot, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView gear = Ui.button(this, "⚙", false);
        gear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showSettings(); }
        });
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 32));
        sp2.leftMargin = Ui.dp(this, 8);
        titleRow.addView(gear, sp2);
        root.addView(titleRow);

        TextView sub = Ui.label(this,
                L.s("接上手柄就用，拔掉自动消失",
                    "Plug a pad in and it just works"),
                12, Ui.SUB, false);
        sub.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 16));
        root.addView(sub);

        root.addView(buildNetCard());
        root.addView(spacer(18));

        /* 「手柄源」这行右端挂一个小开关就够：虚拟手柄全机只有一路，不值得占一整个大按钮 */
        LinearLayout srcRow = new LinearLayout(this);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        srcRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView srcTitle = Ui.label(this, L.s("手柄源", "Controllers"), 15, Ui.TEXT, true);
        srcRow.addView(srcTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        addBtn = Ui.button(this, L.s("＋ 虚拟手柄", "+ On-screen"), false);
        addBtn.setTextSize(12);
        addBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleVirtual(); }
        });
        srcRow.addView(addBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 92), Ui.dp(this, 30)));
        root.addView(srcRow);

        padsBox = new LinearLayout(this);
        padsBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 10);
        root.addView(padsBox, blp);

        empty = Ui.label(this,
                L.s("还没有手柄。接上手柄会自动出现，或点右上角「虚拟手柄」。",
                    "No controllers yet. Plug one in, or tap “On-screen” above."),
                13, Ui.SUB, false);
        empty.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 6));
        root.addView(empty);

        pull = new PullRefresh(this, sc);
        pull.setListener(new PullRefresh.Listener() {
            public void onRefresh() { refreshPads(); }
        });
        setContentView(pull);

        sc.setFocusableInTouchMode(true);
        sc.requestFocus();
        getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);

        ipField.setText(cfg.ip());
        portField.setText(String.valueOf(cfg.port()));
        refreshRunBtn();
        refreshAddBtn();
        refreshBound();
        render();
    }

    /** 转发一直是开着的：接上手柄就转发，没有「启动/停止」这个概念 */
    private void refreshRunBtn() { }

    /* ===== 内置转发器 =====
       ds4net 跟着 APK 一起装（assets 里），但要读 /dev/input/event* 就得有 input 组。
       普通应用 uid 打不开那些节点（root:input 660），所以只有手机有 root 时
       App 才能自己把转发器拉起来；没 root 的手机仍然需要一次 adb 启动。
       这里只在能拿到 root 的机器上动手，拿不到就什么都不做——
       否则会抢走 9101，把外部启动的那个挤掉。 */

    private volatile long lastSpawn;
    private static final long SPAWN_GAP = 8000L;
    private Boolean hasRoot;

    /** 有 su 且能拿到 uid=0 才算有 root */
    private boolean haveRoot() {
        if (hasRoot != null) return hasRoot;
        boolean ok = false;
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String out = r.readLine();
            p.waitFor();
            ok = out != null && out.contains("uid=0");
        } catch (Throwable ignored) { }
        hasRoot = ok;
        return ok;
    }

    /** 原生端在不在：pidof 最省事，拿不到再退回 TCP 探测 */
    private boolean relayAlive() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"pidof", "ds4net"});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String out = r.readLine();
            p.waitFor();
            if (out != null && out.trim().length() > 0) return true;
        } catch (Throwable ignored) { }
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", 9101), 300);
            return true;
        } catch (Throwable e) {
            return false;
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    private void ensureRelay(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastSpawn < SPAWN_GAP) return;
        lastSpawn = now;
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (relayAlive()) return;
                    if (!haveRoot()) return;      /* 没 root：交给外部 adb 启动的那个 */
                    File bin = new File(getFilesDir(), "ds4net");
                    InputStream in = getAssets().open("ds4net");
                    byte[] buf = new byte[8192];
                    /* 每次覆盖写：APK 升级后二进制跟着换，别让旧版本赖着 */
                    FileOutputStream out = new FileOutputStream(bin);
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.close();
                    in.close();
                    File log = new File(getFilesDir(), "ds4net.log");
                    /* 以 root 起：只有 root 才读得到 /dev/input */
                    String cmd = "chmod 755 " + bin + "; " + bin + " >> " + log + " 2>&1 &";
                    Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
                } catch (Throwable t) {
                    android.util.Log.w("DSiPad", "spawn relay: " + t);
                }
            }
        }).start();
    }


    @Override
    protected void onResume() {
        super.onResume();
        pollOn = true;
        ui.post(pollTask);
        /* 回到前台就算「在用」：自动扫一次，原生端据此放行推送。
           否则守护进程刚重启时 App 明明开着，iPad 却一张卡都不长 */
        ui.postDelayed(new Runnable() {
            public void run() { if (!refreshing) refreshPads(); }
        }, 400);
        /* 把「地址绑没绑」再告诉原生端一次：守护进程重启后靠这份状态决定推不推 */
        ui.postDelayed(new Runnable() {
            public void run() { pushConf(false); }
        }, 700);
    }

    @Override
    protected void onPause() {
        pollOn = false;
        ui.removeCallbacks(pollTask);
        super.onPause();
    }

    private final Runnable pollTask = new Runnable() {
        public void run() {
            queryStatus();
            if (pollOn) ui.postDelayed(this, 1500);
        }
    };

    private View spacer(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Ui.dp(this, h)));
        return v;
    }

    private View buildNetCard() {
        LinearLayout c = Ui.card(this);
        c.addView(Ui.label(this, L.s("iPad 地址", "iPad address"), 14, Ui.TEXT, true));

        /* 扫描和手填是二选一：先引导扫描，地址栏默认收起来 */
        ipRow = new LinearLayout(this);
        ipRow.setOrientation(LinearLayout.HORIZONTAL);
        ipRow.setPadding(0, Ui.dp(this, 10), 0, 0);

        ipField = field("192.168.31.123", InputType.TYPE_CLASS_TEXT);
        ipRow.addView(ipField, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 2f));

        portField = field("9000", InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f);
        plp.leftMargin = Ui.dp(this, 10);
        ipRow.addView(portField, plp);
        ipRow.setVisibility(View.GONE);
        c.addView(ipRow);

        /* 手填完按它：先 WHOAMI 问一句，问到了才认这台机 */
        TextView conn = Ui.button(this, L.s("连接", "Connect"), false);
        conn.setTextSize(14);
        conn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { connectManual(); }
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        cp.topMargin = Ui.dp(this, 8);
        conn.setVisibility(View.GONE);
        connBtn = conn;
        c.addView(conn, cp);

        /* 手填模式下的退路：不想填了能回到扫描，别把用户关在输入框里 */
        backBtn = Ui.label(this, L.s("← 返回扫描", "← Back to scan"), 12, Ui.SUB, false);
        backBtn.setPadding(0, Ui.dp(this, 10), 0, 0);
        backBtn.setVisibility(View.GONE);
        backBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ipRow.setVisibility(View.GONE);
                connBtn.setVisibility(View.GONE);
                backBtn.setVisibility(View.GONE);
                scanBox.setVisibility(View.VISIBLE);
                ((android.view.inputmethod.InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE))
                        .hideSoftInputFromWindow(ipField.getWindowToken(), 0);
            }
        });
        c.addView(backBtn);

        /* ① 没绑定时只有这一块：扫描 + 手动填写入口 */
        scanBox = new LinearLayout(this);
        scanBox.setOrientation(LinearLayout.VERTICAL);
        TextView scan = Ui.button(this, L.s("扫描局域网里的 iPad", "Scan for iPad"), true);
        scan.setTextSize(14);
        scan.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { scanIpads(); }
        });
        LinearLayout.LayoutParams scp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 42));
        scp.topMargin = Ui.dp(this, 10);
        scanBox.addView(scan, scp);

        TextView manual = Ui.label(this, L.s("手动填写地址", "Enter address manually"), 12, Ui.SUB, false);
        manual.setGravity(Gravity.CENTER);
        manual.setPadding(0, Ui.dp(this, 10), 0, 0);
        manual.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean show = ipRow.getVisibility() != View.VISIBLE;
                ipRow.setVisibility(show ? View.VISIBLE : View.GONE);
                connBtn.setVisibility(show ? View.VISIBLE : View.GONE);
                backBtn.setVisibility(show ? View.VISIBLE : View.GONE);
                scanBox.setVisibility(show ? View.GONE : View.VISIBLE);
                if (show) ipField.requestFocus();
            }
        });
        scanBox.addView(manual);
        c.addView(scanBox);

        /* ② 已绑定：显示这台机的身份，右上角一个「重设」退回扫描界面 */
        bindBox = new LinearLayout(this);
        bindBox.setOrientation(LinearLayout.HORIZONTAL);
        bindBox.setGravity(Gravity.CENTER_VERTICAL);
        bindBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams bbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bbp.topMargin = Ui.dp(this, 10);
        c.addView(bindBox, bbp);

        LinearLayout nameCol = new LinearLayout(this);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        bindName = Ui.label(this, "", 15, Ui.TEXT, true);
        bindSub = Ui.label(this, "", 11, Ui.SUB, false);
        nameCol.addView(bindName);
        nameCol.addView(bindSub);
        bindBox.addView(nameCol, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView reset = Ui.button(this, L.s("重设", "Reset"), false);
        reset.setTextSize(13);
        reset.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { unbind(); }
        });
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(this, 62), Ui.dp(this, 34));
        bindBox.addView(reset, rp);
        return c;
    }

    /** 绑定后：卡片换成「身份 + 重设」，扫描界面收起 */
    private void refreshBound() {
        if (bindBox == null) return;
        String nm = cfg.ipadName();
        boolean bound = nm != null && nm.length() > 0;
        bindBox.setVisibility(bound ? View.VISIBLE : View.GONE);
        scanBox.setVisibility(bound ? View.GONE : View.VISIBLE);
        ipRow.setVisibility(View.GONE);
        connBtn.setVisibility(View.GONE);
        if (backBtn != null) backBtn.setVisibility(View.GONE);
        if (bound) {
            bindName.setText(nm);
            bindSub.setText(L.s("已连接", "Connected"));
        }
    }

    /** 重设：忘掉这台机，退回原始的扫描界面 */
    private void unbind() {
        cfg.setIpadName("");
        bindName.setText("");
        refreshBound();
        /* 地址解绑了，原生端立刻停止推送：界面上只剩扫描/手填，就不该再有手柄在往 iPad 走 */
        pushConf(false);
        dot.setTextColor(Ui.WARN);   /* 状态点当场变黄，不用等下一轮 PING */
    }

    /** 手填地址后先问一句 WHOAMI，回了才认 */
    private void connectManual() {
        final String ip = ipField.getText().toString().trim();
        int p;
        try { p = Integer.parseInt(portField.getText().toString().trim()); }
        catch (Exception e) { p = 9000; }
        if (ip.length() == 0) {
            Toast.makeText(this, L.s("先填地址", "Enter an address first"), Toast.LENGTH_SHORT).show();
            return;
        }
        cfg.setIp(ip);
        cfg.setPort(p);
        final int port = p;
        Toast.makeText(this, L.s("正在连接…", "Connecting…"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                final String nm = askName(ip, port);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (nm == null) {
                            Toast.makeText(MainActivity.this,
                                    L.s("这台 IP 没有回应，确认 iPad 与手机同网、dsipadd 在跑",
                                        "No reply. Check the iPad is on the same Wi-Fi and dsipadd is running"),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        cfg.setIpadName(nm);
                        refreshBound();
                        pushConf(true);
                    }
                });
            }
        }).start();
    }

    /** 发一个 WHOAMI 并等 HERE 回来，超时返回 null */
    private static String askName(String ip, int port) {
        try (DatagramSocket s = new DatagramSocket()) {
            s.setSoTimeout(1200);
            byte[] q = "WHOAMI".getBytes("UTF-8");
            s.send(new DatagramPacket(q, q.length, InetAddress.getByName(ip), port));
            byte[] b = new byte[256];
            DatagramPacket p = new DatagramPacket(b, b.length);
            s.receive(p);
            String r = new String(b, 0, p.getLength(), "UTF-8").trim();
            return r.startsWith("HERE") ? r.substring(5).trim() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 本机 Wi-Fi 上的 IPv4，用来推 /24 网段 */
    private static String localIpv4() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> en =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    java.net.InetAddress a = as.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        String h = a.getHostAddress();
                        if (h != null && !h.startsWith("127.")) return h;
                    }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** 按 WHOAMI / HERE 扫网段：254 个 7 字节小包，谁的 9000 上跑着 dsipadd 谁就回名字 */
    private void scanIpads() {
        final String my = localIpv4();
        if (my == null) {
            Toast.makeText(this, L.s("没拿到本机 IP，先连上 Wi-Fi", "No local IP. Connect to Wi-Fi first."), Toast.LENGTH_SHORT).show();
            return;
        }
        final String prefix = my.substring(0, my.lastIndexOf('.') + 1);
        Toast.makeText(this, L.s("正在扫描局域网…", "Scanning your network…"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                final List<String> ips = new ArrayList<>();
                final Map<String, String> names = new HashMap<>();
                try (DatagramSocket s = new DatagramSocket()) {
                    byte[] q = "WHOAMI".getBytes("UTF-8");
                    for (int i = 1; i <= 254; i++) {
                        try {
                            s.send(new DatagramPacket(q, q.length,
                                    InetAddress.getByName(prefix + i), 9000));
                        } catch (Exception ignored) { }
                    }
                    s.setSoTimeout(200);
                    byte[] b = new byte[256];
                    long end = System.currentTimeMillis() + 1200;
                    while (System.currentTimeMillis() < end) {
                        try {
                            DatagramPacket p = new DatagramPacket(b, b.length);
                            s.receive(p);
                            String r = new String(p.getData(), 0, p.getLength(), "UTF-8").trim();
                            if (!r.startsWith("HERE")) continue;
                            String ip = p.getAddress().getHostAddress();
                            if (!ips.contains(ip)) ips.add(ip);
                            names.put(ip, r.length() > 5 ? r.substring(5).trim() : "iPad");
                        } catch (java.net.SocketTimeoutException te) {
                            /* 还没到窗口结束就继续等 */
                        } catch (Exception ignored) { break; }
                    }
                } catch (Exception ignored) { }
                runOnUiThread(new Runnable() {
                    public void run() { showIpChoices(ips, names); }
                });
            }
        }).start();
    }

    private void showIpChoices(final List<String> ips, final Map<String, String> names) {
        if (ips.isEmpty()) {
            Toast.makeText(this, L.s("没有回应：确认 iPad 连着同一个 Wi-Fi、dsipadd 在跑",
                            "No reply: make sure the iPad is on the same Wi-Fi and dsipadd is running"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        final String[] items = new String[ips.size()];
        /* 只给人看设备名，IP 是给程序用的，别摆在界面上 */
        for (int i = 0; i < ips.size(); i++) {
            String nm = names.get(ips.get(i));
            items[i] = (nm == null || nm.length() == 0) ? "iPad" : nm;
        }
        new AlertDialog.Builder(this)
                .setTitle(L.s("找到这些设备", "Devices found"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        String ip = ips.get(which);
                        ipField.setText(ip);
                        cfg.setIp(ip);
                        cfg.setIpadName(items[which]);   /* 选完就认这一台，界面切到身份卡 */
                        refreshBound();
                        pushConf(true);
                    }
                })
                .setNegativeButton(L.s("取消", "Cancel"), null)
                .show();
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.SUB);
        e.setTextSize(15);
        e.setInputType(inputType);
        e.setBackground(Ui.round(Ui.CARD_HI, 10, this));
        e.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        e.setSingleLine(true);
        return e;
    }

    /* ---------------- 卡片 ---------------- */

    private static class Entry {
        String id;        /* 设备唯一 id：上线/离线、端口归属、关闭都认它 */
        String name;      /* 显示用 */
        int port;         /* 1..4；关闭的条目为 0 */
        boolean online;
        boolean virt;
        boolean off;      /* 用户显式关闭 */
    }

    private List<Entry> entries() {
        long now = System.currentTimeMillis();
        int to = cfg.timeout() * 1000;
        List<Entry> l = new ArrayList<>();
        for (int p = 0; p < 4; p++) {
            String id = cfg.physId(p);
            if (id != null) {
                Long t = seen.get(id);
                boolean fresh = t != null && now - t < to;
                if (fresh) {
                    Entry e = new Entry();
                    e.id = id;
                    e.name = cfg.physName(p);
                    e.port = p + 1;
                    e.online = true;
                    l.add(e);
                }
            }
            if (cfg.virt(p)) {
                Entry e = new Entry();
                e.name = "虚拟手柄"; e.port = p + 1; e.online = true; e.virt = true;
                l.add(e);
            }
        }
        /* 被关掉的手柄也留一条，否则关了以后没地方再打开 */
        for (String id : cfg.offIds()) {
            String n = cfg.nameOf(id);
            if ("虚拟手柄".equals(n)) continue;   /* 屏幕手柄不是实体，不该出现在关闭名单里 */
            if (cfg.portOf(id) > 0) continue;
            Entry e = new Entry();
            e.id = id; e.name = n; e.port = 0; e.off = true;
            l.add(e);
        }
        return l;
    }

    private void render() {
        List<Entry> list = entries();

        StringBuilder sig = new StringBuilder(cfg.signature());
        for (Entry e : list) sig.append(e.name).append('@').append(e.port).append(';');

        if (!sig.toString().equals(lastSig)) {
            lastSig = sig.toString();
            stateViews.clear();
            portViews.clear();
            padsBox.removeAllViews();
            for (Entry e : list) padsBox.addView(buildCard(e));
        }

        for (Entry e : list) {
            TextView st = stateViews.get(key(e));
            if (st == null) continue;
            if (e.off) {
                st.setText(L.s("已关闭", "Closed"));
                st.setTextColor(Ui.SUB);
            } else if (e.virt) {
                st.setText(L.s("屏幕", "On-screen"));
                st.setTextColor(Ui.ACCENT);
            } else if (e.online) {
                st.setText(L.s("在线", "Online"));
                st.setTextColor(Ui.GOOD);
            } else {
                st.setText(L.s("离线", "Offline"));
                st.setTextColor(Ui.SUB);
            }
            /* 这一位被置空（P空）时，标签直接写在左下角那个小按钮上，
               右边只回答「在不在线」，两件事别挤在同一个位置 */
            TextView pv = portViews.get(key(e));
            if (pv != null && !e.off) {
                boolean m = cfg.muted(e.port - 1);
                pv.setText(m ? L.s("P空", "P empty") : ("P" + e.port));
                pv.setTextColor(m ? Ui.WARN : Ui.ACCENT);
            }
        }
        empty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        refreshAddBtn();
    }

    private String key(Entry e) { return e.virt ? "virt:" + e.port : "phys:" + e.name; }

    private View buildCard(final Entry e) {
        LinearLayout c = Ui.card(this);
        c.setPadding(Ui.dp(this, 15), Ui.dp(this, 13), Ui.dp(this, 15), Ui.dp(this, 12));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        String title = e.virt ? L.s("虚拟手柄 · P", "On-screen pad · P") + e.port : e.name;
        TextView t = Ui.label(this, title, 16, Ui.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(t, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView st = Ui.label(this, e.off ? L.s("已关闭", "Closed") : (e.virt ? L.s("屏幕", "On-screen") : L.s("在线", "Online")), 12,
                e.off ? Ui.SUB : (e.virt ? Ui.ACCENT : Ui.GOOD), false);        stateViews.put(key(e), st);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = Ui.dp(this, 8);
        head.addView(st, slp);
        c.addView(head);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(0, Ui.dp(this, 10), 0, 0);

        if (!e.off) {
            boolean mutedHere = cfg.muted(e.port - 1);
            TextView chip = Ui.button(this, mutedHere ? L.s("P空", "P empty") : ("P" + e.port), false);
            chip.setTextColor(mutedHere ? Ui.WARN : Ui.ACCENT);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showPortDialog(e); }
            });
            portViews.put(key(e), chip);
            foot.addView(chip, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 36)));

            TextView map = Ui.button(this, L.s("⚙ 映射", "⚙ Map"), false);
            map.setTextSize(13);
            map.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showMapDialog(e.port - 1); }
            });
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 92), Ui.dp(this, 36));
            mlp.leftMargin = Ui.dp(this, 8);
            foot.addView(map, mlp);
        }

        if (e.off) {
            TextView back = Ui.button(this, L.s("恢复", "Restore"), true);
            back.setTextSize(13);
            back.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { restore(e.id, e.name); }
            });
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 72), Ui.dp(this, 36));
            olp.leftMargin = Ui.dp(this, 8);
            foot.addView(back, olp);
        } else if (e.virt) {
            /* 全机只有一路屏幕手柄，卡片这里只负责进去操作 */
            TextView open = Ui.button(this, L.s("打开屏幕手柄", "Open on-screen pad"), true);
            open.setTextSize(13);
            open.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Intent i = new Intent(MainActivity.this, VirtualPadActivity.class);
                    i.putExtra("port", e.port - 1);
                    startActivity(i);
                }
            });
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, Ui.dp(this, 36), 1f);
            olp.leftMargin = Ui.dp(this, 8);
            foot.addView(open, olp);
        } else {
            TextView off = Ui.button(this, L.s("关闭", "Close"), false);
            off.setTextSize(13);
            off.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { shutdown(e.id, e.name, e.port); }
            });
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 72), Ui.dp(this, 36));
            olp.leftMargin = Ui.dp(this, 8);
            foot.addView(off, olp);
        }
        c.addView(foot);

        if (!e.off && !e.virt) {   /* 屏幕手柄只有一个、且用下面的开关关，不需要长按 */
            c.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    shutdown(e.id, e.name, e.port);
                    return true;
                }
            });
        }

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = Ui.dp(this, 10);
        c.setLayoutParams(clp);
        return c;
    }

    /* ---------------- 端口分配（互斥） ---------------- */

    private void showPortDialog(final Entry e) {
        String[] labels = new String[5];
        for (int i = 0; i < 4; i++) {
            String o = cfg.owner(i);
            String who;
            /* 这一位已经被置空（P空）：在「指到哪一位」的列表里它就是空的，
               手柄名只挂在下面 P空 那一行，不能再在这里挂一份 */
            if (cfg.muted(i)) who = L.s("空闲", "Free");
            else if (o.isEmpty()) who = L.s("空闲", "Free");
            else if ("virt".equals(o)) who = L.s("虚拟手柄", "On-screen");
            else who = cfg.nameOf(o.substring(5));
            labels[i] = "P" + (i + 1) + "　" + who;
        }
        /* 和上面四条同一个样式：位号 + 名字。P空 也是「这一位给谁」，得写明是哪支手柄指空 */
        String self = e.virt ? L.s("虚拟手柄", "On-screen")
                             : (e.name == null || e.name.length() == 0 ? L.s("空闲", "Free") : e.name);
        labels[4] = L.s("P空", "P empty") + "　" + self;
        new AlertDialog.Builder(this)
                .setTitle(e.virt ? L.s("虚拟手柄指到哪一位", "Move on-screen pad to")
                                 : (L.zh() ? "「" + e.name + "」指到哪一位" : "Move " + e.name + " to"))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which == 4) {
                            /* 保持端口归属不变，只把这一位静音：位置和映射都不动 */
                            if (e.port >= 1) cfg.setMuted(e.port - 1, true);
                            Toast.makeText(MainActivity.this,
                                    "P" + e.port + L.s(" 已置空", " set empty"), Toast.LENGTH_SHORT).show();
                            pushConf(false);
                            return;
                        }
                        cfg.freePortOf(e.port);           /* 先让位，保证互斥 */
                        cfg.setMuted(which, false);       /* 指到这里就恢复推送 */
                        if (e.virt) {
                            for (int p : cfg.virtPorts()) cfg.freePortOf(p);   /* 屏幕手柄只留一路 */
                            cfg.setOwner(which, "virt");
                        }
                        else cfg.bind(e.id != null ? e.id : e.name, e.name, which + 1);
                        pushConf(false, true);   /* 用户亲手挪的位，这个端口必须下发 */
                    }
                })
                .setNegativeButton(L.s("取消", "Cancel"), null)
                .show();
    }

    /* ---------------- 动作 ---------------- */

    /** 关闭这个手柄：让位 + 记住「关掉」，原生端以后扫到也不会再抓它 */
    private void shutdown(String name, int port) { shutdown(null, name, port); }

    private void shutdown(String id, String name, int port) {
        if ("虚拟手柄".equals(name)) { removeVirtual(port); return; }   /* 屏幕手柄没有"关闭名单"，直接收摊 */
        cfg.freePortOf(port);
        cfg.setOffId(id != null ? id : name, name, true);
        Toast.makeText(this, L.zh() ? "已关闭「" + name + "」" : "Closed " + name, Toast.LENGTH_SHORT).show();
        pushConf(false);
    }

    /** 关掉这一路屏幕手柄：先结束它的界面，再把这个端口让出来 */
    private void removeVirtual(int port) {
        VirtualPadActivity act = VirtualPadActivity.open.get(port - 1);
        if (act != null) act.finish();
        cfg.freePortOf(port);
        cfg.setOff("虚拟手柄", false);      /* 历史上被误写进关闭名单的，顺手清掉 */
        pushConf(false);
    }

    /** 恢复：从关闭名单里拿掉，占一个空位 */
    private void restore(String name) { restore(null, name); }

    private void restore(String id, String name) {
        String key = id != null ? id : name;
        cfg.setOffId(key, name, false);
        int free = cfg.freePort();
        if (free > 0) cfg.bind(key, name, free);
        pushConf(false);
    }

    /** 屏幕手柄全机只有一路：按钮在「开启 / 关闭」之间切换 */
    private void toggleVirtual() {
        List<Integer> vp = cfg.virtPorts();
        if (!vp.isEmpty()) {
            for (int p : vp) removeVirtual(p);
            refreshAddBtn();
            return;
        }
        int free = cfg.freePort();
        if (free == 0) {
            Toast.makeText(this, L.s("P1–P4 都已占用", "Slots P1–P4 are all taken"), Toast.LENGTH_SHORT).show();
            return;
        }
        cfg.setOwner(free - 1, "virt");
        pushConf(false);
        refreshAddBtn();
    }

    /** 历史配置里残留多路虚拟手柄时，只留端口号最小的那一路 */
    private void trimVirtual() {
        List<Integer> vp = cfg.virtPorts();
        for (int i = 1; i < vp.size(); i++) cfg.freePortOf(vp.get(i));
    }

    private void refreshAddBtn() {
        if (addBtn == null) return;
        boolean on = !cfg.virtPorts().isEmpty();
        addBtn.setText(on ? L.s("关闭", "Turn off") : L.s("＋ 虚拟手柄", "+ On-screen"));
        addBtn.setTextColor(on ? Ui.TEXT : Ui.SUB);
        addBtn.setBackground(on
                ? Ui.roundStroke(Ui.CARD_HI, 0xFF3A4453, 12, this, 1)
                : Ui.roundStroke(Ui.CARD_HI, 0xFF262E3B, 12, this, 1));
    }

    private void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Ui.BG);
        box.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));

        /* 地址与端口只在地址卡那边管：扫描 / 手填都能到，设置里再放一套只会互相打架 */
        box.addView(Ui.label(this, L.s("语言", "Language"), 13, Ui.SUB, false));
        final String[] langKeys = {"auto", "zh", "en"};
        String cur = cfg.lang();
        int curIdx = cur.equals("zh") ? 1 : (cur.equals("en") ? 2 : 0);
        final Spinner langSpin = new Spinner(this);
        ArrayAdapter<String> la = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{L.s("跟随系统", "Follow system"), "中文", "English"});
        langSpin.setAdapter(la);
        langSpin.setSelection(curIdx);
        box.addView(langSpin, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 44)));

        TextView logBtn = Ui.button(this, L.s("查看运行日志", "Run log"), false);
        logBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showLog(); }
        });
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        llp.topMargin = Ui.dp(this, 16);
        box.addView(logBtn, llp);

        new AlertDialog.Builder(this)
                .setTitle(L.s("设置", "Settings"))
                .setView(box)
                .setPositiveButton(L.s("保存", "Save"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String nl = langKeys[langSpin.getSelectedItemPosition()];
                        boolean langChanged = !nl.equals(cfg.lang());
                        cfg.setLang(nl);
                        if (langChanged) {
                            /* 换语言就把界面整个重建一遍：onCreate 会重新 L.init 并出全部文案 */
                            L.init(nl);
                            recreate();
                        }
                    }
                })
                .setNegativeButton(L.s("取消", "Cancel"), null)
                .show();
    }

    private void showLog() {
        final TextView tv = Ui.label(this, L.s("读取中…", "Loading…"), 12, Ui.SUB, false);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        tv.setTextIsSelectable(true);

        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Ui.BG);
        sc.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle(L.s("运行日志", "Run log"))
                .setView(sc)
                .setPositiveButton(L.s("关闭", "Close"), null)
                .show();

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
                ui.post(new Runnable() {
                    public void run() {
                        if (got == null) tv.setText(L.s("读不到原生端日志（进程没在跑）",
                                "No log from the native side (ds4net not running)"));
                        else tv.setText(got.startsWith("LOG\n") ? got.substring(4) : got);
                    }
                });
            }
        }).start();
    }

    /* ---------------- 与原生端通信 ---------------- */

    private void pushConf(final boolean showToast) { pushConf(showToast, false); }

    /**
     * @param withPorts 只有用户亲手移动手柄时才为 true：这时把「该在哪一位」一起下发。
     *   其它场合不带端口（0 = 别动），避免 App 本地过期的端口把刚设好的位置改回去。
     */
    private void pushConf(final boolean showToast, final boolean withPorts) {
        cfg.setIp(ipField.getText().toString().trim());
        try { cfg.setPort(Integer.parseInt(portField.getText().toString().trim())); }
        catch (Exception ignored) { cfg.setPort(9000); }

        final String msg = "CONF " + cfg.nativeConf(withPorts);
        final String toast = L.s("已下发", "Pushed");
        new Thread(new Runnable() {
            public void run() {
                try (DatagramSocket s = new DatagramSocket()) {
                    s.setSoTimeout(900);
                    byte[] out = msg.getBytes();
                    s.send(new DatagramPacket(out, out.length,
                            InetAddress.getByName("127.0.0.1"), 9101));
                    if (showToast) {
                        ui.post(new Runnable() {
                            public void run() {
                                Toast.makeText(MainActivity.this, toast, Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                } catch (Exception ignored) { }
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                queryStatus();
            }
        }).start();
        render();
    }

    private void queryStatus() {
        queryStatus(false);
    }

    /** full=true：下拉刷新专用——先让原生端立刻重扫一遍，再按这份快照纠正在线状态 */
    private void refreshPads() {
        refreshing = true;
        /* 原生端没回应也别把「刷新中」挂死在那里 */
        ui.postDelayed(new Runnable() {
            public void run() {
                if (refreshing) {
                    refreshing = false;
                    if (pull != null) pull.done();
                }
            }
        }, 2800);
        new Thread(new Runnable() {
            public void run() {
                try (DatagramSocket s = new DatagramSocket()) {
                    s.setSoTimeout(600);
                    byte[] c = "SCAN".getBytes();
                    s.send(new DatagramPacket(c, c.length,
                            InetAddress.getByName("127.0.0.1"), 9101));
                    byte[] b = new byte[32];
                    s.receive(new DatagramPacket(b, b.length));
                } catch (Exception ignored) { }
                try { Thread.sleep(450); } catch (InterruptedException ignored) { }
                ui.post(new Runnable() {
                    public void run() { queryStatus(true); }
                });
            }
        }).start();
    }

    private void queryStatus(final boolean full) {
        new Thread(new Runnable() {
            public void run() {
                String txt = null;
                for (int attempt = 0; attempt < 2 && txt == null; attempt++) {
                    try (DatagramSocket s = new DatagramSocket()) {
                        s.setSoTimeout(700);
                        byte[] ping = "PING".getBytes();
                        s.send(new DatagramPacket(ping, ping.length,
                                InetAddress.getByName("127.0.0.1"), 9101));
                        byte[] buf = new byte[4096];
                        DatagramPacket r = new DatagramPacket(buf, buf.length);
                        s.receive(r);
                        txt = new String(buf, 0, r.getLength());
                    } catch (Exception ignored) { }
                }
                final String got = txt;
                ui.post(new Runnable() {
                    public void run() { applyStatus(got, full); }
                });
            }
        }).start();
    }

    private void applyStatus(String txt) { applyStatus(txt, false); }

    private void applyStatus(String txt, boolean authoritative) {
        refreshing = false;
        alive = txt != null && txt.contains("run=1");
        /* 原生端没回话：要么没起来（被系统清了、刚开机），要么崩了。补一次，8 秒节流 */
        if (!alive) ensureRelay(false);
        /* 转发永远开着（接上手柄就转发），这里只看原生端在不在 */
        /* 地址还没绑（界面停在扫描/手填）= 这台机当前没在用：黄灯；
           绑好了再看原生端在不在：绿 / 灰 */
        if (!cfg.isBound()) dot.setTextColor(Ui.WARN);
        else dot.setTextColor(alive ? Ui.GOOD : 0xFF39414F);

        if (txt != null) {
            long now = System.currentTimeMillis();
            boolean needPush = false;
            Set<String> live = new HashSet<>();
            /* 原生端给两行：DEV 是端口/包数/名字，IDS 是端口/设备 id。
               id 优先（蓝牙手柄就是 MAC）；老版本只有 DEV 时退回名字 */
            Map<Integer, String> idByPort = new HashMap<>();
            Map<Integer, String> nameByPort = new HashMap<>();
            for (String line : txt.split("\n")) {
                if (line.startsWith("IDS ")) {
                    String[] parts = line.split(" ", 4);
                    if (parts.length >= 3) {
                        try { idByPort.put(Integer.parseInt(parts[1]), parts[2].trim()); }
                        catch (Exception ignored) { }
                    }
                } else if (line.startsWith("DEV ")) {
                    String[] parts = line.split(" ", 4);
                    if (parts.length >= 4) {
                        try { nameByPort.put(Integer.parseInt(parts[1]), parts[3].trim()); }
                        catch (Exception ignored) { }
                    }
                }
            }
            for (Map.Entry<Integer, String> kv : nameByPort.entrySet()) {
                String name = kv.getValue();
                String id = idByPort.get(kv.getKey());
                if (id == null || id.isEmpty()) id = name;
                /* 老数据里这台设备是按名字存的，现在拿到真 id 就并过来，只留一条 */
                cfg.migrateLegacy(id, name);
                cfg.setName(id, name);
                live.add(id);
                seen.put(id, now);
                /* 端口以原生端为准确认：原生端会因为"唯一手柄占 P1"、端口互斥等原因
                   重新安排位置，界面不跟着改就会出现"本地 P3、实际 P1"，
                   下一次下发配置又把它推回 P3，来回打架 */
                if (!cfg.isOffId(id, name)) {
                    offOnlineSince.remove(id);
                    int cur = cfg.portOf(id);
                    if (cur != kv.getKey()) {
                        cfg.bind(id, name, kv.getKey());   /* 互斥：让位给原生端报的位置 */
                        needPush = true;
                    }
                } else {
                    /* 本地记着「已关闭」，原生端却说它在线且在发数据 —— 这条关闭记录是脏的
                       （端口或身份变过留下的），不清掉就会一直来回：关掉→恢复→再关掉。
                       给 6 秒宽限：用户刚点关闭时 STATUS 还是上一帧，别把刚关的又打开 */
                    Long since = offOnlineSince.get(id);
                    if (since == null) offOnlineSince.put(id, now);
                    else if (now - since > 6000) {
                        cfg.setOffId(id, name, false);
                        offOnlineSince.remove(id);
                        needPush = true;
                    }
                }
            }
            /* 下拉刷新拿到的是一份完整快照：快照里没有的手柄就是真没了，
               立刻从列表里消失，不用干等失联超时那 10 秒 */
            if (authoritative) {
                for (String id : new ArrayList<>(seen.keySet())) {
                    if (!live.contains(id)) seen.remove(id);
                }
            }
            if (needPush) pushConf(false);
        }
        render();
        if (pull != null) pull.done();
    }

    /* ---------------- 映射 ---------------- */

    private void showMapDialog(final int p) {
        String[] parts = cfg.map(p).split(",");
        int[] cur = new int[12];
        for (int i = 0; i < 12; i++) {
            try { cur[i] = Integer.parseInt(parts[i].trim()); } catch (Exception e) { cur[i] = i; }
        }

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Ui.BG);
        box.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));

        final Spinner[] spins = new Spinner[12];
        for (int i = 0; i < 12; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
            row.addView(Ui.label(this, SRC_NAMES[i], 14, Ui.TEXT, false),
                    new LinearLayout.LayoutParams(Ui.dp(this, 78),
                            LinearLayout.LayoutParams.WRAP_CONTENT));
            Spinner sp = new Spinner(this);
            ArrayAdapter<String> ad = new ArrayAdapter<>(this,
                    android.R.layout.simple_spinner_dropdown_item, SRC_NAMES);
            sp.setAdapter(ad);
            sp.setSelection(Math.max(0, Math.min(11, cur[i])));
            spins[i] = sp;
            row.addView(sp, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            box.addView(row);
        }

        ScrollView sc = new ScrollView(this);
        sc.addView(box);

        new AlertDialog.Builder(this)
                .setTitle("P" + (p + 1) + L.s(" 按键映射", " button mapping"))
                .setView(sc)
                .setPositiveButton(L.s("保存", "Save"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < 12; i++) {
                            if (i > 0) sb.append(',');
                            sb.append(spins[i].getSelectedItemPosition());
                        }
                        cfg.setMap(p, sb.toString());
                        pushConf(false);
                    }
                })
                .setNegativeButton(L.s("取消", "Cancel"), null)
                .show();
    }
}
