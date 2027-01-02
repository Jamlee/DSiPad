package com.jamlee.ds4ipad.core;

/**
 * 数据口上的手柄帧：{@code DS4P <位号> <序号> <状态> K}。
 *
 * 前缀 DS4P 的解析在 dsipadd / rdmfi 里，早于 protocol.json，只此一处写在安卓这边；
 * 单独拎出来是为了让用例能断言真正发出去的字节，而不是断言「调用了发送」。
 */
public final class PadFrame {

    public static final String TOK = "DS4P ";

    private PadFrame() {
    }

    /**
     * 实体手柄的帧：末尾 {@code K}（keyboard / 实机手柄）。
     *
     * @param port  0 起的位号，见 {@link SlotPort}
     * @param seq   自增序号
     * @param state 按键位 + 摇杆 + 十字键，见 PadBus
     */
    public static String packet(int port, long seq, String state) {
        return frame(port, seq, state, 'K');
    }

    /**
     * 屏幕上那只虚拟手柄的帧：末尾 {@code V}。
     *
     * <p>两者只差最后一个字符，iPad 用它就是卡片徽标上的「实体 / 屏幕」——所以这行拼法不能各写
     * 一份：曾经 PadBus 拼 {@code K}、VirtualPadActivity 自己拼 {@code V}，两条路各自演化，改一边
     * 另一边不会红。现在都从这里出，{@code test/golden/pad_frame.txt} 逐字节钉住。
     */
    public static String virtualPacket(int port, long seq, String state) {
        return frame(port, seq, state, 'V');
    }

    private static String frame(int port, long seq, String state, char src) {
        return TOK + port + " " + seq + " " + state + " " + src;
    }

    /**
     * 放掉一个位号：iPad 收到就把那只假手柄断开并删除。
     *
     * @param port 0 起的位号
     */
    public static String gone(int port) {
        return Proto.TOK_GONE + port;
    }

    /**
     * The port inside a GONE line, or -1 when the line is something else.
     *
     * <p>The sender needs it back after a failed send: GONE is the one message whose loss is
     * permanent (the card on the iPad stays forever), so it has to be re-queued on the slot that
     * owned the port — and that needs the port parsed out of the very line that failed.
     */
    public static int gonePort(String msg) {
        if (msg == null || !msg.startsWith(Proto.TOK_GONE)) return -1;
        try {
            return Integer.parseInt(msg.substring(Proto.TOK_GONE.length()).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}