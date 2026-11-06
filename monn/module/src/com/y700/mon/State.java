package com.y700.mon;

import android.content.Context;
import android.provider.Settings;

/**
 * 监控条的「上一次状态」：是否吸附在顶部、只显示哪一项、悬浮时的位置。
 *
 * 放 Settings.System 而不是 SharedPreferences：宿主 com.zui.game.service 是 priv-app，
 * WRITE_SETTINGS 已授权（实测 granted=true），这样 `adb shell settings get system` 就能直接看到状态，
 * 排查时不用 root 去翻 /data/data。三个键都和 y700_mon_items 同一族：
 *
 *   y700_mon_pin    "1"/"0"    是否吸附在屏幕顶端
 *   y700_mon_only   项 id / "" 悬浮态下只显示的那一项（空 = 全部）
 *   y700_mon_pos    "x,y"      悬浮条上次的窗口内缩量（配合宿主 TOP|END 的 gravity）
 *   y700_mon_island "1"/"0"    是否接管灵动岛（游戏视野形态）；默认 0 = 保留官方样式
 *
 * 写入都是「用户操作后」的一次性写，不轮询；读不到/写失败一律吞掉（宿主崩不起）。
 */
final class State {
    static final String K_PIN = "y700_mon_pin";
    static final String K_ONLY = "y700_mon_only";
    static final String K_POS = "y700_mon_pos";
    static final String K_ISLAND = "y700_mon_island";

    private State() {
    }

    static boolean pinned(Context ctx) {
        return "1".equals(get(ctx, K_PIN));
    }

    static void pinned(Context ctx, boolean value) {
        put(ctx, K_PIN, value ? "1" : "0");
    }

    /** 只显示的那一项；null = 显示全部。 */
    static String only(Context ctx) {
        String v = get(ctx, K_ONLY);
        return v == null || v.isEmpty() ? null : v;
    }

    static void only(Context ctx, String id) {
        put(ctx, K_ONLY, id == null ? "" : id);
    }

    /** 悬浮条上次位置；没存过返回 null。 */
    static int[] pos(Context ctx) {
        String v = get(ctx, K_POS);
        if (v == null) return null;
        int comma = v.indexOf(',');
        if (comma <= 0) return null;
        try {
            int x = Integer.parseInt(v.substring(0, comma).trim());
            int y = Integer.parseInt(v.substring(comma + 1).trim());
            return new int[]{x, y};
        } catch (Throwable t) {
            return null;
        }
    }

    static void pos(Context ctx, int x, int y) {
        put(ctx, K_POS, x + "," + y);
    }

    /**
     * 是否接管灵动岛（游戏助手「游戏视野」会创建 IslandWindow）。
     *
     * 默认 **不接管**：那条是宿主自己的灵动岛形态，官方排版与它的数据绑定是一体的，
     * 我们按 FloatingHwInfoView 的思路硬接管只会得到一排 `--`（v0.4.8 实测，
     * 见 NOTES §20）。想试自定义形态时再显式打开：
     *
     *   adb shell settings put system y700_mon_island 1
     *
     * 改完要 am force-stop com.zui.game.service，开关只在接管那一刻读一次。
     */
    static boolean islandTakeover(Context ctx) {
        return "1".equals(get(ctx, K_ISLAND));
    }

    private static String get(Context ctx, String key) {
        try {
            return Settings.System.getString(ctx.getContentResolver(), key);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void put(Context ctx, String key, String value) {
        try {
            Settings.System.putString(ctx.getContentResolver(), key, value);
        } catch (Throwable ignored) {
        }
    }
}
