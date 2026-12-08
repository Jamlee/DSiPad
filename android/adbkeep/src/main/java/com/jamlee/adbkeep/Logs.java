package com.jamlee.adbkeep;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * One file, appended to, cut back when it grows. A log that can grow without bound on a phone is a
 * log that eventually fills the data partition, and this app is meant to run for weeks.
 */
final class Logs {

    private static final long CAP_BYTES = 128 * 1024;
    private static final String NAME = "adbkeep.log";
    private static final SimpleDateFormat STAMP =
            new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);

    private Logs() {
    }

    static synchronized void write(Context ctx, String line) {
        File f = new File(ctx.getFilesDir(), NAME);
        try {
            if (f.length() > CAP_BYTES) {
                rotate(f);
            }
            FileOutputStream out = new FileOutputStream(f, true);
            out.write((STAMP.format(new Date()) + "  " + line + "\n").getBytes("UTF-8"));
            out.close();
        } catch (IOException ignored) {
            // Nothing sensible to do: the log is a bench aid, not the app's job.
        }
    }

    static synchronized String tail(Context ctx, int lines) {
        File f = new File(ctx.getFilesDir(), NAME);
        if (!f.exists()) {
            return "(还没有日志)";
        }
        try {
            byte[] all = readAll(f);
            String text = new String(all, "UTF-8");
            String[] split = text.split("\n");
            int from = Math.max(0, split.length - lines);
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < split.length; i++) {
                sb.append(split[i]).append('\n');
            }
            return sb.toString();
        } catch (IOException e) {
            return "(读不到日志：" + e.getMessage() + ")";
        }
    }

    private static void rotate(File f) throws IOException {
        byte[] all = readAll(f);
        int keep = (int) (CAP_BYTES / 2);
        int from = Math.max(0, all.length - keep);
        FileOutputStream out = new FileOutputStream(f, false);
        out.write(all, from, all.length - from);
        out.close();
    }

    private static byte[] readAll(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        while ((n = in.read(chunk)) > 0) {
            buf.write(chunk, 0, n);
        }
        in.close();
        return buf.toByteArray();
    }
}