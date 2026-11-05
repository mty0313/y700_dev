package com.y700.scc;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;

/**
 * root 的公共出口。
 *
 * su 的路径要挨个试：SUSFS 对未授权 uid 会把 /system/bin/su 藏掉，
 * 而 KSU 自己的 su 可能躺在 /data/adb/ksu/bin/ 下。探测一次就缓存结论。
 *
 * 判定「有 root」要满足两点：进程起得来，并且 id 输出里真的写着 uid=0。
 * 只起得来不算 —— KSU 拒绝授权时 su 也是能执行的，只是命令跑不出来。
 */
final class Shell {

    private static final String[] SU_CANDIDATES = {
            "su",
            "/system/bin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/ksu_su",
            "/data/adb/ksu/bin/su",
    };

    private static String sSuPath;
    private static boolean sProbed;

    private Shell() {}

    /** 返回可用的 su 路径；null = 不可用（没装 / 没授权） */
    static synchronized String suPath() {
        if (sProbed) return sSuPath;
        sProbed = true;

        for (String su : SU_CANDIDATES) {
            String out = tryExec(su, "id");
            if (out != null && out.contains("uid=0")) {
                sSuPath = su;
                return su;
            }
        }
        sSuPath = null;
        return null;
    }

    /** 授权被撤掉后要能重新探测 */
    static synchronized void invalidate() {
        sProbed = false;
        sSuPath = null;
    }

    static String exec(String cmd) {
        String su = suPath();
        if (su == null) return null;
        String r = tryExec(su, cmd);
        if (r == null) invalidate();
        return r;
    }

    private static String tryExec(String su, String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{su, "-c", cmd});
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            p.waitFor();
            return sb.toString();
        } catch (IOException e) {
            // su 这个路径不存在 —— 换下一个候选
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) p.destroy();
        }
    }

    /**
     * SystemUI 的这个命令 shell 身份就能调，应用自己调不动，所以走 su。
     * 失败返回 false，由调用方退回「手动拖」的提示。
     */
    static boolean addTileToPanel(String component) {
        return exec("cmd statusbar add-tile " + component) != null;
    }
}
