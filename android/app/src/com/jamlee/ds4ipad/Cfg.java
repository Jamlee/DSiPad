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
 * 端口归属（P1–P4 互斥）：own0..own3 = "" | "phys:<手柄名>" | "virt"。
 * 实体手柄按「名字」记配置，同名即同一份配置，拔掉再插回来端口和映射都还在。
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

    public int port() { return sp.getInt("port", 9000); }
    public void setPort(int v) { sp.edit().putInt("port", v).apply(); }

    /** 界面语言：auto 跟随系统，zh / en 强制 */
    public String lang() { return sp.getString("lang", "auto"); }
    public void setLang(String v) { sp.edit().putString("lang", v == null ? "auto" : v).apply(); }

    /** 实体手柄断开后卡片再保留几秒 */
    public int timeout() { return sp.getInt("timeout", 10); }
    public void setTimeout(int v) { sp.edit().putInt("timeout", v).apply(); }

    /** 转发是否开着：关掉时原生端会放开手柄，手柄回到系统（能操作安卓界面） */
    public boolean running() { return sp.getBoolean("running", true); }
    public void setRunning(boolean v) { sp.edit().putBoolean("running", v).apply(); }

    /* ---------------- 端口归属 ---------------- */

    public String owner(int p) { return sp.getString("own" + p, ""); }

    public void setOwner(int p, String v) {
        sp.edit().putString("own" + p, v == null ? "" : v).apply();
    }

    /** 该端口的实体手柄名；不是实体返回 null */
    public String physName(int p) {
        String o = owner(p);
        return o.startsWith("phys:") ? o.substring(5) : null;
    }

    public boolean virt(int p) { return "virt".equals(owner(p)); }

    /** 手柄名当前占用的端口，1..4；0 = 未分配 */
    public int portOf(String name) {
        for (int p = 0; p < MAXP; p++) {
            String n = physName(p);
            if (n != null && n.equals(name)) return p + 1;
        }
        return 0;
    }

    /** 把实体手柄绑到 port（1..4）：同名旧位与目标位上的旧主人一起让位，即互斥 */
    public void bind(String name, int port) {
        String target = "phys:" + name;
        for (int p = 0; p < MAXP; p++) {
            String o = owner(p);
            if (o.equals(target)) setOwner(p, "");
        }
        setOwner(port - 1, target);
    }

    public int freePort() {
        for (int p = 0; p < MAXP; p++)
            if (owner(p).isEmpty()) return p + 1;
        return 0;
    }

    /** 自愈：同一支实体手柄若占了多个端口，只留端口号最小的那个，其余清空 */
    public void dedupeOwners() {
        Set<String> seen = new HashSet<>();
        SharedPreferences.Editor e = null;
        for (int p = 0; p < MAXP; p++) {
            String n = physName(p);
            if (n == null) continue;
            if (!seen.add(n)) {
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
       "关掉就是关掉"：名字进 offSet 后，原生端扫到它也不打开、不独占、不发包，
       也不参与自动分配；卡片上留一条灰的，点「恢复」才回来。 */
    public Set<String> offNames() {
        return new HashSet<>(sp.getStringSet("offnames", new HashSet<String>()));
    }

    public boolean isOff(String name) { return offNames().contains(name); }

    public void setOff(String name, boolean off) {
        Set<String> s = offNames();
        if (off) s.add(name); else s.remove(name);
        sp.edit().putStringSet("offnames", s).apply();
    }

    /** 虚拟手柄占的端口列表（1..4，可以多个） */
    public List<Integer> virtPorts() {
        List<Integer> l = new ArrayList<>();
        for (int p = 0; p < MAXP; p++) if (virt(p)) l.add(p + 1);
        return l;
    }

    /* ---------------- 按端口静音 ----------------
       跟"关闭手柄"不同：手柄照抓、安卓本地照用，只是这个位不推给 iPad。
       用途是安卓上还有别的活要干（比如自用），暂时别让 iPad 接到。 */
    public boolean muted(int p) { return sp.getBoolean("mute" + p, false); }

    public void setMuted(int p, boolean v) { sp.edit().putBoolean("mute" + p, v).apply(); }

    /* ---------------- 映射 ---------------- */

    public String map(int p) { return sp.getString("map" + p, IDENTITY); }
    public void setMap(int p, String v) { sp.edit().putString("map" + p, v).apply(); }

    /* ---------------- 下发原生端 ---------------- */

    public String nativeConf() {
        StringBuilder sb = new StringBuilder();
        sb.append("IP=").append(ip()).append(";PORT=").append(port())
          .append(";TIMEOUT=").append(timeout())
          .append(";RUN=").append(running() ? 1 : 0);
        /* 同一支手柄只认第一个槽：历史数据可能让同名出现在两个端口上，
           原生端按名字取第一个匹配，多出来的槽纯属噪音（曾经因此改端口没反应） */
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < MAXP; i++) {
            String n = physName(i);
            if (n != null && !seen.add(n)) n = null;
            sb.append(";DEV").append(i).append("NAME=").append(n == null ? "" : n)
              .append(";DEV").append(i).append("PORT=").append(n == null ? 0 : i + 1);
            sb.append(";MUTE").append(i).append('=').append(muted(i) ? 1 : 0);
        }
        int on = 0;
        for (String n : offNames()) {
            if (on >= 8) break;
            sb.append(";OFF").append(on).append('=').append(n);
            on++;
        }
        for (int i = 0; i < MAXP; i++)
            sb.append(";MAP").append(i + 1).append('=').append(map(i));
        return sb.toString();
    }

    /** 用于判断界面是否需要重建 */
    public String signature() {
        StringBuilder sb = new StringBuilder();
        for (int p = 0; p < MAXP; p++) sb.append(owner(p)).append(muted(p) ? "m|" : "|");
        for (String n : offNames()) sb.append("off:").append(n).append('|');
        return sb.toString();
    }
}
