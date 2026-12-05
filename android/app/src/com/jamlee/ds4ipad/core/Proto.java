package com.jamlee.ds4ipad.core;

/**
 * 自动生成，不要手改。
 * 源：protocol.json    生成器：test/gen_proto.py
 * 门禁会重新生成一遍并比对，手改会被打回。
 */
public final class Proto {

    /** 安卓 → iPad 数据口：dsipadd 收帧，App 的 PadBus 也 bind 这个口应答探针、接 FORGET */
    public static final int PORT_DATA = 9000;
    /** 虚拟手柄（iPad 侧） */
    public static final int PORT_VIRTUAL = 9001;
    /** 中继 relay（iPad 侧） */
    public static final int PORT_RELAY = 9002;
    /** rdmfi 收帧口 + dsipadd 推 RTT 的目标口（本机回环） */
    public static final int PORT_RDMFI = 9003;
    /** dsipadd 镜像给 DsiPad App 的入口，安卓换主题也走这里 */
    public static final int PORT_APP = 9009;

    /** 按端口分路的探针，iPad 每 0.5s 发一次 */
    public static final String TOK_PING = "PING ";
    /** 尾随空格不能少：dsipadd 用 sscanf("PONG %d") 且要求 back == 端口号 */
    public static final String TOK_PONG = "PONG ";
    /** 老探针：不带端口号，只问通不通 */
    public static final String TOK_STATUS = "STATUS";
    /** 两端互相下皮肤 */
    public static final String TOK_THEME = "THEME ";
    /** 整张连招帧表一包发过去 */
    public static final String TOK_MTRIG = "MTRIG ";
    /** 安卓让 iPad 把某个 App 拉到前台，守护进程认这个包，不转发 */
    public static final String TOK_OPEN = "OPEN ";

    private Proto() { }
}
