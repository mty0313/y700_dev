package com.y700.scc;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/**
 * 控制中心磁贴：开关监控浮窗。
 *
 * 跟 rr_tile 里那些「按一下执行一次」的磁贴不同，这一个是真的开关，
 * 所以老老实实表达状态（ACTIVE = 浮窗在跑）。状态来源是本进程的静态标记，
 * 准确度等于「窗口是否真的被加上了」，不会出现显示开着其实没开的情况。
 */
public class MonitorTile extends TileService {

    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        update();
    }

    @Override
    public void onClick() {
        super.onClick();

        Context ctx = getApplicationContext();

        if (FloatService.isRunning()) {
            ctx.stopService(new Intent(ctx, FloatService.class));
            main.postDelayed(this::update, 200);
            return;
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.ui_perm_need, Toast.LENGTH_LONG).show();
            openApp();
            return;
        }

        ctx.startForegroundService(new Intent(ctx, FloatService.class));
        // 服务起来到窗口挂上有一小段，等一拍再读状态
        main.postDelayed(this::update, 400);
    }

    /** 面板收起的同时把界面带出来，用户才知道下一步该授权 */
    private void openApp() {
        Intent intent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE));
        } else {
            startActivityAndCollapse(intent);
        }
    }

    private void update() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(FloatService.isRunning() ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.updateTile();
    }
}
