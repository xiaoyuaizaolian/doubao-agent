package com.doubao2api.agent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/** 前台服务：保持网关进程存活，30 秒看门狗兜底重启。 */
public class GatewayService extends Service {
    private static final String CHANNEL = "doubao_gateway";
    private static final int NOTIF_ID = 7865;

    private PowerManager.WakeLock wakeLock;
    private Handler handler;

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!GatewayManager.isRunning()) {
                new Thread(() -> GatewayManager.start(getApplicationContext()), "gw-watchdog").start();
            }
            handler.postDelayed(this, 30000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        createChannel();
        startForeground(NOTIF_ID, buildNotification());

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "doubao:gateway");
            wakeLock.acquire();
        }
        new Thread(() -> GatewayManager.start(getApplicationContext()), "gw-svc-start").start();
        handler.postDelayed(watchdog, 30000);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        new Thread(() -> GatewayManager.start(getApplicationContext()), "gw-start").start();
        return START_STICKY;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "豆包 Agent 网关", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("本地 OpenAI 兼容网关运行状态");
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle("豆包 Agent 网关运行中")
                .setContentText("OpenAI 接口：http://127.0.0.1:7865/v1")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentIntent(pi)
                .setOngoing(true);
        try {
            Intent newChat = new Intent(this, MainActivity.class);
            newChat.setAction("com.doubao2api.agent.ACTION_NEW_CHAT");
            newChat.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent piNew = PendingIntent.getActivity(this, 1, newChat, flags);
            b.addAction(0, "新会话", piNew);
        } catch (Exception ignored) {
        }
        return b.build();
    }

    @Override
    public void onDestroy() {
        if (handler != null) handler.removeCallbacks(watchdog);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
