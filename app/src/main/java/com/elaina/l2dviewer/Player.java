package com.elaina.l2dviewer;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 显示区：一个透明 WebView 跑 pixi + Cubism。
 *
 * 页面和模型都走假域名 http://l2d.local（/app/ 取 assets，/m/ 取模型目录），
 * 这样图片是同源加载，不会碰上 file:// 的各种限制。
 * 贴图按当前「贴图上限」现场缩小，改参数即时生效，不用重新导入。
 */
public class Player extends FrameLayout {

    public interface Listener {
        void onStat(String line);

        void onWarn(String line);
    }

    private static final String TAG = "L2dPlayer";
    private static final String HOST = "l2d.local";

    private final WebView web;
    private final TextView error;
    private final L2dStore store;
    private final Map<String, byte[]> cache = new HashMap<>();

    private Listener listener;
    private String modelUrl = "";
    private String pageUrl = "";
    private boolean fellBack;

    @SuppressLint("SetJavaScriptEnabled")
    Player(Context c, L2dStore store) {
        super(c);
        this.store = store;
        setBackgroundColor(Color.TRANSPARENT);

        web = new WebView(c);
        web.setBackgroundColor(Color.TRANSPARENT);
        addView(web, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        error = new TextView(c);
        error.setTextColor(Color.WHITE);
        error.setTextSize(11f);
        error.setBackgroundColor(Color.argb(210, 160, 0, 40));
        error.setPadding(16, 12, 16, 12);
        error.setVisibility(GONE);
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP;
        addView(error, lp);

        setup();
    }

    void setListener(Listener l) {
        listener = l;
    }

    private void setup() {
        try {
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setAllowFileAccess(false);
            s.setMediaPlaybackRequiresUserGesture(false);
            s.setCacheMode(WebSettings.LOAD_NO_CACHE);
            s.setSupportZoom(false);
            s.setBuiltInZoomControls(false);
            web.setVerticalScrollBarEnabled(false);
            web.setHorizontalScrollBarEnabled(false);
            web.setOverScrollMode(OVER_SCROLL_NEVER);
            web.setWebViewClient(new WebViewClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                    Uri u = req.getUrl();
                    if (u == null || !HOST.equals(u.getHost())) return null;
                    String path = u.getPath();
                    if (path == null) return null;
                    if (path.startsWith("/app/")) return serveAsset(path.substring(5));
                    if (path.startsWith("/m/")) return serveModel(path.substring(3));
                    return null;
                }

                @Override
                public void onReceivedError(WebView view, WebResourceRequest req, android.webkit.WebResourceError err) {
                    Log.w(TAG, "web error " + (err == null ? "?" : err.getDescription()));
                    if (req != null && req.isForMainFrame() && !fellBack && !modelUrl.isEmpty()) {
                        fellBack = true;
                        web.loadUrl("file:///android_asset/l2d/index.html?m=" + Uri.encode(modelUrl) + params());
                    }
                }
            });
            web.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onConsoleMessage(ConsoleMessage m) {
                    String t = m.message();
                    Log.i(TAG, "js: " + t);
                    if (t.startsWith("L2DSTAT") && listener != null) listener.onStat(t.substring(7).trim());
                    else if (t.startsWith("L2DWARN") && listener != null) listener.onWarn(t.substring(7).trim());
                    return true;
                }

                @Override
                public void onReceivedTitle(WebView view, String title) {
                    if (title != null && title.startsWith("ERR")) showError(title.substring(3).trim());
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "init failed: " + t);
        }
    }

    void load(L2dStore.Model m) {
        if (m == null) return;
        error.setVisibility(GONE);
        cache.clear();
        fellBack = false;
        final boolean inline = store.inline();
        String rel;
        try {
            rel = m.entry.getAbsolutePath().substring(m.dir.getAbsolutePath().length());
        } catch (Throwable t) {
            rel = "/" + m.entry.getName();
        }
        if (rel.startsWith("/")) rel = rel.substring(1);
        modelUrl = "http://" + HOST + "/m/" + m.id + "/" + rel;
        if (!inline) {
            openPage(modelUrl);
            return;
        }
        final L2dStore.Model model = m;
        final String direct = modelUrl;
        pageUrl = "pending";
        if (listener != null) listener.onStat("内联贴图中…");
        new Thread(() -> {
            File inlined = Inliner.get(model, store.maxTex());
            String url = inlined == null
                    ? direct
                    : "http://" + HOST + "/m/" + model.id + "/" + inlined.getName();
            post(() -> openPage(url));
        }).start();
    }

    private void openPage(String url) {
        web.loadUrl("http://" + HOST + "/app/l2d/index.html?m=" + Uri.encode(url) + params());
    }

    void reload() {
        if (pageUrl.isEmpty()) return;
        error.setVisibility(GONE);
        cache.clear();
        L2dStore.Model m = store.active();
        if (m != null) load(m);
    }

    private String params() {
        // 0 = 跟随屏幕，具体数值由网页按 devicePixelRatio 决定
        float res = Math.max(0f, store.resolution());
        String r = String.format(Locale.US, "%.2f", res);
        int cap = store.maxTex();
        return "&res=" + r + "&aa=" + (store.antialias() ? "1" : "0")
                + "&native=" + (store.nativePixels() ? "1" : "0")
                + "&cap=" + (cap <= 0 ? 0 : cap);
    }

    void resetView() {
        try {
            web.evaluateJavascript("window.pet&&window.pet.reset&&window.pet.reset()", null);
        } catch (Throwable ignored) {
        }
    }

    void release() {
        try {
            web.stopLoading();
            web.loadUrl("about:blank");
            web.destroy();
        } catch (Throwable ignored) {
        }
    }

    private void showError(String msg) {
        post(() -> {
            error.setText(msg);
            error.setVisibility(VISIBLE);
            if (listener != null) listener.onWarn(msg);
        });
    }

    /* ---------------------------------------------------------------- 资源下发 */

    private WebResourceResponse serveAsset(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        try {
            InputStream in = getContext().getAssets().open(path);
            return resp(mime(name), -1, in);
        } catch (Throwable t) {
            Log.w(TAG, "asset miss " + path);
            return null;
        }
    }

    private WebResourceResponse serveModel(String path) {
        int slash = path.indexOf('/');
        if (slash <= 0) return null;
        String id = path.substring(0, slash);
        String rel = path.substring(slash + 1);
        File f = new File(new File(new File(getContext().getFilesDir(), "l2d"), id), rel);
        if (!f.isFile()) {
            Log.w(TAG, "miss " + f.getAbsolutePath());
            return null;
        }
        String name = f.getName().toLowerCase(Locale.US);
        if (name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".webp")) {
            int cap = store.maxTex();
            if (cap > 0) {
                byte[] small = shrink(id + "/" + rel + "@" + cap, f, cap);
                if (small != null) return resp("image/png", small.length, new ByteArrayInputStream(small));
            }
        }
        try {
            return resp(mime(name), f.length(), new java.io.FileInputStream(f));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 长边超过 cap 就当场缩，结果缓存住；返回 null 表示不用缩。 */
    private byte[] shrink(String key, File f, int cap) {
        byte[] hit = cache.get(key);
        if (hit != null) return hit;
        try {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), b);
            int max = Math.max(b.outWidth, b.outHeight);
            if (max <= cap) return null;
            int sample = 1;
            while (max / sample > cap) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (bm == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, bos);
            bm.recycle();
            byte[] out = bos.toByteArray();
            cache.put(key, out);
            Log.i(TAG, "shrink " + key + " -> " + out.length / 1024 + "KB");
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "shrink failed: " + t);
            return null;
        }
    }

    private WebResourceResponse resp(String mime, long len, InputStream in) {
        if (in == null) return null;
        WebResourceResponse r = new WebResourceResponse(mime, null, in);
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        h.put("Cache-Control", "no-cache");
        if (len >= 0) h.put("Content-Length", String.valueOf(len));
        r.setResponseHeaders(h);
        return r;
    }

    private static String mime(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".html")) return "text/html";
        if (n.endsWith(".js")) return "application/javascript";
        if (n.endsWith(".css")) return "text/css";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        return "application/octet-stream";
    }
}
