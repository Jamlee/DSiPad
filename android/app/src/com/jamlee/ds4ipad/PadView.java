package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

import java.util.HashMap;
import java.util.Map;

/**
 * 全屏虚拟手柄：右侧 ○△□✕、左上 L1/L2、右上 R1/R2、下方 START/SELECT。
 * 四个肩键可以绑连招（见 MacroStore），绑了以后按下就整段打出来。
 * 左侧是「摇杆 / 十字」二选一的操控区，由顶部切换按钮决定当前用哪个。
 *
 * 手感（王者荣耀式）：
 * 1. 按下即定位，底盘跟着手指走；
 * 2. 认领后绑定 pointerId，滑出圆圈也不脱离；
 * 3. 越界只限幅，不回弹归零；死区按合向量扣。
 *
 * 皮肤：每个键一个主题色，静止时是半透明玻璃，按下时整颗亮起来并带光晕，
 * 像手游里的技能键。所有渐变在尺寸确定后建一次并缓存，onDraw 里不再 new 对象。
 */
public class PadView extends View {

    public interface Listener {
        void onState(int bits, int hatX, int hatY, float lx, float ly);

        /** 按下绑了连招的肩键：slot 0=L1 1=L2 2=R1 3=R2 */
        void onMacro(int slot, boolean flip);
    }

    public static final int MODE_STICK = 0;
    public static final int MODE_DPAD = 1;

    /* 位序与协议一致：✕0 ○1 △2 □3 —— 之前沿用 DS4 习惯把 △ 当 0，会与实体手柄错位 */
    private static final int BIT_X = 0, BIT_O = 1, BIT_TRI = 2, BIT_SQ = 3;
    private static final int BIT_L1 = 4, BIT_R1 = 5, BIT_L2 = 6, BIT_R2 = 7;
    private static final int BIT_START = 10, BIT_SEL = 11;

    private static final int DPAD_UP = 100, DPAD_DOWN = 101, DPAD_LEFT = 102, DPAD_RIGHT = 103;
    private static final int STICK = 200;

    /* 四个面键各一个主题色：绿 / 红 / 蓝 / 紫，跟手游技能键一个路子 */
    private static final int C_TRI = 0xFF3DDC97;
    private static final int C_O   = 0xFFFF5E6E;
    private static final int C_X   = 0xFF4C9BFF;
    private static final int C_SQ  = 0xFFB57CFF;
    private static final int C_STICK = 0xFFA98CFF;
    private static final int C_MAIN = 0xFFFF8FBE;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grad = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF arcRect = new RectF();

    /* 摇杆脏区：MOVE 只刷这一块，不再整屏重绘 */
    private final RectF dirty = new RectF();

    private final Map<Integer, Integer> pointerCode = new HashMap<>();
    private final Map<Integer, float[]> pointerPos = new HashMap<>();

    private int mode = MODE_STICK;

    /* 摇杆：home 是没事时停在哪，origin 是这次落指的位置 */
    private int stickPtr = -1;
    private float stickHomeX, stickHomeY, stickOX, stickOY;

    private float dpadX, dpadY, dpadR, stickR;
    private final RectF[] face = new RectF[4];
    private final RectF l1 = new RectF(), r1 = new RectF();
    private final RectF l2 = new RectF(), r2 = new RectF();
    private final RectF start = new RectF(), sel = new RectF();
    private final int[] faceColor = {C_X, C_O, C_TRI, C_SQ};

    /* 尺寸一变就作废，onDraw 里首次用到时重建 */
    private Shader[] faceOff, faceOn;
    private Shader headOff, headOn;
    private Shader pillL1Off, pillL1On, pillR1Off, pillR1On;
    private Shader pillL2Off, pillL2On, pillR2Off, pillR2On;
    private Shader pillSelOff, pillSelOn, pillStartOff, pillStartOn;
    private final RectF pillGlow = new RectF();
    private float unit = 1f;

    /** 八个连招槽（L1+A..D / R1+A..D）各自有没有绑东西 */
    private final boolean[] slotBound = new boolean[MacroStore.N];

    /** 肩键上各绑了几条，画在键帽上当提示（L1、R1、L2、R2） */
    private final int[] modCount = new int[4];

    /** 这台屏幕手柄占的端口（0..3），连招表按端口各一份 */
    private int padIdx;

    private Listener listener;
    private int bits, hatX, hatY;
    private float lx, ly;

    public PadView(Context c, Listener l, int padIndex) {
        super(c);
        listener = l;
        padIdx = Math.max(0, Math.min(3, padIndex));
        text.setColor(0xFFFFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
        icon.setColor(0xFFFFFFFF);
        icon.setTextAlign(Paint.Align.CENTER);
        stroke.setStyle(Paint.Style.STROKE);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        setBackgroundColor(Color.TRANSPARENT);
        refreshMacros();
    }

    /** 连招配置改了以后叫一声，肩键上的计数跟着换 */
    public void refreshMacros() {
        for (int i = 0; i < MacroStore.N; i++) slotBound[i] = MacroStore.has(getContext(), padIdx, i);
        for (int i = 0; i < 4; i++) modCount[i] = 0;
        for (int i = 0; i < MacroStore.SHOULDER_N; i++) if (slotBound[i]) modCount[i / 4]++;
        invalidate();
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
        unit = u;
        text.setTextSize(u * 0.070f);
        stroke.setStrokeWidth(u * 0.0055f);
        line.setStrokeWidth(u * 0.006f);

        stickR = u * 0.170f;
        stickHomeX = w * 0.180f;
        stickHomeY = h * 0.52f;
        stickOX = stickHomeX;
        stickOY = stickHomeY;

        dpadR = u * 0.195f;
        dpadX = w * 0.180f;
        dpadY = h * 0.52f;

        float br = u * 0.086f;
        float off = u * 0.180f;
        float cx = w * 0.825f, cy = h * 0.56f;
        face[BIT_TRI] = box(cx, cy - off, br);
        face[BIT_O]   = box(cx + off, cy, br);
        face[BIT_X]   = box(cx, cy + off, br);
        face[BIT_SQ]  = box(cx - off, cy, br);

        float bw = u * 0.215f, bh = u * 0.108f;
        l1.set(w * 0.105f - bw / 2, h * 0.06f, w * 0.105f + bw / 2, h * 0.06f + bh);
        r1.set(w * 0.945f - bw / 2, h * 0.06f, w * 0.945f + bw / 2, h * 0.06f + bh);
        /* L2/R2 压在 L1/R1 下面一格，拇指上抬就能扫到 */
        float y2 = h * 0.215f;
        l2.set(w * 0.105f - bw / 2, y2, w * 0.105f + bw / 2, y2 + bh);
        r2.set(w * 0.945f - bw / 2, y2, w * 0.945f + bw / 2, y2 + bh);

        float sw = u * 0.205f, sh = u * 0.088f;
        sel.set(w * 0.375f - sw / 2, h * 0.905f - sh / 2, w * 0.375f + sw / 2, h * 0.905f + sh / 2);
        start.set(w * 0.555f - sw / 2, h * 0.905f - sh / 2, w * 0.555f + sw / 2, h * 0.905f + sh / 2);

        faceOff = null; faceOn = null; headOff = null; headOn = null;
    }

    private RectF box(float cx, float cy, float r) {
        return new RectF(cx - r, cy - r, cx + r, cy + r);
    }

    /* ---------------- 颜色小工具（只在建设渐变时用，不进 onDraw 热路径） ---------------- */

    private static int withA(int c, int a) {
        return (c & 0x00FFFFFF) | ((a & 0xFF) << 24);
    }

    /** k>0 往白里混，k<0 往黑里混 */
    private static int shade(int c, float k) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        if (k >= 0) {
            r += (255 - r) * k; g += (255 - g) * k; b += (255 - b) * k;
        } else {
            r += r * k; g += g * k; b += b * k;
        }
        return 0xFF000000 | ((int) r << 16) | ((int) g << 8) | (int) b;
    }

    private void ensureShaders() {
        if (faceOff != null && faceOn != null && headOff != null) return;

        faceOff = new Shader[4];
        faceOn = new Shader[4];
        for (int i = 0; i < 4; i++) {
            RectF r = face[i];
            if (r == null) continue;
            float rad = r.width() / 2f, cx = r.centerX(), cy = r.centerY() - rad * 0.34f;
            int c = faceColor[i];
            faceOff[i] = new RadialGradient(cx, cy, rad * 1.30f,
                    new int[]{withA(shade(c, 0.20f), 135), withA(c, 88), withA(shade(c, -0.22f), 62)},
                    new float[]{0f, 0.60f, 1f}, Shader.TileMode.CLAMP);
            faceOn[i] = new RadialGradient(cx, cy, rad * 1.30f,
                    new int[]{shade(c, 0.42f), c, shade(c, -0.32f)},
                    new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP);
        }

        float kr = stickR * 0.30f;
        headOff = new RadialGradient(stickHomeX, stickHomeY - kr * 0.42f, kr * 1.35f,
                new int[]{withA(shade(C_STICK, 0.30f), 210), withA(C_STICK, 170), withA(shade(C_STICK, -0.42f), 175)},
                new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP);
        headOn = new RadialGradient(stickHomeX, stickHomeY - kr * 0.42f, kr * 1.35f,
                new int[]{shade(C_STICK, 0.52f), C_STICK, shade(C_STICK, -0.40f)},
                new float[]{0f, 0.60f, 1f}, Shader.TileMode.CLAMP);

        pillL1Off = makePillGrad(l1, false);       pillL1On = makePillGrad(l1, true);
        pillR1Off = makePillGrad(r1, false);       pillR1On = makePillGrad(r1, true);
        pillSelOff = makePillGrad(sel, false);     pillSelOn = makePillGrad(sel, true);
        pillStartOff = makePillGrad(start, false); pillStartOn = makePillGrad(start, true);
        pillL2Off = makePillGrad(l2, false);       pillL2On = makePillGrad(l2, true);
        pillR2Off = makePillGrad(r2, false);       pillR2On = makePillGrad(r2, true);
    }

    /** 胶囊的渐变：上下打的竖线，按下走粉紫 */
    private Shader makePillGrad(RectF r, boolean on) {
        if (r == null || r.width() <= 0) return null;
        return new LinearGradient(r.left, r.top, r.left, r.bottom,
                on ? new int[]{shade(C_MAIN, 0.34f), C_MAIN, 0xFFA98CFF}
                   : new int[]{0x38FFFFFF, 0x18FFFFFF, 0x0DFFFFFF},
                on ? new float[]{0f, 0.58f, 1f} : new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP);
    }

    /** 绘制时按矩形取缓存好的渐变 */
    private Shader pillShader(RectF r, boolean on) {
        if (r == l1) return on ? pillL1On : pillL1Off;
        if (r == r1) return on ? pillR1On : pillR1Off;
        if (r == l2) return on ? pillL2On : pillL2Off;
        if (r == r2) return on ? pillR2On : pillR2Off;
        if (r == sel) return on ? pillSelOn : pillSelOff;
        if (r == start) return on ? pillStartOn : pillStartOff;
        return makePillGrad(r, on);
    }

    @Override
    protected void onDraw(Canvas c) {
        ensureShaders();

        if (mode == MODE_STICK) drawStick(c);
        else drawDpadPad(c);

        drawFace(c, BIT_TRI, "\u25B3");
        drawFace(c, BIT_O, "\u25CB");
        drawFace(c, BIT_X, "\u2715");
        drawFace(c, BIT_SQ, "\u25A1");

        drawPill(c, l1, label(BIT_L1, "L1"), isOn(BIT_L1) || macroHeld(BIT_L1));
        drawPill(c, l2, label(BIT_L2, "L2"), isOn(BIT_L2) || macroHeld(BIT_L2));
        drawPill(c, r1, label(BIT_R1, "R1"), isOn(BIT_R1) || macroHeld(BIT_R1));
        drawPill(c, r2, label(BIT_R2, "R2"), isOn(BIT_R2) || macroHeld(BIT_R2));
        drawPill(c, sel, "SELECT", isOn(BIT_SEL));
        drawPill(c, start, "START", isOn(BIT_START));
    }

    /* ---------------- 摇杆 ---------------- */

    private void drawStick(Canvas c) {
        boolean held = stickPtr >= 0;
        float bx = held ? stickOX : stickHomeX;
        float by = held ? stickOY : stickHomeY;

        /* 底盘：深色玻璃 + 细内环 + 四向刻度 */
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(null);
        fill.setColor(held ? 0x26FFFFFF : 0x14FFFFFF);
        c.drawCircle(bx, by, stickR, fill);

        line.setColor(held ? 0x66FFFFFF : 0x40FFFFFF);
        line.setStrokeWidth(unit * 0.0045f);
        c.drawCircle(bx, by, stickR, line);
        line.setColor(held ? 0x40FFFFFF : 0x26FFFFFF);
        c.drawCircle(bx, by, stickR * 0.60f, line);

        line.setStrokeWidth(unit * 0.006f);
        line.setColor(held ? 0x55FFFFFF : 0x30FFFFFF);
        for (int i = 0; i < 4; i++) {
            double a = Math.PI / 2 * i;
            float x1 = bx + (float) Math.cos(a) * stickR * 0.78f;
            float y1 = by + (float) Math.sin(a) * stickR * 0.78f;
            float x2 = bx + (float) Math.cos(a) * stickR * 0.92f;
            float y2 = by + (float) Math.sin(a) * stickR * 0.92f;
            c.drawLine(x1, y1, x2, y2, line);
        }

        /* 摇杆头：跟手走，渐变 + 高光 + 外圈光晕 */
        float kx = bx + lx * stickR * 0.62f;
        float ky = by + ly * stickR * 0.62f;
        float kr = stickR * 0.31f;

        if (held) {
            glow.setStyle(Paint.Style.FILL);
            glow.setColor(withA(C_STICK, 46));
            c.drawCircle(kx, ky, kr * 1.55f, glow);
            glow.setColor(withA(C_STICK, 60));
            c.drawCircle(kx, ky, kr * 1.22f, glow);
        }

        grad.setStyle(Paint.Style.FILL);
        grad.setShader(held ? headOn : headOff);
        c.drawCircle(kx, ky, kr, grad);
        grad.setShader(null);

        line.setStrokeWidth(unit * 0.005f);
        line.setColor(held ? 0xCCFFFFFF : 0x88FFFFFF);
        c.drawCircle(kx, ky, kr, line);

        /* 顶部一小段高光弧，塑料感来源 */
        arcRect.set(kx - kr * 0.66f, ky - kr * 0.72f, kx + kr * 0.66f, ky + kr * 0.50f);
        line.setStrokeWidth(unit * 0.0075f);
        line.setColor(held ? 0x77FFFFFF : 0x3DFFFFFF);
        c.drawArc(arcRect, -168, 156, false, line);
    }

    /* ---------------- 十字 ---------------- */

    private final RectF dArc = new RectF();

    /** 十字：一圈圆环切成四段扇形，按哪段哪段亮 —— 比四个方块拼十字干净 */
    private void drawDpadPad(Canvas c) {
        float rm = dpadR * 0.62f;
        float w = dpadR * 0.50f;

        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.BUTT);
        line.setStrokeWidth(w);
        line.setColor(0x12FFFFFF);
        c.drawCircle(dpadX, dpadY, rm, line);

        dArc.set(dpadX - rm, dpadY - rm, dpadX + rm, dpadY + rm);
        drawSeg(c, DPAD_UP, 270);
        drawSeg(c, DPAD_RIGHT, 0);
        drawSeg(c, DPAD_DOWN, 90);
        drawSeg(c, DPAD_LEFT, 180);
    }

    private void drawSeg(Canvas c, int code, float mid) {
        boolean on = hatOn(code);
        float w = dpadR * 0.50f;
        float sweep = 70f;

        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.BUTT);

        if (on) {
            line.setStrokeWidth(w * 1.38f);
            line.setColor(withA(C_MAIN, 42));
            c.drawArc(dArc, mid - sweep / 2, sweep, false, line);
        }
        line.setStrokeWidth(w);
        line.setColor(on ? withA(C_MAIN, 235) : 0x1FFFFFFF);
        c.drawArc(dArc, mid - sweep / 2, sweep, false, line);

        /* 弧中央的小箭头，朝外指 */
        double a = Math.toRadians(mid);
        float px = dpadX + (float) Math.cos(a) * dpadR * 0.62f;
        float py = dpadY + (float) Math.sin(a) * dpadR * 0.62f;
        float t = dpadR * 0.135f;

        c.save();
        c.translate(px, py);
        c.rotate(mid - 270);
        path.reset();
        path.moveTo(0, -t);
        path.lineTo(t * 0.80f, t * 0.62f);
        path.lineTo(-t * 0.80f, t * 0.62f);
        path.close();
        arrowPaint().setStyle(Paint.Style.FILL);
        arrowPaint().setShader(null);
        arrowPaint().setColor(on ? 0xFFFFFFFF : 0xB3FFFFFF);
        c.drawPath(path, arrowPaint());
        c.restore();
    }
    private boolean isOn(int bit) { return ((bits >> bit) & 1) != 0; }

    private boolean hatOn(int code) {
        if (code == DPAD_UP) return hatY < 0;
        if (code == DPAD_DOWN) return hatY > 0;
        if (code == DPAD_LEFT) return hatX < 0;
        return hatX > 0;
    }


    private final Paint arrowP = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Paint arrowPaint() { return arrowP; }

    /* ---------------- 面键 ---------------- */

    private void drawFace(Canvas c, int bit, String label) {
        RectF r = face[bit];
        if (r == null) return;
        boolean on = isOn(bit) || macroHeld(bit);
        float rad = r.width() / 2f;
        int col = faceColor[bit];

        /* 按下：两圈同色淡光当光晕（比 BlurMaskFilter 稳，硬件加速下有效） */
        if (on) {
            glow.setStyle(Paint.Style.FILL);
            glow.setColor(withA(col, 34));
            c.drawCircle(r.centerX(), r.centerY(), rad * 1.42f, glow);
            glow.setColor(withA(col, 52));
            c.drawCircle(r.centerX(), r.centerY(), rad * 1.16f, glow);
        }

        grad.setStyle(Paint.Style.FILL);
        grad.setShader(on ? faceOn[bit] : faceOff[bit]);
        c.drawOval(r, grad);
        grad.setShader(null);

        line.setStrokeWidth(on ? unit * 0.0075f : unit * 0.0055f);
        line.setColor(on ? 0xF2FFFFFF : 0x66FFFFFF);
        c.drawOval(r, line);

        /* 顶部高光弧 */
        arcRect.set(r.left + rad * 0.26f, r.top + rad * 0.20f,
                r.right - rad * 0.26f, r.bottom - rad * 0.34f);
        line.setStrokeWidth(unit * 0.0075f);
        line.setColor(on ? 0xAAFFFFFF : 0x38FFFFFF);
        c.drawArc(arcRect, -170, 160, false, line);

        /* 符号不再用字体画：△○✕□ 在同一字号下体积差很多，看着歪。
           这里按同一个外接尺寸手绘，线宽一致，四颗键才齐 */
        drawGlyph(c, bit, r.centerX(), r.centerY(), rad * 1.04f,
                on ? 0xFFFFFFFF : 0xD9FFFFFF);
    }

    private final RectF gRect = new RectF();

    private void drawGlyph(Canvas c, int bit, float cx, float cy, float s, int color) {
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeWidth(s * 0.125f);
        line.setColor(color);

        if (bit == BIT_O) {
            c.drawCircle(cx, cy, s * 0.395f, line);
        } else if (bit == BIT_SQ) {
            float h = s * 0.385f;
            gRect.set(cx - h, cy - h, cx + h, cy + h);
            float rr = s * 0.12f;
            c.drawRoundRect(gRect, rr, rr, line);
        } else if (bit == BIT_TRI) {
            path.reset();
            path.moveTo(cx, cy - s * 0.415f);
            path.lineTo(cx + s * 0.415f, cy + s * 0.345f);
            path.lineTo(cx - s * 0.415f, cy + s * 0.345f);
            path.close();
            c.drawPath(path, line);
        } else {
            float d = s * 0.365f;
            c.drawLine(cx - d, cy - d, cx + d, cy + d, line);
            c.drawLine(cx + d, cy - d, cx - d, cy + d, line);
        }
        line.setStrokeCap(Paint.Cap.BUTT);
    }
    /* ---------------- 胶囊键 ---------------- */

    private void drawPill(Canvas c, RectF r, String label, boolean on) {
        float rad = r.height() / 2f;
        Shader s = pillShader(r, on);
        if (s == null) return;

        if (on) {
            pillGlow.set(r.left - rad * 0.22f, r.top - rad * 0.22f,
                    r.right + rad * 0.22f, r.bottom + rad * 0.22f);
            glow.setStyle(Paint.Style.FILL);
            glow.setColor(withA(C_MAIN, 40));
            c.drawRoundRect(pillGlow, rad * 1.2f, rad * 1.2f, glow);
        }

        grad.setStyle(Paint.Style.FILL);
        grad.setShader(s);
        c.drawRoundRect(r, rad, rad, grad);
        grad.setShader(null);

        line.setStrokeWidth(unit * 0.005f);
        line.setColor(on ? 0xCCFFFFFF : 0x59FFFFFF);
        c.drawRoundRect(r, rad, rad, line);

        text.setTextSize(r.height() * 0.34f);
        text.setColor(on ? 0xFFFFFFFF : 0xE6FFFFFF);
        text.setFakeBoldText(true);
        c.drawText(label, r.centerX(), r.centerY() + text.getTextSize() * 0.35f, text);
        text.setFakeBoldText(false);
    }

    /** 肩键标签：就写键名，不带别的后缀（键帽上一串数字看着像报错） */
    private String label(int bit, String fallback) {
        return fallback;
    }

    /** 这个键此刻是不是被按着（肩键不占位图，单独看 pointer） */
    private boolean macroHeld(int bit) {
        return pointerCode.containsValue(bit);
    }

    /** 键位原样返回：连招现在归肩键+面键，不再从单个键身上拐走 */
    private int hitCode(int bit) {
        return bit;
    }

    /**
     * 这颗键此刻在画布里的中心点，量不到就 null（布局还没跑过）。
     *
     * <p>给真机用例用：肩键连招要两根手指同时按下去，只有投递触摸的那一侧知道该往哪儿落指，
     * 而在用例里重算一遍布局（0.105 宽、0.06 高这些系数）就是第二份几何——布局一动，
     * 用例点到的就是空地，红得莫名其妙。
     */
    public int[] centreOf(int bit) {
        RectF r = null;
        if (bit >= 0 && bit <= 3) r = face[bit];
        else if (bit == BIT_L1) r = l1;
        else if (bit == BIT_R1) r = r1;
        else if (bit == BIT_L2) r = l2;
        else if (bit == BIT_R2) r = r2;
        else if (bit == BIT_START) r = start;
        else if (bit == BIT_SEL) r = sel;
        if (r == null || r.isEmpty()) return null;
        return new int[]{Math.round(r.centerX()), Math.round(r.centerY())};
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
                /* L1 当组合键：按住 L1 再点面键，出那一格的招；R1 按着就是镜像（往右打）。
                   L2/R2 不参与，按住也没用；连招总开关关掉时，不吞这一指，面键正常上报 */
                if (comboOn() && code >= 0 && code <= 3) {
                    boolean l1 = pointerCode.containsValue(BIT_L1);
                    if (l1 && slotBound[code]) {
                        if (listener != null) listener.onMacro(code, pointerCode.containsValue(BIT_R1));
                        pointerCode.put(id, -1);   /* 这一指被连招吃掉 */
                        break;
                    }
                }
                if (code == STICK && stickPtr < 0) {
                    stickPtr = id;
                    /* 底盘钉死在原位：按哪儿算哪儿的话，手指一落就偏，看着像“随便点哪儿都在走” */
                    stickOX = stickHomeX;
                    stickOY = stickHomeY;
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

    private int hit(float x, float y) {
        for (int i = 0; i < 4; i++)
            if (face[i] != null && face[i].contains(x, y)) return hitCode(i);
        if (l1.contains(x, y)) return hitCode(BIT_L1);
        if (l2.contains(x, y)) return hitCode(BIT_L2);
        if (r1.contains(x, y)) return hitCode(BIT_R1);
        if (r2.contains(x, y)) return hitCode(BIT_R2);
        if (start.contains(x, y)) return hitCode(BIT_START);
        if (sel.contains(x, y)) return hitCode(BIT_SEL);

        /* 只有真的落在摇杆/十字键那一圈才接管，左侧空地乱点不该出方向 */
        float dxs = x - stickHomeX, dys = y - stickHomeY;
        if (mode == MODE_STICK) {
            return (float) Math.hypot(dxs, dys) <= stickR * 1.15f ? STICK : -1;
        }
        float dx = x - dpadX, dy = y - dpadY;
        if ((float) Math.hypot(dx, dy) > dpadR * 1.15f) return -1;
        if (Math.abs(dx) > Math.abs(dy)) return dx < 0 ? DPAD_LEFT : DPAD_RIGHT;
        return dy < 0 ? DPAD_UP : DPAD_DOWN;
    }

    /** Master combo switch from settings; off lets every shoulder pass through to the wire. */
    private boolean comboOn() { return new Cfg(getContext()).combo(); }

    private void recompute() {
        int b = 0, hx = 0, hy = 0;
        float ax = 0, ay = 0;
        boolean comboOn = comboOn();
        /* 肩键按着的时候，面键一律不上报：L1 是连招组合键，这时候按面键只可能是在叫连招。
           宁可空槽不出招，也不让面键漏成普通攻击（差一帧就会多打一下） */
        boolean modHeld = comboOn && (pointerCode.containsValue(BIT_L1) || pointerCode.containsValue(BIT_R1)
                || pointerCode.containsValue(BIT_L2) || pointerCode.containsValue(BIT_R2));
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
                /* 街机口径：只要方向，不要"推了几成"。
                   分量按 22.5° 量化成 -1/0/1，正好切出 8 向；
                   斜向给双满值，跟真摇杆压到两个微动开关一样 */
                float ux = dx / len, uy = dy / len;
                /* 跟手机摇杆同一套：8 向按夹角分，斜向两轴都给满。
                   早先两轴各判 0.38，斜推一轴差一点就掉成单向 */
                float aax = Math.abs(ux), aay = Math.abs(uy);
                if (aax > aay * 2.4142f)      { ax = ux > 0 ? 1f : -1f; ay = 0f; }
                else if (aay > aax * 2.4142f) { ax = 0f; ay = uy > 0 ? 1f : -1f; }
                else                          { ax = ux > 0 ? 1f : -1f; ay = uy > 0 ? 1f : -1f; }
            } else if (code == DPAD_UP) hy = -1;
            else if (code == DPAD_DOWN) hy = 1;
            else if (code == DPAD_LEFT) hx = -1;
            else if (code == DPAD_RIGHT) hx = 1;
            else if (code == BIT_START) b |= (1 << BIT_START);
            else if (code == BIT_SEL)   b |= (1 << BIT_SEL);
            /* 连招开：只发四个面键，肩键当本机组合键；连招关：肩键原样进位图一起转给 iPad */
            else if (code >= 0 && code < 4 && !modHeld) b |= (1 << code);
            else if (!comboOn && code >= BIT_L1 && code <= BIT_R2) b |= (1 << code);
        }
        bits = b;
        hatX = hx;
        hatY = hy;
        lx = ax;
        ly = ay;
        if (listener != null) listener.onState(bits, hatX, hatY, lx, ly);
    }
}
