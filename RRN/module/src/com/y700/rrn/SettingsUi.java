package com.y700.rrn;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.Log;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 游戏助手设置页里的“锁定刷新率”：点进去是一个**整页**，不是弹窗。
 *
 * 为什么不用嵌套 PreferenceScreen：宿主 OptionActivity 只是 AppCompatActivity + DIAware，
 * 没有实现 OnPreferenceStartScreenCallback，ZUI 的 PreferenceFragmentCompat 也没接管
 * onNavigateToScreen（它只处理 getFragment()），所以点一个嵌套 screen 是静默无反应。
 *
 * 这里的做法：在同一个 Fragment 上 setPreferenceScreen(子页)，把 RecyclerView 的内容整体
 * 换成游戏列表，再把 OptionActivity 的标题（走 viewModel LiveData）改成“锁定刷新率”。
 * 返回由 Hooks 拦截 OnBackPressedDispatcher.onBackPressed 还原上级页（系统返回手势和右上角
 * 关闭按钮都经过这里）。
 *
 * 全部反射宿主 classloader：模块 classloader 看不到 androidx.preference，也不能 import 宿主类。
 */
final class SettingsUi {
    private static final String KEY = "y700_lock_rate";
    private static final String PAGE_KEY = "y700_lock_rate_page";
    private static final String ADD_KEY = "y700_add_game";
    private static final String CATEGORY = "hardware_category";
    private static final String PAGE_TITLE = "锁定刷新率";
    private static final CharSequence[] LABELS = {"跟随系统", "60 Hz", "90 Hz", "120 Hz", "144 Hz", "165 Hz"};

    private static final String CLS_SCREEN = "androidx.preference.PreferenceScreen";
    private static final String CLS_PREF = "androidx.preference.Preference";
    private static final String CLS_GROUP = "androidx.preference.PreferenceGroup";
    private static final String CLS_ROW = "com.zui.ugame.gamesetting.widget.prefs.PreferenceWithArrowBugfix";
    private static final String CLS_ARROW = "zui.appcompat.preference.PreferenceWithArrow";

    /** 当前宿主 Fragment；换实例（页面重建）时整页状态作废。 */
    private static Object sFragment;
    private static Object sRootScreen;
    private static CharSequence sRootTitle;
    private static boolean sPageOpen;
    private static Object sEntry;
    private static Class<?> sEntryCls;
    private static Drawable sOldTopIcon;
    private static int sOldTopVisibility = View.VISIBLE;
    private static int sOldTopMarginEnd = Integer.MIN_VALUE;
    private static boolean sTopApplied;
    /** 上一次构建的列表，给「添加游戏」算差集用，避免再扫一遍包。 */
    private static List<Game> sLastGames;
    /** 弹窗图标缓存：包名 -> Drawable，只缓存已绑定过的行。 */
    private static final LruCache<String, Drawable> ICONS = new LruCache<>(80);

    private SettingsUi() {
    }

    static void attach(Object fragment, ClassLoader cl) {
        try {
            if (sFragment != fragment) {
                sFragment = fragment;
                sRootScreen = null;
                sRootTitle = null;
                sPageOpen = false;
                sOldTopIcon = null;
                sTopApplied = false;
                sLastGames = null;
            }
            Object screen = fragment.getClass().getMethod("getPreferenceScreen").invoke(fragment);
            if (screen == null) {
                return;
            }
            Class<?> screenCls = Class.forName(CLS_SCREEN, false, cl);
            if (!screenCls.isInstance(screen)) {
                return;
            }
            if (screenCls.getMethod("findPreference", CharSequence.class).invoke(screen, KEY) != null) {
                return;
            }

            Class<?> basePrefCls = Class.forName(CLS_PREF, false, cl);
            Class<?> prefCls = resolveRowClass(cl);
            Class<?> groupCls = Class.forName(CLS_GROUP, false, cl);
            Context ctx = (Context) screenCls.getMethod("getContext").invoke(screen);
            if (ctx == null) {
                return;
            }

            Object pref = prefCls.getConstructor(Context.class).newInstance(ctx);
            basePrefCls.getMethod("setKey", String.class).invoke(pref, KEY);
            basePrefCls.getMethod("setTitle", CharSequence.class).invoke(pref, PAGE_TITLE);
            basePrefCls.getMethod("setPersistent", boolean.class).invoke(pref, false);
            setSummary(pref, basePrefCls, summaryText(ctx));
            setClickListener(pref, prefCls, cl, () -> openPage(cl));
            sEntry = pref;
            sEntryCls = basePrefCls;

            Object group = screenCls.getMethod("findPreference", CharSequence.class).invoke(screen, CATEGORY);
            if (!groupCls.isInstance(group)) {
                group = screen;
            }
            groupCls.getMethod("addPreference", basePrefCls).invoke(group, pref);
            if (MainHook.DEBUG) {
                Log.i(MainHook.TAG, "settings item added to " + (group == screen ? "root" : CATEGORY));
            }
        } catch (Throwable t) {
            Log.e(MainHook.TAG, "settings item failed", t);
        }
    }

    /** 进入整页：同一个 Fragment 换 PreferenceScreen。 */
    private static void openPage(ClassLoader cl) {
        Object fragment = sFragment;
        if (fragment == null) {
            return;
        }
        Context ctx = null;
        try {
            Object root = fragment.getClass().getMethod("getPreferenceScreen").invoke(fragment);
            if (root == null) {
                return;
            }
            Class<?> screenCls = Class.forName(CLS_SCREEN, false, cl);
            Class<?> basePrefCls = Class.forName(CLS_PREF, false, cl);
            if (PAGE_KEY.equals(basePrefCls.getMethod("getKey").invoke(root))) {
                return;
            }
            ctx = (Context) screenCls.getMethod("getContext").invoke(root);
            if (ctx == null) {
                return;
            }

            Object page = screenCls.getConstructor(Context.class, AttributeSet.class)
                    .newInstance(ctx, (AttributeSet) null);
            basePrefCls.getMethod("setKey", String.class).invoke(page, PAGE_KEY);
            basePrefCls.getMethod("setTitle", CharSequence.class).invoke(page, PAGE_TITLE);

            // setPreferenceScreen() 只换 mPreferenceScreen 并 detach 旧页，不会把新页挂到
            // PreferenceManager 上；不先挂，addPreference 里 getNextId() 就是空指针。
            Object manager = fragment.getClass().getMethod("getPreferenceManager").invoke(fragment);
            if (manager == null) {
                return;
            }
            attachToHierarchy(page, manager, basePrefCls);

            sRootScreen = root;
            sRootTitle = (CharSequence) basePrefCls.getMethod("getTitle").invoke(root);
            sPageOpen = true;
            fragment.getClass().getMethod("setPreferenceScreen", screenCls).invoke(fragment, page);
            int rows = fillPage(ctx, cl, page, basePrefCls);
            applyTopClose(ctx, true);
            setActivityTitle(ctx, PAGE_TITLE);
            if (MainHook.DEBUG) {
                Log.i(MainHook.TAG, "rate page opened, rows=" + rows);
            }
        } catch (Throwable t) {
            Log.e(MainHook.TAG, "open rate page failed", t);
            if (sPageOpen) {
                handleBack();
            }
            toast(ctx, "无法打开锁定刷新率页面");
        }
    }

    private static int fillPage(Context ctx, ClassLoader cl, Object page, Class<?> basePrefCls) throws Exception {
        Class<?> groupCls = Class.forName(CLS_GROUP, false, cl);
        Class<?> rowCls = resolveRowClass(cl);
        List<Game> games = loadGames(ctx);
        sLastGames = games;
        if (games.isEmpty()) {
            Object empty = makeRow(ctx, cl, rowCls, basePrefCls,
                    "没有找到已安装的游戏", "只有声明为游戏的 APK 才会出现在这里", null, false);
            basePrefCls.getMethod("setKey", String.class).invoke(empty, "y700_empty");
            groupCls.getMethod("addPreference", basePrefCls).invoke(page, empty);
        }
        for (Game game : games) {
            final Object row = makeRow(ctx, cl, rowCls, basePrefCls,
                    game.current ? "当前 · " + game.label : game.label,
                    rateText(game.rate), game.icon, true);
            basePrefCls.getMethod("setKey", String.class).invoke(row, "y700_rate:" + game.pkg);
            final String pkg = game.pkg;
            final String label = game.label;
            final boolean manual = game.manual;
            final Class<?> clickCls = rowCls;
            setClickListener(row, clickCls, cl,
                    () -> showRateDialog(ctx, pkg, label, row, basePrefCls, manual));
            groupCls.getMethod("addPreference", basePrefCls).invoke(page, row);
        }
        Object add = makeRow(ctx, cl, rowCls, basePrefCls,
                "添加游戏", "从已安装应用中选择（含无图标的运行库）", null, false);
        basePrefCls.getMethod("setKey", String.class).invoke(add, ADD_KEY);
        setClickListener(add, rowCls, cl, () -> showAddDialog(ctx));
        groupCls.getMethod("addPreference", basePrefCls).invoke(page, add);
        return games.size();
    }

    private static Object makeRow(Context ctx, ClassLoader cl, Class<?> rowCls, Class<?> basePrefCls,
                                  String title, String summary, Drawable icon, boolean rightValue) throws Exception {
        Object row = rowCls.getConstructor(Context.class).newInstance(ctx);
        basePrefCls.getMethod("setTitle", CharSequence.class).invoke(row, title);
        basePrefCls.getMethod("setSummary", CharSequence.class).invoke(row, summary);
        if (icon != null) {
            basePrefCls.getMethod("setIcon", Drawable.class).invoke(row, icon);
        }
        if (CLS_ROW.equals(rowCls.getName())) {
            // 档位放右侧：LOCATION_RIGHT 会换到 title + label 的布局。箭头保留——宿主在
            // onBindViewHolder 里每次都重设 widget 布局，藏不住，而且列表/弹窗行本来就带箭头。
            try {
                if (rightValue) {
                    Class<?> arrowCls = Class.forName(CLS_ARROW, false, cl);
                    int right = arrowCls.getField("LOCATION_RIGHT").getInt(null);
                    rowCls.getMethod("setSummaryLocation", int.class).invoke(row, right);
                } else {
                    // 不给值的时候必须显式设回下方，否则默认值就是 LOCATION_RIGHT
                    Class<?> arrowCls = Class.forName(CLS_ARROW, false, cl);
                    int bottom = arrowCls.getField("LOCATION_BOTTOM").getInt(null);
                    rowCls.getMethod("setSummaryLocation", int.class).invoke(row, bottom);
                }
                // 行的左内边距由宿主布局给（32dp），图标和标题离卡片边太远；
                // setPreferencePadding 会在 onBindViewHolder 里覆盖掉它。
                rowCls.getMethod("setPreferencePadding", int.class, int.class)
                        .invoke(row, dp(ctx, 6), 0);
            } catch (Throwable t) {
                Log.w(MainHook.TAG, "row style failed", t);
            }
        }
        return row;
    }

    private static Class<?> resolveRowClass(ClassLoader cl) {
        try {
            return Class.forName(CLS_ROW, false, cl);
        } catch (Throwable ignored) {
        }
        try {
            return Class.forName(CLS_PREF, false, cl);
        } catch (Throwable t) {
            throw new IllegalStateException("no preference class", t);
        }
    }

    /** Preference.onAttachedToHierarchy(PreferenceManager) 是 protected，只能反射调。 */
    private static void attachToHierarchy(Object pref, Object manager, Class<?> basePrefCls) throws Exception {
        Class<?> mgrCls = Class.forName("androidx.preference.PreferenceManager", false,
                pref.getClass().getClassLoader());
        java.lang.reflect.Method attach = basePrefCls.getDeclaredMethod("onAttachedToHierarchy", mgrCls);
        attach.setAccessible(true);
        attach.invoke(pref, manager);
    }

    /** 返回上一级：只在整页打开、且 Fragment 还在前台时接管。 */
    static boolean handleBack() {
        if (!sPageOpen) {
            return false;
        }
        Object fragment = sFragment;
        Object root = sRootScreen;
        if (fragment == null || root == null) {
            sPageOpen = false;
            return false;
        }
        try {
            if (!Boolean.TRUE.equals(fragment.getClass().getMethod("isResumed").invoke(fragment))) {
                sPageOpen = false;
                return false;
            }
            // 多窗口下可见的 Activity 都是 resumed，只有焦点窗口才该吃掉这次返回
            Object view = fragment.getClass().getMethod("getView").invoke(fragment);
            if (!(view instanceof View) || !((View) view).hasWindowFocus()) {
                return false;
            }
            ClassLoader cl = fragment.getClass().getClassLoader();
            Class<?> screenCls = Class.forName(CLS_SCREEN, false, cl);
            Class<?> basePrefCls = Class.forName(CLS_PREF, false, cl);
            Object manager = fragment.getClass().getMethod("getPreferenceManager").invoke(fragment);
            sPageOpen = false;
            if (manager != null) {
                try {
                    attachToHierarchy(root, manager, basePrefCls);
                } catch (Throwable ignored) {
                }
            }
            fragment.getClass().getMethod("setPreferenceScreen", screenCls).invoke(fragment, root);
            Context rctx = (Context) screenCls.getMethod("getContext").invoke(root);
            applyTopClose(rctx, false);
            setActivityTitle(rctx, sRootTitle);
            if (MainHook.DEBUG) {
                Log.i(MainHook.TAG, "rate page closed");
            }
            return true;
        } catch (Throwable t) {
            sPageOpen = false;
            Log.e(MainHook.TAG, "close rate page failed", t);
            return false;
        }
    }

    private static String summaryText(Context ctx) {
        int count = RateStore.lockedCount(ctx);
        return count > 0 ? "已锁定 " + count + " 个游戏" : "管理每个游戏的刷新率";
    }

    private static String rateText(int rate) {
        return rate > 0 ? rate + " Hz" : "跟随系统";
    }

    private static void setActivityTitle(Context ctx, CharSequence title) {
        if (title == null) {
            return;
        }
        try {
            Activity activity = activityOf(ctx);
            if (activity != null) {
                activity.setTitle(title);
            }
        } catch (Throwable t) {
            Log.w(MainHook.TAG, "set title failed", t);
        }
    }

    private static Activity activityOf(Context ctx) {
        Context c = ctx;
        while (!(c instanceof Activity) && c instanceof ContextWrapper) {
            c = ((ContextWrapper) c).getBaseContext();
        }
        return c instanceof Activity ? (Activity) c : null;
    }

    /**
     * 顶栏左上角的按钮：宿主本来按「非多窗口 + LEVEL2」把它隐藏了，整页时借这个位置放一个 X。
     * 点击仍然是宿主自己注册的监听（onBackPressedDispatcher.onBackPressed），由 hookBack 还原上级页。
     */
    private static void applyTopClose(Context ctx, boolean show) {
        try {
            Activity activity = activityOf(ctx);
            if (activity == null) {
                return;
            }
            int id = activity.getResources().getIdentifier("top_bar_icon", "id", activity.getPackageName());
            if (id == 0) {
                return;
            }
            View view = activity.findViewById(id);
            if (!(view instanceof ImageView)) {
                return;
            }
            ImageView icon = (ImageView) view;
            if (show) {
                if (sOldTopIcon == null) {
                    sOldTopIcon = icon.getDrawable();
                    sOldTopVisibility = icon.getVisibility();
                    ViewGroup.LayoutParams lp = icon.getLayoutParams();
                    sOldTopMarginEnd = lp instanceof ViewGroup.MarginLayoutParams
                            ? ((ViewGroup.MarginLayoutParams) lp).getMarginEnd() : Integer.MIN_VALUE;
                }
                // 宿主的 back_icon_close 是浅灰细线，在浅底上看不清；自己画一个标题同色的 X
                int color = 0xFF1B1B1B;
                int textId = activity.getResources().getIdentifier("top_bar_text", "id", activity.getPackageName());
                if (textId != 0) {
                    View title = activity.findViewById(textId);
                    if (title instanceof TextView) {
                        color = ((TextView) title).getCurrentTextColor();
                    }
                }
                icon.setImageDrawable(new XDrawable(color, dp(ctx, 24), Math.max(2, dp(ctx, 1.5f))));
                icon.setContentDescription("关闭");
                icon.setVisibility(View.VISIBLE);
                // X 与标题之间留一格：给图标加右侧外边距，标题自然右移
                ViewGroup.LayoutParams lp = icon.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ((ViewGroup.MarginLayoutParams) lp).setMarginEnd(dp(ctx, 14));
                    icon.setLayoutParams(lp);
                }
                sTopApplied = true;
            } else {
                // 没显示过就别碰：否则会把宿主原本 GONE 的图标写成默认的 VISIBLE
                if (!sTopApplied) {
                    return;
                }
                if (sOldTopMarginEnd != Integer.MIN_VALUE) {
                    ViewGroup.LayoutParams lp = icon.getLayoutParams();
                    if (lp instanceof ViewGroup.MarginLayoutParams) {
                        ((ViewGroup.MarginLayoutParams) lp).setMarginEnd(sOldTopMarginEnd);
                        icon.setLayoutParams(lp);
                    }
                    sOldTopMarginEnd = Integer.MIN_VALUE;
                }
                if (sOldTopIcon != null) {
                    icon.setImageDrawable(sOldTopIcon);
                    sOldTopIcon = null;
                }
                icon.setVisibility(sOldTopVisibility);
                sTopApplied = false;
            }
        } catch (Throwable t) {
            Log.w(MainHook.TAG, "top close icon failed", t);
        }
    }

    private static int dp(Context c, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, c.getResources().getDisplayMetrics()));
    }

    private static void toast(Context ctx, String text) {
        try {
            Context app = ctx == null ? null : ctx.getApplicationContext();
            if (app != null) {
                Toast.makeText(app, text, Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {
        }
    }

    private static List<Game> loadGames(Context ctx) {
        PackageManagerLite pm = new PackageManagerLite(ctx);
        Map<String, Integer> locks = RateStore.allLocks(ctx);
        Set<String> manual = RateStore.manualPackages(ctx);
        List<Game> games = new ArrayList<>();
        Set<String> added = new HashSet<>();

        String current = Ctx.get(ctx);
        if (current != null) {
            Game game = pm.game(current, locks, true, manual.contains(current), true);
            if (game != null) {
                games.add(game);
                added.add(game.pkg);
            }
        }
        for (ApplicationInfo ai : pm.installed()) {
            if (ai.category != ApplicationInfo.CATEGORY_GAME || added.contains(ai.packageName)) {
                continue;
            }
            Game game = pm.game(ai, locks, false, manual.contains(ai.packageName), true);
            if (game != null) {
                games.add(game);
                added.add(game.pkg);
            }
        }
        // 手动添加的包：已装才显示；卸载了的顺手从表里摘掉，避免越积越多
        List<String> missing = new ArrayList<>();
        for (String pkg : manual) {
            if (added.contains(pkg)) {
                continue;
            }
            Game game = pm.game(pkg, locks, false, true, true);
            if (game == null) {
                missing.add(pkg);
            } else {
                games.add(game);
                added.add(pkg);
            }
        }
        for (String pkg : missing) {
            RateStore.removeManual(ctx, pkg);
        }
        games.sort((a, b) -> {
            if (a.current != b.current) {
                return a.current ? -1 : 1;
            }
            return a.label.compareTo(b.label);
        });
        return games;
    }

    /**
     * 「添加游戏」候选：已安装、不在当前列表里、且**有 Activity 能被拉起**。
     *
     * 分两段：有桌面图标的在前，没有的单独归到「无桌面图标」标题下面。
     * 后者是运行库类插件——JoiPlay 的 Ren'Py 运行库（cyou.joiplay.runtime.renpy.*）就是
     * 这一类：桌面没有图标，游戏实际跑在插件的包进程里，所以锁必须按插件包名来配。
     * 无图标那一段只收用户自己装、且有 Activity 的包：主题 overlay
     * （com.zui.calendar.overlay.*）、纯 hook 模块、GMS 这类系统组件都不会混进来。
     */
    private static List<Game> loadAddable(Context ctx) {
        PackageManagerLite pm = new PackageManagerLite(ctx);
        Map<String, Integer> locks = RateStore.allLocks(ctx);
        Set<String> shown = new HashSet<>();
        List<Game> known = sLastGames != null ? sLastGames : loadGames(ctx);
        for (Game game : known) {
            shown.add(game.pkg);
        }
        Set<String> launchers = pm.launcherPackages();
        List<Game> apps = new ArrayList<>();
        List<Game> plugins = new ArrayList<>();
        for (ApplicationInfo ai : pm.installed()) {
            if (shown.contains(ai.packageName) || isPreinstalled(ai)) {
                continue;
            }
            boolean hasIcon = launchers.contains(ai.packageName);
            if (!hasIcon) {
                // 无桌面图标的只收用户自己装的包，且必须有 Activity 能被拉起；
                // 系统组件（GMS 之类）和主题 overlay 都不列
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 || !pm.hasActivity(ai.packageName)) {
                    continue;
                }
            }
            Game game = pm.game(ai, locks, false, false, false, !hasIcon);
            if (game == null) {
                continue;
            }
            (hasIcon ? apps : plugins).add(game);
        }
        apps.sort((a, b) -> a.label.compareToIgnoreCase(b.label));
        plugins.sort((a, b) -> a.label.compareToIgnoreCase(b.label));
        if (!plugins.isEmpty()) {
            apps.add(Game.header("无桌面图标（插件 / 运行库）"));
            apps.addAll(plugins);
        }
        return apps;
    }

    /**
     * 预装的系统组件（设置、相机、电话等）不放进「添加游戏」候选，几百条里找游戏太费劲。
     * 被商店更新过的系统应用（FLAG_UPDATED_SYSTEM_APP）仍保留——很多预装游戏属于这一类。
     */
    private static boolean isPreinstalled(ApplicationInfo ai) {
        return (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
    }

    /** 重新填充当前整页（加/删手动条目后用）。 */
    private static void refreshPage() {
        Object fragment = sFragment;
        if (fragment == null) {
            return;
        }
        try {
            ClassLoader cl = fragment.getClass().getClassLoader();
            Class<?> screenCls = Class.forName(CLS_SCREEN, false, cl);
            Class<?> basePrefCls = Class.forName(CLS_PREF, false, cl);
            Class<?> groupCls = Class.forName(CLS_GROUP, false, cl);
            Object screen = fragment.getClass().getMethod("getPreferenceScreen").invoke(fragment);
            if (screen == null || !PAGE_KEY.equals(basePrefCls.getMethod("getKey").invoke(screen))) {
                return;
            }
            Context ctx = (Context) screenCls.getMethod("getContext").invoke(screen);
            groupCls.getMethod("removeAll").invoke(screen);
            fillPage(ctx, cl, screen, basePrefCls);
        } catch (Throwable t) {
            Log.e(MainHook.TAG, "refresh page failed", t);
        }
    }

    private static void showAddDialog(Context ctx) {
        final List<Game> apps = loadAddable(ctx);
        if (apps.isEmpty()) {
            toast(ctx, "没有可添加的应用");
            return;
        }
        final AppAdapter adapter = new AppAdapter(ctx, apps);
        try {
            AlertDialog dialog = new AlertDialog.Builder(ctx)
                    .setTitle("添加游戏")
                    .setAdapter(adapter, null)
                    .setNegativeButton("取消", null)
                    .create();
            dialog.show();
            // 自己接管点击，避免点一条对话框就关掉
            dialog.getListView().setOnItemClickListener((parent, view, position, id) -> {
                Game app = apps.get(position);
                if (app.pkg == null) {
                    return;   // 分隔标题
                }
                RateStore.addManual(ctx, app.pkg);
                dialog.dismiss();
                refreshPage();
                toast(ctx, "已添加「" + app.label + "」，点它设置档位");
            });
        } catch (Throwable t) {
            Log.e(MainHook.TAG, "add dialog failed", t);
            toast(ctx, "无法打开应用列表");
        }
    }

    private static void setClickListener(Object pref, Class<?> prefCls, ClassLoader cl, Runnable action) throws Exception {
        Class<?> listenerCls = Class.forName("androidx.preference.Preference$OnPreferenceClickListener", false, cl);
        Object listener = Proxy.newProxyInstance(cl, new Class[]{listenerCls}, (proxy, method, args) -> {
            String name = method.getName();
            if ("onPreferenceClick".equals(name)) {
                action.run();
                return true;
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(proxy);
            }
            if ("equals".equals(name)) {
                return proxy == (args != null && args.length > 0 ? args[0] : null);
            }
            if ("toString".equals(name)) {
                return "Y700RrnClickListener";
            }
            return null;
        });
        prefCls.getMethod("setOnPreferenceClickListener", listenerCls).invoke(pref, listener);
    }

    private static void setSummary(Object pref, Class<?> prefCls, CharSequence text) throws Exception {
        prefCls.getMethod("setSummary", CharSequence.class).invoke(pref, text);
    }

    private static void updateEntry(Context ctx) {
        if (sEntry == null || sEntryCls == null) {
            return;
        }
        try {
            setSummary(sEntry, sEntryCls, summaryText(ctx));
        } catch (Throwable ignored) {
        }
    }

    private static void showRateDialog(Context ctx, String pkg, String label, Object row, Class<?> rowCls,
                                       boolean manual) {
        final String name = label == null || label.isEmpty() ? pkg : label;
        final int[] values = RateStore.RATES;
        int current = RateStore.lockedRate(ctx, pkg);
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) {
                checked = i;
                break;
            }
        }
        try {
            AlertDialog.Builder builder = new AlertDialog.Builder(ctx)
                    .setTitle("锁定刷新率 · " + name)
                    .setSingleChoiceItems(LABELS, checked, (d, which) -> {
                        int rate = values[which];
                        RateStore.save(ctx, pkg, rate);
                        boolean ok = RateStore.syncSystemList(ctx, pkg, rate);
                        try {
                            setSummary(row, rowCls, rateText(rate));
                        } catch (Throwable ignored) {
                        }
                        updateEntry(ctx);
                        toast(ctx, ok ? "已保存，切回桌面再进游戏生效" : "已保存，但写入系统设置失败");
                        d.dismiss();
                    })
                    .setNegativeButton("取消", null);
            if (manual) {
                // 手动加进来的条目要能撤掉；系统游戏分类里的条目不该从这里删
                builder.setNeutralButton("从列表移除", (d, which) -> {
                    RateStore.removeManual(ctx, pkg);
                    RateStore.save(ctx, pkg, 0);
                    RateStore.syncSystemList(ctx, pkg, 0);
                    updateEntry(ctx);
                    refreshPage();
                    toast(ctx, "已从列表移除，锁定值已清空");
                });
            }
            builder.create().show();
        } catch (Throwable t) {
            Log.e(MainHook.TAG, "rate dialog failed", t);
            toast(ctx, "无法打开档位选择");
        }
    }

    /** 顶栏的 X：不依赖宿主资源，颜色跟标题走，粗细可控。 */
    @SuppressWarnings("deprecation") // Drawable.getOpacity 是抽象方法，API 35 起标记弃用
    private static final class XDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;

        XDrawable(int color, int sizePx, int strokePx) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(strokePx);
            paint.setStrokeCap(Paint.Cap.ROUND);
            this.size = sizePx;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float inset = size * 0.2f;
            float left = b.left + inset;
            float right = b.right - inset;
            float top = b.top + inset;
            float bottom = b.bottom - inset;
            canvas.drawLine(left, top, right, bottom, paint);
            canvas.drawLine(right, top, left, bottom, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            paint.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public int getIntrinsicWidth() {
            return size;
        }

        @Override
        public int getIntrinsicHeight() {
            return size;
        }
    }

    private static final class Game {
        final String pkg;
        final String label;
        final boolean current;
        final boolean manual;
        final Drawable icon;
        final int rate;
        /** 没有桌面图标（靠别的应用拉起），「添加游戏」里加个标注。 */
        final boolean noLauncher;

        Game(String pkg, String label, int rate, boolean current, boolean manual, Drawable icon) {
            this(pkg, label, rate, current, manual, icon, false);
        }

        Game(String pkg, String label, int rate, boolean current, boolean manual, Drawable icon,
             boolean noLauncher) {
            this.pkg = pkg;
            this.label = label;
            this.rate = rate;
            this.current = current;
            this.manual = manual;
            this.icon = icon;
            this.noLauncher = noLauncher;
        }

        /** 分隔标题：pkg 为 null，点击时跳过。 */
        static Game header(String title) {
            return new Game(null, title, 0, false, false, null);
        }
    }

    /** 「添加游戏」弹窗里的应用行：图标 + 名称 + 包名。图标按行懒加载并缓存。 */
    private static final class AppAdapter extends BaseAdapter {
        private final Context ctx;
        private final List<Game> apps;
        private final PackageManager pm;

        AppAdapter(Context ctx, List<Game> apps) {
            this.ctx = ctx;
            this.apps = apps;
            this.pm = ctx.getPackageManager();
        }

        @Override
        public int getCount() {
            return apps.size();
        }

        @Override
        public Object getItem(int position) {
            return apps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Game app = apps.get(position);
            if (app.pkg == null) {
                // 分隔标题：不复用行布局，也不进图标缓存（key 是 null）
                TextView section = new TextView(ctx);
                section.setText(app.label);
                section.setTextSize(13);
                section.setAlpha(0.6f);
                section.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 6));
                return section;
            }
            LinearLayout root;
            ImageView icon;
            TextView title;
            TextView pkg;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof View[]) {
                root = (LinearLayout) convertView;
                View[] views = (View[]) convertView.getTag();
                icon = (ImageView) views[0];
                title = (TextView) views[1];
                pkg = (TextView) views[2];
            } else {
                root = new LinearLayout(ctx);
                root.setOrientation(LinearLayout.HORIZONTAL);
                root.setGravity(Gravity.CENTER_VERTICAL);
                int pad = dp(ctx, 16);
                root.setPadding(pad, dp(ctx, 10), pad, dp(ctx, 10));

                icon = new ImageView(ctx);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40));
                iconLp.rightMargin = dp(ctx, 12);
                icon.setLayoutParams(iconLp);
                root.addView(icon);

                LinearLayout texts = new LinearLayout(ctx);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                title = new TextView(ctx);
                title.setTextSize(16);
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                pkg = new TextView(ctx);
                pkg.setTextSize(12);
                pkg.setAlpha(0.55f);
                pkg.setSingleLine(true);
                pkg.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(title);
                texts.addView(pkg);
                root.addView(texts);

                root.setTag(new View[]{icon, title, pkg});
            }
            Drawable d = ICONS.get(app.pkg);
            if (d == null) {
                try {
                    d = pm.getApplicationIcon(app.pkg);
                } catch (Throwable ignored) {
                }
                if (d != null) {
                    ICONS.put(app.pkg, d);
                }
            }
            if (d != null) {
                icon.setImageDrawable(d);
            } else {
                icon.setImageResource(android.R.drawable.sym_def_app_icon);
            }
            title.setText(app.label);
            pkg.setText(app.noLauncher ? app.pkg + "  ·  无桌面图标" : app.pkg);
            return root;
        }
    }

    /** 包管理器访问集中在这里，异常一律吞掉：设置页不能因为一个坏 APK 打不开。 */
    private static final class PackageManagerLite {
        private final PackageManager pm;

        PackageManagerLite(Context ctx) {
            this.pm = ctx.getPackageManager();
        }

        List<ApplicationInfo> installed() {
            try {
                return pm.getInstalledApplications(0);
            } catch (Throwable t) {
                return new ArrayList<>();
            }
        }

        /** 有桌面入口的包名（一次 queryIntentActivities 拿全，避免逐包问）。 */
        Set<String> launcherPackages() {
            Set<String> packages = new HashSet<>();
            try {
                Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                for (ResolveInfo ri : pm.queryIntentActivities(intent, 0)) {
                    if (ri.activityInfo != null) {
                        packages.add(ri.activityInfo.packageName);
                    }
                }
            } catch (Throwable ignored) {
                // 查不到就当作全都没有桌面图标，「添加游戏」那边还会用 hasActivity 兜一层
            }
            return packages;
        }

        /**
         * 没有桌面图标但能被别的应用拉起的包（JoiPlay 的 Ren'Py 运行库就是这一类）。
         * 主题 overlay（com.zui.calendar.overlay.*）和纯 hook 模块没有 Activity，
         * 靠这条把它们挡在候选之外。
         */
        boolean hasActivity(String pkg) {
            try {
                PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES);
                return pi.activities != null && pi.activities.length > 0;
            } catch (Throwable t) {
                return false;
            }
        }

        Game game(String pkg, Map<String, Integer> locks, boolean current, boolean manual, boolean withIcon) {
            try {
                return game(pm.getApplicationInfo(pkg, 0), locks, current, manual, withIcon);
            } catch (Throwable t) {
                return null;
            }
        }

        Game game(ApplicationInfo ai, Map<String, Integer> locks, boolean current, boolean manual,
                  boolean withIcon) {
            return game(ai, locks, current, manual, withIcon, false);
        }

        Game game(ApplicationInfo ai, Map<String, Integer> locks, boolean current, boolean manual,
                  boolean withIcon, boolean noLauncher) {
            try {
                Integer rate = locks.get(ai.packageName);
                Drawable icon = null;
                if (withIcon) {
                    try {
                        icon = pm.getApplicationIcon(ai);
                    } catch (Throwable ignored) {
                    }
                }
                return new Game(ai.packageName, String.valueOf(pm.getApplicationLabel(ai)),
                        rate == null ? 0 : rate, current, manual, icon, noLauncher);
            } catch (Throwable t) {
                return null;
            }
        }
    }
}
