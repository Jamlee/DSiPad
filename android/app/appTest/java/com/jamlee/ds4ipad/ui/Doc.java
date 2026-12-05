package com.jamlee.ds4ipad.ui;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 一句人话说明，写进 Allure 的用例描述。
 * 报告生成时由 test\gate.py 从源码里读出来；没有就别写这个注解，报告里会空着（会被门禁点出来）。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface Doc {
    String value();
}
