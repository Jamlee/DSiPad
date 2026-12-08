package com.jamlee.adbkeep;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * The resident half: keeps the adb-over-TCP session from being torn down, watches the port, and
 * writes what it sees where the PC can read it.
 *
 * <p>What it cannot do, measured on PBDM00 / ColorOS V7.1 rather than assumed: restart adbd.
 * {@code ctl.*} is root-only ({@code setprop ctl.restart} is refused), {@code pm grant
 * WRITE_SECURE_SETTINGS} is refused to uid 2000 on this ROM, and so is {@code settings put global
 * adb_enabled} — so no process on this phone can flip the switch that stops and starts adbd. The
 * port is therefore set once from the PC ({@code adb tcpip 5555}); the job here starts after that:
 * keep the phone awake enough that the session survives, and say loudly when it dies.
 */
public class KeepService extends Service {

    static final int PORT = AdbState.PORT;
    static final String PROP = AdbState.PROP;

    /** 20 s: often enough to catch a drop, rare enough not to spend the battery on it. */
    private static final long TICK_MS = 20_000;

    private static final String CHANNEL = "keep";
    private static final int NOTIFY_ID = 1;

    static volatile String lastStatus = "还没检查过";

    private HandlerThread thread;
    private Handler handler;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    @Override
    public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("adbkeep");
        thread.start();
        handler = new Handler(thread.getLooper());

        // Both held for as long as the service lives. This is a bench phone on a cable, and doze
        // dropping the Wi-Fi link is exactly the failure the tool exists to prevent; a tick's worth
        // of wake lock would not have kept anything alive.
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "adbkeep:resident");
        wake.setReferenceCounted(false);
        wake.acquire();
        WifiManager wm = (WifiManager) getApplicationContext()
                .getSystemService(WIFI_SERVICE);
        wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "adbkeep:wifi");
        wifi.setReferenceCounted(false);
        wifi.acquire();

        NotificationChannel ch = new NotificationChannel(
                CHANNEL, "adb 保活", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .createNotificationChannel(ch);

        startForeground(NOTIFY_ID, notification("正在检查 adbd"));
        Logs.write(this, "服务启动 pid=" + android.os.Process.myPid()
                + " uid=" + android.os.Process.myUid()
                + " wakeLock/WifiLock 已持有");
        handler.post(this::tick);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Killed by the system (ColorOS is fond of it): come back and keep watching.
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        thread.quitSafely();
        if (wifi != null && wifi.isHeld()) {
            wifi.release();
        }
        if (wake != null && wake.isHeld()) {
            wake.release();
        }
        Logs.write(this, "服务销毁");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void tick() {
        try {
            String prop = AdbProbe.getprop(PROP);
            boolean open = AdbProbe.portOpen(PORT, 1500);
            AdbState.Mode mode = AdbState.read(prop, open, PORT);
            AdbState.Action action = AdbState.next(mode, hasWriteSecureSettings());

            String status = describe(mode, prop, open);
            if (!status.equals(lastStatus)) {
                // Only transitions go into the file: an unchanged line every 20 s would bury the
                // one line that matters, and the notification already shows the steady state.
                Logs.write(this, "状态 " + mode + " prop=\"" + prop + "\" port="
                        + (open ? "open" : "closed") + " | " + status);
            }
            lastStatus = status;

            if (action == AdbState.Action.RESTART) {
                restartAdbd();
            } else if (action == AdbState.Action.NEED_GRANT) {
                Logs.write(this, "缺 WRITE_SECURE_SETTINGS，而这台 ROM 拒授（pm grant 被拦）；"
                        + "5555 只能由 PC 侧 adb tcpip 设置");
            }

            updateNotification(status);
        } finally {
            handler.postDelayed(this::tick, TICK_MS);
        }
    }

    /**
     * adbd restarts when {@code adb_enabled} goes 0 then 1 — the same thing the USB debugging
     * switch does — and reads {@code service.adb.tcp.port} on the way up. Unreachable on this ROM,
     * kept for a build that does allow the grant; the log says so either way.
     */
    private void restartAdbd() {
        Logs.write(this, "重启 adbd：adb_enabled 0 -> 1（property=" + AdbProbe.getprop(PROP) + "）");
        setAdbEnabled(0);
        sleep(1500);
        setAdbEnabled(1);

        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (AdbProbe.portOpen(PORT, 800)) {
                Logs.write(this, "重启后 adbd 已在 " + PORT + " 上应答");
                return;
            }
            sleep(1000);
        }
        Logs.write(this, "重启后 15 秒内 " + PORT + " 仍不通；当前 property=\""
                + AdbProbe.getprop(PROP) + "\"");
    }

    private void setAdbEnabled(int value) {
        try {
            Settings.Global.putInt(getContentResolver(), Settings.Global.ADB_ENABLED, value);
        } catch (SecurityException e) {
            // No grant: say so once per attempt instead of throwing out of the tick loop.
            Logs.write(this, "adb_enabled 写不进去：" + e.getMessage());
        }
    }

    private boolean hasWriteSecureSettings() {
        return checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private static String describe(AdbState.Mode mode, String prop, boolean open) {
        switch (mode) {
            case LISTENING:
                return "adbd 在 " + PORT + " 上应答";
            case PROP_READY:
                return "property 已是 " + PORT + "，但没人应答：adbd 没在听，需要 PC 侧重启一次";
            default:
                return "property=\"" + prop + "\"，没人应答：设它要 PC 侧一次 adb tcpip";
        }
    }

    private Notification notification(String text) {
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("adb 保活")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void updateNotification(String text) {
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .notify(NOTIFY_ID, notification(text));
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}