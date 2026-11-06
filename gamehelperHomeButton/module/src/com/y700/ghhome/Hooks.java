package com.y700.ghhome;

import android.content.Context;
import android.graphics.drawable.Drawable;

import java.lang.reflect.Method;
import java.util.List;

import io.github.libxposed.api.XposedModule;

/**
 * 三个 hook：面板列表的注入点、图标资源 id 的替换点、条目本身的钩子（在 HomeItem 里）。
 *
 * 注意：面板里有两个列表——
 *   mFeatureListView → FeatureListAdapter.submit(List)  ← 那 19 个按钮的 2 列网格（本模块的目标）
 *   mShotCutListView → ShotCutListAdapter.submit(List)  ← 另一条 5 个的快捷行，不要碰
 * 最初挂错到 ShotCutListAdapter，日志里表现为「列表 5 -> 6」，面板没变化。
 *
 * 安装策略是「全有或全无」：注入点或图标落笔点缺一个，就整个模块不生效。
 * 宁可按钮不出现，也不要出现一个图标空白 / 点不动的半残条目。
 */
final class Hooks {
    private static final String CLS_FEATURE_LIST = "com.zui.game.service.ui.item.FeatureListAdapter";
    private static final String CLS_CONTEXT_COMPAT = "androidx.core.content.ContextCompat";

    private Hooks() {
    }

    static void install(XposedModule m, ClassLoader cl) {
        HomeItem.attach(m);
        if (!hookSubmit(m, cl)) {
            Bridge.log("注入点不可用，模块不生效");
            return;
        }
        if (!hookFakeIcon(m, cl)) {
            Bridge.log("图标落笔点不可用，模块不生效");
            return;
        }
        HomeItem.enable();
    }

    /** 列表注入点：在交给适配器之前把「回桌面」插到第 0 位。 */
    private static boolean hookSubmit(XposedModule m, ClassLoader cl) {
        try {
            Class<?> adapter = Class.forName(CLS_FEATURE_LIST, false, cl);
            Method submit = adapter.getDeclaredMethod("submit", List.class);
            m.hook(submit).setId("y700home:submit").intercept(chain -> {
                Object arg = chain.getArg(0);
                if (!(arg instanceof List)) {
                    return chain.proceed();
                }
                List<Object> replaced = HomeItem.inject((List<?>) arg);
                if (replaced == null) {
                    return chain.proceed();
                }
                return chain.proceed(new Object[]{replaced});
            });
            Bridge.log("已 hook FeatureListAdapter.submit");
            return true;
        } catch (Throwable t) {
            Bridge.err("hook FeatureListAdapter.submit 失败", t);
            return false;
        }
    }

    /**
     * 图标落笔点。
     *
     * FeatureItemHolder 里那句
     *     itemIcon.setForeground(ContextCompat.getDrawable(ctx, item.iconFgResId()))
     * 才是真正看得见的那次绘制（databinding 那次会被它覆盖）。
     * iconFgResId() 对我们这一格返回 HomeItem.FAKE_ICON_ID，这里截下来换成自绘房子。
     */
    private static boolean hookFakeIcon(XposedModule m, ClassLoader cl) {
        try {
            Class<?> cc = Class.forName(CLS_CONTEXT_COMPAT, false, cl);
            Method target = null;
            for (Method mm : cc.getDeclaredMethods()) {
                Class<?>[] p = mm.getParameterTypes();
                if (mm.getName().equals("getDrawable") && p.length == 2
                        && p[0] == Context.class && p[1] == int.class) {
                    target = mm;
                    break;
                }
            }
            if (target == null) {
                Bridge.err("找不到 ContextCompat.getDrawable(Context,int)", null);
                return false;
            }
            m.hook(target).setId("y700home:getDrawable").intercept(chain -> {
                Object id = chain.getArg(1);
                if (id instanceof Integer && ((Integer) id).intValue() == HomeItem.FAKE_ICON_ID) {
                    try {
                        Object ctx = chain.getArg(0);
                        Drawable d = HomeItem.house(ctx instanceof Context ? (Context) ctx : null);
                        if (d != null) {
                            return d;
                        }
                    } catch (Throwable t) {
                        // 这里抛出去就是宿主进程崩，宁可图标空白
                        Bridge.err("自绘图标失败", t);
                    }
                }
                return chain.proceed();
            });
            Bridge.log("已 hook ContextCompat.getDrawable");
            return true;
        } catch (Throwable t) {
            Bridge.err("hook ContextCompat.getDrawable 失败", t);
            return false;
        }
    }
}
