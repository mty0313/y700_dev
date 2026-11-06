package com.y700.mon;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 接管游戏助手的监控条 UI。
 *
 * 主目标：com.zui.game.service.ui.hw.FloatingHwInfoView
 *   extends LinearLayout，inflate(R.layout.floating_hw_info, this)；
 *   内部 floating_hw_root（ConstraintLayout）里放 CPU/GPU/帧率/温度/时间/电量，
 *   点击切换 onlyShowType（0=全量，1=cpu，2=gpu，3=fps，4=温度），拖动改 WindowManager params.x/y。
 *
 * 兼容目标：com.zui.game.service.ui.island.IslandWindow（游戏助手「游戏视野」的灵动岛形态）
 *   注意：这条分支**默认不接管**，必须显式 `settings put system y700_mon_island 1` 才生效。
 *   它和 FloatingHwInfoView 不是同一种东西（数据绑定与排版都是宿主自己的），
 *   硬接管只会得到一排 `--`，详见 NOTES.md §20。
 *
 * 接管手法一致：把宿主原生内容整体 GONE，往同一个父容器里挂自己的 LinearLayout，
 * 值从宿主已经算好的 TextView 里轮询（宿主的数据源不用自己重写）。
 *
 * 线程模型（v0.2）：
 *   - 采集（sysfs 温度/GPU 占用、BatteryManager、debug 落盘）全部在 Sampler 的后台线程，
 *     主线程只用 500ms 的 ticker 把 volatile 缓存刷进 TextView；
 *   - ticker 是唯一驱动，顺带做配置热重读（5s）、原生内容压制和自身存活自检（retire）。
 *
 * 交互（v0.4）：
 *   - 单击某一图标组 → 只显示该组（cpu→cpu+ctemp，gpu→gpu+gtemp+gpupct），再点同一组展开全部；
 *     单击动作要等 {@link #DOUBLE_GAP_MS} 才落地，用来和双击去歧义（这不是性能问题）；
 *   - 双击 → 吸附到屏幕顶端：不可拖动、背景更小更透、字号与图标各小两号、贴顶两角改直角；
 *     再双击还原到双击前的位置与样式；
 *   - 吸附状态 / 收缩项 / 悬浮位置写在 Settings.System（见 {@link State}），新窗口 attach 时
 *     {@link #restore} 还原，所以换游戏、重开助手都沿用上一次的形态。
 */
final class Bar {
    private static final String TAG = MainHook.TAG;
    private static final String BOX_TAG = "y700mon:box";
    private static final long TICK_MS = 500L;
    private static final long CFG_MS = 5000L;
    /**
     * 读数字号（sp）。槽位宽度（slotWidthPx）和 ensureFits 都从同一支 Paint 推出来，
     * 所以改字号时格子宽度自动跟着变，不会出现「字小了格子没缩」。
     * 2026-11-05 23:45：13 → 12（紧凑化）。
     * 2026-11-06 22:06：12 → 14（悬浮态放大一档，吸附态不受影响，见 PIN_TEXT_SP）。
     */
    private static final int TEXT_SP = 14;
    /**
     * 图标边长与它到读数的间距。宿主原版 20dp，16:37 放大到 22dp，
     * 23:45 紧凑化回到 20dp（描边风格与色值不变）。图标本身是 20dp 的 vector，
     * 字形只占中间 ~16dp，留 1dp 间距视觉上仍有 3dp 左右，所以 0.2.3 收到 1dp。
     * 2026-11-06 22:06：20 → 23，跟着 14sp 一起放大，避免字大了图标显小。
     */
    private static final int ICON_DP = 23;
    private static final int ICON_GAP_DP = 1;
    /** 同一图标后多个读数之间的间距。0.2.3：4 → 3（槽位本身已留白，不需要大间距）。 */
    private static final int VALUE_GAP_DP = 3;
    /** 相邻两组之间的半间距（左右各加一次，所以组间距 = 2×这个值 = 4dp）。 */
    private static final int GROUP_GAP_DP = 2;
    /** pill 左右内边距。0.2.3：11 → 10。 */
    private static final int PAD_H_DP = 10;
    /** pill 上下内边距（2026-11-06：4 → 5，跟着 14sp 一起放大）。 */
    private static final int PAD_V_DP = 5;
    /**
     * 悬浮态最小高：30dp（12sp/20dp 图标）→ 38dp（14sp/23dp 图标）。
     * 内容实际高约 33dp，留 5dp 余量，上下才显得「加高」而不只是字变大。
     */
    private static final int MIN_H_DP = 38;

    /**
     * 悬浮条与屏幕左右边缘的距离（dp）。
     *
     * 右边是宿主自己保证的：`onTouchEvent` 里 `x = max(x, marginStart)`，而 marginStart 取自
     * `dimen/floating_hw_margin_start` = **24dp**。左边宿主没有对称概念（上限只有
     * `screenW - hwWidth`），所以想左右一致，只能由我们把 `hwWidth` 写成「实际宽 + 这个值」，
     * 详见 {@link #syncHostWidth}。将来若嫌两边都太靠里，改这一个数即可。
     */
    private static final int EDGE_INSET_DP = 24;

    /**
     * 双击吸附态的另一套视觉：背景更透（0x99 → 0x66）、字号与图标各小两号、
     * 内边距与最小高一起收，让常驻顶端的条子尽量不挡画面。
     * 数值都集中在这里，改观感只动这几行。
     */
    private static final int PIN_BG_ALPHA = 0x66;
    /** 吸附态字号/图标：比悬浮态（14sp/23dp）各小两档，10sp/16dp。 */
    private static final int PIN_TEXT_SP = 10;
    private static final int PIN_ICON_DP = 16;
    /** 吸附态圆角只留下面两个：TOP 贴屏幕边缘，上面两个角是直角。 */
    private static final int PIN_RADIUS_DP = 12;
    private static final int PIN_PAD_H_DP = 5;
    private static final int PIN_PAD_V_DP = 1;
    private static final int PIN_MIN_H_DP = 22;

    /**
     * 双击判定：单拍最长按压 300ms、位移不超过系统 touch slop、两拍间隔不超过
     * {@link #DOUBLE_GAP_MS}。这个值同时也是"单击动作延迟执行"的等待时长 ——
     * 必须等到双击窗口过去才能确定这是单击，否则双击会先收缩一次再吸附。
     * Android 自己的双击超时就是 300ms（ViewConfiguration.getDoubleTapTimeout），
     * 早先写 500ms 属于保守值，单击手感会慢半拍（0.4.2 收到 300）。
     */
    private static final long TAP_MAX_MS = 300L;
    private static final long DOUBLE_GAP_MS = 300L;

    /** 布局诊断（`y700_mon_probe=1`）最多打几拍，见 dumpLayoutIfProbe。 */
    private static final int LAYOUT_DUMPS = 8;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Bar CURRENT;

    /** 取一个监控项的显示文本。leftSide 仅灵动岛用（左窗读 left* 字段）。 */
    interface Source {
        String value(String id, boolean leftSide);
    }

    private final Context ctx;
    private final Source source;
    private final Object owner;          // FloatingHwInfoView 或 IslandWindow
    /** 存活自检用：hw 路径是 FloatingHwInfoView 自己；island 的 owner 不是 View，为 null（见 ticker）。 */
    private final View ownerView;
    private final List<Panel> panels = new ArrayList<>();

    private List<String> items = new ArrayList<>();
    private long lastCfgAt;
    /** 当前生效的字号/图标边长（悬浮态 = TEXT_SP/ICON_DP，吸附态 = PIN_*）。 */
    private int textSp = TEXT_SP;
    private int iconDp = ICON_DP;
    /** 按 {@link #textSp} 缓存的测量 Paint（算槽位宽度用），字号变化时重建。 */
    private Paint textPaint;
    private int textPaintSp = -1;
    /** 诊断用：已打印过几次布局（见 dumpLayoutIfProbe）。 */
    private int layoutDumps;

    /** true = 已双击吸附到屏幕顶端（窗口不可拖动、背景更透更小）。 */
    private boolean pinned;
    /** 吸附前的窗口参数，取消吸附时原样还回去。 */
    private int savedGravity, savedX, savedY, savedW, savedH;
    /** 已经写给宿主 hwWidth 的值（-1 = 还没写过），避免每次布局都重复反射写。 */
    private int hostHwWidth = -1;
    /** 双击识别用。 */
    private long tapDownAt, lastTapAt;
    private float tapDownX, tapDownY;
    private boolean tapMoved;
    private int touchSlop = -1;
    /**
     * 这一笔手势是否要吞掉（宿主收不到事件）。
     *
     * 在 ACTION_DOWN 时按当时的 pinned 定下来，手柄中途切了吸附也要保持一致 ——
     * 否则会出现"宿主只收到 DOWN 没收到 UP"或"只收到 UP 没收到 DOWN"的半截手势，
     * 它自己的 onlyShowType 逻辑可能被误触发、顺手把窗口改宽。
     */
    private boolean gestureSwallow;

    /** 只显示这一项（null = 全部）；单击图标切换，状态存在 {@link State#K_ONLY}。 */
    private String only;
    /** 单击后待执行的选择：等双击窗口过去再落地，免得双击先触发一次收缩。 */
    private String pendingOnly;

    /** 见 {@link #pendingOnly}；延迟 {@link #DOUBLE_GAP_MS} 执行。 */
    private final Runnable applyPending = new Runnable() {
        @Override
        public void run() {
            String id = pendingOnly;
            pendingOnly = null;
            // 这 300ms 里窗口可能已经关了/换了新 Bar：别在死掉的 View 树上 fill、也别写状态
            if (id == null || pinned || CURRENT != Bar.this) return;
            // 再点同一组 = 展开全部（比较的是图标分组键，不是单个 id）
            boolean same = only != null && Icons.groupKey(only).equals(Icons.groupKey(id));
            selectOnly(same ? null : id);
        }
    };

    private Bar(Context ctx, Source source, Object owner, List<String> items) {
        this.ctx = ctx;
        this.source = source;
        this.owner = owner;
        this.ownerView = owner instanceof View ? (View) owner : null;
        this.items = items;
    }

    private static final class Panel {
        final ViewGroup parent;
        final LinearLayout box;
        final boolean grid;      // true = 两列网格（灵动岛左窗），false = 单行 pill
        final boolean pillBg;    // true = 有胶囊背景（hw 路径），吸附态要换参数的就是它
        /** 这个面板上的所有读数格，render() 直接平铺遍历，不再靠 View 树 + tag 反推。 */
        final List<Cell> cells = new ArrayList<>();

        Panel(ViewGroup parent, LinearLayout box, boolean grid, boolean pillBg) {
            this.parent = parent;
            this.box = box;
            this.grid = grid;
            this.pillBg = pillBg;
        }
    }

    /** 一个读数：TextView + 它所在的格子（ensureFits 要改格子的宽度）+ 项 id。 */
    private static final class Cell {
        final TextView view;
        final ViewGroup cell;
        final String id;

        Cell(TextView view, ViewGroup cell, String id) {
            this.view = view;
            this.cell = cell;
            this.id = id;
        }
    }

    // ---------------------------------------------------------------- 入口

    /** FloatingHwInfoView.onAttachedToWindow 之后调用。 */
    static void takeoverHw(final View self) {
        if (self == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> takeoverHw(self));
            return;
        }
        if (CURRENT != null && CURRENT.owner == self) {
            CURRENT.enforce();
            return;
        }
        // MonHooks 只保证了 instanceof View；inflate 出来的根是 ConstraintLayout，
        // 正常必是 ViewGroup，这里防御宿主改结构时把 ClassCastException 留在主线程
        if (!(self instanceof ViewGroup)) return;
        Context ctx = self.getContext();
        if (ctx == null) return;
        Bar bar = new Bar(ctx, new HwSource(self), self, Items.read(ctx));
        bar.attach((ViewGroup) self, false, true);
        Probe.maybeRun(ctx);
        if (bar.panels.isEmpty()) return;
        CURRENT = bar;
        bar.resizeOwner(self);
        bar.restore(self);                  // 上一次的吸附状态 / 单项 / 位置
        Sampler.start(ctx);
        Log.i(TAG, "hw takeover ok, items=" + bar.items + " only=" + bar.only
                + " pinned=" + bar.pinned);
        MAIN.post(bar.ticker);
    }

    /**
     * IslandWindow.showLeft / showLandscape / updateView 之后调用。
     *
     * 默认**不接管**（`y700_mon_island` 未设为 1 时直接返回）：这个窗口不是「监控条」的
     * 另一种皮肤，而是游戏助手「游戏视野」自带的灵动岛形态，数据绑定、尺寸、排版都是它
     * 自己的。照 FloatingHwInfoView 的思路硬接管，只会把原生内容 GONE 掉、换成一排
     * `--`（v0.4.8 现场，NOTES §20），比官方样式差得多。
     */
    static void takeoverIsland(final Object win) {
        if (win == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> takeoverIsland(win));
            return;
        }
        if (CURRENT != null && CURRENT.owner == win) {
            CURRENT.enforce();
            return;
        }
        Context ctx = (Context) Refl.get(win, "context");
        if (ctx == null) return;
        if (!State.islandTakeover(ctx)) {
            // 上一次会话接管过、这次关掉了：把旧 bar 收掉。
            // island 的 owner 不是 View，没有 isAttachedToWindow 自检，不收会一直空转。
            Bar old = CURRENT;
            if (old != null && old.ownerView == null) old.retire();
            return;
        }
        Bar bar = new Bar(ctx, new IslandSource(win), win, Items.read(ctx));
        View top = (View) Refl.get(win, "landscapeRootView");
        View left = (View) Refl.get(win, "leftRoot");
        if (top instanceof ViewGroup) bar.attach((ViewGroup) top, false, false);
        if (left instanceof ViewGroup) bar.attach((ViewGroup) left, true, false);
        if (bar.panels.isEmpty()) return;
        CURRENT = bar;
        Sampler.start(ctx);
        Log.i(TAG, "island takeover ok, roots=" + bar.panels.size() + " items=" + bar.items);
        MAIN.post(bar.ticker);
    }

    static void enforce(Object owner) {
        Bar bar = CURRENT;
        if (bar == null || bar.owner != owner) return;
        bar.enforce();
    }

    private void enforce() {
        for (Panel p : panels) {
            hideNative(p);
            if (p.parent.getVisibility() != View.VISIBLE) p.parent.setVisibility(View.VISIBLE);
        }
        render();
    }

    // ---------------------------------------------------------------- 挂载

    private void attach(ViewGroup parent, boolean grid, boolean pillBg) {
        try {
            LinearLayout box = new LinearLayout(ctx);
            box.setTag(BOX_TAG);
            box.setOrientation(grid ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            box.setGravity(grid ? Gravity.TOP | Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
            if (pillBg) {
                // 原生底在 floating_hw_root 上（shape_floating_hw_bg: #99151515 / 19dp 圆角 / 56dp 高），
                // 被一起 GONE 了，这里按同样观感补一层；具体色值/圆角/内边距由 stylePill 按
                // 悬浮态与吸附态两套参数给。
                stylePill(box);
            } else {
                int pad = dp(2);
                box.setPadding(pad, pad, pad, pad);
            }
            // 同一个 view 可能被复用（窗口移除后又加回来，中间 retire 过一次），
            // 先把上一轮留下的 box 清掉，避免同一个父容器里叠两条。
            for (int i = parent.getChildCount() - 1; i >= 0; i--) {
                if (BOX_TAG.equals(parent.getChildAt(i).getTag())) parent.removeViewAt(i);
            }
            parent.addView(box);
            ViewGroup.LayoutParams lp = box.getLayoutParams();
            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            box.setLayoutParams(lp);

            Panel panel = new Panel(parent, box, grid, pillBg);
            panels.add(panel);
            fill(panel);
            hideNative(panel);
            // 条子宽度一变就同步给宿主的 hwWidth（它的拖动夹取用这个字段，且永不更新）
            box.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncHostWidth(r - l));
            Log.i(TAG, "attach grid=" + grid + " parent=" + parent.getClass().getName());
        } catch (Throwable t) {
            Log.e(TAG, "attach failed", t);
        }
    }

    /** 原生内容整体隐藏，只留自己的 box。 */
    private void hideNative(Panel p) {
        ViewGroup g = p.parent;
        for (int i = 0; i < g.getChildCount(); i++) {
            View child = g.getChildAt(i);
            if (child == p.box) continue;
            if (child.getVisibility() != View.GONE) child.setVisibility(View.GONE);
        }
    }

    /** 宿主窗口尺寸是按原布局写死的，改成 wrap 才能装下自定义项。 */
    private void resizeOwner(View self) {
        try {
            Object p = Refl.get(self, "params");
            Object wm = Refl.get(self, "windowManager");
            if (!(p instanceof WindowManager.LayoutParams) || !(wm instanceof WindowManager)) return;
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) p;
            lp.width = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            if (self.isAttachedToWindow()) {
                ((WindowManager) wm).updateViewLayout(self, lp);
            }
        } catch (Throwable t) {
            Log.w(TAG, "resizeOwner failed", t);
        }
    }

    // ---------------------------------------------------------------- 双击吸附

    /**
     * 宿主 onTouchEvent 的观察者（由 {@link MonHooks} 在 proceed 之前调用）。
     *
     * 悬浮态：只观察、不拦截（返回 false，宿主继续处理拖动）；
     * 吸附态：整段手势吞掉（返回 true），宿主收不到事件 → 窗口拖不动，
     * 唯一出口就是再双击一次。
     */
    static boolean handleTouch(View self, MotionEvent ev) {
        Bar bar = CURRENT;
        if (bar == null || bar.owner != self) return false;
        return bar.onTouch(ev);
    }

    private boolean onTouch(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                tapDownAt = ev.getEventTime();
                tapDownX = ev.getX();
                tapDownY = ev.getY();
                tapMoved = false;
                gestureSwallow = pinned;          // 这一笔手势按开始时的状态决定吞不吞
                break;
            case MotionEvent.ACTION_MOVE:
                if (!tapMoved) {
                    float dx = Math.abs(ev.getX() - tapDownX);
                    float dy = Math.abs(ev.getY() - tapDownY);
                    if (dx > slop() || dy > slop()) tapMoved = true;
                }
                break;
            case MotionEvent.ACTION_UP: {
                long now = ev.getEventTime();
                boolean tap = !tapMoved && now - tapDownAt <= TAP_MAX_MS;
                if (tap) {
                    // 点击不交给宿主：它自己的 onTouchEvent 里还有一套 onlyShowType 逻辑，
                    // 收到 UP 会切自己的形态并把窗口挪到它记的 LAST_X/LAST_Y（0.4.6 实测挪了 900px）。
                    // 拖动不受影响 —— 有 MOVE 时 tap=false，整笔手势照常透传。
                    gestureSwallow = true;
                }
                if (tap && lastTapAt != 0 && now - lastTapAt <= DOUBLE_GAP_MS) {
                    // 双击：取消待执行的单击，切吸附
                    lastTapAt = 0;
                    pendingOnly = null;
                    MAIN.removeCallbacks(applyPending);
                    togglePin();
                    gestureSwallow = true;        // 抬手这一下也吞掉，别让宿主收到孤立 UP
                } else {
                    lastTapAt = tap ? now : 0;
                    if (tap && !pinned) {
                        // 单击：先记下点中的项，等双击窗口过去再执行（双击不该先收缩一次）
                        pendingOnly = hitItem(ev);
                        if (pendingOnly != null) MAIN.postDelayed(applyPending, DOUBLE_GAP_MS);
                    }
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                lastTapAt = 0;
                pendingOnly = null;
                MAIN.removeCallbacks(applyPending);
                gestureSwallow = false;
                break;
            default:
                break;
        }
        return gestureSwallow;
    }

    /**
     * 单击的落点换算成"项 id"：按屏幕坐标命中某个格子，取该格子里**第一个** id
     * （cpu 格子里有 cpu+ctemp，点芯片区域算点 CPU；gpu 格子同理算 GPU）。
     */
    private String hitItem(MotionEvent ev) {
        float rx = ev.getRawX();
        float ry = ev.getRawY();
        int[] loc = new int[2];
        for (Panel p : panels) {
            for (Cell c : p.cells) {
                c.cell.getLocationOnScreen(loc);
                if (rx >= loc[0] && rx < loc[0] + c.cell.getWidth()
                        && ry >= loc[1] && ry < loc[1] + c.cell.getHeight()) {
                    return firstIdOf(c.cell);
                }
            }
        }
        return null;
    }

    /** 同一个格子里第一个 Cell 的 id（cells 是按添加顺序排的）。 */
    private String firstIdOf(ViewGroup cell) {
        for (Panel p : panels) {
            for (Cell c : p.cells) {
                if (c.cell == cell) return c.id;
            }
        }
        return null;
    }

    private int slop() {
        if (touchSlop < 0) {
            ViewConfiguration vc = ViewConfiguration.get(ctx);
            touchSlop = vc != null ? vc.getScaledTouchSlop() : dp(8);
        }
        return touchSlop;
    }

    /**
     * 双击切换：吸附到屏幕顶端（TOP|CENTER_HORIZONTAL，x/y 归零）↔ 还原成可拖动悬浮条。
     * 吸附时记下原参数，取消时原样还回去，所以"再双击"一定回到双击前的位置。
     */
    private void togglePin() {
        if (ownerView == null) return;
        Object p = Refl.get(ownerView, "params");
        Object wm = Refl.get(ownerView, "windowManager");
        if (!(p instanceof WindowManager.LayoutParams) || !(wm instanceof WindowManager)) return;
        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) p;
        WindowManager w = (WindowManager) wm;

        if (!pinned) {
            savedGravity = lp.gravity;
            savedX = lp.x;
            savedY = lp.y;
            savedW = lp.width;
            savedH = lp.height;
            pinned = true;
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.x = 0;
            lp.y = 0;
        } else {
            pinned = false;
            lp.gravity = savedGravity;
            lp.x = savedX;
            lp.y = savedY;
            lp.width = savedW;
            lp.height = savedH;
        }
        // 吸附态字号与图标各小两号：换完尺寸整条重建一次，槽位宽度会跟着新字号重算
        textSp = pinned ? PIN_TEXT_SP : TEXT_SP;
        iconDp = pinned ? PIN_ICON_DP : ICON_DP;
        rebuild();
        // 记下来，下次窗口重建（切游戏 / 重开助手）直接还原
        State.pinned(ctx, pinned);
        if (!pinned) State.pos(ctx, savedX, savedY);
        try {
            if (ownerView.isAttachedToWindow()) w.updateViewLayout(ownerView, lp);
        } catch (Throwable t) {
            Log.w(TAG, "pin update failed", t);
        }
        Log.i(TAG, (pinned ? "pinned" : "unpinned") + " x=" + lp.x + " y=" + lp.y
                + " gravity=" + lp.gravity);
    }

    /**
     * 新窗口第一次 attach 时还原上一次的状态：吸附 / 只显示某项 / 悬浮位置。
     * 首次运行（三个键都不存在）就保持宿主给的默认值。
     */
    private void restore(View self) {
        Object p = Refl.get(self, "params");
        Object wm = Refl.get(self, "windowManager");
        if (!(p instanceof WindowManager.LayoutParams)) return;
        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) p;

        String wantOnly = State.only(ctx);
        if (wantOnly != null && (!items.contains(wantOnly))) wantOnly = null;
        int[] pos = State.pos(ctx);

        savedGravity = lp.gravity;
        savedW = lp.width;
        savedH = lp.height;
        savedX = pos != null ? pos[0] : lp.x;
        savedY = pos != null ? pos[1] : lp.y;
        only = wantOnly;

        boolean wantPin = State.pinned(ctx);
        if (wantPin) {
            pinned = true;
            textSp = PIN_TEXT_SP;
            iconDp = PIN_ICON_DP;
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.x = 0;
            lp.y = 0;
        } else if (pos != null) {
            pinned = false;
            lp.x = pos[0];              // 真正越界由 build 后的 clampIntoPanel 按实测宽度夹
            lp.y = pos[1];
        }
        rebuild();
        try {
            if (self.isAttachedToWindow() && wm instanceof WindowManager) {
                ((WindowManager) wm).updateViewLayout(self, lp);
            }
        } catch (Throwable t) {
            Log.w(TAG, "restore failed", t);
        }
        if (!pinned) clampIntoPanel();
        Log.i(TAG, "restore pinned=" + pinned + " only=" + only + " pos=" + lp.x + "," + lp.y);
    }

    /**
     * 单击图标：只显示这一项；再点同一项则展开全部（复刻宿主 onlyShowType 的收缩行为）。
     * 状态写进 {@link State#K_ONLY}，下次开窗沿用。
     */
    private void selectOnly(String id) {
        only = id;
        State.only(ctx, id);
        rebuild();
        clampIntoPanel();
        Log.i(TAG, "only=" + (id == null ? "all" : id));
    }

    /** 重建所有面板的 View 树（字号/背景/项集合变化后必须走这里：槽位宽度是按画笔量的）。 */
    private void rebuild() {
        for (Panel panel : panels) {
            if (panel.pillBg) stylePill(panel.box);
            fill(panel);
        }
        render();
    }

    /**
     * 把条子的实际宽度同步给宿主的 `hwWidth`。
     *
     * 宿主的 `onTouchEvent` 在 ACTION_MOVE 里用 `screenW - hwWidth` 夹窗口左边，而 `hwWidth`
     * 是构造时从 dimen 资源（404dp）读死的、之后永不更新。我们换掉原生布局后：
     *   - 收缩成 220px 的单项条时，它仍按 944px 算 → 左边还剩 724px 就拖不动了；
     *   - 完整条 1495px 时，按 944px 算又允许左边缘拖出屏幕 550px。
     * 所以每当我们自己的宽度变了（重建/收缩/展开/吸附切换）就写回一次，让宿主用真宽度夹取。
     *
     * 写入值 = 实际宽 + {@link #EDGE_INSET_DP}：宿主的公式变成 `x ≤ screenW - 宽 - inset`，
     * 左边缘就停在离屏幕 {@link #EDGE_INSET_DP} 的位置，和右边的 `marginStart` 对称。
     *
     * 只写这一个字段：`onlyShowType`、`params` 等宿主在别处还有读者，不能碰。
     */
    private void syncHostWidth(int w) {
        if (ownerView == null || w <= 0) return;                       // island 分支没有这个字段
        int v = w + dp(EDGE_INSET_DP);
        if (v == hostHwWidth) return;
        if (!Refl.setInt(ownerView, "hwWidth", v)) return;
        hostHwWidth = v;
        Log.i(TAG, "hwWidth -> " + v + " (pill " + w + " + inset " + dp(EDGE_INSET_DP) + ")");
    }

    /**
     * 条子变宽后可能会伸出屏幕（贴右边时 x 是"距右内缩"，宽度一涨左边缘就跑到屏幕外）。
     * 这里在布局完成后把 x/y 夹回屏幕内：只夹不安全的方向，不动用户正常拖到的位置。
     */
    private void clampIntoPanel() {
        if (ownerView == null) return;
        MAIN.postDelayed(() -> {
            if (pinned || ownerView == null || CURRENT != Bar.this) return;
            Object p = Refl.get(ownerView, "params");
            Object wm = Refl.get(ownerView, "windowManager");
            if (!(p instanceof WindowManager.LayoutParams) || !(wm instanceof WindowManager)) return;
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) p;
            // 用**自己的 box** 量，而不是 ownerView：刚 restore 的那一瞬间宿主可能还没按
            // wrap_content 重新布局，ownerView.getWidth() 会给一个旧的整屏尺寸，
            // 于是把合法位置错误地夹走（0.4.2 实测把 922,266 夹成 888,279 的元凶）。
            int w = 0;
            int h = 0;
            for (Panel panel : panels) {
                if (!panel.pillBg) continue;
                w = Math.max(w, panel.box.getWidth());
                h = Math.max(h, panel.box.getHeight());
            }
            if (w <= 0 || h <= 0) return;
            // 左右各留 EDGE_INSET_DP：与宿主右边的 marginStart 一致，
            // 这样「重建/展开」和「手动拖到边」得到的是同一条界线。
            int inset = dp(EDGE_INSET_DP);
            int sw = ctx.getResources().getDisplayMetrics().widthPixels;
            int sh = ctx.getResources().getDisplayMetrics().heightPixels;
            int hi = Math.max(inset, sw - w - inset);
            int nx = Math.max(inset, Math.min(lp.x, hi));
            int ny = Math.max(0, Math.min(lp.y, sh - h - dp(4)));
            if (nx == lp.x && ny == lp.y) return;
            lp.x = nx;
            lp.y = ny;
            try {
                ((WindowManager) wm).updateViewLayout(ownerView, lp);
            } catch (Throwable ignored) {
            }
            savedX = nx;
            savedY = ny;
            State.pos(ctx, nx, ny);
            Log.i(TAG, "clamped to " + nx + "," + ny);
        }, 80);
    }

    /** 拖动结束后把窗口位置记下来（吸附态不记，位置固定为 0,0）。 */
    static void afterTouch(View self, MotionEvent ev) {
        Bar bar = CURRENT;
        if (bar == null || bar.owner != self) return;
        bar.savePosIfNeeded(ev);
    }

    private void savePosIfNeeded(MotionEvent ev) {
        if (pinned || ownerView == null) return;
        if (ev.getActionMasked() != MotionEvent.ACTION_UP) return;
        Object p = Refl.get(ownerView, "params");
        if (!(p instanceof WindowManager.LayoutParams)) return;
        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) p;
        if (lp.x == savedX && lp.y == savedY) return;
        savedX = lp.x;
        savedY = lp.y;
        State.pos(ctx, savedX, savedY);
        Log.i(TAG, "pos saved " + savedX + "," + savedY);
    }

    /** 吸附态下宿主可能自己改窗口位置（切横竖屏、切游戏），每拍校正回顶端居中。 */
    private void keepPinned() {
        Object p = Refl.get(ownerView, "params");
        Object wm = Refl.get(ownerView, "windowManager");
        if (!(p instanceof WindowManager.LayoutParams) || !(wm instanceof WindowManager)) return;
        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) p;
        int want = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        if (lp.gravity == want && lp.x == 0 && lp.y == 0) return;
        lp.gravity = want;
        lp.x = 0;
        lp.y = 0;
        try {
            if (ownerView.isAttachedToWindow()) ((WindowManager) wm).updateViewLayout(ownerView, lp);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 胶囊背景：悬浮态与吸附态两套参数，改观感只动 {@link #PIN_*} 与上面的常量。
     *
     * 吸附态贴屏幕顶端，所以**上边两角是直角**、只留下面两个圆角
     * （GradientDrawable.setCornerRadii 的顺序：左上、右上、右下、左下，每个角一对 x/y）。
     */
    private void stylePill(LinearLayout box) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pinned ? PIN_BG_ALPHA << 24 | 0x151515 : 0x99151515);
        if (pinned) {
            float r = dp(PIN_RADIUS_DP);
            bg.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        } else {
            bg.setCornerRadius(dp(19));
        }
        box.setBackground(bg);
        box.setMinimumHeight(dp(pinned ? PIN_MIN_H_DP : MIN_H_DP));
        int ph = dp(pinned ? PIN_PAD_H_DP : PAD_H_DP);
        int pv = dp(pinned ? PIN_PAD_V_DP : PAD_V_DP);
        box.setPadding(ph, pv, ph, pv);
    }

    // ---------------------------------------------------------------- 数据

    /** 直接读宿主已经格式化好的 TextView（含单位），不重写采集链路；pwr 宿主没有，自己采。 */
    private static final class HwSource implements Source {
        private final View self;

        HwSource(View self) {
            this.self = self;
        }

        @Override
        public String value(String id, boolean leftSide) {
            String own = ownText(id);
            if (own != null) return own;
            String field;
            switch (id) {
                case Items.CPU:
                    field = "cpuTextView";
                    break;
                case Items.GPU:
                    field = "gpuTextView";
                    break;
                case Items.FPS:
                    field = "fpsTextView";
                    break;
                case Items.TEMP:
                    field = "tempTextView";
                    break;
                case Items.BATT:
                    field = "batteryValueView";
                    break;
                case Items.TIME:
                    field = "timeTextView";
                    break;
                default:
                    return "--";
            }
            // 电量例外：宿主文本受系统设置“显示电量百分比”控制，关掉后可能永远空着、
            // 甚至冻结在旧值；自己的 sticky 数值每秒刷新，所以**自己优先**，宿主只作兜底
            if (Items.BATT.equals(id)) {
                String level = Power.levelText();
                if (!"--".equals(level)) return level;
            }
            View v = (View) Refl.get(self, field);
            if (v instanceof TextView) {
                CharSequence cs = ((TextView) v).getText();
                if (cs != null && cs.length() > 0) return cs.toString();
            }
            return "--";
        }
    }

    /**
     * 两条取值路径共同的前缀：pwr 与自采项（宿主没有）先在这里答，答不了返回 null，
     * 再由各自的宿主字段兜底（hw 读 TextView、island 拼 leftXxxValue）。
     */
    private static String ownText(String id) {
        if (Items.PWR.equals(id)) return Power.text();
        return selfValue(id);
    }

    /** 自采项（宿主没有的）；不是自采项返回 null。读的都是后台线程写好的缓存。 */
    private static String selfValue(String id) {
        switch (id) {
            case Items.GPUPCT:
                return Metrics.gpuPercent();
            case Items.CTEMP:
                return Metrics.cpuTemp();
            case Items.GTEMP:
                return Metrics.gpuTemp();
            default:
                return null;
        }
    }

    private static final class IslandSource implements Source {
        private final Object win;

        IslandSource(Object win) {
            this.win = win;
        }

        @Override
        public String value(String id, boolean leftSide) {
            String own = ownText(id);
            if (own != null) return own;
            // 灵动岛没有电量控件，用同一份自采数据兜底（该分支在本 ROM 从未触发，保持语义一致）
            if (Items.BATT.equals(id)) return Power.levelText();
            String cap;
            switch (id) {
                case Items.FPS:
                    cap = "Fps";
                    break;
                case Items.CPU:
                    cap = "Cpu";
                    break;
                case Items.GPU:
                    cap = "Gpu";
                    break;
                case Items.TEMP:
                    cap = "Temperature";
                    break;
                default:
                    return "--";
            }
            View v = (View) Refl.get(win, (leftSide ? "left" : "") + cap + "Value");
            if (v instanceof TextView) {
                CharSequence cs = ((TextView) v).getText();
                if (cs != null && cs.length() > 0) return cs.toString();
            }
            return "--";
        }
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            long t0 = SystemClock.uptimeMillis();
            try {
                // 被新 Bar 顶替了：这条 ticker 到此为止，不再 repost
                if (CURRENT != Bar.this) return;
                // 宿主把窗口关了（退游戏）：View 脱离 Window，收摊。
                // island 分支的 owner 不是 View（ownerView == null），这里没有自检，
                // 但该 ROM 上灵动岛从未被创建，接受这个已知边界。
                if (ownerView != null && !ownerView.isAttachedToWindow()) {
                    retire();
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastCfgAt > CFG_MS) {
                    lastCfgAt = now;
                    List<String> fresh = Items.read(ctx);
                    if (!fresh.equals(items)) {
                        items = fresh;
                        // 收缩项被从配置里删掉了就展开全部，别让条子空着
                        if (only != null && !items.contains(only)) {
                            only = null;
                            State.only(ctx, null);
                        }
                        rebuild();
                        clampIntoPanel();
                        Log.i(TAG, "items changed -> " + items);
                    }
                }
                if (pinned) keepPinned();
                for (Panel p : panels) hideNative(p);
                render();
            } catch (Throwable t) {
                Log.w(TAG, "tick failed", t);
            }
            long cost = SystemClock.uptimeMillis() - t0;
            if (cost > 16) Log.w(TAG, "tick slow: " + cost + "ms");
            MAIN.postDelayed(this, TICK_MS);
        }
    };

    /** 宿主窗口没了：停掉 ticker（不再 repost）和后台采样线程。 */
    private void retire() {
        CURRENT = null;
        Sampler.stop();
        Log.i(TAG, "hw retire");
    }

    /**
     * 把缓存值刷进格子。平铺遍历 Panel.cells，只读 volatile 缓存，不做任何 IO，
     * 值没变连 setText/measureText 都省掉。
     */
    private void render() {
        for (Panel p : panels) {
            for (Cell c : p.cells) {
                String text = format(c.id, source.value(c.id, p.grid));
                if (!text.contentEquals(c.view.getText())) {
                    c.view.setText(text);
                    ensureFits(c.cell);
                }
            }
        }
        dumpLayoutIfProbe();
    }

    /**
     * 显示前的整形。
     *
     * 1. FPS 去单位：宿主给的是 "60fps"，条子上只留数字。
     * 2. ℃ → "°C"：`℃`（U+2103）在 Roboto 里没有，会回退到 Noto CJK。回退字体不仅字形
     *    整体偏下，还会把这个 TextView 的 ascent 撑大 → 控件变高 → CENTER_VERTICAL 之下
     *    拉丁数字整体下沉 2px，和旁边的 "342MHz" 底边对不齐（实测 118 vs 116，℃ 本身 120）。
     *    换成两个拉丁字符 "°C" 后三者的基线完全一致。
     */
    private static String format(String id, String text) {
        if (text == null) return "--";
        if (Items.FPS.equals(id)) text = stripUnit(text, "fps");
        if (text.indexOf('℃') >= 0) text = text.replace("℃", "°C");
        return text;
    }

    /**
     * 诊断（`settings put system y700_mon_probe 1`）：连续打印几次各读数的屏幕 x，
     * 用来核对"读数变化时图标的 x 不动"。只在探针打开时跑，最多打 {@link #LAYOUT_DUMPS} 次，
     * 正常用不会有任何开销（一次 Settings 读 + 几个 getLocationOnScreen）。
     */
    private void dumpLayoutIfProbe() {
        if (layoutDumps >= LAYOUT_DUMPS) return;
        if (!Probe.isOn(ctx)) {
            layoutDumps = LAYOUT_DUMPS;      // 关着就直接放弃，别每拍读一次 Settings
            return;
        }
        layoutDumps++;
        StringBuilder sb = new StringBuilder("layout: ");
        int[] loc = new int[2];
        for (Panel p : panels) {
            for (Cell c : p.cells) {
                c.view.getLocationOnScreen(loc);
                sb.append(c.id).append('=').append(loc[0])
                        .append('/').append(c.view.getWidth())
                        .append('[').append(c.view.getText()).append("] ");
            }
        }
        Log.i(TAG, sb.toString());
    }

    /** 去掉尾部单位：stripUnit("60fps","fps") -> "60"；剥完为空或本来不是数字就原样返回。 */
    private static String stripUnit(String text, String unit) {
        if (text == null) return "--";
        String s = text.trim();
        if (s.length() <= unit.length()) return s;
        if (!s.regionMatches(true, s.length() - unit.length(), unit, 0, unit.length())) return s;
        String body = s.substring(0, s.length() - unit.length()).trim();
        if (body.isEmpty()) return s;
        // 只剥"纯数值 + 单位"的情况，别的（比如 "挂起"、"--"）原样留着
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if ((c < '0' || c > '9') && c != '.' && c != '-') return s;
        }
        return body;
    }

    // ---------------------------------------------------------------- 渲染

    private void fill(Panel p) {
        p.cells.clear();
        p.box.removeAllViews();
        List<List<String>> groups = groups();
        if (p.grid) {
            LinearLayout row = null;
            for (int i = 0; i < groups.size(); i++) {
                if (i % 2 == 0) row = newRow(p.box, true);
                addGroup(p, row, groups.get(i), true);
            }
        } else {
            LinearLayout row = newRow(p.box, false);
            for (List<String> g : groups) addGroup(p, row, g, false);
        }
    }

    /**
     * 相邻且同图标的项合成一组：一个图标后面跟几个读数。
     * 比如 cpu+ctemp 共用芯片图标 → `🔲 2.11GHz 36.8°C`，gpu+gtemp+gpupct 共用显卡图标
     * → `🎴 342MHz 35.2°C 11%`。这样默认的 10 项只画 6 个图标（time 不带图标）。
     */
    private List<List<String>> groups() {
        List<List<String>> out = new ArrayList<>();
        List<String> cur = null;
        String curKey = null;
        for (String id : visibleItems()) {
            String key = Icons.groupKey(id);
            if (cur == null || !key.equals(curKey)) {
                cur = new ArrayList<>();
                curKey = key;
                out.add(cur);
            }
            cur.add(id);
        }
        return out;
    }

    /**
     * 实际要显示的项：`only == null` 时是配置里的全部，否则只有被点中的那一项
     * （复刻宿主 onlyShowType 的"收成一个小条"）。
     */
    private List<String> visibleItems() {
        if (only == null) return items;
        // 按图标分组收缩：点 CPU 保留 cpu+ctemp、点 GPU 保留 gpu+gtemp+gpupct，
        // 其余项各自一组（groupKey 就是它自己）
        String key = Icons.groupKey(only);
        List<String> out = new ArrayList<>();
        for (String id : items) {
            if (Icons.groupKey(id).equals(key)) out.add(id);
        }
        if (out.isEmpty()) out.add(only);
        return out;
    }

    private LinearLayout newRow(LinearLayout box, boolean weighted) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(row, new LinearLayout.LayoutParams(
                weighted ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /**
     * 一组 = 「图标 + 一个或多个读数」，整条 bar 顺着排一行。
     *
     * 同一组里的读数共用左边那个图标，中间只留 6dp 间距，所以看起来是
     * 「芯片 2.11GHz 36.8°C」这样一簇，而不是每个数字都顶一个图标。
     * 建出来的每个 TextView 顺手记进 Panel.cells，render() 直接照着刷。
     *
     * 位置固定（2026-11-05 16:42）：每个读数都占一个**按最宽可能读数预留的槽**
     * （`TextView.setMinWidth(slotWidthPx)`），槽内左对齐，格子本身也是左对齐
     * （`Gravity.START`）。这样读数从 "9" 变成 "120"，只有槽里的空白变少，
     * 图标和后面每一项的 x 坐标都不动 —— 之前是 `Gravity.CENTER`，整组内容被
     * 重新居中，读数一变长图标就跟着左右挪。
     */
    private void addGroup(Panel p, LinearLayout row, List<String> ids, boolean weighted) {
        LinearLayout cell = new LinearLayout(ctx);
        cell.setOrientation(LinearLayout.HORIZONTAL);
        // 不能 CENTER：内容比格子窄时会被重新居中，图标位置就跟着读数长度漂
        cell.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);

        int iconW = 0;
        Drawable icon = Icons.forItem(ctx, ids.get(0));
        if (icon != null) {
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(icon);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams ilp =
                    new LinearLayout.LayoutParams(dp(iconDp), dp(iconDp));
            ilp.gravity = Gravity.CENTER_VERTICAL;
            ilp.rightMargin = dp(ICON_GAP_DP);
            cell.addView(iv, ilp);
            iconW = dp(iconDp) + dp(ICON_GAP_DP);
        }

        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            TextView value = new TextView(ctx);
            value.setTextColor(0xFFFFFFFF);
            value.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
            value.setTypeface(Typeface.DEFAULT_BOLD);
            // 槽内左对齐：读数短的时候留白落在右边，数字起点不动
            value.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            value.setIncludeFontPadding(false);
            value.setSingleLine(true);
            // 预留「该项最宽可能读数」的宽度；读数超预期时才由 ensureFits 兜底放宽
            value.setMinWidth(slotWidthPx(id));
            value.setText("--");
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) vlp.leftMargin = dp(VALUE_GAP_DP);
            cell.addView(value, vlp);
            p.cells.add(new Cell(value, cell, id));
        }

        LinearLayout.LayoutParams lp = weighted
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                : new LinearLayout.LayoutParams(iconW + cellWidthPx(ids),
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        if (!weighted) {
            lp.leftMargin = dp(GROUP_GAP_DP);
            lp.rightMargin = dp(GROUP_GAP_DP);
        }
        row.addView(cell, lp);
    }

    /**
     * 一组的固定宽度（px，不含图标）= 各读数槽位之和。
     *
     * 不用 wrap_content 是因为读数一变长变短，整条 bar 就会左右伸缩（这是之前的毛病）；
     * 也不用硬编码 dp 表，因为字号/字宽跟设备密度绑定，硬编码不是紧了就是松了。
     */
    private int cellWidthPx(List<String> ids) {
        int w = 0;
        for (int i = 0; i < ids.size(); i++) {
            w += slotWidthPx(ids.get(i));
            if (i > 0) w += dp(VALUE_GAP_DP);
        }
        return w + dp(1);       // 每组留 1dp 取整余量；不够时由 ensureFits 兜底放宽
    }

    /**
     * 单个读数预留的宽度：按「该项最宽可能读数」实测 +1dp 余量。
     * 每个读数各占一个自己的槽，读数变短时只有槽内留白变多，不会把邻居挤走。
     */
    private int slotWidthPx(String id) {
        return (int) Math.ceil(textPaint().measureText(sampleText(id))) + dp(1);
    }

    /**
     * {@link #textSp} 粗体的测量 Paint。按字号缓存：悬浮态与吸附态字不同，
     * 切换时重建一次，之后每次 fill 复用（不必每格 new TextView）。
     */
    private Paint textPaint() {
        if (textPaint == null || textPaintSp != textSp) {
            TextView probe = new TextView(ctx);
            probe.setIncludeFontPadding(false);
            probe.setTypeface(Typeface.DEFAULT_BOLD);
            probe.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
            textPaint = probe.getPaint();
            textPaintSp = textSp;
        }
        return textPaint;
    }

    /**
     * 每项可能出现的「最宽读数」，只用来算槽位宽度，不参与显示。
     *
     * 注意：这台机器的字体是**比例数字**，'4' 比 '3' 窄 8px（实测 cpu 按 "4.61GHz" 留的 121px
     * 装不下 "3.40GHz" 的 129px，把后面的 ctemp 挤了 8px）。所以数值项一律用最宽的 '8' 取上限，
     * 不能拿「某个真实读数」当样本 —— 否则某些读数一变长，后面的图标照样会被挤动。
     */
    private static String sampleText(String id) {
        switch (id) {
            case Items.FPS:
                return "888";
            case Items.CPU:
                return "8.88GHz";
            case Items.GPU:
                return "8888MHz";
            case Items.TEMP:
                // 机身温度到不了 100，用 5 字符的 "88.8°C" 覆盖 0~99.9°C 即可（0.2.3 从
                // "100.0°C" 收窄一档）。真到 100°C 以上时 ensureFits 会放宽，只增不减。
                return "88.8°C";
            case Items.GPUPCT:
                return "100%";
            case Items.CTEMP:
            case Items.GTEMP:
                return "88.8°C";
            case Items.PWR:
                // 0.2.4 起功耗只有 W 一种形态（"0.9W" / "6.2W" / "12.3W"）。
                // 0.2.7 定稿：按 5 字符的 "88.8W" 开槽，覆盖 0.0~99.9W —— 插电充电时
                // 电池侧功率可能上 10W+，这样永远不会被 ensureFits 撑宽（宁可平时留一格白）。
                // （0.2.5 曾试过 4 字符的 "9.9W" 省 19px，但 ≥10W 会让条子变宽，回退。）
                return "88.8W";
            case Items.BATT:
                // 宿主 batteryValueView 给的是纯数字（"87" / "100"），不带 %，
                // 所以按 "100" 开槽（0.2.3 从 "100%" 收窄）。
                return "100";
            case Items.TIME:
                return "88:88";
            default:
                return "--";
        }
    }

    /**
     * 一组内容比格子还宽时才放宽（只增不减），保证任何读数都不会被裁掉。
     *
     * 每个读数的实际占宽是 max(实测文本, 槽位宽)：TextView 是 WR_CONTENT + setMinWidth，
     * 文本短于槽时占的是槽位宽。只按文本累计会低估——一条读数超出槽、同组其它读数又
     * 明显短于槽时（比例数字下很常见，如 cpu "2.11GHz" 比 "8.88GHz" 样本窄 10+px），
     * Σ文本 ≤ 格子宽、Σmax(文本,槽) 已超，兜底不触发、末尾读数被裁出格子。
     *
     * 只处理「固定宽度」的格子：width 是 0（weighted 等分）或 -2（wrap_content）都不动，
     * 否则会把灵动岛网格的等分布局改写成绝对宽度（v0.1 的隐患，该分支此前从未触发）。
     *
     * 这里的取整余量必须与 {@link #cellWidthPx} 保持一致（都是 dp(1)）：0.2.3 把那边从
     * dp(2) 收到 dp(1) 时漏了这里，导致每格首帧都会"need 比 width 大 1dp"而悄悄长宽 2~3px，
     * 宽度变得依赖渲染历史（0.2.5 实测同一个游戏两次启动能差 9px）。
     */
    private void ensureFits(View cell) {
        ViewGroup.LayoutParams lp = cell.getLayoutParams();
        if (lp == null || lp.width <= 0) return;
        if (!(cell instanceof ViewGroup)) return;
        ViewGroup cg = (ViewGroup) cell;
        int need = iconWidth(cell) + dp(1);
        for (int i = 0; i < cg.getChildCount(); i++) {
            View c = cg.getChildAt(i);
            if (c instanceof TextView) {
                TextView tv = (TextView) c;
                int w = tv.getMinWidth();
                CharSequence cs = tv.getText();
                if (cs != null) {
                    w = Math.max(w, (int) Math.ceil(tv.getPaint().measureText(cs.toString())));
                }
                need += w;
            }
            ViewGroup.LayoutParams clp = c.getLayoutParams();
            if (clp instanceof ViewGroup.MarginLayoutParams) {
                need += ((ViewGroup.MarginLayoutParams) clp).leftMargin;
            }
        }
        if (need > lp.width) {
            lp.width = need;
            cell.setLayoutParams(lp);
        }
    }

    /** 格子里图标（含间距）占的宽度；没有图标就是 0。 */
    private static int iconWidth(View cell) {
        if (!(cell instanceof ViewGroup)) return 0;
        ViewGroup cg = (ViewGroup) cell;
        int w = 0;
        for (int i = 0; i < cg.getChildCount(); i++) {
            View c = cg.getChildAt(i);
            if (!(c instanceof ImageView)) continue;
            ViewGroup.LayoutParams clp = c.getLayoutParams();
            if (clp != null && clp.width > 0) w += clp.width;
            if (clp instanceof ViewGroup.MarginLayoutParams) {
                w += ((ViewGroup.MarginLayoutParams) clp).rightMargin;
            }
        }
        return w;
    }

    private int dp(int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }
}
