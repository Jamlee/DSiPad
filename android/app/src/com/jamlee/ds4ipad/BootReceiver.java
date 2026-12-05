package com.jamlee.ds4ipad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机、装新版本之后自动把转发服务重新拉起来。
 * ColorOS 把进程冻掉/杀掉以后，这里是最省事的一次自愈机会。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        try {
            Intent sv = new Intent(c, BridgeService.class);
            if (android.os.Build.VERSION.SDK_INT >= 26) c.startForegroundService(sv);
            else c.startService(sv);
        } catch (Exception ignored) { }
    }
}
