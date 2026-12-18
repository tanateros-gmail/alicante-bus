package io.github.tanateros.alicantebus;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.GeolocationPermissions;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/**
 * Shows the bundled page (assets/index.html) in a WebView under a fake https
 * origin, so the page gets a secure context: geolocation and IndexedDB work.
 * The timetable archives are fetched natively, which avoids browser CORS limits.
 */
public class MainActivity extends Activity {
    static final String HOST = "appassets.androidplatform.net";
    static final String BOARD_HOST = "qr.vectalia.es";
    private static final String HOME = "https://" + HOST + "/index.html";
    private static final String CITY_FEED = "https://files.mobilitydatabase.org/mdb-2822/latest.zip";
    private static final String INTER_FEED = "https://files.mobilitydatabase.org/mdb-1870/latest.zip";
    private static final int REQ_LOCATION = 1;

    /** Closes the topmost panel of the page; returns true if something was closed. */
    private static final String BACK_JS = "(function(){var q=function(i){return document.getElementById(i)};"
            + "var r=q('res');if(r&&!r.hidden){r.hidden=true;return true}"
            + "var u=q('setup');if(u&&!u.hidden){u.hidden=true;return true}"
            + "var s=q('sheet');if(s&&!s.hidden){q('sClose').click();return true}"
            + "return false})()";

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

    private static WebResourceResponse fail(int code, String reason) {
        return new WebResourceResponse("text/plain", "utf-8", code, reason,
                new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }
}
