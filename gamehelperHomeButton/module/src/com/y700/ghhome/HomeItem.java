package com.y700.ghhome;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.provider.Settings;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 「回桌面」条目。
 *
 * 不用动态代理伪造 Item（宿主里存在 (ItemAbstract) 强转，代理对象会 CCE），
 * 而是反射 new 一个宿主自己的 ItemScreenShot 实例——真对象，任何强转都过得去，
 * 再用「按实例过滤」的 hook 改掉它的 文案 / 图标 / 点击。
 *
 * 改写了 5 个方法，分三类：
 *  1) 标识：name()、iconFgResId()（返回哨兵 id，再在 ContextCompat.getDrawable 上换成自绘 Drawable）；
 *  2) 数据：iconFg()/iconBg() 返回「自己的」LiveData——不复用宿主字段，
 *     因为宿主 changeAbnormalBg() 会往它自己的字段里重新 post 图标，复用就会被覆盖；
 *  3) 行为：onClick() 注入 HOME。
 *
 * 其余（status、背景、长按、无障碍描述、红点、节流间隔）全部继承宿主实现，天然一致。
 * status 用的是 ItemScreenShot 构造时读到的 key_screen_shot 特性值——那是 ROM 特性表里的常量，
 * 用户改不了，也没有任何调用点会对截屏 item 调 change2Status(2)，所以不值得再 hook 一层。
 */
final class HomeItem {
    static final String KEY_ENABLE = "y700_gh_home";

    /**
     * 假的资源 id —— 不会和任何真实资源冲突。
     *
     * 面板格子的图标其实是 FeatureItemHolder 自己画的，不经过 databinding：
     *     itemIcon.setForeground(ContextCompat.getDrawable(ctx, item.iconFgResId()))
     * 所以只换 iconFg(Context) 返回的 LiveData 没用（会被这次覆盖）。这里让 iconFgResId()
     * 对我们这一格返回假 id，再在 ContextCompat.getDrawable 上把它换成自绘的房子。
     */
    static final int FAKE_ICON_ID = 0x7E0FFFF1;

    /** 文案。3 个字，在 40dp 宽的文字框里刚好一行（4 个字会挤）。 */
    static final String LABEL = "回桌面";

    /** 面板其它格子的圆底色（实测取色）。 */
    private static final int COLOR_TILE_BG = 0xFF596DFF;
    private static final int COLOR_ICON = 0xFFFFFFFF;
    private static final float ICON_SIZE_DP = 26f;

    private static final String CLS_ITEM_ABS = "com.zui.game.service.sys.item.ItemAbstract";
    private static final String CLS_SCREENSHOT = "com.zui.game.service.sys.item.ItemScreenShot";
    private static final String CLS_LIVE = "androidx.lifecycle.MutableLiveData";

    private static final int HIT_NAME = 1;
    private static final int HIT_FG_RES = 1 << 1;
    private static final int HIT_FG = 1 << 2;
    private static final int HIT_BG = 1 << 3;
    private static final int HIT_CLICK = 1 << 4;

    private static XposedModule sModule;
    /** 两处 hook 都就位后才为 true；否则宁可什么都不插，也不留半残条目。 */
    private static boolean sReady;
    private static Object sItem;
    private static Object sFgLive;
    private static Object sBgLive;
    private static boolean sItemHooked;
    private static int sHitMask;
    private static float sDensity;
    private static Boolean sLastEnabled;
    private static boolean sReadErrorLogged;

    private HomeItem() {
    }

    static void attach(XposedModule m) {
        sModule = m;
    }

    /** 由 Hooks 在两处 hook 都成功后调用。 */
    static void enable() {
        sReady = true;
    }

    static boolean enabled(Context ctx) {
        boolean on = true;
        try {
            on = Settings.System.getInt(ctx.getContentResolver(), KEY_ENABLE, 1) == 1;
        } catch (Throwable t) {
            if (!sReadErrorLogged) {
                sReadErrorLogged = true;
                Bridge.err("读开关 " + KEY_ENABLE + " 失败，按开启处理", t);
            }
        }
        if (sLastEnabled == null || sLastEnabled.booleanValue() != on) {
            sLastEnabled = Boolean.valueOf(on);
            Bridge.log("开关 " + KEY_ENABLE + " = " + (on ? 1 : 0));
        }
        return on;
    }

    /** 返回替换后的列表；返回 null 表示不改（不插或出错）。 */
    static List<Object> inject(List<?> src) {
        if (!sReady) {
            return null;
        }
        try {
            Context ctx = Bridge.app();
            if (ctx == null) {
                return null;
            }
            if (!enabled(ctx)) {
                return null;
            }
            if (src.isEmpty()) {
                // 面板收起时宿主会 submit(emptyList)，插进去只会多出一格幽灵图标
                return null;
            }
            if (sItem == null && !create(ctx, src)) {
                return null;
            }
            if (src.contains(sItem)) {
                return null;
            }
            List<Object> out = new ArrayList<>(src.size() + 1);
            out.add(sItem);
            out.addAll(src);
            Bridge.log("已插入第 0 位，列表 " + src.size() + " -> " + out.size());
            return out;
        } catch (Throwable t) {
            Bridge.err("注入失败", t);
            return null;
        }
    }

    private static boolean create(Context ctx, List<?> src) {
        Object item = null;
        try {
            Class<?> absCls = Bridge.cls(CLS_ITEM_ABS);
            Object template = firstInstance(absCls, src);
            if (template == null) {
                Bridge.err("列表里没有 ItemAbstract 实例，无法取 Repository", null);
                return false;
            }
            Object repo = Bridge.field(template, "mRepository");
            Object bgModeLive = Bridge.field(template, "mBgModeStatusLive");
            if (repo == null) {
                Bridge.err("取不到 mRepository", null);
                return false;
            }

            Class<?> shotCls = Bridge.cls(CLS_SCREENSHOT);
            Constructor<?> ctor = findCtor(shotCls, repo, bgModeLive);
            if (ctor == null) {
                Bridge.err("ItemScreenShot 构造签名不匹配", null);
                return false;
            }

            item = ctor.newInstance(repo, bgModeLive != null ? bgModeLive : newLive());

            // 关键：用「自己的」LiveData 当返回值，别复用宿主的 mFgLive/mBgLive——
            // 宿主 changeAbnormalBg() 会往这两个字段里重新 post 自家图标，复用字段的话我们的图标会被覆盖掉。
            sFgLive = newLive();
            sBgLive = newLive();
            publish(sFgLive, newHouse(ctx));
            publish(sBgLive, new CircleDrawable(COLOR_TILE_BG));

            // 冗余保险：宿主字段也写成我们的图标，万一某个 binding 变体直接读字段还能看对
            Bridge.invoke(Bridge.field(item, "mFgLive"), "setValue", newHouse(ctx));
            Bridge.invoke(Bridge.field(item, "mBgLive"), "setValue", new CircleDrawable(COLOR_TILE_BG));

            sItem = item;                 // 按实例过滤的 hook 要用它做比对
            hookItem(shotCls);
            Bridge.log("条目已创建：" + item.getClass().getName());
            return true;
        } catch (Throwable t) {
            sItem = null;                 // 别留一个没被 hook 过的半成品
            Bridge.err("创建条目失败", t);
            return false;
        }
    }

    /**
     * 新建一个自绘房子。
     *
     * 每次现造而不是共享一个实例：Drawable 带 bounds/alpha 等可变状态，
     * 共享实例会在多个 View / 线程之间互相串状态。
     */
    static Drawable house(Context ctx) {
        return newHouse(ctx);
    }

    private static Drawable newHouse(Context ctx) {
        return new HouseDrawable(COLOR_ICON, Math.round(ICON_SIZE_DP * density(ctx)));
    }

    private static float density(Context ctx) {
        if (sDensity <= 0f) {
            Context c = ctx != null ? ctx : Bridge.app();
            sDensity = c != null ? c.getResources().getDisplayMetrics().density : 2f;
        }
        return sDensity;
    }

    private static Object firstInstance(Class<?> cls, List<?> list) {
        for (Object o : list) {
            if (cls.isInstance(o)) {
                return o;
            }
        }
        return null;
    }

    private static Constructor<?> findCtor(Class<?> cls, Object repo, Object bgModeLive) {
        for (Constructor<?> c : cls.getConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length != 2 || !p[0].isInstance(repo)) {
                continue;
            }
            if (bgModeLive != null && !p[1].isInstance(bgModeLive)) {
                continue;
            }
            return c;
        }
        return null;
    }

    private static Object newLive() throws Exception {
        return Bridge.cls(CLS_LIVE).getConstructor().newInstance();
    }

    /** LiveData 的 setValue 只能在主线程；不在主线程就退回 postValue。 */
    private static void publish(Object live, Object value) {
        if (live == null || value == null) {
            return;
        }
        if (Bridge.invoke(live, "setValue", value)) {
            return;
        }
        Bridge.invoke(live, "postValue", value);
    }

    /** 按实例过滤地改写：其它 ItemScreenShot 实例（宿主的截屏按钮）走原逻辑。 */
    private static void hookItem(Class<?> shotCls) {
        if (sItemHooked || sModule == null) {
            return;
        }
        sItemHooked = true;

        hookOne(shotCls, "name", new Class<?>[]{Context.class}, chain -> {
            if (chain.getThisObject() != sItem) {
                return chain.proceed();
            }
            hit(HIT_NAME, "name");
            return LABEL;
        });
        hookOne(shotCls, "iconFgResId", new Class<?>[0], chain -> {
            if (chain.getThisObject() != sItem) {
                return chain.proceed();
            }
            hit(HIT_FG_RES, "iconFgResId");
            return Integer.valueOf(FAKE_ICON_ID);
        });
        hookOne(shotCls, "iconFg", new Class<?>[]{Context.class}, chain -> {
            if (chain.getThisObject() != sItem) {
                return chain.proceed();
            }
            hit(HIT_FG, "iconFg");
            return sFgLive;
        });
        hookOne(shotCls, "iconBg", new Class<?>[]{Context.class}, chain -> {
            if (chain.getThisObject() != sItem) {
                return chain.proceed();
            }
            hit(HIT_BG, "iconBg");
            return sBgLive;
        });
        hookOne(shotCls, "onClick", new Class<?>[]{Context.class}, chain -> {
            if (chain.getThisObject() != sItem) {
                return chain.proceed();
            }
            Object arg = chain.getArg(0);
            Context c = arg instanceof Context ? (Context) arg : Bridge.app();
            hit(HIT_CLICK, "onClick");
            boolean ok = HomeKey.press(c);
            Bridge.log("点击「" + LABEL + "」-> " + (ok ? "已注入 HOME" : "注入失败"));
            return null;
        });
    }

    /** 每个 hook 首次命中打一行：既能确认链路通，又不会每次开面板刷日志。 */
    private static void hit(int bit, String what) {
        if ((sHitMask & bit) != 0) {
            return;
        }
        sHitMask |= bit;
        Bridge.log("hook 命中 " + what);
    }

    private static void hookOne(Class<?> cls, String name, Class<?>[] types, XposedInterface.Hooker hooker) {
        Method target = find(cls, name, types);
        if (target == null) {
            Bridge.err("找不到方法 " + name + "，跳过", null);
            return;
        }
        try {
            sModule.hook(target).setId("y700home:" + name).intercept(hooker);
            Bridge.log("已 hook " + target.getDeclaringClass().getSimpleName() + "." + name);
        } catch (Throwable t) {
            Bridge.err("hook " + name + " 失败", t);
        }
    }

    /** 沿类层次找声明该方法的类（iconFg/iconBg 声明在 ItemAbstract，name/onClick 在子类）。 */
    private static Method find(Class<?> cls, String name, Class<?>[] types) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                // 往上找
            }
        }
        return null;
    }
}
