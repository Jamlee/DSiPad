package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import com.jamlee.ds4ipad.core.TriggerScale;

/**
 * One trigger travel bar, as drawn in the proposal: 7dp track in card2, fill from accentInk to
 * accent2Ink so the bar stays readable on both light and dark cards.
 */
public class TriggerBar extends View {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();

    private float value;      /* 0…100 */
    private int lastW = -1;

    public TriggerBar(Context c) {
        super(c);
        fill.setStyle(Paint.Style.FILL);
        track.setStyle(Paint.Style.FILL);
    }

    public void set(float v) {
        float c = TriggerScale.clampPercent(v);
        if (!TriggerScale.moved(value, c)) return;
        value = c;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = Ui.dp(getContext(), 7);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas cv) {
        float w = getWidth(), h = getHeight(), r = h / 2f;
        track.setColor(Ui.CARD_HI);
        box.set(0, 0, w, h);
        cv.drawRoundRect(box, r, r, track);

        if (value <= 0f) return;
        float fw = Math.max(h, w * value / 100f);
        if (lastW != getWidth()) {
            lastW = getWidth();
            fill.setShader(new LinearGradient(0, 0, w, 0, Ui.ACCENT_INK, Ui.ACCENT,
                    Shader.TileMode.CLAMP));
        }
        box.set(0, 0, fw, h);
        cv.drawRoundRect(box, r, r, fill);
    }
}
