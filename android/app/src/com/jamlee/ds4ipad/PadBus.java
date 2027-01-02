package com.jamlee.ds4ipad;

import com.jamlee.ds4ipad.core.Proto;
import com.jamlee.ds4ipad.core.Route;

import android.content.Context;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

/**
 * 实体手柄的发送总线：进程级单例，由 BridgeService（前台服务）托管，
 * 所以 App 退到后台、屏幕锁了也照发。
 *
 * 事件从两处进来：Activity 窗口（前台）和无障碍服务（后台），都写进同一个 Slot。
 * 端口就是槽号 0..3，和虚拟手柄、中继三套完全同一份协议。
 */
public class PadBus {

    private static final PadBus I = new PadBus();
    public static PadBus get() { return I; }

    private final HardwarePad.Slot[] slots = new HardwarePad.Slot[HardwarePad.MAX];
    private Context ctx;
    private volatile DatagramSocket sock;
    private volatile InetAddress dst;
    private volatile int udpPort = Proto.PORT_DATA;
    /** 当前 socket 朝着谁发：设置里换了 iPad 地址就靠这两个字段发现 */
    private volatile String dstIp;
    /** 总线线程：非空就是已经起过一条，这也就是「在跑」的唯一判据 */
    private Thread thread;
    private long[] lastName = new long[HardwarePad.MAX];
    /** 每一路上一轮从哪个位号发过：换位时要拿它去放开旧位号，-1 = 还没发过 */
    /* 每一路自己的出站记账：只有报文真的交出去，位号 / 状态 / 时间戳才往前走 */
    private final com.jamlee.ds4ipad.core.PadBook[] books = {
            new com.jamlee.ds4ipad.core.PadBook(), new com.jamlee.ds4ipad.core.PadBook(),
            new com.jamlee.ds4ipad.core.PadBook(), new com.jamlee.ds4ipad.core.PadBook()};
    /* 屏幕手柄正占着哪几路：占着就让出，免得实体手柄与它抢同一个位号 */
    private final boolean[] virtHeld = new boolean[HardwarePad.MAX];
    /* PS / Xbox 键现在是开关（iPad 上开 RA 或退回界面），同一次按下被两条路各送一遍
       就等于开了又立刻关。窗口放到 400ms：正常连按两次不会这么快，重复投递一定在里面。 */
    private final com.jamlee.ds4ipad.core.KeyDeduper modeDedup =
            new com.jamlee.ds4ipad.core.KeyDeduper();
    private final java.util.concurrent.atomic.AtomicLong seq =
            new java.util.concurrent.atomic.AtomicLong();

    /* A pass runs when something changed, not on a fixed 16 ms grid: the input thread sets `dirty`
       and wakes the bus, so a press leaves in the same millisecond instead of waiting for the next
       tick. That wait was the largest fixed cost in the chain — 8 ms on average, 16 ms worst case,
       and invisible in the HUD, which times the link and not this tick. The on-screen pad has
       always sent this way (VirtualPadActivity.startSender); this is the physical pad catching up.

       The two waits live in core/FrameCadence (waitUntil): the gap caps a sweeping stick at 120
       datagrams/s, because the far end samples once per frame and anything above that is airtime
       nobody reads; a lone press still leaves at once, since the gap is measured from the previous
       change-driven pass rather than from the previous pass. */

    private final Object wake = new Object();
    private boolean dirty;               /* guarded by `wake` */
    private boolean urgent;              /* guarded by `wake`: a key changed, do not thin it out */
    private long lastPassMs;             /* when the last pass started, change-driven or not */
    private long lastChangeMs;           /* when the last change-driven pass started */

    /* Every non-frame datagram (MODE, GONE, THEME, TARGET, a macro table) waits here and leaves on the
       bus thread, in enqueue order. Before this each of those callers made its own thread and the
       order two datagrams left in was whatever the scheduler picked: GONE overtaking the frame of the
       card it deletes resurrects that card, and MODE crossing the frame beside it reads on the iPad as
       "pressed it, nothing happened". Frames are computed by the bus pass itself and go out before the
       queue is drained, so a GONE is always last for its port. */
    private final com.jamlee.ds4ipad.core.Outbox outbox = new com.jamlee.ds4ipad.core.Outbox();

    /* Per-key and per-frame logcat lines cost a string concat and a write on the input thread and on
       every frame sent — 120 lines/s while playing. They are worth having while chasing a report and
       worth nothing the rest of the time, so they sit behind this switch. */
    static final boolean TRACE = false;

    /* TRACE only: when the newest input event reached the bus (see kick). A sent frame reports how
       long it waited here, which is the number sending on change exists to move — it used to be one
       tick, 0..16 ms. Measured on the phone because the HUD ping time cannot see it. */
    private volatile long lastEvMs;

    /** The input thread calls this after a slot changed: send it on the next pass, now. */
    private void kick() { kick(false); }

    /**
     * @param fromKey a press, a release or a d-pad edge caused this change; see
     *                {@link com.jamlee.ds4ipad.core.FrameCadence#waitUntil(long, long, boolean, boolean)}
     */
    private void kick(boolean fromKey) {
        synchronized (wake) {
            if (TRACE) lastEvMs = System.currentTimeMillis();
            dirty = true;
            if (fromKey) urgent = true;
            wake.notifyAll();
        }
    }

    /** Wake the bus without claiming a pad change: a control datagram is waiting in the outbox. */
    private void wakeBus() {
        synchronized (wake) { wake.notifyAll(); }
    }

    /** Queue one datagram for the bus thread. Callable from any thread, including the UI one. */
    private void post(String msg, int port) {
        if (msg == null) return;
        outbox.add(msg, port);
        wakeBus();
    }

    private PadBus() {
        for (int i = 0; i < slots.length; i++) slots[i] = HardwarePad.create();
    }

    public HardwarePad.Slot slot(int i) { return slots[i]; }

    /**
     * Is this iPad paired? `Cfg` is only a view over `SharedPreferences` — every getter reads the
     * store, so reusing one instance cannot hand back a stale binding, and `send()` asks this once
     * per slot per pass while a fresh adapter would allocate on each of those.
     */
    private boolean paired() {
        Cfg c = cfg();
        return c != null && c.isBound();
    }

    /** BridgeService 起来时叫一次，幂等 */
    public synchronized void start(Context c) {
        ctx = c.getApplicationContext();
        Cfg cfg = new Cfg(ctx);
        udpPort = cfg.port();
        if (thread != null) return;
        thread = new Thread(new Runnable() {
            public void run() { loop(); }
        }, "pad-bus");
        thread.start();
        startPingResponder();
        startHello();
    }

    /* 报到：iPad 重启后设备表是空的，本机不发数据包它就不知道该往哪台手机发 THEME，
       换肤就永远到不了。5 秒一句 HELLO，iPad 按来源地址登记 IP */
    private void startHello() {
        hello = new com.jamlee.ds4ipad.core.HelloBeacon(udp, android.os.Build.MODEL);
        new Thread(new Runnable() {
            public void run() {
                while (true) {
                    /* Re-push the current target on the same cadence: after an iPad restart the app
                        rebuilds its card table, and without this the hint falls back to RetroArch
                        until the next target change */
                    if (hello.beat(android.os.SystemClock.elapsedRealtime())) {
                        sendTarget(cfg() == null ? "retroarch" : cfg().openTarget());
                    }
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) { }
                }
            }
        }, "pad-hello").start();
    }

    /* iPad 每 0.5 秒往数据口打一发 "PING" 测延迟，就等一句回包。
       以前这活儿是 ds4net 干的，现在转发器不常驻了，得由 App 自己应，
       否则 iPad 上永远显示「延时 —」。 */
    private volatile boolean pingOn;
    /* 回包和收包共用一个 socket：iPad 只会把 THEME <key> 回给问话的那个源端口，
       另起一个 socket 发问，答案就落到没人收的端口上 */
    private volatile DatagramSocket pingSock;

    /** 收到一个包之后要发生什么，与 socket、Activity 无关：测试拿假实现直接驱动这里。 */
    public interface Sink {
        void theme(String key);
        void forget(String id);
    }

    /*
     * 真正往网络上发的唯一出口。socket 与目标地址随时可能被 reaim() 换掉，所以每次现取，
     * 不在外面缓存一份——缓存的那份一换 IP 就朝旧地址发，iPad 上明明在线却一张卡都不长。
     */
    private final com.jamlee.ds4ipad.core.Transport udp =
            new com.jamlee.ds4ipad.core.Transport() {
                public boolean send(String text, int port) {
                    if (text == null) return false;
                    DatagramSocket sk = sock;
                    InetAddress d = dst;
                    if (!Route.bound(sk != null, d != null, paired())) return false;
                    try {
                        byte[] b = text.getBytes("UTF-8");
                        sk.send(new DatagramPacket(b, b.length, d, port));
                        return true;
                    } catch (Exception e) {
                        android.util.Log.w("DSiPad", "send failed: " + e);
                        return false;
                    }
                }
            };

    /** 报到：5 秒一条 HELLO。行为和间隔都在 core 里，这里只给一拍一次的机会。 */
    private com.jamlee.ds4ipad.core.HelloBeacon hello;

    private final Sink sink = new Sink() {
        public void theme(String key) {
            /* iPad 换了皮肤：本机跟着换，不回包（回了会被它当成探针应答） */
            android.util.Log.i("DSiPad", "THEME <- " + key);
            MainActivity.onRemoteTheme(key);
        }
        public void forget(String id) {
            /* iPad 删了这台设备：本机把端口绑定与按键映射一起忘掉 */
            MainActivity.onRemoteForgot(id);
        }
    };

    /**
     * One incoming datagram, decided without a socket: THEME and FORGET become Sink calls, PING and
     * everything else produce a reply line. Returns null when nothing should be sent back.
     */
    public static String onPacket(String txt, Sink sink) {
        String theme = com.jamlee.ds4ipad.core.PadProto.themeOf(txt);
        if (theme != null) { sink.theme(theme); return null; }
        if (txt != null && txt.startsWith("FORGET ")) {
            sink.forget(txt.substring(7).trim());
            return null;
        }
        return com.jamlee.ds4ipad.core.PadProto.reply(txt);
    }

    /** 回到前台先问一次 iPad 当前皮肤：换肤发生时本机要是在后台，那一条就丢了 */
    public void requestTheme() {
        final DatagramSocket s = pingSock;
        final InetAddress d = dst;
        if (s == null || d == null) return;
        /* UDP 发送也要离开主线程：Android 把任何 socket 写都算网络操作 */
        new Thread(new Runnable() {
            public void run() {
                try {
                    byte[] b = Proto.TOK_THEMEQ.getBytes("UTF-8");
                    /* 问 App 层（9009），不是 9000：9000 是守护进程，它不认识 THEME? */
                    s.send(new DatagramPacket(b, b.length, d, com.jamlee.ds4ipad.core.Proto.PORT_APP));
                    android.util.Log.i("DSiPad", "THEME? asked");
                } catch (Throwable t) {
                    android.util.Log.i("DSiPad", "THEME? failed " + t);
                }
            }
        }, "theme-ask").start();
    }

    private void startPingResponder() {
        if (pingOn) return;
        pingOn = true;
        new Thread(new Runnable() {
            public void run() {
                DatagramSocket s = null;
                int boundPort = -1;
                while (pingOn) {
                    try {
                        /* 端口改动后要重新绑：iPad 探针发到新口，老 socket 收不到就成了「延时 —」 */
                        if (s != null && boundPort != udpPort) { try { s.close(); } catch (Throwable ignored) { } s = null; }
                        if (s == null) { s = new DatagramSocket(udpPort); boundPort = udpPort; pingSock = s; }
                        byte[] b = new byte[64];
                        DatagramPacket p = new DatagramPacket(b, b.length);
                        s.receive(p);
                        String txt = new String(b, 0, p.getLength(), "UTF-8");
                        String rep = onPacket(txt, sink);
                        if (rep == null) continue;   /* 这个包不需要回 */
                        byte[] r = rep.getBytes("UTF-8");
                        s.send(new DatagramPacket(r, r.length, p.getAddress(), p.getPort()));
                    } catch (Throwable t) {
                        try { if (s != null) s.close(); } catch (Throwable ignored) { }
                        s = null;
                        pingSock = null;
                        try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
                    }
                }
                pingSock = null;
            }
        }, "pad-ping").start();
    }

    /* ---------------- 事件入口 ---------------- */

    /**
     * A page that steps aside when a pad button is pressed; see {@link com.jamlee.ds4ipad.core.PadDismiss}.
     * One at a time — the pages do not stack.
     */
    public interface Tail {
        void padKey(boolean down, boolean repeat);
        void padGone();
    }

    private volatile Tail tail;

    /** Called by a page that wants to be told about pad button presses and pads going away. */
    public void setTail(Tail t) { tail = t; }

    /** Drop the tail when it is this page's own; a finished page must not keep the bus pointed at it. */
    public void clearTail(Tail t) { if (tail == t) tail = null; }

    private void tellTail(boolean down, boolean repeat) {
        Tail t = tail;
        if (t != null) t.padKey(down, repeat);
    }

    private void tellTailGone() {
        Tail t = tail;
        if (t != null) t.padGone();
    }

    public boolean onKey(KeyEvent e) {
        /* PS / Xbox key (BUTTON_MODE, 110): only toggles the target chooser on the iPad. When
           the sheet is confirmed, the iPad app itself launches the chosen target; this side does
           not send an OPEN. Some ROMs remap it to HOME (3) or ASSIST (219), which are caught
           too. The key is not part of the bitmask: it is an app switch, not a pad button. */
        int kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_BUTTON_MODE || kc == KeyEvent.KEYCODE_HOME
                || kc == KeyEvent.KEYCODE_ASSIST) {
            modeDedup.setWindow(400);
            if (e.getAction() == KeyEvent.ACTION_DOWN
                    && modeDedup.dup(kc, e.getAction(),
                            android.os.SystemClock.elapsedRealtime())) return true;
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                sendMode();
            }
            return true;
        }
        if (HardwarePad.isTouchpad(e.getDeviceId())) return false;
        /* 关掉的手柄还连着：内核照送按键与摇杆，槽却是空的，再来一条就会重新建槽、继续发包 */
        if (!com.jamlee.ds4ipad.core.PadGate.allow(isPadDevice(e.getDeviceId()), closedPad(e.getDeviceId()))) return false;
        /* 同一次按键会从两条路各来一遍：无障碍服务 onKeyEvent + 窗口 dispatchKeyEvent。
           两份都往下发，RetroArch 收到的就是 down/up/down/up 的抖动双击，
           菜单里"确定"点不开（选中瞬间又被取消），连招也会打两遍。
           判定逻辑抽在 core/KeyDeduper，可在 PC 上跑用例 */
        long nowMs = android.os.SystemClock.elapsedRealtime();
        /* 只去重「按下」：抬手事件即使重复也无害（清一个已经清掉的位），
           而被当成重复吞掉就会让手柄图上的键一直亮着，游戏里也一直按着 */
        if (e.getAction() == KeyEvent.ACTION_DOWN
                && dedup.dup(e.getKeyCode(), e.getAction(), nowMs)) return true;

        HardwarePad.Slot s = slotFor(e.getDeviceId());
        if (s == null) return false;
        int port = portOf(s);
        if (TRACE) android.util.Log.i("DSiPad", "hw key dev=" + e.getDeviceId()
                + " code=" + e.getKeyCode() + " act=" + e.getAction());
        /* 映射按这位手柄读：位号就是 Cfg 里存表用的那个下标（映射页拿的也是它）。
           每按一次读一遍，用户存完表立刻生效，不用重启、不用重连 */
        String map = cfg() == null ? s.defMap : cfg().mapFor(port, s.defMap);
        boolean comboOn = cfg() == null || cfg().combo();
        boolean used = HardwarePad.onKey(s, e, port, comboOn, new HardwarePad.OnMacro() {
            public void macro(int port, int slot, boolean flip) { trigger(port, slot, flip); }
        }, map);
        /* The slot just changed: let the bus send it now instead of at the next tick. A key is not
           thinned by the 8 ms gap — that gap is for stick sweeps, and holding a press back is the
           one delay a player feels. */
        if (used) {
            kick(true);
            tellTail(e.getAction() == KeyEvent.ACTION_DOWN, e.getRepeatCount() > 0);
        }
        return used;
    }

    public boolean onMotion(MotionEvent e) {
        /* 只认真正带两个摇杆的手柄设备。
           OPPO 把触摸屏也标成 SOURCE_GAMEPAD，屏幕上的触摸事件会走进来，
           它的 AXIS_X/AXIS_Y 是像素坐标，一经 stick8 就被拉成 ±1，
           表现就是"没碰摇杆，RetroArch 里一直自己往左" */
        int tool = e.getPointerCount() > 0 ? e.getToolType(0) : android.view.MotionEvent.TOOL_TYPE_UNKNOWN;
        if (tool == android.view.MotionEvent.TOOL_TYPE_FINGER
                || tool == android.view.MotionEvent.TOOL_TYPE_STYLUS
                || tool == android.view.MotionEvent.TOOL_TYPE_MOUSE) return false;
        if (HardwarePad.isTouchpad(e.getDeviceId())) return false;
        /* 关掉的手柄还连着：内核照送按键与摇杆，槽却是空的，再来一条就会重新建槽、继续发包 */
        if (!com.jamlee.ds4ipad.core.PadGate.allow(isPadDevice(e.getDeviceId()), closedPad(e.getDeviceId()))) return false;
        HardwarePad.Slot s = slotFor(e.getDeviceId());
        if (s == null) return false;
        int port = portOf(s);
        float band = cfg() == null ? 0f : cfg().deadzoneBand(port);
        boolean assist = cfg() == null || cfg().stickFull();
        boolean used = HardwarePad.onMotion(s, e, band, assist);
        if (used) kick();
        return used;
    }

    /** 触摸板按下/拖动：DS4 的触摸板是独立设备，坐标归一化后写进对应手柄的槽 */
    public boolean onTouch(MotionEvent e) {
        if (!HardwarePad.isTouchpad(e.getDeviceId())) return false;
        if (closedPad(e.getDeviceId())) return false;
        HardwarePad.Slot s = slotForTouchpad(e.getDeviceId());
        if (s == null) return false;
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            s.touching = false;
            kick();
            return true;
        }
        float[] xr = range(e.getDeviceId(), MotionEvent.AXIS_X);
        float[] yr = range(e.getDeviceId(), MotionEvent.AXIS_Y);
        s.tx = frac(e.getX(0), xr);
        s.ty = frac(e.getY(0), yr);
        s.touching = true;
        kick();
        return true;
    }

    private static float frac(float v, float[] r) {
        float span = r[1] - r[0];
        if (span <= 0f) return 0.5f;
        float f = (v - r[0]) / span;
        return f < 0f ? 0f : (f > 1f ? 1f : f);
    }

    private static float[] range(int id, int axis) {
        try {
            android.view.InputDevice d = android.view.InputDevice.getDevice(id);
            if (d != null) {
                android.view.InputDevice.MotionRange mr = d.getMotionRange(axis);
                if (mr != null) return new float[]{mr.getMin(), mr.getMax()};
            }
        } catch (Throwable ignored) { }
        return new float[]{0f, 1f};
    }

    /** 触摸板没有自己的手柄身份，按名字前缀认领最近的那一槽 */
    private HardwarePad.Slot slotForTouchpad(int deviceId) {
        String tp = HardwarePad.nameOf(deviceId);
        for (HardwarePad.Slot s : slots) {
            if (!s.occupied || s.name == null || s.name.length() == 0) continue;
            if (tp.startsWith(s.name) || tp.contains(s.name)) return s;
        }
        for (HardwarePad.Slot s : slots) if (s.occupied) return s;
        return null;
    }

    /* deviceId 是不是手柄：判定在 core/PadKind，触摸屏缺的是「-1..1 的摇杆」而不是「右摇杆」 */
    private final java.util.HashMap<Integer, Boolean> padDev = new java.util.HashMap<Integer, Boolean>();
    private final com.jamlee.ds4ipad.core.KeyDeduper dedup = new com.jamlee.ds4ipad.core.KeyDeduper();

    private boolean isPadDevice(int id) {
        Boolean cached = padDev.get(id);
        if (cached != null) return cached;
        boolean ok = com.jamlee.ds4ipad.core.PadKind.admits(HardwarePad.shapeOf(id));
        padDev.put(id, ok);
        android.util.Log.i("DSiPad", "padDev id=" + id
                + " name=" + HardwarePad.nameOf(id)
                + " ok=" + ok);
        return ok;
    }

    /** 手柄拔了：把槽还回去 */
    public void release(int deviceId) {
        /* Android hands this id to the next device that plugs in, so nothing cached may outlive it. */
        padDev.remove(deviceId);
        synchronized (padKeys) { padKeys.remove(deviceId); }
        HardwarePad.forget(deviceId);
        boolean any = false;
        for (int i = 0; i < slots.length; i++) {
            HardwarePad.Slot s = slots[i];
            if (!s.occupied) continue;
            if (s.peer == deviceId) {
                /* 合并的一半走了：留在位上的这半回到单只，槽位不撤，位号也不动 */
                s.peer = -1;
                s.joyPair = false;
                s.family = com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_L;
                s.name = HardwarePad.nameOf(s.deviceId);
                android.util.Log.i("DSiPad", "joycon split slot=" + i);
                continue;
            }
            if (s.deviceId != deviceId) continue;
            s.occupied = false;
            s.peer = -1;
            s.joyPair = false;
            s.family = com.jamlee.ds4ipad.core.PadKind.Family.OTHER;
            s.defMap = com.jamlee.ds4ipad.core.KeyMap.IDENTITY;
            s.key = "";
            s.name = "";
            s.bits = 0; s.mod = 0; s.hatX = 0; s.hatY = 0;
            s.lx = 0; s.ly = 0; s.rx = 0; s.ry = 0; s.l2 = 0; s.r2 = 0;
            s.full.reset();
            books[i].reset();
            any = true;
        }
        /* A page describing the pad is now describing nothing: tell it to go. Outside the loop so a
           page finishes once, not per slot a device id happened to occupy. */
        if (any) tellTailGone();
    }

    public int used() {
        int n = 0;
        for (HardwarePad.Slot s : slots) if (s.occupied) n++;
        return n;
    }

    /* ---------------- 连招 ---------------- */

    /** 整张帧表打成一个包交给 iPad，由它按本机时钟重放 */
    /**
     * 打这一格的连招。{@code live} 是总线槽号，连招表按卡片上的位号存，所以先换位号再查表：
     * 只按槽号查，把这一路挪到 P3 之后放出来的还是 P1 那张表。
     */
    public void trigger(int live, int slot, boolean flip) {
        if (ctx == null) return;
        if (!Route.bound(sock != null, dst != null, paired())) return;
        int port = shownPort(live, slots[live]);
        if (port == com.jamlee.ds4ipad.core.SlotPort.MUTED) return;
        String seqStr = MacroStore.seq(ctx, port, slot);
        java.util.List<MacroStore.Step> steps = MacroStore.parse(seqStr);
        if (steps.isEmpty()) return;
        int[][] frames = new int[steps.size()][4];
        for (int i = 0; i < steps.size(); i++) {
            MacroStore.Step st = steps.get(i);
            frames[i][0] = st.hatX;
            frames[i][1] = st.hatY;
            frames[i][2] = st.bits;
            frames[i][3] = st.ms + st.gap;
        }
        String pkt = com.jamlee.ds4ipad.core.MacroWire.packet(port, frames, flip);
        if (pkt == null) return;
        /* Send the whole table twice: one lost UDP packet would cut the combo in half on the iPad.
           Both copies sit in the outbox, so they leave back to back on the bus thread in this order
           and nothing else slips between them. Queuing is cheap on the caller: this runs from onKey,
           which is the UI thread, and a socket write there is refused as NetworkOnMainThreadException
           — swallowed by Transport's catch, which looks exactly like "pressed it, nothing happened". */
        post(pkt, udpPort);
        post(pkt, udpPort);
        android.util.Log.i("DSiPad", "padbus macro p" + port + " s" + slot
                + " n" + steps.size() + " flip=" + flip + " queued");
    }

    /* ---------------- 发送 ---------------- */

    /** 手工重扫扫完之后的通知，回调落在总线线程，要用的人自己转回界面线程 */
    public interface ScanDone {
        void afterScan();
    }

    /**
     * 让扫描线程马上照一遍设备，不等下一秒。
     *
     * 只置一个标志，真正的扫描仍在总线线程里跑：slots 是那边的数据结构，
     * 从界面线程直接摸它就会和 send() 打架。
     *
     * @return 总线在跑才会真扫；返回 false 表示这一下不会有人回调 {@link #setScanDone}，
     *         下拉提示条得调用方自己收，否则会永远停在同一句「重新扫描手柄…」
     */
    public boolean rescan() {
        if (thread == null) return false;
        scanNow = true;
        /* The bus now sleeps between changes, so a pull-to-refresh has to wake it: without this the
           banner behind the finger would wait for the next 150 ms housekeeping pass. */
        kick();
        return true;
    }

    /** 只在手工重扫之后回调，每秒一次的例行扫描不叫人 */
    public void setScanDone(ScanDone cb) {
        scanDone = cb;
    }

    /**
     * 撤掉回调，但只撤自己那一个。
     *
     * 直接置 null 会踩到这样一个顺序：上一页正在销毁、下一页已经挂好回调，
     * 晚一步的销毁把新回调抹掉，之后的下拉就再也等不到「扫完」，提示条永远停在
     * 「重新扫描手柄…」——看着就是下拉失效，而且只在页面来回切的时候出现。
     */
    public void clearScanDone(ScanDone cb) {
        if (scanDone == cb) scanDone = null;
    }

    private volatile boolean scanNow;
    private volatile ScanDone scanDone;

    private void loop() {
        long lastTick = 0;
        long lastScan = 0;
        while (true) {
            long t0 = System.currentTimeMillis();
            lastPassMs = t0;
            if (sock == null && ctx != null) open();
            /* 每秒照一遍系统里插着的设备：插上就占槽，拔掉就还槽。
               这样即使一直没人按键，iPad 上也一直挂着这张卡，不会「锁屏一会儿就没了」。
               下拉刷新会把 scanNow 置上，那一轮立刻重扫，不用等这 1 秒。 */
            boolean asked = scanNow;
            if (asked || t0 - lastScan > 1000) {
                scanNow = false;
                lastScan = t0;
                syncDevices();
                reaim();
                /* 扫完才叫人：下拉刷新就是靠这一下把提示条收起来的，
                   早一步收就等于松手后什么反应都没有 */
                ScanDone cb = scanDone;
                if (asked && cb != null) cb.afterScan();
            }
            if (sock != null) {
                for (int i = 0; i < slots.length; i++) send(i);
            }
            /* Frames first, then the queue: a GONE always leaves after the frame of the card it
               deletes, which is the order that cannot resurrect it. */
            flush();
            if (t0 - lastTick > 5000) {
                lastTick = t0;
                android.util.Log.i("DSiPad", "padbus tick used=" + used()
                        + " sock=" + (sock != null)
                        + " acc=" + (PadAccessibilityService.lastEventMs() == 0 ? -1
                            : (System.currentTimeMillis() - PadAccessibilityService.lastEventMs()) / 1000)
                        + "s key0=[" + books[0].sentState() + "]");
            }
            /* Sleep until a change lands or the next housekeeping pass is due. A change wakes this at
               once; the gap is measured from the previous change-driven pass, so a lone press goes out
               at once and only a burst is thinned to MIN_GAP_MS. Measuring from the last pass instead
               would hold every press back by up to the gap, which a housekeeping pass alone can fill. */
            synchronized (wake) {
                while (true) {
                    if (dirty && urgent) break;      /* a key changed: no thinning, send it now */
                    long target;
                    if (dirty) {
                        target = com.jamlee.ds4ipad.core.FrameCadence.waitUntil(
                                lastChangeMs, lastPassMs, true, false);
                    } else if (!outbox.isEmpty()) {
                        break;                           /* a control datagram is waiting */
                    } else {
                        target = com.jamlee.ds4ipad.core.FrameCadence.waitUntil(
                                lastChangeMs, lastPassMs, false, false);
                    }
                    long left = target - System.currentTimeMillis();
                    if (left <= 0) break;
                    try { wake.wait(left); } catch (InterruptedException ignored) { }
                }
                if (dirty) { lastChangeMs = System.currentTimeMillis(); urgent = false; }
                dirty = false;
            }
        }
        /* No stop path: this thread lives as long as the process, so there is nothing to tidy up here.
           `close()` still runs when the address or the port changes, and that is the only moment the
           socket has to be rebuilt. */
    }

    /**
     * 设置里换了 iPad 地址（重扫绑到另一台、或者 iPad 换了 IP 再扫一次）就换 socket。
     * 以前只在启动时 open 一次，旧 socket 会一直朝老地址发：iPad 上明明在线，界面却一张卡都不长。
     */
    private void reaim() {
        if (ctx == null) return;
        Cfg c = new Cfg(ctx);
        String ip = c.ip();
        int port = c.port();
        if (sock == null) return;
        if (ip.equals(dstIp) && port == udpPort) return;
        android.util.Log.i("DSiPad", "padbus reaim " + dstIp + ":" + udpPort + " -> " + ip + ":" + port);
        close();
    }

    /** 把系统当前的实体手柄同步到槽位表：不靠按键事件，光插着也算在线 */
    private void syncDevices() {
        if (ctx == null) return;
        try {
            android.hardware.input.InputManager im = (android.hardware.input.InputManager)
                    ctx.getSystemService(Context.INPUT_SERVICE);
            if (im == null) return;
            int[] ids = im.getInputDeviceIds();
            java.util.HashSet<Integer> alive = new java.util.HashSet<Integer>();
            Cfg cfg = new Cfg(ctx);
            for (int id : ids) {
                android.view.InputDevice d = im.getInputDevice(id);
                if (d == null) {
                    if (id == 84) android.util.Log.i("DSiPad", "scan null dev=84");
                    continue;
                }
                int src = d.getSources();
                if ((src & (android.view.InputDevice.SOURCE_GAMEPAD
                        | android.view.InputDevice.SOURCE_JOYSTICK)) == 0) {
                    if (id == 84) android.util.Log.i("DSiPad", "scan drop src id=84 src=0x" + Integer.toHexString(src));
                    continue;
                }
                if (HardwarePad.isTouchpad(id)) continue;
                String nm = d.getName();
                if (nm == null || nm.length() == 0) continue;
                /* OPPO 把耳机按键、触摸屏、电源键也标成 GAMEPAD 源；判定在 core/PadKind：
                   真手柄至少有「-1..1 的一根摇杆」，触摸屏的 X 轴是像素 */
                if (!com.jamlee.ds4ipad.core.PadKind.admits(HardwarePad.shapeOf(id))) continue;
                /* 稳定身份：这一句同时把老数据里按 int 设备号存的记录搬到稳定名下 */
                String key = keyOf(id);
                if (cfg.isOffId(key, nm)) continue;   /* 卡片上点过「关闭」的，别再冒出来 */
                alive.add(id);
            }
            for (Integer id : alive) slotFor(id);
            mergeHalves();
            java.util.ArrayList<Integer> gone = new java.util.ArrayList<Integer>();
            for (HardwarePad.Slot s : slots) {
                if (!s.occupied) continue;
                /* A pad the app reads over BLE has no InputManager entry to be found in: the sweep
                   would free its slot every second, and the pad would blink out of the board. */
                if (s.ble) continue;
                /* 合并后的槽记着两个设备号：缺了哪一半就按哪一半释放，槽本身留给留下的那半 */
                if (!alive.contains(s.deviceId)) gone.add(s.deviceId);
                else if (s.peer >= 0 && !alive.contains(s.peer)) gone.add(s.peer);
            }
            for (Integer id : gone) release(id);
        } catch (Throwable t) { android.util.Log.i("DSiPad", "scan err " + t); }
    }

    private void open() {
        try {
            Cfg c = new Cfg(ctx);
            dst = InetAddress.getByName(c.ip());
            udpPort = c.port();
            dstIp = c.ip();
            sock = new DatagramSocket();
            android.util.Log.i("DSiPad", "padbus " + c.ip() + ":" + udpPort
                    + " local=" + sock.getLocalPort());
        } catch (Exception e) {
            sock = null;
            android.util.Log.w("DSiPad", "padbus open failed: " + e);
        }
    }

    private void close() {
        DatagramSocket s = sock;
        sock = null;
        if (s != null) try { s.close(); } catch (Exception ignored) { }
    }

    /** 主题同步：把皮肤 key 发给 iPad，它照着换同一套。
        走 9009 —— iPad 界面自己的监听口，绕过只镜像手柄帧的守护进程。
        进队列，由总线线程发；调用方可能在主线程，那儿不许碰 socket */
    public void sendTheme(final String key) {
        if (key == null) return;
        post(Proto.TOK_THEME + key, Proto.PORT_APP);
        android.util.Log.i("DSiPad", "theme -> ipad " + key);
    }

    /** Mirror the chosen MODE-key target to the iPad app (9009), so its card hint and guide
        label follow the selection instead of a fixed RetroArch. Goes to the app port, not the
        daemon: this is UI state, the daemon does not render it. */
    public void sendTarget(final String target) {
        if (target == null) return;
        post(Proto.TOK_TARGET + target, Proto.PORT_APP);
        android.util.Log.i("DSiPad", "target -> ipad " + target);
    }

    /** Send the MODE-key edge to the daemon (9000). It decides: a target app in front returns
        to the board; otherwise it mirrors the MODE to the app so the chooser toggles. */
    public void sendMode() {
        post(Proto.TOK_MODE, Proto.PORT_DATA);
    }

    /**
     * Send everything the outbox holds, in enqueue order, on the bus thread.
     *
     * <p>A failed GONE is the one message whose loss is permanent: the card stays on the iPad forever
     * and keeps its port. It is handed back to the slot that owned the port so the next pass retries,
     * which is what the per-thread sender did inline before the queue existed.
     */
    private void flush() {
        while (true) {
            String m;
            int to;
            /* Peek and remove under one lock: a producer on the UI thread may add while this runs,
               and when the queue is full add() drops the oldest entry (the head this loop is about
               to send), so a peek outside the lock could pair with a remove that takes the next. */
            synchronized (outbox) {
                if (outbox.isEmpty()) break;
                m = outbox.peekMessage();
                to = outbox.peekPort();
                outbox.remove();
            }
            if (m == null) continue;
            if (udp.send(m, to)) continue;
            android.util.Log.w("DSiPad", "padbus queue drop " + m);
            int gone = com.jamlee.ds4ipad.core.PadFrame.gonePort(m);
            if (gone < 0) continue;
            for (com.jamlee.ds4ipad.core.PadBook b : books) {
                if (b.wire() == gone) b.abandon(gone);
            }
        }
    }

    private void send(int slot) {
        HardwarePad.Slot s = slots[slot];
        if (!s.occupied || ctx == null) return;
        DatagramSocket sk = sock;
        InetAddress d = dst;
        if (!Route.bound(sk != null, d != null, paired())) return;
        /* 屏幕虚拟手柄占着这个端口时让出来，免得两份包互相顶 */
        if (virtHeld[slot]) return;
        /* 卡片上写的那个位号才是包里的位号；P空 就一条都不发 */
        int port = shownPort(slot, s);
        long now = System.currentTimeMillis();
        String state = com.jamlee.ds4ipad.core.PadState.of(
                s.bits, s.lx, s.ly, s.rx, s.ry, s.l2, s.r2, s.hatX, s.hatY);

        /* 这一拍发哪几条由 core 里的规则给出，顺序也在里面：换位时先放旧位号，再发新帧。
           以前这段判断长在这里，只有插着手柄、iPad 在线才走得到，于是「旧位号没放掉」和
           「P空 挡不住帧」两个缺陷只能靠看卡片颜色发现——卡片是绿的照样错。

           记账也搬进了 core（PadBook）：每发一条就把 Transport 的返回值报回去，只有真的交出去
           报文才算数。以前是「先推进 lastWire 再发、返回值不要」，一次发送失败就永久丢一句
           GONE，旧位号在 iPad 上那只假手柄再也不走，后来的手柄占了同位号就被它接住。 */
        com.jamlee.ds4ipad.core.PadBook book = books[slot];
        boolean sentFrame = false;
        for (String msg : book.plan(port, state, now, seq.get())) {
            boolean ok = udp.send(msg, udpPort);
            book.accept(msg, ok, port, state, now);
            if (msg.startsWith(com.jamlee.ds4ipad.core.PadFrame.TOK)) {
                seq.getAndIncrement();
                sentFrame = true;
            }
            if (!ok) android.util.Log.w("DSiPad", "padbus drop " + msg);
        }
        /* P空、或这一拍还没到补帧点：只有报文列表为空时才走到这里，名字与时间戳也不该动 */
        if (!sentFrame) return;

        /* 名字与稳定 id 每 5 秒补一次：iPad 重启后也能自己长出来，卡片也不会换口就重建 */
        if (now - lastName[slot] > 5000) {
            String nm = com.jamlee.ds4ipad.core.PadState.label(s.name);
            String id = com.jamlee.ds4ipad.core.PadState.stableId(s.name, s.key);
            udp.send(com.jamlee.ds4ipad.core.Proto.TOK_NAME + port + " K " + nm, udpPort);
            udp.send(com.jamlee.ds4ipad.core.Proto.TOK_ID + port + " K " + id, udpPort);
            lastName[slot] = now;
        }

        if (TRACE && !state.equals(book.sentState())) android.util.Log.i("DSiPad", "padbus tx " + port + " "
                + System.identityHashCode(s) + " " + state
                + " lag=" + Math.max(0, now - lastEvMs) + "ms");
    }

    /**
     * 这一路现在从哪个位号发：卡片上那个字（{@code P1..P4}）就是答案，还没指过的跟着槽号走，
     * {@code P空} 返回 {@link com.jamlee.ds4ipad.core.SlotPort#MUTED}。
     */
    private int shownPort(int slot, HardwarePad.Slot s) {
        Cfg c = cfg();
        int own = c == null || s.key.isEmpty() ? 0 : c.portOf(s.key);
        int shown = com.jamlee.ds4ipad.core.SlotPort.card(slot, own);
        boolean muted = c != null && c.muted(shown - 1);
        return com.jamlee.ds4ipad.core.SlotPort.wire(slot, own, muted);
    }

    /** 屏幕手柄开了就让它独占这一路，关了才轮到实体手柄发。 */
    public void setVirtHeld(int slot, boolean on) {
        if (slot >= 0 && slot < virtHeld.length) virtHeld[slot] = on;
    }

    /**
     * 主动放弃一个位号（1 起），屏幕手柄关掉或被接手时用。
     *
     * 平时只有 send() 换位时才会说 GONE；关屏幕手柄走的是另一条路，没人经过 send()，
     * 不说这一句 iPad 上就留一张永远离线的卡，位号还被当着。
     */
    public void dropPort(final int port) {
        if (port < 1 || port > com.jamlee.ds4ipad.core.Owners.MAXP) return;
        /* Queued, not threaded: this call comes from the UI (releasing the on-screen pad, changing a
           port number), where a socket write is refused as NetworkOnMainThreadException and the GONE
           never leaves — the iPad then keeps a card that is forever offline. A failed send is caught
           in flush() and handed back to the slot that owned the port. */
        post(com.jamlee.ds4ipad.core.PadFrame.gone(port - 1), udpPort);
        android.util.Log.i("DSiPad", "padbus gone " + (port - 1) + " queued");
    }

    /**
     * 关掉卡片上的这只手柄，把它的槽还回去（连 GONE 一起说）。
     *
     * 关闭不等于拔线：内核还照常送它的按键与摇杆，扫设备表也不会把它从表里拿掉，
     * 所以只靠扫描那一侧跳过是不够的——按键路径会自己把槽再建出来，iPad 上就继续能玩。
     * 这里按稳定 id 找到槽，走和拔线同一条释放路。
     */
    public void dropKey(String key) {
        if (key == null || key.length() == 0) return;
        for (HardwarePad.Slot s : slots) {
            if (!s.occupied || s.ble) continue;
            /* 稳定 id 认这一只；老调用点只给名字时按名字兜底，不然关掉的那只手柄槽还在 */
            if (com.jamlee.ds4ipad.core.PadClose.matches(key, s.key, s.name)) release(s.deviceId);
        }
    }

    /**
     * 卡片上点过「关闭」的设备：按键、摇杆、触摸板一律不进槽。
     *
     * @param deviceId Android 的设备号；它的稳定 id 由 keyOf 算，与关闭名单里存的是同一把
     */
    private boolean closedPad(int deviceId) {
        Cfg c = cfg();
        if (c == null) return false;
        return c.isOffId(keyOf(deviceId), HardwarePad.nameOf(deviceId));
    }

    /** Whether the kernel still has this device: the only question that tells a merged half from a gone one. */
    private static boolean present(int deviceId) {
        if (deviceId < 0) return false;
        try {
            return android.view.InputDevice.getDevice(deviceId) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * The table this port starts from before anyone maps it.
     *
     * <p>The mapping page reads it so the twelve cells show what the pad is actually sending; an
     * empty port (no pad attached, or the on-screen pad) has no model and gets identity.
     */
    public String defaultMapOf(int port) {
        HardwarePad.Slot s = slot(port);
        return s == null ? com.jamlee.ds4ipad.core.KeyMap.IDENTITY : s.defMap;
    }

    /* ---------------- 自读 BLE 手柄 ---------------- */

    /** Device ids for BLE slots count down from -2; InputManager only ever hands out ids from 0. */
    private int bleNext = -2;

    /**
     * 给一支自己读的 BLE 手柄占一个槽。
     *
     * <p>这类手柄在 Android 里根本没有 InputDevice，所以槽位上写一个用不到的负数设备号，
     * 身份仍然用稳定 id（这里就是手柄的蓝牙地址），端口与映射表和原来一样按身份存。
     *
     * @return 分到的槽，四支都占满时返回 null
     */
    public HardwarePad.Slot attachBle(String key, String name,
                                      com.jamlee.ds4ipad.core.PadKind.Family family) {
        for (HardwarePad.Slot s : slots) {
            if (s.occupied && s.ble && key.equals(s.key)) return s;
        }
        boolean[] used = new boolean[slots.length];
        String[] owner = new String[slots.length];
        for (int i = 0; i < slots.length; i++) {
            used[i] = slots[i].occupied;
            Cfg cf = cfg();
            owner[i] = cf == null ? "" : cf.owner(i);
        }
        int i = com.jamlee.ds4ipad.core.PortPick.pick(used, owner,
                com.jamlee.ds4ipad.core.Owners.PHYS + key);
        if (i < 0) return null;
        HardwarePad.Slot s = slots[i];
        s.occupied = true;
        s.ble = true;
        s.deviceId = bleNext--;
        s.peer = -1;
        s.family = family;
        /* The BLE decoder already speaks the wire's face layout, so nothing is exchanged here. */
        s.defMap = com.jamlee.ds4ipad.core.KeyMap.IDENTITY;
        s.key = key;
        s.name = name;
        s.bits = 0; s.mod = 0; s.hatX = 0; s.hatY = 0;
        s.lx = 0; s.ly = 0; s.rx = 0; s.ry = 0; s.l2 = 0; s.r2 = 0;
        s.full.reset();
        books[i].reset();
        s.lastMs = System.currentTimeMillis();
        android.util.Log.i("DSiPad", "ble attach key=" + key + " name=" + name
                + " family=" + family + " slot=" + i);
        kick();
        return s;
    }

    /** 这一格当前生效的映射表：用户存过的优先，否则型号默认。 */
    public String mapOf(int port) {
        HardwarePad.Slot s = slot(port);
        if (s == null) return com.jamlee.ds4ipad.core.KeyMap.IDENTITY;
        Cfg cf = cfg();
        return cf == null ? s.defMap : cf.mapFor(port, s.defMap);
    }

    /** One BLE stick channel, banded and (when on) lifted exactly like the input-stack path. */
    private static float stickBle(HardwarePad.Slot s, int channel, float v, float band, boolean assist) {
        float out = com.jamlee.ds4ipad.core.StickMath.deadzone(
                com.jamlee.ds4ipad.core.StickMath.clampUnit(v), band);
        return assist ? s.full.apply(channel, out) : out;
    }

    /**
     * 把自读 BLE 手柄的一帧写进槽位。
     *
     * <p>实体手柄的位图早在 onKey 里按映射表换过位置；BLE 这条路上没有按键事件，所以在这里换。
     * 松开也必须走同一张表，否则改过映射的键按下去在位图上，松手清不到它。
     */
    public void frameBle(HardwarePad.Slot s, int rawBits, int hatX, int hatY,
                         float lx, float ly, float rx, float ry) {
        if (s == null || !s.occupied) return;
        int port = shownPort(indexOf(s), s);
        String csv = mapOf(port);
        int mapped = 0;
        for (int bit = 0; bit < 12; bit++) {
            if ((rawBits & (1 << bit)) == 0) continue;
            int to = com.jamlee.ds4ipad.core.KeyMap.target(csv, bit);
            if (to >= 0 && to < 12) mapped |= 1 << to;
        }
        s.bits = mapped;
        s.hatX = hatX;
        s.hatY = hatY;
        /* The same band the MotionEvent path applies (see onMotion): a pad read over BLE must not
           drift where a pad read through the input stack sits still, and the band belongs to the
           port, so the two paths have to agree on it. The full-scale assist agrees the same way. */
        float band = cfg() == null ? 0f : cfg().deadzoneBand(port);
        boolean assist = cfg() == null || cfg().stickFull();
        s.lx = stickBle(s, com.jamlee.ds4ipad.core.StickFull.LX, lx, band, assist);
        s.ly = stickBle(s, com.jamlee.ds4ipad.core.StickFull.LY, ly, band, assist);
        s.rx = stickBle(s, com.jamlee.ds4ipad.core.StickFull.RX, rx, band, assist);
        s.ry = stickBle(s, com.jamlee.ds4ipad.core.StickFull.RY, ry, band, assist);
        s.lastMs = System.currentTimeMillis();
        kick();
    }

    /** BLE 手柄断开：还槽、清表、通知描述它的页面退出去。 */
    public void detachBle(HardwarePad.Slot s) {
        if (s == null || !s.occupied) return;
        int i = indexOf(s);
        boolean any = false;
        for (int k = 0; k < slots.length; k++) {
            if (slots[k] != s) continue;
            android.util.Log.i("DSiPad", "ble detach slot=" + k + " key=" + s.key);
            s.occupied = false;
            s.ble = false;
            s.deviceId = -1;
            s.peer = -1;
            s.family = com.jamlee.ds4ipad.core.PadKind.Family.OTHER;
            s.defMap = com.jamlee.ds4ipad.core.KeyMap.IDENTITY;
            s.key = "";
            s.name = "";
            s.bits = 0; s.mod = 0; s.hatX = 0; s.hatY = 0;
            s.lx = 0; s.ly = 0; s.rx = 0; s.ry = 0;
            s.full.reset();
            books[k].reset();
            any = true;
        }
        if (any) tellTailGone();
    }

    private int indexOf(HardwarePad.Slot s) {
        for (int i = 0; i < slots.length; i++) if (slots[i] == s) return i;
        return 0;
    }

    private HardwarePad.Slot slotFor(int deviceId) {
        for (HardwarePad.Slot s : slots) {
            if (s.occupied && !s.ble && (s.deviceId == deviceId || s.peer == deviceId)) return s;
        }
        /* 别人名下的端口不抢：屏幕手柄已经是 P2，再让新插上的 Xbox 也去 P2，
           两张卡就会并成一张——界面上就是「手柄插着却没识别到」 */
        String key = keyOf(deviceId);
        boolean[] used = new boolean[slots.length];
        String[] owner = new String[slots.length];
        for (int i = 0; i < slots.length; i++) {
            used[i] = slots[i].occupied;
            Cfg cf = cfg();
            owner[i] = cf == null ? "" : cf.owner(i);
        }
        int i = com.jamlee.ds4ipad.core.PortPick.pick(used, owner,
                com.jamlee.ds4ipad.core.Owners.PHYS + key);
        if (i < 0) return null;      /* 四支以上不接 */
        HardwarePad.Slot s = slots[i];
        s.occupied = true;
        s.deviceId = deviceId;
        s.peer = -1;
        s.joyPair = false;
        s.family = com.jamlee.ds4ipad.core.PadKind.family(HardwarePad.shapeOf(deviceId));
        s.defMap = com.jamlee.ds4ipad.core.PadKind.defaultMap(s.family);
        s.key = key;
        s.name = HardwarePad.nameOf(deviceId);
        s.bits = 0; s.mod = 0; s.hatX = 0; s.hatY = 0;
        s.lx = 0; s.ly = 0; s.rx = 0; s.ry = 0; s.l2 = 0; s.r2 = 0;
        s.full.reset();
        books[i].reset();
        s.lastMs = System.currentTimeMillis();
        android.util.Log.i("DSiPad", "padDev id=" + deviceId + " key=" + key + " name=" + s.name
                + " family=" + s.family + " slot=" + i);
        return s;
    }

    /**
     * 把左右两只 Joy-Con 并成一支。
     *
     * <p>Android 把两半各报成一个独立设备，各有一根摇杆；协议里一个槽位本来就能放左右两路
     * 摇杆，所以合并只是让右半写进左半那个槽，不新增通道。合并后的身份取左半的稳定 id：
     * 位号与映射表本来就按这个 id 存。
     *
     * <p>每次设备表变化后调用一次；两半缺一就拆开，不必等下一次重连。
     */
    private void mergeHalves() {
        /* 拆开：另一半已经不在了。判据是设备表里还有没有这个设备号，不是「槽表里有没有它
           自己那一条」——合并之后右半本来就没有单独的槽，拿槽表去问，每一拍都会把刚并好的
           两支拆开、再并一次，位号跟着一直重置 */
        for (HardwarePad.Slot s : slots) {
            if (!s.occupied || s.peer < 0) continue;
            if (present(s.peer)) continue;
            s.peer = -1;
            s.joyPair = false;
            s.family = com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_L;
            s.name = HardwarePad.nameOf(s.deviceId);
        }

        /* 每只左手柄各是一位玩家，右半按需要配：一只右手柄只能配一个槽，配过的记在 prefs 里，
           下次插回来还配这一只。多只右手柄在场时由界面「选右」指定，这里只保证不重复分配 */
        java.util.ArrayList<HardwarePad.Slot> lefts = new java.util.ArrayList<HardwarePad.Slot>();
        java.util.ArrayList<HardwarePad.Slot> rights = new java.util.ArrayList<HardwarePad.Slot>();
        for (HardwarePad.Slot s : slots) {
            if (!s.occupied || s.ble) continue;
            if (s.peer >= 0) continue;      /* 已经配好的一对不再参与分配 */
            if (s.family == com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_L) lefts.add(s);
            else if (s.family == com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_R) rights.add(s);
        }
        Cfg cf = cfg();
        /* A right half is half a controller: it holds no port, whether it is waiting to be picked or
           alone in range with no left half. A port it cannot show would leave a hole in the P row. */
        if (cf != null) {
            for (HardwarePad.Slot s : slots) {
                if (!s.occupied || s.ble || s.joyPair || s.peer >= 0) continue;
                if (s.family != com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_R) continue;
                int p = cf.portOf(s.key);
                if (p >= 1) cf.freePortOf(p);
            }
        }
        if (lefts.isEmpty() || rights.isEmpty()) return;
        for (HardwarePad.Slot left : lefts) {
            if (rights.isEmpty()) break;
            /* the pair was cleared on this hand: leave it single until someone picks a hand */
            if (cf != null && cf.noPair(left.key)) continue;
            String want = cf == null ? "" : cf.rightHalf(left.key);
            java.util.ArrayList<String> rightKeys = new java.util.ArrayList<String>();
            for (HardwarePad.Slot r : rights) rightKeys.add(r.key);
            String picked = com.jamlee.ds4ipad.core.JoyPair.pickRight(rightKeys, want);
            HardwarePad.Slot pick = null;
            for (HardwarePad.Slot r : rights) {
                if (picked.equals(r.key)) { pick = r; break; }
            }
            rights.remove(pick);
            mergeInto(left, pick);
        }
    }

    /** 把一只有右手柄并进一只有左手柄的槽，并撤掉右半那张卡。 */
    private void mergeInto(HardwarePad.Slot left, HardwarePad.Slot right) {
        if (left == right) return;
        if (left.peer == right.deviceId) return;
        int rp = portOf(right);
        int rid = right.deviceId;
        String rkey = right.key;
        if (rp >= 0) books[rp].reset();
        /* the half loses its own card, so it must not keep a port: a port nobody can see is a hole
           in the P row */
        Cfg cf = cfg();
        if (cf != null) {
            int p = cf.portOf(rkey);
            if (p >= 1) cf.freePortOf(p);
        }
        /* 右半那张卡撤掉：它的 deviceId 交给左半的 peer 记住，事件照样进左半这个槽 */
        right.occupied = false;
        right.deviceId = -1;
        right.peer = -1;
        right.joyPair = false;
        right.key = "";
        right.name = "";
        right.family = com.jamlee.ds4ipad.core.PadKind.Family.OTHER;
        right.defMap = com.jamlee.ds4ipad.core.KeyMap.IDENTITY;
        left.peer = rid;
        left.joyPair = true;
        /* 合并后按整只手柄读轴：右半自己那一半已经由它的 plan 写在同一条槽上 */
        left.family = com.jamlee.ds4ipad.core.PadKind.Family.SWITCH_PRO;
        left.name = "Joy-Con (L+R)";
        android.util.Log.i("DSiPad", "joycon merge left=" + left.key + " peer=" + rid
                + " right=" + rkey);
    }

    /** Snapshot the pairing-relevant fields of a slot for the pure {@link com.jamlee.ds4ipad.core.JoyPair}. */
    private static com.jamlee.ds4ipad.core.JoyPair.View viewOf(HardwarePad.Slot s) {
        return new com.jamlee.ds4ipad.core.JoyPair.View(
                s.family, s.key, s.peer, s.occupied, s.ble, s.joyPair);
    }

    /** This slot is a merged Joy-Con pair — the only kind that can pick which right half it uses. */
    public boolean isJoyPair(int port) {
        if (port < 0 || port >= slots.length) return false;
        return com.jamlee.ds4ipad.core.JoyPair.isJoyPair(viewOf(slots[port]));
    }

    /** Right halves that are present and free to be paired, as device ids. */
    public int[] spareRights() {
        java.util.ArrayList<Integer> out = new java.util.ArrayList<Integer>();
        for (HardwarePad.Slot s : slots) {
            if (!s.occupied || s.ble || s.peer >= 0 || s.joyPair) continue;
            if (s.family == com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_R) out.add(s.deviceId);
        }
        int[] ids = new int[out.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = out.get(i);
        return ids;
    }

    /**
     * A right half that is only waiting to be picked: present, unpaired, with a left half to pair
     * with. It is a candidate in the pair's 选右 sheet, not a controller of its own — the board does
     * not draw it and it holds no port. A right half alone in range is an ordinary single pad and
     * answers false.
     */
    public boolean isSpareRight(String key) {
        if (key == null || key.length() == 0) return false;
        boolean hasLeft = false;
        HardwarePad.Slot target = null;
        for (HardwarePad.Slot s : slots) {
            if (!s.occupied) continue;
            if (s.joyPair || s.family == com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_L) hasLeft = true;
            if (key.equals(s.key)) target = s;
        }
        return target != null
                && com.jamlee.ds4ipad.core.JoyPair.isSpareRight(viewOf(target), hasLeft);
    }

    /**
     * A right Joy-Con half on its own. It is half a controller: the board shows it as a quiet line
     * and never as a full card, and it takes no port — a player is a left half with a right half
     * picked for it, or another pad entirely.
     */
    public boolean isRightHalf(String key) {
        if (key == null || key.length() == 0) return false;
        for (HardwarePad.Slot s : slots) {
            if (!s.occupied || !key.equals(s.key)) continue;
            return com.jamlee.ds4ipad.core.JoyPair.isRightHalf(viewOf(s));
        }
        return false;
    }

    /** The bus slot holding this stable id, or -1. Cards carry a port number, which is not a slot. */
    public int slotOf(String key) {
        if (key == null || key.length() == 0) return -1;
        for (int i = 0; i < slots.length; i++) {
            if (slots[i].occupied && key.equals(slots[i].key)) return i;
        }
        return -1;
    }

    /** A left half with no right half merged into it: a player, but only half a controller. */
    public boolean isLeftHalf(int port) {
        if (port < 0 || port >= slots.length) return false;
        return com.jamlee.ds4ipad.core.JoyPair.isLeftHalf(viewOf(slots[port]));
    }

    /** The right half this pair is using, as a device id, or -1. */
    public int peerOf(int port) {
        if (port < 0 || port >= slots.length || !slots[port].occupied) return -1;
        return slots[port].peer;
    }

    /** "Joy-Con (R) · 3f2a" — two right halves carry the same name, and a list has to tell them apart. */
    public String rightLabel(int deviceId) {
        String n = HardwarePad.nameOf(deviceId);
        String k = keyOf(deviceId);
        return k.length() > 4 ? n + " · " + k.substring(k.length() - 4) : n;
    }

    /**
     * Pair this Joy-Con slot with another right half, remembering the choice by stable id.
     *
     * <p>The right half it was using loses its place in the pair and comes back as its own card on
     * the next sweep, which is the truth: it is still plugged in, it is simply not this player's.
     */
    public boolean chooseRight(int port, int deviceId) {
        if (!isJoyPair(port) && !isLeftHalf(port)) return false;
        HardwarePad.Slot left = slots[port];
        HardwarePad.Slot target = null;
        for (HardwarePad.Slot s : slots) {
            if (s.occupied && !s.ble && s.deviceId == deviceId) target = s;
        }
        if (target == null) return false;
        if (target.family != com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_R) return false;
        int old = left.peer;
        if (old == deviceId) return true;
        String oldKey = old >= 0 ? keyOf(old) : "";
        /* 先松掉原来那只：它回到「在场、未配」的状态，下一轮扫描自己长出卡片 */
        left.peer = -1;
        left.joyPair = false;
        left.family = com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_L;
        left.name = HardwarePad.nameOf(left.deviceId);
        books[port].reset();
        mergeInto(left, target);
        Cfg cf = cfg();
        if (cf != null) {
            cf.setRightHalf(left.key, target.key);
            cf.setNoPair(left.key, false);
            /* the half just released goes back to being a spare, and a spare holds no port */
            int p = oldKey.length() == 0 ? 0 : cf.portOf(oldKey);
            if (p >= 1) cf.freePortOf(p);
        }
        android.util.Log.i("DSiPad", "joycon choose right slot=" + port + " old=" + old
                + " new=" + deviceId);
        return true;
    }

    /**
     * Clear the pair: the right half is released and the left half stays single, remembering that
     * nobody has picked for it. Clearing has to be visible — deleting the note alone re-paired the
     * same hand on the next frame and looked like the button did nothing.
     *
     * <p>Called on a single left half it means the opposite, "pair automatically again".
     */
    public boolean resetRightChoice(int port) {
        if (port < 0 || port >= slots.length || !slots[port].occupied) return false;
        HardwarePad.Slot left = slots[port];
        /* a merged pair reads as SWITCH_PRO for the axis plan, so the family alone cannot gate this */
        if (left.ble) return false;
        if (!left.joyPair && left.family != com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_L) return false;
        Cfg cf = cfg();
        if (cf == null) return false;
        boolean wasPair = left.joyPair && left.peer >= 0;
        int old = left.peer;
        String oldKey = old >= 0 ? keyOf(old) : "";
        cf.setRightHalf(left.key, "");
        cf.setNoPair(left.key, wasPair);
        left.peer = -1;
        left.joyPair = false;
        left.family = com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_L;
        left.name = HardwarePad.nameOf(left.deviceId);
        books[port].reset();
        if (oldKey.length() > 0) {
            int p = cf.portOf(oldKey);
            if (p >= 1) cf.freePortOf(p);
        }
        android.util.Log.i("DSiPad", "joycon reset right slot=" + port + " old=" + old
                + " auto=" + !wasPair);
        if (!wasPair) mergeHalves();       /* already single: let the sweep pair it again */
        return true;
    }

    /* ---------------- 稳定身份 ---------------- */

    private final java.util.HashMap<Integer, String> padKeys = new java.util.HashMap<Integer, String>();

    /**
     * 这台设备的稳定 id。Android 每插拔一次就换一个 int 设备号，拿它当身份，
     * 端口与映射在重连之后全丢；设备号还会被下一支手柄接手，于是别人的映射长到自己身上。
     * 设备描述符在设备活着的整段时间不变，拿它当身份。
     */
    private String keyOf(int deviceId) {
        synchronized (padKeys) {
            String cached = padKeys.get(deviceId);
            if (cached != null) return cached;
        }
        String key = computeKey(deviceId);
        synchronized (padKeys) { padKeys.put(deviceId, key); }
        /* 老数据是按 int 设备号存的：一见到这支手柄就把它那些记录搬到稳定名下 */
        Cfg cf = cfg();
        if (cf != null) cf.migrateKey(com.jamlee.ds4ipad.core.PadKey.HW + deviceId, key);
        return key;
    }

    private String computeKey(int deviceId) {
        String desc = "";
        String name = "";
        int nth = 1;
        try {
            android.view.InputDevice d = android.view.InputDevice.getDevice(deviceId);
            if (d != null) {
                try { desc = d.getDescriptor(); } catch (Throwable ignored) { }
                name = d.getName();
                if (desc == null || desc.length() == 0) {
                    /* 没有描述符只能退回名字：同名的第二支挂个序号，别让两支并成一槽 */
                    android.hardware.input.InputManager im = (android.hardware.input.InputManager)
                            ctx.getSystemService(Context.INPUT_SERVICE);
                    if (im != null && name != null) {
                        for (int other : im.getInputDeviceIds()) {
                            if (other == deviceId || other > deviceId) continue;
                            android.view.InputDevice o = im.getInputDevice(other);
                            if (o == null || !name.equals(o.getName())) continue;
                            String od = "";
                            try { od = o.getDescriptor(); } catch (Throwable ignored) { }
                            if (od == null || od.length() == 0) nth++;
                        }
                    }
                }
            }
        } catch (Throwable ignored) { }
        return com.jamlee.ds4ipad.core.PadKey.of(desc, name, nth);
    }

    private Cfg cfgCache;

    private Cfg cfg() {
        if (cfgCache == null && ctx != null) cfgCache = new Cfg(ctx);
        return cfgCache;
    }

    /**
     * 插上就先占个位：手柄刚连上时不会自己发按键，等它发第一条事件才建槽的话，
     * 界面上就是「插上了却没识别到」。由 Activity 的输入设备监听调用。
     */
    public void adopt(int deviceId) {
        try {
            if (HardwarePad.isTouchpad(deviceId)) return;
            String n = HardwarePad.nameOf(deviceId);
            if (n == null || n.length() == 0) return;
            android.view.InputDevice d = android.view.InputDevice.getDevice(deviceId);
            if (d == null) return;
            if (!com.jamlee.ds4ipad.core.PadKind.admits(HardwarePad.shapeOf(deviceId))) return;
            for (HardwarePad.Slot s : slots) {
                if (s.occupied && (s.deviceId == deviceId || s.peer == deviceId)) return;
            }
            slotFor(deviceId);
            mergeHalves();
        } catch (Exception ignored) {
        }
    }

    /** 拔掉就还位：卡片跟着消失，不用等下一次轮询（复用上面那个 release） */

    private int portOf(HardwarePad.Slot s) {
        for (int i = 0; i < slots.length; i++) if (slots[i] == s) return i;
        return 0;
    }
}




