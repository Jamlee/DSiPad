package com.jamlee.ds4ipad.core;

/**
 * Where the board's FAQ link goes.
 *
 * <p>The questions that come back most are about the phone's own settings — the accessibility
 * switch the ROM clears, and where a pad's slot and map went — so the answer lives on the site
 * rather than in a dialog that would have to be rewritten with every release.
 */
public final class Faq {

    /** Page in English. */
    public static final String EN = "https://dsipad.pages.dev/faq.html";

    /** Page in Chinese, same questions. */
    public static final String ZH = "https://dsipad.pages.dev/zh/faq.html";

    private Faq() {
    }

    /** @param zh true when the UI is in Chinese */
    public static String url(boolean zh) {
        return zh ? ZH : EN;
    }
}