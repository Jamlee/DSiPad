package com.jamlee.ds4ipad;

import com.jamlee.ds4ipad.core.Owners;
import com.jamlee.ds4ipad.core.Prefs;
import com.jamlee.ds4ipad.core.Proto;

import android.content.Context;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 设置全部落 SharedPreferences。
 *
 * 端口归属（P1–P4 互斥）：own0..own3 = "" | "phys:<设备id>" | "virt"。
 *
 * 设备 id 来自原生端：蓝牙手柄是 uniq（MAC），读不到 uniq 的退回名字，
 * 同型号多支再排 name#2、name#3。名字只用来显示，配端口、判断在线、
 * 记映射都用 id —— 所以换个 USB 口、拔插几次，还是同一台设备。
 * 老数据里 own 存的是名字，读取时当 id 用，天然兼容（id 就等于名字）。
 */
public class Cfg {
    public static final int MAXP = 4;
    private static final String SP = "ds4ipad";
    private static final String IDENTITY = com.jamlee.ds4ipad.core.KeyMap.IDENTITY;

    private final Prefs sp;
    private final Context ctx;

    public Cfg(Context c) {
        ctx = c;
        sp = new SpPrefs(c, SP);
    }

    /** For JVM tests: the same rules over any {@link Prefs}, no Context needed. */
    public Cfg(Prefs p) {
        ctx = null;
        sp = p;
    }

    public String ip() { return sp.getString("ip", ""); }
    public void setIp(String v) { sp.edit().putString("ip", v).apply(); }

    /** 绑定的那台 iPad 的身份（型号 · 系统版本）。空串 = 还没绑定，界面显示扫描入口 */
    public String ipadName() { return sp.getString("ipadName", ""); }
    public void setIpadName(String v) { sp.edit().putString("ipadName", v == null ? "" : v).apply(); }

    /** 地址是否已绑定：扫描/手填界面就是没绑，这时不该往任何 iPad 推数据 */
    public boolean isBound() { return !ipadName().isEmpty(); }

    public int port() { return sp.getInt("port", Proto.PORT_DATA); }
    public void setPort(int v) { sp.edit().putInt("port", v).apply(); }

    /** 界面语言：auto 跟随系统，zh / en 强制 */
    public String lang() { return sp.getString("lang", "auto"); }
    public void setLang(String v) { sp.edit().putString("lang", v == null ? "auto" : v).apply(); }

    /** 实体手柄断开后卡片再保留几秒 */
    public int timeout() { return sp.getInt("timeout", 10); }
    public void setTimeout(int v) { sp.edit().putInt("timeout", v).apply(); }

    /** App the PS / Xbox key opens: "retroarch" (default) or "ppsspp". */
    public String openTarget() { return sp.getString("openTarget", "retroarch"); }
    public void setOpenTarget(String v) { sp.edit().putString("openTarget", v).apply(); }

    /* ---------------- 设备 id ↔ 名字 ---------------- */

    /** id 对应的显示名；没登记过就认为 id 本身就是名字（老数据） */
    public String nameOf(String id) {
        if (id == null) return null;
        return sp.getString("nm_" + id, id);
    }

    public void setName(String id, String name) {
        if (id == null) return;
        sp.edit().putString("nm_" + id, name == null ? id : name).apply();
    }

    /**
     * 老数据迁移：以前 own 里存的是名字（那时还没有 id），现在这台设备有了真 id（MAC），
     * 就把「名字当 id」的那条旧记录并到真 id 名下，别让同一支手柄在表里存两份。
     * 端口归属、关闭名单一起搬过去；名字相同的其它真 id 记录（另一支同款）不动。
     */
    public void migrateLegacy(String id, String name) {
        if (id == null || id.isEmpty() || name == null || name.isEmpty() || id.equals(name)) return;
        setName(id, name);
        int has = portOf(id);          /* 真 id 已经有自己的端口了 */
        Prefs.Batch e = null;
        for (int p = 0; p < MAXP; p++) {
            String o = owner(p);
            if (!("phys:" + name).equals(o)) continue;
            if (e == null) e = sp.edit();
            /* 真 id 已经有位置：旧名字那条直接删掉，别让一台设备占两个端口；
               还没有：把这条改成真 id，并记下它落在哪一位 */
            e.putString("own" + p, has > 0 ? "" : "phys:" + id);
            if (has == 0) has = p + 1;
        }
        Set<String> off = offIds();
        if (off.remove(name)) {
            off.add(id);
            if (e == null) e = sp.edit();
            e.putStringSet("offids", off);
        }
        if (e != null) e.apply();
    }

    /* ---------------- 端口归属 ---------------- */

    /**
     * Move everything filed under {@code from} onto {@code to} for the same physical pad.
     *
     * <p>Runs once per pair, the first time a pad is seen after the switch from the Android device
     * id (which changes on every reconnect) to the descriptor key. Without it the port, the map
     * table, the dead-zone band and the "closed" flag are all left behind under a key nothing will
     * ever answer to again — which looks like "it forgot my P again" and, once the id is reused by
     * another pad, like "the map grew rows I never set".
     */
    public void migrateKey(String from, String to) {
        if (from == null || to == null || from.isEmpty() || to.isEmpty() || from.equals(to)) return;
        String oldOwner = Owners.PHYS + from;
        String newOwner = Owners.PHYS + to;
        boolean dirty = false;
        Prefs.Batch e = sp.edit();

        String[] next = Owners.rename(ownTable(), from, to);
        for (int p = 0; p < Owners.MAXP; p++) {
            if (next[p].equals(owner(p))) continue;
            e.putString("own" + p, next[p]);
            dirty = true;
        }

        String oldMap = sp.getString("map@" + oldOwner, null);
        if (oldMap != null) {
            if (sp.getString("map@" + newOwner, null) == null) e.putString("map@" + newOwner, oldMap);
            e.remove("map@" + oldOwner);
            dirty = true;
        }

        /* -1 is "never set": the stored band itself is 0..1000, so the sentinel cannot collide */
        int oldDz = sp.getInt("dz@" + oldOwner, -1);
        if (oldDz >= 0) {
            if (sp.getInt("dz@" + newOwner, -1) < 0) e.putInt("dz@" + newOwner, oldDz);
            e.remove("dz@" + oldOwner);
            dirty = true;
        }

        String nm = sp.getString("nm_" + from, null);
        if (nm != null) {
            if (sp.getString("nm_" + to, null) == null) e.putString("nm_" + to, nm);
            e.remove("nm_" + from);
            dirty = true;
        }

        Set<String> off = offIds();
        if (off.remove(from)) {
            off.add(to);
            e.putStringSet("offids", off);
            dirty = true;
        }
        if (dirty) e.apply();
    }

    public String owner(int p) { return sp.getString("own" + p, ""); }

    public void setOwner(int p, String v) {
        sp.edit().putString("own" + p, v == null ? "" : v).apply();
    }

    /**
     * Which right half this left half was paired with last time, by stable id; empty means "take
     * whichever is free".
     *
     * <p>Kept per left half, not per port: the port moves when the pads are replugged in another
     * order, and a choice that follows the port would land on a stranger's pair.
     */
    public String rightHalf(String leftKey) {
        return leftKey == null || leftKey.isEmpty() ? "" : sp.getString("rh_" + leftKey, "");
    }

    public void setRightHalf(String leftKey, String rightKey) {
        if (leftKey == null || leftKey.isEmpty()) return;
        if (rightKey == null || rightKey.isEmpty()) sp.edit().remove("rh_" + leftKey).apply();
        else sp.edit().putString("rh_" + leftKey, rightKey).apply();
    }

    /**
     * This left half takes no right half by itself: the user cleared the pair and has not picked
     * again. The sweep respects it, so clearing is visible instead of re-pairing the same hand on
     * the next frame. Picking a hand, or restoring automatic pairing, clears the flag.
     */
    public boolean noPair(String leftKey) {
        return leftKey != null && !leftKey.isEmpty() && sp.getBoolean("np_" + leftKey, false);
    }

    public void setNoPair(String leftKey, boolean v) {
        if (leftKey == null || leftKey.isEmpty()) return;
        sp.edit().putBoolean("np_" + leftKey, v).apply();
    }

    /** The four slots as a table, for the pure rules in {@link Owners}. */
    private String[] ownTable() {
        String[] own = new String[Owners.MAXP];
        for (int p = 0; p < Owners.MAXP; p++) own[p] = owner(p);
        return own;
    }

    /** Write back only the slots that changed, one commit. */
    private void writeOwnTable(String[] next) {
        Prefs.Batch e = null;
        for (int p = 0; p < Owners.MAXP; p++) {
            if (next[p].equals(owner(p))) continue;
            if (e == null) e = sp.edit();
            e.putString("own" + p, next[p]);
        }
        if (e != null) e.apply();
    }

    /** 该端口的实体手柄 id；不是实体返回 null */
    public String physId(int p) { return Owners.physId(owner(p)); }

    /** 该端口的实体手柄显示名；不是实体返回 null */
    public String physName(int p) {
        String id = physId(p);
        return id == null ? null : nameOf(id);
    }

    public boolean virt(int p) { return Owners.isVirt(owner(p)); }

    /** 设备当前占用的端口，1..4；0 = 未分配。参数可以是 id，也可以是名字 */
    public int portOf(String idOrName) {
        return Owners.portOf(ownTable(), idOrName, this::nameOf);
    }

    /** 把设备绑到 port（1..4）：同一 id 旧位与目标位上的旧主人一起让位，即互斥 */
    public void bind(String id, String name, int port) {
        setName(id, name);
        writeOwnTable(Owners.bind(ownTable(), id, port));
    }

    /** 老签名：只有名字时把它当 id 用（兼容老调用点） */
    public void bind(String name, int port) { bind(name, name, port); }

    public int freePort() { return Owners.freePort(ownTable()); }

    /** 自愈：同一台设备若占了多个端口，只留端口号最小的那个，其余清空 */
    public void dedupeOwners() { writeOwnTable(Owners.dedupe(ownTable())); }

    public void freePortOf(int port) {
        if (port >= 1 && port <= MAXP) setOwner(port - 1, "");
    }

    /* ---------------- 显式关闭 ----------------
       "关掉就是关掉"：id 进 offSet 后，原生端扫到它也不打开、不独占、不发包，
       也不参与自动分配；卡片上留一条灰的，点「恢复」才回来。 */
    public Set<String> offIds() {
        return new HashSet<>(sp.getStringSet("offids", new HashSet<String>()));
    }

    public Set<String> offNames() {
        Set<String> out = new HashSet<>();
        for (String id : offIds()) out.add(nameOf(id));
        return out;
    }

    public boolean isOffId(String id, String name) {
        Set<String> s = offIds();
        if (id != null && s.contains(id)) return true;
        if (name == null) return false;
        for (String o : s) if (nameOf(o).equals(name)) return true;
        return false;
    }

    public boolean isOff(String idOrName) {
        return isOffId(idOrName, idOrName);
    }

    /**
     * iPad 上点了「忘记」：把这台设备的端口归属、按键映射、显示名、关闭记录一起清掉。
     * 不清映射就等于没忘 —— 下次接上还是老一套。
     */
    public void forget(String idOrName) {
        if (idOrName == null || idOrName.length() == 0) return;
        int p = portOf(idOrName);
        /* physId 吃 0 基下标，p 是 1..4 的位号 —— 差一位就会清错记录 */
        String id = p > 0 ? physId(p - 1) : idOrName;
        Prefs.Batch e = sp.edit();
        if (p > 0) {
            e.putString("own" + (p - 1), "");
            /* 位号键是 0 基（setMapFor），ledger 里 p 是 1..4：两个都要清，
               只清 "map"+p 会把 P1 那张表留在盘上，忘记等于没忘 */
            e.remove("map" + (p - 1));
            e.remove("map" + p);
            e.remove("dz" + (p - 1));
            e.remove("dz" + p);
            e.remove("mute" + p);
        }
        e.remove("map@" + id);
        e.remove("dz@" + id);
        e.remove("nm_" + idOrName);
        if (!id.equals(idOrName)) {
            e.remove("nm_" + id);
            e.remove("map@" + idOrName);
            e.remove("dz@" + idOrName);
        }
        Set<String> off = offIds();
        /* 名字与 id 两条老记录都要清，所以用非短路的 |，两边的 remove 都会跑 */
        boolean dirty = off.remove(idOrName) | off.remove(id);
        if (dirty) e.putStringSet("offids", off);
        e.apply();
    }

    /** 老签名：按名字关闭，id 也用名字（老数据路径） */
    public void setOff(String name, boolean off) { setOffId(name, name, off); }

    public void setOffId(String id, String name, boolean off) {
        if (id == null) return;
        if (off) setName(id, name);
        Set<String> s = offIds();
        if (off) s.add(id); else s.remove(id);
        /* 老数据里按名字存的那条一并清掉，避免同一台设备出现两条关闭记录 */
        if (name != null && !name.equals(id)) s.remove(name);
        sp.edit().putStringSet("offids", s).apply();
    }

    /** 虚拟手柄占的端口列表（1..4，可以多个） */
    public List<Integer> virtPorts() {
        return Owners.virtPorts(ownTable());
    }

    /* ---------------- 按端口静音 ----------------
       跟"关闭手柄"不同：手柄照抓、安卓本地照用，只是这个位不推给 iPad。 */
    public boolean muted(int p) { return sp.getBoolean("mute" + p, false); }

    public void setMuted(int p, boolean v) { sp.edit().putBoolean("mute" + p, v).apply(); }

    /**
     * Master switch for the L1 + face-button combo macro.
     *
     * <p>Off: no macro fires and every shoulder (L1/R1/L2/R2/L3/R3) behaves as the plain button it
     * is. Off is the default because armed, a shoulder stops being a shoulder: it becomes the combo
     * modifier and a face press under it never reaches the wire. A player who never bound a combo
     * therefore finds L1+△ doing nothing at all, which reads as "the L button is broken". Almost
     * nobody binds one, so a new install starts plain, and the combos page is the only place that
     * turns the macro on.
     */
    public boolean combo() { return sp.getBoolean("combo", false); }

    public void setCombo(boolean v) { sp.edit().putBoolean("combo", v).apply(); }

    /**
     * Since-install global stick dead-zone radius, thousandths of the -1..1 range.
     *
     * <p>0.10: a pad at rest reports a few thousandths (a 0..255 stick centred on 128 reads
     * +0.0039), and a worn stick reports more. With the band at 0 those samples go out on the wire
     * and the game walks while the hand is off the pad. 0.10 is under what a thumb pushes on
     * purpose, so it costs no input. A user who wants the old raw passthrough drags it to 0.
     */
    public static final int DEFAULT_BAND = 100;

    /** Global stick dead-zone radius, thousandths of the -1..1 range (0..1000). Default for pads with no own band. */
    public int deadzone() { return sp.getInt("deadzone", DEFAULT_BAND); }

    public void setDeadzone(int v) {
        sp.edit().putInt("deadzone", Math.max(0, Math.min(1000, v))).apply();
    }

    /**
     * Per-pad stick dead-zone radius, thousandths of the -1..1 range (0..1000). Stored per
     * controller like the map table: key {@code dz@<owner>}, legacy {@code dz<p>} for an
     * unassigned slot. Returns -1 when this pad has no own band, so it inherits the global.
     * The band is a generic threshold around 0, not a per-handle rest baseline.
     */
    public int deadzoneFor(int p) {
        String o = owner(p);
        if (o.isEmpty()) return sp.getInt("dz" + p, -1);
        int own = sp.getInt("dz@" + o, -1);
        if (own >= 0) return own;
        dropSlotTables(p);
        return -1;
    }

    public void setDeadzoneFor(int p, int v) {
        int band = Math.max(0, Math.min(1000, v));
        String o = owner(p);
        String key = o.isEmpty() ? "dz" + p : "dz@" + o;
        sp.edit().putInt(key, band).apply();
    }

    /** Effective band for this pad: own value wins, otherwise the global band. */
    public float deadzoneBand(int p) {
        int per = deadzoneFor(p);
        return (per >= 0 ? per : deadzone()) / 1000f;
    }

    /**
     * Master switch for the stick full-scale assist, one setting for every pad.
     *
     * <p>On by default: a worn stick reads 0.86 at its own rim, the phone sends that faithfully, and
     * a game whose run threshold sits near full keeps the character walking with nothing on screen
     * to say why. Off is the raw passthrough, for anyone who wants the number the device reported.
     * The arithmetic is {@link com.jamlee.ds4ipad.core.StickFull}.
     */
    public boolean stickFull() { return sp.getBoolean("full", true); }

    public void setStickFull(boolean v) { sp.edit().putBoolean("full", v).apply(); }

    /* ---------------- 映射 ----------------
       表按「哪台手柄」存：键是 own<p> 里那台设备的 id，不是位号。
       页面顶上写着「映射与连招按手柄存，换到哪一位都跟着这台走」，所以换位号只能改 ownN，
       表本身要留在原处 —— 先前键是 "map"+位号，换一次位号等于换了一张空表：页面上刚调好的
       十二格全都白调，而界面从头到尾都是对的。 */

    public String mapFor(int p) { return mapFor(p, IDENTITY); }

    /**
     * The table for this port, or {@code fallback} when the user never saved one.
     *
     * <p>The fallback is what a model comes with (a Joy-Con exchanges △ and □, because Android's
     * generic layout hands them over swapped). The page reads the same value, so what it shows is
     * what the pad is doing — a page showing identity while the pad sent an exchanged table would
     * undo the model's default the first time anyone picked a cell.
     */
    public String mapFor(int p, String fallback) {
        String o = owner(p);
        if (o.isEmpty()) {
            String own = sp.getString("map" + p, null);
            return own != null ? own : fallback;
        }
        String v = sp.getString("map@" + o, null);
        if (v != null) return v;
        /* A table filed under the slot number belongs to whichever pad held that slot before maps
           were filed per pad, and nothing records which pad that was. Handing it to the pad that
           holds the slot now is how a pad nobody mapped shows a row nobody set — the visible one
           was ✕ pointing at R1. It cannot be attributed, so it is dropped once and the pad starts
           from the model's own table. */
        dropSlotTables(p);
        return fallback;
    }

    /**
     * Drop the slot-level records that predate per-pad tables, once the slot has an owner.
     *
     * <p>Written to prefs by whoever held the slot back then; with an owner present the slot
     * numbers are not a device identity any more, and keeping them only lets them leak onto the
     * next pad. Only touches records that exist, so an upgraded pad costs one write at most.
     */
    private void dropSlotTables(int p) {
        String m = sp.getString("map" + p, null);
        int dz = sp.getInt("dz" + p, -1);
        if (m == null && dz < 0) return;
        Prefs.Batch e = sp.edit();
        if (m != null) e.remove("map" + p);
        if (dz >= 0) e.remove("dz" + p);
        e.apply();
    }

    public void setMapFor(int p, String v) {
        String o = owner(p);
        if (o.isEmpty()) {
            sp.edit().putString("map" + p, v).apply();
            return;
        }
        sp.edit().putString("map@" + o, v).apply();
    }

    public String map(int p) { return mapFor(p); }
    public String map(int p, String fallback) { return mapFor(p, fallback); }
    public void setMap(int p, String v) { setMapFor(p, v); }

    /** 用于判断界面是否需要重建 */
    public String signature() {
        StringBuilder sb = new StringBuilder();
        for (int p = 0; p < MAXP; p++)
            sb.append(owner(p)).append('/').append(physName(p)).append(muted(p) ? "m|" : "|");
        for (String id : offIds()) sb.append("off:").append(id).append('|');
        return sb.toString();
    }
}
