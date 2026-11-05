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
}
