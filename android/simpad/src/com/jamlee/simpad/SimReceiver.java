package com.jamlee.simpad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * The way a test drives the pads:
 *
 * <pre>
 * adb shell am broadcast -n com.jamlee.simpad/.SimReceiver -a com.jamlee.simpad.CMD --es cmd "attach 1; down 1 cross"
 * </pre>
 *
 * <p>It only forwards the line to {@link Sim}. Keeping the verbs in one place is what makes the
 * screen and the broadcast equivalent — a test that behaves differently from a finger is a test that
 * proves nothing about the finger.
 */
public class SimReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.jamlee.simpad.CMD";

    @Override
    public void onReceive(Context context, Intent intent) {
        String line = intent.getStringExtra("cmd");
        if (line == null) line = "state";
        String json = Sim.get().run(context, line);
        Log.i("SimPad", line + " -> " + json);
        setResultCode(json.contains("\"ok\":false") ? 1 : 0);
        setResultData(json);
    }
}