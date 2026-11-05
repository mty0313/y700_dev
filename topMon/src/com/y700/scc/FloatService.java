package com.y700.scc;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.service.quicksettings.TileService;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 浮窗本体：顶部一条横条，数值全部来自一条常驻 root 通道。
 *
 * 为什么必须是前台服务：窗口是这个 Service 用 WindowManager.addView 加进去的，
 * 进程一被回收窗口就没了。前台服务 + 常驻通知是让「开着」这件事可信的最低成本做法。
 *
 * 交互：没有。横条是纯显示，整条压在状态栏底下，触摸一路透给下面的应用。
 * 显示哪几项由界面里的勾选决定，勾选变化会立即重建横条，不用重开浮窗。
 */
public class FloatService extends Service
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    static final String ACTION_STOP = "com.y700.scc.action.STOP";

    private static final String CHANNEL_ID = "monitor";
    private static final int NOTIF_ID = 0x5CC;

    /** 采样节拍。1 秒对「监控」这个用途来说够用，再快只是白烧电 */
    private static final long TICK_MS = 1000;

    private static final String LOG = "TOP监控";

    /**
     * 字号。数值和标签都收小了一档：项数一多，13sp 的数值会顶到 3000px 屏的一半宽，
     * 电量那格容易被挤出屏幕。11.5 / 9 是实测下来既清楚又不挤的大小。
     */
    private static final float SIZE_VALUE = 11.5f;
    private static final float SIZE_LABEL = 9f;

    private static volatile boolean sRunning;

    static boolean isRunning() {
        return sRunning;
    }

    private WindowManager wm;
    private LinearLayout bar;
    private WindowManager.LayoutParams lp;

    private RootChannel channel;
    private Handler main;
    private SharedPreferences prefs;

    private final Map<String, TextView> values = new LinkedHashMap<>();

    private boolean screenOn = true;

    /** 拉取节拍：只有「屏幕亮着 + 服务在跑」才排下一拍，否则彻底静默 */
    private final Runnable pullTask = new Runnable() {
        @Override
        public void run() {
            if (channel != null && screenOn) channel.pull();
        }
    };

    private final BroadcastReceiver screenRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            boolean on = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
            screenOn = on;
            if (on) {
                // 亮屏立刻补一拍，不用等一个周期
                schedulePull(0);
            } else {
                // 熄屏就别再采样了：屏上看不见，采了纯属白耗电
                main.removeCallbacks(pullTask);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        main = new Handler(Looper.getMainLooper());
        prefs = Items.prefs(this);

        // 上层是用 startForegroundService 拉起来的，前台通知必须先挂上，否则超时算失败
        startForeground(NOTIF_ID, buildNotification());

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.ui_perm_need, Toast.LENGTH_LONG).show();
            stopSelf();
            return;
        }

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (!addBar()) {
            stopSelf();
            return;
        }

        prefs.registerOnSharedPreferenceChangeListener(this);

        channel = new RootChannel(new RootChannel.Sink() {
            @Override
            public void onSample(RootChannel.Metrics m) {
                main.post(() -> {
                    render(m);
                    schedulePull(TICK_MS);
                });
            }

            @Override
            public void onError(String msg) {
                main.post(() -> {
                    Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show();
                    stopSelf();
                });
            }
        });

        if (!channel.start()) {
            stopSelf();
            return;
        }

        // 屏幕状态：亮着才采样
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        screenOn = pm == null || pm.isInteractive();
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenRx, f);

        sRunning = true;
        notifyTile();
        schedulePull(0);
    }

    private void schedulePull(long delay) {
        main.removeCallbacks(pullTask);
        if (sRunning && screenOn) main.postDelayed(pullTask, delay);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        main.removeCallbacks(pullTask);
        try {
            unregisterReceiver(screenRx);
        } catch (Exception ignored) {
            // 没注册成功（早退）时会走到这里
        }
        if (channel != null) channel.stop();
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(this);
        if (wm != null && bar != null) {
            try {
                wm.removeView(bar);
            } catch (Exception ignored) {
                // 已经不在窗口上了
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        notifyTile();
        super.onDestroy();
    }

    /** 勾选变了就地重建横条；拖动位置写 x/y 也会触发，要过滤掉 */
    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (key != null && key.startsWith("show_")) {
            main.post(this::rebuild);
        }
    }

    // ------------------------------------------------------------ 横条

    private boolean addBar() {
        bar = (LinearLayout) LayoutInflater.from(this).inflate(R.layout.overlay_bar, null);
        build();

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        // CENTER_HORIZONTAL 下 x=0 就是「正好居中」，宽度怎么变都自己居中。
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.x = 0;
        lp.y = dp(8);

        // 横条是纯显示，不接触摸：整条压在状态栏（91px 高）底下，
        // APPLICATION_OVERLAY 又永远排在状态栏之下，点击/拖动本来就收不到，
        // 所以直接声明 NOT_TOUCHABLE，手指一路透到下面的应用。
        // 代价：系统会给这种窗口套 alpha 0.8（胶囊底色 #23262A → #4C4F52），
        // 显式写 lp.alpha=1 也压不住 —— 用户确认不介意这种半透明，就保持系统默认。

        try {
            wm.addView(bar, lp);
        } catch (Exception e) {
            Toast.makeText(this, "浮窗添加失败：" + e.getClass().getSimpleName(),
                    Toast.LENGTH_LONG).show();
            return false;
        }

        bar.post(() -> {
            safeUpdate();
            Log.d(LOG, "bar viewW=" + bar.getWidth() + " lpW=" + lp.width);
        });
        return true;
    }

    private void rebuild() {
        if (bar == null) return;
        build();
        // 项目增减会改变宽度，居中由 gravity 负责
        bar.post(this::safeUpdate);
    }

    private void build() {
        bar.removeAllViews();
        values.clear();

        // 先把「这一拍要显示哪些项」挑出来，才能按标签分组
        List<Integer> on = new ArrayList<>();
        for (int i = 0; i < Items.KEYS.length; i++) {
            if (Items.enabled(prefs, i)) on.add(i);
        }

        int k = 0;
        int groups = 0;
        while (k < on.size()) {
            String label = Items.LABELS[on.get(k)];

            // 相邻同标签 = 同一组（CPU 占用 / CPU 频率）：组内只画一次标签、不插分隔线。
            // 同组必须挤进同一个 row，占用率那格才能贴着标签站，多余空白统一甩到组尾。
            List<Integer> grp = new ArrayList<>();
            while (k < on.size() && Items.LABELS[on.get(k)].equals(label)) {
                grp.add(on.get(k));
                k++;
            }

            if (groups++ > 0) bar.addView(divider());
            bar.addView(group(label, grp));
        }
    }

    /**
     * 画一组（同一标签下的 1~2 个数值）。
     *
     * 每个数值格**右对齐 + 按「常见宽度」预留（setMinWidth）**：
     * - 单位（%、MHz、GHz、℃、W、G）永远贴在这一格的右边缘，数字多一位少一位都往左边长，
     *   所以「7% → 17%」时右边的频率不会被推着跑，℃ 也不会跟着 35/106 挪位置；
     * - 只预留「常见宽度」而不是理论最大值，标签和读数之间就不会平白空出一大截：
     *   常态下 99% / 99℃ 这种两位数的读数几乎不留白；
     * - 真的超过预留（100%、106℃、120 帧）时格子自己变宽，宽度只会变大、不会来回抖。
     */
    private View group(String label, List<Integer> keys) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), 0, dp(6), 0);

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(SIZE_LABEL);
        l.setTextColor(0x99FFFFFF);
        l.setTypeface(Typeface.MONOSPACE);
        l.setLetterSpacing(0.06f);
        l.setIncludeFontPadding(false);
        l.setSingleLine(true);
        row.addView(l);

        for (int n = 0; n < keys.size(); n++) {
            String key = Items.KEYS[keys.get(n)];

            TextView v = new TextView(this);
            v.setText("—");
            v.setTextSize(SIZE_VALUE);
            v.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            v.setTextColor(0xFFFFFFFF);
            v.setIncludeFontPadding(false);
            // 强制单行：万一某一拍拿到超长文本，折行会把横条顶高一整行
            v.setSingleLine(true);
            // 右对齐：单位钉在格子右边缘，位数变化只影响左边
            v.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            vlp.leftMargin = n == 0 ? dp(4) : dp(5);

            // 只留「常见宽度」+1dp 抗锯齿余量；余量给多了就是白白拉开标签和数字的距离
            v.setMinWidth(textWidth(typical(key)) + dp(1));

            v.setLayoutParams(vlp);
            row.addView(v);
            values.put(key, v);
        }

        // 行宽交给内容自己算：格子撑大时这一组跟着变宽，胶囊居中由 gravity 负责
        row.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private View divider() {
        View d = new View(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(1), dp(11));
        p.leftMargin = dp(2);
        p.rightMargin = dp(2);
        d.setLayoutParams(p);
        d.setBackgroundColor(0x26FFFFFF);
        return d;
    }

    private void safeUpdate() {
        if (wm == null || bar == null || lp == null) return;
        try {
            wm.updateViewLayout(bar, lp);
        } catch (Exception ignored) {
            // 窗口还没挂上或已经摘掉
        }
    }

    // ------------------------------------------------------------ 数值

    private void render(RootChannel.Metrics m) {
        if (bar == null) return;
        set("fps", m.fps < 0 ? "—" : String.valueOf(m.fps));
        set("cpu", m.cpu < 0 ? "—" : m.cpu + "%");
        set("cpuf", freq(m.cpuMhz));
        set("gpu", m.gpu < 0 ? "—" : m.gpu + "%");
        set("gpuf", freq(m.gpuMhz));
        set("soc", m.socC < 0 ? "—" : m.socC + "℃");
        set("tj", m.tjC < 0 ? "—" : m.tjC + "℃");
        set("btemp", m.battTempC < 0 ? "—" : m.battTempC + "℃");
        set("mem", m.memUsedKb < 0 ? "—"
                : String.format(Locale.US, "%.1fG", m.memUsedKb / 1024.0 / 1024));
        set("batt", m.batt < 0 ? "—" : m.batt + "%");
        set("pwr", watt(m.pwrMw));
    }

    /**
     * 每一项「常见的最宽读数」—— 只给格子**预留**这么大，不是绝对上限。
     *
     * 为什么预留：单位要钉在固定位置（见 {@link #group}），数字短的时候就得靠右站，
     * 左边留白。预留越大留白越多，所以这里按「日常真的会出现的位数」给，而不是按理论最大值：
     * 百分比留两位（99%）、温度留两位（99℃）、电量留两位（99%）。
     * 真超过预留（100%、106℃、120 帧）时格子会自己变宽一次，宽度只会变大、不会抖。
     */
    private static String typical(String key) {
        switch (key) {
            case "cpu":
            case "gpu":
                return "99%";
            case "cpuf":
            case "gpuf":
                return "999MHz";
            case "fps":
                return "99";
            case "mem":
                return "9.9G";
            case "batt":
                return "99%";
            case "soc":
            case "btemp":
            case "tj":
                return "99℃";
            case "pwr":
                return "9.99W";
            default:
                return "8888";
        }
    }

    /**
     * 量宽度一律问「一个同样字体、同样字距的 TextView 排版成这么长要多宽」。
     *
     * 之前用 paint.measureText / StaticLayout 算都差几像素：它们给的是字宽累加的
     * 浮点值，而 TextView 真正排版、绘制时还有自己的取整，结果宽度卡得刚好，
     * 最后一个字符（MHz 的 z）就被削掉一条。让 TextView 自己量一次最准。
     */
    private int textWidth(String sample) {
        TextView probe = new TextView(this);
        probe.setTextSize(SIZE_VALUE);
        probe.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        probe.setIncludeFontPadding(false);
        probe.setSingleLine(true);
        probe.setText(sample);
        return measuredWidth(probe);
    }

    /** 让 TextView 自己量一次（UNSPECIFIED），比 paint.measureText 更贴近真实排版 */
    private int measuredWidth(TextView v) {
        v.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredWidth();
    }

    /** 频率一律按 MHz 传进来；上千就换 2.7GHz 这种写法，横条不至于被撑长 */
    private static String freq(int mhz) {
        if (mhz < 0) return "—";
        if (mhz >= 1000) return String.format(Locale.US, "%.1fGHz", mhz / 1000.0);
        return mhz + "MHz";
    }

    /**
     * 整机功率 = 充电器输入 + 电池（带符号），口径由采样侧算好，这里只管排版。
     * 拔电时输入项为 0，自动退化成电池放电；满电旁路时电池项为 0，就是输入功率；
     * 边充边用时会扣掉存进电池的那部分 —— 三种场景一个式子，不用分支。
     *
     * 单位一律用 W，不混 mW —— 同一个位置上「343mW」和「5.2W」来回切换，量级要重新读一遍，
     * 反而更难扫。小数位不够放就自动退一位：先试两位（0.28W、9.99W），超过五格改一位
     * （10.0W），再超就取整（100W）。五格是定宽用的「99.9W」量出来的，放不下就会裁字。
     */
    private static String watt(int mw) {
        if (mw < 0) return "—";
        String s = String.format(Locale.US, "%.2fW", mw / 1000.0);
        if (s.length() > 5) s = String.format(Locale.US, "%.1fW", mw / 1000.0);
        if (s.length() > 5) s = String.format(Locale.US, "%dW", Math.round(mw / 1000.0));
        return s;
    }

    private void set(String key, String text) {
        TextView tv = values.get(key);
        // 数值没变就别 setText：一次 setText 会触发 measure/layout/draw，
        // 等于让合成器多画一帧。温度、电量这种几秒才动一次的项目，这一句能省掉大半重绘。
        if (tv != null && !text.contentEquals(tv.getText())) tv.setText(text);
    }

    // ------------------------------------------------------------ 通知

    private Notification buildNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    getString(R.string.tile_label), NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE);

        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, FloatService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_monitor)
                .setContentTitle("监控浮窗运行中")
                .setContentText("点这里回到设置，关闭用下面的按钮")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_monitor),
                        "关闭浮窗", stop).build())
                .setOngoing(true)
                .setShowWhen(false)
                .build();
    }

    private void notifyTile() {
        TileService.requestListeningState(this,
                new ComponentName(this, MonitorTile.class));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
