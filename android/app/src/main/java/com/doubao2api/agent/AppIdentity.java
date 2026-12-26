package com.doubao2api.agent;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;

import java.security.MessageDigest;

/** 应用身份：内置签名证书指纹，安装包被二次打包时能检测出来。 */
public final class AppIdentity {
    private AppIdentity() {}

    /**
     * 已知官方签名证书指纹（SHA-256，小写十六进制）。
     * 包含软件签名与硬件签名的历史证书；换签名时把新指纹加进来即可，
     * 保证老版本与新版都不会误报。
     */
    public static final String[] KNOWN_SHA256 = new String[]{
            "a10ca3af856ea7af8396db242f7fdeb99312f000e66fdf44bd87b563fde68c5d", // 当前正式：软件签名保险库（稳定，可持续升级）
            "ca0dbcaa921cbb2c9a4fed2d1581b0cdf6e5a4d3cc158253c9afc7351a79ea61", // 历史：TEE 硬件签名（第一次）
            "940edaeae1ea0d2a82295f500d1100714c197e313bb782898c82d2ad300864"    // 历史：TEE 硬件签名（重装后）
    };

    /** 兼容旧代码引用：返回当前（首个）官方指纹。 */
    public static final String EXPECTED_SHA256 = KNOWN_SHA256[0];

    public static String certSha256(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            byte[] cert = null;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                SigningInfo si = pi.signingInfo;
                if (si != null) {
                    Signature[] sigs = si.hasMultipleSigners()
                            ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
                    if (sigs != null && sigs.length > 0) cert = sigs[0].toByteArray();
                }
            } else {
                PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
                if (pi.signatures != null && pi.signatures.length > 0) {
                    cert = pi.signatures[0].toByteArray();
                }
            }
            if (cert == null) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(cert);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean verify(Context c) {
        String got = certSha256(c);
        if (got.isEmpty()) return false;
        for (String known : KNOWN_SHA256) {
            if (known.equalsIgnoreCase(got)) return true;
        }
        return false;
    }

    public static String grouped(String hex) {
        if (hex == null) return "";
        if (hex.length() != 64) return hex;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hex.length(); i += 2) {
            if (sb.length() > 0) sb.append(':');
            sb.append(hex.substring(i, i + 2).toUpperCase());
        }
        return sb.toString();
    }
}
