package com.jamlee.ds4ipad;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Test probe: the current theme as a fixed-format file under files/state.json.
 *
 * <p>BDD reads this instead of grepping logcat: log wording is for people, and renaming a log line
 * should not turn a behaviour test red. The field names here are a contract — test/bdd/domain.py
 * reads them by name.
 */
final class Probe {
    private Probe() {}

    /* ---- What is on screen, so a test can read it without uiautomator ----

       `uiautomator dump` starts a JVM per call: 1.7 s on the phone, 4.6 s on an AVD. A scenario
       taps ten labelled controls, so the suite spent its time in that JVM rather than in the app.
       These windows already know their own text, so they say it themselves in files/ui.json:
       every visible `TextView` and every non-empty content description, with the centre a tap has
       to hit. The reader is test/bdd/domain.py `Phone.snapshot()`.

       The file is rewritten on a 300 ms tick while a tracked window is attached, whether or not the
       text moved: `ts` is the reader's proof that the tick is alive, and a value older than a
       couple of seconds means "this file no longer describes the screen". Every page calls
       track() once; a dialog calls it on its own content view, and the newest attached root wins. */
    private static final List<View> ROOTS = new ArrayList<View>();
    private static final Map<View, String> PAGE_OF = new IdentityHashMap<View, String>();
    private static Handler tick;
    /** Bodies waiting for the one writer thread; newest per file name wins. */
    private static final Map<String, String> PENDING = new LinkedHashMap<String, String>();
    private static Thread writer;

    /** Start reporting this window's tree as `page`. Safe to call again; the root is kept once. */
    static void track(Context c, View root, String page) {
        if (root == null) {
            return;
        }
        final Context app = c.getApplicationContext();
        if (!ROOTS.contains(root)) {
            ROOTS.add(root);
            /* A beat every 300 ms is too late for a reader that taps and then asks what opened:
               the sheet is laid out long before the next beat, and a reader that gives up waiting
               photographs the page underneath it. The tree already knows when it laid out and when
               it took the focus, so it says so at once instead of at the next beat. */
            root.getViewTreeObserver().addOnGlobalLayoutListener(
                    new ViewTreeObserver.OnGlobalLayoutListener() {
                        public void onGlobalLayout() {
                            write(app);
                        }
                    });
            if (Build.VERSION.SDK_INT >= 18) {
                root.getViewTreeObserver().addOnWindowFocusChangeListener(
                        new ViewTreeObserver.OnWindowFocusChangeListener() {
                            public void onWindowFocusChanged(boolean hasFocus) {
                                write(app);
                            }
                        });
            }
        }
        PAGE_OF.put(root, page);
        if (tick != null) {
            return;
        }
        tick = new Handler(Looper.getMainLooper());
        tick.post(new Runnable() {
            public void run() {
                write(app);
                tick.postDelayed(this, 300);
            }
        });
    }

    private static void write(Context c) {
        /* The focused root first: while one activity replaces another, the window that is leaving
           stays attached for a beat, and taking the newest attached root reports the new texts under
           the old page name. A reader that asks "which page is this, and what does it say" then gets
           two different screens out of one file. Every live page has the focus; a window without it
           is either leaving, or the app is behind something. */
        View root = null;
        for (int i = ROOTS.size() - 1; i >= 0; i--) {
            View r = ROOTS.get(i);
            if (r.isAttachedToWindow() && r.hasWindowFocus()) {
                root = r;
                break;
            }
        }
        if (root == null) {
            for (int i = ROOTS.size() - 1; i >= 0; i--) {
                View r = ROOTS.get(i);
                if (r.isAttachedToWindow()) {
                    root = r;
                    break;
                }
            }
        }
        if (root == null) {
            return;                       // nothing of ours on screen: keep the last file as it is
        }
        /* A render that has not laid out yet is a screen nobody is looking at: `render()` clears
           the list and adds the new rows, and a tick landing in between photographs a page whose
           buttons are missing. The reader then taps at nothing and calls it "the label changed".
           Skipping the beat keeps the last consistent frame, which is what the screen still shows. */
        if (root.isLayoutRequested()) {
            return;
        }
        JSONArray texts = new JSONArray();
        JSONArray desc = new JSONArray();
        collect(root, texts, desc, new int[]{0, 0});
        try {
            JSONObject o = new JSONObject();
            o.put("page", PAGE_OF.get(root));
            o.put("texts", texts);
            o.put("desc", desc);
            // A window that is attached but behind the launcher has no focus: the reader uses this
            // to answer "is the app in front" without a 0.4 s `dumpsys window`.
            o.put("focus", root.hasWindowFocus() ? 1 : 0);
            o.put("ts", System.currentTimeMillis());
            publish(c, "ui.json", o.toString());
        } catch (Exception e) {
            Log.w("DSiPad", "ui.json 写不出去: " + e);
        }
    }

    /**
     * Put a probe file in place whole, or not at all.
     *
     * <p>The reader asks three times a second while the writer rewrites the same file; a `cat` that
     * lands between the truncate and the write comes back empty, and an empty answer reads as "this
     * page never reported", which is indistinguishable from a broken app. Written beside the file
     * and renamed, the reader sees the previous frame or the new one, never a hole.
     *
     * <p>The write itself happens on one background thread, not on the caller. `ui.json` is
     * rewritten every 300 ms from the view tree, so it is called from the main thread, and that
     * thread also dispatches every pad event the accessibility service hands over: an `fsync` of a
     * file beside it stalls input for as long as the flash takes, three times a second, and a stick
     * that arrives a few milliseconds late is a stick the player feels. Only the body is built on
     * the caller's thread, where the views are.
     */
    static void publish(Context c, String name, String body) {
        final File dir = c.getApplicationContext().getFilesDir();
        synchronized (PENDING) {
            /* Newest body per file wins: a write that outlives its own tick is a picture of a
               screen nobody is looking at any more, so it is replaced, never queued behind. */
            PENDING.put(name, body);
            if (writer == null) {
                writer = new Thread(new Runnable() {
                    public void run() {
                        drain(dir);
                    }
                }, "dsipad-probe");
                writer.setDaemon(true);
                writer.start();
            }
            PENDING.notifyAll();
        }
    }

    private static void drain(File dir) {
        while (true) {
            String name;
            String body;
            synchronized (PENDING) {
                while (PENDING.isEmpty()) {
                    try {
                        PENDING.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                Map.Entry<String, String> next = PENDING.entrySet().iterator().next();
                name = next.getKey();
                body = next.getValue();
                PENDING.remove(name);
            }
            put(dir, name, body);
        }
    }

    /** Write one file whole: beside it, flushed, synced, then renamed over it. */
    private static void put(File dir, String name, String body) {
        File tmp = new File(dir, name + ".tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(body.getBytes("UTF-8"));
                out.flush();
                out.getFD().sync();
            } finally {
                out.close();
            }
            if (!tmp.renameTo(new File(dir, name))) {
                Log.w("DSiPad", name + " rename failed");
            }
        } catch (Exception e) {
            Log.w("DSiPad", name + " write failed: " + e);
        }
    }

    /** Walk one tree: `[text, x, y]` for visible labels, `[desc, x, y]` for descriptions. */
    private static void collect(View v, JSONArray texts, JSONArray desc, int[] tmp) {
        // `isShown`, not `getVisibility`: a label inside a GONE parent reports VISIBLE and is not on
        // the screen, and a test that reads it would pass on text nobody can see.
        if (v == null || !v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) {
            return;
        }
        v.getLocationOnScreen(tmp);
        int x = tmp[0] + v.getWidth() / 2;
        int y = tmp[1] + v.getHeight() / 2;
        String d = v.getContentDescription() == null ? "" : v.getContentDescription().toString().trim();
        if (d.length() > 0) {
            desc.put(new JSONArray().put(d).put(x).put(y));
        }
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            String s = t == null ? "" : t.toString().trim();
            if (s.length() > 0) {
                texts.put(new JSONArray().put(s).put(x).put(y));
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collect(g.getChildAt(i), texts, desc, tmp);
            }
        }
    }

    /** Report this activity's window and keep it in the tick. */
    static void track(Activity a, String page) {
        track(a, a.getWindow().getDecorView(), page);
    }

    /** Record what this side is showing now. {@code source} says who asked: ipad, local, start. */
    static void theme(Context c, String key, int idx, String source) {
        try {
            JSONObject o = new JSONObject();
            o.put("theme", key == null ? "" : key);
            o.put("themeIdx", idx);
            o.put("source", source);
            o.put("ts", System.currentTimeMillis() / 1000);
            publish(c, "state.json", o.toString());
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
            publish(c, "vpad.json", o.toString());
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
            publish(c, "acc.json", o.toString());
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
            publish(c, "page.json", o.toString());
        } catch (Exception e) {
            Log.w("DSiPad", "page.json 写不出去: " + e);
        }
    }
}
