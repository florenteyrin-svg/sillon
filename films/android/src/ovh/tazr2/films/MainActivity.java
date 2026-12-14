package ovh.tazr2.films;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public class MainActivity extends Activity {
    // Adresse publique (marche partout) puis adresse locale (secours a la maison)
    static final String PUBLIC_URL = "https://films.tazr2.ovh";
    static final String LOCAL_URL = "http://10.0.0.2:5056";

    WebView web;
    boolean triedLocal = false;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.setBackgroundColor(0xFF111827);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString() + " FilmsApp/1.0");

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                String h = u.getHost();
                if (h != null && (h.equals("films.tazr2.ovh") || h.equals("10.0.0.2"))) return false;
                // Liens externes (Jellyfin, bandes-annonces, IMDb...) -> appli ou navigateur
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {}
                return true;
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (!req.isForMainFrame()) return;
                if (!triedLocal) {
                    triedLocal = true;
                    v.loadUrl(LOCAL_URL);
                } else {
                    showError(v);
                }
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                CookieManager.getInstance().flush();
            }
        });

        if (state != null) web.restoreState(state);
        else web.loadUrl(PUBLIC_URL);
    }

    void showError(WebView v) {
        String html = "<html><body style='background:#111827;color:#e5e7eb;font-family:sans-serif;"
            + "display:flex;flex-direction:column;align-items:center;justify-content:center;height:90vh;text-align:center'>"
            + "<h2>Serveur injoignable</h2><p>Verifie ta connexion internet.</p>"
            + "<button onclick=\"location.href='" + PUBLIC_URL + "'\" style='background:#4f46e5;color:#fff;border:0;"
            + "padding:14px 28px;border-radius:10px;font-size:17px'>Reessayer</button></body></html>";
        triedLocal = false;
        v.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }
}
