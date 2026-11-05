package com.y700.mon;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

/**
 * 监控项图标。
 *
 * 6 枚图标覆盖 10 个监控项里的 9 个（同图标的项相邻共用一个图标，见 {@link #groupKey}）；
 * 同一图标下靠读数的单位区分：GHz=频率、°C=温度、%=占用、W=功耗、裸数字=FPS：
 *   帧率层叠框  fps
 *   芯片       cpu（频率）/ ctemp（CPU 结温）
 *   显卡       gpu（频率）/ gtemp（GPU 结温）/ gpupct（占用）
 *   温度计     temp（机身温度 user_temp）
 *   闪电       pwr（电池功耗）
 *   竖电池      batt（电量）；time 按需求不带图标
 *
 * 来源顺序：**模块自带 → 宿主同名 → 无图标（不挂 ImageView）**。
 * 0.2.8 起 6 枚全部自带：
 *   `ic_fps` / `ic_cpu` / `ic_temp` 字形取自宿主同名 vector，但**去掉了 30% 黑圆底**
 *   （用户反馈"图标背后有黑圆圈"）；宿主的 `ic_floating_hw_*` 只留作兜底。
 *   `ic_gpu` / `ic_pwr` / `ic_batt` 本来就是自绘（宿主的 gpu 画的是显示器、功耗和电量没有合适的）。
 * 全部是 20dp vector，白色字形直接贴在 pill（#99151515）上，不再需要圆底保证对比度。
 *
 * 为什么不直接 getIdentifier(name, "drawable", "com.y700.mon") 问宿主：
 * 一个 Resources 只认自己 AssetManager 里的资源，别的包它看不见，必须
 * createPackageContext(OWN_PKG, CONTEXT_IGNORE_SECURITY).getResources()。
 */
final class Icons {
    private static final String TAG = MainHook.TAG;
    private static final String OWN_PKG = "com.y700.mon";
    private static final String HOST_TEMP = "ic_floating_hw_temp";
    private static final String HOST_GPU = "ic_floating_hw_gpu";

    private static final int FROM_HOST = 0;
    private static final int FROM_OWN = 1;
    private static final int NONE = 2;

    /** 一次解析的结果。cacheable=false 只出现在「自带 Resources 当时没就绪」，下次重试。 */
    private static final class Ref {
        final int from;
        final int id;
        final boolean cacheable;

        Ref(int from, int id, boolean cacheable) {
            this.from = from;
            this.id = id;
            this.cacheable = cacheable;
        }
    }

    /** 解析结果缓存：id -> Ref。 */
    private static final Map<String, Ref> RESOLVED = new HashMap<>();

    /** 自带 Resources 的创建失败后，隔 60s 再试一次：首次时机不对不该导致终身无图标。 */
    private static final long OWN_RETRY_MS = 60_000L;

    private static Resources own;
    private static long ownNextTry;     // 0 = 还没试过

    private Icons() {
    }

    /** 取某项的图标；没有合适图标返回 null（调用方就不放 ImageView）。 */
    static Drawable forItem(Context ctx, String id) {
        Ref ref = RESOLVED.get(id);
        if (ref == null) {
            ref = resolve(ctx, id);
            if (ref.cacheable) RESOLVED.put(id, ref);
        }
        if (ref.from == NONE) return null;
        Resources r = ref.from == FROM_HOST ? ctx.getResources() : own(ctx);
        if (r == null) return null;
        try {
            // 每次都给新实例：同一枚 Drawable 挂在两个面板上会互抢 bounds
            return r.getDrawable(ref.id, null);
        } catch (Throwable t) {
            Log.w(TAG, "getDrawable failed for " + id, t);
            return null;
        }
    }

    private static Ref resolve(Context ctx, String id) {
        String[] names = names(id);
        if (names == null) return new Ref(NONE, 0, true);        // 宿主的资源名缺失是永久事实

        // 先看模块自带（我们自己画的语义更准），没有再退到宿主的
        Resources ownRes = own(ctx);
        int r = find(ownRes, OWN_PKG, names[0]);
        if (r != 0) return new Ref(FROM_OWN, r, true);

        // 本该有自带图标、只是 Resources 还没准备好 → 这次先用宿主兜底/空着，且不缓存，下次重试
        boolean cacheable = !(names[0] != null && ownRes == null);

        r = find(ctx.getResources(), ctx.getPackageName(), names[1]);
        if (r != 0) return new Ref(FROM_HOST, r, cacheable);

        if (!cacheable) return new Ref(NONE, 0, false);
        Log.w(TAG, "no icon for " + id);
        return new Ref(NONE, 0, true);
    }

    /**
     * 分组键：同键且相邻的项共用一个图标，读数依次跟在图标后面。
     *   cpu / ctemp            → "cpu"（芯片）
     *   gpu / gtemp / gpupct   → "gpu"（显卡）
     * 其余项各自一组（fps / temp / pwr / batt / time 本来就一项一图标）。
     */
    static String groupKey(String id) {
        switch (id) {
            case Items.CPU:
            case Items.CTEMP:
                return "cpu";
            case Items.GPU:
            case Items.GTEMP:
            case Items.GPUPCT:
                return "gpu";
            default:
                return id;
        }
    }

    /**
     * [模块自带资源名, 宿主资源名]，任一可为 null（见类注释里的图标表）。
     *
     * 宿主自带 fps / cpu / temp 三枚描边 vector，是这套视觉的基准，直接借用；
     * 只有宿主管不了的（显卡语义不对、功耗和电量压根没有）才自给自足。
     * 2026-11-05 16:3x 试过全部自绘实心版本，观感比宿主的描边版重、反而不精致，已回退。
     */
    private static String[] names(String id) {
        switch (id) {
            case Items.FPS:
                return new String[]{"ic_fps", "ic_floating_hw_fps"};
            case Items.CPU:
            case Items.CTEMP:
                return new String[]{"ic_cpu", "ic_floating_hw_cpu"};
            case Items.GPU:
            case Items.GTEMP:
            case Items.GPUPCT:
                return new String[]{"ic_gpu", HOST_GPU};
            case Items.TEMP:
                return new String[]{"ic_temp", HOST_TEMP};
            case Items.PWR:
                return new String[]{"ic_pwr", null};
            case Items.BATT:
                return new String[]{"ic_batt", null};
            case Items.TIME:
                // 时间本身就是「几点几分」，加钟表图标只占地方。按需求：不放图标
                return null;
            default:
                return null;
        }
    }

    private static int find(Resources r, String pkg, String name) {
        if (r == null || pkg == null || name == null) return 0;
        try {
            return r.getIdentifier(name, "drawable", pkg);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 模块自带的 Resources（全进程只成功创建一次）。
     * 失败不锁死：60s 后允许再试，避免第一次调用时机不对（比如宿主刚 attach、
     * 包 manager 还没就绪）就终身没图标。
     */
    private static Resources own(Context ctx) {
        if (own != null) return own;
        long now = SystemClock.elapsedRealtime();
        if (ownNextTry != 0 && now < ownNextTry) return null;
        try {
            own = ctx.createPackageContext(OWN_PKG, Context.CONTEXT_IGNORE_SECURITY).getResources();
            Log.i(TAG, "own resources ok: " + own);
        } catch (Throwable t) {
            ownNextTry = now + OWN_RETRY_MS;
            Log.w(TAG, "own resources unavailable, retry in 60s: " + t);
        }
        return own;
    }
}
