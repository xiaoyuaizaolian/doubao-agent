package com.doubao2api.signer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;

import javax.security.auth.x500.X500Principal;

/**
 * Hardware-backed APK signer. The RSA private key is generated inside the device's
 * TEE (or StrongBox when available) via AndroidKeyStore and can never be exported.
 * It signs /sdcard/Download/DSH-Go/unsigned.apk -> signed.apk with apksig v1/v2/v3.
 */
public class SignerActivity extends Activity {
    private static final String TAG = "DoubaoSigner";
    private static final String KS = "AndroidKeyStore";
    private static final String ALIAS = "doubao_release_hw_signing";
    private static final String WORK_DIR = "/sdcard/Download/DSH-Go";
    private static final String IN_NAME = "unsigned.apk";
    private static final String OUT_NAME = "signed.apk";
    private static final String CERT_PEM = "hardware-signing-cert.pem";
    private static final String LOG_FILE = "signer.log";
    private static final String PREFS = "signer_prefs";
    private static final String KEY_BACKEND = "backend";

    private TextView statusView;
    private TextView logView;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean busy = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("豆包硬件签名器");
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("私钥保存在本机 TEE / StrongBox 硬件中，无法导出。\n签名：/sdcard/Download/DSH-Go/unsigned.apk → signed.apk");
        sub.setTextSize(12);
        sub.setPadding(0, dp(6), 0, dp(10));
        root.addView(sub);

        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setPadding(0, 0, 0, dp(8));
        root.addView(statusView);

        root.addView(button("① 授予文件访问权限", v -> requestStorage()));
        root.addView(button("② 生成 / 查看硬件密钥", v -> doKey()));
        root.addView(button("③ 签名 unsigned.apk", v -> startSign()));

        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setPadding(0, dp(12), 0, 0);
        root.addView(logView);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
        refreshStatus();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private Button button(String label, View.OnClickListener l) {
        Button bt = new Button(this);
        bt.setText(label);
        bt.setAllCaps(false);
        bt.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        bt.setLayoutParams(lp);
        return bt;
    }

    private void handleIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri u = intent.getData();
        if ("doubaosigner".equals(u.getScheme())) {
            ui.postDelayed(this::startSign, 400);
        }
    }

    // ------------------------------------------------------------------ storage

    private boolean hasStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager()) {
                toast("文件访问权限已授予");
                return;
            }
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception e2) {
                    toast("无法打开权限设置：" + e2);
                }
            }
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(code, perms, grants);
        refreshStatus();
    }

    // ------------------------------------------------------------------ key

    private KeyStore openKeyStore() throws Exception {
        KeyStore ks = KeyStore.getInstance(KS);
        ks.load(null);
        return ks;
    }

    private boolean hasKey() {
        try {
            KeyStore ks = openKeyStore();
            return ks.containsAlias(ALIAS);
        } catch (Exception e) {
            return false;
        }
    }

    private void refreshStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append("文件权限：").append(hasStorage() ? "已授予" : "未授予").append("\n");
        sb.append("硬件密钥：").append(hasKey() ? "已生成" : "未生成").append("\n");
        if (hasKey()) {
            try {
                KeyStore ks = openKeyStore();
                X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
                PrivateKey pk = (PrivateKey) ks.getKey(ALIAS, null);
                sb.append("证书指纹：\n").append(formatHex(sha256(cert.getEncoded()))).append("\n");
                sb.append("硬件后端：").append(backendLabel(pk)).append("\n");
            } catch (Exception e) {
                sb.append("读取密钥失败：").append(e).append("\n");
            }
        }
        statusView.setText(sb.toString());
    }

    private String backendLabel(PrivateKey pk) {
        try {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            String b = sp.getString(KEY_BACKEND, "");
            if ("strongbox".equals(b)) return "StrongBox";
            if ("tee".equals(b)) return "TEE";
            KeyFactory kf = KeyFactory.getInstance(pk.getAlgorithm(), KS);
            KeyInfo ki = kf.getKeySpec(pk, KeyInfo.class);
            return ki.isInsideSecureHardware() ? "TEE/硬件隔离" : "软件模拟";
        } catch (Exception e) {
            return "未知";
        }
    }

    private void doKey() {
        if (busy) return;
        busy = true;
        appendLog("生成/读取硬件密钥…");
        new Thread(() -> {
            final StringBuilder sb = new StringBuilder();
            try {
                boolean sbBox = false;
                boolean strong = getPackageManager().hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE);
                if (!hasKey()) {
                    if (strong) {
                        try {
                            generateKey(true);
                            sbBox = true;
                        } catch (Throwable t) {
                            sb.append("StrongBox 不可用，改用 TEE：").append(t).append("\n");
                        }
                    }
                    if (!hasKey()) {
                        generateKey(false);
                    }
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(KEY_BACKEND, sbBox ? "strongbox" : "tee").apply();
                }
                KeyStore ks = openKeyStore();
                X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
                PrivateKey pk = (PrivateKey) ks.getKey(ALIAS, null);
                sb.append("密钥别名：").append(ALIAS).append("\n");
                sb.append("证书主题：").append(cert.getSubjectDN()).append("\n");
                sb.append("证书序列号：").append(cert.getSerialNumber().toString(16)).append("\n");
                sb.append("有效期：").append(cert.getNotBefore()).append(" ~ ").append(cert.getNotAfter()).append("\n");
                sb.append("SHA-256：\n").append(formatHex(sha256(cert.getEncoded()))).append("\n");
                sb.append("SHA-1：").append(formatHex(sha1(cert.getEncoded()))).append("\n");
                sb.append("MD5：").append(formatHex(md5(cert.getEncoded()))).append("\n");
                sb.append("后端：").append(backendLabel(pk)).append("\n");
                if (hasStorage()) {
                    writeCertPem(cert);
                    sb.append("已导出证书：").append(WORK_DIR).append("/").append(CERT_PEM).append("\n");
                } else {
                    sb.append("证书未导出：尚无文件权限\n");
                }
                appendLog(sb.toString());
                ui.post(() -> statusView.setText(sb.toString()));
            } catch (Throwable t) {
                final String err = "生成密钥失败：\n" + Log.getStackTraceString(t);
                appendLog(err);
                ui.post(() -> statusView.setText(err));
            } finally {
                busy = false;
            }
        }, "keygen").start();
    }

    private void generateKey(boolean strongbox) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA", KS);
        Date now = new Date();
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setUserAuthenticationRequired(false)
                .setCertificateSubject(new X500Principal("CN=DoubaoAgent Hardware Signing, OU=Android, O=DoubaoAgent, C=CN"))
                .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis() & 0x7fffffffffffffffL))
                .setCertificateNotBefore(new Date(now.getTime() - 24L * 3600 * 1000))
                .setCertificateNotAfter(new Date(now.getTime() + 100L * 365 * 24 * 3600 * 1000));
        if (strongbox) b.setIsStrongBoxBacked(true);
        kpg.initialize(b.build());
        kpg.generateKeyPair();
    }

    private void writeCertPem(X509Certificate cert) throws Exception {
        File dir = new File(WORK_DIR);
        if (!dir.isDirectory()) dir.mkdirs();
        String b64 = Base64.encodeToString(cert.getEncoded(), Base64.NO_WRAP);
        StringBuilder pem = new StringBuilder();
        pem.append("-----BEGIN CERTIFICATE-----\n");
        for (int i = 0; i < b64.length(); i += 64) {
            pem.append(b64, i, Math.min(b64.length(), i + 64)).append('\n');
        }
        pem.append("-----END CERTIFICATE-----\n");
        FileOutputStream fo = new FileOutputStream(new File(dir, CERT_PEM));
        try {
            fo.write(pem.toString().getBytes(StandardCharsets.US_ASCII));
        } finally {
            fo.close();
        }
    }

    // ------------------------------------------------------------------ sign

    private void startSign() {
        if (busy) return;
        if (!hasStorage()) {
            final String m = "还没有文件访问权限：请先点①授予。";
            logView.setText(m);
            toast(m);
            return;
        }
        if (!hasKey()) {
            final String m = "还没有硬件密钥：请先点②生成。";
            logView.setText(m);
            toast(m);
            return;
        }
        busy = true;
        appendLog("开始签名…");
        new Thread(() -> {
            final StringBuilder sb = new StringBuilder();
            try {
                signNow(sb);
                sb.append("\nDONE\n");
                appendLog(sb.toString());
                ui.post(() -> {
                    logView.setText(sb.toString());
                    toast("签名完成");
                });
            } catch (Throwable t) {
                sb.append("\nSIGN FAILED\n").append(Log.getStackTraceString(t)).append("\n");
                appendLog(sb.toString());
                ui.post(() -> logView.setText(sb.toString()));
            } finally {
                busy = false;
            }
        }, "sign-apk").start();
    }

    private void signNow(StringBuilder sb) throws Exception {
        File dir = new File(WORK_DIR);
        File in = new File(dir, IN_NAME);
        File out = new File(dir, OUT_NAME);
        if (!in.isFile()) throw new IOException("找不到输入文件: " + in);
        if (in.length() < 2048) throw new IOException("输入文件太小: " + in.length());
        sb.append("输入: ").append(in).append(" (").append(in.length()).append(" 字节)\n");
        if (out.exists()) {
            if (!out.delete()) throw new IOException("无法删除旧输出: " + out);
        }
        KeyStore ks = openKeyStore();
        PrivateKey pk = (PrivateKey) ks.getKey(ALIAS, null);
        if (pk == null) throw new IllegalStateException("硬件密钥不存在");
        X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);

        ApkSigner.SignerConfig sc = new ApkSigner.SignerConfig.Builder(
                "doubao-hardware", pk, Collections.singletonList(cert)).build();
        ApkSigner signer = new ApkSigner.Builder(Collections.singletonList(sc))
                .setInputApk(in)
                .setOutputApk(out)
                .setMinSdkVersion(26)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .setV4SigningEnabled(false)
                .build();
        signer.sign();
        sb.append("输出: ").append(out).append(" (").append(out.length()).append(" 字节)\n");
        sb.append("证书 SHA-256: ").append(formatHex(sha256(cert.getEncoded()))).append("\n");

        ApkVerifier.Result vr = new ApkVerifier.Builder(out)
                .setMinCheckedPlatformVersion(26)
                .build()
                .verify();
        sb.append("verify = ").append(vr.isVerified()).append("\n");
        for (ApkVerifier.IssueWithParams issue : vr.getAllErrors()) {
            sb.append("ERR: ").append(issue).append("\n");
        }
        sb.append("out sha256 = ").append(formatHex(sha256(new FileInputStream(out)))).append("\n");
        if (!vr.isVerified()) {
            throw new IOException("签名校验未通过");
        }
    }

    // ------------------------------------------------------------------ utils

    private void appendLog(String msg) {
        Log.i(TAG, msg);
        ui.post(() -> logView.setText(logView.getText() + "\n" + msg));
        if (!hasStorage()) return;
        try {
            File f = new File(WORK_DIR, LOG_FILE);
            FileOutputStream fo = new FileOutputStream(f, true);
            try {
                fo.write(("[" + new Date() + "] " + msg + "\n").getBytes(StandardCharsets.UTF_8));
            } finally {
                fo.close();
            }
        } catch (Exception ignored) {
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private static byte[] sha256(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(data);
    }

    private static byte[] sha1(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-1").digest(data);
    }

    private static byte[] md5(byte[] data) throws Exception {
        return MessageDigest.getInstance("MD5").digest(data);
    }

    private static byte[] sha256(InputStream is) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[8192];
        int n;
        try {
            while ((n = is.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            is.close();
        }
        return md.digest();
    }

    private static String formatHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) sb.append(':');
            sb.append(String.format(Locale.US, "%02X", bytes[i] & 0xff));
        }
        return sb.toString();
    }
}
