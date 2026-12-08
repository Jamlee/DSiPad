package com.jamlee.ds4ipad.core;

/**
 * 往外发一条文本的去处：真的是 UDP，测试里是一个记账的假实现。
 *
 * 存在的理由只有一个：模块的行为（多久发一次、发到哪个口、没绑定时发不发）要能在 JVM 上验，
 * 不能每条都得插一台 iPad。所以把「决定发什么」和「怎么发出去」分开——前者是纯逻辑，
 * 后者由这个接口承接。
 */
public interface Transport {

    /**
     * 发一条。
     *
     * @param text 原样发出去的文本
     * @param port 目标端口
     * @return true 表示确实交给了网络；没绑定 iPad、socket 掉了都返回 false，不抛异常
     */
    boolean send(String text, int port);
}
