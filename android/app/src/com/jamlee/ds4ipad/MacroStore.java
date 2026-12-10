package com.jamlee.ds4ipad;

import android.content.Context;

import com.jamlee.ds4ipad.core.Prefs;

import java.util.ArrayList;
import java.util.List;

/**
 * 连招绑定：**按端口 × 按键位**记，四个手柄各一份，互不影响。
 *
 *   存储 key：`p<pad>n<bit>` / `p<pad>s<bit>`，pad = 0..3（P1..P4）
 *   老数据（没有 pad 前缀的 `n<bit>`）读的时候算 P1，读完即抹掉。
 *
 * 位与 DS4 源位一致：✕0 ○1 △2 □3 L1 4 R1 5 L2 6 R2 7 L3 8 R3 9 START 10 SELECT 11
 *
 * 序列有两种写法：
 *
 * **帧写法**（含 `|`，三国战纪那一组用这个——连招的节奏就是帧）
 *   `A|-|||||A|B+8|8|||-|@25`
 *   - 一格 = 这一帧的完整状态，不是增量：上一格按着 A、这格没写 A，就已经松开了
 *   - `2468` 方向（下左右上），斜向 `1/3/7/9`；`ABCD` 面键（A 攻 ✕、B 跳 ○、C 道具 △、D 换剑 □）
 *   - `+` 同一帧同时按，`|` 分帧，`-` 明确清空，空格子 = 沿用上一格
 *   - `_4` = 4 个空格子（省得手打 `||||`），`@25` = 这一格停 420 毫秒
 *
 * **毫秒写法**（老格式，拳皇那几组还是它）
 *   空格或逗号分步，`+` 同一步一起按，`@毫秒` 指定这一步停多久，默认 70ms
 */
public class MacroStore {

    /** 只有 L1 当组合键：L1 + 四个面键 = 0..3。R1 不改槽位，它是"翻方向"的修饰键 */
    public static final String[] KEYS = {"L1+A", "L1+B", "L1+C", "L1+D"};
    public static final int N = KEYS.length;
    public static final int SHOULDER_N = N;

    /** 一帧多长：RetroArch 跑 60Hz，16.7ms 取整成 17 */
    public static final int FRAME_MS = 17;

    /** 老格式每步之后塞的中立空隙；帧写法不塞，帧与帧紧挨着 */
    public static final int LEGACY_GAP = 24;

    /** 原生端 gMacro 的步数上限，超了会被截断 */
    public static final int MAX_STEPS = 128;

    /** 四个端口，每个端口各有一张独立的连招表 */
    public static final int PADS = 4;

    /** 选连招时按游戏分组，第一组是通用手势 */
    public static final String[] GAMES = {"三国战纪"};

    /** {game, name, sequence}; short segments only, long chains are composed by hand. Directions face left and are mirrored while R1 is held. */
    private static final String[][] PRESETS = {
            /* One cell is 17 ms. These six were tuned on the device against 三国战纪: an attack is held
               9 frames (153 ms) and released 9 frames, which is what the game accepts — 51/34 ms looked
               fine in the log and came out as a 2-hit combo. A dash is the exception: its two direction
               taps are 3 frames each (51 ms, 51 ms apart) so the double-tap registers. */
            {"三国战纪", "普攻 3 段", "A|@8|·|@8|A|@8|·|@8|A|@8|·|@8"},
            {"三国战纪", "上挑", "6+A|@8|·|@8|A|@8|·|@8"},
            {"三国战纪", "跳攻", "B|@8|·|@8|A|@8|·|@8"},
            {"三国战纪", "下蹲攻击", "2+B|@8|·|@8|A|@8|·|@8"},
            {"三国战纪", "冲刺 66A", "6|@2|·|@2|6|@2|·|@2|A|@8|·|@8"},
            {"三国战纪", "反向冲刺 44A", "4|@2|·|@2|4|@2|·|@2|A|@8|·|@8"},
    };

    private static Prefs sp(Context c) {
        return new SpPrefs(c, "macros");
    }

    /** 端口号收进 0..PADS-1：越界的调用当成最近的那个端口，别写出第 5 份表 */
    private static int padOf(int pad) {
        return Math.max(0, Math.min(PADS - 1, pad));
    }

    public static String name(Context c, int pad, int bit) { return name(sp(c), pad, bit); }

    public static String name(Prefs p, int pad, int bit) {
        if (bit < 0 || bit >= N) return "";
        return p.getString("p" + padOf(pad) + "cn" + bit, "");
    }

    public static String seq(Context c, int pad, int bit) { return seq(sp(c), pad, bit); }

    public static String seq(Prefs p, int pad, int bit) {
        if (bit < 0 || bit >= N) return "";
        /* 早先存进去的串里可能还有 _2 这种续帧写法，读出来就摊成空格子，界面与播放都只有一种写法 */
        return expand(p.getString("p" + padOf(pad) + "c" + bit, ""));
    }

    public static boolean has(Context c, int pad, int bit) { return has(sp(c), pad, bit); }

    public static boolean has(Prefs p, int pad, int bit) { return seq(p, pad, bit).trim().length() > 0; }

    public static void set(Context c, int pad, int bit, String name, String seq) {
        set(sp(c), pad, bit, name, seq);
    }

    public static void set(Prefs p, int pad, int bit, String name, String seq) {
        if (bit < 0 || bit >= N) return;
        int n = padOf(pad);
        p.edit()
                .putString("p" + n + "cn" + bit, name == null ? "" : name)
                .putString("p" + n + "c" + bit, seq == null ? "" : seq)
                .apply();
    }

    public static void clear(Context c, int pad, int bit) { clear(sp(c), pad, bit); }

    public static void clear(Prefs p, int pad, int bit) { set(p, pad, bit, "", ""); }

    /** 整张连招表归零；老数据搬家残留的键也一并清掉，只动 macros 这份设置 */
    public static void clearAll(Context c) { clearAll(sp(c)); }

    public static void clearAll(Prefs p) {
        Prefs.Batch e = p.edit();
        for (int pad = 0; pad < PADS; pad++) {
            for (int bit = 0; bit < N; bit++) e.remove("p" + pad + "cn" + bit).remove("p" + pad + "c" + bit);
        }
        /* 没有 pad 前缀的老键（换到肩键槽位之前存的），一并清掉 */
        for (int bit = 0; bit < N; bit++) e.remove("n" + bit).remove("s" + bit);
        e.remove("lastGame");
        e.apply();
    }

    /** 这个端口绑了几条 */
    public static int count(Context c, int pad) { return count(sp(c), pad); }

    public static int count(Prefs p, int pad) {
        int n = 0;
        for (int i = 0; i < N; i++) if (seq(p, pad, i).trim().length() > 0) n++;
        return n;
    }

    /** 任意端口绑过任何一条，决定原生端要不要带 MACRO 字段 */
    public static boolean any(Context c) { return any(sp(c)); }

    public static boolean any(Prefs p) {
        for (int pad = 0; pad < PADS; pad++) if (count(p, pad) > 0) return true;
        return false;
    }

    /** 上次在弹层里翻到哪一组，下次打开还站这一组，不用每次都从「通用」找起 */
    public static int lastGame(Context c) { return lastGame(sp(c)); }

    public static int lastGame(Prefs p) {
        int g = p.getInt("lastGame", 0);
        return g < 0 || g >= GAMES.length ? 0 : g;
    }

    public static void setLastGame(Context c, int g) { setLastGame(sp(c), g); }

    public static void setLastGame(Prefs p, int g) {
        if (g < 0) return;
        if (g >= GAMES.length) return;
        p.edit().putInt("lastGame", g).apply();
    }

    public static List<String[]> presetsOf(String game) {
        List<String[]> l = new ArrayList<>();
        /* 只给一份（朝左）。要反过来打，按住 R1 触发就行，不必再存两份 */
        for (String[] p : PRESETS) if (p[0].equals(game)) l.add(p);
        return l;
    }

    /** 左右镜像：只翻左右向的方向字符，上下和按键原样保留 */
    public static String mirror(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '4': b.append('6'); break;
                case '6': b.append('4'); break;
                case '1': b.append('3'); break;
                case '3': b.append('1'); break;
                case '7': b.append('9'); break;
                case '9': b.append('7'); break;
                default:  b.append(ch);
            }
        }
        return b.toString();
    }

    /* ---------------- 解析 ---------------- */

    /** 一步：方向（-1/0/1 各轴）+ 按钮位图 + 时长 + 走完插入的中立空隙 */
    public static class Step {
        public int hatX, hatY, bits, ms, gap;

        Step(int hx, int hy, int b, int ms, int gap) {
            hatX = hx;
            hatY = hy;
            bits = b;
            this.ms = ms;
            this.gap = gap;
        }
    }

    private static int bitOf(String t) {
        switch (t) {
            case "△": case "T": return 2;
            case "○": case "O": return 1;
            case "✕": case "X": return 0;
            case "□": case "S": return 3;
            case "L1": return 4;
            case "R1": return 5;
            case "L2": return 6;
            case "R2": return 7;
            case "L3": return 8;
            case "R3": return 9;
            default: return -1;
        }
    }

    private static int[] hatOf(String t) {
        switch (t) {
            case "↑": case "U": return new int[]{0, -1};
            case "↓": case "D": return new int[]{0, 1};
            case "←": case "L": return new int[]{-1, 0};
            case "→": case "R": return new int[]{1, 0};
            case "↖": case "UL": return new int[]{-1, -1};
            case "↗": case "UR": return new int[]{1, -1};
            case "↙": case "DL": return new int[]{-1, 1};
            case "↘": case "DR": return new int[]{1, 1};
            default: return null;
        }
    }

    /** 帧写法里的一格：数字是方向（小键盘 2468 为主，1/3/7/9 是斜向），字母是面键 */
    private static int[] cellOf(String t) {
        int hx = 0, hy = 0, bits = 0;
        for (String a : t.split("\\+")) {
            if (a.length() == 0) continue;
            switch (a) {
                case "A": bits |= 1 << 0; continue;   /* 攻击 ✕ */
                case "B": bits |= 1 << 1; continue;   /* 跳跃 ○ */
                case "C": bits |= 1 << 2; continue;   /* 道具 △ */
                case "D": bits |= 1 << 3; continue;   /* 换剑 □ */
                case "1": hx = -1; hy = 1; continue;
                case "2": hx = 0; hy = 1; continue;
                case "3": hx = 1; hy = 1; continue;
                case "4": hx = -1; hy = 0; continue;
                case "6": hx = 1; hy = 0; continue;
                case "7": hx = -1; hy = -1; continue;
                case "8": hx = 0; hy = -1; continue;
                case "9": hx = 1; hy = -1; continue;
                default: break;
            }
            int[] h = hatOf(a);
            if (h != null) { hx = h[0]; hy = h[1]; continue; }
            int b = bitOf(a);
            if (b >= 0) bits |= 1 << b;
        }
        if (hx == 0 && hy == 0 && bits == 0) return null;
        return new int[]{hx, hy, bits};
    }

    private static int numOf(String s, int dft) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return dft; }
    }

    /**
     * 帧写法：一格一帧，每格是这一帧的完整状态。
     * `·` 空帧（这一帧什么都没按）、`-` 也当空帧（老写法）、空白格沿用上一格、
     * `@n` 上一格再延续 n 帧（前面是空帧就等于「延时 n 帧」）、`_n` 老写法的续 n 帧。
     * `X@n` attaches the repeat to the cell itself, so `·@11` is a 12-frame release.
     */
    private static List<Step> parseFrames(String seq) {
        List<Step> out = new ArrayList<>();
        int hx = 0, hy = 0, bits = 0;
        /* 首尾的 | 只是收尾标点，不当一格用，否则 6|@2| 会平白多出一帧 */
        String body = seq.trim();
        while (body.startsWith("|")) body = body.substring(1);
        while (body.endsWith("|")) body = body.substring(0, body.length() - 1);
        for (String raw : body.split("\\|", -1)) {
            String t = raw.trim();
            if (t.length() == 0) {                       /* 空白格：沿用上一格 */
                out.add(new Step(hx, hy, bits, FRAME_MS, 0));
                continue;
            }
            if (t.charAt(0) == '@') {                     /* 延续上一格 n 帧 */
                int n = Math.max(1, numOf(t.substring(1), 1));
                if (n > 180) {                            /* 老串里的 @25 是毫秒，认出来当停顿 */
                    out.add(new Step(hx, hy, bits, n, 0));
                    continue;
                }
                n = Math.min(64, n);
                for (int i = 0; i < n; i++) out.add(new Step(hx, hy, bits, FRAME_MS, 0));
                continue;
            }
            if (t.charAt(0) == '_') {                     /* 续 n 个空格子 */
                int n = Math.max(1, Math.min(64, numOf(t.substring(1), 1)));
                for (int i = 0; i < n; i++) out.add(new Step(hx, hy, bits, FRAME_MS, 0));
                continue;
            }
            /* `6@2` and `·@11`: the cell itself repeats n more frames — an empty cell included — which is
               what a standalone `@n` has always meant */
            int rep = 0;
            int atSign = t.indexOf('@');
            if (atSign > 0) {
                rep = Math.max(0, Math.min(64, numOf(t.substring(atSign + 1), 0)));
                t = t.substring(0, atSign);
            }
            if (t.equals("·") || t.equals(".") || t.equals("-")) {   /* empty cell: everything released */
                hx = 0; hy = 0; bits = 0;
                for (int i = 0; i <= rep; i++) out.add(new Step(0, 0, 0, FRAME_MS, 0));
                continue;
            }
            int[] c = cellOf(t);
            if (c == null) continue;
            hx = c[0]; hy = c[1]; bits = c[2];
            for (int i = 0; i <= rep; i++) out.add(new Step(hx, hy, bits, FRAME_MS, 0));
        }
        return out;
    }

    /** 把一串符号拆成时间轴；认不出的字直接跳过，不抛异常 */
    public static List<Step> parse(String seq) {
        List<Step> out = new ArrayList<>();
        if (seq == null) return out;
        if (seq.indexOf('|') >= 0) return parseFrames(seq);
        /* "A + B" 与 "A+B" 是一个意思：手写时常在 + 两边带空格，
           不折叠就会被拆成两步（A 一步、B 一步），同一帧同时按变成了先后按 */
        String s = seq.replaceAll("\\s*\\+\\s*", "+").trim();
        if (s.length() == 0) return out;
        String[] parts = s.split("[\\s,，、;；]+");
        boolean anyExplicit = false;
        for (String p : parts) {
            /* 这一步按多久：写在符号后面，比如 ↑+✕@25（420 毫秒后才吃下一段） */
            int explicit = -1;
            int at = p.lastIndexOf('@');
            if (at > 0) {
                try { explicit = Integer.parseInt(p.substring(at + 1).trim()); } catch (Exception ignored) { }
                /* @ 后面不管读没读出数字，这一段都要切掉：@0 只是没写节奏，
                   留着 "@0" 会让这一步认不出符号，动作被静默丢掉 */
                p = p.substring(0, at);
            }
            int hx = 0, hy = 0, bits = 0;
            String[] sub = p.split("\\+");
            for (String t : sub) {
                if (t.length() == 0) continue;
                /* 和帧写法用同一套认法：↑↓←→、数字 2468、ABCD、L1/R1 都认。
                   以前这里只认箭头，手写 "8+A" 会被当成没方向 */
                int[] c = cellOf(t);
                if (c == null) continue;
                /* 逐段合并，不能整组覆盖：cellOf("8") 是 (0,-1)、cellOf("A") 是 (0,0,bits)，
                   覆盖会把前面解析出来的方向抹掉 */
                if (c[0] != 0) hx = c[0];
                if (c[1] != 0) hy = c[1];
                bits |= c[2];
            }
            if (hx == 0 && hy == 0 && bits == 0) continue;
            out.add(new Step(hx, hy, bits, explicit > 0 ? explicit : 70, LEGACY_GAP));
            if (explicit > 0) anyExplicit = true;
        }
        /* 没有任何节奏标记：最后一步多停一点，收招不会连得太紧 */
        if (!anyExplicit && !out.isEmpty()) out.get(out.size() - 1).ms = 110;
        return out;
    }

    /** 这条连招跑完要多久（毫秒），界面上给个总时长比堆一串符号直观 */
    public static int totalMs(String seq) {
        int t = 0;
        for (Step s : parse(seq)) t += s.ms + s.gap;
        return t;
    }

    /** 老写法里的 _n（续 n 帧）摊成空格子：A|_2 → A||，从此串里不再出现下划线 */
    public static String expand(String s) {
        if (s == null || s.indexOf('_') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '_') {
                int j = i + 1, n = 0;
                while (j < s.length() && Character.isDigit(s.charAt(j))) {
                    n = n * 10 + (s.charAt(j) - '0');
                    j++;
                }
                if (n > 0) {
                    for (int k = 0; k < n - 1; k++) sb.append('|');   /* 前面那个 | 已经写过了 */
                    i = j - 1;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** 一帧的写法：方向在前、面键在后，都按 + 连起来；什么都没按就是空 */
    private static String cellText(Step s) {
        StringBuilder sb = new StringBuilder(8);
        int hx = s.hatX, hy = s.hatY;
        if (hx != 0 || hy != 0) {
            char d;
            if (hx == 0) d = hy < 0 ? '8' : '2';
            else if (hy == 0) d = hx < 0 ? '4' : '6';
            else if (hx < 0) d = hy < 0 ? '7' : '1';
            else d = hy < 0 ? '9' : '3';
            sb.append(d);
        }
        String[] nm = {"A", "B", "C", "D", "L1", "R1", "L2", "R2", "L3", "R3", "ST", "SE"};
        for (int i = 0; i < nm.length; i++) {
            if ((s.bits & (1 << i)) == 0) continue;
            if (sb.length() > 0) sb.append('+');
            sb.append(nm[i]);
        }
        return sb.toString();
    }

    /** 显示用的写法：按帧回显，连续相同的帧收成 @n；空帧写成 · */
    public static String pretty(String seq) {
        if (seq == null) return "";
        if (seq.indexOf('|') < 0) return seq.replaceAll("@\\d+", "").replaceAll("\\s+", " ").trim();
        List<Step> l = parse(seq);
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < l.size()) {
            Step a = l.get(i);
            int j = i + 1;
            while (j < l.size() && l.get(j).hatX == a.hatX && l.get(j).hatY == a.hatY
                    && l.get(j).bits == a.bits && l.get(j).ms == a.ms) j++;
            int run = j - i;
            if (sb.length() > 0) sb.append('|');
            String c = cellText(a);
            sb.append(c.length() == 0 ? "·" : c);
            if (run > 1) sb.append("|@").append(run - 1);   /* 6|@2 ：这一格再延续 2 帧 */
            i = j;
            if (sb.length() > 72) { sb.append('…'); break; }
        }
        return sb.toString();
    }

    /** 给原生端的时间轴编码：hx,hy,bits,ms,gap|... */
    public static String encode(String seq) {
        List<Step> l = parse(seq);
        StringBuilder sb = new StringBuilder();
        int n = Math.min(l.size(), MAX_STEPS);
        for (int i = 0; i < n; i++) {
            Step s = l.get(i);
            if (i > 0) sb.append('|');
            sb.append(s.hatX).append(',').append(s.hatY).append(',')
              .append(s.bits).append(',').append(s.ms).append(',').append(s.gap);
        }
        return sb.toString();
    }
}
