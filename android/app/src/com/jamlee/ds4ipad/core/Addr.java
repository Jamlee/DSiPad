package com.jamlee.ds4ipad.core;

/**
 * 手填地址的清洗：把中文输入法打出来的点号换回英文句点。
 *
 * <p>手机上「手动填写地址」这一格是普通文本框，中文输入法下点号键给出的是全角「。」，
 * 数字也可能是全角「１９２」。以前这里直接把原文交给 {@code Cfg.setIp}，于是地址变成
 * {@code 192。168。31。123}，发出去的包永远没有回应，界面只给一句「没有回应，确认同网」，
 * 人不会想到是自己那个句号。
 */
public final class Addr {

    private Addr() {
    }

    /** 清洗一个手填地址：全角数字转半角、各种点号统一成「.」、去掉空白。 */
    public static String ip(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '\u00A0') continue;
            if (ch >= '０' && ch <= '９') {
                sb.append((char) ('0' + (ch - '０')));
            } else if (ch == '。' || ch == '．' || ch == '｡' || ch == '·' || ch == '、' || ch == '▪') {
                /* 中文输入法的句号、全角句点、日文句点、间隔号——看起来都是点，意思也都是点 */
                sb.append('.');
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /** 端口：手填时同样可能带全角数字，顺手一起清。清了还是空的就退回默认。 */
    public static int port(String raw, int fallback) {
        String s = ip(raw);
        try {
            int p = Integer.parseInt(s);
            return p > 0 && p < 65536 ? p : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }
}
