package com.y700.scc;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.service.quicksettings.TileService;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.LayoutInflater;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 只做三件事：显示状态、勾选显示项目、开关浮窗（外加把磁贴塞进控制中心）。
 * 日常入口是控制中心那个磁贴，这里更多是「第一次用」和「出问题时」的落脚点。
 */
public class MainActivity extends Activity {

    private static final int REQ_NOTIF = 1;

    private TextView tvStatus;
    private TextView btnToggle;
    private TextView btnPerm;

    private SharedPreferences prefs;

    /** null = 还没探测过 */
    private Boolean rootOk;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = Items.prefs(this);

        tvStatus = findViewById(R.id.tvStatus);
        btnToggle = findViewById(R.id.btnToggle);
        btnPerm = findViewById(R.id.btnPerm);

        bindItems();

        btnToggle.setOnClickListener(v -> onToggle());
        btnPerm.setOnClickListener(v -> requestOverlayPermission());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> {
            Shell.invalidate();
            rootOk = null;
            refresh();
        });
        // 长按「刷新」= 诊断：把 root 侧原始读数原样吐出来，FPS 读不到时用它定位
        findViewById(R.id.btnRefresh).setOnLongClickListener(v -> {
            showDiag();
            return true;
        });
        findViewById(R.id.btnTile).setOnClickListener(v -> addTile());

        askNotificationPermission();

        applyWindowInsets();
        applyBarIcons();
        clampContentWidth();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    /** 从系统设置页授完权回来时也走一遍，保证状态是新的 */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) refresh();
    }

    // ---------------------------------------------------------------- 项目

    private void bindItems() {
        LinearLayout box = findViewById(R.id.itemsBox);
        LayoutInflater inf = LayoutInflater.from(this);

        // 行按 Items 表生成，加减项目只改 Items，不用动布局。
        // 两列排：卡片有 680dp 宽，一行一个太浪费，九个项目一列会顶出屏幕要滚动。
        final int cols = 2;
        LinearLayout line = null;

        for (int i = 0; i < Items.KEYS.length; i++) {
            if (i % cols == 0) {
                line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                box.addView(line, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
            }

            View row = inf.inflate(R.layout.row_item, line, false);
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) row.getLayoutParams();
            p.width = 0;
            p.weight = 1f;
            row.setLayoutParams(p);

            ((TextView) row.findViewById(R.id.tvItemLabel)).setText(Items.TITLES[i]);

            final int idx = i;
            Switch sw = row.findViewById(R.id.swItem);
            sw.setChecked(Items.enabled(prefs, idx));
            sw.setOnCheckedChangeListener((b, checked) -> Items.setEnabled(prefs, idx, checked));
            line.addView(row);
        }

        // 项目数是奇数时，最后一行只剩一项。这里**不**补透明占位：让它横跨整条，
        // 开关会正好落在右列开关的正下方（两列都是右对齐到卡片边缘），看起来就是
        // 「这一项占满一行」，而不是「右边空了一格」。
        // 反过来说，补一个占位会让这一项只占半行、右边留一大块空白，那才是真的缺角。
    }

    // ---------------------------------------------------------------- 状态

    private void refresh() {
        boolean canDraw = Settings.canDrawOverlays(this);
        boolean running = FloatService.isRunning();

        StringBuilder sb = new StringBuilder();
        sb.append(getString(canDraw ? R.string.ui_perm_ok : R.string.ui_perm_need));
        sb.append('\n').append(getString(running ? R.string.ui_running_yes : R.string.ui_running_no));
        sb.append('\n').append(getString(rootOk == null ? R.string.ui_root_checking
                : (rootOk ? R.string.ui_root_ok : R.string.ui_root_fail)));
        tvStatus.setText(sb);

        btnToggle.setText(running ? R.string.ui_btn_stop : R.string.ui_btn_start);
        btnPerm.setVisibility(canDraw ? View.GONE : View.VISIBLE);

        if (rootOk == null) probeRoot();
    }

    /** su 探测要 fork 好几个进程，放后台线程 */
    private void probeRoot() {
        rootOk = false;   // 防止重复进来
        new Thread(() -> {
            final boolean ok = Shell.suPath() != null;
            runOnUiThread(() -> {
                rootOk = ok;
                refresh();
            });
        }).start();
    }

    // ---------------------------------------------------------------- 动作

    private void onToggle() {
        if (FloatService.isRunning()) {
            stopService(new Intent(this, FloatService.class));
            tvStatus.postDelayed(this::refresh, 200);
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            requestOverlayPermission();
            return;
        }
        // root 状态这里不拦：探测可能是在授权之前做的，拦下来只会变成死胡同。
        // 真没授权时服务自己会报错退出。
        startForegroundService(new Intent(this, FloatService.class));
        tvStatus.postDelayed(this::refresh, 400);
    }

    private void requestOverlayPermission() {
        Toast.makeText(this, R.string.ui_perm_need, Toast.LENGTH_LONG).show();
        Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    /**
     * 先 requestListeningState 让 SystemUI 认识它，再用 shell 命令直接塞进面板；
     * 没有 root 时命令会失败，退回「手动拖」的提示。
     */
    private void addTile() {
        ComponentName cn = new ComponentName(this, MonitorTile.class);
        TileService.requestListeningState(this, cn);
        new Thread(() -> {
            boolean ok = Shell.addTileToPanel(cn.flattenToShortString());
            runOnUiThread(() -> Toast.makeText(this,
                    ok ? R.string.ui_added : R.string.ui_add_manual,
                    Toast.LENGTH_SHORT).show());
        }).start();
    }

    /** 长按「刷新」：把 root 侧的原始读数原样打出来，FPS 读不到时靠它定位 */
    private void showDiag() {
        Toast.makeText(this, "读取中…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String out = Shell.exec(String.join("\n",
                    "id",
                    "echo '--- crtc measured_fps ---'",
                    "for f in /sys/class/drm/card0-sde-crtc-*/measured_fps; do",
                    "  echo \" $f = $(cat $f 2>&1)\"",
                    "done",
                    "echo '--- display power / rate ---'",
                    "dumpsys SurfaceFlinger 2>/dev/null | grep -E 'powerMode=|renderRate=|displayName=' | head -8"));
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle("诊断 · root 原始读数")
                    .setMessage(out == null ? "root 命令执行失败（未授权？）" : out)
                    .setPositiveButton("关闭", null)
                    .show());
        }).start();
    }

    private void askNotificationPermission() {
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED) return;
        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
    }

    // ---------------------------------------------------------------- 外观

    /**
     * targetSdk 35 起系统强制 edge-to-edge，内容会顶到状态栏下面，
     * 必须自己把 system bar 的 inset 补成 padding。
     */
    private void applyWindowInsets() {
        final View root = findViewById(R.id.root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
    }

    /** 浅色主题下强制要深色状态栏图标，否则白字白底几乎看不见 */
    private void applyBarIcons() {
        boolean night = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        WindowInsetsController c = getWindow().getInsetsController();
        if (c == null) return;
        final int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        c.setSystemBarsAppearance(night ? 0 : lightBars, lightBars);
    }

    /** 横屏逻辑宽度 1300dp，卡片铺满会横成一整片，钳到 680dp 居中 */
    private void clampContentWidth() {
        final View content = findViewById(R.id.content);
        content.post(() -> {
            int max = Math.round(680 * getResources().getDisplayMetrics().density);
            int available = ((View) content.getParent()).getWidth();
            if (available <= 0) return;
            int w = Math.min(available, max);
            if (content.getWidth() == w) return;
            ViewGroup.LayoutParams lp = content.getLayoutParams();
            lp.width = w;
            content.setLayoutParams(lp);
        });
    }
}
