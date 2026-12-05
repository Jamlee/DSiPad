package com.jamlee.ds4ipad.core;

/**
 * 连招帧表的线格式。纯字符串拼装，不碰 Android，也不发包 —— 发包留在 PadBus。
 *
 * 拆出来的理由：一段报文能不能被 iPad 正确重放，是"行为"而不是"算术"，
 * 值得用一句人话描述、跑一条断言：按住 R1 出招时左右要翻、上下不能翻。
 * 如果这行拼装代码埋在 Java 服务的 send 调用旁边，就只能靠真机试。
 *
 * 格式：MTRIG <port> <x,y,bits,ms;x,y,bits,ms;...>
 *   x,y   -1/0/1
 *   bits  按键位，十六进制，见 KeyBits
 *   ms    这一步停多久（帧长 + 间隔）
 */
public final class MacroWire {

    private MacroWire() { }

    /**
     * @param frames 每步 {hatX, hatY, bits, holdMs}
     * @param flip   true = 左右镜像（按住 R1 时用）
     * @return 完整报文；空表返回 null，调用方据此不发包
     */
    public static String packet(int port, int[][] frames, boolean flip) {
        if (frames == null || frames.length == 0) return null;
        StringBuilder sb = new StringBuilder(320);
        sb.append(Proto.TOK_MTRIG).append(port).append(' ');
        for (int i = 0; i < frames.length; i++) {
            int[] f = frames[i];
            if (i > 0) sb.append(';');
            int hx = flip ? -f[0] : f[0];
            sb.append(hx).append(',').append(f[1]).append(',')
              .append(Integer.toHexString(f[2])).append(',')
              .append(f[3]);
        }
        return sb.toString();
    }
}
