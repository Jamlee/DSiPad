package com.jamlee.simpad;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * The four slots and the verbs that move them.
 *
 * <p>One instance for the process, because the devices are process-wide: a broadcast that presses
 * ✕ and a screen tap that presses ✕ must be the same pad, or a test can end up with two pads
 * reporting different states and no way to tell which one the product saw.
 */
public final class Sim {

    private static final Sim INSTANCE = new Sim();

    private final Uinput.Device[] devs = new Uinput.Device[4];
    private final PadProfile.Kind[] kinds = {
            PadProfile.Kind.DS4, PadProfile.Kind.DS4, PadProfile.Kind.DS4, PadProfile.Kind.DS4
    };
    private String err = "";

    private Sim() { }

    public static Sim get() { return INSTANCE; }

    public synchronized PadProfile.Kind kind(int slot) { return kinds[slot]; }

    public synchronized boolean on(int slot) { return devs[slot] != null; }

    /** The device behind a slot, for the screen's buttons. Throws when the slot is empty. */
    public synchronized Uinput.Device device(int slot) throws IOException {
        if (devs[slot] == null) throw new IOException("槽 " + (slot + 1) + " 还没建");
        return devs[slot];
    }

    public synchronized String state(int slot) {
        return devs[slot] == null ? "未建" : devs[slot].snapshot();
    }

    public synchronized String lastError() { return err; }

    public synchronized void attach(int slot) throws IOException {
        if (devs[slot] != null) return;
        devs[slot] = Uinput.Device.create(kinds[slot], slot);
    }

    public synchronized void detach(int slot) {
        if (devs[slot] == null) return;
        devs[slot].close();
        devs[slot] = null;
    }

    public synchronized void setKind(int slot, PadProfile.Kind k) {
        boolean was = devs[slot] != null;
        if (was) detach(slot);
        kinds[slot] = k;
        if (was) {
            try {
                attach(slot);
            } catch (IOException e) {
                err = e.getMessage();
            }
        }
    }

    /**
     * Run a line and report what happened. The first failure stops the line: a test that carries on
     * past "这个槽没建" is measuring nothing, and a report saying ok would be a lie.
     */
    public synchronized String run(Context ctx, String line) {
        err = "";
        boolean ok = true;
        for (Cmd.Step step : Cmd.parse(line)) {
            try {
                apply(step);
            } catch (Exception e) {
                ok = false;
                err = step.verb + ": " + e.getMessage();
                break;
            }
        }
        String json = report(ok);
        write(ctx, json);
        return json;
    }

    private void apply(Cmd.Step s) throws Exception {
        String v = s.verb;
        if (v.equals("state")) return;

        int slot = Cmd.slot(s.arg(0));
        if (slot < 0) throw new IllegalArgumentException("槽位要是 1..4");

        if (v.equals("attach")) {
            if (s.args.size() > 1) {
                kinds[slot] = s.arg(1).toLowerCase().startsWith("x")
                        ? PadProfile.Kind.XBOX : PadProfile.Kind.DS4;
            }
            attach(slot);
            return;
        }
        if (v.equals("detach")) { detach(slot); return; }

        Uinput.Device d = devs[slot];
        if (d == null) throw new IllegalStateException("槽 " + (slot + 1) + " 还没建");

        if (v.equals("down") || v.equals("up") || v.equals("tap")) {
            PadProfile.Ctl c = Cmd.ctl(s.arg(1));
            if (c == null) throw new IllegalArgumentException("没有这个键: " + s.arg(1));
            press(d, c, v.equals("down"));
            if (v.equals("tap")) {
                int ms = s.args.size() > 2 ? s.iarg(2) : 80;
                Thread.sleep(Math.max(0, Math.min(ms, 5000)));
                press(d, c, false);
            }
            return;
        }
        if (v.equals("stick")) {
            d.stick(PadProfile.stickValue(Float.parseFloat(s.arg(1))),
                    PadProfile.stickValue(Float.parseFloat(s.arg(2))),
                    PadProfile.stickValue(Float.parseFloat(s.arg(3))),
                    PadProfile.stickValue(Float.parseFloat(s.arg(4))));
            return;
        }
        if (v.equals("trigger")) {
            d.trigger(false, PadProfile.triggerValue(Float.parseFloat(s.arg(1))));
            d.trigger(true, PadProfile.triggerValue(Float.parseFloat(s.arg(2))));
            return;
        }
        if (v.equals("hat") || v.equals("hatch") || v.equals("dpad")) {
            d.hat(Math.max(-1, Math.min(1, s.iarg(1))), Math.max(-1, Math.min(1, s.iarg(2))));
            return;
        }
        if (v.equals("reset")) { d.reset(); return; }
        throw new IllegalArgumentException("不认识的动词: " + v);
    }

    /** Press or release one control on a slot, for the screen's buttons. */
    public synchronized void press(int slot, PadProfile.Ctl c, boolean down) {
        Uinput.Device d = devs[slot];
        if (d == null) {
            err = "槽 " + (slot + 1) + " 还没建";
            return;
        }
        press(d, c, down);
    }

    /**
     * Press or release one control, through whatever channel the model uses for it.
     *
     * <p>A DS4 reports L2/R2 as keys; an Xbox pad reports them as axes with no key at all. Resolving
     * that here keeps the command language the same on both, so a test written against one model
     * still means the same thing on the other.
     */
    private void press(Uinput.Device d, PadProfile.Ctl c, boolean down) {
        int code = d.kind.key(c);
        if (code >= 0) {
            d.key(code, down);
            return;
        }
        if (!c.isTrigger()) throw new IllegalStateException(d.kind.deviceName + " 没有 " + c.name());
        int value = down ? PadProfile.triggerValue(1f) : 0;
        d.trigger(c == PadProfile.Ctl.R2, value);
    }

    /** The readback a test asserts on. Hand-written on purpose: three fields do not need a library. */
    private synchronized String report(boolean ok) {
        StringBuilder sb = new StringBuilder("{\"proto\":1,\"ok\":").append(ok).append(",\"err\":\"")
                .append(err.replace("\"", "'")).append("\",\"pid\":")
                .append(android.os.Process.myPid()).append(",\"slots\":[");
        for (int i = 0; i < 4; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"n\":").append(i + 1)
                    .append(",\"kind\":\"").append(kinds[i] == PadProfile.Kind.DS4 ? "ds4" : "xbox")
                    .append("\",\"on\":").append(devs[i] != null)
                    .append(",\"state\":\"").append(state(i)).append("\"}");
        }
        return sb.append("]}").toString();
    }

    private void write(Context ctx, String json) {
        if (ctx == null) return;
        File f = new File(ctx.getFilesDir(), "simpad.json");
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(json.getBytes("UTF-8"));
        } catch (IOException e) {
            /* the report is for tests; losing it must not break the pads themselves */
        }
    }

    /** A line a person can read in the UI, so the screen says the same thing the file does. */
    public synchronized String describe() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            sb.append("P").append(i + 1).append("  ")
                    .append(kinds[i] == PadProfile.Kind.DS4 ? "DS4" : "Xbox").append("  ")
                    .append(on(i) ? state(i) : "未建").append('\n');
        }
        if (!err.isEmpty()) sb.append("错误: ").append(err);
        return sb.toString();
    }

    /** Every device gone: called when the screen goes away, so a killed app leaves no pads behind. */
    public synchronized void closeAll() {
        for (int i = 0; i < 4; i++) detach(i);
    }

    public synchronized List<String> attached() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (int i = 0; i < 4; i++) if (devs[i] != null) out.add("P" + (i + 1));
        return out;
    }
}