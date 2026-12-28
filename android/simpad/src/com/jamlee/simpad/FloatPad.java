package com.jamlee.simpad;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The same pads, as a small window over everything.
 *
 * <p>The screen is behind a dialog and stops being usable the moment you leave the app, which is
 * exactly when you want to press a button: the product, the game, the other side of the wire is what
 * you are looking at. This window stays on top, so a press here and the reaction there are one look
 * apart.
 *
 * <p>It draws nothing the broadcast language cannot do — every button is the same {@link Sim#press}
 * a {@code down}/{@code up} step calls. Two things are only here: a knob per stick, because an analog
 * value is not a verb, and the state line, because "did it move" is the question the window exists to
 * answer.
 *
 * <p>{@code float on} / {@code float off} in a command line opens and closes it, so a test needs no
 * tap either.
 */
public final class FloatPad extends Service {

    private WindowManager wm;
    private LinearLayout panel;
    private TextView title;
    private TextView state;
    private Button power;
    private Button model;
    private Button halfLeft;
    private Button halfRight;
    private Button nextSlot;
    private GridLayout grid;
    private Knob knobL;
    private Knob knobR;

    /** What the last build answered, kept on the status line; empty when it worked. */
    private String note = "";

    /** Which slot the window is showing. One at a time: a window per slot would cover the answer. */
    private int slot = 0;

    /**
     * Latched mode: one tap holds a key down until it is tapped again.
     *
     * <p>A finger resting on this window stops the app underneath from showing the frame it
     * just drew, so in the plain hold mode the card behind never lights while the key is down —
     * the press is invisible even though the packet left. Latching lets the finger go first, and
     * then the card has nothing on top of it when it repaints.
     */
    private boolean latch;
    private final java.util.Set<PadProfile.Ctl> held = new java.util.HashSet<PadProfile.Ctl>();

    /** Whether a window is up. The screen asks before closing the pads it no longer owns. */
    private static volatile boolean open = false;

    public static boolean open() { return open; }

    private final float[] left = {0f, 0f};
    private final float[] right = {0f, 0f};

    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable refresh = new Runnable() {
        public void run() {
            draw();
            ui.postDelayed(this, 400);
        }
    };

    public static void show(Context c) {
        if (c == null) return;
        c.startService(new Intent(c, FloatPad.class));
    }

    public static void hide(Context c) {
        if (c == null) return;
        c.stopService(new Intent(c, FloatPad.class));
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (panel == null) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "没有悬浮窗权限：设置里允许「显示在其他应用上层」", Toast.LENGTH_LONG).show();
                stopSelf();
                return START_NOT_STICKY;
            }
            build();
            open = true;
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        releaseAll();
        ui.removeCallbacks(refresh);
        if (panel != null && wm != null) {
            try {
                wm.removeView(panel);
            } catch (Exception ignored) {
                /* the window can already be gone with the token; nothing to undo */
            }
        }
        panel = null;
        open = false;
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    /** Drop every latched key: leaving them down would hold a button on the iPad forever. */
    private void releaseAll() {
        for (PadProfile.Ctl c : held) Sim.get().press(slot, c, false);
        held.clear();
    }

    private void build() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        /* Opaque on purpose: a half-seen line of the app underneath reads as part of this window. */
        panel.setBackgroundColor(Color.rgb(24, 24, 26));
        panel.setPadding(dp(6), dp(4), dp(6), dp(6));

        panel.addView(header());
        panel.addView(bar());
        panel.addView(keys());
        panel.addView(dpad());
        panel.addView(knobs());

        state = new TextView(this);
        state.setTextSize(10);
        state.setTextColor(Color.GRAY);
        state.setPadding(0, dp(4), 0, 0);
        panel.addView(state);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                dp(300),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                /* not focusable: typing and the back key stay with whatever app is underneath, which
                   is the app being tested */
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(8);
        lp.y = dp(64);
        wm.addView(panel, lp);

        ui.removeCallbacks(refresh);
        ui.post(refresh);
    }

    /** Title bar: the slot it is showing, and the way out. Drag here to move the window. */
    private View header() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        title = new TextView(this);
        title.setTextSize(12);
        title.setTextColor(Color.WHITE);
        row.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button lock = new Button(this);
        lock.setTextSize(11);
        lock.setText("锁");
        lock.setMinWidth(0);
        lock.setMinimumWidth(0);
        lock.setMinHeight(0);
        lock.setMinimumHeight(0);
        lock.setPadding(0, 0, 0, 0);
        lock.setBackgroundColor(Color.rgb(58, 58, 62));
        lock.setTextColor(Color.WHITE);
        lock.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                latch = !latch;
                v.setBackgroundColor(latch ? Color.rgb(150, 110, 30) : Color.rgb(58, 58, 62));
                if (!latch) releaseAll();
                draw();
            }
        });
        row.addView(lock, new LinearLayout.LayoutParams(dp(36), dp(32)));

        Button close = new Button(this);
        close.setTextSize(12);
        close.setText("×");
        close.setMinWidth(0);
        close.setMinimumWidth(0);
        close.setMinHeight(0);
        close.setMinimumHeight(0);
        close.setPadding(0, 0, 0, 0);
        close.setBackgroundColor(Color.rgb(58, 58, 62));
        close.setTextColor(Color.WHITE);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { stopSelf(); }
        });
        row.addView(close, new LinearLayout.LayoutParams(dp(36), dp(32)));

        row.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private int startX, startY;

            public boolean onTouch(View v, MotionEvent e) {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) panel.getLayoutParams();
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    return true;
                }
                if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    lp.x = startX + (int) (e.getRawX() - downX);
                    lp.y = startY + (int) (e.getRawY() - downY);
                    try {
                        wm.updateViewLayout(panel, lp);
                    } catch (Exception ignored) {
                        /* window gone under us: the next action fails the same way and is ignored */
                    }
                    return true;
                }
                return true;
            }
        });
        return row;
    }

    /** The three per-slot choices, one row so the title bar keeps room for its own buttons. */
    private View bar() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(2), 0, dp(2));

        model = new Button(this);
        model.setTextSize(10);
        model.setText("型号");
        model.setMinWidth(0);
        model.setMinimumWidth(0);
        model.setMinHeight(0);
        model.setMinimumHeight(0);
        model.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                android.util.Log.i("SimPad", "float tap: 型号 slot=" + slot);
                Sim.get().setKind(slot, Sim.get().kind(slot).next());
                draw();
            }
        });

        power = new Button(this);
        power.setTextSize(10);
        power.setMinWidth(0);
        power.setMinimumWidth(0);
        power.setMinHeight(0);
        power.setMinimumHeight(0);
        power.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                android.util.Log.i("SimPad", "float tap: 拆建 slot=" + slot + " on=" + Sim.get().on(slot));
                if (Sim.get().on(slot)) { Sim.get().detach(slot); note = ""; }
                else build(false);
                draw();
            }
        });

        /* A Joy-Con pair is two devices; one 建 could only ever make one half, so a half row gets
           the two halves separately here too — this window is where a pair is usually built. */
        halfLeft = new Button(this);
        halfLeft.setTextSize(10);
        halfLeft.setText("建左");
        flat(halfLeft);
        halfLeft.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { build(false); draw(); }
        });

        halfRight = new Button(this);
        halfRight.setTextSize(10);
        halfRight.setText("建右");
        flat(halfRight);
        halfRight.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { build(true); draw(); }
        });

        Button next = new Button(this);
        next.setTextSize(10);
        next.setText("换槽");
        flat(next);
        next.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                /* A pair is one player, so 换槽 steps over the hidden second half instead of
                   walking into a row that is not on the screen. */
                int from = slot;
                do {
                    slot = (slot + 1) % 4;
                } while (Sim.get().shadow(slot) && slot != from);
                kill();      /* the knobs belong to the pad that was showing */
                draw();
            }
        });

        row.addView(model, weight());
        row.addView(power, weight());
        row.addView(halfLeft, weight());
        row.addView(halfRight, weight());
        row.addView(next, weight());
        nextSlot = next;
        return row;
    }

    /** Small square-cornered button shape, used by the per-slot choice row. */
    private void flat(Button b) {
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
    }

    /**
     * Build one half of a pair, or the whole pad when the model is not a half.
     *
     * <p>A failure is put on the status line instead of being dropped: this window has no toast of
     * its own, and a 建 that answers nothing is exactly the report a broken /dev/uinput produces.
     */
    private void build(boolean rightHalf) {
        PadProfile.Kind k = Sim.get().kind(slot);
        try {
            if (k.half()) {
                int at = Sim.get().attachHalf(slot, rightHalf);
                note = at == slot ? "" : (rightHalf ? "右半接上了（设备在 P" : "左半接上了（设备在 P")
                        + (at + 1) + "）";
            } else {
                Sim.get().run(this, "attach " + (slot + 1));
                note = "";
            }
        } catch (Exception e) {
            note = String.valueOf(e.getMessage());
            android.util.Log.i("SimPad", "float build failed: " + note);
        }
    }

    /**
     * Every control the model declares, laid out four to a row.
     *
     * <p>Down and up are separate touches, not a click: a held button on the pad is a held button on
     * the wire, and a macro fires on the press.
     */
    private View keys() {
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        this.grid = grid;
        for (final PadProfile.Ctl c : PadProfile.controls()) {
            Button b = new Button(this);
            b.setTextSize(11);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setPadding(0, dp(6), 0, dp(6));
            b.setBackgroundColor(Color.rgb(58, 58, 62));
            b.setTextColor(Color.WHITE);
            b.setTag(c);
            b.setOnTouchListener(new View.OnTouchListener() {
                public boolean onTouch(View v, MotionEvent e) {
                    if (latch) {
                        /* One tap toggles the key; the release comes from a second tap, so the
                           finger is off the screen when the card behind repaints. */
                        if (e.getAction() == MotionEvent.ACTION_DOWN) {
                            boolean now = !held.contains(c);
                            if (now) held.add(c); else held.remove(c);
                            android.util.Log.i("SimPad", "float latch " + c + " down=" + now
                                    + " slot=" + slot);
                            Sim.get().press(slot, c, now);
                            draw();
                        }
                        return true;
                    }
                    if (e.getAction() == MotionEvent.ACTION_DOWN) {
                        android.util.Log.i("SimPad", "float key " + c + " slot=" + slot);
                        Sim.get().press(slot, c, true);
                        v.setPressed(true);
                        return true;
                    }
                    if (e.getAction() == MotionEvent.ACTION_UP
                            || e.getAction() == MotionEvent.ACTION_CANCEL) {
                        Sim.get().press(slot, c, false);
                        v.setPressed(false);
                        return true;
                    }
                    return true;
                }
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            grid.addView(b, lp);
        }
        return grid;
    }

    /** D-pad: a step per tap, and back to centre on its own — a held direction is a different verb. */
    private View dpad() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, 0);
        row.addView(step("◀", -1, 0), weight());
        row.addView(step("▲", 0, -1), weight());
        row.addView(step("▼", 0, 1), weight());
        row.addView(step("▶", 1, 0), weight());
        return row;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private Button step(String text, final int x, final int y) {
        Button b = new Button(this);
        b.setTextSize(11);
        b.setText(text);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(0, dp(6), 0, dp(6));
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Sim.get().hat(slot, x, y);
                ui.postDelayed(new Runnable() {
                    public void run() { Sim.get().hat(slot, 0, 0); }
                }, 150);
            }
        });
        return b;
    }

    private View knobs() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, 0);

        knobL = new Knob("左", left, true);
        knobR = new Knob("右", right, false);
        row.addView(knobL, weight());
        row.addView(knobR, weight());
        return row;
    }

    /** Push the sticks as they stand now; the kernel takes both pairs at once. */
    private void pushSticks() {
        Sim.get().stick(slot, left[0], left[1], right[0], right[1]);
    }

    private void kill() {
        left[0] = 0; left[1] = 0;
        right[0] = 0; right[1] = 0;
        pushSticks();
    }

    private void draw() {
        PadProfile.Kind k = Sim.get().kind(slot);
        boolean on = Sim.get().on(slot);
        boolean paired = Sim.get().childOf(slot) >= 0;
        title.setText("P" + (slot + 1) + " · " + Sim.get().label(slot) + (on ? "" : " · 未建"));
        model.setText("型号");
        power.setText(on ? "拆" : "建");
        /* A half needs two builds; the two halves take the place of 建 and 换槽 while the row is
           empty, because the second half is the one a single 建 could never make. */
        boolean half = k.half();
        boolean rightHalfOn = (on && k == PadProfile.Kind.JOYCON_R) || paired;
        power.setVisibility(on || !half ? View.VISIBLE : View.GONE);
        halfLeft.setVisibility(!on && half ? View.VISIBLE : View.GONE);
        halfRight.setVisibility(half && !rightHalfOn ? View.VISIBLE : View.GONE);
        if (nextSlot != null) {
            nextSlot.setVisibility(on || !half ? View.VISIBLE : View.GONE);
        }
        /* A control the model has no key for draws grey: pressing it would be a press on nothing, and
           the product's own log would be the only place that said so. A pair answers for both halves,
           so R/ZR/the right stick stop being grey the moment the second half is built. */
        if (grid != null) {
            for (int i = 0; i < grid.getChildCount(); i++) {
                Button b = (Button) grid.getChildAt(i);
                PadProfile.Ctl c = (PadProfile.Ctl) b.getTag();
                boolean has = Sim.get().hasKey(slot, c) || c.isTrigger();
                b.setText(c.label(k));
                b.setEnabled(on && has);
                boolean lit = latch && held.contains(c);
                b.setBackgroundColor(on && has
                        ? (lit ? Color.rgb(150, 110, 30) : Color.rgb(58, 58, 62))
                        : Color.rgb(38, 38, 42));
                b.setTextColor(on && has ? Color.WHITE : Color.GRAY);
            }
        }
        boolean stickL = k.absLx != PadProfile.NONE;
        boolean stickR = k.absRx != PadProfile.NONE || paired;
        if (knobL != null) knobL.setEnabled(on && stickL);
        if (knobR != null) knobR.setEnabled(on && stickR);
        state.setText(note.length() > 0 ? note
                : (on ? Sim.get().state(slot) : "先点「建左」或「建右」"));
    }

    /**
     * One stick as a square you drag in.
     *
     * <p>It returns to centre on release: a value left standing after the finger lifted would look
     * like drift, and drift is a defect this project has chased for real.
     */
    private final class Knob extends View {

        private final String label;
        private final float[] value;
        private final boolean isLeft;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Knob(String label, float[] value, boolean isLeft) {
            super(FloatPad.this);
            this.label = label;
            this.value = value;
            this.isLeft = isLeft;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
        }

        @Override
        protected void onMeasure(int w, int h) {
            int size = dp(84);
            setMeasuredDimension(size, size + dp(12));
        }

        @Override
        protected void onDraw(Canvas c) {
            int cx = getWidth() / 2;
            int top = dp(14);
            int r = Math.min(getWidth(), getHeight() - top) / 2 - dp(2);
            int cy = top + (getHeight() - top) / 2;

            paint.setColor(Color.GRAY);
            c.drawCircle(cx, cy, r, paint);
            c.drawLine(cx - r, cy, cx + r, cy, paint);
            c.drawLine(cx, cy - r, cx, cy + r, paint);

            paint.setColor(isEnabled() ? Color.WHITE : Color.DKGRAY);
            paint.setStyle(Paint.Style.FILL);
            c.drawCircle(cx + value[0] * r, cy + value[1] * r, dp(5), paint);
            paint.setStyle(Paint.Style.STROKE);

            paint.setColor(Color.GRAY);
            c.drawText(label, cx - dp(4), dp(10), paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return false;
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                android.util.Log.i("SimPad", "knob " + label + " grabbed w=" + getWidth()
                        + " h=" + getHeight());
            }
            if (e.getAction() == MotionEvent.ACTION_UP
                    || e.getAction() == MotionEvent.ACTION_CANCEL) {
                value[0] = 0f;
                value[1] = 0f;
                pushSticks();
                invalidate();
                return true;
            }
            int top = dp(14);
            int r = Math.min(getWidth(), getHeight() - top) / 2 - dp(2);
            float dx = (e.getX() - getWidth() / 2f) / r;
            float dy = (e.getY() - (top + (getHeight() - top) / 2f)) / r;
            value[0] = clamp(dx);
            value[1] = clamp(dy);
            pushSticks();
            invalidate();
            return true;
        }

        private float clamp(float v) {
            if (v < -1f) return -1f;
            if (v > 1f) return 1f;
            return v;
        }
    }
}