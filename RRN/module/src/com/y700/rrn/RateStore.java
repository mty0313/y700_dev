package com.y700.rrn;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 配置层：每个游戏一条锁定值，三处落盘：
 * 1) SharedPreferences：UI 回显（同进程）；
 * 2) y700_rrn_locks：本模块专用系统设置，跨进程（ZuiPP 进程）读取，不会被 gamehz 改写；
 * 3) ext_force_refresh_rate_list：交给系统窗口层，跨重启生效。
 */
final class RateStore {
    static final int[] RATES = {0, 60, 90, 120, 144, 165};

    private static final String PREFS = "y700_rrn";
    private static final String PREFIX = "rate:";
    private static final String KEY_LOCKS = "y700_rrn_locks";
    private static final String KEY_SYS = "ext_force_refresh_rate_list";

    private RateStore() {
    }

    static int lockedRate(Context c, String pkg) {
        if (c == null || pkg == null || pkg.isEmpty()) {
            return 0;
        }
        try {
            int v = prefs(c).getInt(PREFIX + pkg, 0);
            if (v > 0) {
                return v;
            }
        } catch (Throwable ignored) {
        }
        return lockedFromSystem(c, pkg);
    }

    static void save(Context c, String pkg, int rate) {
        if (c == null || pkg == null || pkg.isEmpty()) {
            return;
        }
        try {
            SharedPreferences.Editor e = prefs(c).edit();
            if (rate > 0) {
                e.putInt(PREFIX + pkg, rate);
            } else {
                e.remove(PREFIX + pkg);
            }
            e.apply();
        } catch (Throwable ignored) {
        }
        saveLockTable(c, pkg, rate);
    }

    /**
     * 读-改-写窗口层列表，保留其它应用（gamehz / 系统面板）写入的条目。
     */
    static boolean syncSystemList(Context c, String pkg, int rate) {
        if (c == null || pkg == null || pkg.isEmpty()) {
            return false;
        }
        try {
            ContentResolver cr = c.getContentResolver();
            LinkedHashMap<String, String> map = parse(Settings.System.getString(cr, KEY_SYS), ',');
            if (rate > 0) {
                map.put(pkg, String.format(Locale.US, "%.1f", (float) rate));
            } else {
                map.remove(pkg);
            }
            return Settings.System.putString(cr, KEY_SYS, join(map, ','));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 设置页用：一次读出所有锁定，避免逐游戏查 ContentResolver。 */
    static LinkedHashMap<String, Integer> allLocks(Context c) {
        LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
        if (c == null) {
            return map;
        }
        try {
            ContentResolver cr = c.getContentResolver();
            for (Map.Entry<String, String> e : parse(Settings.System.getString(cr, KEY_LOCKS), '=').entrySet()) {
                int v = toInt(e.getValue());
                if (v > 0) {
                    map.put(e.getKey(), v);
                }
            }
            for (Map.Entry<String, String> e : parse(Settings.System.getString(cr, KEY_SYS), ',').entrySet()) {
                if (!map.containsKey(e.getKey())) {
                    int v = toInt(e.getValue());
                    if (v > 0) {
                        map.put(e.getKey(), v);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) {
                if (e.getKey().startsWith(PREFIX) && e.getValue() instanceof Integer) {
                    int v = (Integer) e.getValue();
                    if (v > 0) {
                        map.put(e.getKey().substring(PREFIX.length()), v);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    static int lockedCount(Context c) {
        return allLocks(c).size();
    }

    /** 供 com.zui.pp 进程使用：只读系统设置，不碰它的私有存储。 */
    static int lockedFromSystem(Context c, String pkg) {
        if (c == null || pkg == null || pkg.isEmpty()) {
            return 0;
        }
        try {
            ContentResolver cr = c.getContentResolver();
            String value = parse(Settings.System.getString(cr, KEY_LOCKS), '=').get(pkg);
            if (value == null) {
                value = parse(Settings.System.getString(cr, KEY_SYS), ',').get(pkg);
            }
            return value == null ? 0 : Math.round(Float.parseFloat(value));
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void saveLockTable(Context c, String pkg, int rate) {
        try {
            ContentResolver cr = c.getContentResolver();
            LinkedHashMap<String, String> map = parse(Settings.System.getString(cr, KEY_LOCKS), '=');
            if (rate > 0) {
                map.put(pkg, String.valueOf(rate));
            } else {
                map.remove(pkg);
            }
            Settings.System.putString(cr, KEY_LOCKS, join(map, '='));
        } catch (Throwable ignored) {
        }
    }

    private static int toInt(String s) {
        try {
            return Math.round(Float.parseFloat(s));
        } catch (Throwable t) {
            return 0;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static LinkedHashMap<String, String> parse(String raw, char sep) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.trim().isEmpty()) {
            return map;
        }
        for (String part : raw.split(";")) {
            int idx = part.indexOf(sep);
            if (idx <= 0 || idx == part.length() - 1) {
                continue;
            }
            String p = part.substring(0, idx).trim();
            String v = part.substring(idx + 1).trim();
            if (!p.isEmpty() && !v.isEmpty()) {
                map.put(p, v);
            }
        }
        return map;
    }

    private static String join(LinkedHashMap<String, String> map, char sep) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(e.getKey()).append(sep).append(e.getValue());
        }
        return sb.toString();
    }
}
