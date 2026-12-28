package com.jamlee.ds4ipad;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;

/**
 * The FAQ, shown inside the app.
 *
 * <p>A browser intent would hand the address to whatever browser the phone ships, and the one on
 * this phone puts an interstitial in front of any site it does not know — "site safety warning",
 * with a feed behind it — before the page the reader asked for. Nothing is being downloaded here
 * and nothing is typed into the page, so a plain WebView showing the site is both shorter and
 * quieter than that.
 */
public class FaqActivity extends Activity {

    private WebView web;
    private PadBus.Tail tail;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        Ui.hidePointer(this);
        L.init(new Cfg(this).lang());
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        Ui.immersive(this);
        setContentView(build());
        Probe.track(this, "FaqActivity");
        tail = Page.leaveOnPad(this);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        PadBus.get().clearTail(tail);
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private View build() {
        LinearLayout page = Page.screen(this, L.s("常见问题", "FAQ"));
        LinearLayout body = Page.body(this, page);

        web = new WebView(this);
        web.setBackgroundColor(Ui.BG);
        web.getSettings().setJavaScriptEnabled(false);
        /* The page is corrected by deploying, so a cached copy is the one thing that can show a
           question that was already answered or removed. Always ask the network. */
        web.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        web.setWebViewClient(new WebViewClient());
        web.loadUrl(com.jamlee.ds4ipad.core.Faq.url(L.zh()));
        body.addView(web, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        return page;
    }
}