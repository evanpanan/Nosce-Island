package com.cooper.nosceisland;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Display-only TradingView embeds. No JS bridge, account cookies or quote extraction. */
final class StockWidget extends WebView {
    private static final Pattern US = Pattern.compile("stock:(NASDAQ|NYSE):[A-Z][A-Z0-9.-]{0,15}");
    private static String template;
    private final String html;

    static boolean supports(String id) {
        return id != null && US.matcher(id).matches();
    }

    StockWidget(Activity owner, String id, boolean quote, IslandUi ui) {
        super(owner);
        if (!supports(id)) throw new IllegalArgumentException("Unknown stock");
        String options = "symbol=" + id.substring(6).replace('-', '.') + "&amp;lang=" + IslandLanguage.code(owner)
                + "&amp;dark=" + (ui.dark ? 1 : 0) + "&amp;view=" + (quote ? "quote" : "chart");
        setBackgroundColor(ui.surface);
        WebSettings settings = getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                Uri url = request.getUrl();
                String host = url.getHost();
                if (request.hasGesture() && "https".equals(url.getScheme()) && host != null
                        && (host.equals("tradingview.com") || host.endsWith(".tradingview.com") || host.equals("finance.yahoo.com"))) {
                    try { owner.startActivity(new Intent(Intent.ACTION_VIEW, url)); }
                    catch (ActivityNotFoundException ignored) { }
                }
                return true;
            }
        });
        html = template(owner).replace("<body>", "<body data-options=\"" + options + "\">");
        refresh();
    }

    private static String template(Activity owner) {
        if (template != null) return template;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                owner.getResources().openRawResource(R.raw.stock), StandardCharsets.UTF_8))) {
            StringBuilder result = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) result.append(line).append('\n');
            template = result.toString();
            return template;
        } catch (IOException e) {
            return IslandLanguage.text(owner, "暂无报价");
        }
    }

    void refresh() {
        loadDataWithBaseURL("https://appassets.androidplatform.net/", html, "text/html", "UTF-8", null);
    }

    void release() {
        if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
        stopLoading();
        destroy();
    }
}
