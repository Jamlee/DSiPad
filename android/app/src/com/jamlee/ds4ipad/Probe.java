package com.jamlee.ds4ipad;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Test probe: the current theme as a fixed-format file under files/state.json.
 *
 * <p>BDD reads this instead of grepping logcat: log wording is for people, and renaming a log line
 * should not turn a behaviour test red. The field names here are a contract — test/bdd/domain.py
 * reads them by name.
 */
final class Probe {
    private Probe() {}

    /** Record what this side is showing now. {@code source} says who asked: ipad, local, start. */
    static void theme(Context c, String key, int idx, String source) {
        try {
            JSONObject o = new JSONObject();
            o.put("theme", key == null ? "" : key);
            o.put("themeIdx", idx);
            o.put("source", source);
            o.put("ts", System.currentTimeMillis() / 1000);
            File f = new File(c.getFilesDir(), "state.json");
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(o.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Exception e) {
            Log.w("DSiPad", "state.json 写不出去: " + e);
        }
    }

    /**
     * Record what the mapping page is holding right now, in files/page.json.
     *
     * <p>The mapping page is drawn on a canvas, so uiautomator hands back the previous window's
     * tree and every text assertion about it is a guess. This file is the only honest answer to
     * "which tab is open, what would be written, did save run".
     *
     * <p>Fields: {@code page} (always "map"), {@code tab} (0 mapping, 1 combos), {@code map}
     * (twelve comma-separated target indices, the on-screen value), {@code saved} (true right
     * after the save button ran).
     */
    static void page(Context c, String page, int tab, String map, boolean saved) {
        try {
            JSONObject o = new JSONObject();
            o.put("page", page == null ? "" : page);
            o.put("tab", tab);
            o.put("map", map == null ? "" : map);
            o.put("saved", saved);
            o.put("ts", System.currentTimeMillis() / 1000);
            File f = new File(c.getFilesDir(), "page.json");
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(o.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Exception e) {
            Log.w("DSiPad", "page.json 写不出去: " + e);
        }
    }
}
