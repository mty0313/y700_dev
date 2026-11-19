package com.y700.rrn;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
    private static final String KEY_MANUAL = "y700_rrn_manual";

    /** 读-改-写 Settings 的统一锁；这些键是跨进程共享的，丢条目比慢一点难查。 */
    private static final Object LOCK = new Object();

    private RateStore() {
    }

    /**
     * 锁定值以 Settings 为准（跨进程、跨重启，ZuiPP 也读同一份）；
     * SharedPreferences 只在 Settings 没有该条目时兜底（写入失败或被清过）。
     */
    static int lockedRate(Context c, String pkg) {
        if (c == null || pkg == null || pkg.isEmpty()) {
            return 0;
        }
        int v = lockedFromSystem(c, pkg);
        if (v > 0) {
            return v;
        }
        return prefsRate(c, pkg);
    }

    static void save(Context c, String pkg, int rate) {
        if (c == null || pkg == null || pkg.isEmpty()) {
            return;
        }
        saveLockTable(c, pkg, rate);
        savePrefs(c, pkg, rate);
    }

    /**
     * 读-改-写窗口层列表，保留其它应用（gamehz / 系统面板）写入的条目。
     */
    static boolean syncSystemList(Context c, String pkg, int rate) {
        if (c == null || pkg == null || pkg.isEmpty()) {
            return false;
        }
        synchronized (LOCK) {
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
                    String pkg = e.getKey().substring(PREFIX.length());
                    // 只补 Settings 里没有的条目，绝不覆盖——Settings 才是唯一真相
                    if (v > 0 && !map.containsKey(pkg)) {
                        map.put(pkg, v);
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

    /**
     * 手动加进设置页的包：不在 CATEGORY_GAME 里、但想在这里提前配档位的游戏。
     * 存在 Settings.System 而不是 SharedPreferences —— 设置页与后台 hook 可能不在同一进程，
     * 而且这个键跟着清 data 一起走、跨重启。
     */
    static LinkedHashSet<String> manualPackages(Context c) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (c == null) {
            return set;
        }
        try {
            String raw = Settings.System.getString(c.getContentResolver(), KEY_MANUAL);
            if (raw != null) {
                for (String part : raw.split(";")) {
                    String pkg = part.trim();
                    if (!pkg.isEmpty()) {
                        set.add(pkg);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return set;
    }

    static void addManual(Context c, String pkg) {
        if (c == null || pkg == null || pkg.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            LinkedHashSet<String> set = manualPackages(c);
            if (set.add(pkg)) {
                saveManual(c, set);
            }
        }
    }

    static void removeManual(Context c, String pkg) {
        if (c == null || pkg == null) {
            return;
        }
        synchronized (LOCK) {
            LinkedHashSet<String> set = manualPackages(c);
            if (set.remove(pkg)) {
                saveManual(c, set);
            }
        }
    }

    private static void saveManual(Context c, LinkedHashSet<String> set) {
        try {
            StringBuilder sb = new StringBuilder();
            for (String pkg : set) {
                if (sb.length() > 0) {
                    sb.append(';');
                }
                sb.append(pkg);
            }
            Settings.System.putString(c.getContentResolver(), KEY_MANUAL, sb.toString());
        } catch (Throwable ignored) {
        }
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
        synchronized (LOCK) {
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
    }

    /** Settings 写失败时的兜底读；正常情况永远走不到。 */
    private static int prefsRate(Context c, String pkg) {
        try {
            return prefs(c).getInt(PREFIX + pkg, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void savePrefs(Context c, String pkg, int rate) {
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
