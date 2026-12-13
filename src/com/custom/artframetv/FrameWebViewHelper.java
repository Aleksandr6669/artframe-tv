package com.custom.artframetv;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

public class FrameWebViewHelper {
    private static final String TAG = "ArtFrameTV";
    private static final String LOCAL_HOST = "artframe.app";
    private static final String ARTFRAME_DREAM = "com.custom.artframetv/com.custom.artframetv.ArtDreamService";
    private static final String GOOGLE_DREAM = "com.google.android.apps.tv.dreamx/com.google.android.apps.tv.dreamx.service.Backdrop";
    private static final String YT_CLEAN_CSS =
            "<style id=\"af-clean\">" +
            ".ytp-chrome-top,.ytp-chrome-bottom,.ytp-gradient-top,.ytp-gradient-bottom," +
            ".ytp-spinner,.ytp-bezel,.ytp-bezel-text-wrapper,.ytp-pause-overlay," +
            ".ytp-cued-thumbnail-overlay,.ytp-watermark,.ytp-title,.ytp-ce-element," +
            ".ytp-endscreen-content,.ytp-large-play-button,.ytp-impression-link," +
            ".ytp-cards-teaser,.ytp-show-cards-title,.ytp-youtube-button," +
            ".player-controls-overlay,.player-controls-content,.player-controls-middle," +
            ".player-controls-top,.player-controls-bottom,.player-controls-background," +
            ".ytm-autonav-overlay,.spinner,.ytm-spinner,.icon-button," +
            "button,svg,[role=\"button\"],[role=\"slider\"],[role=\"progressbar\"]" +
            "{opacity:0!important;visibility:hidden!important;pointer-events:none!important;}" +
            "</style>";

    public interface ExitCallback {
        void onExitRequested();
    }

    public static class Host {
        private final Context uiCtx;
        private final FrameLayout root;
        private final WebView webView;
        private WebView sceneWebView;
        private String activeSceneUrl = "";

        @SuppressLint("SetJavaScriptEnabled")
        public Host(final Context ctx, ExitCallback exitCallback, boolean isDream) {
            this.uiCtx = ctx;
            root = new FrameLayout(ctx);
            root.setBackgroundColor(Color.BLACK);

            webView = new WebView(ctx);
            webView.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            webView.setBackgroundColor(Color.BLACK);
            webView.setFocusable(true);
            webView.setFocusableInTouchMode(true);
            webView.setVerticalScrollBarEnabled(false);
            webView.setHorizontalScrollBarEnabled(false);

            WebSettings s = webView.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setDatabaseEnabled(true);
            s.setAllowFileAccess(true);
            s.setMediaPlaybackRequiresUserGesture(false);
            s.setLoadsImagesAutomatically(true);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

            String defaultUa = s.getUserAgentString();
            webView.setWebViewClient(new AssetWebViewClient(ctx, defaultUa));
            webView.setWebChromeClient(new CleanWebChromeClient());
            webView.addJavascriptInterface(new TvBridge(ctx.getApplicationContext(), this, exitCallback, isDream), "AndroidTV");
            LocalUploadServer srv = LocalUploadServer.get(ctx);
            srv.ensureStarted();
            srv.setListener(new WebViewChangeListener(webView));
            webView.loadUrl("https://" + LOCAL_HOST + "/index.html");
            root.addView(webView);
        }

        private static class WebViewChangeListener implements LocalUploadServer.ChangeListener {
            private final WebView wv;

            WebViewChangeListener(WebView wv) {
                this.wv = wv;
            }

            @Override
            public void onUserContentChanged(final String action, final String itemId) {
                wv.post(() -> {
                    String a = action != null ? action.replace("'", "") : "refresh";
                    String id = itemId != null ? itemId.replace("'", "") : "";
                    wv.evaluateJavascript("window.onUserContentChanged && window.onUserContentChanged('" + a + "','" + id + "')", null);
                });
            }
        }

        private static class CleanWebChromeClient extends WebChromeClient {
            @Override
            public Bitmap getDefaultVideoPoster() {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }

            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage cm) {
                Log.i(TAG, "JS[" + cm.messageLevel() + "]: " + cm.message() + " (" + cm.sourceId() + ":" + cm.lineNumber() + ")");
                return true;
            }
        }

        private static class AssetWebViewClient extends WebViewClient {
            private final Context ctx;
            private final String userAgent;

            AssetWebViewClient(Context ctx, String userAgent) {
                this.ctx = ctx;
                this.userAgent = userAgent;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri != null && LOCAL_HOST.equals(uri.getHost())) {
                    String path = uri.getPath();
                    if (path == null || path.isEmpty() || "/".equals(path)) {
                        path = "/index.html";
                    }
                    if (path.startsWith("/")) {
                        path = path.substring(1);
                    }
                    if (path.startsWith("user/art/")) {
                        String fname = path.substring("user/art/".length());
                        java.io.File uf = LocalUploadServer.get(ctx).getArtFile(fname);
                        if (uf != null) {
                            try {
                                Map<String, String> headers = new HashMap<>();
                                headers.put("Access-Control-Allow-Origin", "*");
                                headers.put("Cache-Control", "max-age=86400");
                                return new WebResourceResponse("image/jpeg", null, 200, "OK", headers, new java.io.FileInputStream(uf));
                            } catch (Exception e) {
                                Log.w(TAG, "User art open err: " + e.getMessage());
                            }
                        }
                    }
                    try {
                        InputStream is = ctx.getAssets().open(path);
                        String mime = guessMime(path);
                        Map<String, String> headers = new HashMap<>();
                        headers.put("Access-Control-Allow-Origin", "*");
                        boolean isCode = path.endsWith(".html") || path.endsWith(".js") || path.endsWith(".css");
                        headers.put("Cache-Control", isCode ? "no-store" : "max-age=86400");
                        return new WebResourceResponse(mime, "UTF-8", 200, "OK", headers, is);
                    } catch (Exception e) {
                        Log.w(TAG, "Asset not found: " + path);
                    }
                }
                if (uri != null && "GET".equalsIgnoreCase(request.getMethod())) {
                    String host = uri.getHost();
                    String path = uri.getPath();
                    if (("www.youtube.com".equals(host) || "youtube.com".equals(host))
                            && path != null && path.startsWith("/embed/")) {
                        WebResourceResponse clean = fetchCleanYouTubeEmbed(uri.toString(), request.getRequestHeaders());
                        if (clean != null) return clean;
                    }
                }
                return super.shouldInterceptRequest(view, request);
            }

            private WebResourceResponse fetchCleanYouTubeEmbed(String urlStr, Map<String, String> reqHeaders) {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(urlStr).openConnection();
                    conn.setInstanceFollowRedirects(true);
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(10000);
                    if (reqHeaders != null) {
                        for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                            String k = e.getKey();
                            if (k != null && !k.equalsIgnoreCase("Accept-Encoding")) {
                                conn.setRequestProperty(k, e.getValue());
                            }
                        }
                    }
                    conn.setRequestProperty("User-Agent", userAgent);
                    conn.setRequestProperty("Accept-Encoding", "gzip");
                    conn.setRequestProperty("Referer", "https://" + LOCAL_HOST + "/");
                    String cookie = CookieManager.getInstance().getCookie(urlStr);
                    if (cookie != null && !cookie.isEmpty()) {
                        conn.setRequestProperty("Cookie", cookie);
                    }
                    int code = conn.getResponseCode();
                    if (code != 200) return null;
                    InputStream raw = conn.getInputStream();
                    String enc = conn.getContentEncoding();
                    InputStream in = (enc != null && enc.toLowerCase().contains("gzip"))
                            ? new java.util.zip.GZIPInputStream(raw) : raw;
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    String html = out.toString("UTF-8");
                    int headIdx = html.indexOf("</head>");
                    if (headIdx >= 0) {
                        html = html.substring(0, headIdx) + YT_CLEAN_CSS + html.substring(headIdx);
                    } else {
                        html = YT_CLEAN_CSS + html;
                    }
                    byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
                    Map<String, String> respHeaders = new HashMap<>();
                    respHeaders.put("Cache-Control", "no-store");
                    return new WebResourceResponse("text/html", "UTF-8", 200, "OK", respHeaders, new ByteArrayInputStream(bytes));
                } catch (Exception e) {
                    Log.w(TAG, "Clean YT embed fallback: " + e.getMessage());
                    return null;
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }

        private static String guessMime(String path) {
            String p = path.toLowerCase();
            if (p.endsWith(".html")) return "text/html";
            if (p.endsWith(".js")) return "application/javascript";
            if (p.endsWith(".css")) return "text/css";
            if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
            if (p.endsWith(".png")) return "image/png";
            if (p.endsWith(".svg")) return "image/svg+xml";
            if (p.endsWith(".webp")) return "image/webp";
            return "application/octet-stream";
        }

        public View getRootView() {
            return root;
        }

        public WebView getWebView() {
            return webView;
        }

        private static class SceneWebViewClient extends WebViewClient {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }
        }

        @SuppressLint("SetJavaScriptEnabled")
        public void setWebSceneUrl(final String url) {
            root.post(() -> {
                String clean = url != null ? url.trim() : "";
                if (clean.isEmpty()) {
                    activeSceneUrl = "";
                    webView.setBackgroundColor(Color.BLACK);
                    if (sceneWebView != null) {
                        sceneWebView.loadUrl("about:blank");
                        sceneWebView.onPause();
                        sceneWebView.setVisibility(View.GONE);
                    }
                    return;
                }
                if (sceneWebView == null) {
                    sceneWebView = new WebView(uiCtx);
                    sceneWebView.setLayoutParams(new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    sceneWebView.setBackgroundColor(Color.BLACK);
                    sceneWebView.setFocusable(false);
                    sceneWebView.setFocusableInTouchMode(false);
                    sceneWebView.setVerticalScrollBarEnabled(false);
                    sceneWebView.setHorizontalScrollBarEnabled(false);
                    WebSettings ws = sceneWebView.getSettings();
                    ws.setJavaScriptEnabled(true);
                    ws.setDomStorageEnabled(true);
                    ws.setDatabaseEnabled(true);
                    ws.setMediaPlaybackRequiresUserGesture(false);
                    ws.setLoadsImagesAutomatically(true);
                    ws.setUseWideViewPort(true);
                    ws.setLoadWithOverviewMode(true);
                    ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                    sceneWebView.setWebViewClient(new SceneWebViewClient());
                    sceneWebView.setWebChromeClient(new CleanWebChromeClient());
                    root.addView(sceneWebView, 0);
                }
                webView.setBackgroundColor(Color.TRANSPARENT);
                sceneWebView.setVisibility(View.VISIBLE);
                sceneWebView.onResume();
                if (!clean.equals(activeSceneUrl)) {
                    activeSceneUrl = clean;
                    sceneWebView.loadUrl(clean);
                }
            });
        }

        public void onResume() {
            webView.onResume();
            webView.resumeTimers();
            if (sceneWebView != null && sceneWebView.getVisibility() == View.VISIBLE) {
                sceneWebView.onResume();
            }
            webView.post(() -> webView.evaluateJavascript("window.onTvResume && window.onTvResume()", null));
        }

        public void onPause() {
            webView.evaluateJavascript("window.onTvPause && window.onTvPause()", null);
            if (sceneWebView != null) {
                sceneWebView.onPause();
            }
            webView.pauseTimers();
            webView.onPause();
        }

        public void trimMemory() {
            webView.clearCache(false);
            if (sceneWebView != null) sceneWebView.clearCache(false);
        }

        public void destroy() {
            if (sceneWebView != null) {
                sceneWebView.loadUrl("about:blank");
                sceneWebView.destroy();
                sceneWebView = null;
            }
            webView.loadUrl("about:blank");
            webView.destroy();
        }
    }

    public static class TvBridge {
        private final Context appCtx;
        private final Host host;
        private final ExitCallback exitCallback;
        private final boolean isDream;

        public TvBridge(Context appCtx, Host host, ExitCallback exitCallback, boolean isDream) {
            this.appCtx = appCtx;
            this.host = host;
            this.exitCallback = exitCallback;
            this.isDream = isDream;
        }

        @JavascriptInterface
        public void setWebSceneUrl(String url) {
            if (host != null) host.setWebSceneUrl(url);
        }

        @JavascriptInterface
        public void exitApp() {
            if (exitCallback != null) exitCallback.onExitRequested();
        }

        @JavascriptInterface
        public boolean isScreensaver() {
            return isDream;
        }

        @JavascriptInterface
        public String getSystemScreensaver() {
            try {
                String cur = Settings.Secure.getString(appCtx.getContentResolver(), "screensaver_components");
                if (cur != null && cur.contains("com.custom.artframetv")) {
                    return "artframe";
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed to read screensaver_components", e);
            }
            return "google";
        }

        @JavascriptInterface
        public String getUploadUrl() {
            return LocalUploadServer.get(appCtx).getUploadBaseUrl();
        }

        @JavascriptInterface
        public String getUserDataJson() {
            return LocalUploadServer.get(appCtx).getUserDataJsonString();
        }

        @JavascriptInterface
        public boolean setSystemScreensaver(String mode) {
            try {
                ContentResolver cr = appCtx.getContentResolver();
                String target = "google".equals(mode) ? GOOGLE_DREAM : ARTFRAME_DREAM;
                Settings.Secure.putInt(cr, "screensaver_enabled", 1);
                Settings.Secure.putInt(cr, "screensaver_activate_on_sleep", 1);
                Settings.Secure.putInt(cr, "screensaver_activate_on_dock", 1);
                Settings.Secure.putString(cr, "screensaver_components", target);
                Settings.Secure.putString(cr, "screensaver_default_component", target);
                return true;
            } catch (Exception e) {
                Log.e(TAG, "Failed to update screensaver_components", e);
                return false;
            }
        }
    }

    public static boolean handleKey(Host host, KeyEvent event) {
        if (host == null || host.getWebView() == null || event == null || event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
        }
        String key = null;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
                key = "UP";
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                key = "DOWN";
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                key = "LEFT";
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                key = "RIGHT";
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                key = "OK";
                break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_SETTINGS:
                key = "MENU";
                break;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                key = "BACK";
                break;
            default:
                return false;
        }
        final String jsKey = key;
        WebView wv = host.getWebView();
        wv.post(() -> wv.evaluateJavascript("window.onTvKey && window.onTvKey('" + jsKey + "')", null));
        return true;
    }
}
