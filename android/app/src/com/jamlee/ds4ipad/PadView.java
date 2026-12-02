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
 * 全屏虚拟手柄：右侧 ○△□✕、上方 L1/R1、下方 START/SELECT。
 * 左侧是「摇杆 / 十字」二选一的操控区，由顶部切换按钮决定当前用哪个。
 *
 * 摇杆手感（王者荣耀式）：
 * 1. 按下即定位，底盘跟着手指走；
 * 2. 认领后绑定 pointerId，滑出圆圈也不脱离；
 * 3. 越界只限幅，不回弹归零；死区按合向量扣。
 */
public class PadView extends View {

    public interface Listener {
        void onState(int bits, int hatX, int hatY, float lx, float ly);
    }

    public static final int MODE_STICK = 0;
    public static final int MODE_DPAD = 1;

    private static final int BIT_TRI = 0, BIT_O = 1, BIT_X = 2, BIT_SQ = 3;
    private static final int BIT_L1 = 4, BIT_R1 = 5, BIT_START = 10, BIT_SEL = 11;

    private static final int DPAD_UP = 100, DPAD_DOWN = 101, DPAD_LEFT = 102, DPAD_RIGHT = 103;
    private static final int STICK = 200;

    private static final float DEAD = 0.12f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    /* 绘制用画笔全部预分配：onDraw 里每帧 new Paint 会持续制造垃圾，
       60fps 下每秒几百个对象，GC 停顿直接表现为摇杆发滞 */
    private final Paint faceFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint faceStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobRing = new Paint(Paint.ANTI_ALIAS_FLAG);

    /* 摇杆脏区：MOVE 只刷这一块，不再整屏重绘 */
    private final RectF dirty = new RectF();

    private final Map<Integer, Integer> pointerCode = new HashMap<>();
    private final Map<Integer, float[]> pointerPos = new HashMap<>();

    private int mode = MODE_STICK;

    /* 摇杆：home 是没事时停在哪，origin 是这次落指的位置 */
    private int stickPtr = -1;
    private float stickHomeX, stickHomeY, stickOX, stickOY;

    private float dpadX, dpadY, dpadR, stickR;
    private float zoneL, zoneT, zoneR, zoneB;
    private final RectF[] face = new RectF[4];
    private final RectF l1 = new RectF(), r1 = new RectF();
    private final RectF start = new RectF(), sel = new RectF();

    private Listener listener;
    private int bits, hatX, hatY;
    private float lx, ly;

    public PadView(Context c, Listener l) {
        super(c);
        listener = l;
        text.setColor(0xFFFFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(0x99FFFFFF);
        setBackgroundColor(Color.TRANSPARENT);
    }

    /** 切换左侧操控区：摇杆 ↔ 十字，二选一 */
    public void setMode(int m) {
        if (m != MODE_STICK && m != MODE_DPAD) return;
        mode = m;
        /* 切换时清掉残留按压，避免切过去还挂着一个方向 */
        pointerCode.clear();
        pointerPos.clear();
        stickPtr = -1;
        stickOX = stickHomeX;
        stickOY = stickHomeY;
        bits = 0; hatX = 0; hatY = 0; lx = 0; ly = 0;
        if (listener != null) listener.onState(0, 0, 0, 0, 0);
        invalidate();
    }

    public int getMode() { return mode; }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float u = (float) h;
        text.setTextSize(u * 0.070f);
        stroke.setStrokeWidth(u * 0.007f);

        stickR = u * 0.170f;
        stickHomeX = w * 0.180f;
        stickHomeY = h * 0.52f;
        stickOX = stickHomeX;
        stickOY = stickHomeY;

        /* 左侧整块都归操控区，摇杆按下即定位，不必点中小圆圈 */
        zoneL = 0;
        zoneT = h * 0.16f;
        zoneR = w * 0.46f;
        zoneB = h * 0.94f;

        dpadR = u * 0.200f;
        dpadX = w * 0.180f;
        dpadY = h * 0.52f;

        float br = u * 0.088f;
        float off = u * 0.185f;
        float cx = w * 0.825f, cy = h * 0.56f;
        face[BIT_TRI] = box(cx, cy - off, br);
        face[BIT_O]   = box(cx + off, cy, br);
        face[BIT_X]   = box(cx, cy + off, br);
        face[BIT_SQ]  = box(cx - off, cy, br);

        float bw = u * 0.20f, bh = u * 0.115f;
        l1.set(w * 0.10f - bw / 2, h * 0.07f, w * 0.10f + bw / 2, h * 0.07f + bh);
        r1.set(w * 0.94f - bw / 2, h * 0.07f, w * 0.94f + bw / 2, h * 0.07f + bh);

        float sw = u * 0.165f, sh = u * 0.098f;
        sel.set(w * 0.375f - sw / 2, h * 0.90f - sh / 2, w * 0.375f + sw / 2, h * 0.90f + sh / 2);
        start.set(w * 0.555f - sw / 2, h * 0.90f - sh / 2, w * 0.555f + sw / 2, h * 0.90f + sh / 2);
    }

    private RectF box(float cx, float cy, float r) {
        return new RectF(cx - r, cy - r, cx + r, cy + r);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (mode == MODE_STICK) drawStick(c);
        else drawDpadPad(c);

        drawFace(c, BIT_TRI, "\u25B3");
        drawFace(c, BIT_O, "\u25CB");
        drawFace(c, BIT_X, "\u2715");
        drawFace(c, BIT_SQ, "\u25A1");

        drawPill(c, l1, "L1", isOn(BIT_L1));
        drawPill(c, r1, "R1", isOn(BIT_R1));
        drawPill(c, sel, "SELECT", isOn(BIT_SEL));
        drawPill(c, start, "START", isOn(BIT_START));
    }

    private void drawStick(Canvas c) {
        boolean held = stickPtr >= 0;
        float bx = held ? stickOX : stickHomeX;
        float by = held ? stickOY : stickHomeY;

        fill.setStyle(Paint.Style.FILL);
        fill.setColor(held ? 0x18FFFFFF : 0x10FFFFFF);
        c.drawCircle(bx, by, stickR, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(held ? 0xBBFFFFFF : 0x99FFFFFF);
        c.drawCircle(bx, by, stickR, stroke);
        c.drawCircle(bx, by, stickR * 0.55f, stroke);

        float kx = bx + lx * stickR * 0.62f;
        float ky = by + ly * stickR * 0.62f;

        if (held) {
            stroke.setColor(0x554C8DFF);
            c.drawLine(bx, by, kx, ky, stroke);
            stroke.setColor(0xBBFFFFFF);
        }

        Paint knobP = knob;
        knobP.setStyle(Paint.Style.FILL);
        knobP.setColor(0xFF4C8DFF);
        c.drawCircle(kx, ky, stickR * 0.30f, knobP);
        knobRing.setStyle(Paint.Style.STROKE);
        knobRing.setStrokeWidth(stroke.getStrokeWidth());
        knobRing.setColor(0xFF8FBEFF);
        c.drawCircle(kx, ky, stickR * 0.30f, knobRing);
    }

    private void drawDpadPad(Canvas c) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0x14FFFFFF);
        c.drawCircle(dpadX, dpadY, dpadR, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(0x99FFFFFF);
        c.drawCircle(dpadX, dpadY, dpadR, stroke);

        drawDpad(c, DPAD_UP);
        drawDpad(c, DPAD_DOWN);
        drawDpad(c, DPAD_LEFT);
        drawDpad(c, DPAD_RIGHT);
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

        arrow.setStyle(Paint.Style.FILL);
        arrow.setAntiAlias(true);
        arrow.setColor(on ? 0xFF4C8DFF : 0x77FFFFFF);
        c.drawPath(path, arrow);
        c.restore();
    }

    private void drawFace(Canvas c, int bit, String label) {
        RectF r = face[bit];
        boolean on = isOn(bit);
        faceFill.setStyle(Paint.Style.FILL);
        faceFill.setColor(on ? 0xFF4C8DFF : 0x1AFFFFFF);
        c.drawOval(r, faceFill);
        faceStroke.setStyle(Paint.Style.STROKE);
        faceStroke.setStrokeWidth(stroke.getStrokeWidth());
        faceStroke.setColor(on ? 0xFF8FBEFF : 0x99FFFFFF);
        c.drawOval(r, faceStroke);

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
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = e.getActionIndex();
                int id = e.getPointerId(idx);
                float x = e.getX(idx), y = e.getY(idx);
                setPos(id, x, y);

                int code = hit(x, y);
                if (code == STICK && stickPtr < 0) {
                    stickPtr = id;
                    stickOX = clamp(x, stickR * 0.5f, getWidth() - stickR * 0.5f);
                    stickOY = clamp(y, stickR * 0.5f, getHeight() - stickR * 0.5f);
                }
                pointerCode.put(id, code);
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                /* 只更新坐标，不改认领关系——这是“不拉脱”的关键 */
                for (int i = 0; i < e.getPointerCount(); i++)
                    setPos(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int id = e.getPointerId(e.getActionIndex());
                pointerPos.remove(id);
                pointerCode.remove(id);
                if (id == stickPtr) {
                    stickPtr = -1;
                    stickOX = stickHomeX;
                    stickOY = stickHomeY;
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                pointerCode.clear();
                pointerPos.clear();
                stickPtr = -1;
                stickOX = stickHomeX;
                stickOY = stickHomeY;
                break;
        }
        recompute();
        /* 摇杆按住时只有底盘附近在变，别整屏重绘 */
        if (mode == MODE_STICK && stickPtr >= 0
                && (e.getActionMasked() == MotionEvent.ACTION_MOVE)) {
            float r = stickR * 1.12f;
            dirty.set(stickOX - r, stickOY - r, stickOX + r, stickOY + r);
            invalidate((int) dirty.left, (int) dirty.top,
                       (int) dirty.right, (int) dirty.bottom);
        } else {
            invalidate();
        }
        return true;
    }

    /** 坐标原地更新，避免每次 MOVE 都 new float[2]（高频触摸下是稳定的垃圾源） */
    private void setPos(int id, float x, float y) {
        float[] p = pointerPos.get(id);
        if (p == null) { p = new float[2]; pointerPos.put(id, p); }
        p[0] = x;
        p[1] = y;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private int hit(float x, float y) {
        for (int i = 0; i < 4; i++)
            if (face[i] != null && face[i].contains(x, y)) return i;
        if (l1.contains(x, y)) return BIT_L1;
        if (r1.contains(x, y)) return BIT_R1;
        if (start.contains(x, y)) return BIT_START;
        if (sel.contains(x, y)) return BIT_SEL;

        if (x >= zoneL && x <= zoneR && y >= zoneT && y <= zoneB) {
            if (mode == MODE_STICK) return STICK;
            float dx = x - dpadX, dy = y - dpadY;
            if (Math.abs(dx) > Math.abs(dy)) return dx < 0 ? DPAD_LEFT : DPAD_RIGHT;
            return dy < 0 ? DPAD_UP : DPAD_DOWN;
        }
        return -1;
    }

    private void recompute() {
        int b = 0, hx = 0, hy = 0;
        float ax = 0, ay = 0;
        for (Map.Entry<Integer, Integer> en : pointerCode.entrySet()) {
            int code = en.getValue();
            if (code < 0) continue;
            if (code == STICK) {
                float[] p = pointerPos.get(en.getKey());
                if (p == null) continue;
                float dx = p[0] - stickOX;
                float dy = p[1] - stickOY;
                float len = (float) Math.hypot(dx, dy);
                if (len < 1) continue;
                float mag = Math.min(1.0f, len / (stickR * 0.75f));
                if (mag < DEAD) { ax = 0; ay = 0; continue; }
                /* 街机口径：只要方向，不要"推了几成"。
                   分量按 22.5° 量化成 -1/0/1，正好切出 8 向；
                   斜向给双满值，跟真摇杆压到两个微动开关一样 */
                float ux = dx / len, uy = dy / len;
                ax = (Math.abs(ux) < 0.38f) ? 0f : (ux > 0 ? 1f : -1f);
                ay = (Math.abs(uy) < 0.38f) ? 0f : (uy > 0 ? 1f : -1f);
            } else if (code == DPAD_UP) hy = -1;
            else if (code == DPAD_DOWN) hy = 1;
            else if (code == DPAD_LEFT) hx = -1;
            else if (code == DPAD_RIGHT) hx = 1;
            else b |= (1 << code);
        }
        bits = b;
        hatX = hx;
        hatY = hy;
        lx = ax;
        ly = ay;
        if (listener != null) listener.onState(bits, hatX, hatY, lx, ly);
    }
}
