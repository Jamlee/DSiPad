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
     * How many combo packets this pad actually put on the wire, in files/vpad.json.
     *
     * <p>A send that throws used to leave one log line and nothing else: the page looked normal,
     * the packet never left, and every screenshot agreed the app was fine. Two integers make that
     * state readable — "not sent" and "sent, iPad ignored it" stop looking the same.
     *
     * @param tx   packets handed to the socket since this process started
     * @param fail sends that threw, with the last message kept for the reader
     */
    static void send(Context c, int tx, int fail, String err) {
        try {
            JSONObject o = new JSONObject();
            o.put("tx", tx);
            o.put("fail", fail);
            o.put("err", err == null ? "" : err);
            o.put("ts", System.currentTimeMillis() / 1000);
            File f = new File(c.getFilesDir(), "vpad.json");
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(o.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Exception e) {
            Log.w("DSiPad", "vpad.json 写不出去: " + e);
        }
    }

    /**
     * Whether this app thinks its accessibility service is running, in files/acc.json.
     *
     * <p>The top bar is drawn from this answer, so the answer itself has to be readable: a bar lit
     * by a wrong guess either nags while the switch is on or stays quiet while it is off, and both
     * look exactly like the app working. A scenario holds this next to `settings get secure`.
     */
    static void acc(Context c, boolean on) {
        try {
            JSONObject o = new JSONObject();
            o.put("on", on ? 1 : 0);
            o.put("ts", System.currentTimeMillis() / 1000);
            File f = new File(c.getFilesDir(), "acc.json");
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(o.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Exception e) {
            Log.w("DSiPad", "acc.json 写不出去: " + e);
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
        page(c, page, tab, map, saved, "", "", "");
    }

    /**
     * Same file, plus where the tappable parts of this page actually are right now.
     *
     * <p>This page is drawn, so a scenario can only tap by coordinate, and a coordinate written
     * by hand goes stale the moment the window's height changes: this phone reports 1080x2340
     * after a resolution change and 1080x2400 before it, and the button sheet is bottom-anchored,
     * so every y in it moves. The page already writes this file; it may as well say where its
     * chips are, and then no test owns a magic number.
     *
     * @param rowY   comma-separated centre y of the visible mapping rows
     * @param saveXy "x,y" of the save button
     * @param keyXy  "x,y" of each chip in the open button sheet, comma-separated; empty when shut
     */
    static void page(Context c, String page, int tab, String map, boolean saved,
                     String rowY, String saveXy, String keyXy) {
        page(c, page, tab, map, saved, rowY, saveXy, keyXy, "", "", "", "", "");
    }

    /**
     * Same file plus what the combos tab is holding: where its four rows and its one button sit,
     * where each preset lands while the sheet is open, and what each of the four slots is bound to.
     *
     * <p>A combo that was bound but never fires reads as "the page is fine" in every screenshot:
     * the row shows a name and a frame string, the sheet closes, nothing errors. The only honest
     * question a scenario can ask is "what does this side think slot 3 is", so that answer is here.
     *
     * @param tabXy     "x,y" of the mapping tab then the combos tab, ';'-separated
     * @param macroRow  "x,y" of each of the four combo rows, comma-separated
     * @param macroPick "name:x,y" for each preset in the open sheet, ';'-separated; empty when shut
     * @param macroNow  the name bound to each of the four slots, '|'-separated, empty when plain
     * @param wipeXy    "x,y" of 「清空全部」
     */
    static void page(Context c, String page, int tab, String map, boolean saved,
                     String rowY, String saveXy, String keyXy, String tabXy,
                     String macroRow, String macroPick, String macroNow, String wipeXy) {
        try {
            JSONObject o = new JSONObject();
            o.put("page", page == null ? "" : page);
            o.put("tab", tab);
            o.put("map", map == null ? "" : map);
            o.put("saved", saved);
            o.put("rowY", rowY == null ? "" : rowY);
            o.put("saveXy", saveXy == null ? "" : saveXy);
            o.put("keyXy", keyXy == null ? "" : keyXy);
            o.put("tabXy", tabXy == null ? "" : tabXy);
            o.put("macroRow", macroRow == null ? "" : macroRow);
            o.put("macroPick", macroPick == null ? "" : macroPick);
            o.put("macroNow", macroNow == null ? "" : macroNow);
            o.put("wipeXy", wipeXy == null ? "" : wipeXy);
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
