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

    /** 手柄真名，低频：手机每 5 秒补一次，iPad 靠它在卡片上写名字 */
    public static final String TOK_NAME = "NAME ";
    /** 设备唯一 id，紧跟 NAME：iPad 靠「还是那只手柄」判重建卡片 */
    public static final String TOK_ID = "ID ";
    /** 换位号通知：iPad 把卡片挨到新位置，不重建 */
    public static final String TOK_MOVED = "MOVED ";
    /** 手机端删了这条记录：iPad 把卡片丢掉 */
    public static final String TOK_FORGET = "FORGET ";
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
    /** 安卓放掉一个位号：iPad 收到就断开并删掉那只假手柄。换 P 之后旧位号靠它退场，否则 iPad 上留一只永远不走的幽灵 */
    public static final String TOK_GONE = "GONE ";
    /** 安卓回到前台先问一次当前皮肤，iPad 回 THEME <key>；换肤那一下手机若在后台，这条能把两边追平 */
    public static final String TOK_THEMEQ = "THEME?";
    /** 安卓每 5 秒报到一次：iPad 重启后设备表是空的，没人发数据包它就不知道该往哪台手机发 THEME */
    public static final String TOK_HELLO = "HELLO ";

    private Proto() { }
}
