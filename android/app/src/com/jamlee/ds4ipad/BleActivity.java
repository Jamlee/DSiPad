package com.jamlee.ds4ipad;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.jamlee.ds4ipad.core.JoyCon2;

import java.util.ArrayList;
import java.util.LinkedHashMap;

/**
 * Scan for Joy-Con 2 / Switch 2 Pro and hand one to {@link JoyCon2Ble}.
 *
 * <p>These pads never show up in Android's own Bluetooth pairing dialog, so the app does its own
 * scan and keeps the connection: this page is the only place they can be picked up.
 */
public class BleActivity extends Activity {

    private static final int ASK_LOCATION = 41;

    private LinearLayout list;
    private TextView statusLine;
    private TextView emptyHint;
    private TextView stopBtn;
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private boolean scanning;

    private final LinkedHashMap<String, Item> found = new LinkedHashMap<String, Item>();
    private JoyCon2Ble live;

    private static final class Item {
        BluetoothDevice dev;
        int pid;
        String name;
    }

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
        Probe.track(this, "BleActivity");
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();
        scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
        if (adapter == null || !adapter.isEnabled()) {
            say(L.s("蓝牙没开", "Bluetooth is off"), true);
            return;
        }
        if (!mayScan()) {
            if (Build.VERSION.SDK_INT >= 23) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, ASK_LOCATION);
            }
            say(L.s("要给定位权限才能扫描", "Scanning needs the location permission"), true);
            return;
        }
        start();
    }

    @Override
    protected void onDestroy() {
        stop();
        if (live != null) live.close();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        if (req != ASK_LOCATION) return;
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) start();
        else say(L.s("没有定位权限，扫不到手柄", "No location permission, cannot scan"), true);
    }

    private boolean mayScan() {
        if (Build.VERSION.SDK_INT >= 31) return true;
        return checkPermission(Manifest.permission.ACCESS_FINE_LOCATION, android.os.Process.myPid(),
                android.os.Process.myUid()) == PackageManager.PERMISSION_GRANTED;
    }

    private void say(String s) {
        say(s, false);
    }

    /* Errors take the bad ink so a missing permission reads as a block, not a status update */
    private void say(String s, boolean error) {
        if (statusLine != null) {
            statusLine.setText(s);
            statusLine.setTextColor(error ? Ui.BAD_INK : Ui.ACCENT_INK);
        }
        android.util.Log.i("DSiPad", "ble page " + s);
    }

    private LinearLayout header(String text) {
        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 12), Ui.dp(this, 11), Ui.dp(this, 12), Ui.dp(this, 11));
        TextView head = Ui.label(this, text, 11.5f, Ui.SUB, false);
        card.addView(head);
        return card;
    }

    private View build() {
        LinearLayout page = Page.screen(this, L.s("蓝牙手柄", "Bluetooth pads"));
        LinearLayout body = Page.body(this, page);

        LinearLayout card = header(L.s("二代手柄（Joy-Con 2 / Switch 2 Pro）", "Second-generation pads"));
        TextView hint = Ui.label(this,
                L.s("这些手柄不会出现在系统蓝牙列表里，只能在这里连。按住手柄上的同步键两秒，再点下面的搜索。",
                        "These pads never show up in the system Bluetooth list. Hold the sync button for two seconds, then search."),
                12, Ui.DIM, false);
        hint.setLineSpacing(Ui.dp(this, 3), 1f);
        hint.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 10));
        card.addView(hint);

        statusLine = Ui.label(this, L.s("没有开始扫描", "Not scanning"), 12.5f, Ui.ACCENT_INK, false);
        card.addView(statusLine);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView scanBtn = Ui.textBtn(this, L.s("搜索", "Search"), Ui.ACCENT_INK);
        scanBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { start(); }
        });
        bar.addView(scanBtn);
        stopBtn = Ui.textBtn(this, L.s("停止", "Stop"), Ui.SUB);
        /* Stop only exists while a scan is live; an idle dead button is just clutter */
        stopBtn.setVisibility(View.GONE);
        stopBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!scanning) return;
                stop();
                say(L.s("已停止", "Stopped"));
            }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sp.leftMargin = Ui.dp(this, 14);
        bar.addView(stopBtn, sp);
        card.addView(bar);
        body.addView(card);

        LinearLayout listCard = header(L.s("找到的手柄", "Found"));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        listCard.addView(list);
        /* A heading alone reads as an empty broken card; say that results will land here */
        emptyHint = Ui.label(this, L.s("还没有找到手柄，结果会列在这里",
                "Nothing found yet - matches appear here"), 12, Ui.DIM, false);
        emptyHint.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 8));
        listCard.addView(emptyHint);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 10);
        body.addView(listCard, lp);
        return page;
    }

    private void start() {
        if (adapter == null || !adapter.isEnabled()) {
            say(L.s("蓝牙没开", "Bluetooth is off"), true);
            return;
        }
        if (scanner == null) { say(L.s("拿不到扫描器", "No scanner"), true); return; }
        found.clear();
        list.removeAllViews();
        if (emptyHint != null) emptyHint.setVisibility(View.VISIBLE);
        try {
            scanner.startScan(scanCb);
            scanning = true;
            if (stopBtn != null) stopBtn.setVisibility(View.VISIBLE);
            say(L.s("正在扫描…", "Scanning…"));
        } catch (Throwable t) {
            say(L.s("扫描起不来：", "Scan failed: ") + t, true);
        }
    }

    private void stop() {
        if (!scanning || scanner == null) return;
        scanning = false;
        if (stopBtn != null) stopBtn.setVisibility(View.GONE);
        try { scanner.stopScan(scanCb); } catch (Throwable ignored) { }
    }

    private final ScanCallback scanCb = new ScanCallback() {
        @Override
        public void onScanFailed(int code) {
            scanning = false;
            if (stopBtn != null) stopBtn.setVisibility(View.GONE);
            say(L.s("扫描失败：", "Scan failed: ") + code, true);
        }

        @Override
        public void onScanResult(int type, ScanResult r) {
            android.bluetooth.le.ScanRecord rec = r.getScanRecord();
            if (rec == null) return;
            android.util.SparseArray<byte[]> data = rec.getManufacturerSpecificData();
            if (data == null || data.size() == 0) return;
            for (int i = 0; i < data.size(); i++) {
                int pid = JoyCon2.pidOf(data.keyAt(i), data.valueAt(i));
                if (pid == 0) continue;
                String name = JoyCon2.name(pid);
                if (name == null) continue;
                add(r.getDevice(), pid, name);
                return;
            }
        }
    };

    private void add(BluetoothDevice dev, int pid, String name) {
        String addr = dev.getAddress();
        if (found.containsKey(addr)) return;
        Item it = new Item();
        it.dev = dev;
        it.pid = pid;
        it.name = name;
        found.put(addr, it);
        if (emptyHint != null) emptyHint.setVisibility(View.GONE);
        say(L.s("找到 ", "Found ") + name);

        final Item f = it;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.label(this, name + "  " + addr, 13, Ui.TEXT, false);
        row.addView(t, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView go = Ui.textBtn(this, L.s("连接", "Connect"), Ui.ACCENT_INK);
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { connect(f); }
        });
        row.addView(go);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        list.addView(row, lp);
    }

    private void connect(Item it) {
        stop();
        if (live != null) live.close();
        live = new JoyCon2Ble(this, it.dev, it.pid, new JoyCon2Ble.Status() {
            public void line(String text) { say(text); }
        });
        live.connect();
    }
}