package com.jamlee.ds4ipad.core;

/**
 * 下拉刷新的手势判定：拖到哪算「准备刷新」，松手算不算数。
 *
 * 抽出来的理由和 Compass 一样：这是「用户做了这个动作，机器该有什么反应」的规则，
 * 埋在一个 View 的 onTouchEvent 里就只能靠手指试。放在 core 里，PC 上就能验：
 * 阈值上下各一条、松手与取消各一条、刷新中不许叠加一条。
 *
 * 单位由调用方给（这里按像素算，trigger 是换算好的 56dp）：
 *   位移 > trigger * CAPTURE 才开始接手势（拦得太早，列表就没法正常滚动）
 *   位移 >= trigger 松手才刷新（差一点也不刷，免得轻轻一碰就转圈）
 *   位移最多画到 trigger * MAX，手指继续往下拉，回弹也不会更远
 */
public final class PullGesture {

    /** 开始接管手势的位移比例：0.6 个 trigger */
    public static final float CAPTURE = 0.6f;

    /** 位移上限比例：1.8 个 trigger */
    public static final float MAX = 1.8f;

    /** 松手后的结论 */
    public enum Release {
        /** 没到阈值、或本来就在刷新：什么都不做 */
        NONE,
        /** 开始刷新，调用方必须回调 {@link #finish()} */
        REFRESH
    }

    private final float trigger;
    private boolean refreshing;
    private float downY;
    private float dy;

    /**
     * @param trigger 触发刷新的位移（像素），由调用方把 56dp 换算好
     */
    public PullGesture(float trigger) {
        this.trigger = trigger;
    }

    /** ACTION_DOWN：记下起点。按下本身永远不接管，列表要能正常滚 */
    public boolean begin(float y) {
        downY = y;
        dy = 0;
        return false;
    }

    /** onInterceptTouchEvent 的 ACTION_MOVE：够远了才从列表手里抢过来 */
    public boolean capture(float y, boolean atTop) {
        if (refreshing) return false;
        return atTop && y - downY > trigger * CAPTURE;
    }

    /** 接管之后的 ACTION_MOVE：记位移，返回给界面画 */
    public void drag(float y) {
        dy = y - downY;
        if (dy < 0) dy = 0;
        if (dy > trigger * MAX) dy = trigger * MAX;
    }

    /** ACTION_UP / ACTION_CANCEL：给结论，并把位移清零 */
    public Release release() {
        Release r = (!refreshing && dy >= trigger) ? Release.REFRESH : Release.NONE;
        if (r == Release.REFRESH) refreshing = true;
        dy = 0;
        return r;
    }

    /** 刷新结束（调用方在数据到位后调）：收起指示条，允许下一次下拉 */
    public void finish() {
        refreshing = false;
        dy = 0;
    }

    public boolean refreshing() {
        return refreshing;
    }

    /** 当前位移（像素），画内容的下移用 */
    public float offset() {
        return dy;
    }

    /** 0..1，画指示条的透明度用 */
    public float progress() {
        return dy >= trigger ? 1f : dy / trigger;
    }

    /** 提示语该说「松开重新扫描」了吗 */
    public boolean armed() {
        return dy >= trigger;
    }
}