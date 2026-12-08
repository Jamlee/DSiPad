package com.jamlee.ds4ipad.core;

/**
 * 这台手机认的是哪台 iPad：名字（身份）、地址、端口，三样一起决定「能不能发」。
 *
 * 抽出来的原因很实际：绑定/重设过去写在界面回调里，能测的只有「点得动」，测不了
 * 「重设之后还会不会往旧地址发包」。后者才是真会出事的地方——别人的 iPad 上凭空动一下。
 */
public final class Binding {

    private final String name;
    private final String ip;
    private final int port;

    private Binding(String name, String ip, int port) {
        this.name = name == null ? "" : name;
        this.ip = ip == null ? "" : ip;
        this.port = port;
    }

    public static Binding of(String name, String ip, int port) {
        return new Binding(name, ip, port);
    }

    /** 没绑定：界面上是扫描/手填，数据上是一个包都不发。 */
    public static Binding none() {
        return new Binding("", "", 0);
    }

    /** 扫描里选中一台：名字和地址一起写进去。 */
    public Binding choose(String ip, String name) {
        return new Binding(name, ip, port);
    }

    /** 手填地址后先问一句 WHOAMI：回了名字才算绑定，没回就还当没绑定。 */
    public Binding manual(String ip, int port, String nameFromHere) {
        if (nameFromHere == null || nameFromHere.length() == 0) return this;
        return new Binding(nameFromHere, ip, port);
    }

    /** 重设：名字和地址一起清掉。只清名字的话，闸门以为还指着旧地址，包会继续往那边走。 */
    public Binding reset() {
        return new Binding("", "", port);
    }

    public boolean bound() {
        return name.length() > 0 && ip.length() > 0;
    }

    /** 发包目标；没绑定时是 null，调用方据此不发。 */
    public String target() {
        return bound() ? ip : null;
    }

    public String name() {
        return name;
    }

    public int port() {
        return port;
    }
}
