package com.doubao2api.agent;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.InetAddress;
import java.util.Map;

/** 管理 Go 网关子进程（libdoubao2api.so）的启动、停止与健康检查。 */
public final class GatewayManager {
    public static final int PORT = 7865;
    public static final String BASE_URL = "http://127.0.0.1:7865/v1";
    private static final String TAG = "DoubaoGateway";

    private static Process proc;

    private GatewayManager() {}

    public static File workDir(Context c) {
        File d = new File(c.getFilesDir(), "gateway");
        if (!d.exists()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return d;
    }

    public static File configFile(Context c) {
        return new File(workDir(c), "config.json");
    }

    public static File logFile(Context c) {
        return new File(workDir(c), "gateway.log");
    }

    public static synchronized boolean isRunning() {
        if (proc == null) return false;
        try {
            proc.exitValue();
            proc = null;
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    public static String readAll(File f) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return bos.toString("UTF-8");
    }

    /** 读取网关生成的 sk- API Key；不存在时返回空字符串。 */
    public static String apiKey(Context c) {
        File f = configFile(c);
        if (!f.exists()) return "";
        try {
            return new JSONObject(readAll(f)).optString("api_key", "");
        } catch (Exception e) {
            return "";
        }
    }

    public static synchronized void start(Context context) {
        if (isRunning()) return;
        final Context app = context.getApplicationContext();
        File bin = new File(app.getApplicationInfo().nativeLibraryDir, "libdoubao2api.so");
        if (!bin.exists()) {
            Log.e(TAG, "网关二进制不存在: " + bin.getAbsolutePath());
            return;
        }
        File wd = workDir(app);
        File cfg = configFile(app);
        try {
            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(), "-config", cfg.getAbsolutePath());
            pb.directory(wd);
            pb.redirectErrorStream(true);
            Map<String, String> env = pb.environment();
            env.put("HOME", app.getFilesDir().getAbsolutePath());
            env.put("TMPDIR", app.getCacheDir().getAbsolutePath());
            env.put("LANG", "zh_CN.UTF-8");
            // Android 的 Go 纯解析器读不到系统 DNS（::1:53），先用系统解析器拿到 IP 传给网关
            try {
                InetAddress[] resolved = InetAddress.getAllByName("www.doubao.com");
                StringBuilder sb = new StringBuilder("www.doubao.com=");
                int n = 0;
                for (InetAddress a : resolved) {
                    if (a == null) continue;
                    String ip = a.getHostAddress();
                    if (ip == null || ip.isEmpty()) continue;
                    if (n > 0) sb.append(',');
                    sb.append(ip);
                    n++;
                }
                if (n > 0) env.put("DOUBAO_HOSTS", sb.toString());
            } catch (Exception ignored) {
            }
            final Process p = pb.start();
            proc = p;
            final File log = logFile(app);

            Thread out = new Thread(() -> {
                try (InputStream in = p.getInputStream(); FileOutputStream fo = new FileOutputStream(log, true)) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        fo.write(buf, 0, n);
                        fo.flush();
                    }
                } catch (IOException ignored) {
                }
            }, "gw-log");
            out.setDaemon(true);
            out.start();

            Thread wait = new Thread(() -> {
                try {
                    p.waitFor();
                } catch (InterruptedException ignored) {
                }
                synchronized (GatewayManager.class) {
                    if (proc == p) proc = null;
                }
            }, "gw-wait");
            wait.setDaemon(true);
            wait.start();
            Log.i(TAG, "网关已启动");
        } catch (Exception e) {
            Log.e(TAG, "启动网关失败: " + e, e);
        }
    }

    public static synchronized void stop() {
        if (proc != null) {
            try {
                proc.destroy();
            } catch (Exception ignored) {
            }
            proc = null;
        }
    }

    public static boolean waitForHealth(int timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL("http://127.0.0.1:" + PORT + "/healthz").openConnection();
                conn.setConnectTimeout(1000);
                conn.setReadTimeout(1000);
                conn.setRequestMethod("GET");
                if (conn.getResponseCode() == 200) return true;
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return false;
    }
}
