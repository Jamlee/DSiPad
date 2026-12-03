package com.jamlee.ds4ipad;

import java.util.Locale;

/**
 * 界面文案：默认英文，系统语言是中文时用中文；设置里可以强制中文 / 英文。
 * 用法：L.s("中文", "English") —— 就地给两版，不维护键表。
 */
public class L {
    public static final String AUTO = "auto", ZH = "zh", EN = "en";
    private static String mode = AUTO;

    public static void init(String lang) {
        mode = (lang == null || lang.isEmpty()) ? AUTO : lang;
    }

    public static String mode() { return mode; }

    public static boolean zh() {
        if (ZH.equals(mode)) return true;
        if (EN.equals(mode)) return false;
        return Locale.getDefault().getLanguage().startsWith("zh");
    }

    public static String s(String zhText, String enText) {
        return zh() ? zhText : enText;
    }
}
