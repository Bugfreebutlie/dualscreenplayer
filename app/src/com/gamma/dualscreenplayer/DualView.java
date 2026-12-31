package com.gamma.dualscreenplayer;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 下屏（display 1）双屏模式（双源）视图（v1.91：自动隐藏的快捷播放条 + 六排宽松面板）。
 *
 * 看片时画面干净全屏；快捷条在「进入双屏 / 点一下画面 / 收起面板 / 点在面板按钮上」
 * 之后显示 3 秒再自动淡出（点一下画面随时唤出）。两排按钮：
 *
 *   第一排：[◉ 控 B/A ▸] [⏮] [-10s] [⏸] [+10s] [⏭] [☰ 面板]
 *   第二排：[↺ 从头] [倍速] [字幕 · 无文件/开/关]
 *
 * 顶上一条细进度线跟着当前作用屏；左边胶囊点一下切换按键控上屏 A / 下屏 B。
 * 快捷条与上方黑边重叠不压画面（16:9 画面按宽度等比显示后，下方本来就有黑边空间，
 * 显示快捷条时画面仍按完整宽度显示，只把上下黑边重新均分）。
 *
 * 完整面板（☰ 面板 / 手柄 MENU / START / 左摇杆按下）展开时快捷条自动隐藏，画面缩到上方，
 * 下方是宽松排列的六排：
 *
 *   ① 模式条：[◉ 控：下屏 B ▸] [片名] [▽ 收起]
 *   ② 进度卡：粗进度卡（点按 / 相对拖动；←→ ±10 秒；A = 播放/暂停）
 *   ③ 播放行：上一集 · -10s · 暂停/播放 · +10s · 下一集（五颗等宽键）
 *   ④ 滑条行：并排两张卡片「亮度」「音量」
 *   ⑤ 附加入口：↺ 从头 · 倍速 · 字幕 · ☰ 说明（与单屏控制台对齐）
 *   ⑥ 出口行：[⇄ 对调] [🔊 音源：上屏 A] [≡ 换片] [退出双屏（上屏继续）] [■ 停止]
 *
 * 面板有 12 秒无操作自动收起（拖动进度条/滑条期间不计时）；快捷条按住期间也不会淡出。
 *
 * 手柄：快捷条/面板收起时 A = 播放/暂停、←→ / L1·R1 = ±10s、↑↓ = 上/下一集、L2/R2 = 上/下一集、
 *       Y = 上下对调、X = 换下屏片、R3 = 切作用屏、MENU/START = 开面板；
 *       面板展开时方向键在面板里移落点、A 执行。
 */
public class DualView extends FrameLayout {

    public interface Listener {
        void onAudioCycle();

        /** 面板/快捷条播放控制：作用于当前「按键作用屏」（A 或 B，由宿主分发）。 */
        void onPanelPlayPause();

        void onPanelPrev();

        void onPanelNext();

        void onPanelSkip(int seconds);

        void onPanelSeek(int ms);

        /** 与单屏控制台对齐的 3 个入口：从头 / 倍速循环 / 外挂字幕开关键（同样按作用屏分发）。 */
        void onPanelRestart();
        void onPanelSpeedCycle();
        void onPanelSubtitleToggle();

        /** 面板里的「☰ 说明」：整页键位说明叠在画面上方（B 不停播）。 */
        void onHelp();

        /** 给下屏 B 换一部片（进选片列表）。 */
        void onPickB();

        /** 退出双屏：停下下屏 B，上屏 A 继续播，回到单屏控制台。 */
        void onExitDual();

        /** 停止双屏播放：A、B 都停，退回片单/首页。 */
        void onStopAll();

        /** 菜单展开/收起（画面区域尺寸变了，宿主需要让 B 重新算等比缩放）。 */
        void onPanelToggle(boolean open);

        /** 切换「按键作用屏」（上屏 A ↔ 下屏 B）。 */
        void onTargetToggle();

        /** 「⇄ 对调」按钮：上下两屏正在放的片子互换（和 L1 + R1 同一个动作）。 */
        void onSwapScreens();

        /** 面板里的亮度滑条：目标百分比 5..100。 */
        void onBrightnessSet(int pct);

        /** 面板里的「上屏 A 音量」滑条：目标百分比 0..100。 */
        void onVolumeTopSet(int pct);

        /** 面板里的「下屏 B 音量」滑条：目标百分比 0..100。 */
        void onVolumeBotSet(int pct);

        /** v2.00：后台播放开关（和单屏控制台同一份偏好）。 */
        void onBgPlayToggle();
    }

    private final Listener listener;
    private final FrameLayout videoWrap;
    private final LinearLayout panel;

    /* ---- 常驻快捷播放条（面板收起时显示） ---- */
    private LinearLayout quickWrap;
    private FrameLayout quickProgTrack;
    private View quickProgFill;
    private int quickPct = 0;
    private Button quickTargetBtn;
    private Button quickPrev;
    private Button quickBack10;
    private Button quickPlay;
    private Button quickFwd10;
    private Button quickNext;
    private Button quickMore;
    private Button quickRestart;
    private Button quickSpeed;
    private Button quickSub;

    /* ---- 完整面板（展开时显示） ---- */
    private Button targetBtn;
    private Button swapBtn;
    private Button audioView;
    private TextView battView;   // v1.96：面板模式条上的电量百分比
    private TextView battQuick;  // v1.96：快捷条第二排的电量百分比
    private Button collapseBtn;
    private Button pickBtn;
    private Button exitDualBtn;
    private Button stopBtn;
    private Button restartBtn;
    private Button speedBtn;
    private Button bgBtn;
    private Button subBtn;
    private Button helpBtn;
    /** 画面左上角常显的「按键作用屏」胶囊：全屏看片时也能一眼看到、点一下就能切。 */
    private Button chipBtn;
    /** 切换瞬间在画面上方闪一下的大字提示，1.3 秒后自己淡出。 */
    private TextView banner;
    private Runnable bannerTask;

    private static final int CHROME_MS = 3000;
    /** 快捷播放条：初始 / 点屏后显示多久自动淡出隐藏。 */
    private static final int QUICK_MS = 3000;
    private static final int PANEL_IDLE_MS = 12000;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable chromeTask;
    private Runnable panelTask;
    private Runnable chipTask;
    private Runnable quickTask;
    /** 快捷条隐藏时的第一下点击只负责唤出：这一次手势整个吃掉，不传给下面的按钮。 */
    private boolean consumeTouch;
    /** 手指正按在快捷条上：按住期间不自动淡出。 */
    private boolean quickPressed;

    private TextView titleView;
    private SeekCard seekCard;
    private Button playBtn;
    private Button prevBtn;
    private Button back10;
    private Button fwd10;
    private Button nextBtn;
    private GadgetSlider brightSlider;
    private GadgetSlider volTopSlider;
    private GadgetSlider volBotSlider;
    private boolean gadgetDrag;
    private boolean dragging;
    private boolean panelOpen;
    private long duration = 1;

    private static final float SCALE = 960f / 522f;
    private static final int RING = Theme.ACCENT;

    private static final class Nav {
        static final int K_BTN = 0;
        static final int K_SEEK = 1;
        static final int K_BRIGHT = 2;
        static final int K_VOL = 3;
        static final int K_VOL_B = 4;

        final View v;
        final int fill;
        final float radiusDp;
        final int kind;

        Nav(View v, int fill, float radiusDp, int kind) {
            this.v = v;
            this.fill = fill;
            this.radiusDp = radiusDp;
            this.kind = kind;
        }
    }

    private final java.util.List<java.util.List<Nav>> rows = new java.util.ArrayList<>();
    private int navRow = -1;
    private int navCol = 0;
    private int transportRow = 2;
    private int transportCol = 2;
    /** 当前作用屏是不是下屏 B（只用来给模式条按钮上色）。 */
    private boolean targetB = true;

    public DualView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setBackgroundColor(0xFF000000);
        // 点画面只用来唤出/收起快捷条（不再把点击传给 TextureView 去暂停）
        setClickable(true);
        // v2.04：不接焦点，免得按键一来整屏被系统默认焦点高亮（12% 白）刷亮
        setFocusable(false);
        setFocusableInTouchMode(false);
        setDefaultFocusHighlightEnabled(false);

        LinearLayout content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        addView(content, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // 画面区：面板收起时占满「除快捷条以外」的全部高度
        videoWrap = new FrameLayout(c);
        videoWrap.setBackgroundColor(0xFF000000);
        content.addView(videoWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        quickWrap = buildQuickBar();
        content.addView(quickWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        panel = buildControls();
        panel.setVisibility(GONE);
        content.addView(panel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 「按键作用屏」胶囊：永远贴在画面左上角，全屏看片时也在（露几秒后淡出）
        chipBtn = new Button(c);
        chipBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, dpf(12));
        chipBtn.setSingleLine(true);
        chipBtn.setGravity(Gravity.CENTER);
        chipBtn.setFocusable(false);
        chipBtn.setFocusableInTouchMode(false);
        chipBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onTargetToggle(); }
        });
        chipBtn.setAlpha(0f);
        chipBtn.setVisibility(INVISIBLE);
        LayoutParams clp = new LayoutParams(dp(180), dp(38), Gravity.TOP | Gravity.START);
        clp.setMargins(dp(12), dp(10), 0, 0);
        addView(chipBtn, clp);

        // 提示条：字号 14dp、宽度封顶 460dp、放在胶囊下面一行
        banner = new TextView(c);
        banner.setTextSize(TypedValue.COMPLEX_UNIT_PX, dpf(14));
        banner.setTextColor(Theme.TXT);
        banner.setGravity(Gravity.CENTER);
        banner.setAlpha(0f);
        banner.setVisibility(INVISIBLE);
        banner.setSingleLine(true);
        banner.setEllipsize(TextUtils.TruncateAt.END);
        banner.setMaxWidth(dp(460));
        banner.setPadding(dp(16), dp(9), dp(16), dp(9));
        banner.setBackground(Ui.round(Theme.BANNER_BG, Theme.ACCENT, dp(2.2f), dp(14)));
        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        blp.setMargins(dp(12), dp(54), 0, 0);
        addView(banner, blp);

        setTarget(true);
    }

    /* ================= 快捷播放条 ================= */

    private LinearLayout buildQuickBar() {
        LinearLayout wrap = new LinearLayout(getContext());
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(0xFF141D2B);

        // 顶部 3dp 细进度线
        quickProgTrack = new FrameLayout(getContext());
        quickProgTrack.setBackgroundColor(0xFF2A3A52);
        quickProgFill = new View(getContext());
        quickProgFill.setBackgroundColor(Theme.ACCENT);
        quickProgTrack.addView(quickProgFill, new FrameLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT));
        wrap.addView(quickProgTrack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(6), dp(10), dp(7));
        wrap.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        quickTargetBtn = btn(L.t("◉ 控 B ▸"), 11.5f, Theme.DUAL_BTN, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onTargetToggle(); }
        });
        row.addView(quickTargetBtn, lpW(1.05f, 0, 3));

        quickPrev = btn("⏮", 19, Ui.BTN_SOFT, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelPrev(); }
        });
        row.addView(quickPrev, lpW(1f, 3, 3));

        quickBack10 = btn("-10s", 14, Ui.BTN_SOFT, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelSkip(-10); }
        });
        row.addView(quickBack10, lpW(1f, 3, 3));

        quickPlay = btn("⏸", 20, Ui.BTN_PRIMARY, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelPlayPause(); }
        });
        row.addView(quickPlay, lpW(1f, 3, 3));

        quickFwd10 = btn("+10s", 14, Ui.BTN_SOFT, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelSkip(10); }
        });
        row.addView(quickFwd10, lpW(1f, 3, 3));

        quickNext = btn("⏭", 19, Ui.BTN_SOFT, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelNext(); }
        });
        row.addView(quickNext, lpW(1f, 3, 3));

        quickMore = btn(L.t("☰ 面板"), 11.5f, Ui.BTN, 18f, new OnClickListener() {
            public void onClick(View v) { setPanelOpen(true); }
        });
        row.addView(quickMore, lpW(0.95f, 3, 0));

        // 第二排：与单屏控制台对齐的「从头 / 倍速 / 字幕」
        LinearLayout row2 = new LinearLayout(getContext());
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2.setPadding(dp(10), 0, dp(10), dp(7));
        wrap.addView(row2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        quickRestart = btn(L.t("↺ 从头"), 12.5f, Ui.BTN_SOFT, 16f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelRestart(); }
        });
        row2.addView(quickRestart, lpW(1f, 0, 4));

        quickSpeed = btn(L.t("1.0× 倍速"), 12.5f, Ui.BTN_SOFT, 16f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelSpeedCycle(); }
        });
        row2.addView(quickSpeed, lpW(1f, 4, 4));

        quickSub = btn(L.t("字幕 · 无文件"), 12.5f, Ui.BTN_SOFT, 16f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelSubtitleToggle(); }
        });
        row2.addView(quickSub, lpW(1f, 4, 0));

        // v1.96：快捷条第二排最右常显电量百分比（面板收起时也看得见）
        battQuick = new TextView(getContext());
        battQuick.setTextColor(Theme.TXT_SUB);
        battQuick.setTextSize(TypedValue.COMPLEX_UNIT_PX, dpf(11.5f));
        battQuick.setSingleLine(true);
        battQuick.setGravity(Gravity.CENTER);
        battQuick.setText(Batt.text(getContext()));
        row2.addView(battQuick, lpW(0.68f, 6, 0));

        return wrap;
    }

    private void setQuickProgress(int pct) {
        quickPct = Math.max(0, Math.min(1000, pct));
        applyQuickProgress();
    }

    private void applyQuickProgress() {
        if (quickProgTrack == null || quickProgFill == null) return;
        int w = quickProgTrack.getWidth();
        if (w <= 0) return;
        ViewGroup.LayoutParams lp = quickProgFill.getLayoutParams();
        int nw = (int) (w * quickPct / 1000f);
        if (lp.width == nw) return;
        lp.width = Math.max(0, nw);
        quickProgFill.setLayoutParams(lp);
    }

    public void attachVideo(View video) {
        if (video == null || video.getParent() == videoWrap) return;
        videoWrap.removeAllViews();
        videoWrap.addView(video, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setPanelOpen(false);
    }

    public boolean isVideoAttached(View v) {
        return v != null && v.getParent() == videoWrap;
    }

    public void detachVideo() {
        if (videoWrap != null) videoWrap.removeAllViews();
    }

    public boolean isPanelOpen() { return panelOpen; }

    public void setPanelOpen(boolean open) {
        panelOpen = open;
        panel.setVisibility(open ? VISIBLE : GONE);
        android.util.Log.i("DualPlayer", "dual panel " + (open ? "open" : "close"));
        if (open) {
            hideQuickNow();
            ui.removeCallbacks(chromeTask);
            hideChipNow();
            navRow = transportRow;
            navCol = transportCol;
            paintNav();
            schedulePanelHide();
            panel.post(new Runnable() {
                public void run() {
                    if (panel == null) return;
                    int[] pb = new int[2];
                    panel.getLocationOnScreen(pb);
                    android.util.Log.i("DualPlayer", "dual panel top=" + pb[1]
                            + " h=" + panel.getHeight() + " rootH=" + getHeight());
                }
            });
        } else {
            ui.removeCallbacks(panelTask);
            navRow = -1;
            paintNav();
            // 面板收起：先露出快捷条，过几秒自动淡出回全屏（点屏幕可再唤出）
            showQuickBriefly(QUICK_MS);
            showChrome();
        }
        if (listener != null) listener.onPanelToggle(open);
    }

    public void togglePanel() {
        setPanelOpen(!panelOpen);
    }

    /** 全屏时短暂露出左上角「按键作用屏」胶囊，3 秒后淡出——看片时画面是干净的。 */
    public void showChrome() {
        showChipBriefly(CHROME_MS);
    }

    private void showChipBriefly(long ms) {
        if (chipBtn == null) return;
        ui.removeCallbacks(chipTask);
        chipBtn.animate().cancel();
        chipBtn.setVisibility(VISIBLE);
        chipBtn.animate().alpha(1f).setDuration(150).start();
        chipTask = new Runnable() {
            public void run() {
                if (chipBtn == null) return;
                chipBtn.animate().alpha(0f).setDuration(260).withEndAction(new Runnable() {
                    public void run() {
                        if (chipBtn != null) chipBtn.setVisibility(INVISIBLE);
                    }
                }).start();
            }
        };
        ui.postDelayed(chipTask, ms);
    }

    private void hideChipNow() {
        if (chipBtn == null) return;
        ui.removeCallbacks(chipTask);
        chipBtn.animate().cancel();
        chipBtn.setAlpha(0f);
        chipBtn.setVisibility(INVISIBLE);
    }

    /** 快捷条：暂时显示（刚进双屏 / 点屏幕 / 面板收起后），几秒后自动淡出隐藏成干净全屏。 */
    private void showQuickBriefly(long ms) {
        if (quickWrap == null || panelOpen) return;
        ui.removeCallbacks(quickTask);
        quickWrap.animate().cancel();
        quickWrap.setVisibility(VISIBLE);
        quickWrap.setAlpha(1f);
        quickTask = new Runnable() {
            public void run() {
                if (quickWrap == null || panelOpen) return;
                if (quickPressed) {            // 还按在快捷条上：松手后重新计时，不中途消失
                    ui.postDelayed(this, 300);
                    return;
                }
                quickWrap.animate().alpha(0f).setDuration(240).withEndAction(new Runnable() {
                    public void run() {
                        if (quickWrap != null && !panelOpen) quickWrap.setVisibility(GONE);
                    }
                }).start();
            }
        };
        ui.postDelayed(quickTask, ms);
    }

    private void hideQuickNow() {
        if (quickWrap == null) return;
        ui.removeCallbacks(quickTask);
        quickWrap.animate().cancel();
        quickWrap.setAlpha(1f);
        quickWrap.setVisibility(GONE);
    }

    public void onUserInput() {
        if (panelOpen) {
            schedulePanelHide();
        } else {
            showQuickBriefly(QUICK_MS);
            showChrome();
        }
    }

    public void keepPanel() {
        if (panelOpen) schedulePanelHide();
    }

    private void schedulePanelHide() {
        ui.removeCallbacks(panelTask);
        panelTask = new Runnable() {
            public void run() {
                if (!panelOpen) return;
                if (dragging || gadgetDrag) { schedulePanelHide(); return; }
                setPanelOpen(false);
            }
        };
        ui.postDelayed(panelTask, PANEL_IDLE_MS);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        return true;   // 消费画面上的点击，保证 DOWN/UP 都回到 dispatchTouchEvent
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            boolean quickHidden = !panelOpen && (quickWrap == null
                    || quickWrap.getVisibility() != VISIBLE || quickWrap.getAlpha() < 0.3f);
            if (quickHidden && !touchesChip(ev)) {
                // 快捷条隐藏时的第一下点击只负责唤出：等这一次手势走完再显示，
                // 否则按钮瞬间出现在手指下面，抬手那一下会误触暂停/换集。
                consumeTouch = true;
                quickPressed = false;
                ui.post(new Runnable() {
                    public void run() {
                        if (panelOpen || quickWrap == null) return;
                        showQuickBriefly(QUICK_MS);
                        showChrome();
                    }
                });
                return true;
            }
            consumeTouch = false;
            quickPressed = !panelOpen && hitQuick(ev);
            onUserInput();
        } else if (consumeTouch) {
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) consumeTouch = false;
            return true;
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            quickPressed = false;
            // 手指离开后再重新计时：按住/拖动快捷条或进度条期间不会半路淡出
            if (panelOpen) schedulePanelHide();
            else showQuickBriefly(QUICK_MS);
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        // 退出双屏后被移出窗口：把还在排队的自动收起/淡出/提示任务全部掐掉
        ui.removeCallbacksAndMessages(null);
        if (quickWrap != null) quickWrap.animate().cancel();
        if (banner != null) banner.animate().cancel();
        if (chipBtn != null) chipBtn.animate().cancel();
    }

    /** 手指是不是落在快捷条上（按住时不自动淡出）。 */
    private boolean hitQuick(MotionEvent ev) {
        if (quickWrap == null || quickWrap.getVisibility() != VISIBLE) return false;
        return ev.getX() >= quickWrap.getLeft() && ev.getX() <= quickWrap.getRight()
                && ev.getY() >= quickWrap.getTop() && ev.getY() <= quickWrap.getBottom();
    }

    /** 左上角「按键作用屏」胶囊正在显示时，点它要让它正常收到（切作用屏）。 */
    private boolean touchesChip(MotionEvent ev) {
        if (chipBtn == null || chipBtn.getVisibility() != VISIBLE || chipBtn.getAlpha() < 0.3f) return false;
        float x = ev.getX(), y = ev.getY();
        return x >= chipBtn.getLeft() - dp(6) && x <= chipBtn.getRight() + dp(6)
                && y >= chipBtn.getTop() - dp(6) && y <= chipBtn.getBottom() + dp(6);
    }

    /** 只更新「按键作用屏」的显示（不动画、不弹提示）：快捷条胶囊 + 左上胶囊 + 面板模式条同步。 */
    public void setTarget(boolean isB) {
        targetB = isB;
        String t = isB ? L.t("◉ 按键作用：下屏 B") : L.t("◉ 按键作用：上屏 A");
        int fg = isB ? Theme.GREEN_LT : Theme.DUAL_BLUE_TXT;
        int bg = isB ? Theme.GREEN_A : Theme.CARD_SEL_A;
        int line = isB ? Theme.GREEN : Theme.BLUE;
        if (chipBtn != null) {
            chipBtn.setText(t + " ▸");
            chipBtn.setTextColor(fg);
            chipBtn.setBackground(Ui.press(bg, line, dp(2f), dp(22)));
            chipBtn.setBackgroundTintList(null);
        }
        if (quickTargetBtn != null) {
            quickTargetBtn.setText(isB ? L.t("◉ 控 B ▸") : L.t("◉ 控 A ▸"));
            quickTargetBtn.setTextColor(fg);
            quickTargetBtn.setBackground(Ui.press(bg, line, dp(1.6f), dp(18)));
            quickTargetBtn.setBackgroundTintList(null);
        }
        if (targetBtn != null) {
            targetBtn.setText(isB ? L.t("◉ 控：下屏 B ▸") : L.t("◉ 控：上屏 A ▸"));
            targetBtn.setTextColor(fg);
            targetBtn.setBackground(Ui.press(bg, line, dp(2f), dp(18)));
            targetBtn.setBackgroundTintList(null);
        }
    }

    /** 闪一行提示（「这一下动的是哪块屏」用它说清楚，比 Toast 醒目且不挡画面太久）。 */
    public void showBanner(String text, long ms) {
        if (banner == null) return;
        banner.setText(text);
        hideChipNow();
        banner.animate().cancel();
        banner.setVisibility(VISIBLE);
        banner.setAlpha(0f);
        banner.animate().alpha(1f).setDuration(100).start();
        ui.removeCallbacks(bannerTask);
        bannerTask = new Runnable() {
            public void run() {
                if (banner == null) return;
                banner.animate().alpha(0f).setDuration(260).withEndAction(new Runnable() {
                    public void run() {
                        if (banner != null) banner.setVisibility(INVISIBLE);
                        if (!panelOpen) showChipBriefly(1800);
                    }
                }).start();
            }
        };
        ui.postDelayed(bannerTask, ms);
    }

    public void flashTarget(boolean isB) {
        setTarget(isB);
        if (chipBtn != null) {
            chipBtn.animate().cancel();
            chipBtn.setScaleX(1f);
            chipBtn.setScaleY(1f);
            chipBtn.animate().scaleX(1.09f).scaleY(1.09f).setDuration(110)
                    .withEndAction(new Runnable() {
                        public void run() {
                            if (chipBtn != null)
                                chipBtn.animate().scaleX(1f).scaleY(1f).setDuration(170).start();
                        }
                    }).start();
        }
        showBanner(isB ? L.t("按键现在控：下屏 B") : L.t("按键现在控：上屏 A"), 1300);
    }

    /* ================= 完整面板 ================= */

    private LinearLayout buildControls() {
        LinearLayout bar = new LinearLayout(getContext());
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Ui.BAR);
        bar.setPadding(dp(14), dp(8), dp(14), dp(10));

        // ---- ① 模式条：控哪块屏 | 片名 | 收起 ----
        LinearLayout head = new LinearLayout(getContext());
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        targetBtn = btn(L.t("◉ 控：下屏 B ▸"), 12f, Theme.DUAL_BTN, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onTargetToggle(); }
        });
        targetBtn.setTextColor(Theme.GREEN_LT);
        head.addView(targetBtn, lpW(1.15f, 0, 6));

        titleView = new TextView(getContext());
        titleView.setTextColor(Theme.TXT);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_PX, dpf(13.5f));
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titleView.setGravity(Gravity.CENTER_VERTICAL);
        titleView.setPadding(dp(4), 0, dp(4), 0);
        head.addView(titleView, lpW(2.1f, 0, 0));

        // v1.96：副屏常显电量百分比（面板模式条）
        battView = new TextView(getContext());
        battView.setTextColor(Theme.TXT_SUB);
        battView.setTextSize(TypedValue.COMPLEX_UNIT_PX, dpf(11.5f));
        battView.setSingleLine(true);
        battView.setGravity(Gravity.CENTER);
        battView.setText(Batt.text(getContext()));
        head.addView(battView, lpW(0.55f, 6, 6));

        collapseBtn = btn(L.t("▽ 收起"), 12.5f, Ui.BTN, 18f, new OnClickListener() {
            public void onClick(View v) { setPanelOpen(false); }
        });
        head.addView(collapseBtn, lpW(0.66f, 6, 0));

        // ---- ② 进度卡 ----
        seekCard = new SeekCard(getContext(), SCALE);
        seekCard.setListener(new SeekCard.Listener() {
            public void onSeekMove(int progress) {
                if (duration <= 0) return;
                seekCard.setTimes((long) progress * duration / 1000L, duration);
            }

            public void onSeekStart() {
                dragging = true;
            }

            public void onSeekEnd(int progress) {
                dragging = false;
                if (duration <= 0) return;
                if (listener != null) listener.onPanelSeek((int) ((long) progress * duration / 1000L));
            }
        });
        LinearLayout.LayoutParams skLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        skLp.topMargin = dp(6);
        bar.addView(seekCard, skLp);

        // ---- ③ 播放行：五颗等宽键 ----
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        rowLp.topMargin = dp(6);
        bar.addView(row, rowLp);

        prevBtn = btn("⏮", 20, Ui.BTN_SOFT, 22f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelPrev(); }
        });
        row.addView(prevBtn, lpW(1f, 4, 4));
        back10 = btn("-10s", 15, Ui.BTN_SOFT, 22f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelSkip(-10); }
        });
        row.addView(back10, lpW(1f, 4, 4));
        playBtn = btn("⏸", 22, Ui.BTN_PRIMARY, 22f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelPlayPause(); }
        });
        row.addView(playBtn, lpW(1f, 4, 4));
        fwd10 = btn("+10s", 15, Ui.BTN_SOFT, 22f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelSkip(10); }
        });
        row.addView(fwd10, lpW(1f, 4, 4));
        nextBtn = btn("⏭", 20, Ui.BTN_SOFT, 22f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelNext(); }
        });
        row.addView(nextBtn, lpW(1f, 4, 4));

        // ---- ④ 滑条行：亮度 / 音量 ----
        LinearLayout gadgetRow = new LinearLayout(getContext());
        gadgetRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        gLp.topMargin = dp(8);
        bar.addView(gadgetRow, gLp);

        brightSlider = new GadgetSlider(getContext(), SCALE, L.t("亮度"), 5, 100, 5);
        brightSlider.setValue(60);
        brightSlider.setListener(new GadgetSlider.Listener() {
            public void onValueChanged(GadgetSlider s, int value) {
                if (listener != null) listener.onBrightnessSet(value);
            }

            public void onDragState(GadgetSlider s, boolean dragging) {
                gadgetDrag = dragging;
                schedulePanelHide();
            }
        });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        bLp.rightMargin = dp(4);
        gadgetRow.addView(brightSlider, bLp);

        // v1.97：上屏 A / 下屏 B 音量分开两条，各自只改对应那一路的 App 增益
        volTopSlider = new GadgetSlider(getContext(), SCALE, L.t("音量·上屏 A"), 0, 100, 1);   // v2.00：1% 步进
        volTopSlider.setValue(100);
        volTopSlider.setListener(new GadgetSlider.Listener() {
            public void onValueChanged(GadgetSlider s, int value) {
                if (listener != null) listener.onVolumeTopSet(value);
            }

            public void onDragState(GadgetSlider s, boolean dragging) {
                gadgetDrag = dragging;
                schedulePanelHide();
            }
        });
        LinearLayout.LayoutParams vtLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        vtLp.leftMargin = dp(4);
        vtLp.rightMargin = dp(4);
        gadgetRow.addView(volTopSlider, vtLp);

        volBotSlider = new GadgetSlider(getContext(), SCALE, L.t("音量·下屏 B"), 0, 100, 1);   // v2.00：1% 步进
        volBotSlider.setValue(100);
        volBotSlider.setListener(new GadgetSlider.Listener() {
            public void onValueChanged(GadgetSlider s, int value) {
                if (listener != null) listener.onVolumeBotSet(value);
            }

            public void onDragState(GadgetSlider s, boolean dragging) {
                gadgetDrag = dragging;
                schedulePanelHide();
            }
        });
        LinearLayout.LayoutParams vbLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        vbLp.leftMargin = dp(4);
        gadgetRow.addView(volBotSlider, vbLp);

        // ---- ⑤ 附加入口（与单屏控制台对齐）：从头 / 倍速 / 字幕 ----
        LinearLayout extra = new LinearLayout(getContext());
        extra.setOrientation(LinearLayout.HORIZONTAL);
        extra.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams extraLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        extraLp.topMargin = dp(8);
        bar.addView(extra, extraLp);

        restartBtn = btn(L.t("↺ 从头"), 12.5f, Ui.BTN_SOFT, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelRestart(); }
        });
        extra.addView(restartBtn, lpW(1f, 0, 5));

        speedBtn = btn(L.t("1.0× 倍速"), 12.5f, Ui.BTN_SOFT, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelSpeedCycle(); }
        });
        extra.addView(speedBtn, lpW(1f, 0, 5));

        subBtn = btn(L.t("字幕 · 无文件"), 12.5f, Ui.BTN_SOFT, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPanelSubtitleToggle(); }
        });
        extra.addView(subBtn, lpW(1f, 0, 5));

        bgBtn = btn(L.t("后台播放·关"), 12.5f, Ui.BTN_SOFT, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onBgPlayToggle(); }
        });
        extra.addView(bgBtn, lpW(1.12f, 0, 5));

        helpBtn = btn(L.t("☰ 说明"), 12.5f, Ui.BTN_SOFT, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onHelp(); }
        });
        extra.addView(helpBtn, lpW(0.82f, 0, 0));

        // ---- ⑥ 出口行：对调 / 音源 / 换片 / 退出双屏 / 停止 ----
        LinearLayout foot = new LinearLayout(getContext());
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        footLp.topMargin = dp(8);
        bar.addView(foot, footLp);

        swapBtn = btn(L.t("⇄ 对调"), 12.5f, Ui.BTN, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onSwapScreens(); }
        });
        foot.addView(swapBtn, lpW(0.72f, 0, 5));

        audioView = btn(L.t("🔊 音源：上屏 A"), 11.5f, Ui.BTN, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onAudioCycle(); }
        });
        foot.addView(audioView, lpW(1.12f, 0, 5));

        pickBtn = btn(L.t("≡ 换片"), 12.5f, Theme.BTN_TEAL, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onPickB(); }
        });
        foot.addView(pickBtn, lpW(0.9f, 0, 5));

        exitDualBtn = btn(L.t("退出双屏（上屏继续）"), 12f, Ui.BTN_PRIMARY, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onExitDual(); }
        });
        foot.addView(exitDualBtn, lpW(1.25f, 0, 5));

        stopBtn = btn(L.t("■ 停止"), 12.5f, Ui.BTN_DANGER, 18f, new OnClickListener() {
            public void onClick(View v) { if (listener != null) listener.onStopAll(); }
        });
        foot.addView(stopBtn, lpW(0.82f, 0, 0));

        buildNavRows();
        titleView.setText(L.t("下屏 B"));
        return bar;
    }

    private java.util.List<Nav> newRow() {
        java.util.List<Nav> r = new java.util.ArrayList<Nav>();
        rows.add(r);
        return r;
    }

    /** 每行上次停留的列：换行回来时落回原处（播放行默认中间那颗），不跳最左。 */
    private int[] lastCol = new int[0];

    private void buildNavRows() {
        rows.clear();
        java.util.List<Nav> rTop = newRow();
        rTop.add(new Nav(targetBtn, Theme.DUAL_BTN, 18f, Nav.K_BTN));
        rTop.add(new Nav(collapseBtn, Ui.BTN, 18f, Nav.K_BTN));
        java.util.List<Nav> rSeek = newRow();
        rSeek.add(new Nav(seekCard, 0, 10f, Nav.K_SEEK));
        java.util.List<Nav> rTrans = newRow();
        rTrans.add(new Nav(prevBtn, Ui.BTN_SOFT, 22f, Nav.K_BTN));
        rTrans.add(new Nav(back10, Ui.BTN_SOFT, 22f, Nav.K_BTN));
        rTrans.add(new Nav(playBtn, Ui.BTN_PRIMARY, 22f, Nav.K_BTN));
        rTrans.add(new Nav(fwd10, Ui.BTN_SOFT, 22f, Nav.K_BTN));
        rTrans.add(new Nav(nextBtn, Ui.BTN_SOFT, 22f, Nav.K_BTN));
        transportRow = rows.size() - 1;
        transportCol = 2;
        java.util.List<Nav> rB = newRow();
        rB.add(new Nav(brightSlider, 0, 10f, Nav.K_BRIGHT));
        java.util.List<Nav> rT = newRow();
        rT.add(new Nav(volTopSlider, 0, 10f, Nav.K_VOL));
        java.util.List<Nav> rV = newRow();
        rV.add(new Nav(volBotSlider, 0, 10f, Nav.K_VOL_B));
        java.util.List<Nav> rExtra = newRow();
        rExtra.add(new Nav(restartBtn, Ui.BTN_SOFT, 18f, Nav.K_BTN));
        rExtra.add(new Nav(speedBtn, Ui.BTN_SOFT, 18f, Nav.K_BTN));
        rExtra.add(new Nav(subBtn, Ui.BTN_SOFT, 18f, Nav.K_BTN));
        rExtra.add(new Nav(bgBtn, Ui.BTN_SOFT, 18f, Nav.K_BTN));
        rExtra.add(new Nav(helpBtn, Ui.BTN_SOFT, 18f, Nav.K_BTN));
        java.util.List<Nav> rFoot = newRow();
        rFoot.add(new Nav(swapBtn, Ui.BTN, 18f, Nav.K_BTN));
        rFoot.add(new Nav(audioView, Ui.BTN, 18f, Nav.K_BTN));
        rFoot.add(new Nav(pickBtn, Theme.BTN_TEAL, 18f, Nav.K_BTN));
        rFoot.add(new Nav(exitDualBtn, Ui.BTN_PRIMARY, 18f, Nav.K_BTN));
        rFoot.add(new Nav(stopBtn, Ui.BTN_DANGER, 18f, Nav.K_BTN));
        lastCol = new int[rows.size()];
        if (rows.size() > 2) lastCol[2] = 2;   // 播放行默认落中间那颗
    }

    /** 落点在进度卡上时，左右微调 10 秒。 */
    private void nudge(int seconds) {
        if (listener == null) return;
        long pos = (long) seekCard.getProgress() * duration / 1000L;
        long t = pos + seconds * 1000L;
        if (t < 0) t = 0;
        if (t > duration) t = duration;
        listener.onPanelSeek((int) t);
        seekCard.setProgress(duration <= 0 ? 0 : (int) (t * 1000 / duration));
        seekCard.setTimes(t, duration);
    }

    /** 面板开着时的手柄导航：上下换行、左右换控件、A 执行落点。 */
    public boolean nav(int keyCode) {
        if (!panelOpen || navRow < 0 || rows.isEmpty()) return false;
        int r = Math.max(0, Math.min(navRow, rows.size() - 1));
        java.util.List<Nav> row = rows.get(r);
        if (row.isEmpty()) return false;
        Nav cur = row.get(Math.max(0, Math.min(navCol, row.size() - 1)));

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: {
                int n = (r - 1 + rows.size()) % rows.size();   // 首尾回滚
                if (n == r) return true;
                if (navRow >= 0 && navRow < lastCol.length) lastCol[navRow] = Math.min(navCol, row.size() - 1);
                navRow = n;
                int want = n < lastCol.length ? lastCol[n] : 0;
                navCol = Math.max(0, Math.min(want, rows.get(n).size() - 1));
                paintNav();
                schedulePanelHide();
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                int n = (r + 1) % rows.size();                 // 首尾回滚
                if (n == r) return true;
                if (navRow >= 0 && navRow < lastCol.length) lastCol[navRow] = Math.min(navCol, row.size() - 1);
                navRow = n;
                int want = n < lastCol.length ? lastCol[n] : 0;
                navCol = Math.max(0, Math.min(want, rows.get(n).size() - 1));
                paintNav();
                schedulePanelHide();
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (cur.kind == Nav.K_SEEK) { nudge(-10); schedulePanelHide(); return true; }
                if (cur.kind == Nav.K_BRIGHT || cur.kind == Nav.K_VOL || cur.kind == Nav.K_VOL_B) {
                    slide(cur, -1); return true;
                }
                navCol = (navCol - 1 + row.size()) % row.size();
                paintNav();
                schedulePanelHide();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (cur.kind == Nav.K_SEEK) { nudge(10); schedulePanelHide(); return true; }
                if (cur.kind == Nav.K_BRIGHT || cur.kind == Nav.K_VOL || cur.kind == Nav.K_VOL_B) {
                    slide(cur, 1); return true;
                }
                navCol = (navCol + 1) % row.size();
                paintNav();
                schedulePanelHide();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (cur.kind == Nav.K_SEEK) {
                    if (listener != null) listener.onPanelPlayPause();
                    return true;
                }
                if (cur.kind == Nav.K_BRIGHT || cur.kind == Nav.K_VOL || cur.kind == Nav.K_VOL_B) {
                    return true;
                }
                schedulePanelHide();
                return cur.v.performClick();
        }
        return false;
    }

    private void slide(Nav cur, int dir) {
        if (!(cur.v instanceof GadgetSlider)) return;
        ((GadgetSlider) cur.v).step(dir);
        schedulePanelHide();
    }

    /** 画焦点环：落点上的控件加亮蓝描边，其余恢复。 */
    private void paintNav() {
        for (int i = 0; i < rows.size(); i++) {
            java.util.List<Nav> row = rows.get(i);
            for (int j = 0; j < row.size(); j++) {
                Nav n = row.get(j);
                boolean on = i == navRow && j == navCol;
                if (n.v instanceof GadgetSlider) {
                    ((GadgetSlider) n.v).setFocusRing(on);
                    continue;
                }
                if (n.kind == Nav.K_SEEK && n.v instanceof SeekCard) {
                    ((SeekCard) n.v).setFocused(on);
                    continue;
                }
                if (!(n.v instanceof Button)) continue;
                Button b = (Button) n.v;
                if (b == targetBtn) {
                    int bg = targetB ? Theme.GREEN_A : Theme.CARD_SEL_A;
                    int line = on ? RING : (targetB ? Theme.GREEN : Theme.BLUE);
                    b.setBackground(Ui.press(bg, line, dp(on ? 2.6f : 2f), dp(18)));
                    b.setBackgroundTintList(null);
                    continue;
                }
                // v2.06：只有落点那颗用功能色，其它没选中的统一中性暗底
                b.setBackground(on
                        ? Ui.press(n.fill, RING, dp(2.6f), dp(n.radiusDp))
                        : Ui.pressFocus(getContext(), 0xFF243247, n.radiusDp));
                b.setBackgroundTintList(null);
            }
        }
    }

    /* ================= 外部更新 ================= */

    public void setTitle(String t) {
        if (titleView != null) titleView.setText(t);
    }

    /** 面板/全屏上的临时状态（出错、超时等）：当作顶部临时提示条闪几秒。 */
    public void setState(String t) {
        if (t == null || t.length() == 0) return;
        showBanner(t, 2600);
    }

    public void setAudio(String s) {
        if (audioView != null) audioView.setText(L.t("🔊 音源：") + s);
    }

    /** v1.96：刷新两处电量百分比（面板模式条 + 快捷条第二排）。 */
    public void refreshBattery() {
        String t = Batt.text(getContext());
        if (battView != null && !t.equals(battView.getText().toString())) battView.setText(t);
        if (battQuick != null && !t.equals(battQuick.getText().toString())) battQuick.setText(t);
    }

    public void setGadgetValues(int brightPct, int volTopPct, int volBotPct) {
        int b = Math.max(5, Math.min(100, brightPct));
        int vt = Math.max(0, Math.min(100, volTopPct));
        int vb = Math.max(0, Math.min(100, volBotPct));
        if (!gadgetDrag) {
            if (brightSlider != null) brightSlider.setValue(b);
            if (volTopSlider != null) volTopSlider.setValue(vt);
            if (volBotSlider != null) volBotSlider.setValue(vb);
        }
    }

    /** 倍速按钮文字（与单屏控制台一致：1.0× 倍速 / 1.25× 倍速 …）。 */
    public void setSpeedLabel(float v) {
        String t = Math.abs(v - Math.round(v)) < 0.01f
                ? String.valueOf((int) Math.round(v)) : String.valueOf(v);
        String label = t + L.t("× 倍速");
        if (speedBtn != null) speedBtn.setText(label);
        if (quickSpeed != null) quickSpeed.setText(label);
    }

    /** v2.00：后台播放开关按钮文字（开 / 关）。 */
    public void setBgPlay(boolean on) {
        if (bgBtn != null) bgBtn.setText(on ? L.t("后台播放·开") : L.t("后台播放·关"));
    }

    /** 字幕按钮状态（与单屏控制台一致）：无文件 / 开 / 关。 */
    public void setSubtitleState(boolean has, boolean on) {
        String label = !has ? L.t("字幕 · 无文件") : (on ? L.t("字幕 · 开") : L.t("字幕 · 关"));
        if (subBtn != null) subBtn.setText(label);
        if (quickSub != null) quickSub.setText(label);
    }

    public void setPlaying(boolean playing) {
        if (playBtn != null) playBtn.setText(playing ? "⏸" : "▶");
        if (quickPlay != null) quickPlay.setText(playing ? "⏸" : "▶");
    }

    public void setBInfo(long dur) {
        duration = Math.max(1, dur);
        if (seekCard != null) {
            seekCard.setProgress(0);
            seekCard.setTimes(0, duration);
        }
        setQuickProgress(0);
    }

    public void setProgress(long pos) {
        if (duration <= 0) return;
        int p = (int) (pos * 1000 / duration);
        if (p < 0) p = 0;
        if (p > 1000) p = 1000;
        setQuickProgress(p);
        if (seekCard == null || dragging || seekCard.isTracking()) return;
        seekCard.setProgress(p);
        seekCard.setTimes(pos, duration);
    }

    private Button btn(String text, float sp, int fill, float radiusDp, OnClickListener l) {
        Button b = new Button(getContext());
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, dpf(sp));
        b.setTextColor(Ui.TXT);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        Ui.button(b, fill, radiusDp);
        b.setBackground(Ui.pressFocus(getContext(), fill, radiusDp));
        b.setFocusable(false);
        b.setFocusableInTouchMode(false);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams lpW(float weight, float leftDp, float rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(leftDp), 0, dp(rightDp), 0);
        return lp;
    }

    private int dp(float v) {
        return (int) (v * SCALE + 0.5f);
    }

    private float dpf(float v) {
        return v * SCALE;
    }
}
