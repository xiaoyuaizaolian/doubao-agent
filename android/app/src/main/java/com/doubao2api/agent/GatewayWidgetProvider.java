package com.doubao2api.agent;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** 桌面小组件：显示网关状态，点击打开 App。 */
public class GatewayWidgetProvider extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        super.onUpdate(context, mgr, ids);
        updateAll(context, mgr, ids);
    }

    public static void refresh(Context context) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(context, GatewayWidgetProvider.class));
            if (ids != null && ids.length > 0) {
                updateAll(context, mgr, ids);
            }
        } catch (Exception ignored) {
        }
    }

    private static void updateAll(Context context, AppWidgetManager mgr, int[] ids) {
        boolean run = GatewayManager.isRunning();
        RemoteViews rv = new RemoteViews(context.getPackageName(), R.layout.widget_gateway);
        rv.setTextViewText(R.id.widget_title, "豆包 Agent");
        rv.setTextViewText(R.id.widget_status, run ? "网关运行中 · 点击打开" : "网关未启动 · 点击打开");
        Intent open = new Intent(context, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(context, 0, open, flags);
        rv.setOnClickPendingIntent(R.id.widget_root, pi);
        for (int id : ids) {
            mgr.updateAppWidget(id, rv);
        }
    }
}
