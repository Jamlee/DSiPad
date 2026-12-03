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

/**
 * 极简下拉刷新：内容在顶部时向下拉，松手刷新一次。
 * 不依赖 appcompat / SwipeRefreshLayout。
 */
public class PullRefresh extends FrameLayout {

    public interface Listener {
        /** 开始刷新；完成后必须调用 {@link PullRefresh#done()} */
        void onRefresh();
    }

    private final TextView head;
    private final ScrollView content;
    private final int trigger;

    private boolean refreshing;
    private float downY;
    private float dy;

    private Listener listener;

    public PullRefresh(Context c, ScrollView content) {
        super(c);
        this.content = content;
        trigger = Ui.dp(c, 56);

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
        refreshing = false;
        dy = 0;
        content.animate().translationY(0).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        head.animate().alpha(0f).setDuration(160).start();
        head.setText(L.s("下拉刷新手柄", "Pull to refresh pads"));
    }

    private boolean atTop() { return content.getScrollY() <= 0; }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        if (refreshing) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                dy = 0;
                return false;
            case MotionEvent.ACTION_MOVE:
                if (atTop() && e.getY() - downY > trigger * 0.6f) return true;
                return false;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                dy = e.getY() - downY;
                if (dy < 0) dy = 0;
                if (dy > trigger * 1.8f) dy = trigger * 1.8f;
                content.setTranslationY(dy);
                head.setAlpha(Math.min(1f, dy / (float) trigger));
                head.setText(dy >= trigger ? L.s("松开重新扫描", "Release to rescan")
                                          : L.s("下拉刷新手柄", "Pull to refresh pads"));
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dy >= trigger) {
                    refreshing = true;
                    head.setText(L.s("重新扫描手柄…", "Rescanning pads…"));
                    head.setAlpha(1f);
                    content.animate().translationY(trigger * 0.7f).setDuration(160).start();
                    if (listener != null) listener.onRefresh();
                } else {
                    done();
                }
                dy = 0;
                return true;
        }
        return true;
    }
}
