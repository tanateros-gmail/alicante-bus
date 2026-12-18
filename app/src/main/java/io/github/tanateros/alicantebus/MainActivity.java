package io.github.tanateros.alicantebus;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.GeolocationPermissions;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.json.JSONArray;
import org.json.JSONException;

/**
 * Shows the bundled page (assets/index.html) in a WebView under a fake https
 * origin, so the page gets a secure context: geolocation and IndexedDB work.
 * The timetable archives are fetched natively, which avoids browser CORS limits.
 * A stop's arrival board (qr.vectalia.es) fills in its times with its own script,
 * so it is opened in a hidden WebView, like a browser tab nobody looks at, and the
 * page gets the board's HTML once the times are on it.
 */
public class MainActivity extends Activity {
    static final String HOST = "appassets.androidplatform.net";
    static final String BOARD_HOST = "qr.vectalia.es";
    private static final String HOME = "https://" + HOST + "/index.html";
    private static final String CITY_FEED = "https://files.mobilitydatabase.org/mdb-2822/latest.zip";
    private static final String INTER_FEED = "https://files.mobilitydatabase.org/mdb-1870/latest.zip";
    private static final String BOARD = "https://" + BOARD_HOST + "/Alicante/consulta.aspx?p=";
    private static final int REQ_LOCATION = 1;

    /** Closes the topmost panel of the page; returns true if something was closed. */
    private static final String BACK_JS = "(function(){var q=function(i){return document.getElementById(i)};"
            + "var r=q('res');if(r&&!r.hidden){r.hidden=true;return true}"
            + "var u=q('setup');if(u&&!u.hidden){u.hidden=true;return true}"
            + "var s=q('sheet');if(s&&!s.hidden){q('sClose').click();return true}"
            + "return false})()";

    /** True once the board's script has put arrival times (or a "no buses" text) on the page. */
    private static final String READY_JS = "(function(){var b=document.body;if(!b)return false;"
            + "if(document.querySelector('li.acc-bus,.fila'))return true;"
            + "var t=b.innerText||b.textContent||'';"
            + "return /\\d+\\s*(min|')|en parada|llegando|inminente|no hay|sin servicio|sin datos|sin informaci/i.test(t)})()";
    /** The board's HTML as it is now, with the content of same-site frames appended. */
    private static final String GRAB_JS = "(function(){var h=document.documentElement.outerHTML;"
            + "try{var f=document.querySelectorAll('iframe');for(var i=0;i<f.length;i++){try{var d=f[i].contentDocument;"
            + "if(d&&d.body)h+='<div data-frame>'+d.body.innerHTML+'</div>'}catch(e){}}}catch(e){}return h})()";
    private static final long BOARD_WAIT_MS = 15000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView web;
    private String geoOrigin;
    private GeolocationPermissions.Callback geoCallback;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
        web.loadUrl(HOME);
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
    }

    @Override
    protected void onPause() {
        web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript(BACK_JS, handled -> {
            if (!"true".equals(handled)) finish();
        });
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != REQ_LOCATION || geoCallback == null) return;
        boolean granted = false;
        for (int r : results) if (r == PackageManager.PERMISSION_GRANTED) granted = true;
        geoCallback.invoke(geoOrigin, granted, false);
        geoCallback = null;
    }

    private boolean hasLocation() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private class Chrome extends WebChromeClient {
        @Override
        public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
            if (hasLocation()) {
                callback.invoke(origin, true, false);
                return;
            }
            geoOrigin = origin;
            geoCallback = callback;
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION);
        }
    }

    private class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri u = request.getUrl();
            if (!request.isForMainFrame() || HOST.equals(u.getHost())) return false;
            Intent open = new Intent(Intent.ACTION_VIEW, u);
            if (BOARD_HOST.equals(u.getHost())) {
                // Ask the browser to show the arrivals page as a custom tab over the app:
                // it is the real browser, and its close button returns to the map.
                Bundle tab = new Bundle();
                tab.putBinder("android.support.customtabs.extra.SESSION", null);
                open.putExtras(tab);
                open.putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", 0xFFE6261F);
            }
            try {
                startActivity(open);
            } catch (ActivityNotFoundException ignored) {
                // no app can open this link: stay on the map
            }
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri u = request.getUrl();
            if (!HOST.equals(u.getHost())) return null;
            String path = u.getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) path = "/index.html";
            try {
                if ("/gtfs.zip".equals(path)) return remote(CITY_FEED);
                if ("/gtfs-inter.zip".equals(path)) return remote(INTER_FEED);
                if ("/live".equals(path)) return board(u.getQueryParameter("p"));
                boolean text = path.endsWith(".html") || path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".json");
                return new WebResourceResponse(mime(path), text ? "utf-8" : null, getAssets().open(path.substring(1)));
            } catch (IOException e) {
                return fail(404, "Not Found");
            }
        }
    }

    private static String mime(String path) {
        if (path.endsWith(".html")) return "text/html";
        if (path.endsWith(".js")) return "text/javascript";
        if (path.endsWith(".css")) return "text/css";
        if (path.endsWith(".json")) return "application/json";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".webp")) return "image/webp";
        if (path.endsWith(".svg")) return "image/svg+xml";
        return "application/octet-stream";
    }

    private static WebResourceResponse remote(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "alicante-bus-android");
        if (c.getResponseCode() != 200) {
            c.disconnect();
            return fail(502, "Bad Gateway");
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        return new WebResourceResponse("application/zip", null, 200, "OK", headers, c.getInputStream());
    }

    /** One board request: a hidden WebView and the result it hands back to the waiting thread. */
    private static final class BoardJob {
        final CountDownLatch done = new CountDownLatch(1);
        volatile String html;
        volatile int status = 200;
        WebView view;          // touched on the UI thread only
        boolean closed;        // UI thread only
        boolean finished;      // UI thread only
        long deadline;
    }

    /**
     * Called on a WebView network thread: opens the board in a hidden WebView on the
     * UI thread and waits for its HTML. Network errors come back as 504.
     */
    private WebResourceResponse board(String stop) {
        if (stop == null || !stop.matches("\\d{1,6}")) return fail(400, "Bad Request");
        final BoardJob job = new BoardJob();
        ui.post(() -> openBoard(job, BOARD + stop));
        boolean ok;
        try {
            ok = job.done.await(BOARD_WAIT_MS + 7000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            ok = false;
        }
        ui.post(() -> closeBoard(job));
        String html = job.html;
        if (!ok || html == null) return fail(504, "Gateway Timeout");
        int code = job.status;
        if (code < 200 || (code >= 300 && code < 400) || code > 599) code = 502;
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        return new WebResourceResponse("text/html", "utf-8", code, code == 200 ? "OK" : "Upstream " + code,
                headers, new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
    }

    private void openBoard(final BoardJob job, String url) {
        if (job.closed) return;
        WebView w = new WebView(this);
        job.view = w;
        job.deadline = SystemClock.uptimeMillis() + BOARD_WAIT_MS;
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setBlockNetworkImage(true);
        w.layout(0, 0, 1080, 1920);
        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !BOARD_HOST.equals(r.getUrl().getHost()); // stay on the board site
            }

            @Override
            public void onReceivedHttpError(WebView v, WebResourceRequest r, WebResourceResponse e) {
                if (r.isForMainFrame()) job.status = e.getStatusCode();
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (!r.isForMainFrame() || job.finished) return;
                job.finished = true;
                job.status = 504;
                job.html = "";
                job.done.countDown();
            }

            @Override
            public void onPageFinished(WebView v, String u) {
                if (job.status >= 400) grab(job);
                else poll(job);
            }
        });
        w.loadUrl(url);
        ui.postDelayed(() -> grab(job), BOARD_WAIT_MS + 1000); // if the page never finishes loading
    }

    private void poll(final BoardJob job) {
        if (job.closed || job.finished) return;
        job.view.evaluateJavascript(READY_JS, ready -> {
            if (job.closed || job.finished) return;
            if ("true".equals(ready) || SystemClock.uptimeMillis() > job.deadline) grab(job);
            else ui.postDelayed(() -> poll(job), 500);
        });
    }

    private void grab(final BoardJob job) {
        if (job.closed || job.finished) return;
        job.view.evaluateJavascript(GRAB_JS, value -> {
            if (job.closed || job.finished) return;
            job.finished = true;
            job.html = decode(value);
            job.done.countDown();
        });
    }

    private void closeBoard(BoardJob job) {
        job.closed = true;
        if (job.view == null) return;
        job.view.stopLoading();
        job.view.destroy();
        job.view = null;
    }

    /** evaluateJavascript hands back a JSON value; the board HTML is a JSON string. */
    private static String decode(String json) {
        if (json == null || "null".equals(json)) return "";
        try {
            Object v = new JSONArray("[" + json + "]").get(0);
            return v instanceof String ? (String) v : "";
        } catch (JSONException e) {
            return "";
        }
    }

    private static WebResourceResponse fail(int code, String reason) {
        return new WebResourceResponse("text/plain", "utf-8", code, reason,
                new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }
}
