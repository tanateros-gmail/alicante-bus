package io.github.tanateros.alicantebus;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shows the bundled page (assets/index.html) in a WebView under a fake https
 * origin, so the page gets a secure context: geolocation and IndexedDB work.
 * The timetable archives and the stop arrival boards (qr.vectalia.es) are fetched
 * natively, from the phone itself, which avoids browser CORS limits.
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

    private WebView web;
    private String userAgent;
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
        userAgent = s.getUserAgentString();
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

    /**
     * Reads the arrivals page of one stop, the same page its QR code opens, as the
     * phone's own browser would: same user agent, same cookies. The page script
     * parses it. Network errors come back as 504, so the page can tell them apart.
     */
    private WebResourceResponse board(String stop) {
        if (stop == null || !stop.matches("\\d{1,6}")) return fail(400, "Bad Request");
        String url = BOARD + stop;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(true);
            c.setUseCaches(false);
            if (userAgent != null) c.setRequestProperty("User-Agent", userAgent);
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            c.setRequestProperty("Accept-Language", "es-ES,es;q=0.9,en;q=0.6");
            CookieManager jar = CookieManager.getInstance();
            String cookies = jar.getCookie(url);
            if (cookies != null && !cookies.isEmpty()) c.setRequestProperty("Cookie", cookies);
            int code = c.getResponseCode();
            for (Map.Entry<String, List<String>> h : c.getHeaderFields().entrySet()) {
                if (h.getKey() == null || !"set-cookie".equalsIgnoreCase(h.getKey())) continue;
                for (String v : h.getValue()) jar.setCookie(url, v);
            }
            jar.flush();
            if (code < 200 || (code >= 300 && code < 400) || code > 599) code = 502;
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] body = in == null ? new byte[0] : readAll(in, 3_000_000);
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-store");
            return new WebResourceResponse("text/html", charset(c.getContentType()), code,
                    code == 200 ? "OK" : "Upstream " + code, headers, new ByteArrayInputStream(body));
        } catch (IOException e) {
            return fail(504, "Gateway Timeout");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String charset(String contentType) {
        if (contentType != null) {
            for (String part : contentType.split(";")) {
                String t = part.trim();
                if (t.toLowerCase(Locale.ROOT).startsWith("charset=")) return t.substring(8).replace("\"", "").trim();
            }
        }
        return "utf-8";
    }

    private static byte[] readAll(InputStream in, int limit) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = s.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > limit) break;
            }
            return out.toByteArray();
        }
    }

    private static WebResourceResponse fail(int code, String reason) {
        return new WebResourceResponse("text/plain", "utf-8", code, reason,
                new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }
}
