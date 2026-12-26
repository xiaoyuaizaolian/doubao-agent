package com.doubao2api.agent;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** 内嵌豆包网页登录，登录后抓取 Cookie 并写入本地网关账号池。 */
public class LoginActivity extends Activity {
    private Palette P;
    private WebView webView;
    private TextView tipView;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        P = Palette.of(this);
        setupWindow();

        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(P.bg);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(12), pad, dp(10));

        TextView back = Ui.text(this, "‹ 返回", 16, P.accent, true);
        back.setPadding(dp(6), dp(8), dp(12), dp(8));
        back.setOnClickListener(v -> finish());
        bar.addView(back);

        TextView title = Ui.text(this, "登录豆包", 18, P.ink, true);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView save = Ui.button(this, "保存登录", P.accent, Color.WHITE, v -> saveLogin());
        save.setPadding(dp(14), dp(8), dp(14), dp(8));
        bar.addView(save);
        root.addView(bar);

        tipView = Ui.text(this,
                "在下面登录你的豆包账号；登录成功后点右上角「保存登录」。Cookie 只保存在本机私有目录。",
                12, P.ink2, false);
        tipView.setPadding(pad, 0, pad, dp(8));
        root.addView(tipView);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.WHITE);
        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setLoadsImagesAutomatically(true);
        ws.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36");

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (android.os.Build.VERSION.SDK_INT >= 21) cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient());
        webView.loadUrl("https://www.doubao.com/chat/");
    }

    private void setupWindow() {
        Window w = getWindow();
        w.setStatusBarColor(P.bg);
        w.setNavigationBarColor(P.surface);
        View decor = w.getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (!P.dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        decor.setSystemUiVisibility(flags);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private void saveLogin() {
        CookieManager cm = CookieManager.getInstance();
        cm.flush();
        Map<String, String> ck = new HashMap<>();
        parseCookies(cm.getCookie("https://www.doubao.com"), ck);
        parseCookies(cm.getCookie("https://doubao.com"), ck);
        parseCookies(cm.getCookie("https://www.bytedance.com"), ck);

        String sessionid = ck.containsKey("sessionid") ? ck.get("sessionid") : "";
        if (TextUtils.isEmpty(sessionid)) {
            Toast.makeText(this, "还没登录豆包：请先完成登录", Toast.LENGTH_LONG).show();
            return;
        }
        JSONObject body = new JSONObject();
        try {
            body.put("sessionid", sessionid);
            body.put("ttwid", ck.containsKey("ttwid") ? ck.get("ttwid") : "");
            String csrf = ck.get("passport_csrf_token");
            if (TextUtils.isEmpty(csrf)) {
                csrf = ck.get("passport_csrf_token_default");
            }
            body.put("passport_csrf_token", csrf == null ? "" : csrf);
            String ms = ck.get("msToken");
            if (TextUtils.isEmpty(ms)) ms = ck.get("ms_token");
            body.put("msToken", ms == null ? "" : ms);
        } catch (Exception ignored) {
        }

        tipView.setText("正在保存账号…");
        new Thread(() -> {
            try {
                if (!GatewayManager.isRunning()) {
                    GatewayManager.start(getApplicationContext());
                }
                GatewayManager.waitForHealth(15000);
                String key = GatewayManager.apiKey(getApplicationContext());
                if (key.isEmpty()) {
                    throw new IOException("网关 API Key 还没生成，请确认网关已启动");
                }
                HttpURLConnection conn = (HttpURLConnection) new URL(
                        "http://127.0.0.1:7865/__admin/accounts").openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("Authorization", "Bearer " + key);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                String resp = is == null ? "" : readStream(is);
                conn.disconnect();
                if (code == 200) {
                    main.post(() -> {
                        Toast.makeText(this, "登录已保存，可以开始对话了", Toast.LENGTH_LONG).show();
                        setResult(RESULT_OK);
                        finish();
                    });
                } else {
                    main.post(() -> {
                        tipView.setText("保存失败（HTTP " + code + "）：" + resp);
                        Toast.makeText(this, "保存失败，请重试", Toast.LENGTH_LONG).show();
                    });
                }
            } catch (Exception e) {
                main.post(() -> tipView.setText("保存失败：" + e.getMessage()));
            }
        }, "save-login").start();
    }

    private void parseCookies(String header, Map<String, String> out) {
        if (header == null) return;
        for (String part : header.split(";")) {
            int i = part.indexOf('=');
            if (i <= 0) continue;
            String k = part.substring(0, i).trim();
            String v = part.substring(i + 1).trim();
            if (!k.isEmpty() && !v.isEmpty()) out.put(k, v);
        }
    }

    private static String readStream(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toString("UTF-8");
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
