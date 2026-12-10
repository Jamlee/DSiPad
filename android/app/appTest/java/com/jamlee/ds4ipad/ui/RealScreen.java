package com.jamlee.ds4ipad.ui;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A case that only a real screen can judge, so an AVD is told to leave it out.
 *
 * <p>Turning the tablet asks the window manager to lay the window out again in the other
 * orientation. A headless emulator reports the new rotation and keeps the window at 320x640, so
 * the case reads a portrait decor and fails on a product that is fine. The case still runs in the
 * phone suite; CI passes it in as {@code notAnnotation}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface RealScreen {
}