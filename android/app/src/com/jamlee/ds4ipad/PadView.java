package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.HashMap;
import java.util.Map;

/**
 * 全屏虚拟手柄：左侧十字键、右侧 ○△□✕、上方 L1/R1、下方 START/SELECT。
 * 多点触控，纯几何绘制，暗色半透明，按下去亮蓝。
 *
 * 命中编码：100..103 十字键上下左右；0..3 面键；4/5 L1/R1；10/11 START/SELECT。
 */
public class PadView extends View {

    public interface Listener {
        void onState(int bits, int hatX, int hatY);
    }

    private static final int BIT_X = 0, BIT_O = 1, BIT_TRI = 2, BIT_SQ = 3;
    private static final int BIT_L1 = 4, BIT_R1 = 5, BIT_START = 10, BIT_SEL = 11;

    private static final int DPAD_UP = 100, DPAD_DOWN = 101, DPAD_LEFT = 102, DPAD_RIGHT = 103;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    private final Map<Integer, Integer> pointerCode = new HashMap<>();

    private float dpadX, dpadY, dpadR;
    private final RectF[] face = new RectF[4];
    private final RectF l1 = new RectF(), r1 = new RectF();
    private final RectF start = new RectF(), sel = new RectF();

    private Listener listener;
    private int bits, hatX, hatY;

    public PadView(Context c, Listener l) {
        super(c);
        listener = l;
        text.setColor(0xFFFFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(0x99FFFFFF);
        setBackgroundColor(Color.TRANSPARENT);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float u = (float) h;
        text.setTextSize(u * 0.070f);
        stroke.setStrokeWidth(u * 0.007f);

        /* 左：十字键 */
        dpadR = u * 0.315f;
        dpadX = w * 0.155f;
        dpadY = h * 0.60f;

        /* 右：面键十字布局 */
        float br = u * 0.088f;
        float off = u * 0.185f;
        float cx = w * 0.825f, cy = h * 0.56f;
        face[BIT_TRI] = box(cx, cy - off, br);
        face[BIT_O]   = box(cx + off, cy, br);
        face[BIT_X]   = box(cx, cy + off, br);
        face[BIT_SQ]  = box(cx - off, cy, br);

        /* 上：L1 / R1 */
        /* 上：L1 贴左上角，R1 贴右上角 */
        float bw = u * 0.20f, bh = u * 0.115f;
        l1.set(w * 0.10f - bw / 2, h * 0.07f, w * 0.10f + bw / 2, h * 0.07f + bh);
        r1.set(w * 0.94f - bw / 2, h * 0.07f, w * 0.94f + bw / 2, h * 0.07f + bh);

        /* 下：SELECT / START */
        float sw = u * 0.165f, sh = u * 0.098f;
        sel.set(w * 0.375f - sw / 2, h * 0.86f - sh / 2, w * 0.375f + sw / 2, h * 0.86f + sh / 2);
        start.set(w * 0.555f - sw / 2, h * 0.86f - sh / 2, w * 0.555f + sw / 2, h * 0.86f + sh / 2);
    }

    private RectF box(float cx, float cy, float r) {
        return new RectF(cx - r, cy - r, cx + r, cy + r);
    }

    @Override
    protected void onDraw(Canvas c) {
        fill.setColor(0x14FFFFFF);
        c.drawCircle(dpadX, dpadY, dpadR, fill);
        c.drawCircle(dpadX, dpadY, dpadR, stroke);
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);

        drawDpad(c, DPAD_UP);
        drawDpad(c, DPAD_DOWN);
        drawDpad(c, DPAD_LEFT);
        drawDpad(c, DPAD_RIGHT);

        drawFace(c, BIT_TRI, "\u25B3");
        drawFace(c, BIT_O, "\u25CB");
        drawFace(c, BIT_X, "\u2715");
        drawFace(c, BIT_SQ, "\u25A1");

        drawPill(c, l1, "L1", isOn(BIT_L1));
        drawPill(c, r1, "R1", isOn(BIT_R1));
        drawPill(c, sel, "SELECT", isOn(BIT_SEL));
        drawPill(c, start, "START", isOn(BIT_START));
    }

    private boolean isOn(int bit) { return ((bits >> bit) & 1) != 0; }

    private boolean hatOn(int code) {
        if (code == DPAD_UP) return hatY < 0;
        if (code == DPAD_DOWN) return hatY > 0;
        if (code == DPAD_LEFT) return hatX < 0;
        return hatX > 0;
    }

    private void drawDpad(Canvas c, int code) {
        boolean on = hatOn(code);
        float r = dpadR * 0.86f;
        float t = dpadR * 0.30f;
        float px, py, rot;
        if (code == DPAD_UP)         { px = dpadX; py = dpadY - r * 0.5f; rot = 0; }
        else if (code == DPAD_DOWN)  { px = dpadX; py = dpadY + r * 0.5f; rot = 180; }
        else if (code == DPAD_LEFT)  { px = dpadX - r * 0.5f; py = dpadY; rot = 270; }
        else                         { px = dpadX + r * 0.5f; py = dpadY; rot = 90; }

        c.save();
        c.translate(px, py);
        c.rotate(rot);
        path.reset();
        path.moveTo(0, -t);
        path.lineTo(t * 0.72f, t * 0.55f);
        path.lineTo(-t * 0.72f, t * 0.55f);
        path.close();

        Paint p = new Paint();
        p.setStyle(Paint.Style.FILL);
        p.setAntiAlias(true);
        p.setColor(on ? 0xFF4C8DFF : 0x77FFFFFF);
        c.drawPath(path, p);
        c.restore();
    }

    private void drawFace(Canvas c, int bit, String label) {
        RectF r = face[bit];
        boolean on = isOn(bit);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(on ? 0xFF4C8DFF : 0x1AFFFFFF);
        c.drawOval(r, p);
        Paint s = new Paint(Paint.ANTI_ALIAS_FLAG);
        s.setStyle(Paint.Style.STROKE);
        s.setStrokeWidth(stroke.getStrokeWidth());
        s.setColor(on ? 0xFF8FBEFF : 0x99FFFFFF);
        c.drawOval(r, s);

        text.setTextSize(r.height() * 0.5f);
        c.drawText(label, r.centerX(), r.centerY() + text.getTextSize() * 0.34f, text);
    }

    private void drawPill(Canvas c, RectF r, String label, boolean on) {
        float rad = r.height() / 2f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(on ? 0xFF4C8DFF : 0x1AFFFFFF);
        c.drawRoundRect(r, rad, rad, p);
        Paint s = new Paint(Paint.ANTI_ALIAS_FLAG);
        s.setStyle(Paint.Style.STROKE);
        s.setStrokeWidth(stroke.getStrokeWidth());
        s.setColor(on ? 0xFF8FBEFF : 0x99FFFFFF);
        c.drawRoundRect(r, rad, rad, s);

        text.setTextSize(r.height() * 0.42f);
        c.drawText(label, r.centerX(), r.centerY() + text.getTextSize() * 0.34f, text);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                pointerCode.put(e.getPointerId(e.getActionIndex()),
                        hit(e.getX(e.getActionIndex()), e.getY(e.getActionIndex())));
                break;
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    pointerCode.put(e.getPointerId(i), hit(e.getX(i), e.getY(i)));
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                pointerCode.remove(e.getPointerId(e.getActionIndex()));
                break;
            case MotionEvent.ACTION_CANCEL:
                pointerCode.clear();
                break;
        }
        recompute();
        invalidate();
        return true;
    }

    private int hit(float x, float y) {
        float dx = x - dpadX, dy = y - dpadY;
        if (dx * dx + dy * dy <= dpadR * dpadR) {
            if (Math.abs(dx) > Math.abs(dy)) return dx < 0 ? DPAD_LEFT : DPAD_RIGHT;
            return dy < 0 ? DPAD_UP : DPAD_DOWN;
        }
        for (int i = 0; i < 4; i++)
            if (face[i] != null && face[i].contains(x, y)) return i;
        if (l1.contains(x, y)) return BIT_L1;
        if (r1.contains(x, y)) return BIT_R1;
        if (start.contains(x, y)) return BIT_START;
        if (sel.contains(x, y)) return BIT_SEL;
        return -1;
    }

    private void recompute() {
        int b = 0, hx = 0, hy = 0;
        for (Integer code : pointerCode.values()) {
            if (code == null || code < 0) continue;
            if (code == DPAD_UP) hy = -1;
            else if (code == DPAD_DOWN) hy = 1;
            else if (code == DPAD_LEFT) hx = -1;
            else if (code == DPAD_RIGHT) hx = 1;
            else b |= (1 << code);
        }
        bits = b;
        hatX = hx;
        hatY = hy;
        if (listener != null) listener.onState(bits, hatX, hatY);
    }
}
