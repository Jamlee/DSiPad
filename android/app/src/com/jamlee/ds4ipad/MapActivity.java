package com.jamlee.ds4ipad;

import com.jamlee.ds4ipad.core.Proto;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * 全屏配置页，两个标签页切换：
 * 「按钮映射」左边手柄按下的键，右边 iPad 上报告的按钮，点一行就地改；
 * 「连招」只给 L1 + 四个面键绑短段子，按住 R1 触发是朝右打，长连自己拼。
 */
public class MapActivity extends Activity {

    /** 虚拟手柄 / 未分配端口按 DS4 显示；实体手柄在 onCreate 里按品牌换成 ABXY */
    private String[] NAMES = {"✕", "○", "△", "□", "L1", "R1", "L2", "R2",
            "L3", "R3", "START", "SELECT"};

    private int pad;
    private int tab;                 /* 0 mapping, 1 combos: the probe reports it, BDD reads it */
    private Cfg cfg;
    private PadBus.Tail tail;
    private final int[] cur = new int[12];
    private final Sym.Chip[] vals = new Sym.Chip[12];

    private View vMap, vMacro;
    private TextView tabMap, tabMacro;

    /* live echo: the proposal's stick + trigger readout, fed straight from the pad slot */
    private StickMeter stick;
    private TriggerBar barL2, barR2;
    private TextView xyText, dirText, l2Text, r2Text;
    private TextView dzValue;
    private SeekBar dzSeek;
    /** 标题右侧的「已保存」：只在真按过保存之后亮，进来时不亮 */
    private TextView saveChip;
    /** 可见的映射行与「保存」，只为把落点报给 page.json（这一页读不到无障碍树） */
    private final java.util.List<View> mapRows = new java.util.ArrayList<View>();
    /** 连招页那四行：落点也报给 page.json，坐标不写在测试里 */
    private final java.util.List<View> macroRows = new java.util.ArrayList<View>();
    private String saveXy = "";
    private String keyXy = "";
    /** 连招弹层里每条招的落点，关掉弹层就清空 */
    private String macroPickXy = "";
    private LinearLayout pickList;
    private View wipeBtn;
    /** 连招总开关：关掉后 L1/R1/L2/R2/L3/R3 作为普通按键转给 iPad，不触发连招 */
    private TextView comboToggle;
    /** 开关底下的提示语：开 / 关两套说法 */
    private TextView comboHint;
    private final Handler ticker = new Handler(Looper.getMainLooper());
    private final TextView[] mName = new TextView[MacroStore.N];
    private final TextView[] mSeq = new TextView[MacroStore.N];

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        pad = getIntent().getIntExtra("pad", 0);
        /* 位号是有上界的：越界进来会让 cfg.map(pad) 直接抛数组越界，整页起不来。
           宁可按第一位打开，也不要让一个多余的 extra 把页面拆了 */
        if (pad < 0) pad = 0;
        if (pad >= Cfg.MAXP) pad = Cfg.MAXP - 1;
        Ui.hidePointer(this);
        cfg = new Cfg(this);
        L.init(cfg.lang());

        /* 端口还没写归属（手柄当场插上、没走绑定流程）时，名字从活着的那一槽现取，
           否则实体手柄的映射页会被叫成「虚拟手柄」 */
        String own = cfg.physName(pad);
        if ((own == null || own.length() == 0) && !cfg.virt(pad)) {
            HardwarePad.Slot live = PadBus.get().slot(pad);
            if (live != null && live.occupied && live.name != null && live.name.length() > 0) {
                own = live.name;
            }
        }

        /* Xbox 手柄报上来的是 ABXY，界面上就别再画 ✕○△□ 了 */
        NAMES = PadSkin.all(own);

        /* 十二格显示的是这位手柄此刻真正在用的那张表：Joy-Con 少了 kl，面键默认就对调，
           页面要是画成恒等表，谁随手点一格保存就把它撤回去了 */
        String[] parts = cfg.mapFor(pad, PadBus.get().defaultMapOf(pad)).split(",");
        for (int i = 0; i < 12; i++) {
            try { cur[i] = Integer.parseInt(parts[i].trim()); } catch (Exception e) { cur[i] = i; }
        }

        String title = (own == null || own.length() == 0)
                ? L.s("虚拟手柄", "On-screen pad") : own;
        LinearLayout page = Page.screen(this, title);
        LinearLayout body = Page.body(this, page);

        /* the proposal marks this page "saved": every edit here is written through immediately */
        LinearLayout bar = (LinearLayout) page.getChildAt(0);
        saveChip = Ui.label(this, L.s("已保存", "Saved"), 11, Ui.GOOD_INK, false);
        TextView saved = saveChip;
        /* 一进页面不亮：这一页的内存值和盘上值本来就一致，"已保存" 在这里只会被读成
           "你刚才保存过了"，实际什么都没按 */
        saved.setVisibility(View.GONE);
        saved.setBackground(Ui.round(Ui.mix(Ui.CARD, Ui.GOOD, 0.12), 7, this));
        saved.setPadding(Ui.dp(this, 7), Ui.dp(this, 2), Ui.dp(this, 7), Ui.dp(this, 2));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = Ui.dp(this, 8);
        bar.addView(saved, slp);

        /* one line of orientation, as in the proposal: mapping belongs to the controller */
        TextView tag = Ui.label(this, L.s(
                "映射与连招按手柄存，换到哪一位都跟着这台走",
                "Mappings and combos follow the controller, not the slot"), 12, Ui.SUB, false);
        tag.setLineSpacing(Ui.dp(this, 3), 1f);
        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tagLp.bottomMargin = Ui.dp(this, 9);
        body.addView(tag, tagLp);

        body.addView(tabBar());

        FrameLayout content = new FrameLayout(this);
        body.addView(content, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        vMap = buildMap();
        vMacro = buildMacro();
        content.addView(vMap, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        content.addView(vMacro, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        vMacro.setVisibility(View.GONE);

        setContentView(page);
        Probe.track(this, "MapActivity");
        /* 这一页是在改某支手柄的表：那只手柄一按键、或者一拔掉，页面就该让开 */
        tail = Page.leaveOnPad(this);
        refreshMacroRows();
        report(false);
        /* 这一页的落点要等排完版才量得到：刚 setContentView 时宽度还是 0，tabXy 会是空串。
           再报一次，让进页面不动的人也能读到标签在哪儿。 */
        reportSoon(false);
    }

    /** 把这页现在的状态写进 files/page.json：这一页画在画布上，读不到无障碍树，测试只能看这里。 */
    private void report(boolean saved) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            if (i > 0) sb.append(',');
            sb.append(cur[i]);
        }
        Probe.page(this, "map", tab, sb.toString(), saved, rowYs(), saveXy, keyXy, tabXyNow(),
                macroRowXys(), macroPickXy, macroNow(), wipeXyNow());
    }

    /** 两个标签的落点：标签栏在页顶，窗口一高一矮它就在另一行，坐标不能写在测试里。 */
    private String tabXyNow() {
        int[] a = centre(tabMap), b = centre(tabMacro);
        if (a == null || b == null) return "";
        return a[0] + "," + a[1] + ";" + b[0] + "," + b[1];
    }

    /** 「清空全部」在哪儿：每次问就现量，存下来会在换成可见之前量到 0。 */
    private String wipeXyNow() {
        int[] c = centre(wipeBtn);
        return c == null ? "" : (c[0] + "," + c[1]);
    }

    /** 量落点要等这一趟布局跑完：刚换成可见、或者刚重建过行，宽度还是 0。
        先按队列写一次，再挂一次全局布局回调写一次——后者拿到的一定是排完版的坐标。 */
    private void reportSoon(final boolean saved) {
        vMacro.post(new Runnable() {
            public void run() {
                report(saved);
            }
        });
        vMacro.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    public void onGlobalLayout() {
                        vMacro.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        report(saved);
                    }
                });
    }

    /** 连招那四行的中心点，和 rowYs 一样由页面自己量。 */
    private String macroRowXys() {
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < macroRows.size(); k++) {
            int[] c = centre(macroRows.get(k));
            if (c == null) return "";
            if (k > 0) sb.append(',');
            sb.append(c[0]).append(',').append(c[1]);
        }
        return sb.toString();
    }

    /** 四个槽现在绑的是哪条招；空着报空串，测试据此分清「绑上了」和「还是普通按键」。 */
    private String macroNow() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < MacroStore.N; i++) {
            if (i > 0) sb.append('|');
            sb.append(MacroStore.name(this, pad, i));
        }
        return sb.toString();
    }

    /** 行与「保存」的落点：布局完了才有值，没量到就报空串，测试那边退回自己的常量。 */
    private String rowYs() {
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < mapRows.size(); k++) {
            int[] c = centre(mapRows.get(k));
            if (c == null) return "";
            if (k > 0) sb.append(',');
            sb.append(c[1]);
        }
        return sb.toString();
    }

    private static int[] centre(View v) {
        if (v == null || v.getWidth() == 0) return null;
        int[] xy = new int[2];
        v.getLocationOnScreen(xy);
        return new int[]{xy[0] + v.getWidth() / 2, xy[1] + v.getHeight() / 2};
    }

    /* ---------------- 标签栏 ---------------- */

    private View tabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);

        tabMap = seg(L.s("按钮映射", "Mapping"), true);
        tabMacro = seg(L.s("连招", "Combos"), false);

        tabMap.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { switchTab(0); }
        });
        tabMacro.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { switchTab(1); }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 38), 1f);
        bar.addView(tabMap, lp);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, Ui.dp(this, 38), 1f);
        lp2.leftMargin = Ui.dp(this, 8);
        bar.addView(tabMacro, lp2);

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = Ui.dp(this, 10);
        bar.setLayoutParams(blp);
        return bar;
    }

    private TextView seg(String text, boolean on) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(14);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setTextColor(on ? Ui.ON_ACCENT : Ui.SUB);
        t.setBackground(on ? Ui.tapAccent(this, 19) : Ui.tapRound(Ui.CARD, 19, this));
        t.setClickable(true);
        return t;
    }

    private void switchTab(int i) {
        tab = i;
        boolean map = i == 0;
        vMap.setVisibility(map ? View.VISIBLE : View.GONE);
        vMacro.setVisibility(map ? View.GONE : View.VISIBLE);
        tabMap.setTextColor(map ? Ui.ON_ACCENT : Ui.SUB);
        tabMap.setBackground(map ? Ui.tapAccent(this, 19) : Ui.tapRound(Ui.CARD, 19, this));
        tabMacro.setTextColor(map ? Ui.SUB : Ui.ON_ACCENT);
        tabMacro.setBackground(map ? Ui.tapRound(Ui.CARD, 19, this) : Ui.tapAccent(this, 19));
        if (!map) refreshMacroRows();
        reportSoon(false);
    }

    /* ---------------- 按钮映射 ---------------- */

    private View buildMap() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView hint = Ui.label(this,
                L.s("点一行就地改：左边是手柄键，右边是 iPad 认到的按钮。",
                        "Tap a row to change it: pad key on the left, iPad button on the right."),
                12, Ui.SUB, false);
        hint.setLineSpacing(Ui.dp(this, 3), 1f);
        box.addView(hint);

        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = Ui.dp(this, 10);
        box.addView(sc, slp);

        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 4));
        sc.addView(card, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        /* 肩键（L1/R1/L2/R2，索引 4–7）不列出来：
           它们在本机就是纯组合键，任何时刻都不发给 iPad，
           列一行"映射到哪儿"只会让人以为还能当普通按钮用 */
        int[] show = {0, 1, 2, 3, 8, 9, 10, 11};
        for (int k = 0; k < show.length; k++) {
            View r = row(show[k]);
            mapRows.add(r);
            card.addView(r);
            if (k < show.length - 1) {
                View line = new View(this);
                line.setBackgroundColor(Ui.LINE);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.5f)));
                card.addView(line, llp);
            }
        }

        TextView save = Ui.button(this, L.s("保存", "Save"), true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 50));
        blp.topMargin = Ui.dp(this, 14);
        box.addView(save, blp);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { save(); }
        });
        box.addView(echoCard());
        /* 落点要等布局完：量一次，写进 page.json，测试不再自己算 1080×2400 还是 1080×2340 */
        save.post(new Runnable() {
            public void run() {
                int[] c = centre(save);
                saveXy = c == null ? "" : (c[0] + "," + c[1]);
                report(false);
            }
        });
        return box;
    }

    /**
     * Stick and trigger readout. The proposal treats this as the one place where you can tell a
     * drifting stick from a stuck trigger without opening a log; it reads the same slot the mapper
     * reads, so what you see is what the iPad would get.
     */
    private View echoCard() {
        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 11), Ui.dp(this, 9), Ui.dp(this, 11), Ui.dp(this, 9));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dp(this, 10);
        card.setLayoutParams(clp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.label(this, L.s("摇杆 / 扳机回显", "Stick / trigger"), 11, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(head);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Ui.dp(this, 4);
        card.addView(row, rlp);

        stick = new StickMeter(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(Ui.dp(this, 66), Ui.dp(this, 66));
        row.addView(stick, slp);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rrp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        rrp.leftMargin = Ui.dp(this, 10);
        row.addView(right, rrp);

        xyText = mono("0.00 / 0.00");
        right.addView(metricRow(L.s("X / Y", "X / Y"), xyText));
        dirText = mono("");
        right.addView(metricRow(L.s("方向", "Direction"), dirText));
        l2Text = mono("0");
        LinearLayout l2 = triggerRow("L2", l2Text);
        right.addView(l2);
        r2Text = mono("0");
        LinearLayout r2 = triggerRow("R2", r2Text);
        right.addView(r2);

        barL2 = (TriggerBar) l2.getTag();
        barR2 = (TriggerBar) r2.getTag();

        TextView hint = Ui.label(this,
                L.s("只读：手柄没接时全为 0", "Read-only: zeros with no pad"),
                10, Ui.SUB, false);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Ui.dp(this, 6);
        card.addView(hint, hlp);

        /* per-pad origin dead-zone: zero idle samples near 0, band tuned on this pad only */
        LinearLayout dzHead = new LinearLayout(this);
        dzHead.setOrientation(LinearLayout.HORIZONTAL);
        dzHead.setGravity(Gravity.CENTER_VERTICAL);
        dzHead.addView(Ui.label(this, L.s("原点死区", "Origin band"), 11, Ui.TEXT, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        dzValue = mono(dzText());
        dzHead.addView(dzValue);
        LinearLayout.LayoutParams dzHeadLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dzHeadLp.topMargin = Ui.dp(this, 8);
        card.addView(dzHead, dzHeadLp);

        dzSeek = new SeekBar(this);
        dzSeek.setMax(1000);
        dzSeek.setProgress(dzEffective());
        dzSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                cfg.setDeadzoneFor(pad, progress);
                dzValue.setText(dzText());
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        card.addView(dzSeek, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        return card;
    }

    private int dzEffective() {
        int per = cfg.deadzoneFor(pad);
        return per >= 0 ? per : cfg.deadzone();
    }

    private String dzText() {
        return String.format("%.2f", dzEffective() / 1000f);
    }

    private TextView mono(String t) {
        TextView v = Ui.label(this, t, 9, Ui.TEXT, false);
        Ui.mono(v, true);
        return v;
    }

    private View metricRow(String name, TextView value) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(Ui.label(this, name, 10, Ui.SUB, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(value);
        return r;
    }

    private LinearLayout triggerRow(String name, TextView value) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 3);
        r.setLayoutParams(lp);

        r.addView(Ui.label(this, name, 9, Ui.SUB, false),
                new LinearLayout.LayoutParams(Ui.dp(this, 16), LinearLayout.LayoutParams.WRAP_CONTENT));

        TriggerBar bar = new TriggerBar(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                0, Ui.dp(this, 7), 1f);
        blp.leftMargin = Ui.dp(this, 7);
        blp.rightMargin = Ui.dp(this, 7);
        r.addView(bar, blp);

        r.addView(value, new LinearLayout.LayoutParams(Ui.dp(this, 20),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        r.setTag(bar);
        return r;
    }

    /** What the phone is about to send: eight directions, read off `Stick8` itself. */
    private String dirOf(float x, float y) {
        float[] d = new float[2];
        com.jamlee.ds4ipad.core.Stick8.map(x, y, d);
        if (d[0] == 0f && d[1] == 0f) return L.s("中位", "neutral");
        /* atan2 的 y 往下为正（摇杆下推 = 正值），所以 90° 是「南」不是「北」；
           表按角度递增排：东 东南 南 西南 西 西北 北 东北 */
        int k = com.jamlee.ds4ipad.core.Compass.sector(d[0], d[1]);
        String[] cn = {"东", "东南", "南", "西南", "西", "西北", "北", "东北"};
        String[] en = {"E", "SE", "S", "SW", "W", "NW", "N", "NE"};
        return L.s(cn[k], en[k]);
    }

    private void sample() {
        if (stick == null) return;
        HardwarePad.Slot s = PadBus.get().slot(pad);
        float x = 0, y = 0, l2 = 0, r2 = 0;
        if (s != null && s.occupied) {
            x = s.lx; y = s.ly; l2 = s.l2; r2 = s.r2;
        }
        stick.set(x, y);
        xyText.setText(String.format(java.util.Locale.US, "%+.2f / %+.2f", x, y));
        dirText.setText(dirOf(x, y));
        barL2.set(l2 * 100);
        barR2.set(r2 * 100);
        l2Text.setText(String.valueOf(Math.round(l2 * 100)));
        r2Text.setText(String.valueOf(Math.round(r2 * 100)));
    }

    private final Runnable beat = new Runnable() {
        public void run() {
            sample();
            ticker.postDelayed(this, 100);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        ticker.post(beat);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ticker.removeCallbacks(beat);
    }

    @Override
    protected void onDestroy() {
        PadBus.get().clearTail(tail);
        super.onDestroy();
    }

    /* 这一页也要接手柄事件，否则摇杆/扳机回显读的都是没被写过的槽，永远是 0。
       和主界面走同一条路：先给 PadBus，不认再交回系统 */
    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        if (PadBus.get().onMotion(e)) return true;
        if (PadBus.get().onTouch(e)) return true;
        return super.dispatchGenericMotionEvent(e);
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (PadBus.get().onKey(e)) return true;
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        if (PadBus.get().onTouch(e)) return true;
        return super.dispatchTouchEvent(e);
    }

    /** 街机键是按下/右/上/左发的：A 攻击、B 跳跃、C 道具、D 换剑 */
    private String arcadeName(int i) {
        String[] cn = {"街机A 攻击", "街机B 跳跃", "街机C 道具", "街机D 换剑"};
        String[] en = {"Arc A attack", "Arc B jump", "Arc C item", "Arc D sword"};
        return L.s(cn[i], en[i]);
    }

    private View row(final int i) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setMinimumHeight(Ui.dp(this, 52));
        l.setPadding(0, Ui.dp(this, 7), 0, Ui.dp(this, 7));
        l.setClickable(true);
        l.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pick(i); }
        });

        LinearLayout kb = new LinearLayout(this);
        kb.setOrientation(LinearLayout.HORIZONTAL);
        kb.setGravity(Gravity.CENTER_VERTICAL);
        /* 面键用手绘符号：字体里的 ✕ □ 同字号下大小差很多，排一列是歪的。
           街机键名跟符号排同一行，别换行堆在下面 */
        if (Sym.isFace(NAMES[i])) {
            kb.addView(new Sym(this, Sym.bitOf(NAMES[i]), 20, Ui.TEXT));
            View gap = new View(this);
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(Ui.dp(this, 8), 1);
            kb.addView(gap, glp);
        } else {
            kb.addView(Ui.label(this, NAMES[i], 15, Ui.TEXT, true));
        }
        if (i < 4) {
            TextView arc = Ui.label(this, arcadeName(i), 12, Ui.SUB, false);
            arc.setSingleLine(true);
            kb.addView(arc);
        }
        l.addView(kb, new LinearLayout.LayoutParams(Ui.dp(this, 150),
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView s = Ui.label(this, "→", 13, Ui.DIM, false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        sp.leftMargin = Ui.dp(this, 6);
        sp.rightMargin = Ui.dp(this, 10);
        s.setGravity(Gravity.END);
        l.addView(s, sp);

        Sym.Chip v = new Sym.Chip(this, 56, 30);
        v.setText(NAMES[cur[i]]);
        v.setAccent(true);
        vals[i] = v;
        l.addView(v);
        return l;
    }

    /** 底部选择面板：12 个目标按钮，四列，点了即改 */
    private void pick(final int i) {
        final Dialog d = new Dialog(this, R.style.AppDialog);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.round(Ui.CARD, 24, this));
        int p = Ui.dp(this, 18);
        panel.setPadding(p, Ui.dp(this, 10), p, Ui.dp(this, 18));

        View grip = new View(this);
        grip.setBackground(Ui.round(Ui.grip(), 3, this));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        panel.addView(grip, glp);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        if (Sym.isFace(NAMES[i])) {
            titleRow.addView(new Sym(this, Sym.bitOf(NAMES[i]), 16, Ui.TEXT));
            TextView gap = Ui.label(this, "  ", 15, Ui.TEXT, true);
            titleRow.addView(gap);
        }
        String titleText = (Sym.isFace(NAMES[i]) ? "" : NAMES[i])
                + (i < 4 ? "（" + arcadeName(i) + "）" : "")
                + L.s(" 映射到哪个按钮", " maps to");
        TextView title = Ui.label(this, titleText, 15, Ui.TEXT, true);
        titleRow.addView(title);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dp(this, 14);
        tlp.bottomMargin = Ui.dp(this, 12);
        panel.addView(titleRow, tlp);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        final java.util.List<View> chips = new java.util.ArrayList<View>();
        for (int j = 0; j < 12; j++) {
            boolean on = (j == cur[i]);
            final int target = j;
            Sym.Chip t = new Sym.Chip(this, 0, 46);
            t.setText(NAMES[j]);
            if (on) t.setAccent(true);
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    cur[i] = target;
                    vals[i].setText(NAMES[target]);
                    vals[i].setAccent(true);
                    d.dismiss();
                    /* 点了就落盘：这一页本来就写着「点一行就地改」，保存按钮只是把「已保存」
                       亮一下。先前只有按钮写盘，用户改完按返回，页面对了、按键没变 */
                    persist();
                }
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.height = Ui.dp(this, 46);
            lp.columnSpec = GridLayout.spec(j % 4, 1f);
            lp.setMargins(Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3));
            grid.addView(t, lp);
            chips.add(t);
        }
        panel.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView cancel = Ui.label(this, L.s("取消", "Cancel"), 13, Ui.SUB, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setClickable(true);
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { d.dismiss(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        clp.topMargin = Ui.dp(this, 10);
        panel.addView(cancel, clp);

        d.setContentView(panel);
        Probe.track(this, panel, "MapActivity");
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
        /* 弹层关掉就把十二格的落点清掉：留着上一张的坐标，测试就没法从 page.json 分辨
           「弹层开着」和「弹层早关了」。开着才算，关了就是空。 */
        d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            public void onDismiss(android.content.DialogInterface x) {
                keyXy = "";
                reportSoon(false);
            }
        });
        /* 弹层也是画出来的：十二格落在哪儿只有它自己知道，量完报给 page.json */
        grid.post(new Runnable() {
            public void run() {
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < chips.size(); k++) {
                    int[] c = centre(chips.get(k));
                    if (c == null) { sb.setLength(0); break; }
                    if (k > 0) sb.append(',');
                    sb.append(c[0]).append(',').append(c[1]);
                }
                keyXy = sb.toString();
                report(false);
            }
        });
    }

    /** 把十二格写盘，页面留着；「已保存」亮起来，谁写的都算数。 */
    private void persist() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            if (i > 0) sb.append(',');
            sb.append(cur[i]);
        }
        cfg.setMapFor(pad, sb.toString());
        if (saveChip != null) saveChip.setVisibility(View.VISIBLE);
        report(true);
    }

    private void save() {
        persist();
        /* 先让「已保存」亮一下再退：原来写完立刻 finish，这个 chip 永远没人看得到，
           反而一直在页面上挂着 */
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                new Runnable() { public void run() { if (!isFinishing()) finish(); } }, 650);
    }

    /* ---------------- 连招 ---------------- */

    private View buildMacro() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        comboToggle = Ui.label(this, "", 13, Ui.ACCENT_INK, true);
        comboToggle.setBackground(Ui.tapRound(0x00000000, 8, this));
        comboHint = Ui.label(this, "", 12, Ui.SUB, false);
        comboHint.setLineSpacing(Ui.dp(this, 3), 1f);
        /* both views must exist before refreshComboToggle sets their text */
        refreshComboToggle();
        comboToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                cfg.setCombo(!cfg.combo());
                refreshComboToggle();
                refreshMacroRows();
                reportSoon(false);
            }
        });
        head.addView(comboToggle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        /* 整页归零：换角色、换游戏时不想一条条点“改” */
        TextView wipe = new TextView(this);
        wipe.setText(L.s("清空全部", "Clear all"));
        wipe.setTextSize(12);
        wipe.setTextColor(Ui.BAD_INK);
        wipe.setBackground(Ui.tapRound(0x00000000, 8, this));
        wipe.setPadding(Ui.dp(this, 10), Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 10));
        wipe.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { confirmWipe(); }
        });
        head.addView(wipe);
        wipeBtn = wipe;
        box.addView(head);
        box.addView(comboHint);

        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = Ui.dp(this, 10);
        box.addView(sc, slp);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sc.addView(list, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        for (int i = 0; i < MacroStore.N; i++) list.addView(macroRow(i));
        return box;
    }

    /** 清空这一页的所有绑定（只动连招表，IP、端口那些设置不动） */
    private void confirmWipe() {
        AlertDialog box = new AlertDialog.Builder(this)
                .setTitle(L.s("清空全部连招", "Clear all combos"))
                .setMessage(L.s("这台手柄四个端口上绑过的连招全部清掉，恢复成普通按键。清了就不能撤销。",
                        "Removes every combo bound on this pad. This cannot be undone."))
                .setPositiveButton(L.s("清空", "Clear"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        MacroStore.clearAll(MapActivity.this);
                        refreshMacroRows();
                        reportSoon(false);
                    }
                })
                .setNegativeButton(L.s("算了", "Cancel"), null)
                .show();
        Probe.track(this, box.getWindow().getDecorView(), "MapActivity");
    }

    private View macroRow(final int slot) {
        LinearLayout card = Ui.card(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(this, 10);
        card.setLayoutParams(lp);

        Sym.Chip keychip = new Sym.Chip(this, 62, 32);
        keychip.setText(MacroStore.KEYS[slot]);
        card.addView(keychip);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = Ui.dp(this, 12);
        card.addView(mid, mlp);

        mName[slot] = Ui.label(this, "", 15, Ui.TEXT, true);
        mSeq[slot] = Ui.label(this, "", 12, Ui.SUB, false);
        /* 帧串比一行长：单行截断加省略号，别让它顶到右边被硬切 */
        mSeq[slot].setSingleLine(true);
        mSeq[slot].setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(mName[slot]);
        mid.addView(mSeq[slot]);

        card.addView(Ui.label(this, L.s("改", "Edit"), 13, Ui.ACCENT_INK, true));

        card.setClickable(true);
        card.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { macroPick(slot); }
        });
        macroRows.add(card);
        return card;
    }

    private void refreshComboToggle() {
        boolean on = cfg.combo();
        comboToggle.setText(L.s(on ? "连招：开" : "连招：关",
                on ? "Combos: On" : "Combos: Off"));
        comboHint.setText(on
                ? L.s("按住 L1 再点面键，就写进那一格；按住 R1 改成朝右打。",
                        "Hold L1 and tap a face button to fill that slot; hold R1 to fire right.")
                : L.s("连招默认关：L1/R1/L2/R2/L3/R3 作为普通按键转给 iPad。点上面「连招：关」打开。",
                        "Combos are off by default: L1/R1/L2/R2/L3/R3 forward as plain buttons."
                                + " The switch above (Combos: Off) turns them on."));
    }

    private void refreshMacroRows() {
        boolean comboOn = cfg.combo();
        for (int i = 0; i < MacroStore.N; i++) {
            if (mName[i] == null) continue;
            String n = MacroStore.name(this, pad, i);
            String s = MacroStore.seq(this, pad, i);
            boolean has = s != null && s.trim().length() > 0;
            if (!comboOn) {
                mName[i].setText(L.s("连招已关", "Combos off"));
                mSeq[i].setText(L.s("肩键作为普通按键转给 iPad", "Shoulders forward as plain buttons"));
                continue;
            }
            mName[i].setText(has ? n : L.s("当普通按键", "Plain button"));
            mSeq[i].setText(has ? MacroStore.pretty(s) : L.s("空着：这一格不出招", "Empty: no combo here"));
        }
    }

    /** 选连招：先挑游戏，再挑这一组的招，一屏放得下 */
    private void macroPick(final int slot) {
        final Dialog d = new Dialog(this, R.style.AppDialog);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.round(Ui.CARD, 24, this));
        int p = Ui.dp(this, 18);
        panel.setPadding(p, Ui.dp(this, 10), p, Ui.dp(this, 14));

        View grip = new View(this);
        grip.setBackground(Ui.round(Ui.grip(), 3, this));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        panel.addView(grip, glp);

        LinearLayout titleRow2 = new LinearLayout(this);
        titleRow2.setOrientation(LinearLayout.HORIZONTAL);
        titleRow2.setGravity(Gravity.CENTER_VERTICAL);
        titleRow2.addView(Ui.label(this, MacroStore.KEYS[slot] + L.s(" 绑哪个连招", " combo"),
                15, Ui.TEXT, true));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dp(this, 12);
        panel.addView(titleRow2, tlp);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        LinearLayout games = new LinearLayout(this);
        games.setOrientation(LinearLayout.HORIZONTAL);
        games.setPadding(0, 0, Ui.dp(this, 10), 0);
        hs.addView(games, new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                HorizontalScrollView.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Ui.dp(this, 12);
        if (MacroStore.GAMES.length > 1) panel.addView(hs, hlp);   /* 只剩一组就不摆一排没用的标签 */

        final ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(true);
        sv.setScrollBarFadeDuration(1500);
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        llp.topMargin = Ui.dp(this, 4);
        panel.addView(sv, llp);

        /* 已经绑过的招决定先开哪一组，没绑过就接着上次翻到的那组 */
        String cur = MacroStore.name(this, pad, slot);
        int first = MacroStore.lastGame(this);
        for (int g = 0; g < MacroStore.GAMES.length; g++) {
            for (String[] it : MacroStore.presetsOf(MacroStore.GAMES[g])) {
                if (it[1].equals(cur)) first = g;
            }
        }

        final TextView[] chips = new TextView[MacroStore.GAMES.length];
        for (int g = 0; g < MacroStore.GAMES.length; g++) {
            final int gi = g;
            TextView c = Ui.chip(this, MacroStore.GAMES[g]);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34));
            clp.rightMargin = Ui.dp(this, 8);
            c.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showGame(sv, list, chips, gi, d, slot); }
            });
            chips[g] = c;
            games.addView(c, clp);
        }
        showGame(sv, list, chips, first, d, slot);

        TextView custom = Ui.label(this, L.s("自定义…", "Custom…"), 14, Ui.ACCENT2, true);
        custom.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        custom.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                d.dismiss();
                macroCustom(slot);
            }
        });
        panel.addView(custom);

        TextView clear = Ui.label(this, L.s("清除这一格", "Clear this slot"), 13, Ui.SUB, false);
        clear.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 2));
        clear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                MacroStore.clear(MapActivity.this, pad, slot);
                refreshMacroRows();
                reportSoon(false);
                d.dismiss();
            }
        });
        panel.addView(clear);

        d.setContentView(panel);
        Probe.track(this, panel, "MapActivity");
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        /* 弹层关掉就把落点清空：留着上一次的坐标，下一次点名字会点到已经不存在的行上 */
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface di) {
                macroPickXy = "";
                pickList = null;
                report(false);
            }
        });
        d.show();
    }

    /** 换一组招，顺手把顶部 chip 的选中态刷掉 */
    private void showGame(ScrollView sv, LinearLayout list, TextView[] chips,
                          int g, final Dialog d, final int slot) {
        MacroStore.setLastGame(this, g);
        for (int i = 0; i < chips.length; i++) {
            if (i == g) {
                chips[i].setTextColor(Ui.pickOnAccent(Ui.ACCENT, Ui.ACCENT2, Ui.ON_ACCENT));
                chips[i].setBackground(Ui.tapAccent(this, 10));
            } else {
                chips[i].setTextColor(Ui.TEXT);
                chips[i].setBackground(Ui.tapRound(Ui.CARD_HI, 9, this));
            }
        }
        list.removeAllViews();
        pickList = list;
        final java.util.List<String[]> presets = MacroStore.presetsOf(MacroStore.GAMES[g]);
        for (final String[] item : presets) {
            View row = macroItem(item[1], item[2], new View.OnClickListener() {
                public void onClick(View v) {
                    MacroStore.set(MapActivity.this, pad, slot, item[1], item[2]);
                    /* 不再存两份左右：要反过来打，按住 R1 触发，触发时整条镜像 */
                    refreshMacroRows();
                    d.dismiss();
                }
            });
            row.setTag(item[1]);
            list.addView(row);
        }
        /* 招多了就让列表自己滚，别把弹层顶出屏幕 */
        ViewGroup.LayoutParams lp = sv.getLayoutParams();
        lp.height = presets.size() > 5
                ? (int) (getResources().getDisplayMetrics().heightPixels * 0.46f)
                : ViewGroup.LayoutParams.WRAP_CONTENT;
        sv.setLayoutParams(lp);
        sv.scrollTo(0, 0);
        /* 弹层里每条招落在哪儿，也只有这一页自己知道：按名字报出来，测试点名字不点坐标常量。
           量之前要等这一层窗布局完，addView 那一刻每一行的宽度还是 0。 */
        measurePick(list);
    }

    /** 等 list 布局完再量一次它里面每一行的中心，写进 macroPick。 */
    private void measurePick(final View list) {
        list.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    public void onGlobalLayout() {
                        list.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        reportPickXy();
                    }
                });
    }

    private void reportPickXy() {
        if (pickList == null) return;
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < pickList.getChildCount(); k++) {
            View row = pickList.getChildAt(k);
            int[] c = centre(row);
            if (c == null) { sb.setLength(0); break; }
            if (k > 0) sb.append(';');
            sb.append(row.getTag()).append(':').append(c[0]).append(',').append(c[1]);
        }
        macroPickXy = sb.toString();
        report(false);
    }

    private View macroItem(String name, String seq, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        r.setClickable(true);
        r.addView(Ui.label(this, name, 15, Ui.TEXT, false));
        r.addView(Ui.label(this, MacroStore.pretty(seq) + "  ·  "
                + String.format(java.util.Locale.US, "%.1fs", MacroStore.totalMs(seq) / 1000.0),
                12, Ui.SUB, false));
        r.setOnClickListener(l);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(r, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        View line = new View(this);
        line.setBackgroundColor(Ui.LINE);
        box.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.5f))));
        return box;
    }

    private void macroCustom(final int slot) {
        final EditText ed = new EditText(this);
        ed.setInputType(InputType.TYPE_CLASS_TEXT);
        ed.setHint(L.s("A|·|@5|A|·|@5|6+A|@5|·", "A|·|@5|A|·|@5|6+A|@5|·"));
        ed.setText(MacroStore.seq(this, pad, slot));
        ed.setSelection(ed.getText().length());
        ed.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));

        AlertDialog custom = new AlertDialog.Builder(this)
                .setTitle(L.s("自定义连招", "Custom combo"))
                .setMessage(L.s("用 | 分帧，一格 = 那一帧的全部按键。A 攻击 B 跳 C 道具 D 换剑，"
                                + "2468 下左右上（向斜 1379）。· 是空帧（这帧没按键），@5 是上一格再延续 5 帧"
                                + "（前面是 · 就是延时 5 帧），+ 同帧一起按。老写法照样认。",
                        "Use | to split frames; each cell is that frame's full state. "
                                + "A attack B jump C item D weapon, 2468 = down/left/right/up. "
                                + "· empty frame, @5 holds 5 more frames, + same frame."))
                .setView(ed)
                .setPositiveButton(L.s("保存", "Save"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        String s = ed.getText().toString().trim();
                        String name = s.length() > 0 ? L.s("自定义", "Custom") : "";
                        MacroStore.set(MapActivity.this, pad, slot, name, s);
                        refreshMacroRows();
                        reportSoon(false);
                    }
                })
                .setNegativeButton(L.s("取消", "Cancel"), null)
                .show();
        Probe.track(this, custom.getWindow().getDecorView(), "MapActivity");
    }
}


