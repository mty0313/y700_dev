package com.y700.mon;

import android.content.Context;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 监控项的集合定义与配置读取。配置键与 y700rrn 的做法一致，放在 Settings.System。 */
final class Items {
    /** CSV，例：fps,cpu,ctemp,gpu,gtemp,gpupct,temp,pwr */
    static final String KEY = "y700_mon_items";
    /**
     * 默认顺序按**图标分组**排：同图标的项挨在一起，否则条子上会出现
     * 「芯片…显卡…芯片…显卡」这种跳来跳去的观感（2026-11-05 15:35 修正）。
     *   fps | cpu ctemp | gpu gtemp gpupct | temp | pwr | batt | time
     * 电量带竖电池图标，时间放在最后且不带图标（2026-11-05 16:2x 按需求加回）。
     */
    static final String DEFAULT = "fps,cpu,ctemp,gpu,gtemp,gpupct,temp,pwr,batt,time";

    static final String FPS = "fps";
    static final String CPU = "cpu";
    static final String GPU = "gpu";
    static final String TEMP = "temp";
    static final String PWR = "pwr";
    static final String BATT = "batt";
    static final String TIME = "time";
    /** 以下为自采项，宿主没有 */
    static final String GPUPCT = "gpupct";
    static final String CTEMP = "ctemp";
    static final String GTEMP = "gtemp";

    private Items() {
    }

    static List<String> read(Context ctx) {
        String raw = null;
        try {
            raw = Settings.System.getString(ctx.getContentResolver(), KEY);
        } catch (Throwable ignored) {
        }
        if (raw == null || raw.trim().isEmpty()) raw = DEFAULT;
        List<String> out = new ArrayList<>();
        for (String s : raw.split(",")) {
            String id = s.trim().toLowerCase();
            if (id.isEmpty() || out.contains(id)) continue;
            if (isHostValue(id) || isSelfValue(id)) out.add(id);
        }
        if (out.isEmpty()) out.addAll(Arrays.asList(DEFAULT.split(",")));
        return out;
    }

    /** 宿主已经算好并格式化过的项，直接读它的 TextView，不自己采样。 */
    static boolean isHostValue(String id) {
        return FPS.equals(id) || CPU.equals(id) || GPU.equals(id) || TEMP.equals(id)
                || BATT.equals(id) || TIME.equals(id);
    }

    /** 宿主没有、我们自己采的项（pwr 走 BatteryManager，其余走 sysfs）。 */
    static boolean isSelfValue(String id) {
        return PWR.equals(id) || GPUPCT.equals(id) || CTEMP.equals(id) || GTEMP.equals(id);
    }
}
