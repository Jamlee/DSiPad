package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PathEffect;
import android.graphics.RectF;
import android.view.View;

import com.jamlee.ds4ipad.core.Stick8;
import com.jamlee.ds4ipad.core.StickMath;

/**
 * Live stick readout for the mapping screen, traced from the proposal's 120x120 SVG.
 *
 * The ring is the one thing worth looking at while mapping: it takes the colour of what the phone
 * is about to send — good when a direction comes out of {@link Stick8}, warn when nothing does.
 * Reading a direction off this is reading the wire, not an approximation of it.
 */
public class StickMeter extends View {

    private static final float VB = 120f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] dir = new float[2];

    private float x, y;
    private boolean neutral = true;

    public StickMeter(Context c) {
        super(c);
        fill.setStyle(Paint.Style.FILL);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1f);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2f);
        knob.setStyle(Paint.Style.FILL);
    }

    /** @param x @param y in the same -1…1 units as the axes */
    public void set(float x, float y) {
        this.x = StickMath.clampUnit(x);
        this.y = StickMath.clampUnit(y);
        Stick8.map(this.x, this.y, dir);
        neutral = dir[0] == 0f && dir[1] == 0f;
        invalidate();          /* cheap view: repaint on every sample, no diffing */
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(w, w);
    }

    @Override
    protected void onDraw(Canvas cv) {
        float k = getWidth() / VB;
        cv.save();
        cv.scale(k, k);

        fill.setColor(Ui.BG3);
        cv.drawCircle(60, 60, 54, fill);
        line.setColor(Ui.LINE2);
        cv.drawCircle(60, 60, 54, line);

        line.setColor(Ui.LINE2);
        line.setPathEffect(new android.graphics.DashPathEffect(new float[]{3f, 4f}, 0f));
        cv.drawCircle(60, 60, 35, line);
        line.setPathEffect((PathEffect) null);

        ring.setColor(neutral ? Ui.WARN : Ui.GOOD);
        cv.drawCircle(60, 60, 19, ring);

        line.setColor(Ui.LINE);
        cv.drawLine(60, 10, 60, 110, line);
        cv.drawLine(10, 60, 110, 60, line);

        /* 轴值 y 向下为正（AXIS_Y 下推是 +1），画布 y 也是向下为正，
           所以直接相加；早先写成 60 - y*46，整张饼上下镜像，1/4 与 2/3 象限全反 */
        float kx = 60 + x * 46, ky = 60 + y * 46;
        fill.setColor(Ui.ACCENT);
        cv.drawCircle(kx, ky, 7, fill);

        cv.restore();
    }
}
