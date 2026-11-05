package com.y700.scc;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 浮窗能显示哪些项目。键、横条上的短标签、设置页的长标签、默认值，四处共用一份，
 * 避免界面和服务各写一套对不上。数组下标必须一一对应，加项目只改这里。
 *
 * CPU 占用 / CPU 频率是两个独立项目（各占一格、可分别开关），但**标签相同**，
 * 横条上同标签的相邻项目会合并成一组：标签只画一次，中间不插分隔线。
 * GPU 同理。分组规则由 FloatService.build() 按 LABELS 相邻值相等来实现。
 */
final class Items {

    static final String[] KEYS = {
            "fps", "cpu", "cpuf", "gpu", "gpuf", "soc", "tj", "btemp", "mem", "batt", "pwr"};

    /** 横条上的短标签（等宽字体，越短越好）。相邻同名 = 同一组 */
    static final String[] LABELS = {
            "FPS", "CPU", "CPU", "GPU", "GPU", "SOC", "TJ", "TEMP", "MEM", "BAT", "PWR"};

    /** 设置页里的说明 */
    static final String[] TITLES = {
            "帧率 FPS", "CPU 占用", "CPU 频率", "GPU 占用", "GPU 频率",
            "SoC 温度（板温 ap-therm）", "CPU 结温（各核最高）", "电池温度",
            "内存占用", "电量", "整机功率"};

    /** 默认显示哪些：内存比较占地方，默认关掉 */
    static final boolean[] DEFAULTS = {
            true, true, true, true, true, true, true, true, false, true, true};

    private Items() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("overlay", Context.MODE_PRIVATE);
    }

    static boolean enabled(SharedPreferences p, int i) {
        return p.getBoolean("show_" + KEYS[i], DEFAULTS[i]);
    }

    static void setEnabled(SharedPreferences p, int i, boolean v) {
        p.edit().putBoolean("show_" + KEYS[i], v).apply();
    }
}
