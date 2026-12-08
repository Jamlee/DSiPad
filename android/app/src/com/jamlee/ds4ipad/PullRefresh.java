package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.jamlee.ds4ipad.core.PullGesture;

/**
 * 极简下拉刷新：内容在顶部时向下拉，松手刷新一次。
 * 不依赖 appcompat / SwipeRefreshLayout。
 *
 * 「拖到哪算准备刷新、松手算不算数」这条规则在 core/PullGesture 里，这里只负责画：
 * 位移、透明度、提示语都从它读。规则出错时 PC 上的用例先红，不用靠手指试。
 */
public class PullRefresh extends FrameLayout {

    public interface Listener {
        /** 开始刷新；完成后必须调用 {@link PullRefresh#done()} */
        void onRefresh();
    }

    private final TextView head;
    private final ScrollView content;
    private final int trigger;
    private final PullGesture gesture;

    private Listener listener;

    public PullRefresh(Context c, ScrollView content) {
        super(c);
        this.content = content;
        trigger = Ui.dp(c, 56);
        gesture = new PullGesture(trigger);

        head = Ui.label(c, L.s("下拉刷新手柄", "Pull to refresh pads"), 13, Ui.SUB, false);
        head.setGravity(Gravity.CENTER);
        head.setAlpha(0f);
        addView(head, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 48)));

        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setBackgroundColor(Color.TRANSPARENT);
    }

    public void setListener(Listener l) { listener = l; }

    /** 刷新完成，收起 */
    public void done() {
        /* 没有正在进行的刷新就别动：这一下只可能是上一次刷新迟到的收尾
           （扫描回调、1.5 秒兜底都还在路上）。它要是照样把位移和提示语清掉，
           恰好落在下一次下拉中间，用户看到的就是「刚拉到一半，提示自己缩回去了」。 */
        if (!gesture.refreshing()) return;
        gesture.finish();
        content.animate().translationY(0).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        head.animate().alpha(0f).setDuration(160).start();
        head.setText(L.s("下拉刷新手柄", "Pull to refresh pads"));
    }

    private boolean atTop() { return content.getScrollY() <= 0; }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                return gesture.begin(e.getY());
            case MotionEvent.ACTION_MOVE:
                return gesture.capture(e.getY(), atTop());
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                gesture.drag(e.getY());
                content.setTranslationY(gesture.offset());
                head.setAlpha(gesture.progress());
                head.setText(gesture.armed() ? L.s("松开重新扫描", "Release to rescan")
                                             : L.s("下拉刷新手柄", "Pull to refresh pads"));
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (gesture.release() == PullGesture.Release.REFRESH) {
                    head.setText(L.s("重新扫描手柄…", "Rescanning pads…"));
                    head.setAlpha(1f);
                    content.animate().translationY(trigger * 0.7f).setDuration(160).start();
                    if (listener != null) listener.onRefresh();
                } else {
                    done();
                }
                return true;
        }
        return true;
    }
}