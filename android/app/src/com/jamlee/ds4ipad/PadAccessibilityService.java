package com.jamlee.ds4ipad;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * 后台收手柄：App 不在前台时，系统只会把输入派给有焦点的窗口，
 * 所以靠无障碍服务接管按键与摇杆（Android 11 起 onMotionEvent 才有摇杆）。
 *
 * 用户在「设置 → 无障碍」里打开一次即可，之后锁屏、切后台都能用。
 * 前台时窗口事件也会走到同一份状态（PadBus 的 Slot），两边值一致，不会打架。
 */
public class PadAccessibilityService extends AccessibilityService {

    /** 服务真连上过就是最强的证据；ColorOS 的列表接口经常不给 serviceInfo */
    private static volatile boolean connected = false;

    /** 无障碍通道现在是不是开着：掉线时主界面要能一眼看出来 */
    public static boolean isEnabled(android.content.Context c) {
        if (connected) return true;
        try {
            android.view.accessibility.AccessibilityManager am =
                    (android.view.accessibility.AccessibilityManager)
                            c.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            for (android.accessibilityservice.AccessibilityServiceInfo i
                    : am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
                String id = i.getId();               /* "com.jamlee.ds4ipad/.PadAccessibilityService" */
                if (id != null && id.startsWith(c.getPackageName())) return true;
                if (i.getResolveInfo() != null && i.getResolveInfo().serviceInfo != null
                        && c.getPackageName().equals(i.getResolveInfo().serviceInfo.packageName)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /* Android 11 起才有"把摇杆/扳机也发给无障碍服务"，值固定为 0x400，
       老系统的 android.jar 里没有这个常量，所以直接写数值 */
    private static final int FLAG_SEND_MOTION_EVENTS = 0x00000400;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        connected = true;
        AccessibilityServiceInfo i = getServiceInfo();
        if (i != null) {
            i.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            i.flags |= FLAG_SEND_MOTION_EVENTS;
            try {
                /* 只订阅手柄类设备，别的输入不碰 */
                java.lang.reflect.Method m = AccessibilityServiceInfo.class
                        .getMethod("setMotionEventSources", int.class);
                m.invoke(i, android.view.InputDevice.SOURCE_JOYSTICK
                        | android.view.InputDevice.SOURCE_GAMEPAD);
            } catch (Throwable ignored) { }
            setServiceInfo(i);
        }
        PadBus.get().start(this);
        L.init(new Cfg(this).lang());
        android.util.Log.i("DSiPad", "accessibility taken over pad input");
    }

    private long lastMotLog = 0;
    private long lastKeyLog = 0;

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        long now = System.currentTimeMillis();
        lastEventMs = now;
        /* Every key event used to cost a string concat and a logcat write on the thread that
           dispatches it. The line is evidence that the channel is alive, nothing more, so it is
           rate-limited the same way the motion one is: the first event, then at most every 1.5 s. */
        if (now - lastKeyLog > 1500) {
            lastKeyLog = now;
            android.util.Log.i("DSiPad", "acc key dev=" + event.getDeviceId()
                    + " code=" + event.getKeyCode() + " act=" + event.getAction());
        }
        return PadBus.get().onKey(event);
    }

    private static volatile long lastEventMs = 0;

    /** 最近一次无障碍收到事件的时间，用来判断锁屏后通道是否还活着 */
    public static long lastEventMs() { return lastEventMs; }

    @Override
    public void onMotionEvent(MotionEvent event) {
        lastEventMs = System.currentTimeMillis();
        long now = System.currentTimeMillis();
        if (now - lastMotLog > 1500) {
            lastMotLog = now;
            android.util.Log.i("DSiPad", "acc motion dev=" + event.getDeviceId()
                    + " x=" + event.getAxisValue(MotionEvent.AXIS_X)
                    + " z=" + event.getAxisValue(MotionEvent.AXIS_Z));
        }
        PadBus.get().onMotion(event);
    }
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        connected = false;
        return super.onUnbind(intent);
    }
}
