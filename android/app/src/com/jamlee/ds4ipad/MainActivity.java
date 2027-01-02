package com.jamlee.ds4ipad;

import com.jamlee.ds4ipad.core.CardPick;
import com.jamlee.ds4ipad.core.Cards;
import com.jamlee.ds4ipad.core.Proto;
import com.jamlee.ds4ipad.core.SlotPort;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 主界面。
 * 手柄源 = 实体手柄（连上自动出现，失联 N 秒后消失）+ 虚拟手柄（点按钮添加）。
 * 每张卡片可以把「自己」指到 P1–P4 中任一位，互斥；端口与映射按手柄名缓存。
 */
public class MainActivity extends Activity {

    /* 整屏插画背景：把人物图淡淡铺在底下，卡片浮在上面；关掉则用纯渐变 + 顶部横幅 */
    private static final boolean PHOTO_BG = true;

    private Cfg cfg;
    private EditText ipField, portField;
    private LinearLayout padsBox, ipRow, scanBox, bindBox;
    private TextView bindName, bindSub, connBtn;
    private TextView dot, empty, addBtn, backBtn, srcTitle, hintLine;
    /** Which controller is shown as the hero card; the rest collapse to one-line list cards. */
    private String selKey;
    /* 插上就建卡：手柄连上时可能一条事件都不发，只靠事件去建槽会漏掉它 */
    private android.hardware.input.InputManager inputMgr;
    private boolean devListenerOn;
    private final android.hardware.input.InputManager.InputDeviceListener devListener =
            new android.hardware.input.InputManager.InputDeviceListener() {
                public void onInputDeviceAdded(int id) {
                    PadBus.get().adopt(id);
                    lastSig = null;
                    render();
                }

                public void onInputDeviceRemoved(int id) {
                    PadBus.get().release(id);
                    lastSig = null;
                    render();
                }

                public void onInputDeviceChanged(int id) {
                }
            };
    private PullRefresh pull;
    /** 下拉刷新第几次；迟到的收尾拿它和自己那次对号，别把下一次的手势收掉 */
    private int refreshSeq;
    private PadBus.ScanDone scanDoneCb;
    private boolean refreshing;
    private boolean accChecked;
    private TextView accBar;
    private View blackoutView;
    private float savedBrightness = -1f;

    /** 刚点过「恢复」的设备 → 宽限期截止时间。总线还没重新抓到它时，靠这条先按在显示 */
    private final Map<String, Long> pendingUntil = new HashMap<>();
    /** 卡片状态文字，key = "phys:<名>" / "virt:<port>" */
    private final Map<String, TextView> stateViews = new HashMap<>();
    /** 卡片左下角那个「P1 / P空」小按钮：静音时它自己变成 P空，状态位只管在不在线 */
    private final Map<String, TextView> portViews = new HashMap<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private String lastSig = "";
    private boolean alive;
    private boolean pollOn;

    /** Window chrome in the current palette; called before a rebuild to hide the blank frame. */
    private void paintWindow() {
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(Ui.BG));
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
    }

    /* theme index this screen was built with: the picker is its own page now,
       so coming back with a new index means rebuilding everything */
    private int themeShown;

    /* 前台时手柄事件在窗口里，顺手交给同一条总线；后台由无障碍服务接 */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (PadBus.get().onKey(e)) return true;
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        if (PadBus.get().onMotion(e)) return true;
        if (PadBus.get().onTouch(e)) return true;
        return super.dispatchGenericMotionEvent(e);
    }

    /* 触摸板的事件是触摸流，不走 generic motion；先给总线，认下来就不让界面吃到 */
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        if (PadBus.get().onTouch(e)) return true;
        return super.dispatchTouchEvent(e);
    }

    /* 主题同步：哪一头换了皮肤，另一头跟着换。收到远端 key 就落盘+重建界面，
       重建时不再回发（Ui.load 只读本地），不会来回打乒乓 */
    private static MainActivity cur;


    /** iPad 上点了「忘记」：把这台设备的端口绑定、按键映射一起清掉，界面跟着重画 */
    static void onRemoteForgot(final String id) {
        final MainActivity a = cur;
        if (a == null || id == null || id.length() == 0) return;
        a.ui.post(new Runnable() {
            public void run() {
                a.cfg.forget(id);
                a.lastSig = "";
                a.render();
            }
        });
    }

    static void onRemoteTheme(String key) {
        final MainActivity a = cur;
        if (a == null) return;
        final int i = Ui.indexOfKey(key);
        /* 收到的这一刻先记一笔：即使本机已经是这套皮肤、不重建界面，测试也能看见「收到了」 */
        Probe.theme(a, key, i, "ipad-recv");
        if (i < 0) return;
        a.runOnUiThread(new Runnable() {
            public void run() {
                if (i == Ui.index(a)) {
                    /* 本机已经是这套：不重建界面，但状态确实到位了，探针要跟着说一声 */
                    Probe.theme(a, key, i, "ipad");
                    return;
                }
                Ui.setIndex(a, i);
                android.util.Log.i("DSiPad", "theme applied " + key);
                Probe.theme(a, key, i, "ipad");
                a.recreate();
            }
        });
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        /* 主界面钉死竖屏：虚拟手柄那一页是横屏，退出后如果沿用系统方向，
           手里的横持姿态会把列表页也留在横屏，卡片被压掉半屏 */
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        cur = this;
        Ui.load(this);          /* 皮肤：颜色全部由它带进来，必须在任何 Ui.XXX 之前 */
        themeShown = Ui.index(this);
        Probe.theme(this, Ui.THEMES[themeShown].key, themeShown, "start");
        PadBus.get().start(this);
        cfg = new Cfg(this);
        L.init(cfg.lang());
        cfg.dedupeOwners();   /* 历史数据里同一台设备占多槽时先清干净 */
        cfg.setOffId("虚拟手柄", "虚拟手柄", false);   /* 屏幕手柄曾被误写进关闭名单，启动时清一次 */
        /* 「关闭」会把这个 id 钉进关闭名单，原生端从此扫到也不抓——表现就是"插着却扫不到"。
           既然它已经有端口（说明早先被正常接管过），这份关闭记录就是残留，启动时清掉 */
        for (String id : cfg.offIds()) {
            if (cfg.portOf(id) > 0) cfg.setOffId(id, cfg.nameOf(id), false);
        }
        trimVirtual();                   /* 屏幕手柄全机只留一路 */
        /* 服务在后台被拒启动是会抛的：Android 10 上从 cached 进程拉起这一页，
           startService 直接 IllegalStateException，整页跟着崩。总线本来也由启动器拉起过，
           起不来就这一轮不动它，不要因为一个后台服务把首页拆了。 */
        try {
            startService(new Intent(this, BridgeService.class));
        } catch (Exception ignored) {
        }
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        /* 浅色皮肤：状态栏图标要用深色，否则白字白底看不见 */
        /* 深色皮肤要给白色状态栏图标，浅色皮肤反之；横屏整窗全屏，连状态栏一起收掉 */
        Ui.immersive(this);
        Ui.hidePointer(this);

        ScrollView sc = new ScrollView(this);
        sc.setBackground(Ui.background(this));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, Ui.dp(this, 36));
        sc.addView(root);

        /* ---- 装扮：顶部插画横幅 ---- */
        ImageView banner = new ImageView(this);
        banner.setImageResource(R.drawable.banner);
        banner.setScaleType(ImageView.ScaleType.CENTER_CROP);
        banner.setClipToOutline(true);
        banner.setBackground(Ui.round(Ui.CARD, 20, this));
        LinearLayout.LayoutParams bnlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 132));
        bnlp.bottomMargin = Ui.dp(this, 14);
        if (!PHOTO_BG) root.addView(banner, bnlp);

        /* ---- 顶栏 ---- */
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        /* Top bar: a theme-coloured pad emblem on the left, icon-only actions on the right.
           Words in the chrome read as labels rather than controls, so the theme entry is a palette
           icon and the settings entry a gear; both draw themselves in the skin's colours */
        View avatar = Ui.iconButton(this, Ui.ICON_PAD, Ui.ACCENT_SOFT, 0, Ui.ACCENT_CHIP);
        /* Decorative mark: the title beside it already reads DSiPad, so keep it out of the
           accessibility tree instead of announcing an unnamed button */
        avatar.setContentDescription("");
        avatar.setClickable(false);
        avatar.setFocusable(false);
        avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams avl = new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36));
        avl.rightMargin = Ui.dp(this, 10);
        titleRow.addView(avatar, avl);

        TextView name = Ui.label(this, "DSiPad", 26, Ui.TEXT, true);
        name.setShadowLayer(Ui.dp(this, 5), 0, Ui.dp(this, 1),
                Ui.DARK ? 0xCC000000 : 0x99FFFFFF);
        titleRow.addView(name, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        View themeBtn = Ui.iconButton(this, Ui.ICON_PALETTE, Ui.ACCENT_SOFT, 0, Ui.ACCENT_CHIP);
        themeBtn.setContentDescription(L.s("主题", "Theme"));
        themeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new android.content.Intent(MainActivity.this, ThemeActivity.class));
            }
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                Ui.dp(this, 34), Ui.dp(this, 34));
        tlp.leftMargin = Ui.dp(this, 4);
        titleRow.addView(themeBtn, tlp);

        View gear = Ui.iconButton(this, Ui.ICON_GEAR, Ui.CARD, Ui.LINE, Ui.SUB);
        gear.setContentDescription(L.s("设置", "Settings"));
        gear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showSettings(); }
        });
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34));
        sp2.leftMargin = Ui.dp(this, 8);
        titleRow.addView(gear, sp2);
        root.addView(titleRow);

        /* 说明在前，待办在后：先一句「接上手柄就用」告诉人这 App 是干什么的，
           紧跟一条「还差一步」的提示。反过来的话那句待办会当标题被扫过去。 */
        TextView sub = Ui.label(this,
                L.s("接上手柄就用，拔掉自动消失",
                    "Plug a pad in and it just works"),
                12, Ui.SUB, false);
        sub.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
        sub.setShadowLayer(Ui.dp(this, 4), 0, Ui.dp(this, 1),
                Ui.DARK ? 0xCC000000 : 0x99FFFFFF);
        root.addView(sub);

        /* ---- 后台接收：无障碍被清掉时留一条，点它去系统设置 ----
           这一条以前只有「每个版本提示一次」的弹框，同一个构建重装十几次就再也不出声，
           而遥控档、装包、强杀都会把这个开关清掉。开关一没，熄屏和后台两条路都不通，
           界面上却一切正常。挂着的那条按当前状态在 onResume 里亮灭。
           文案只说「要开什么」，不说「后台接收已关闭」——后者像是描述一个已死的功能，
           人会去找怎么"打开后台接收"，而这台设备上根本没有那个开关。 */
        accBar = Ui.label(this,
                L.s("需要开启无障碍接受手柄消息",
                        "Turn on Accessibility to receive pad input"),
                13, Ui.BAD_INK, false);
        accBar.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        accBar.setBackground(Ui.round(Ui.mix(Ui.CARD, Ui.BAD, 0.18), 12, this));
        accBar.setVisibility(View.GONE);
        accBar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception e) {
                    tip(L.s("打不开无障碍设置", "Cannot open Accessibility"),
                            L.s("这条 ROM 上没有响应这个入口，只能手动去「设置 → 无障碍 → 已下载的服务 → DSiPad」。",
                                    "This ROM did not answer the entry; open Settings -> Accessibility -> Downloaded services -> DSiPad by hand."),
                            L.s("知道了", "OK"), null, null);
                }
            }
        });
        LinearLayout.LayoutParams accLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        accLp.topMargin = Ui.dp(this, 4);
        accLp.bottomMargin = Ui.dp(this, 12);
        root.addView(accBar, accLp);

        root.addView(buildNetCard());
        root.addView(spacer(18));

        /* 后台通道状态条已撤掉：现在主用「熄屏」，Activity 常驻前台，不依赖无障碍 */

        /* 「手柄源」这行右端挂一个小开关就够：虚拟手柄全机只有一路，不值得占一整个大按钮 */
        LinearLayout srcRow = new LinearLayout(this);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        srcRow.setGravity(Gravity.CENTER_VERTICAL);
        srcTitle = Ui.label(this, L.s("手柄源", "Controllers"), 15, Ui.TEXT, true);
        srcRow.addView(srcTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        addBtn = Ui.button(this, L.s("＋ 虚拟手柄", "+ On-screen"), false);
        addBtn.setTextSize(12);
        addBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleVirtual(); }
        });
        srcRow.addView(addBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 92), Ui.dp(this, 30)));

        /* 伪熄屏：屏幕刷黑但不锁屏，手柄通道不中断 */
        TextView dimBtn = Ui.button(this, L.s("熄屏", "Dim"), false);
        dimBtn.setTextSize(12);
        dimBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { enterBlackout(); }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 30));
        dlp.leftMargin = Ui.dp(this, 2);
        srcRow.addView(dimBtn, dlp);
        root.addView(srcRow);

        padsBox = new LinearLayout(this);
        padsBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 10);
        root.addView(padsBox, blp);

        empty = Ui.label(this,
                L.s("还没有手柄。接上手柄会自动出现，或点「＋ 虚拟手柄」。",
                    "No controllers yet. Plug one in, or tap “+ On-screen” above."),
                13, Ui.SUB, false);
        empty.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 6));
        root.addView(empty);

        /* Shown only once a card exists: with nothing on the page this line describes controls the
           reader cannot see yet and just crowds the empty state */
        hintLine = Ui.label(this, L.s("点列表换主卡 · 点位号改 P1–P4 · 按住手柄键会亮",
                        "Tap a row to promote · tap the slot chip to move it · keys light up when pressed"),
                11, Ui.DIM, false);
        hintLine.setGravity(Gravity.CENTER);
        hintLine.setLineSpacing(Ui.dp(this, 2), 1f);
        hintLine.setVisibility(View.GONE);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Ui.dp(this, 12);
        hlp.bottomMargin = Ui.dp(this, 8);
        root.addView(hintLine, hlp);

        /* The build, quiet and at the very bottom: the only place on the device that says which
           version is installed, so a bug report can name one. Read from the package rather than a
           constant, otherwise it drifts from the manifest the moment a version is bumped. The FAQ
           sits on the same line: the questions that come back most are about the phone's own
           settings, and a page can be corrected without shipping a build. */
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER);
        TextView ver = Ui.label(this, versionText(), 11, Ui.DIM, false);
        foot.addView(ver);
        TextView gap = Ui.label(this, "  ·  ", 11, Ui.DIM, false);
        foot.addView(gap);
        TextView faq = Ui.label(this, L.s("常见问题", "FAQ"), 11, Ui.ACCENT_INK, false);
        faq.setPadding(Ui.dp(this, 2), 0, Ui.dp(this, 2), 0);
        faq.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    startActivity(new Intent(MainActivity.this, FaqActivity.class));
                } catch (Exception e) {
                    tip(L.s("打不开常见问题", "Cannot open the FAQ"),
                            L.s("地址是 " + com.jamlee.ds4ipad.core.Faq.url(true),
                                    "The address is " + com.jamlee.ds4ipad.core.Faq.url(false)),
                            L.s("知道了", "OK"), null, null);
                }
            }
        });
        foot.addView(faq);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = Ui.dp(this, 10);
        root.addView(foot, vlp);

        pull = new PullRefresh(this, sc);
        pull.setListener(new PullRefresh.Listener() {
            public void onRefresh() { refreshPads(); }
        });
        /* 扫描在总线线程跑完才回来说一声。提示条要挂到这一刻才收：
           松手就收的话，扫描还没开始，人看到的是「拉了一下，什么都没发生」。 */
        PadBus.get().setScanDone(scanDoneCb = new PadBus.ScanDone() {
            public void afterScan() {
                runOnUiThread(new Runnable() {
                    public void run() { settlePull(); }
                });
            }
        });
        if (PHOTO_BG) {
            sc.setBackground(null);
            FrameLayout host = new FrameLayout(this);
            ImageView bgv = new ImageView(this);
            bgv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            /* The artwork is softened to colour fields first: a busy cover (Longzhu's, for one)
               otherwise runs its own lettering and faces straight under the title and body text */
            Bitmap soft = Ui.softenedArt(this, Ui.CUR.bgRes);
            if (soft != null) {
                bgv.setImageBitmap(soft);
                if (bgv.getDrawable() instanceof BitmapDrawable)
                    ((BitmapDrawable) bgv.getDrawable()).setFilterBitmap(true);
            } else {
                bgv.setImageResource(Ui.CUR.bgRes);
            }
            host.addView(bgv, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            /* 上面压一层纱：顶部透一点、越往下越实，保证文字和卡片够清楚。
               浅色皮肤用白纱，深色皮肤用同色系的黑蓝纱，否则白字压在画上没法看 */
            int base = Ui.DARK ? (Ui.BG2 & 0x00FFFFFF) : 0x00FFFFFF;
            int[] veilColors = new int[]{
                    (Ui.VEIL_ALPHA[0] << 24) | base,
                    (Ui.VEIL_ALPHA[1] << 24) | base,
                    (Ui.VEIL_ALPHA[2] << 24) | base};
            View veil = new View(this);
            veil.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, veilColors));
            host.addView(veil, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            host.addView(pull, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            setContentView(host);
        } else {
            setContentView(pull);
        }
        Probe.track(this, "MainActivity");

        sc.setFocusableInTouchMode(true);
        sc.requestFocus();
        getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);

        ipField.setText(cfg.ip());
        portField.setText(String.valueOf(cfg.port()));
        refreshRunBtn();
        refreshAddBtn();
        refreshBound();
        render();
    }

    /** 转发一直是开着的：接上手柄就转发，没有「启动/停止」这个概念 */
    private void refreshRunBtn() { }

    /** {@code v0.3.1}, read from the installed package; the bare prefix when it cannot be read. */
    private String versionText() {
        try {
            android.content.pm.PackageInfo pi =
                    getPackageManager().getPackageInfo(getPackageName(), 0);
            return com.jamlee.ds4ipad.core.VersionTag.text(pi.versionName);
        } catch (Exception e) {
            return com.jamlee.ds4ipad.core.VersionTag.text("");
        }
    }

    /* ===== 后台接收 =====
       Android 只有两条路能拿到手柄：
       1) 窗口焦点（本 Activity 在前台）——一熄屏就没了；
       2) 无障碍服务（全局按键/摇杆通道）——锁屏后唯一还活着的一条。
       所以无障碍一旦被系统清掉，锁屏就必然收不到，必须显式告诉用户。 */
    private void refreshAccBar() {
        if (accBar == null) return;
        boolean on = PadAccessibilityService.isEnabled(this);
        /* 判断结果写下来：提示条按它亮灭，用例拿它和系统设置对一遍，
           两边不一样就说明提示是假信号（该响不响，或者一直响） */
        Probe.acc(this, on);
        accBar.setVisibility(on ? View.GONE : View.VISIBLE);
        if (!on) {
            accBar.setText(L.s("需要开启无障碍接受手柄消息",
                    "Turn on Accessibility to receive pad input"));
        }
    }

    /* ===== 伪熄屏 =====
       AMOLED 上纯黑像素不发光，把整屏刷黑 + 亮度压到底，效果跟关屏差不多，
       但 Activity 一直留在前台，手柄从窗口通道照样进来，不依赖无障碍、不受锁屏策略影响。
       按住两秒退出，避免误触。 */
    private void enterBlackout() {
        if (blackoutView != null) return;
        android.util.Log.i("DSiPad", "blackout on");
        FrameLayout layer = new FrameLayout(this);
        View black = new View(this);
        black.setBackgroundColor(0xFF000000);
        layer.addView(black, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* 底部：一行提示 + 一条长按进度条。纯黑屏上单靠小字太容易错过，
           按住时进度条从 0 涨满，松手即退，不用记秒数 */
        final TextView hint = Ui.label(this, L.s("按住屏幕 2 秒退出", "Hold screen 2s to exit"),
                13, 0x59FFFFFF, false);

        final int barW = Ui.dp(this, 120);
        final int barH = Ui.dp(this, 3);
        FrameLayout barBox = new FrameLayout(this);
        View barBg = new View(this);
        android.graphics.drawable.GradientDrawable gb = new android.graphics.drawable.GradientDrawable();
        gb.setColor(0x24FFFFFF);
        gb.setCornerRadius(barH / 2f);
        barBg.setBackground(gb);
        final View barFill = new View(this);
        android.graphics.drawable.GradientDrawable gf = new android.graphics.drawable.GradientDrawable();
        gf.setColor(0xA6FFFFFF);
        gf.setCornerRadius(barH / 2f);
        barFill.setBackground(gf);
        barBox.addView(barBg, new FrameLayout.LayoutParams(barW, barH));
        barBox.addView(barFill, new FrameLayout.LayoutParams(0, barH));

        LinearLayout tip = new LinearLayout(this);
        tip.setOrientation(LinearLayout.VERTICAL);
        tip.setGravity(Gravity.CENTER_HORIZONTAL);
        tip.addView(hint);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(barW, barH);
        blp2.topMargin = Ui.dp(this, 12);
        tip.addView(barBox, blp2);

        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hlp.bottomMargin = Ui.dp(this, 48);
        layer.addView(tip, hlp);

        layer.setKeepScreenOn(true);
        layer.setClickable(true);
        final long[] downAt = new long[]{0};
        final Runnable ticker = new Runnable() {
            public void run() {
                if (blackoutView == null || downAt[0] == 0) return;
                long held = System.currentTimeMillis() - downAt[0];
                float f = Math.min(1f, held / 2000f);
                android.view.ViewGroup.LayoutParams lp2 = barFill.getLayoutParams();
                lp2.width = (int) (barW * f);
                barFill.setLayoutParams(lp2);
                if (held >= 2000) {
                    hint.setText(L.s("松手退出", "Release to exit"));
                    hint.setTextColor(0xCCFFFFFF);
                }
                if (held < 2100) layer.postDelayed(this, 40);
            }
        };
        layer.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                    downAt[0] = System.currentTimeMillis();
                    hint.setTextColor(0xAAFFFFFF);
                    v.removeCallbacks(ticker);
                    v.post(ticker);
                    return true;
                }
                if (e.getAction() == android.view.MotionEvent.ACTION_UP
                        || e.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                    long held = System.currentTimeMillis() - downAt[0];
                    downAt[0] = 0;
                    v.removeCallbacks(ticker);
                    android.view.ViewGroup.LayoutParams lp2 = barFill.getLayoutParams();
                    lp2.width = 0;
                    barFill.setLayoutParams(lp2);
                    hint.setText(L.s("按住屏幕 2 秒退出", "Hold screen 2s to exit"));
                    hint.setTextColor(0x59FFFFFF);
                    /* 不能在 touch 分发里当场 removeView（framework 会 NPE），推到下一帧 */
                    if (held >= 2000) { v.post(new Runnable() { public void run() { exitBlackout(); } }); }
                    return true;
                }
                return true;
            }
        });

        savedBrightness = getWindow().getAttributes().screenBrightness;
        android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 0.01f;
        getWindow().setAttributes(lp);

        android.view.ViewGroup host = (android.view.ViewGroup) findViewById(android.R.id.content);
        host.addView(layer, new android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        blackoutView = layer;
        /* 状态栏 / 导航栏一起刷黑，否则两头留白边，AMOLED 就白省电了 */
        getWindow().setStatusBarColor(0xFF000000);
        getWindow().setNavigationBarColor(0xFF000000);
        int ui = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
        getWindow().getDecorView().setSystemUiVisibility(ui);
    }

    private void exitBlackout() {
        View v = blackoutView;
        if (v == null) return;
        blackoutView = null;               /* 先清引用，防止重入 */
        try {
            android.view.ViewParent p = v.getParent();
            if (p instanceof android.view.ViewGroup) ((android.view.ViewGroup) p).removeView(v);
        } catch (Throwable ignored) { }
        android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = savedBrightness;
        getWindow().setAttributes(lp);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        Ui.immersive(this);
    }

    /* 横屏全屏靠系统栏标志位，系统在切前台、下拉、拔插之后会把它们放回来，所以焦点每次回到
       窗口都复核一遍；只有「该藏却还露着」才重设，避免和用户主动拉下的通知栏打架 */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || blackoutView != null) return;
        boolean land = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        int curVis = getWindow().getDecorView().getSystemUiVisibility();
        if (com.jamlee.ds4ipad.core.Immersive.needsReapply(land, curVis)) Ui.immersive(this);
    }

    @Override
    public void onBackPressed() {
        if (blackoutView != null) { exitBlackout(); return; }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (cur == this) cur = null;
        /* 总线是单例，留着回调就把这页 Activity 钉在内存里；只撤自己那一个，
           别把下一页刚挂上的回调一起抹掉 */
        PadBus.get().clearScanDone(scanDoneCb);
        try {
            if (inputMgr != null && devListenerOn) {
                inputMgr.unregisterInputDeviceListener(devListener);
                devListenerOn = false;
            }
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        /* 插上/拔掉手柄要立刻反映到列表上：Xbox 这类连线手柄连上时不一定马上发按键，
           只等事件的话界面上就是「插了却没识别到」 */
        try {
            if (inputMgr == null) inputMgr = (android.hardware.input.InputManager)
                    getSystemService(android.content.Context.INPUT_SERVICE);
            if (inputMgr != null && !devListenerOn) {
                inputMgr.registerInputDeviceListener(devListener, ui);
                devListenerOn = true;
            }
        } catch (Exception ignored) {
        }
        /* 设置页换了语言：整个界面重建一遍 */
        if (!cfg.lang().equals(L.mode())) { recreate(); return; }
        /* 回前台就问一次 iPad 当前皮肤：换肤那一下本机若在后台，那条 THEME 就丢了，
           不问的话界面会一直停在旧皮肤上 */
        PadBus.get().requestTheme();
        if (Ui.index(this) != themeShown) {
            /* 先把窗口底色换成新皮肤再重建：否则中间那一帧是旧窗口的空白，看着像黑屏闪一下 */
            Ui.load(this);
            paintWindow();
            recreate();
            return;
        }
        refreshAccBar();
        checkAcc();
        pollOn = true;
        ui.post(pollTask);
        /* 回到前台就算「在用」：自动扫一次，原生端据此放行推送。
           否则守护进程刚重启时 App 明明开着，iPad 却一张卡都不长 */
        ui.postDelayed(new Runnable() {
            public void run() { if (!refreshing) refreshPads(); }
        }, 400);
    }

    /** 无障碍有没有真的挂在系统上：重装 APK、被系统清理都会悄悄失效，
        表现就是「熄屏后手柄没反应」。顶栏那条常驻，这里只在第一次装完弹一次框 */
    private void checkAcc() {
        if (accChecked) return;
        /* 和提示条、探针读同一个判断：三处各写一份查询，迟早会有一处说「开着」另一处说「关着」 */
        boolean on = PadAccessibilityService.isEnabled(this);
        if (on) { accChecked = true; return; }
        /* 同一个版本只提示一次：换主题会重建界面，每次都弹框太烦人 */
        if (askedVer() == verCode()) { accChecked = true; return; }
        getSharedPreferences("dsipad.ui", MODE_PRIVATE).edit()
                .putInt("accAsked", verCode()).apply();
        tip(L.s("需要打开无障碍", "Accessibility needed"),
                L.s("熄屏、切后台时要读手柄，必须打开「设置 → 无障碍 → 已下载的服务 → DSiPad」。\n装新版本后系统会把这个开关清掉，需要重新打开一次。",
                        "To read the pad with the screen off, enable Settings → Accessibility → Downloaded services → DSiPad. Reinstalling clears it."),
                L.s("去打开", "Open"),
                new Runnable() {
                    public void run() {
                        try {
                            startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this,
                                    L.s("请手动到 设置→无障碍 打开 DSiPad", "Open it manually in Settings → Accessibility"),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                },
                L.s("稍后", "Later"));
    }

    private int verCode() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; }
        catch (Exception e) { return 0; }
    }

    private int askedVer() {
        return getSharedPreferences("dsipad.ui", MODE_PRIVATE).getInt("accAsked", -1);
    }

    /** 主题化提示框：系统 AlertDialog 是白底，压在皮肤上很出戏 */
    private android.app.Dialog tip(String title, String msg, String okText,
                                   final Runnable onOk, String cancelText) {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.roundStroke(Ui.CARD, Ui.LINE, 20, this, 1));
        int p = Ui.dp(this, 20);
        box.setPadding(p, p, p, Ui.dp(this, 12));

        box.addView(Ui.label(this, title, 18, Ui.TEXT, true));
        TextView m = Ui.label(this, msg, 14, Ui.SUB, false);
        m.setLineSpacing(Ui.dp(this, 4), 1f);
        m.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 16));
        box.addView(m);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        if (cancelText != null) {
            TextView c = Ui.button(this, cancelText, false);
            c.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { dlg.dismiss(); }
            });
            bar.addView(c, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38)));
        }
        TextView ok = Ui.button(this, okText, true);
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg.dismiss();
                if (onOk != null) onOk.run();
            }
        });
        LinearLayout.LayoutParams okp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38));
        okp.leftMargin = Ui.dp(this, 8);
        bar.addView(ok, okp);
        box.addView(bar);

        dlg.setContentView(box);
        Probe.track(this, box, "MainActivity");
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            dlg.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.84f),
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
        return dlg;
    }

    /** 这里以前会弹「允许后台运行」把人送到电池设置页。
        现在不用了：熄屏走的是伪息屏（App 自己画黑、屏幕不灭），进程不会被 ColorOS 冻掉，
        弹这个框只会让人去改一个用不到的开关。留着这段注释是防哪天有人又想加回来。 */

    @Override
    protected void onPause() {
        ui.removeCallbacks(pollTask);
        super.onPause();
    }

    private final Runnable pollTask = new Runnable() {
        public void run() {
            render();
            if (pollOn) ui.postDelayed(this, 1500);
        }
    };

    private View spacer(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Ui.dp(this, h)));
        return v;
    }

    private View buildNetCard() {
        LinearLayout c = Ui.card(this);
        c.addView(Ui.label(this, L.s("iPad 地址", "iPad address"), 14, Ui.TEXT, true));

        /* 扫描和手填是二选一：先引导扫描，地址栏默认收起来 */
        ipRow = new LinearLayout(this);
        ipRow.setOrientation(LinearLayout.HORIZONTAL);
        ipRow.setPadding(0, Ui.dp(this, 10), 0, 0);

        ipField = field("", InputType.TYPE_CLASS_TEXT);
        ipRow.addView(ipField, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 2f));

        portField = field(String.valueOf(Proto.PORT_DATA), InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f);
        plp.leftMargin = Ui.dp(this, 10);
        ipRow.addView(portField, plp);
        ipRow.setVisibility(View.GONE);
        c.addView(ipRow);

        /* 手填完按它：先 WHOAMI 问一句，问到了才认这台机 */
        TextView conn = Ui.button(this, L.s("连接", "Connect"), false);
        conn.setTextSize(14);
        conn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { connectManual(); }
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        cp.topMargin = Ui.dp(this, 8);
        conn.setVisibility(View.GONE);
        connBtn = conn;
        c.addView(conn, cp);

        /* 手填模式下的退路：不想填了能回到扫描，别把用户关在输入框里 */
        backBtn = Ui.label(this, L.s("← 返回扫描", "← Back to scan"), 12, Ui.SUB, false);
        backBtn.setPadding(0, Ui.dp(this, 10), 0, 0);
        backBtn.setVisibility(View.GONE);
        backBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ipRow.setVisibility(View.GONE);
                connBtn.setVisibility(View.GONE);
                backBtn.setVisibility(View.GONE);
                scanBox.setVisibility(View.VISIBLE);
                ((android.view.inputmethod.InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE))
                        .hideSoftInputFromWindow(ipField.getWindowToken(), 0);
            }
        });
        c.addView(backBtn);

        /* ① 没绑定时只有这一块：扫描 + 手动填写入口 */
        scanBox = new LinearLayout(this);
        scanBox.setOrientation(LinearLayout.VERTICAL);
        TextView scan = Ui.button(this, L.s("扫描局域网里的 iPad", "Scan for iPad"), true);
        scan.setTextSize(14);
        scan.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { scanIpads(); }
        });
        LinearLayout.LayoutParams scp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 42));
        scp.topMargin = Ui.dp(this, 10);
        scanBox.addView(scan, scp);

        TextView manual = Ui.label(this, L.s("手动填写地址", "Enter address manually"), 12, Ui.SUB, false);
        manual.setGravity(Gravity.CENTER);
        manual.setPadding(0, Ui.dp(this, 10), 0, 0);
        manual.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean show = ipRow.getVisibility() != View.VISIBLE;
                ipRow.setVisibility(show ? View.VISIBLE : View.GONE);
                connBtn.setVisibility(show ? View.VISIBLE : View.GONE);
                backBtn.setVisibility(show ? View.VISIBLE : View.GONE);
                scanBox.setVisibility(show ? View.GONE : View.VISIBLE);
                if (show) ipField.requestFocus();
            }
        });
        scanBox.addView(manual);
        c.addView(scanBox);

        /* ② 已绑定：显示这台机的身份，右上角一个「重设」退回扫描界面 */
        bindBox = new LinearLayout(this);
        bindBox.setOrientation(LinearLayout.HORIZONTAL);
        bindBox.setGravity(Gravity.CENTER_VERTICAL);
        bindBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams bbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bbp.topMargin = Ui.dp(this, 10);
        c.addView(bindBox, bbp);

        LinearLayout nameCol = new LinearLayout(this);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        bindName = Ui.label(this, "", 15, Ui.TEXT, true);
        bindSub = Ui.label(this, "", 11, Ui.SUB, false);
        nameCol.addView(bindName);
        nameCol.addView(bindSub);
        bindBox.addView(nameCol, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView reset = Ui.button(this, L.s("重设", "Reset"), false);
        reset.setTextSize(13);
        reset.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { unbind(); }
        });
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(this, 62), Ui.dp(this, 34));
        bindBox.addView(reset, rp);
        return c;
    }

    /** 绑定后：卡片换成「身份 + 重设」，扫描界面收起 */
    private void refreshBound() {
        if (bindBox == null) return;
        String nm = cfg.ipadName();
        boolean bound = nm != null && nm.length() > 0;
        bindBox.setVisibility(bound ? View.VISIBLE : View.GONE);
        scanBox.setVisibility(bound ? View.GONE : View.VISIBLE);
        ipRow.setVisibility(View.GONE);
        connBtn.setVisibility(View.GONE);
        if (backBtn != null) backBtn.setVisibility(View.GONE);
        if (bound) {
            bindName.setText(nm);
            bindSub.setText(L.s("已连接", "Connected"));
        }
    }

    /** 重设：忘掉这台机，退回原始的扫描界面 */
    private void unbind() {
        /* 名字和地址一起清：只清名字的话，发包闸门看到地址还在，包会继续往旧 iPad 走 */
        cfg.setIpadName("");
        cfg.setIp("");
        bindName.setText("");
        refreshBound();
        /* 地址解绑了，原生端立刻停止推送：界面上只剩扫描/手填，就不该再有手柄在往 iPad 走 */
        render();
        if (dot != null) dot.setTextColor(Ui.WARN_INK);
    }

    /** 手填地址后先问一句 WHOAMI，回了才认 */
    private void connectManual() {
        /* 中文输入法下点号打出来是全角「。」，不清掉这一格永远连不上，界面却只会说「没有回应」 */
        String ip = com.jamlee.ds4ipad.core.Addr.ip(ipField.getText().toString());
        int p = com.jamlee.ds4ipad.core.Addr.port(portField.getText().toString(), Proto.PORT_DATA);
        if (ip.length() == 0) {
            Toast.makeText(this, L.s("先填地址", "Enter an address first"), Toast.LENGTH_SHORT).show();
            return;
        }
        if (!ip.equals(ipField.getText().toString().trim())) ipField.setText(ip);
        if (!String.valueOf(p).equals(portField.getText().toString().trim())) portField.setText(String.valueOf(p));
        cfg.setIp(ip);
        cfg.setPort(p);
        final int port = p;
        Toast.makeText(this, L.s("正在连接…", "Connecting…"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                final String nm = askName(ip, port);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (nm == null) {
                            Toast.makeText(MainActivity.this,
                                    L.s("这台 IP 没有回应，确认 iPad 与手机同网、DSiPad 在跑",
                                        "No reply. Check the iPad is on the same Wi-Fi and DSiPad is running"),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        cfg.setIpadName(nm);
                        refreshBound();
                        render();
                    }
                });
            }
        }).start();
    }

    /** 发一个 WHOAMI 并等 HERE 回来，超时返回 null。
        尾随空格不能少：dsipadd 的 d_starts 只认「前缀后面还有东西」，六个字节的 WHOAMI
        会被当成杂包扔掉，扫描和手填都说「没有回应」。 */
    private static String askName(String ip, int port) {
        try (DatagramSocket s = new DatagramSocket()) {
            s.setSoTimeout(1200);
            byte[] q = "WHOAMI ".getBytes("UTF-8");
            s.send(new DatagramPacket(q, q.length, InetAddress.getByName(ip), port));
            byte[] b = new byte[256];
            DatagramPacket p = new DatagramPacket(b, b.length);
            s.receive(p);
            String r = new String(b, 0, p.getLength(), "UTF-8").trim();
            return r.startsWith("HERE") ? r.substring(5).trim() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 本机 Wi-Fi 上的 IPv4，用来推 /24 网段 */
    private static String localIpv4() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> en =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    java.net.InetAddress a = as.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        String h = a.getHostAddress();
                        if (h != null && !h.startsWith("127.")) return h;
                    }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** Last octet of our own address, so the sweep can skip it (it answers STATUS, not HERE); -1 when unknown */
    private static int selfLastOctet() {
        String ip = localIpv4();
        if (ip == null) return -1;
        int dot = ip.lastIndexOf('.');
        if (dot < 0) return -1;
        try {
            return Integer.parseInt(ip.substring(dot + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 按 WHOAMI / HERE 扫网段：254 个 7 字节小包，谁的 9000 上跑着 DSiPad 谁就回名字 */
    private void scanIpads() {
        final String prefix = com.jamlee.ds4ipad.core.Discover.prefix(localIpv4());
        if (prefix == null) {
            Toast.makeText(this, L.s("没拿到本机 IP，先连上 Wi-Fi", "No local IP. Connect to Wi-Fi first."), Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, L.s("正在扫描局域网…", "Scanning your network…"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                final com.jamlee.ds4ipad.core.Discover.Found found = new com.jamlee.ds4ipad.core.Discover.Found();
                try (DatagramSocket s = new DatagramSocket()) {
                    byte[] q = "WHOAMI ".getBytes("UTF-8");
                    /* Paced, not sprayed: 254 packets inside 44 ms ask the stack for 254 ARP
                       lookups at once, the neighbour table fills, and the one packet addressed
                       to the iPad is dropped -- the scan then reports "no reply" every time,
                       whatever the iPad is doing. 4 ms a grid is about a second for the sweep,
                       and the reply window opens after it. */
                    s.setSoTimeout(200);
                    final int lastOctet = selfLastOctet();
                    for (int i = 1; i <= 254; i++) {
                        if (i == lastOctet) continue;   /* our own 9000 answers STATUS, not HERE */
                        try {
                            s.send(new DatagramPacket(q, q.length,
                                    InetAddress.getByName(prefix + i), Proto.PORT_DATA));
                        } catch (Exception ignored) { }
                        try { Thread.sleep(4); } catch (InterruptedException ie) { break; }
                    }
                    byte[] b = new byte[256];
                    long end = System.currentTimeMillis() + 2000;
                    while (System.currentTimeMillis() < end) {
                        try {
                            DatagramPacket p = new DatagramPacket(b, b.length);
                            s.receive(p);
                            String r = new String(p.getData(), 0, p.getLength(), "UTF-8").trim();
                            String nm = com.jamlee.ds4ipad.core.Discover.nameFromReply(r);
                            if (nm == null) continue;
                            found.add(p.getAddress().getHostAddress(), nm);
                        } catch (java.net.SocketTimeoutException te) {
                            /* the window is not over yet; keep waiting */
                        } catch (Exception e) {
                            /* A host with nothing on 9000 answers ICMP unreachable, and receive()
                               throws that instead of timing out. Leaving the loop here would pack
                               up before the iPad's HERE has arrived. */
                            try { Thread.sleep(5); } catch (InterruptedException ie) { break; }
                        }
                    }
                } catch (Exception ignored) { }
                runOnUiThread(new Runnable() {
                    public void run() { showIpChoices(found); }
                });
            }
        }).start();
    }

    private void showIpChoices(final com.jamlee.ds4ipad.core.Discover.Found found) {
        if (found.isEmpty()) {
            Toast.makeText(this, L.s("没有回应：确认 iPad 连着同一个 Wi-Fi、DSiPad 在跑",
                            "No reply: make sure the iPad is on the same Wi-Fi and DSiPad is running"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        final int n = found.ips().size();
        final String[] items = new String[n];
        /* 只给人看设备名，IP 是给程序用的，别摆在界面上 */
        for (int i = 0; i < n; i++) items[i] = found.nameAt(i);
        new AlertDialog.Builder(this, R.style.AppDialog)
                .setTitle(L.s("找到这些设备", "Devices found"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        String ip = found.ips().get(which);
                        ipField.setText(ip);
                        cfg.setIp(ip);
                        cfg.setIpadName(items[which]);   /* 选完就认这一台，界面切到身份卡 */
                        refreshBound();
                        render();
                    }
                })
                .setNegativeButton(L.s("取消", "Cancel"), null)
                .show();
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.SUB);
        e.setTextSize(15);
        e.setInputType(inputType);
        e.setBackground(Ui.round(Ui.CARD_HI, 10, this));
        e.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        e.setSingleLine(true);
        return e;
    }

    /* ---------------- 卡片 ---------------- */

    private static class Entry {
        String id;        /* 设备唯一 id：上线/离线、端口归属、关闭都认它 */
        String name;      /* 显示用 */
        int port;         /* 1..4；关闭的条目为 0 */
        boolean online;
        boolean virt;
        boolean off;      /* 用户显式关闭 */
    }

    private List<Entry> entries() {
        long now = System.currentTimeMillis();
        /* 位号这一路：刚恢复的设备在总线重新抓到之前也要先画出来，否则点完「恢复」卡片会空一拍 */
        List<Cards.Row> owned = new ArrayList<>();
        for (int p = 0; p < 4; p++) {
            String id = cfg.physId(p);
            if (id != null) {
                Long until = pendingUntil.get(id);
                if (until != null && until > now) {
                    owned.add(new Cards.Row(id, cfg.physName(p), p + 1, false));
                }
            }
            if (cfg.virt(p)) {
                owned.add(new Cards.Row("virt:" + (p + 1), "虚拟手柄", p + 1, false));
            }
        }
        /* 直读通道（App 自己收手柄事件）不走原生端上报，这里直接取总线上的槽，
           否则会出现"iPad 上有卡片、手机界面没有" */
        List<Cards.Row> bus = new ArrayList<>();
        for (int i = 0; i < HardwarePad.MAX; i++) {
            HardwarePad.Slot s = PadBus.get().slot(i);
            if (!s.occupied || s.name == null || s.name.length() == 0) continue;
            if (VirtualPadActivity.open.containsKey(i)) continue;
            /* 卡片上的位号跟着用户指的那一路走，不是槽号：手柄插在槽 0、被指到 P3 之后，
               以前卡片还写 P1，点了等于没点 */
            bus.add(new Cards.Row(s.key, s.name,
                    SlotPort.card(i, cfg.portOf(s.key)), false));
        }
        /* 被关掉的手柄也留一条，否则关了以后没地方再打开 */
        Map<String, String> closed = new LinkedHashMap<>();
        for (String id : cfg.offIds()) {
            String n = cfg.nameOf(id);
            if ("虚拟手柄".equals(n)) continue;   /* 屏幕手柄不是实体，不该出现在关闭名单里 */
            if (cfg.portOf(id) > 0) continue;
            closed.put(id, n == null || n.length() == 0 ? id : n);
        }

        List<Entry> l = new ArrayList<>();
        /* A spare right half is still a connected controller: hiding it made the reader think its
           Bluetooth had not come up at all. It is listed, but as half a controller — no port chip,
           no promotion to the drawn card — and after every real card, so it never reads as one of
           the players above it. */
        List<Entry> halves = new ArrayList<>();
        for (Cards.Row r : Cards.compose(owned, bus, closed)) {
            Entry e = new Entry();
            e.id = r.id;
            e.name = r.name;
            e.port = r.port;
            e.off = r.off;
            e.online = !r.off;
            e.virt = r.id != null && r.id.startsWith("virt:");
            if (PadBus.get().isRightHalf(r.id)) halves.add(e);
            else l.add(e);
        }
        l.addAll(halves);
        return l;
    }

    private void render() {
        List<Entry> list = entries();
        if (dot != null) dot.setTextColor(cfg.isBound() ? Ui.GOOD_INK : Ui.WARN_INK);

        StringBuilder sig = new StringBuilder(cfg.signature());
        for (Entry e : list) sig.append(e.name).append('@').append(e.port).append(';');
        /* The 选右 button is drawn from the spare list, which the cards themselves do not show: a
           half released by a pick reappears a sweep later, and without this the button would stay
           gone until something else changed the row */
        for (int id : PadBus.get().spareRights()) sig.append('#').append(id);

        if (!sig.toString().equals(lastSig)) {
            lastSig = sig.toString();
            stateViews.clear();
            portViews.clear();
            padsBox.removeAllViews();
            /* The proposal shows one hero card plus compact rows: the picked controller gets the
               drawn pad, everything else is a single line you can tap to promote. */
            String hero = pickHero(list);
            /* hero first, then the compact rows: the picked controller should not drift down
               just because its slot number happens to be higher than someone else's */
            for (Entry e : list) {
                if (key(e).equals(hero)) padsBox.addView(buildCard(e), cardGap(0, 12));
            }
            for (Entry e : list) {
                if (!key(e).equals(hero)) padsBox.addView(buildListCard(e), cardGap(8, 0));
            }
        }

        for (Entry e : list) {
            TextView st = stateViews.get(key(e));
            if (st == null) continue;
            /* Being listed means it is there: an "online" badge on every card is noise, and the
               virtual pad is already named as such. Only a degraded state earns a word. */
            if (e.off) {
                st.setVisibility(View.VISIBLE);
                st.setText(L.s("已关闭", "Closed"));
                st.setTextColor(Ui.SUB);
            } else if (e.online) {
                st.setVisibility(View.GONE);
                st.setText("");
            } else {
                st.setVisibility(View.VISIBLE);
                st.setText(L.s("离线", "Offline"));
                st.setTextColor(Ui.SUB);
            }
            /* 这一位被置空（P空）时，标签直接写在左下角那个小按钮上 */
            TextView pv = portViews.get(key(e));
            if (pv != null && !e.off) {
                boolean m = cfg.muted(e.port - 1);
                pv.setText(m ? L.s("P空", "P empty") : ("P" + e.port));
                pv.setTextColor(m ? Ui.WARN_CHIP : Ui.ACCENT_CHIP);
            }
        }
        empty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        if (hintLine != null) hintLine.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);
        if (srcTitle != null) {
            srcTitle.setText(list.isEmpty()
                    ? L.s("手柄源", "Controllers")
                    : L.s("手柄源 · ", "Controllers · ") + list.size());
        }
        refreshAddBtn();
    }

    /* The id, not the name: two pads of the same model are both "Wireless Controller", and a name
       key made every one of them equal to the hero, so each drew a big card. */
    private String key(Entry e) {
        return CardPick.key(e.id, e.virt, e.name, e.port);
    }


    /** Keep the user's pick while it still exists, otherwise fall back to the first controller. */
    private String pickHero(List<Entry> list) {
        List<String> keys = new ArrayList<>();
        for (Entry e : list) {
            /* a right Joy-Con half is half a controller: never the drawn card, and never a pick */
            if (PadBus.get().isRightHalf(e.id)) continue;
            keys.add(key(e));
        }
        int i = CardPick.heroIndex(keys, selKey);
        selKey = i < 0 ? null : keys.get(i);
        return selKey;
    }

    /* Cards sat edge to edge, so four of them read as one striped block; 8dp is enough to make each
       row a card again without turning the list into empty space. */
    private LinearLayout.LayoutParams cardGap(int topDp, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topDp);
        lp.bottomMargin = Ui.dp(this, bottomDp);
        return lp;
    }

    /** One compact row: name, a quiet second line, port chip, then battery when the OS reports one. */
    private View buildListCard(final Entry e) {
        LinearLayout c = Ui.card(this);
        c.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11));
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        c.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView nm = Ui.label(this, e.virt ? L.s("虚拟手柄", "On-screen pad") : e.name,
                14, Ui.TEXT, true);
        nm.setSingleLine(true);
        nm.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(nm);

        String sub = e.off ? L.s("已断开", "Disconnected")
                : e.virt ? "" : PadBus.get().isRightHalf(e.id)
                ? L.s("右半 · 等左手柄", "Right half only")
                : L.s("实体手柄", "Physical pad");
        if (!sub.isEmpty()) {
            TextView sb = Ui.label(this, sub, 11, Ui.SUB, false);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.topMargin = Ui.dp(this, 2);
            left.addView(sb, slp);
        }

        if (!e.off && !PadBus.get().isRightHalf(e.id)) {
            boolean mutedHere = cfg.muted(e.port - 1);
            TextView chip = Ui.chip(this, mutedHere ? L.s("P空", "P empty") : ("P" + e.port));
            Ui.mono(chip, true);
            Ui.accentChip(chip, mutedHere, this);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showPortDialog(e); }
            });
            portViews.put(key(e), chip);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 44), Ui.dp(this, 26));
            clp.leftMargin = Ui.dp(this, 8);
            c.addView(chip, clp);
        }

        TextView st = Ui.label(this, "", 11, Ui.SUB, false);
        st.setVisibility(View.GONE);
        stateViews.put(key(e), st);
        c.addView(st);

        /* half a controller: it cannot be promoted to the drawn card */
        if (!PadBus.get().isRightHalf(e.id)) {
            c.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    selKey = key(e);
                    lastSig = null;      /* force a rebuild so the hero card moves up */
                    render();
                }
            });
        }
        return c;
    }

    private View buildCard(final Entry e) {
        LinearLayout c = Ui.card(this);
        c.setPadding(Ui.dp(this, 15), Ui.dp(this, 13), Ui.dp(this, 15), Ui.dp(this, 12));

        /* the pad itself, drawn once: cards are read at a glance, so shape beats another line of text */
        PadMini mini = new PadMini(this);
        mini.bind(e.port - 1);   /* lights the key that is physically held on this slot */
        /* 框图跟着手柄品牌走：Xbox 画 ABXY + 指南键，其余画 ✕○△□ + 触摸板 */
        mini.setDevName(e.virt ? "屏幕手柄" : e.name);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mlp.bottomMargin = Ui.dp(this, 6);
        c.addView(mini, mlp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        String title = e.virt ? L.s("虚拟手柄", "On-screen pad") : e.name;
        TextView t = Ui.label(this, title, 16, Ui.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(t, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView st = Ui.label(this, e.off ? L.s("已关闭", "Closed") : "", 12,
                Ui.SUB, false);
        if (!e.off) st.setVisibility(View.GONE);
        stateViews.put(key(e), st);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = Ui.dp(this, 8);
        head.addView(st, slp);
        c.addView(head);

        /* one quiet line under the name: connection kind first (when the OS tells us), source second */
        if (!e.virt) {
            TextView kind = Ui.label(this, L.s("实体手柄", "Physical pad"), 12, Ui.SUB, false);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            klp.topMargin = Ui.dp(this, 3);
            c.addView(kind, klp);
        }

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(0, Ui.dp(this, 10), 0, 0);

        if (!e.off && !PadBus.get().isRightHalf(e.id)) {
            boolean mutedHere = cfg.muted(e.port - 1);
            TextView chip = Ui.chip(this, mutedHere ? L.s("P空", "P empty") : ("P" + e.port));
            Ui.mono(chip, true); /* P1…P16 位号等宽，切位时不左右跳 */
            Ui.accentChip(chip, mutedHere, this);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showPortDialog(e); }
            });
            portViews.put(key(e), chip);
            foot.addView(chip, new LinearLayout.LayoutParams(Ui.dp(this, 58), Ui.dp(this, 32)));
        }

        /* actions hug the right edge, the port chip stays on the left */
        View spacer = new View(this);
        foot.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        if (e.off) {
            TextView back = Ui.textBtn(this, L.s("恢复", "Restore"), Ui.ACCENT_INK);
            back.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { restore(e.id, e.name); }
            });
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 68), Ui.dp(this, 32));
            olp.leftMargin = Ui.dp(this, 8);
            foot.addView(back, olp);
        } else if (e.virt) {
            /* mapping is per pad and the on-screen pad has its own keys, so it gets 映射 too;
               打开 stays, because that is the only way into the on-screen pad itself */
            TextView mapV = Ui.textBtn(this, L.s("设置", "Settings"), Ui.ACCENT_INK);
            mapV.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    startActivity(new Intent(MainActivity.this, MapActivity.class)
                            .putExtra("pad", e.port - 1));
                }
            });
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 58), Ui.dp(this, 32));
            foot.addView(mapV, vlp);

            TextView open = Ui.textBtn(this, L.s("打开", "Open"), Ui.ACCENT_INK);
            open.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Intent i = new Intent(MainActivity.this, VirtualPadActivity.class);
                    i.putExtra("port", e.port - 1);
                    startActivity(i);
                }
            });
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 68), Ui.dp(this, 32));
            olp.leftMargin = Ui.dp(this, 8);
            foot.addView(open, olp);
        } else {
            /* A Joy-Con slot is the only card that can choose which right half it uses: a merged
               pair can swap one in, and a left half left single by a clear can pick one again. With
               one left and two rights, "the other half" is the user's call, not the sweep's. The
               button only exists while a spare right is present — a list of nothing is not a choice. */
            int joySlot = PadBus.get().slotOf(e.id);
            boolean joyLeft = joySlot >= 0
                    && (PadBus.get().isJoyPair(joySlot) || PadBus.get().isLeftHalf(joySlot));
            if (joyLeft && PadBus.get().spareRights().length > 0) {
                TextView pick = Ui.textBtn(this, L.s("选右", "Right"), Ui.ACCENT_INK);
                pick.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { showRightDialog(e); }
                });
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        Ui.dp(this, 58), Ui.dp(this, 32));
                plp.leftMargin = Ui.dp(this, 6);
                foot.addView(pick, plp);
            }
            /* mapping is per pad, so it belongs on the pad's own card */
            TextView map = Ui.textBtn(this, L.s("设置", "Settings"), Ui.ACCENT_INK);
            map.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    startActivity(new Intent(MainActivity.this, MapActivity.class)
                            .putExtra("pad", e.port - 1));
                }
            });
            LinearLayout.LayoutParams mlp2 = new LinearLayout.LayoutParams(
                    Ui.dp(this, 58), Ui.dp(this, 32));
            mlp2.leftMargin = Ui.dp(this, 6);
            foot.addView(map, mlp2);

            TextView off = Ui.textBtn(this, L.s("关闭", "Close"), Ui.SUB);
            off.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { shutdown(e.id, e.name, e.port); }
            });
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 58), Ui.dp(this, 32));
            olp.leftMargin = Ui.dp(this, 6);
            foot.addView(off, olp);
        }
        c.addView(foot);

        if (!e.off && !e.virt) {   /* 屏幕手柄只有一个、且用下面的开关关，不需要长按 */
            c.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    shutdown(e.id, e.name, e.port);
                    return true;
                }
            });
        }

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = Ui.dp(this, 10);
        c.setLayoutParams(clp);
        return c;
    }

    /* ---------------- 端口分配（互斥） ---------------- */

    private void showPortDialog(final Entry e) {
        final Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.CARD);
        float r = Ui.dp(this, 24);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(bg);
        int pad = Ui.dp(this, 18);
        sheet.setPadding(pad, Ui.dp(this, 10), pad, Ui.dp(this, 16));

        View grip = new View(this);
        grip.setBackground(Ui.round(Ui.grip(), 3, this));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.bottomMargin = Ui.dp(this, 16);
        sheet.addView(grip, glp);

        String who = e.virt ? L.s("虚拟手柄", "On-screen pad")
                : (e.name == null || e.name.length() == 0 ? L.s("空闲", "Free") : e.name);
        sheet.addView(Ui.label(this, L.s("「" + who + "」指到哪一位", "Move " + who + " to"),
                17, Ui.TEXT, true));
        TextView sub = Ui.label(this, L.s("当场生效；每位各存一张映射和连招表，互不影响",
                        "Takes effect now; each slot keeps its own mapping and combos"),
                12, Ui.SUB, false);
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbp.topMargin = Ui.dp(this, 4);
        sbp.bottomMargin = Ui.dp(this, 14);
        sheet.addView(sub, sbp);

        boolean muted = cfg.muted(e.port - 1);
        for (int i = 0; i < 4; i++) {
            String o = cfg.owner(i);
            String note;
            if (cfg.muted(i) || o.isEmpty()) note = L.s("空着", "Free");
            else if ("virt".equals(o)) note = L.s("虚拟手柄", "On-screen pad");
            else note = cfg.nameOf(o.substring(5));

            boolean cur = (e.port == i + 1) && !muted;
            sheet.addView(slotRow(dlg, e, i, "P" + (i + 1), note, cur), slotLp(0));
        }
        sheet.addView(slotRow(dlg, e, 4, L.s("P空", "P—"),
                L.s("这一位不往 iPad 推", "Stop sending this slot"), muted), slotLp(0));

        TextView cancel = Ui.label(this, L.s("取消", "Cancel"), 14, Ui.SUB, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { dlg.dismiss(); }
        });
        sheet.addView(cancel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        dlg.setContentView(sheet);
        Probe.track(this, sheet, "MainActivity");
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            w.setGravity(Gravity.BOTTOM);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.32f);
        }
        dlg.show();
        if (w != null) w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT);
    }

    /**
     * 这对 Joy-Con 用哪一只右手柄。
     *
     * <p>一位玩家只有一只左手柄，右手柄却可能有两只在场；自动配对挑第一只，选过一次之后按
     * 左手柄的稳定 id 记住，重插回来还是这一只。列表里带 id 尾号，两只同名的手柄才分得开。
     */
    private void showRightDialog(final Entry e) {
        final int slot = PadBus.get().slotOf(e.id);
        final int[] ids = PadBus.get().spareRights();
        if (ids.length == 0 || slot < 0) return;
        final Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.CARD);
        float r = Ui.dp(this, 24);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(bg);
        int pad = Ui.dp(this, 18);
        sheet.setPadding(pad, Ui.dp(this, 10), pad, Ui.dp(this, 16));

        View grip = new View(this);
        grip.setBackground(Ui.round(Ui.grip(), 3, this));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.bottomMargin = Ui.dp(this, 16);
        sheet.addView(grip, glp);

        sheet.addView(Ui.label(this, L.s("这对用哪只右手柄", "Which right half"), 17, Ui.TEXT, true));
        TextView sub = Ui.label(this, L.s("选过就记住，下次插回来还是这一只",
                        "Remembered: the same hand next time"), 12, Ui.SUB, false);
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbp.topMargin = Ui.dp(this, 4);
        sbp.bottomMargin = Ui.dp(this, 14);
        sheet.addView(sub, sbp);

        for (final int id : ids) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.round(Ui.CARD_HI, 14, this));
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
            row.setClickable(true);
            row.addView(Ui.label(this, PadBus.get().rightLabel(id), 14, Ui.TEXT, true),
                    new LinearLayout.LayoutParams(0,
                            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    PadBus.get().chooseRight(slot, id);
                    lastSig = null;      /* the card's right half changed: draw it again now */
                    render();
                    dlg.dismiss();
                }
            });
            sheet.addView(row, slotLp(0));
        }

        /* A merged pair clears to a single left half; a single left half clears back to pairing by
           itself, so the same row has to read differently */
        boolean merged = PadBus.get().isJoyPair(slot);
        TextView clear = Ui.label(this, merged
                        ? L.s("清空，回到没选过", "Clear the pick")
                        : L.s("恢复自动配对", "Pair automatically"),
                14, Ui.ACCENT_INK, false);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        clear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                PadBus.get().resetRightChoice(slot);
                lastSig = null;      /* the pair's right half changed: draw it again now */
                render();
                dlg.dismiss();
            }
        });
        sheet.addView(clear, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView cancel = Ui.label(this, L.s("取消", "Cancel"), 14, Ui.SUB, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { dlg.dismiss(); }
        });
        sheet.addView(cancel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        dlg.setContentView(sheet);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            w.setGravity(Gravity.BOTTOM);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.32f);
        }
        dlg.show();
        if (w != null) w.setLayout(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams slotLp(int extra) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(this, 8) + extra;
        return lp;
    }

    /** 面板里的一行：左边位号，中间名字，右边当前标记 */
    private View slotRow(final Dialog dlg, final Entry e, final int which,
                         String badge, String note, boolean cur) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.round(cur ? Ui.mix(Ui.CARD, Ui.ACCENT_SOFT, 0.55) : Ui.CARD_HI, 14, this));
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        row.setClickable(true);

        TextView b = Ui.label(this, badge, 13, cur ? Ui.ACCENT_INK : Ui.SUB, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.round(cur ? Ui.mix(Ui.CARD, Ui.ACCENT, 0.16) : Ui.CARD_HI2, 8, this));
        /* 面板里这一行点哪都是它，所以把位号挂成内容描述：卡片上也写着 P1，光按文字找会
           点回卡片那个方块上；带上前缀之后，测试只认面板里这一行，与屏幕高度无关 */
        b.setContentDescription("slot:" + badge);
        row.addView(b, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 28)));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = Ui.dp(this, 12);
        TextView n = Ui.label(this, note, 14.5f, cur ? Ui.TEXT : Ui.SUB, cur);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        mid.addView(n);
        row.addView(mid, mlp);

        /* 映射入口就在选位这里：每一位的按键与连招都是各存一份的，
           谁要改就在自己那一行点进去，不再在卡片外面另开一个按钮 */
        if (which < 4) {
            TextView mp = Ui.chip(this, L.s("设置", "Settings"));
            mp.setTextSize(11f);
            LinearLayout.LayoutParams mpLp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 52), Ui.dp(this, 26));
            mpLp.rightMargin = Ui.dp(this, 8);
            mp.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dlg.dismiss();
                    startActivity(new Intent(MainActivity.this, MapActivity.class)
                            .putExtra("pad", which));
                }
            });
            row.addView(mp, mpLp);
        }

        TextView mark = Ui.label(this, cur ? "✓" : "›", cur ? 16 : 15,
                cur ? Ui.ACCENT_INK : Ui.DIM, true);
        row.addView(mark);

        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg.dismiss();
                if (which == 4) {
                    if (e.port >= 1) cfg.setMuted(e.port - 1, true);
                    Toast.makeText(MainActivity.this,
                            "P" + e.port + L.s(" 已置空", " set empty"), Toast.LENGTH_SHORT).show();
                    render();
                    return;
                }
                cfg.freePortOf(e.port);
                cfg.setMuted(which, false);
                if (e.virt) {
                    /* 屏幕手柄自己换位：位号挪了，原来那个界面就不能再按老位号发，
                       否则 iPad 上两张卡都写着同一个位号。收掉它，让用户在新位号上重开。 */
                    if (e.port >= 1 && e.port - 1 != which) closeVirtualAt(e.port);
                    for (int p : cfg.virtPorts()) cfg.freePortOf(p);
                    cfg.setOwner(which, "virt");
                } else {
                    /* 这一位现在归屏幕手柄：先让它收摊并说 GONE，再让实体手柄顶上来。
                       不收的话 virtHeld 会把实体手柄一路挡住，而 iPad 上两张卡写着同一个位号。 */
                    if (cfg.virt(which)) removeVirtual(which + 1);
                    cfg.bind(e.id != null ? e.id : e.name, e.name, which + 1);
                }
                render();
            }
        });
        return row;
    }

    /* ---------------- 动作 ---------------- */

    /** 关闭这个手柄：让位 + 记住「关掉」，原生端以后扫到也不会再抓它 */
    private void shutdown(String name, int port) { shutdown(null, name, port); }

    private void shutdown(String id, String name, int port) {
        if ("虚拟手柄".equals(name)) { removeVirtual(port); return; }   /* 屏幕手柄没有"关闭名单"，直接收摊 */
        cfg.freePortOf(port);
        cfg.setOffId(id != null ? id : name, name, true);
        /* 关闭不等于拔线：设备还连着，内核照送按键，槽不撤的话 iPad 上照样能玩。
           先把它从总线上摘掉并说 GONE，别等下一轮扫描 */
        PadBus.get().dropKey(id != null ? id : name);
        Toast.makeText(this, L.zh() ? "已关闭「" + name + "」" : "Closed " + name, Toast.LENGTH_SHORT).show();
        render();
    }

    /** 关掉这一路屏幕手柄：先结束它的界面，再把这个端口让出来 */
    private void removeVirtual(int port) {
        VirtualPadActivity act = VirtualPadActivity.open.get(port - 1);
        if (act != null) act.finish();
        cfg.freePortOf(port);
        cfg.setOff("虚拟手柄", false);      /* 历史上被误写进关闭名单的，顺手清掉 */
        /* 先把这一位放空再说 GONE：onDestroy 会看到「已经不是 virt」而不再重复发，
           界面根本没开着的时候（例如上一轮异常退出）也只有这里能说这一句 */
        PadBus.get().dropPort(port);
        render();
    }

    /** 只关界面，不碰别人的位号：屏幕手柄换位时用 */
    private void closeVirtualAt(int port) {
        VirtualPadActivity act = VirtualPadActivity.open.get(port - 1);
        if (act != null) act.finish();
        cfg.freePortOf(port);
        PadBus.get().dropPort(port);
    }

    /** 恢复：从关闭名单里拿掉，占一个空位 */
    private void restore(String name) { restore(null, name); }

    private void restore(String id, String name) {
        String key = id != null ? id : name;
        cfg.setOffId(key, name, false);
        int free = cfg.freePort();
        if (free > 0) cfg.bind(key, name, free);
        /* 关闭记录刚清掉，总线要等下一轮扫描才重新抓到这台设备。这段空档里卡片先按在显示，
           不然用户点完「恢复」会看到卡片消失一拍，以为没恢复成功又点一次 */
        pendingUntil.put(key, System.currentTimeMillis() + RESTORE_GRACE_MS);
        PadBus.get().rescan();       /* 立刻重扫，不等下一秒 */
        render();
    }

    /** 恢复后等总线回抓的宽限期 */
    private static final long RESTORE_GRACE_MS = 4000;

    /** 屏幕手柄全机只有一路：按钮在「开启 / 关闭」之间切换 */
    private void toggleVirtual() {
        List<Integer> vp = cfg.virtPorts();
        if (!vp.isEmpty()) {
            for (int p : vp) removeVirtual(p);
            refreshAddBtn();
            return;
        }
        /* cfg.freePort() only looks at saved owners. A controller that was just plugged in
           occupies its slot live and never writes an owner, so asking the bus as well keeps
           the on-screen pad from landing on a slot that already has a real one. */
        int free = 0;
        for (int i = 0; i < 4; i++) {
            if (!cfg.owner(i).isEmpty()) continue;
            HardwarePad.Slot sl = PadBus.get().slot(i);
            if (sl.occupied && !VirtualPadActivity.open.containsKey(i)) continue;
            free = i + 1;
            break;
        }
        if (free == 0) {
            Toast.makeText(this, L.s("P1–P4 都已占用", "Slots P1–P4 are all taken"), Toast.LENGTH_SHORT).show();
            return;
        }
        cfg.setOwner(free - 1, "virt");
        render();
        refreshAddBtn();
    }

    /** 历史配置里残留多路虚拟手柄时，只留端口号最小的那一路 */
    private void trimVirtual() {
        List<Integer> vp = cfg.virtPorts();
        for (int i = 1; i < vp.size(); i++) cfg.freePortOf(vp.get(i));
    }

    private void refreshAddBtn() {
        if (addBtn == null) return;
        boolean on = !cfg.virtPorts().isEmpty();
        addBtn.setText(on ? L.s("－ 虚拟手柄", "- On-screen") : L.s("＋ 虚拟手柄", "+ On-screen"));
        addBtn.setTextColor(on ? Ui.SUB : Ui.ACCENT_INK);
    }

    private void showSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    /* ---------------- 刷新 ---------------- */

    /**
     * 下拉刷新：让总线立刻重扫一遍设备，扫完由 afterScan 回来收尾。
     *
     * 这里只负责把「重扫」这件事发出去。列表重建和提示条收起都放到扫描完成之后：
     * 提前收掉，用户看到的就是拉一下没有任何反应——这就是原来那句「松开重新扫描失效」。
     */
    private void refreshPads() {
        refreshing = false;
        final int my = ++refreshSeq;
        if (!PadBus.get().rescan()) {
            settlePull();   /* 总线没跑，没人会回调，就地收尾 */
            return;
        }
        /* 兜底：扫描回调万一没来（总线卡住、回调被别的页面抢走），1.5 秒后照样收。
           宁可早收一点，也不能让「重新扫描手柄…」一直压着——它一压着，之后每一次下拉都被挡掉，
           人看到的就是「松开重新扫描失效」。带的序号是让这一下只收自己那一次：
           连着拉两次时，前一次的兜底到点会正好落在第二次的拖动中间。 */
        if (pull != null) {
            pull.postDelayed(new Runnable() {
                public void run() { settlePull(my); }
            }, 1500);
        }
    }

    /**
     * 扫描结束（或压根扫不成）：绕开签名缓存重建列表，再把提示条收起。
     *
     * render() 平时靠签名缓存跳过重建，下拉要绕开它——这一下是用户明确要求的「重扫」，
     * 不能因为签名没变就什么都不做，否则松手以后界面一动不动，看起来还是没反应。
     */
    private void settlePull() {
        settlePull(refreshSeq);
    }

    /** @param seq 发起这次刷新的序号；不是当前那一次就什么都不做（迟到的兜底/回调） */
    private void settlePull(int seq) {
        if (isDestroyed() || seq != refreshSeq) return;
        lastSig = "";
        render();
        if (pull != null) pull.done();
    }

}




