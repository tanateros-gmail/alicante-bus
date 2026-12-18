package io.github.tanateros.alicantebus;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** The live arrivals page of one stop (the page behind the QR code), opened full screen. */
public class BoardActivity extends Activity {
    private static final int MENU_RELOAD = 1;
    private WebView web;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri u = getIntent().getData();
        if (u == null || !"https".equals(u.getScheme()) || !MainActivity.BOARD_HOST.equals(u.getHost())) {
            finish();
            return;
        }
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient());
        String stop = u.getQueryParameter("p");
        setTitle(stop == null ? getString(R.string.board) : getString(R.string.board_title, stop));
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        web.loadUrl(u.toString());
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, MENU_RELOAD, 0, R.string.reload).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        if (item.getItemId() == MENU_RELOAD && web != null) {
            web.reload();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else finish();
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
