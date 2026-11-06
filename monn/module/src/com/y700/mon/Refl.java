package com.y700.mon;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

/**
 * 反射字段读取，带解析缓存。全部走宿主 classloader，避免模块 classloader 看不到宿主类型。
 *
 * 为什么要缓存：ticker 每 500ms 对每个监控项都要读一次宿主 TextView 字段，
 * 每次 getDeclaredField + setAccessible 都要做一遍类层次遍历和 Field 分配。
 * 字段一旦解析成功就是稳定的（Field 对象可以直接复用），所以按「类名#字段名」缓存起来，
 * 之后只剩一次 HashMap 读 + Field.get。
 *
 * 写入只有一个例外：`hwWidth`（见 {@link #setInt}）。宿主的拖动夹取用它，而它是构造时
 * 从 dimen 读死的，我们改了条子宽度就必须把它同步过来。
 */
final class Refl {
    /** key = 声明查找起点类的名字 + '#' + 字段名；找不到的字段不入缓存（下次仍然重试）。 */
    private static final Map<String, Field> FIELDS = new HashMap<>();

    private Refl() {
    }

    /** 解析并缓存字段；只给 get 用（调用方一律走 get，不直接碰 Field）。 */
    private static Field field(Object o, String name) {
        Class<?> c = o.getClass();
        String key = c.getName() + '#' + name;
        synchronized (FIELDS) {
            Field hit = FIELDS.get(key);
            if (hit != null) return hit;
        }
        Field found = resolve(c, name);
        if (found != null) {
            synchronized (FIELDS) {
                FIELDS.put(key, found);
            }
        }
        return found;
    }

    /** 逐层往上找 getDeclaredField；找不到返回 null。 */
    private static Field resolve(Class<?> c, String name) {
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    static Object get(Object o, String name) {
        if (o == null) return null;
        Field f = field(o, name);
        if (f == null) return null;
        try {
            return f.get(o);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 唯一的写入口，只用于 `FloatingHwInfoView.hwWidth`（int）。
     *
     * 宿主 `onTouchEvent` 的 ACTION_MOVE 用 `screenW - hwWidth` 夹窗口的左边，
     * 而 `hwWidth` 是构造时从 dimen（404dp）读死的，之后从不更新。我们把条子换成
     * 自定义宽度后，它仍按 404dp 算 → 收缩成单项时拖不到屏幕左边、展开时又能拖出屏幕。
     * 把实际宽度写回去，宿主自己的拖动逻辑就正确了，不用拦它的事件。
     *
     * 其它字段一律不要写：宿主把这些值用在自己的布局与点击判定里。
     */
    static boolean setInt(Object o, String name, int value) {
        if (o == null) return false;
        Field f = field(o, name);
        if (f == null) return false;
        try {
            f.setInt(o, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
