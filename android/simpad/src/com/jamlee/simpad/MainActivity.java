package com.jamlee.simpad;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;

/**
 * The four slots, on screen.
 *
 * <p>The screen is the second way in, not the first: every verb here has a broadcast twin (see
 * {@link SimReceiver}), so an automated run never has to find a button. The screen exists because a
 * person debugging a pad needs to press ✕ once and watch the product react.
 */
public class MainActivity extends Activity {

    private static final int PAD = 16;

    private final TextView[] rows = new TextView[4];
    private final Button[] power = new Button[4];
    private final Button[] model = new Button[4];
    private final Button[] left = new Button[4];
    private final Button[] right = new Button[4];
    private final View[] box = new View[4];
    private final Handler ui = new Handler(Looper.getMainLooper());

    /**
     * The screen follows the pads, not just the taps on it. A broadcast can attach or fill a slot
     * while this screen is open, and a row that still says 未建 over three live devices is worse
     * than no row at all.
     */
    private final Runnable tick = new Runnable() {
        public void run() {
            refresh();
            ui.postDelayed(this, 500);
        }
    };

    private TextView footer;
    private Button allOn;
    private Button allOff;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(build());
        refresh();
        /* A broadcast cannot open the window: starting a service from a background uid is refused
           since Android 8, and a test drives everything else by broadcast. This screen is
           foreground, so it is the one place the request can be honoured. */
        if ("on".equals(getIntent().getStringExtra("float"))) showFloating();
    }

    /** A second {@code float on} lands here, not in onCreate: the screen is only built once. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if ("on".equals(intent.getStringExtra("float"))) showFloating();
    }

    private void showFloating() {
        if (!android.provider.Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "先允许「显示在其他应用上层」", Toast.LENGTH_LONG).show();
            startActivity(new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + getPackageName())));
            return;
        }
        FloatPad.show(this);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private View build() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(PAD), dp(PAD), dp(PAD), dp(PAD));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("模拟手柄");
        title.setTextSize(22);
        root.addView(title);

        TextView note = new TextView(this);
        note.setText("四个槽，每个槽是一只系统级手柄。每种型号按它自己的键表（DS4、DualSense、Xbox、Switch 各一副），触摸屏除外。\n"
                + "需要 root 与 /dev/uinput 权限：先跑 python test\\uipad.py prep。");
        note.setTextSize(12);
        note.setTextColor(Color.GRAY);
        root.addView(note);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        allOn = new Button(this);
        allOn.setText("全部建起");
        allOn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { runLine("attach 1; attach 2; attach 3; attach 4"); }
        });
        allOff = new Button(this);
        allOff.setText("全部拆掉");
        allOff.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { runLine("detach 1; detach 2; detach 3; detach 4"); }
        });
        bar.addView(allOn);
        bar.addView(allOff);

        /* Leaving this screen keeps the pads but stops them being touchable; the floating window
           stays on top of the app under test, which is where the reaction is. */
        Button over = new Button(this);
        over.setText("悬浮窗");
        over.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showFloating(); }
        });
        bar.addView(over);
        root.addView(bar);

        for (int i = 0; i < 4; i++) {
            box[i] = slotRow(i);
            root.addView(box[i]);
        }

        footer = new TextView(this);
        footer.setTextSize(12);
        footer.setPadding(0, dp(12), 0, 0);
        root.addView(footer);
        return scroll;
    }

    private View slotRow(final int i) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(8), 0, dp(4));

        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = new TextView(this);
        name.setText("P" + (i + 1));
        name.setTextSize(16);
        name.setWidth(dp(36));
        line.addView(name);

        model[i] = new Button(this);
        model[i].setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Sim.get().setKind(i, Sim.get().kind(i).next());
                refresh();
            }
        });
        line.addView(model[i]);

        power[i] = new Button(this);
        power[i].setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (Sim.get().on(i)) {
                    Sim.get().detach(i);
                    refresh();
                } else {
                    runLine("attach " + (i + 1));
                }
            }
        });
        line.addView(power[i]);

        /* A Joy-Con pair is two devices, and the merge happens in the product. One button per row
           could only ever build one half, so a Joy-Con row offers the two halves separately. */
        left[i] = new Button(this);
        left[i].setText("建左");
        left[i].setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { buildHalf(i, false); }
        });
        line.addView(left[i]);

        right[i] = new Button(this);
        right[i].setText("建右");
        right[i].setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { buildHalf(i, true); }
        });
        line.addView(right[i]);

        Button keys = new Button(this);
        keys.setText("按键");
        keys.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openKeys(i); }
        });
        line.addView(keys);

        box.addView(line);

        rows[i] = new TextView(this);
        rows[i].setTextSize(11);
        rows[i].setTextColor(Color.GRAY);
        box.addView(rows[i]);

        View divider = new View(this);
        divider.setBackgroundColor(Color.LTGRAY);
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        box.addView(divider);
        return box;
    }

    /** The whole pad in one sheet: keys, d-pad, sticks, triggers. */
    private void openKeys(final int slot) {
        if (!Sim.get().on(slot)) {
            Toast.makeText(this, "先把这个槽建起来", Toast.LENGTH_SHORT).show();
            return;
        }
        final ScrollView scroll = new ScrollView(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(PAD), dp(PAD), dp(PAD), dp(PAD));
        scroll.addView(panel);

        final Uinput.Device dev;
        try {
            dev = device(slot);
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }

        GridLayout keys = new GridLayout(this);
        keys.setColumnCount(4);
        for (final PadProfile.Ctl c : PadProfile.controls()) {
            Button btn = new Button(this);
            btn.setText(c.label(dev.kind));
            btn.setOnTouchListener(new View.OnTouchListener() {
                public boolean onTouch(View v, MotionEvent e) {
                    if (e.getAction() == MotionEvent.ACTION_DOWN) {
                        Sim.get().press(slot, c, true);
                        v.setPressed(true);
                    } else if (e.getAction() == MotionEvent.ACTION_UP
                            || e.getAction() == MotionEvent.ACTION_CANCEL) {
                        Sim.get().press(slot, c, false);
                        v.setPressed(false);
                    }
                    return true;
                }
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            keys.addView(btn, lp);
        }
        panel.addView(keys);

        TextView dpadTitle = new TextView(this);
        dpadTitle.setText("方向键（点一下走一步）");
        dpadTitle.setTextSize(12);
        panel.addView(dpadTitle);

        GridLayout dpad = new GridLayout(this);
        dpad.setColumnCount(3);
        addHat(dpad, dev, "▲", 0, -1);
        addHat(dpad, dev, "◀", -1, 0);
        addHat(dpad, dev, "中", 0, 0);
        addHat(dpad, dev, "▶", 1, 0);
        addHat(dpad, dev, "▼", 0, 1);
        panel.addView(dpad);

        final SeekBar lx = seek(panel, "LX", true, 0);
        final SeekBar ly = seek(panel, "LY", true, 0);
        final SeekBar rx = seek(panel, "RX", true, 0);
        final SeekBar ry = seek(panel, "RY", true, 0);
        final SeekBar lt = seek(panel, "LT", false, 0);
        final SeekBar rt = seek(panel, "RT", false, 0);
        SeekBar.OnSeekBarChangeListener l = new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                dev.stick(PadProfile.stickValue((lx.getProgress() - 100) / 100f),
                        PadProfile.stickValue((ly.getProgress() - 100) / 100f),
                        PadProfile.stickValue((rx.getProgress() - 100) / 100f),
                        PadProfile.stickValue((ry.getProgress() - 100) / 100f));
                dev.trigger(false, PadProfile.triggerValue(lt.getProgress() / 100f));
                dev.trigger(true, PadProfile.triggerValue(rt.getProgress() / 100f));
                refresh();
            }

            public void onStartTrackingTouch(SeekBar sb) { }

            public void onStopTrackingTouch(SeekBar sb) { refresh(); }
        };
        lx.setOnSeekBarChangeListener(l);
        ly.setOnSeekBarChangeListener(l);
        rx.setOnSeekBarChangeListener(l);
        ry.setOnSeekBarChangeListener(l);
        lt.setOnSeekBarChangeListener(l);
        rt.setOnSeekBarChangeListener(l);

        new AlertDialog.Builder(this)
                .setTitle("P" + (slot + 1) + " · " + dev.kind.deviceName)
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .show();
    }

    private Uinput.Device device(int slot) throws IOException {
        return Sim.get().device(slot);
    }

    private void addHat(GridLayout grid, final Uinput.Device dev, String label, final int x, final int y) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dev.hat(x, y);
                if (x != 0 || y != 0) {
                    /* Back to centre shortly after: a d-pad held down is a different thing from a
                       step, and only the step is what a menu wants. */
                    ui.postDelayed(new Runnable() {
                        public void run() { dev.hat(0, 0); }
                    }, 150);
                }
            }
        });
        grid.addView(b);
    }

    private SeekBar seek(LinearLayout panel, String label, boolean bipolar, int initial) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(12);
        panel.addView(t);
        SeekBar sb = new SeekBar(this);
        sb.setMax(bipolar ? 200 : 100);
        sb.setProgress(bipolar ? 100 + initial : initial);
        panel.addView(sb);
        return sb;
    }

    private void runLine(String line) {
        String json = Sim.get().run(this, line);
        refresh();
        if (json.contains("\"ok\":false")) Toast.makeText(this, Sim.get().lastError(), Toast.LENGTH_LONG).show();
    }

    /** Build one half of a pair and say which slot it landed in when that is not this row. */
    private void buildHalf(int i, boolean rightHalf) {
        try {
            int at = Sim.get().attachHalf(i, rightHalf);
            refresh();
            if (at != i) {
                /* The half still belongs to this row — its slot is only where the device lives, and
                   that row is hidden — so the message must not read like a second player appeared. */
                Toast.makeText(this, (rightHalf ? "右半" : "左半") + "接上了（设备在 P" + (at + 1) + "）",
                        Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private void refresh() {
        for (int i = 0; i < 4; i++) {
            if (rows[i] == null) continue;
            /* The second half of a pair is a device but not a player: its row would read as a
               second P on a board the product shows as one card. */
            if (box[i] != null) {
                box[i].setVisibility(Sim.get().shadow(i) ? View.GONE : View.VISIBLE);
            }
            boolean on = Sim.get().on(i);
            boolean half = Sim.get().kind(i).half();
            rows[i].setText(on ? Sim.get().state(i) : "未建");
            power[i].setText(on ? "拆" : "建");
            model[i].setText(Sim.get().label(i).toUpperCase(java.util.Locale.ROOT));
            /* A half needs two builds, so an empty Joy-Con row trades one button for two — and the
               right half stays on offer after the left one is up, because it is the second build
               of the same row, not a second row. */
            boolean rightHalfOn = (on && Sim.get().kind(i).rightHalf())
                    || Sim.get().childOf(i) >= 0;
            power[i].setVisibility(on || !half ? View.VISIBLE : View.GONE);
            left[i].setVisibility(!on && half ? View.VISIBLE : View.GONE);
            right[i].setVisibility(half && !rightHalfOn ? View.VISIBLE : View.GONE);
        }
        if (footer != null) footer.setText(Sim.get().describe());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        /* Leaving the app leaves no phantom pads behind: a half-closed device is worse than none,
           because the product keeps a card for it and the card never lights. Unless the floating
           window is up — then the pads are what that window is for, and they stay. */
        if (!FloatPad.open()) Sim.get().closeAll();
        android.util.Log.i("SimPad", "activity destroy floatOpen=" + FloatPad.open());
        super.onDestroy();
    }
}