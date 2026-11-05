package com.y700.rrn;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 当前游戏包名的跨进程状态：游戏助手主进程写，设置页进程读。
 * 用文件而不是 SharedPreferences，避免多进程缓存不一致。
 */
final class Ctx {
    private static final String FILE = "y700_rrn_state";
    private static final long TTL_MS = 12 * 60 * 60 * 1000L;
    private static volatile String sPkg;

    private Ctx() {
    }

    static synchronized void set(Context c, String pkg) {
        sPkg = pkg;
        if (c != null) {
            write(c, (pkg == null ? "" : pkg) + "\n" + System.currentTimeMillis());
        }
    }

    static synchronized void clear(Context c, String pkg) {
        String cur = c == null ? sPkg : get(c);
        if (pkg == null || pkg.equals(cur)) {
            sPkg = null;
            if (c != null) {
                write(c, "");
            }
        }
    }

    static String get(Context c) {
        String s = sPkg;
        if (s != null) {
            return s;
        }
        if (c == null) {
            return null;
        }
        try {
            String raw = read(c);
            if (raw == null) {
                return null;
            }
            String[] parts = raw.split("\n");
            if (parts.length < 2) {
                return null;
            }
            long ts = Long.parseLong(parts[1].trim());
            String pkg = parts[0].trim();
            if (pkg.isEmpty() || System.currentTimeMillis() - ts > TTL_MS) {
                return null;
            }
            sPkg = pkg;
            return pkg;
        } catch (Throwable t) {
            return null;
        }
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    private static void write(Context c, String s) {
        try (FileOutputStream fos = new FileOutputStream(file(c), false)) {
            fos.write(s.getBytes("UTF-8"));
        } catch (Throwable ignored) {
        }
    }

    private static String read(Context c) {
        File f = file(c);
        if (!f.isFile() || f.length() > 4096) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int n = fis.read(buf, off, buf.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            return new String(buf, 0, off, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }
}
