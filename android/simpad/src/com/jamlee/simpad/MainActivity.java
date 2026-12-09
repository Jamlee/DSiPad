package com.jamlee.simpad;

import android.app.Activity;
import android.app.AlertDialog;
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
        note.setText("四个槽，每个槽是一只系统级手柄。DS4 与 Xbox 两副键表，触摸屏除外。\n"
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
        root.addView(bar);

        for (int i = 0; i < 4; i++) root.addView(slotRow(i));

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

    private void refresh() {
        for (int i = 0; i < 4; i++) {
            if (rows[i] == null) continue;
            rows[i].setText(Sim.get().on(i) ? Sim.get().state(i) : "未建");
            power[i].setText(Sim.get().on(i) ? "拆" : "建");
            model[i].setText(Sim.get().kind(i) == PadProfile.Kind.DS4 ? "DS4" : "Xbox");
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
           because the product keeps a card for it and the card never lights. */
        Sim.get().closeAll();
        super.onDestroy();
    }
}