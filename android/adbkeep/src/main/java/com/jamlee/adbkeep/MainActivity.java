package com.jamlee.adbkeep;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * A face for the resident service: what adbd looks like right now, whether the one grant this app
 * needs has been given, and the tail of the log. Built in code — one screen does not earn a layout
 * file, and this module is a bench tool rather than the product.
 */
public class MainActivity extends Activity {

    private TextView status;
    private TextView detail;
    private TextView logView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(build());
        startForegroundService(new Intent(this, KeepService.class));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private View build() {
        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        status = new TextView(this);
        status.setTextSize(18);
        status.setText("检查中…");
        root.addView(status);

        detail = new TextView(this);
        detail.setTextSize(13);
        detail.setPadding(0, dp(12), 0, dp(12));
        root.addView(detail);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.START);
        row.addView(button("立刻检查", v -> refresh()));
        row.addView(button("电池白名单", v -> askBatteryWhitelist()));
        row.addView(button("日志", v -> logView.setVisibility(
                logView.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE)));
        root.addView(row);

        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setVisibility(View.GONE);
        logView.setPadding(0, dp(12), 0, 0);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(logView);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private Button button(String label, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(label);
        // Plain text buttons, no borders, no fills — same rule the product's UI follows.
        b.setBackground(null);
        b.setOnClickListener(onClick);
        return b;
    }

    private void refresh() {
        new Thread(() -> {
            String prop = AdbProbe.getprop(AdbState.PROP);
            boolean open = AdbProbe.portOpen(AdbState.PORT, 1500);
            AdbState.Mode mode = AdbState.read(prop, open, AdbState.PORT);
            boolean granted = checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                    == PackageManager.PERMISSION_GRANTED;
            AdbState.Action action = AdbState.next(mode, granted);

            String head;
            switch (mode) {
                case LISTENING:
                    head = "adbd 在 " + AdbState.PORT + " 上应答";
                    break;
                case PROP_READY:
                    head = "property 已就位，adbd 没在听；服务会自动重启它";
                    break;
                default:
                    head = "property 空着；这一台只能由 PC 侧设一次";
                    break;
            }
            String body = "property  service.adb.tcp.port = \"" + prop + "\"\n"
                    + "5555 应答  " + (open ? "是" : "否") + "\n"
                    + "下一步    " + action + "\n"
                    + "WRITE_SECURE_SETTINGS  " + (granted
                            ? "已授予" : "未授予（这台 ROM 拒授 pm grant，见 log）") + "\n"
                    + "uid  " + android.os.Process.myUid()
                    + "    开机自启  " + (isIgnoringBatteryOptimizations() ? "已豁免" : "未豁免")
                    + "\n服务状态  " + KeepService.lastStatus;

            runOnUiThread(() -> {
                status.setText(head);
                detail.setText(body);
                logView.setText(Logs.tail(this, 60));
            });
        }).start();
    }

    private void askBatteryWhitelist() {
        String pkg = getPackageName();
        Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + pkg));
        try {
            startActivity(i);
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private boolean isIgnoringBatteryOptimizations() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}