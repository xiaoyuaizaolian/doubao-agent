package com.doubao2api.agent;

import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** 快捷设置磁贴：一键开关网关服务。 */
public class GatewayTileService extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    private void updateTile() {
        Tile t = getQsTile();
        if (t == null) return;
        boolean run = GatewayManager.isRunning();
        t.setState(run ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel(run ? "豆包网关 运行中" : "豆包网关 已停止");
        t.updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        try {
            boolean run = GatewayManager.isRunning();
            Intent svc = new Intent(this, GatewayService.class);
            if (run) {
                GatewayManager.stop();
                stopService(svc);
            } else {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
                else startService(svc);
            }
            updateTile();
        } catch (Exception e) {
            try {
                Intent open = new Intent(this, MainActivity.class);
                open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivityAndCollapse(open);
            } catch (Exception ignored) {
            }
        }
    }
}
