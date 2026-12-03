package com.jamlee.ds4ipad;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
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
    private static final String IDENTITY = "0,1,2,3,4,5,6,7,8,9,10,11";

    private final SharedPreferences sp;

    public Cfg(Context c) {
        sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public String ip() { return sp.getString("ip", "192.168.31.123"); }
    public void setIp(String v) { sp.edit().putString("ip", v).apply(); }

    /** 绑定的那台 iPad 的身份（型号 · 系统版本）。空串 = 还没绑定，界面显示扫描入口 */
    public String ipadName() { return sp.getString("ipadName", ""); }
    public void setIpadName(String v) { sp.edit().putString("ipadName", v == null ? "" : v).apply(); }

    /** 地址是否已绑定：扫描/手填界面就是没绑，这时不该往任何 iPad 推数据 */
    public boolean isBound() { String n = ipadName(); return n != null && n.length() > 0; }

    public int port() { return sp.getInt("port", 9000); }
    public void setPort(int v) { sp.edit().putInt("port", v).apply(); }

    /** 界面语言：auto 跟随系统，zh / en 强制 */
    public String lang() { return sp.getString("lang", "auto"); }
    public void setLang(String v) { sp.edit().putString("lang", v == null ? "auto" : v).apply(); }

    /** 实体手柄断开后卡片再保留几秒 */
    public int timeout() { return sp.getInt("timeout", 10); }
    public void setTimeout(int v) { sp.edit().putInt("timeout", v).apply(); }

    /** 转发是否开着：关掉时原生端会放开手柄，手柄回到系统（能操作安卓界面） */
    /** 转发恒开：接上手柄就转发，界面上不再有「启动/停止」这个状态 */
    public boolean running() { return true; }
    /** 老版本遗留的开关，保留签名以免旧调用点编译不过；写入无效 */
    public void setRunning(boolean v) { }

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
        SharedPreferences.Editor e = null;
        for (int p = 0; p < MAXP; p++) {
            String o = owner(p);
            if (!("phys:" + name).equals(o)) continue;
            if (e == null) e = sp.edit();
            /* 真 id 已经有位置：旧名字那条直接删掉，别让一台设备占两个端口 */
            e.putString("own" + p, has > 0 && has != p + 1 ? "" : "phys:" + id);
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

    public String owner(int p) { return sp.getString("own" + p, ""); }

    public void setOwner(int p, String v) {
        sp.edit().putString("own" + p, v == null ? "" : v).apply();
    }

    /** 该端口的实体手柄 id；不是实体返回 null */
    public String physId(int p) {
        String o = owner(p);
        return o.startsWith("phys:") ? o.substring(5) : null;
    }

    /** 该端口的实体手柄显示名；不是实体返回 null */
    public String physName(int p) {
        String id = physId(p);
        return id == null ? null : nameOf(id);
    }

    public boolean virt(int p) { return "virt".equals(owner(p)); }

    /** 设备当前占用的端口，1..4；0 = 未分配。参数可以是 id，也可以是名字 */
    public int portOf(String idOrName) {
        if (idOrName == null) return 0;
        for (int p = 0; p < MAXP; p++) {
            String id = physId(p);
            if (id == null) continue;
            if (id.equals(idOrName) || nameOf(id).equals(idOrName)) return p + 1;
        }
        return 0;
    }

    /** 把设备绑到 port（1..4）：同一 id 旧位与目标位上的旧主人一起让位，即互斥 */
    public void bind(String id, String name, int port) {
        setName(id, name);
        String target = "phys:" + id;
        for (int p = 0; p < MAXP; p++) {
            if (owner(p).equals(target)) setOwner(p, "");
        }
        if (port >= 1 && port <= MAXP) setOwner(port - 1, target);
    }

    /** 老签名：只有名字时把它当 id 用（兼容老调用点） */
    public void bind(String name, int port) { bind(name, name, port); }

    public int freePort() {
        for (int p = 0; p < MAXP; p++)
            if (owner(p).isEmpty()) return p + 1;
        return 0;
    }

    /** 自愈：同一台设备若占了多个端口，只留端口号最小的那个，其余清空 */
    public void dedupeOwners() {
        Set<String> seen = new HashSet<>();
        SharedPreferences.Editor e = null;
        for (int p = 0; p < MAXP; p++) {
            String id = physId(p);
            if (id == null) continue;
            if (!seen.add(id)) {
                if (e == null) e = sp.edit();
                e.putString("own" + p, "");
            }
        }
        if (e != null) e.apply();
    }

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
        List<Integer> l = new ArrayList<>();
        for (int p = 0; p < MAXP; p++) if (virt(p)) l.add(p + 1);
        return l;
    }

    /* ---------------- 按端口静音 ----------------
       跟"关闭手柄"不同：手柄照抓、安卓本地照用，只是这个位不推给 iPad。 */
    public boolean muted(int p) { return sp.getBoolean("mute" + p, false); }

    public void setMuted(int p, boolean v) { sp.edit().putBoolean("mute" + p, v).apply(); }

    /* ---------------- 映射 ---------------- */

    public String map(int p) { return sp.getString("map" + p, IDENTITY); }
    public void setMap(int p, String v) { sp.edit().putString("map" + p, v).apply(); }

    /* ---------------- 下发原生端 ---------------- */

    public String nativeConf() { return nativeConf(false); }

    /**
     * @param withPorts 是否连「这台设备该在哪一位」一起下发。
     *   只有用户亲手在界面上移动手柄时才传 true；改映射、静音、开关、刷新后的
     *   自动回写一律传 false，端口字段填 0 表示「别动」。
     *   否则 App 本地那份可能过期的端口会把手柄从刚设好的位置拽回去，
     *   表现就是「P1 设成 P3，过一会儿自己又变回 P1」。
     */
    public String nativeConf(boolean withPorts) {
        StringBuilder sb = new StringBuilder();
        sb.append("IP=").append(ip()).append(";PORT=").append(port())
          .append(";TIMEOUT=").append(timeout())
          .append(";RUN=").append(running() ? 1 : 0)
          /* 只认「地址绑没绑」：界面还停在扫描/手填时 BOUND=0，原生端就不往 iPad 推 */
          .append(";BOUND=").append(isBound() ? 1 : 0);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < MAXP; i++) {
            String id = physId(i);
            if (id != null && !seen.add(id)) id = null;
            String nm = id == null ? null : nameOf(id);
            int pt = (id == null || !withPorts) ? 0 : i + 1;
            sb.append(";DEV").append(i).append("ID=").append(id == null ? "" : id)
              .append(";DEV").append(i).append("NAME=").append(nm == null ? "" : nm)
              .append(";DEV").append(i).append("PORT=").append(pt);
            sb.append(";MUTE").append(i).append('=').append(muted(i) ? 1 : 0);
        }
        int on = 0;
        for (String id : offIds()) {
            if (on >= 8) break;
            sb.append(";OFF").append(on).append("ID=").append(id);
            sb.append(";OFF").append(on).append('=').append(nameOf(id));
            on++;
        }
        for (int i = 0; i < MAXP; i++)
            sb.append(";MAP").append(i + 1).append('=').append(map(i));
        return sb.toString();
    }

    /** 用于判断界面是否需要重建 */
    public String signature() {
        StringBuilder sb = new StringBuilder();
        for (int p = 0; p < MAXP; p++)
            sb.append(owner(p)).append('/').append(physName(p)).append(muted(p) ? "m|" : "|");
        for (String id : offIds()) sb.append("off:").append(id).append('|');
        return sb.toString();
    }
}
