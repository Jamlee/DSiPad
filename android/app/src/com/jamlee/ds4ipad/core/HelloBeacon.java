package com.jamlee.ds4ipad.core;

/**
 * 报到：{"HELLO" + 型号} 每 5 秒往 App 口（9009）发一条。
 *
 * 为什么必须有这条：iPad 一重启，它记的设备表就是空的，而换肤是它主动发给手机的动作——
 * 手机不报一次到，iPad 永远不知道该往哪台机器发，表现就是「换了皮肤，手机纹丝不动」。
 * 这条曾经只存在于 iPad 的后台线程里，测试只能靠两台真机才看得见；搬到这里以后，
 * 「多久发一次、发到哪个口」在 JVM 上就能断言。
 */
public final class HelloBeacon {

    /** 5 秒：够快，iPad 重启后最多等这么久；也不会把 UDP 打成噪声。 */
    public static final long EVERY_MS = 5000;

    private final Transport out;
    private final String model;
    private final Repeat gate;

    /**
     * @param out   发出去的通道
     * @param model 机型名，原样跟在 HELLO 后面；iPad 拿它填卡片
     */
    public HelloBeacon(Transport out, String model) {
        this(out, model, EVERY_MS);
    }

    public HelloBeacon(Transport out, String model, long everyMs) {
        this.out = out;
        this.model = model == null ? "" : model;
        this.gate = new Repeat(everyMs);
    }

    /**
     * 每一拍调一次。
     *
     * @return true 表示这一拍真的发出去了一条
     */
    public boolean beat(long nowMs) {
        if (!gate.due(nowMs)) return false;
        return out.send(Proto.TOK_HELLO + model, Proto.PORT_APP);
    }

    /** 报文原文，不发送。报告和日志里要显示「本该发什么」时用它。 */
    public String text() {
        return Proto.TOK_HELLO + model;
    }
}
