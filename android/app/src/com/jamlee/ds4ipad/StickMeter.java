package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PathEffect;
import android.graphics.RectF;
import android.view.View;

import com.jamlee.ds4ipad.core.StickMath;

/**
 * Live stick readout for the mapping screen, traced from the proposal's 120x120 SVG.
 *
 * Ring colour is the only state that matters while mapping: inside the dead zone the knob is drawn
 * in warn, outside in good, so a drifting stick is visible without reading numbers.
 */
public class StickMeter extends View {

    private static final float VB = 120f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float x, y;
    private boolean dead = true;

    public StickMeter(Context c) {
        super(c);
        fill.setStyle(Paint.Style.FILL);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1f);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2f);
        knob.setStyle(Paint.Style.FILL);
    }

    /** @param deadZone in the same -1…1 units as the axes, from the saved dead zone setting */
    public void set(float x, float y, float deadZone) {
        this.x = StickMath.clampUnit(x);
        this.y = StickMath.clampUnit(y);
        dead = StickMath.insideDeadZone(this.x, this.y, deadZone);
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

        ring.setColor(dead ? Ui.WARN : Ui.GOOD);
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
