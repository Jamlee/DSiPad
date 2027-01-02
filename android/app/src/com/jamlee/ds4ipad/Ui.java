package com.jamlee.ds4ipad;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 装扮与主题：30 套皮肤，和 iPad 端一一对应，顺序也一致（17 套新皮肤在前，原 13 套在后）。
 * 键名与顺序同时被 test_contract.py 和 iPad 的 RDTheme 表钉住。
 * 界面里所有颜色都从这里取，不要再写死色值。
 */
public class Ui {

    public static class Theme {
        public final String key, label;
        public final boolean dark;
        public final int bgRes;     /* 整屏人物背景图，和 iPad 那套一一对应 */
        /* bg bg2 bg3 card card2 card3 text sub dim accent accent2 accentSoft line line2 good warn bad onAccent */
        public final int[] c;

        Theme(String key, String label, boolean dark, int bgRes, int... c) {
            this.key = key;
            this.label = label;
            this.dark = dark;
            this.bgRes = bgRes;
            this.c = c;
        }

        public int bg()        { return c[0]; }
        public int bg2()       { return c[1]; }
        public int bg3()       { return c[2]; }
        public int card()      { return c[3]; }
        public int card2()     { return c[4]; }
        public int card3()     { return c[5]; }
        public int text()      { return c[6]; }
        public int sub()       { return c[7]; }
        public int dim()       { return c[8]; }
        public int accent()    { return c[9]; }
        public int accent2()   { return c[10]; }
        public int accentSoft(){ return c[11]; }
        public int line()      { return c[12]; }
        public int line2()     { return c[13]; }
        public int good()      { return c[14]; }
        public int warn()      { return c[15]; }
        public int bad()       { return c[16]; }
        public int onAccent()  { return c[17]; }
    }

    public static final Theme[] THEMES = {
            new Theme("juuren", "巨人", true, R.drawable.t_juuren,
                    0xFF0E1110, 0xFF141917, 0xFF0B0E0D, 0xFF171D1B, 0xFF202824, 0xFF27332C,
                    0xFFF2F5F2, 0xFFC0CEC4, 0xFF96A89A, 0xFF7FB37A, 0xFF8FC1E0, 0xFF1C2A31,
                    0xFF2A332E, 0xFF3A473F, 0xFF6FBF8A, 0xFFE0B256, 0xFFE0604F, 0xFF0B100E),
            new Theme("haizei", "海贼", true, R.drawable.t_haizei,
                    0xFF120E0A, 0xFF1A140E, 0xFF0E0B07, 0xFF1E1710, 0xFF282017, 0xFF33261A,
                    0xFFFFF4E4, 0xFFD8C3A4, 0xFFA8957A, 0xFFF0A03C, 0xFFFFC86E, 0xFF33220F,
                    0xFF32271B, 0xFF453324, 0xFF64C08A, 0xFFF0C040, 0xFFE05540, 0xFF1A1208),
            new Theme("sishen", "死神", true, R.drawable.t_sishen,
                    0xFF0B0C0F, 0xFF12141A, 0xFF08090C, 0xFF16181E, 0xFF1F222A, 0xFF272B34,
                    0xFFF4F5F7, 0xFFC2C7D0, 0xFF8F97A3, 0xFFE4523F, 0xFFFF7A5C, 0xFF2B1512,
                    0xFF2A2E36, 0xFF3A3F49, 0xFF62C08F, 0xFFE0A24B, 0xFFD9453F, 0xFF0A0B0E),
            new Theme("longzhu", "龙珠", false, R.drawable.t_longzhu,
                    0xFFFDF6EA, 0xFFF5EBD8, 0xFFFFFFFA, 0xFFFFFFFF, 0xFFF4EEE0, 0xFFECE2CE,
                    0xFF1A1612, 0xFF4E463B, 0xFF585045, 0xFFC8500F, 0xFF9C3B0E, 0xFFF6E2C8,
                    0xFFE2D8C4, 0xFFD0C4AC, 0xFF2E7A57, 0xFF8A5A12, 0xFF9C2B22, 0xFFFFFFFF),
            new Theme("zhoushu", "咒术", true, R.drawable.t_zhoushu,
                    0xFF0A0B12, 0xFF11131C, 0xFF07080D, 0xFF151822, 0xFF1D2130, 0xFF252A3B,
                    0xFFF2F4FA, 0xFFC3C9DC, 0xFF8E96AD, 0xFF60D2E8, 0xFF9AE6F5, 0xFF12303C,
                    0xFF262B3A, 0xFF363D4F, 0xFF5DCB99, 0xFFE5B45A, 0xFFE0556D, 0xFF071019),
            new Theme("lieren", "猎人", true, R.drawable.t_lieren,
                    0xFF0B1109, 0xFF121A11, 0xFF080D07, 0xFF162016, 0xFF1F2A1E, 0xFF273427,
                    0xFFF3F7EF, 0xFFC8D4C0, 0xFF9AA994, 0xFF7CCB5A, 0xFFB4E884, 0xFF1C3018,
                    0xFF2A3524, 0xFF3A4732, 0xFF68C08A, 0xFFE4B95C, 0xFFE05F4E, 0xFF0A1208),
            new Theme("guimie", "鬼灭", true, R.drawable.t_guimie,
                    0xFF120D09, 0xFF16100B, 0xFF0E0A07, 0xFF1D1610, 0xFF292017, 0xFF362213,
                    0xFFFFFFFF, 0xFFE6D8C5, 0xFFC7B095, 0xFFFF9F4D, 0xFFFFC25C, 0xFF422714,
                    0xFF4D3623, 0xFF915022, 0xFF38A169, 0xFFFFD277, 0xFFF87171, 0xFF120B06),
            new Theme("guimie_giyu", "义勇", true, R.drawable.t_guimie_giyu,
                    0xFF0A111A, 0xFF0D1622, 0xFF080E16, 0xFF121F2E, 0xFF1A2D42, 0xFF19334D,
                    0xFFFFFFFF, 0xFFCDE0F0, 0xFF92B3CC, 0xFF6BCBFF, 0xFF8CDDFF, 0xFF1A3C5C,
                    0xFF294D6E, 0xFF3373A6, 0xFF38BDF8, 0xFF6EE7B7, 0xFFF87171, 0xFF071019),
            new Theme("guimie_yiye", "义夜", true, R.drawable.t_guimie_yiye,
                    0xFF0B0F17, 0xFF0E131D, 0xFF090C13, 0xFF131B28, 0xFF1B2638, 0xFF2B1921,
                    0xFFFFFFFF, 0xFFCEDAEB, 0xFF8896AB, 0xFF55CBFF, 0xFF70DCFF, 0xFF173252,
                    0xFF2A415E, 0xFF3273AB, 0xFFE14B4B, 0xFFF59E0B, 0xFF34D399, 0xFF06101A),
            new Theme("guimie_wuyi", "无一", true, R.drawable.t_guimie_wuyi,
                    0xFF091317, 0xFF0C181D, 0xFF070F13, 0xFF112228, 0xFF1A333B, 0xFF183942,
                    0xFFFFFFFF, 0xFFCDE5EA, 0xFF8EBAC2, 0xFF87EEF7, 0xFFA8F5FF, 0xFF1A4650,
                    0xFF295863, 0xFF308391, 0xFF2DD4BF, 0xFF60A5FA, 0xFFFBBF24, 0xFF071216),
            new Theme("guimie_dieren", "蝶忍", true, R.drawable.t_guimie_dieren,
                    0xFF100C18, 0xFF140F1F, 0xFF0D0914, 0xFF1B1429, 0xFF261C3B, 0xFF33234F,
                    0xFFFFFFFF, 0xFFDFD2F2, 0xFFBAA3D4, 0xFFD1ABFF, 0xFFE0C4FF, 0xFF3B275C,
                    0xFF4C3570, 0xFF794DB5, 0xFFF472B6, 0xFF38BDF8, 0xFF34D399, 0xFF0F091A),
            new Theme("guimie_shanyi", "善逸", true, R.drawable.t_guimie_shanyi,
                    0xFF121008, 0xFF17140A, 0xFF0E0C06, 0xFF1F1A0D, 0xFF2B2413, 0xFF382C12,
                    0xFFFFFFFF, 0xFFE8DFC2, 0xFFC9BA8E, 0xFFFFE066, 0xFFFFEB8A, 0xFF473712,
                    0xFF54431C, 0xFF91701D, 0xFFF59E0B, 0xFF38BDF8, 0xFFFB7185, 0xFF120E05),
            new Theme("huoying", "火影", true, R.drawable.t_huoying,
                    0xFF120F0C, 0xFF1E1813, 0xFF16120E, 0xFF1A1511, 0xFF241C15, 0xFF2C221A,
                    0xFFF6EEE4, 0xFFC6B4A2, 0xFF9E8D7C, 0xFFF07A28, 0xFFF2C14E, 0xFF33231A,
                    0xFF3A2C21, 0xFF49382A, 0xFF6BC98A, 0xFFE8B33C, 0xFFD8443C, 0xFF1A1208),
            new Theme("jojo", "乔乔", true, R.drawable.t_jojo,
                    0xFF120A1C, 0xFF1E1030, 0xFF150C22, 0xFF1A0F29, 0xFF241537, 0xFF2C1B42,
                    0xFFF4EBF8, 0xFFC4ACD2, 0xFF9E86AC, 0xFFB45CF0, 0xFFE4B23C, 0xFF2B1742,
                    0xFF3A2450, 0xFF4A2F63, 0xFF58D6A8, 0xFFE4B23C, 0xFFE0405A, 0xFF120A1C),
            new Theme("xianni", "仙逆", false, R.drawable.t_xianni,
                    0xFFF4F5F7, 0xFFE8EAEF, 0xFFFAFAFB, 0xFFFFFFFF, 0xFFF2F3F6, 0xFFE9EBF0,
                    0xFF14161A, 0xFF474C55, 0xFF5A6068, 0xFF1F2A44, 0xFF9E2B22, 0xFFE4E6EB,
                    0xFFD2D6DD, 0xFFC0C5CE, 0xFF2E7A5A, 0xFF8A6420, 0xFF96261F, 0xFFFFFFFF),
            new Theme("mushenji", "牧神", true, R.drawable.t_mushenji,
                    0xFF14120B, 0xFF201C12, 0xFF181509, 0xFF1B170F, 0xFF262014, 0xFF2E2718,
                    0xFFF2EADA, 0xFFC0B49A, 0xFF9C917A, 0xFFB98A3E, 0xFF6FA88F, 0xFF2E2515,
                    0xFF3A3223, 0xFF4A4030, 0xFF68C08C, 0xFFD6A94A, 0xFFD0483C, 0xFF14120B),
            new Theme("fanren", "凡人", true, R.drawable.t_fanren,
                    0xFF0A0F0C, 0xFF131A15, 0xFF0D140F, 0xFF101812, 0xFF17211B, 0xFF1E2A22,
                    0xFFEAF2E8, 0xFFAEC0AE, 0xFF8FA48F, 0xFF63B06A, 0xFFC9A85C, 0xFF1B2A1D,
                    0xFF212F24, 0xFF2C3E30, 0xFF6BC98A, 0xFFC9A85C, 0xFFD0483C, 0xFF060C08),
            new Theme("default", "默认", false, R.drawable.bg,
                    0xFFFDF6FF, 0xFFF1EEFF, 0xFFFBF3FF, 0xFFFFFFFF, 0xFFF8F1FF, 0xFFF3EBFB,
                    0xFF3B2E4F, 0xFF5B4E6E, 0xFF726587, 0xFFFF6FAE, 0xFF9B7BFF, 0xFFFFEAF4,
                    0xFFF0E4FA, 0xFFE3D2F6, 0xFF35C8A0, 0xFFFFB020, 0xFFD2453F, 0xFF0B0B0B),
            new Theme("ink", "水墨", false, R.drawable.t_ink,
                    0xFFF3EEE4, 0xFFE5DBCB, 0xFFF8F4EC, 0xFFFCFAF4, 0xFFEFE8DA, 0xFFE8DFCE,
                    0xFF211E19, 0xFF514A40, 0xFF686156, 0xFFA63B2A, 0xFF35564B, 0xFFDCC8B4,
                    0xFFD8CCB8, 0xFFC6B8A0, 0xFF4E7A57, 0xFFB5852F, 0xFF9C3A2C, 0xFFFFFFFF),
            new Theme("galaxy", "星河", true, R.drawable.t_galaxy,
                    0xFF0B1020, 0xFF1A2244, 0xFF121A33, 0xFF161E38, 0xFF1E2745, 0xFF222C4E,
                    0xFFE6ECFF, 0xFFA8B3D6, 0xFF8A96B7, 0xFF5C8DFF, 0xFFB47CFF, 0xFF2A3C68,
                    0xFF2A3358, 0xFF333E6A, 0xFF4FE0C0, 0xFFE0B14A, 0xFFE05A50, 0xFF0B0B0B),
            new Theme("abyss", "大墟", true, R.drawable.t_abyss,
                    0xFF0C1220, 0xFF161F30, 0xFF111A29, 0xFF141C2C, 0xFF1B2436, 0xFF212B40,
                    0xFFDCE6F5, 0xFFA4B2C8, 0xFF8694AB, 0xFFE8823C, 0xFF4E7FC8, 0xFF2C3448,
                    0xFF29334A, 0xFF33405A, 0xFF4FE0C0, 0xFFE0B14A, 0xFFE05A50, 0xFF0B0B0B),
            new Theme("blood", "天魔", true, R.drawable.t_blood,
                    0xFF140A0C, 0xFF231114, 0xFF1A0D10, 0xFF201014, 0xFF2A161A, 0xFF322024,
                    0xFFF0DCD8, 0xFFCAA09C, 0xFFA88581, 0xFFC0222B, 0xFF917039, 0xFF3A1D20,
                    0xFF3B2226, 0xFF48292D, 0xFF59C08E, 0xFFE0B14A, 0xFFE0483E, 0xFFFFFFFF),
            new Theme("qingshan", "青衫", false, R.drawable.t_qingshan,
                    0xFFEDF0E9, 0xFFDDE4DC, 0xFFF4F6F0, 0xFFFAFBF7, 0xFFE8EDE6, 0xFFDFE6DE,
                    0xFF1F2A26, 0xFF45504B, 0xFF5D6762, 0xFF3A6B5E, 0xFF8C6A3E, 0xFFCFDDD4,
                    0xFFD2DCD4, 0xFFC0CCC3, 0xFF3F7A57, 0xFFA17A2E, 0xFF9C3A2C, 0xFFFFFFFF),
            new Theme("jianqi", "剑气", true, R.drawable.t_jianqi,
                    0xFF0B1420, 0xFF152233, 0xFF101C2B, 0xFF131F2E, 0xFF1B2839, 0xFF223043,
                    0xFFE4EEF7, 0xFFA5B9C8, 0xFF879AAC, 0xFF6FB8D8, 0xFFD9B36B, 0xFF1F3042,
                    0xFF27374A, 0xFF304256, 0xFF55C7A6, 0xFFD9B36B, 0xFFE05A50, 0xFF0B0B0B),
            new Theme("swordgod", "剑神", true, R.drawable.t_swordgod,
                    0xFF070B14, 0xFF111A2A, 0xFF0C1320, 0xFF101826, 0xFF18222F, 0xFF1F2A3A,
                    0xFFF1EBDE, 0xFFB3AFA1, 0xFF949288, 0xFFE3C98F, 0xFF8FB6D8, 0xFF23283A,
                    0xFF252D3C, 0xFF2F394A, 0xFF5BD0A8, 0xFFE3C98F, 0xFFE06055, 0xFF0B0B0B),
            new Theme("zixu", "子虚", false, R.drawable.t_zixu,
                    0xFFF2F4F6, 0xFFE2E7EC, 0xFFF8FAFB, 0xFFFFFFFF, 0xFFEDF1F5, 0xFFE4EAF0,
                    0xFF1A2028, 0xFF48515F, 0xFF606874, 0xFF6E8CA8, 0xFF937178, 0xFFD4DFE8,
                    0xFFD6DDE5, 0xFFC4CDD7, 0xFF3F7A6A, 0xFFA17A2E, 0xFF9C3A2C, 0xFF0B0B0B),
            new Theme("yuanying", "元婴", true, R.drawable.t_yuanying,
                    0xFF07120F, 0xFF122019, 0xFF0D1714, 0xFF101C18, 0xFF18261F, 0xFF1F2E27,
                    0xFFE6F0E8, 0xFFA0B5AB, 0xFF85978F, 0xFF4FD8A8, 0xFFE4C36A, 0xFF1C2E28,
                    0xFF263530, 0xFF30403A, 0xFF4FD8A8, 0xFFE4C36A, 0xFFE06055, 0xFF0B0B0B),
            new Theme("jianma", "剑妈", true, R.drawable.t_jianma,
                    0xFF0A1218, 0xFF14202A, 0xFF0E1922, 0xFF121D26, 0xFF1A2732, 0xFF20303C,
                    0xFFE4EEF4, 0xFFA5B7C3, 0xFF8799A6, 0xFFBFE6FF, 0xFF7FA8C4, 0xFF1D2C38,
                    0xFF26343F, 0xFF30404C, 0xFF5FD0B4, 0xFFD9BE85, 0xFFE06055, 0xFF0B0B0B),
            new Theme("aliang", "阿良", true, R.drawable.t_aliang,
                    0xFF12100C, 0xFF241F18, 0xFF1A1712, 0xFF1E1A15, 0xFF28231C, 0xFF302A22,
                    0xFFF2EADA, 0xFFBAAF9C, 0xFF9C9281, 0xFFE8C27A, 0xFF9FB8C4, 0xFF2E2820,
                    0xFF312A21, 0xFF3C3429, 0xFF62C89C, 0xFFE8C27A, 0xFFE06055, 0xFF0B0B0B),
            new Theme("zhenhun", "镇魂", true, R.drawable.t_zhenhun,
                    0xFF0F0A0C, 0xFF201214, 0xFF170D10, 0xFF1B1114, 0xFF261619, 0xFF2E1C1F,
                    0xFFF0E6E2, 0xFFBE9E9B, 0xFF9E8381, 0xFFD8202A, 0xFF4A6FD8, 0xFF3A1A1E,
                    0xFF3A2226, 0xFF452A2E, 0xFF5CC0A0, 0xFFD9B060, 0xFFE0483E, 0xFFFFFFFF),
    };

    private static final String PREF = "dsipad.ui";
    private static final String KEY = "theme";

    /* —— 各界面直接引用的颜色，apply() 时整体替换，不能是 final —— */
    public static int BG, BG2, BG3, CARD, CARD_HI, CARD_HI2;
    public static int TEXT, SUB, DIM, ACCENT, ACCENT2, ACCENT_SOFT;
    public static int LINE, LINE2, GOOD, WARN, BAD, ON_ACCENT;
    public static boolean DARK;
    public static Theme CUR = THEMES[0];

    /**
     * Alpha byte of the readability veil over the background art at the top, middle and bottom of
     * the screen. The art is softened first, then washed in white (light skins) or BG2 (dark skins)
     * at these stops: weak enough that the colours still come through, strong enough that text
     * drawn straight on the art clears WCAG AA on every skin. iPad keeps the same values in
     * kBgVeilA in DsiPad.m.
     */
    public static final int[] VEIL_ALPHA = {0xD1, 0xE6, 0xF5};

    /**
     * Palette slots are designed to be filled areas: accent paints a button, text sits on top of it.
     * The same hue used as an icon stroke or a 10dp label on a light card drops to 2.6:1 and reads as
     * a smear, so every role that puts colour on a surface gets its own pre-shaded copy below.
     */
    public static int ACCENT_INK, ACCENT_CHIP, GOOD_INK, WARN_INK, BAD_INK, WARN_CHIP;

    /** WCAG 2.1 relative luminance of one colour channel. */
    private static double channel(int v) {
        double s = v / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    public static double luminance(int c) {
        return 0.2126 * channel((c >> 16) & 0xFF)
                + 0.7152 * channel((c >> 8) & 0xFF)
                + 0.0722 * channel(c & 0xFF);
    }

    /** Contrast ratio between two opaque colours, 1.0 … 21.0. */
    public static double contrast(int fg, int bg) {
        double a = luminance(fg), b = luminance(bg);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    /** Blend two colours, p = 0 gives a, p = 1 gives b. */
    public static int mix(int a, int b, double p) {
        int r = (int) Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * p);
        int g = (int) Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * p);
        int bl = (int) Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * p);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /**
     * Walk the colour toward black (on light surfaces) or white (on dark ones) until it clears the
     * target ratio. Hue is preserved, so the shaded copy still belongs to the same theme.
     */
    public static int inkOn(int fg, int bg, double target) {
        boolean toWhite = luminance(bg) < 0.5;
        for (int i = 0; i <= 100; i++) {
            int c = mix(fg, toWhite ? 0xFFFFFFFF : 0xFF000000, i / 100.0);
            if (contrast(c, bg) >= target) return c;
        }
        return toWhite ? 0xFFFFFFFF : 0xFF000000;
    }

    /**
     * Primary buttons paint an accent → accent2 gradient, so one end can swallow the label while
     * the other reads fine. Judge the theme's own onAccent against both ends and the midpoint, and
     * fall back to pure black or white when it fails anywhere.
     */
    public static int pickOnAccent(int a1, int a2, int given) {
        int mid = mix(a1, a2, 0.5);
        double worst = Math.min(Math.min(contrast(given, a1), contrast(given, a2)), contrast(given, mid));
        if (worst >= 4.5) return given;
        double black = Math.min(Math.min(contrast(0xFF000000, a1), contrast(0xFF000000, a2)),
                contrast(0xFF000000, mid));
        double white = Math.min(Math.min(contrast(0xFFFFFFFF, a1), contrast(0xFFFFFFFF, a2)),
                contrast(0xFFFFFFFF, mid));
        return black >= white ? 0xFF000000 : 0xFFFFFFFF;
    }

    /** 手柄缩略图下面那条握把：跟主题走，不再写死淡紫 */
    public static int grip() { return mix(CARD_HI, ACCENT_SOFT, 0.5); }

    /** 触摸板被当成鼠标：系统会在屏幕上画一个箭头。整窗换成空指针图标，把它抹掉 */
    public static void hidePointer(android.app.Activity a) {
        try {
            a.getWindow().getDecorView().setPointerIcon(
                    android.view.PointerIcon.getSystemIcon(a, android.view.PointerIcon.TYPE_NULL));
        } catch (Throwable ignored) { }
    }

    /** 横屏整窗全屏（状态栏/导航栏都不留），竖屏保留状态栏。窗口焦点回来的那一下也要刷一次，
        有些 ROM 在切前台、拔插、下拉通知后会自己把系统栏放回来 */
    public static void immersive(android.app.Activity a) {
        boolean land = a.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        try {
            /* Two independent switches on purpose. The legacy system-ui flags are what actually tells
               the window manager to drop the bars, but some ROMs (ColorOS among them) keep the status
               bar laid out while only those flags are set; FLAG_FULLSCREEN goes through the window
               attributes path, so one of the two always lands. */
            if (land) a.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
            else a.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        } catch (Throwable ignored) { }
        try {
            a.getWindow().getDecorView().setSystemUiVisibility(
                    com.jamlee.ds4ipad.core.Immersive.flags(land, DARK));
        } catch (Throwable ignored) { }
    }

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    public static void apply(Theme t) {
        CUR = t;
        DARK = t.dark;
        BG = t.bg(); BG2 = t.bg2(); BG3 = t.bg3();
        CARD = t.card(); CARD_HI = t.card2(); CARD_HI2 = t.card3();
        TEXT = t.text(); SUB = t.sub(); DIM = t.dim();
        ACCENT = t.accent(); ACCENT2 = t.accent2(); ACCENT_SOFT = t.accentSoft();
        LINE = t.line(); LINE2 = t.line2();
        GOOD = t.good(); WARN = t.warn(); BAD = t.bad(); ON_ACCENT = t.onAccent();

        /* 4.5 with a hair of headroom: rounding in a 0–255 blend must not land at 4.49 */
        double body = 4.5 * 1.02;
        ACCENT_INK = inkOn(ACCENT, CARD, body);
        ACCENT_CHIP = inkOn(ACCENT, ACCENT_SOFT, body);
        GOOD_INK = inkOn(GOOD, CARD, body);
        WARN_INK = inkOn(WARN, CARD, body);
        BAD_INK = inkOn(BAD, CARD, body);
        /* the warn chip paints 12% warn over the card, so judge the label on that blend */
        WARN_CHIP = inkOn(WARN, mix(CARD, WARN, 0.12), body);
        ON_ACCENT = pickOnAccent(ACCENT, ACCENT2, ON_ACCENT);
    }

    public static int index(Context c) {
        int i = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getInt(KEY, 0);
        if (i < 0 || i >= THEMES.length) i = 0;
        return i;
    }

    /** 皮肤 key → 下标：iPad 那边只认 key，两头靠它对齐 */
    public static int indexOfKey(String key) {
        if (key == null) return -1;
        for (int i = 0; i < THEMES.length; i++) if (THEMES[i].key.equals(key)) return i;
        return -1;
    }

    public static void setIndex(Context c, int i) {        if (i < 0 || i >= THEMES.length) i = 0;
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putInt(KEY, i).commit(); /* 同步写，recreate 立刻能读到 */
        apply(THEMES[i]);
    }

    /** Activity 起来第一件事就调：把上次选的配色装好 */
    public static void load(Context c) {
        apply(THEMES[index(c)]);
    }

    public static GradientDrawable round(int color, int radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable roundStroke(int fill, int stroke, int radiusDp, Context c, int wDp) {
        GradientDrawable g = round(fill, radiusDp, c);
        g.setStroke(dp(c, wDp), stroke);
        return g;
    }

    /** 整屏背景：三个色做斜向渐变，暗色主题自然压下去 */
    public static GradientDrawable background(Context c) {
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{BG, BG3, BG2});
    }

    /** true when the two slots sit on opposite sides of the wheel (vermilion vs ink green) */
    private static boolean farHue(int a, int b) {
        float[] x = new float[3];
        float[] y = new float[3];
        android.graphics.Color.colorToHSV(a, x);
        android.graphics.Color.colorToHSV(b, y);
        if (x[1] < 0.12f || y[1] < 0.12f) return false;
        double d = Math.abs(x[0] - y[0]);
        return Math.min(d, 360 - d) > 50;
    }

    /**
     * 强调色：主色 → 副色的水平渐变。两槽跨色相太远时（水墨的朱红配墨绿）
     * 只取 35% 副色，渐变留在同一族里，不把红配绿摆在一颗按钮上。
     */
    public static GradientDrawable accent(Context c, int radiusDp) {
        int second = farHue(ACCENT, ACCENT2) ? mix(ACCENT, ACCENT2, 0.35) : ACCENT2;
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT, new int[]{ACCENT, second});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    /** Low-alpha accent laid over a card, chip or plain button while it is held down. */
    private static int rippleInk() {
        return (0x22 << 24) | (ACCENT & 0x00FFFFFF);
    }

    /**
     * Rounded surface that answers a press: the skin's accent ripples inside the shape. A view that
     * is not clickable never enters the pressed state, so a plain card costs nothing and any row
     * handed an OnClickListener gets touch feedback without another line.
     */
    private static RippleDrawable pressable(GradientDrawable surface, int radiusDp, int ink, Context c) {
        return new RippleDrawable(ColorStateList.valueOf(ink), surface, round(0xFFFFFFFF, radiusDp, c));
    }

    /** Flat rounded surface with press feedback: back button, tab pills, dialog rows. */
    public static RippleDrawable tapRound(int fill, int radiusDp, Context c) {
        return pressable(round(fill, radiusDp, c), radiusDp, rippleInk(), c);
    }

    /** Accent gradient with press feedback: primary buttons and the selected tab. */
    public static RippleDrawable tapAccent(Context c, int radiusDp) {
        int ink = (0x33 << 24) | (ON_ACCENT & 0x00FFFFFF);
        return pressable(accent(c, radiusDp), radiusDp, ink, c);
    }

    /** Ripple-only foreground for a tile whose artwork hides the background (theme grid). */
    public static RippleDrawable tapOver(int radiusDp, Context c) {
        return new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, round(0xFFFFFFFF, radiusDp, c));
    }

    /**
     * 主卡：描边替代阴影。深色主题上 elevation 投出来的影子根本看不见，
     * 浅色主题又糊出一圈灰边，所以统一改成 1dp 描边 + 无 elevation。
     */
    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(pressable(roundStroke(CARD, LINE, 20, c, 1), 20, rippleInk(), c));
        int p = dp(c, 16);
        l.setPadding(p, p, p, p);
        return l;
    }

    /**
     * 数字用等宽：`P1`…`P16` 这类带数字的短标签排在固定宽度的小格子里，
     * 比例字体每次换数字都会左右挪半个像素，等宽字体才不会抖。
     */
    public static void mono(TextView t, boolean bold) {
        t.setTypeface(android.graphics.Typeface.MONOSPACE, bold
                ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    }

    public static TextView label(Context c, String text, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
        return t;
    }

    /**
     * 按钮：主操作是实心渐变，次级操作一律做成纯文字按钮 ——
     * 国内 App 的习惯就是这样，描边小胶囊看着像十年前的后台。
     */
    public static TextView button(Context c, String text, boolean primary) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        if (primary) {
            t.setTextSize(15);
            t.setTypeface(null, android.graphics.Typeface.BOLD);
            t.setTextColor(ON_ACCENT);
            t.setBackground(tapAccent(c, 12));
        } else {
            t.setTextSize(14.5f);
            t.setTextColor(SUB);
            t.setBackground(ripple(0x1A000000 | (ACCENT2 & 0x00FFFFFF)));
        }
        int h = dp(c, 40), w = dp(c, 12);
        t.setPadding(w, 0, w, 0);
        t.setMinHeight(h);
        t.setMinWidth(dp(c, primary ? 64 : 0));
        t.setClickable(true);
        return t;
    }

    private static android.graphics.drawable.RippleDrawable ripple(int color) {
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(color), null, null);
    }

    /** 小标签：浅底、无描边，接近国内 App 里那种灰底小标签 */
    public static TextView chip(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(12.5f);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(SUB);
        t.setBackground(pressable(round(CARD_HI, 8, c), 8, rippleInk(), c));
        t.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        t.setMinHeight(dp(c, 32));
        t.setClickable(true);
        return t;
    }

    /** 端口号那种「当前值」的标签 */
    public static void accentChip(TextView t, boolean warn, Context c) {
        int col = warn ? WARN_CHIP : ACCENT_CHIP;
        t.setTextColor(col);
        int fill = warn ? ((0x1F << 24) | (WARN & 0x00FFFFFF)) : ACCENT_SOFT;
        int ink = warn ? ((0x22 << 24) | (WARN & 0x00FFFFFF)) : rippleInk();
        t.setBackground(pressable(round(fill, 8, c), 8, ink, c));
    }

    /** 纯文字按钮：无边框、无底色，只有文字和一道点按涟漪 */
    public static TextView textBtn(Context c, String text, int color) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 8), 0, dp(c, 8), 0);
        t.setMinHeight(dp(c, 32));
        t.setClickable(true);
        t.setBackground(ripple((0x22 << 24) | (ACCENT & 0x00FFFFFF)));
        return t;
    }

    /**
     * Skin artwork reduced to soft colour fields: each bilinear halving averages four pixels, and
     * repeating it leaves no face or lettering to fight the labels drawn straight on the screen.
     * The ImageView stretches the small bitmap back to full screen with filtering on.
     */
    public static Bitmap softenedArt(Context c, int resId) {
        Bitmap src = BitmapFactory.decodeResource(c.getResources(), resId);
        if (src == null) return null;
        Bitmap cur = src;
        while (cur.getWidth() > 48 || cur.getHeight() > 48) {
            int w = Math.max(1, cur.getWidth() / 2), h = Math.max(1, cur.getHeight() / 2);
            Bitmap next = Bitmap.createScaledBitmap(cur, w, h, true);
            if (cur != src) cur.recycle();
            cur = next;
        }
        if (cur != src) src.recycle();
        return cur;
    }

    public static final int ICON_PAD = 0, ICON_PALETTE = 1, ICON_GEAR = 2;

    /**
     * Square icon button for the top bar: ICON_PAD / ICON_PALETTE / ICON_GEAR drawn as a vector
     * stroke in tint on a rounded fill, so the mark follows the skin instead of carrying colours of
     * its own. The size is set by the caller's LayoutParams.
     */
    public static View iconButton(Context c, final int kind, int bg, int stroke, int tint) {
        final int tintColor = tint, bgColor = bg;
        View v = new View(c) {
            @Override protected void onDraw(Canvas cv) {
                float s = Math.min(getWidth(), getHeight());
                cv.save();
                cv.translate((getWidth() - s) / 2f, (getHeight() - s) / 2f);
                cv.scale(s / 36f, s / 36f);
                drawGlyph(cv, kind, tintColor, bgColor);
                cv.restore();
            }
        };
        GradientDrawable content = round(bg, 12, c);
        if (stroke != 0) content.setStroke(dp(c, 1), stroke);
        /* the rounded shape is the mask too, so the ripple stops at the corner instead of
           filling the square around it */
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22000000 | (tint & 0x00FFFFFF)),
                content, round(0xFFFFFFFF, 12, c)));
        v.setClickable(true);
        return v;
    }

    private static void drawGlyph(Canvas cv, int kind, int tint, int bg) {
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setColor(tint);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(tint);
        fill.setStyle(Paint.Style.FILL);
        if (kind == ICON_PAD) {
            line.setStrokeWidth(1.9f);
            cv.drawRoundRect(new RectF(7.5f, 11f, 28.5f, 25f), 7f, 7f, line);
            cv.drawLine(11.8f, 18f, 16.2f, 18f, line);
            cv.drawLine(14f, 15.8f, 14f, 20.2f, line);
            cv.drawCircle(22.0f, 17.2f, 1.45f, fill);
            cv.drawCircle(24.7f, 17.2f, 1.45f, fill);
        } else if (kind == ICON_PALETTE) {
            line.setStrokeWidth(1.8f);
            cv.drawCircle(18f, 18f, 8f, line);
            cv.drawCircle(13.2f, 15.4f, 1.55f, fill);
            cv.drawCircle(17.0f, 13.0f, 1.55f, fill);
            cv.drawCircle(21.0f, 14.2f, 1.55f, fill);
            fill.setColor(bg);
            cv.drawCircle(23.2f, 22.2f, 3.0f, fill);
        } else if (kind == ICON_GEAR) {
            line.setStrokeWidth(1.7f);
            cv.drawCircle(18f, 18f, 4.9f, line);
            line.setStrokeWidth(2.0f);
            for (int i = 0; i < 8; i++) {
                double a = i * Math.PI / 4.0;
                cv.drawLine(18f + (float) Math.cos(a) * 5.6f, 18f + (float) Math.sin(a) * 5.6f,
                        18f + (float) Math.cos(a) * 8.4f, 18f + (float) Math.sin(a) * 8.4f, line);
            }
            line.setStrokeWidth(1.7f);
            cv.drawCircle(18f, 18f, 1.8f, line);
        }
    }
}
