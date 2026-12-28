package com.jamlee.simpad;

import android.content.Context;
import android.content.Intent;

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

    /**
     * Slot of the pair this half belongs to, or -1 for a slot that stands alone.
     *
     * <p>A pair is one player, so the bench shows it as one row: the left half owns the row, the
     * right half is built into a second device but hidden behind it. Two visible rows for one pad
     * read as two players, which is what the product merges away.
     */
    private final int[] pairOf = {-1, -1, -1, -1};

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
        if (devs[slot] == null) return "未建";
        int child = childOf(slot);
        /* A pair reads as both halves on one line: the row is one player, and a line showing only
           the left stick would look like the right one is dead. */
        if (child >= 0 && devs[child] != null) {
            return "左 " + devs[slot].snapshot() + "\n右 " + devs[child].stickAsRight();
        }
        return devs[slot].snapshot();
    }

    public synchronized String lastError() { return err; }

    public synchronized void attach(int slot) throws IOException {
        if (devs[slot] != null) return;
        pairOf[slot] = -1;
        devs[slot] = Uinput.Device.create(kinds[slot], slot);
    }

    /**
     * 建一只 Joy-Con 的一半。
     *
     * <p>一对是两台 Android 设备，合并在产品那边做，所以这里不能复用 {@link #attach(int)}：
     * 行上的槽已经放着另一半时，这一半要落到下一个空槽，否则「建右」按下去什么也不会发生。
     *
     * @return 这一半落在哪个槽
     */
    public synchronized int attachHalf(int prefer, boolean right) throws IOException {
        return attachHalf(prefer, right, null);
    }

    /**
     * 建一只 Joy-Con 的一半。
     *
     * <p>一对是两台 Android 设备，合并在产品那边做，所以这里不能复用 {@link #attach(int)}：
     * 行上的槽已经放着另一半时，这一半要落到下一个空槽，否则「建右」按下去什么也不会发生。
     *
     * @param want 型号，来自命令行第三参；null 时沿用行上的型号
     * @return 这一半落在哪个槽
     */
    public synchronized int attachHalf(int prefer, boolean right, PadProfile.Kind want)
            throws IOException {
        int s;
        if (right) {
            /* The right half is built behind the left one, so it takes the last free slot: the pair
               then hides at the end of the list and the visible players read 1, 2, 3 instead of
               jumping over the row nobody can see. */
            s = lastFree();
        } else {
            s = prefer >= 0 && devs[prefer] == null ? prefer : freeAfter(prefer);
        }
        if (s < 0) throw new IOException("四个槽都占满了，先拆一个");
        int owner = prefer < 0 ? s : (pairOf[prefer] >= 0 ? pairOf[prefer] : prefer);
        /* The generation comes from the row the half belongs to, not from the slot it lands in:
           the right half is built into the last free slot, which holds some other model's default
           and would turn a pair of Joy-Con 2 into a first-generation pair. */
        PadProfile.Kind base = want != null && want.half() ? want
                : kinds[owner].half() ? kinds[owner] : PadProfile.Kind.JOYCON_L;
        kinds[s] = PadProfile.halfOf(base, right);
        pairOf[s] = s == owner ? -1 : owner;
        devs[s] = Uinput.Device.create(kinds[s], s);
        return s;
    }

    private int freeAfter(int prefer) {
        for (int i = Math.max(0, prefer); i < 4; i++) if (devs[i] == null) return i;
        for (int i = 0; i < 4; i++) if (devs[i] == null) return i;
        return -1;
    }

    private int lastFree() {
        for (int i = 3; i >= 0; i--) if (devs[i] == null) return i;
        return -1;
    }

    /** True for the half that belongs to another slot's pair: built, but not a player of its own. */
    public synchronized boolean shadow(int slot) { return pairOf[slot] >= 0; }

    /** The second half of the pair this slot owns, or -1. */
    public synchronized int childOf(int slot) {
        for (int i = 0; i < 4; i++) if (pairOf[i] == slot) return i;
        return -1;
    }

    /** 一对在界面上就是一个名字：左半连上右半之后不再自称 Joy-Con L。 */
    public synchronized String label(int slot) {
        return childOf(slot) >= 0 ? kinds[slot].pairName() : kinds[slot].shortName();
    }

    /** Does this player have the control at all — on its own pad or on its other half? */
    public synchronized boolean hasKey(int slot, PadProfile.Ctl c) {
        if (kinds[slot].key(c) >= 0) return true;
        int child = childOf(slot);
        return child >= 0 && kinds[child].key(c) >= 0;
    }

    public synchronized void detach(int slot) {
        if (devs[slot] != null) {
            devs[slot].close();
            devs[slot] = null;
        }
        pairOf[slot] = -1;
        /* 拆一对就是拆一个玩家：另一半跟着走，留一个孤零零的右半只会去抢下一个端口 */
        for (int i = 0; i < 4; i++) {
            if (pairOf[i] == slot) detach(i);
        }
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
                apply(ctx, step);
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

    private void apply(Context ctx, Cmd.Step s) throws Exception {
        String v = s.verb;
        if (v.equals("state")) return;
        /* The floating window is started by the screen or by a line; both end up here so a test can
           open it without a tap. It holds no pad of its own, so no pad is touched on the way. */
        if (v.equals("float")) {
            /* Starting a service from a broadcast is refused since Android 8 (background uid), so a
               line cannot open the window. Rather than report ok for nothing, the request is turned
               into the one start that is allowed: the screen, carrying the intent that opens it. */
            String arg = s.args.isEmpty() ? "on" : s.arg(0);
            if (arg.equals("off")) {
                FloatPad.hide(ctx);
            } else {
                Intent open = new Intent(ctx, MainActivity.class);
                open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                open.putExtra("float", "on");
                ctx.startActivity(open);
            }
            return;
        }

        /* A bare `reset` clears every pad, which is how a scenario starts from nothing without naming
           four slots. It has no slot argument, so it is handled before the slot is read — otherwise
           the line dies on an empty argument list and every verb after it is skipped. */
        if (v.equals("reset") && s.args.isEmpty()) {
            for (int i = 0; i < 4; i++) if (devs[i] != null) devs[i].reset();
            return;
        }

        int slot = Cmd.slot(s.arg(0));
        if (slot < 0) throw new IllegalArgumentException("槽位要是 1..4");

        if (v.equals("attach")) {
            if (s.args.size() > 1) kinds[slot] = PadProfile.kindOf(s.arg(1));
            attach(slot);
            return;
        }
        /* The model without the device, so a line can set a row up the way a person does — pick
           Joy-Con 2 in the model button, then build one half — and a pair keeps its generation. */
        if (v.equals("model") || v.equals("kind")) {
            if (s.args.size() > 1) setKind(slot, PadProfile.kindOf(s.arg(1)));
            return;
        }
        /* One build per half: a pair is two devices, and the line needs the same way in the screen
           has, or a test could only ever drive a single half. A third argument names the model, for
           a half built on a row whose model was never set. */
        if (v.equals("half")) {
            String which = s.args.size() > 1 ? s.arg(1) : "left";
            PadProfile.Kind want = s.args.size() > 2 ? PadProfile.kindOf(s.arg(2)) : null;
            attachHalf(slot, which.startsWith("r"), want);
            return;
        }
        if (v.equals("detach")) { detach(slot); return; }

        Uinput.Device d = devs[slot];
        if (d == null) throw new IllegalStateException("槽 " + (slot + 1) + " 还没建");

        if (v.equals("down") || v.equals("up") || v.equals("tap")) {
            PadProfile.Ctl c = Cmd.ctl(s.arg(1));
            if (c == null) throw new IllegalArgumentException("没有这个键: " + s.arg(1));
            press(slot, c, v.equals("down"));
            if (v.equals("tap")) {
                int ms = s.args.size() > 2 ? s.iarg(2) : 80;
                Thread.sleep(Math.max(0, Math.min(ms, 5000)));
                press(slot, c, false);
            }
            return;
        }
        if (v.equals("stick")) {
            stick(slot, Float.parseFloat(s.arg(1)), Float.parseFloat(s.arg(2)),
                    Float.parseFloat(s.arg(3)), Float.parseFloat(s.arg(4)));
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
        Uinput.Device d = pick(slot, c);
        if (d == null) {
            err = "槽 " + (slot + 1) + " 还没建";
            return;
        }
        press(d, c, down);
    }

    /**
     * Which device of this player carries the control: the row's own pad, else its other half.
     *
     * <p>A pair is one player but still two kernel devices — R, ZR and the right stick exist only on
     * the right half — so a press has to be handed to the half that declares it, or the merged view
     * would grey out half its own keys.
     */
    private Uinput.Device pick(int slot, PadProfile.Ctl c) {
        Uinput.Device d = devs[slot];
        if (d != null && d.kind.key(c) >= 0) return d;
        int child = childOf(slot);
        if (child >= 0 && devs[child] != null && devs[child].kind.key(c) >= 0) return devs[child];
        return d;
    }

    /**
     * Move a slot's sticks, in -1..1 as the window's knobs read them.
     *
     * <p>Both pairs are written every time because the kernel device takes them together; a half pad
     * writes only the pair it declares, which {@link Uinput.Device#stick} already decides.
     */
    public synchronized void stick(int slot, float lx, float ly, float rx, float ry) {
        Uinput.Device d = devs[slot];
        if (d == null) return;
        int child = childOf(slot);
        if (child >= 0 && devs[child] != null) {
            /* One stick on each half: sending both pairs to the left device would put the right
               stick on axes that device does not declare, so the pair would look like it drifts.
               Which pair of axes a half declares is the model's business — a half's single stick is
               its own first pair, not the right one. */
            /* The half that is not the row goes first: when both sticks move in one call the app logs one
               motion event per second, and the hidden half is the one a reader has to be able to see. */
            if (kinds[child].absLx != PadProfile.NONE) {
                devs[child].stick(PadProfile.stickValue(rx), PadProfile.stickValue(ry), 0, 0);
            } else {
                devs[child].stick(0, 0, PadProfile.stickValue(rx), PadProfile.stickValue(ry));
            }
            d.stick(PadProfile.stickValue(lx), PadProfile.stickValue(ly), 0, 0);
            return;
        }
        d.stick(PadProfile.stickValue(lx), PadProfile.stickValue(ly),
                PadProfile.stickValue(rx), PadProfile.stickValue(ry));
    }

    /** D-pad as -1/0/1 per axis; models that report the d-pad as keys ignore it, as on hardware. */
    public synchronized void hat(int slot, int x, int y) {
        Uinput.Device d = devs[slot];
        if (d == null) return;
        d.hat(x, y);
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
                    .append(",\"kind\":\"").append(kinds[i].name().toLowerCase(java.util.Locale.ROOT))
                    .append("\",\"on\":").append(devs[i] != null)
                    .append(",\"state\":\"").append(state(i).replace('\n', ' ')).append("\"}");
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
            if (shadow(i)) continue;      /* the other half of a pair is not a player of its own */
            sb.append("P").append(i + 1).append("  ")
                    .append(label(i)).append("  ")
                    .append(on(i) ? state(i) : "未建").append('\n');
        }
        if (!err.isEmpty()) sb.append("错误: ").append(err);
        return sb.toString();
    }

    /** Every device gone: called when the screen goes away, so a killed app leaves no pads behind. */
    public synchronized void closeAll() {
        for (int i = 0; i < 4; i++) detach(i);
    }
}