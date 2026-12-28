package com.jamlee.ds4ipad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * The DualShock 4 from the proposal, drawn on a Canvas.
 *
 * Every coordinate below is copied verbatim from the proposal's <em>pad()</em> SVG (viewBox
 * 640x352) instead of being re-invented here — the card has to match the design sheet, so the
 * sheet is the source of truth and this class only replays it. Keep both in step: if the SVG
 * changes, change these numbers with it.
 *
 * Palette slots map one-to-one: card2→CARD_HI, card3→CARD_HI2, bg3→BG3, sub→SUB, dim→DIM.
 * Plain View, no touch handling: mapping opens from 映射, so this stays a picture.
 */
public class PadMini extends View {

    private static final float W = 640f;   /* proposal viewBox */
    private static final float H = 352f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shell = new Path();
    private final Path arm = new Path();
    private final RectF box = new RectF();

    /* live state: which bus slot this picture mirrors, and the bits drawn last frame */
    private int pad = -1;
    /* Xbox 那张框图：面键换成 ABXY、中轴换成指南键。名字里带 xbox / xinput 就换 */
    private boolean xbox;
    /* 面键按 上 右 下 左 排；默认 DS4，setDevName 之后跟着品牌走 */
    private String[] marks = {"△", "○", "✕", "□"};
    private int bits;
    private int hatX;
    private int hatY;
    /* 摇杆推了多少、触摸板按在哪：都按 0..1 归一化，画的时候直接乘进坐标 */
    private float lx, ly, rx, ry, l2, r2;
    private float tx = 0.5f, ty = 0.5f;
    private boolean touching;

    private final Runnable tick = new Runnable() {
        public void run() {
            /* The clock never stops: a runnable that returned here would wait for
               the next bind() or attach, and a card that was drawn before its slot
               existed then never lit a key again. */
            if (pad < 0) {
                postDelayed(this, 40);
                return;
            }
            HardwarePad.Slot s = PadBus.get().slot(pad);
            int b = s.occupied ? s.bits : 0;
            int hx = s.occupied ? s.hatX : 0;
            int hy = s.occupied ? s.hatY : 0;
            float nlx = s.occupied ? s.lx : 0f, nly = s.occupied ? s.ly : 0f;
            float nrx = s.occupied ? s.rx : 0f, nry = s.occupied ? s.ry : 0f;
            float nl2 = s.occupied ? s.l2 : 0f, nr2 = s.occupied ? s.r2 : 0f;
            float ntx = s.occupied ? s.tx : 0.5f, nty = s.occupied ? s.ty : 0.5f;
            boolean nt = s.occupied && s.touching;
            if (b != bits || hx != hatX || hy != hatY
                    || nlx != lx || nly != ly || nrx != rx || nry != ry
                    || nl2 != l2 || nr2 != r2
                    || ntx != tx || nty != ty || nt != touching) {
                bits = b;
                hatX = hx;
                hatY = hy;
                lx = nlx; ly = nly; rx = nrx; ry = nry;
                l2 = nl2; r2 = nr2;
                tx = ntx; ty = nty;
                touching = nt;
                invalidate();
            }
            postDelayed(this, 40);
        }
    };

    /** Point this picture at a bus slot so pressing a key lights it up. -1 keeps it static. */
    public void bind(int slot) {
        pad = slot;
        removeCallbacks(tick);
        if (pad >= 0 && isAttachedToWindow()) post(tick);
    }

    /** 按手柄名换框图：Xbox 画 ABXY 与指南键，其余画 ✕○△□ 与触摸板。 */
    public void setDevName(String devName) {
        boolean on = PadSkin.isXbox(devName);
        String[] m = PadSkin.marks(devName);
        if (xbox == on && java.util.Arrays.equals(m, marks)) return;
        xbox = on;
        marks = m;
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (pad >= 0) post(tick);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    private boolean on(int bit) { return (bits & (1 << bit)) != 0; }

    /** Lit colour for a pressed key: same hue as the skin accent, still readable on card2. */
    private int lit(int base) { return Ui.mix(base, Ui.ACCENT, 0.7); }

    public PadMini(Context c) {
        super(c);
        setWillNotDraw(false);

        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1f);

        dash.setStyle(Paint.Style.STROKE);
        dash.setStrokeWidth(1f);
        dash.setPathEffect(new DashPathEffect(new float[]{2f, 3f}, 0f));

        txt.setTypeface(android.graphics.Typeface.MONOSPACE);
        txt.setStyle(Paint.Style.FILL);
        txt.setTextAlign(Paint.Align.CENTER);

        /* one continuous silhouette: body plus two grips, raised underside between them */
        shell.moveTo(124, 56);
        shell.lineTo(516, 56);
        shell.arcTo(new RectF(470, 56, 562, 148), -90, 90, false);
        shell.lineTo(562, 286);
        shell.arcTo(new RectF(484, 247, 562, 325), 0, 180, false);
        shell.lineTo(484, 248);
        shell.cubicTo(420, 240, 220, 240, 156, 248);
        shell.lineTo(156, 286);
        shell.arcTo(new RectF(78, 247, 156, 325), 0, 180, false);
        shell.lineTo(78, 102);
        /* (78,102) sits at 180deg and (124,56) at 270deg on this circle: the arc runs forward */
        shell.arcTo(new RectF(78, 56, 170, 148), 180, 90, false);
        shell.close();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(w, Math.round(w / (W / H)));
    }

    private void rr(Canvas cv, float l, float t, float r, float b, float rad, int color) {
        box.set(l, t, r, b);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(color);
        cv.drawRoundRect(box, rad, rad, fill);
    }

    private void edge(Canvas cv, float alpha) {
        edgeAt(cv, 10, alpha);
    }

    /* The small keys under the touch pad are 26x10, so the 10 radius above would draw an edge
       larger than the key itself. Same stroke, radius of its own. */
    private void edgeAt(Canvas cv, float rad, float alpha) {
        line.setColor(Ui.SUB);
        line.setAlpha(Math.round(255 * alpha));
        cv.drawRoundRect(box, rad, rad, line);
    }

    /* A labelled key: the rounded shape, its outline, and the name inside. The SEL/STA pair sits
       under the middle block and is the only thing on the card carrying text besides ABXY. */
    private void small(Canvas cv, float l, float t, float r, float b, boolean down, String name) {
        float rad = 5f;
        box.set(l, t, r, b);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(down ? lit(Ui.CARD_HI2) : Ui.CARD_HI2);
        fill.setAlpha(255);
        cv.drawRoundRect(box, rad, rad, fill);
        edgeAt(cv, rad, 0.45f);
        txt.setColor(down ? Ui.ON_ACCENT : Ui.SUB);
        txt.setTextSize(8f);
        cv.drawText(name, (l + r) / 2f, (t + b) / 2f + 2.8f, txt);
    }

    private void disc(Canvas cv, float cx, float cy, float rad, int color, float edgeAlpha, float edgeWidth) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(color);
        fill.setAlpha(255);
        cv.drawCircle(cx, cy, rad, fill);
        if (edgeAlpha > 0f) {
            line.setColor(Ui.SUB);
            line.setAlpha(Math.round(255 * edgeAlpha));
            line.setStrokeWidth(edgeWidth);
            cv.drawCircle(cx, cy, rad, line);
            line.setStrokeWidth(1f);
        }
    }

    /** Four arms plus a centre, each arm its own rounded shape — same split as the SVG. */
    private void cross(Canvas cv, float cx, float cy) {
        final float w = 12, r = 37;
        float[][] arms = {
                {cx - w, cy - r, 2 * w, r},   /* up */
                {cx - w, cy, 2 * w, r},       /* down */
                {cx - r, cy - w, r, 2 * w},   /* left */
                {cx, cy - w, r, 2 * w}};      /* right */
        for (int i = 0; i < arms.length; i++) {
            float[] a = arms[i];
            /* arms are drawn up, down, left, right; hatY < 0 means up is held, and so on */
            boolean down = (i == 0 && hatY < 0) || (i == 1 && hatY > 0)
                    || (i == 2 && hatX < 0) || (i == 3 && hatX > 0);
            arm.reset();
            arm.addRoundRect(new RectF(a[0], a[1], a[0] + a[2], a[1] + a[3]), 3, 3,
                    Path.Direction.CW);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(down ? lit(Ui.CARD_HI2) : Ui.CARD_HI2);
            fill.setAlpha(255);
            cv.drawPath(arm, fill);
            line.setColor(Ui.SUB);
            line.setAlpha(89);                       /* stroke-opacity .35 */
            line.setStrokeWidth(1.5f);
            cv.drawPath(arm, line);
        }
        line.setStrokeWidth(1f);
    }

    private void face(Canvas cv, float cx, float cy) {
        float[][] at = {{0, -27}, {27, 0}, {0, 27}, {-27, 0}};
        int[] bit = {2, 1, 0, 3};            /* triangle, circle, cross, square */
        /* 位置不变，只换叫法：Xbox 上 上=Y 右=B 下=A 左=X */
        String[] letters = marks;
        for (int i = 0; i < at.length; i++) {
            float[] d = at[i];
            float x = cx + d[0], y = cy + d[1];
            disc(cv, x, y, 11, on(bit[i]) ? lit(Ui.CARD_HI2) : Ui.CARD_HI2, 0.45f, 1f);
            int ink = on(bit[i]) ? Ui.ON_ACCENT : Ui.SUB;
            if (xbox) {
                txt.setColor(ink);
                txt.setTextSize(15f);
                /* 字基线：圆心下移约 5，读起来才在正中 */
                cv.drawText(letters[i], x, y + 5f, txt);
            } else {
                Sym.draw(cv, bit[i], x, y, 15f, ink);
            }
        }
    }

    private void stick(Canvas cv, float cx, float cy, boolean pressed, float dx, float dy) {
        disc(cv, cx, cy, 25, pressed ? lit(Ui.BG3) : Ui.BG3, 0.45f, 1f);   /* well */
        dash.setColor(Ui.SUB);
        dash.setAlpha(77);                                /* .3 */
        cv.drawCircle(cx, cy, 18.5f, dash);
        /* 帽跟着推杆挪：死区外立刻能看出往哪边推、推多深 */
        float kx = cx + dx * 11f, ky = cy + dy * 11f;
        disc(cv, kx, ky, 12, Ui.CARD_HI2, 0.45f, 1f);     /* cap */
        disc(cv, kx, ky, 4, Ui.DIM, 0f, 0f);              /* centre dot */
    }

    @Override
    protected void onDraw(Canvas cv) {
        float k = getWidth() / W;
        cv.save();
        cv.scale(k, k);

        /* The proposal lifts the pad off the card with a soft accent halo rather than a shadow;
           colours are read at draw time, so rebuild it here instead of caching in the constructor. */
        /* dark skins already sit close to the accent, so the halo has to stay subtle or the
           picture shows up as a bright rectangle on the card */
        int halo = Ui.mix(Ui.CARD, Ui.ACCENT_SOFT, Ui.DARK ? 0.14 : 0.18);
        glow.setShader(new RadialGradient(320f, 176f, 235f, halo,
                halo & 0x00FFFFFF, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, W, H, glow);

        /* triggers first: the body covers their lower half, exactly as in the SVG order */
        /* 扳机位既认键码（on(6)/on(7)）也认轴值：DS4 这类手柄的 L2/R2 只发轴 */
        boolean tl = on(6) || l2 > 0.1f, tr = on(7) || r2 > 0.1f;
        rr(cv, 64, 26, 170, 64, 14, tl ? lit(Ui.CARD_HI) : Ui.CARD_HI);
        edge(cv, 0.45f);
        rr(cv, 470, 26, 576, 64, 14, tr ? lit(Ui.CARD_HI) : Ui.CARD_HI);
        edge(cv, 0.45f);

        fill.setStyle(Paint.Style.FILL);
        fill.setColor(Ui.CARD_HI);
        fill.setAlpha(255);
        cv.drawPath(shell, fill);
        line.setColor(Ui.SUB);
        line.setAlpha(115);                              /* .45 */
        cv.drawPath(shell, line);

        rr(cv, 120, 52, 224, 76, 11, on(4) ? lit(Ui.CARD_HI2) : Ui.CARD_HI2);   /* L1 */
        edge(cv, 0.45f);
        rr(cv, 416, 52, 520, 76, 11, on(5) ? lit(Ui.CARD_HI2) : Ui.CARD_HI2);   /* R1 */
        edge(cv, 0.45f);

        if (xbox) {
            /* Xbox 中轴没有触摸板，只有指南键：按下它拉起 RetroArch，再按一次退回 */
            disc(cv, 320, 126, 21, Ui.BG3, 0.45f, 1f);
            disc(cv, 320, 126, 15, Ui.CARD_HI2, 0.3f, 1f);
            txt.setColor(Ui.SUB);
            txt.setTextSize(8.5f);
            cv.drawText("XBOX", 320, 128.5f, txt);
        } else {
            /* the accent strip along the top edge of the touch pad */
            fill.setColor(Ui.ACCENT);
            fill.setAlpha(204);                          /* .8 */
            box.set(272, 74, 368, 79);
            cv.drawRoundRect(box, 2.5f, 2.5f, fill);
            fill.setAlpha(255);

            rr(cv, 250, 88, 390, 166, 10, Ui.BG3);       /* touch pad */
            line.setColor(Ui.SUB);
            line.setAlpha(66);                           /* .26 */
            cv.drawRoundRect(box, 10, 10, line);

            /* SHARE and OPTIONS sit under the touch pad on the real pad, one on each side. The
               card drew neither, so pressing them lit nothing and the row read as two dead keys. */
            if (touching) {
                /* 手指在触摸板上：一个点跟着走，松手就消失 */
                float px = 250f + Math.max(0f, Math.min(1f, tx)) * 140f;
                float py = 88f + Math.max(0f, Math.min(1f, ty)) * 78f;
                disc(cv, px, py, 9, lit(Ui.BG3), 0.6f, 1.2f);
            }
        }

        /* SEL and STA under the middle block on either shell: DS4 calls them SHARE/OPTIONS below
           the touch pad, Xbox calls them View/Menu below the guide key. Both pads report bits 11
           and 10, so one pair of keys serves both. The card names them, as the iPad card does. */
        small(cv, 266, 174, 298, 188, on(11), "SEL");
        small(cv, 342, 174, 374, 188, on(10), "STA");

        cross(cv, 152, 162);
        face(cv, 486, 160);
        stick(cv, 238, 200, on(8), lx, ly);   /* L3 */
        stick(cv, 402, 200, on(9), rx, ry);   /* R3 */
        if (!xbox) disc(cv, 320, 204, 10, Ui.BG3, 0.45f, 1f);   /* PS */

        cv.restore();
    }
}
