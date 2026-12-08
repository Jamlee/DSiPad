package com.jamlee.adbkeep;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * A reboot is the one event that guarantees the port is gone: {@code service.adb.tcp.port} is not
 * persistent. The service cannot bring the port back by itself (that property needs a shell), but
 * it can at least be running and say so in its notification instead of the phone going quiet.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        Logs.write(context, "开机广播，拉起服务");
        try {
            context.startForegroundService(new Intent(context, KeepService.class));
        } catch (IllegalStateException e) {
            // ColorOS can refuse a background start; the user's own launch still works.
            Logs.write(context, "开机启动被拒：" + e.getMessage());
        }
    }
}