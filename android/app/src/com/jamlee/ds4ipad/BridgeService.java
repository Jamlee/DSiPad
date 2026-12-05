package com.jamlee.ds4ipad;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * 熄屏守护：锁屏后保持 CPU 与 Wi-Fi 不休眠，让 App 自己照常 60Hz 发包。
 * 自身不读 /dev/input，只负责"别让系统把这一段时间掐掉"。
 */
public class BridgeService extends Service {

    private static final String CH = "dsipad";
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    @Override
    public void onCreate() {
        super.onCreate();
        L.init(new Cfg(this).lang());   /* 服务可能被系统单独拉起，语言得自己再初始化一次 */
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH,
                    L.s("DSiPad 转发", "DSiPad bridge"),
                    NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification n = new Notification.Builder(this, CH)
                .setContentTitle(L.s("DSiPad 正在转发手柄", "DSiPad is forwarding pads"))
                .setContentText(L.s("锁屏后仍保持网络与 CPU 唤醒",
                        "Keeps Wi-Fi and CPU awake while the screen is off"))
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true)
                .build();
        startForeground(1, n);

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DSiPad:bridge");
        wake.setReferenceCounted(false);
        wake.acquire();

        /* 实体手柄的发送线程挂在这个驻留服务里，App 退后台、锁屏都不停 */
        PadBus.get().start(this);

        WifiManager wm = (WifiManager) getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DSiPad:wifi");
            wifi.setReferenceCounted(false);
            wifi.acquire();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (wifi != null && wifi.isHeld()) wifi.release();
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
