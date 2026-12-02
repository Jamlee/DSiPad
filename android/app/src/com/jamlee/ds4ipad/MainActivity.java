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

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    private LinearLayout padsBox;
    private TextView dot, empty, startBtn, addBtn;
    private PullRefresh pull;

    /** 手柄名 → 最后一次被原生端报告的时间 */
    private final Map<String, Long> seen = new HashMap<>();
    /** 卡片状态文字，key = "phys:<名>" / "virt:<port>" */
    private final Map<String, TextView> stateViews = new HashMap<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private String lastSig = "";
    private boolean alive;
    private boolean pollOn;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = new Cfg(this);
        cfg.dedupeOwners();   /* 历史数据里同名手柄占多槽时先清干净 */
        cfg.setOff("虚拟手柄", false);   /* 屏幕手柄曾被误写进关闭名单，启动时清一次 */
        trimVirtual();                   /* 屏幕手柄全机只留一路 */
        startService(new Intent(this, BridgeService.class));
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

        TextView start = Ui.button(this, "启动", true);
        startBtn = start;
        start.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleRun(); }
        });
        LinearLayout.LayoutParams sp1 = new LinearLayout.LayoutParams(Ui.dp(this, 74), Ui.dp(this, 38));
        sp1.leftMargin = Ui.dp(this, 10);
        titleRow.addView(start, sp1);

        TextView gear = Ui.button(this, "⚙", false);
        gear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showSettings(); }
        });
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(Ui.dp(this, 46), Ui.dp(this, 38));
        sp2.leftMargin = Ui.dp(this, 8);
        titleRow.addView(gear, sp2);
        root.addView(titleRow);

        TextView sub = Ui.label(this,
                "接上手柄就用，拔掉自动消失；虚拟手柄由屏幕下发", 12, Ui.SUB, false);
        sub.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 16));
        root.addView(sub);

        root.addView(buildNetCard());
        root.addView(spacer(18));

        root.addView(Ui.label(this, "手柄源", 15, Ui.TEXT, true));

        padsBox = new LinearLayout(this);
        padsBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 10);
        root.addView(padsBox, blp);

        empty = Ui.label(this, "还没有手柄。接上手柄会自动出现，或点下面开启虚拟手柄。",
                13, Ui.SUB, false);
        empty.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 6));
        root.addView(empty);

        addBtn = Ui.button(this, "＋ 开启虚拟手柄", false);
        addBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleVirtual(); }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 42));
        alp.topMargin = Ui.dp(this, 12);
        root.addView(addBtn, alp);

        pull = new PullRefresh(this, sc);
        pull.setListener(new PullRefresh.Listener() {
            public void onRefresh() { queryStatus(); }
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
        render();
    }

    /** 启动 / 停止：停止时原生端立刻放开手柄，手柄回到系统 */
    private void toggleRun() {
        cfg.setRunning(!cfg.running());
        refreshRunBtn();
        pushConf(true);
    }

    private void refreshRunBtn() {
        if (startBtn == null) return;
        boolean run = cfg.running();
        startBtn.setText(run ? "停止" : "启动");
        startBtn.setTextColor(run ? Ui.TEXT : 0xFFFFFFFF);
        startBtn.setBackground(run
                ? Ui.roundStroke(Ui.CARD_HI, 0xFF2C3543, 12, this, 1)
                : Ui.round(Ui.ACCENT, 12, this));
    }

    @Override
    protected void onResume() {
        super.onResume();
        pollOn = true;
        ui.post(pollTask);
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
        c.addView(Ui.label(this, "iPad 地址", 14, Ui.TEXT, true));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Ui.dp(this, 10), 0, 0);

        ipField = field("192.168.31.123", InputType.TYPE_CLASS_TEXT);
        row.addView(ipField, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 2f));

        portField = field("9000", InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f);
        plp.leftMargin = Ui.dp(this, 10);
        row.addView(portField, plp);

        c.addView(row);

        /* 地址不用手填：扫一遍网段，谁会回 HERE 谁就是 iPad */
        TextView scan = Ui.button(this, "扫描局域网里的 iPad", false);
        scan.setTextSize(13);
        scan.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { scanIpads(); }
        });
        LinearLayout.LayoutParams scp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 38));
        scp.topMargin = Ui.dp(this, 8);
        c.addView(scan, scp);
        return c;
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
            Toast.makeText(this, "没拿到本机 IP，先连上 Wi-Fi", Toast.LENGTH_SHORT).show();
            return;
        }
        final String prefix = my.substring(0, my.lastIndexOf('.') + 1);
        Toast.makeText(this, "正在扫描 " + prefix + "0/24 …", Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, "没有回应：确认 iPad 连着同一个 Wi-Fi、dsipadd 在跑",
                    Toast.LENGTH_LONG).show();
            return;
        }
        final String[] items = new String[ips.size()];
        for (int i = 0; i < ips.size(); i++)
            items[i] = ips.get(i) + "   " + names.get(ips.get(i));
        new AlertDialog.Builder(this)
                .setTitle("找到这些设备")
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        String ip = ips.get(which);
                        ipField.setText(ip);
                        cfg.setIp(ip);
                        pushConf(true);
                    }
                })
                .setNegativeButton("取消", null)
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
        String name;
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
            String n = cfg.physName(p);
            if (n != null) {
                Long t = seen.get(n);
                boolean fresh = t != null && now - t < to;
                if (fresh) {
                    Entry e = new Entry();
                    e.name = n; e.port = p + 1; e.online = true;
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
        for (String n : cfg.offNames()) {
            if ("虚拟手柄".equals(n)) continue;   /* 屏幕手柄不是实体，不该出现在关闭名单里 */
            if (cfg.portOf(n) > 0) continue;
            Entry e = new Entry();
            e.name = n; e.port = 0; e.off = true;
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
            padsBox.removeAllViews();
            for (Entry e : list) padsBox.addView(buildCard(e));
        }

        for (Entry e : list) {
            TextView st = stateViews.get(key(e));
            if (st == null) continue;
            if (e.off) {
                st.setText("已关闭");
                st.setTextColor(Ui.SUB);
            } else if (e.virt) {
                boolean m = cfg.muted(e.port - 1);
                st.setText(m ? "不推送" : "屏幕");
                st.setTextColor(m ? Ui.WARN : Ui.ACCENT);
            } else if (e.online) {
                boolean m = cfg.muted(e.port - 1);
                st.setText(m ? "不推送" : "在线");
                st.setTextColor(m ? Ui.WARN : Ui.GOOD);
            } else {
                st.setText("离线");
                st.setTextColor(Ui.SUB);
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

        String title = e.virt ? "虚拟手柄 · P" + e.port : e.name;
        TextView t = Ui.label(this, title, 16, Ui.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(t, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView st = Ui.label(this, e.off ? "已关闭" : (e.virt ? "屏幕" : "在线"), 12,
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
            TextView chip = Ui.button(this, "P" + e.port, false);
            chip.setTextColor(Ui.ACCENT);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showPortDialog(e); }
            });
            foot.addView(chip, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 36)));

            TextView map = Ui.button(this, "⚙ 映射", false);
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
            TextView back = Ui.button(this, "恢复", true);
            back.setTextSize(13);
            back.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { restore(e.name); }
            });
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 72), Ui.dp(this, 36));
            olp.leftMargin = Ui.dp(this, 8);
            foot.addView(back, olp);
        } else if (e.virt) {
            /* 全机只有一路屏幕手柄，卡片这里只负责进去操作 */
            TextView open = Ui.button(this, "打开屏幕手柄", true);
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
            TextView off = Ui.button(this, "关闭", false);
            off.setTextSize(13);
            off.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { shutdown(e.name, e.port); }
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
                    shutdown(e.name, e.port);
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
            if (o.isEmpty()) who = "空闲";
            else if ("virt".equals(o)) who = "虚拟手柄";
            else who = o.substring(5);
            labels[i] = "P" + (i + 1) + "　" + who + (cfg.muted(i) ? "（已关闭推送）" : "");
        }
        labels[4] = "关闭推送 · 安卓识别但不发 iPad";
        new AlertDialog.Builder(this)
                .setTitle(e.virt ? "虚拟手柄指到哪一位" : "「" + e.name + "」指到哪一位")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which == 4) {
                            /* 保持端口归属不变，只把这一位静音：位置和映射都不动 */
                            if (e.port >= 1) cfg.setMuted(e.port - 1, true);
                            Toast.makeText(MainActivity.this,
                                    "P" + e.port + " 已关闭推送", Toast.LENGTH_SHORT).show();
                            pushConf(false);
                            return;
                        }
                        cfg.freePortOf(e.port);           /* 先让位，保证互斥 */
                        cfg.setMuted(which, false);       /* 指到这里就恢复推送 */
                        if (e.virt) {
                            for (int p : cfg.virtPorts()) cfg.freePortOf(p);   /* 屏幕手柄只留一路 */
                            cfg.setOwner(which, "virt");
                        }
                        else cfg.bind(e.name, which + 1);
                        pushConf(false);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /* ---------------- 动作 ---------------- */

    /** 关闭这个手柄：让位 + 记住「关掉」，原生端以后扫到也不会再抓它 */
    private void shutdown(String name, int port) {
        if ("虚拟手柄".equals(name)) { removeVirtual(port); return; }   /* 屏幕手柄没有"关闭名单"，直接收摊 */
        cfg.freePortOf(port);
        cfg.setOff(name, true);
        Toast.makeText(this, "已关闭「" + name + "」", Toast.LENGTH_SHORT).show();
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
    private void restore(String name) {
        cfg.setOff(name, false);
        int free = cfg.freePort();
        if (free > 0) cfg.bind(name, free);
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
            Toast.makeText(this, "P1–P4 都已占用", Toast.LENGTH_SHORT).show();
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
        addBtn.setText(on ? "关闭虚拟手柄" : "＋ 开启虚拟手柄");
        addBtn.setTextColor(on ? Ui.TEXT : 0xFFFFFFFF);
        addBtn.setBackground(on
                ? Ui.roundStroke(Ui.CARD_HI, 0xFF2C3543, 12, this, 1)
                : Ui.round(Ui.ACCENT, 12, this));
    }

    private void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Ui.BG);
        box.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));

        final EditText sip = field("192.168.31.123", InputType.TYPE_CLASS_TEXT);
        sip.setText(cfg.ip());
        final EditText sport = field("9000", InputType.TYPE_CLASS_NUMBER);
        sport.setText(String.valueOf(cfg.port()));
        final EditText toField = field("10", InputType.TYPE_CLASS_NUMBER);
        toField.setText(String.valueOf(cfg.timeout()));

        box.addView(Ui.label(this, "iPad 地址", 13, Ui.SUB, false));
        box.addView(sip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 42)));
        box.addView(Ui.label(this, "端口", 13, Ui.SUB, false));
        box.addView(sport, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 42)));
        box.addView(Ui.label(this, "失联多少秒后移除卡片", 13, Ui.SUB, false));
        box.addView(toField, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 42)));

        TextView logBtn = Ui.button(this, "查看运行日志", false);
        logBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showLog(); }
        });
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        llp.topMargin = Ui.dp(this, 16);
        box.addView(logBtn, llp);

        new AlertDialog.Builder(this)
                .setTitle("设置")
                .setView(box)
                .setPositiveButton("保存并启动", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        cfg.setIp(sip.getText().toString().trim());
                        try { cfg.setPort(Integer.parseInt(sport.getText().toString().trim())); }
                        catch (Exception ignored) { cfg.setPort(9000); }
                        try { cfg.setTimeout(Integer.parseInt(toField.getText().toString().trim())); }
                        catch (Exception ignored) { cfg.setTimeout(10); }
                        ipField.setText(cfg.ip());
                        portField.setText(String.valueOf(cfg.port()));
                        pushConf(true);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showLog() {
        final TextView tv = Ui.label(this, "读取中…", 12, Ui.SUB, false);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        tv.setTextIsSelectable(true);

        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Ui.BG);
        sc.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("运行日志")
                .setView(sc)
                .setPositiveButton("关闭", null)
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
                        if (got == null) tv.setText("读不到原生端日志（进程没在跑）");
                        else tv.setText(got.startsWith("LOG\n") ? got.substring(4) : got);
                    }
                });
            }
        }).start();
    }

    /* ---------------- 与原生端通信 ---------------- */

    private void pushConf(final boolean showToast) {
        cfg.setIp(ipField.getText().toString().trim());
        try { cfg.setPort(Integer.parseInt(portField.getText().toString().trim())); }
        catch (Exception ignored) { cfg.setPort(9000); }

        final String msg = "CONF " + cfg.nativeConf();
        final String toast = cfg.running() ? "已启动 · 配置已下发" : "已停止 · 手柄已交还系统";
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
                    public void run() { applyStatus(got); }
                });
            }
        }).start();
    }

    private void applyStatus(String txt) {
        alive = txt != null && txt.contains("run=1");
        dot.setTextColor(alive && cfg.running() ? Ui.GOOD
                : (alive ? Ui.WARN : 0xFF39414F));

        if (txt != null) {
            long now = System.currentTimeMillis();
            boolean needPush = false;
            for (String line : txt.split("\n")) {
                if (!line.startsWith("DEV ")) continue;
                String[] parts = line.split(" ", 4);
                if (parts.length < 4) continue;
                String dev = parts[3].trim();
                seen.put(dev, now);
                /* 新出现的手柄：按缓存恢复端口，缓存里没有就占第一个空位；
                   被用户关掉的绝不自动捡回来 */
                if (cfg.portOf(dev) == 0 && !cfg.isOff(dev)) {
                    int free = cfg.freePort();
                    if (free > 0) { cfg.bind(dev, free); needPush = true; }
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
                .setTitle("P" + (p + 1) + " 按键映射")
                .setView(sc)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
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
                .setNegativeButton("取消", null)
                .show();
    }
}
