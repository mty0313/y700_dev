package com.y700.rrn;

import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.Log;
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
import java.util.List;
import java.util.Map;

/**
 * 游戏助手设置页里的“锁定刷新率”入口。
 *
 * 点进去是一个游戏列表：每行显示游戏名、小字包名、图标和当前档位，点行改档，改完列表和上级摘要即时刷新。
 * 全部用宿主 classloader 反射，模块 classloader 看不到 androidx.preference。
 */
final class SettingsUi {
    private static final String KEY = "y700_lock_rate";
    private static final String CATEGORY = "hardware_category";
    private static final CharSequence[] LABELS = {"跟随系统", "60 Hz", "90 Hz", "120 Hz", "144 Hz", "165 Hz"};

    private interface Action {
        void run();
    }

    private SettingsUi() {
    }

    static void attach(Object fragment, ClassLoader cl) {
        try {
            Object screen = fragment.getClass().getMethod("getPreferenceScreen").invoke(fragment);
            if (screen == null) {
                return;
            }
            Class<?> screenCls = Class.forName("androidx.preference.PreferenceScreen", false, cl);
            if (!screenCls.isInstance(screen)) {
                return;
            }
            if (screenCls.getMethod("findPreference", CharSequence.class).invoke(screen, KEY) != null) {
                return;
            }

            Class<?> basePrefCls = Class.forName("androidx.preference.Preference", false, cl);
            Class<?> resolved;
            try {
                resolved = Class.forName("com.zui.ugame.gamesetting.widget.prefs.PreferenceWithArrowBugfix", false, cl);
            } catch (Throwable t) {
                resolved = basePrefCls;
            }
            final Class<?> prefCls = resolved;
            Class<?> groupCls = Class.forName("androidx.preference.PreferenceGroup", false, cl);
            Context ctx = (Context) screenCls.getMethod("getContext").invoke(screen);
            if (ctx == null) {
                return;
            }

            Object pref = prefCls.getConstructor(Context.class).newInstance(ctx);
            prefCls.getMethod("setKey", String.class).invoke(pref, KEY);
            prefCls.getMethod("setTitle", CharSequence.class).invoke(pref, "锁定刷新率");
            prefCls.getMethod("setPersistent", boolean.class).invoke(pref, false);
            setSummary(pref, prefCls, summaryText(ctx));
            setClickListener(pref, prefCls, cl, () -> showGameList(ctx, pref, prefCls));

            Object group = screenCls.getMethod("findPreference", CharSequence.class).invoke(screen, CATEGORY);
            if (!groupCls.isInstance(group)) {
                group = screen;
            }
            groupCls.getMethod("addPreference", basePrefCls).invoke(group, pref);
            Log.i(MainHook.TAG, "settings item added to " + (group == screen ? "root" : CATEGORY));
        } catch (Throwable t) {
            Log.e(MainHook.TAG, "settings item failed", t);
        }
    }

    private static String summaryText(Context ctx) {
        int count = RateStore.lockedCount(ctx);
        return count > 0 ? "已锁定 " + count + " 个游戏" : "管理每个游戏的刷新率";
    }

    /** 游戏列表：当前游戏置顶，其余按名称排序；点一行改这一行的档位。 */
    private static void showGameList(Context ctx, Object pref, Class<?> prefCls) {
        final List<Game> games = loadGames(ctx);
        if (games.isEmpty()) {
            Toast.makeText(ctx.getApplicationContext(), "没有找到已安装的游戏", Toast.LENGTH_SHORT).show();
            return;
        }
        final GameAdapter adapter = new GameAdapter(ctx, games);
        try {
            AlertDialog dialog = new AlertDialog.Builder(ctx)
                    .setTitle("锁定刷新率")
                    .setAdapter(adapter, null)
                    .setNegativeButton("关闭", null)
                    .create();
            dialog.show();
            if (dialog.getWindow() != null) {
                int width = Math.round(ctx.getResources().getDisplayMetrics().widthPixels * 0.78f);
                dialog.getWindow().setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            // 自己接管 item 点击，避免 AlertDialog 点一下就把列表关掉
            dialog.getListView().setOnItemClickListener((parent, view, position, id) -> {
                Game game = games.get(position);
                showRateDialog(ctx, game.pkg, game.label, pref, prefCls, () -> {
                    game.rate = RateStore.lockedRate(ctx, game.pkg);
                    adapter.notifyDataSetChanged();
                    try {
                        setSummary(pref, prefCls, summaryText(ctx));
                    } catch (Throwable ignored) {
                    }
                });
            });
        } catch (Throwable t) {
            Toast.makeText(ctx.getApplicationContext(), "无法打开游戏列表", Toast.LENGTH_SHORT).show();
        }
    }

    private static List<Game> loadGames(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        Map<String, Integer> locks = RateStore.allLocks(ctx);
        List<Game> games = new ArrayList<>();

        String current = Ctx.get(ctx);
        if (current != null) {
            Game game = game(pm, current, locks, true);
            if (game != null) {
                games.add(game);
            }
        }
        try {
            for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
                if (ai.category != ApplicationInfo.CATEGORY_GAME) {
                    continue;
                }
                if (current != null && current.equals(ai.packageName)) {
                    continue;
                }
                Game game = game(pm, ai, locks, false);
                if (game != null) {
                    games.add(game);
                }
            }
        } catch (Throwable ignored) {
        }
        games.sort((a, b) -> {
            if (a.current != b.current) {
                return a.current ? -1 : 1;
            }
            return a.label.compareTo(b.label);
        });
        return games;
    }

    private static Game game(PackageManager pm, ApplicationInfo ai, Map<String, Integer> locks, boolean current) {
        try {
            Integer rate = locks.get(ai.packageName);
            Drawable icon = null;
            try {
                icon = pm.getApplicationIcon(ai);
            } catch (Throwable ignored) {
            }
            return new Game(ai.packageName, String.valueOf(pm.getApplicationLabel(ai)),
                    rate == null ? 0 : rate, current, icon);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Game game(PackageManager pm, String pkg, Map<String, Integer> locks, boolean current) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return game(pm, ai, locks, current);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void setClickListener(Object pref, Class<?> prefCls, ClassLoader cl, Action action) throws Exception {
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

    private static void showRateDialog(Context ctx, String pkg, String label, Object pref, Class<?> prefCls, Action after) {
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
            AlertDialog dialog = new AlertDialog.Builder(ctx)
                    .setTitle("锁定刷新率 · " + name)
                    .setSingleChoiceItems(LABELS, checked, (d, which) -> {
                        int rate = values[which];
                        RateStore.save(ctx, pkg, rate);
                        boolean ok = RateStore.syncSystemList(ctx, pkg, rate);
                        try {
                            setSummary(pref, prefCls, summaryText(ctx));
                        } catch (Throwable ignored) {
                        }
                        if (after != null) {
                            try {
                                after.run();
                            } catch (Throwable ignored) {
                            }
                        }
                        Toast.makeText(ctx.getApplicationContext(),
                                ok ? "已保存，切回桌面再进游戏生效" : "已保存，但写入系统设置失败",
                                Toast.LENGTH_LONG).show();
                        d.dismiss();
                    })
                    .setNegativeButton("取消", null)
                    .create();
            dialog.show();
        } catch (Throwable t) {
            Toast.makeText(ctx.getApplicationContext(), "无法打开档位选择", Toast.LENGTH_SHORT).show();
        }
    }

    private static int dp(Context c, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, c.getResources().getDisplayMetrics()));
    }

    private static final class Game {
        final String pkg;
        final String label;
        final boolean current;
        final Drawable icon;
        int rate;

        Game(String pkg, String label, int rate, boolean current, Drawable icon) {
            this.pkg = pkg;
            this.label = label;
            this.rate = rate;
            this.current = current;
            this.icon = icon;
        }
    }

    private static final class GameAdapter extends BaseAdapter {
        private final Context ctx;
        private final List<Game> games;

        GameAdapter(Context ctx, List<Game> games) {
            this.ctx = ctx;
            this.games = games;
        }

        @Override
        public int getCount() {
            return games.size();
        }

        @Override
        public Object getItem(int position) {
            return games.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout root;
            ImageView icon;
            TextView title;
            TextView pkg;
            TextView rate;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof View[]) {
                root = (LinearLayout) convertView;
                View[] views = (View[]) convertView.getTag();
                icon = (ImageView) views[0];
                title = (TextView) views[1];
                pkg = (TextView) views[2];
                rate = (TextView) views[3];
            } else {
                root = new LinearLayout(ctx);
                root.setOrientation(LinearLayout.HORIZONTAL);
                root.setGravity(Gravity.CENTER_VERTICAL);
                int padding = dp(ctx, 16);
                root.setPadding(padding, dp(ctx, 10), padding, dp(ctx, 10));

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

                rate = new TextView(ctx);
                rate.setTextSize(14);
                rate.setGravity(Gravity.END);
                LinearLayout.LayoutParams rateLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rateLp.leftMargin = dp(ctx, 12);
                rate.setLayoutParams(rateLp);
                root.addView(rate);

                root.setTag(new View[]{icon, title, pkg, rate});
            }
            Game game = games.get(position);
            if (game.icon != null) {
                icon.setImageDrawable(game.icon);
            } else {
                icon.setImageResource(android.R.drawable.sym_def_app_icon);
            }
            title.setText(game.current ? "当前 · " + game.label : game.label);
            pkg.setText(game.pkg);
            if (game.rate > 0) {
                rate.setText(game.rate + " Hz");
                rate.setAlpha(1f);
            } else {
                rate.setText("跟随系统");
                rate.setAlpha(0.55f);
            }
            return root;
        }
    }
}
