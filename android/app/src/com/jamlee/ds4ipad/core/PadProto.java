package com.jamlee.ds4ipad.core;

/**
 * 9000 端口上的文本协议：iPad 的探针与皮肤下发。
 *
 *   PING <n>     → "PONG <n>"   dsipadd 按手柄分路量 RTT，rdmfi 的延时浮窗只认这个
 *   PING         → "STATUS"     老探针：不带端口号，只问通不通
 *   THEME <name> → 不回包       回了会被 iPad 当成探针应答；皮肤走 onRemoteTheme
 *   其它/空      → "STATUS"
 *
 * 所有包都是单行 ASCII，容错策略是"看不懂就回 STATUS"，绝不抛异常 ——
 * UDP 没有重传，应答线程被打断一次，iPad 上延时就会永久变成 "--"。
 */
public final class PadProto {

    public static final String STATUS = Proto.TOK_STATUS;
    public static final String PING   = Proto.TOK_PING;
    public static final String PONG   = Proto.TOK_PONG;
    public static final String THEME  = Proto.TOK_THEME;

    private PadProto() { }

    /** THEME 包的皮肤名；不是 THEME 包返回 null */
    public static String themeOf(String raw) {
        if (raw == null) return null;
        String txt = raw.trim();
        if (!txt.startsWith(THEME)) return null;
        return txt.substring(THEME.length()).trim();
    }

    /** 要回的内容；null 表示这个包不需要回 */
    public static String reply(String raw) {
        if (raw == null) return STATUS;
        String txt = raw.trim();
        if (txt.startsWith(THEME)) return null;
        if (txt.startsWith(PING)) {
            /* 端口号原样抄回去。dsipadd 用 sscanf("PONG %d") 并且要求 back == p，
               少一个字符它就不认，于是 gRtt[p] 永远是 0。
               PING 自带尾随空格，trim 之后还能 startsWith 它的串一定比它长，所以不需要再判长度；
               光一个 "PING" 在这里落到下面的 STATUS。 */
            return PONG + txt.substring(PING.length()).trim();
        }
        return STATUS;
    }
}
