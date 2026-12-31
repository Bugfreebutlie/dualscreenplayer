package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 下屏（1280x960 ≈ 697x522dp）单屏播放控制台（v1.82 精细化）。
 *
 * 自上而下五段，和双源面板（DualView）共用同一套「控制台语法」：
 *   ① 正在看什么：整张圆角信息卡（封面 + 状态 / 第 k/N 集标签 + 片名 + 下一集）
 *   ② 看到哪了：粗进度卡（点按跳转 / 相对拖动；←→ ±10 秒）
 *   ③ 怎么放：五颗大键（上一集 · -10s · 暂停/播放 · +10s · 下一集），图标自绘、带小字说明
 *   ④ 画面与声音：并排两张「亮度」「音量」滑条卡
 *   ⑤ 附加入口：▶ 双屏同放（下屏放第二部） + ☰ 键位说明（儿童模式隐藏）
 *   ⑥ 出口：▶ 返回播放（上屏继续）· ■ 停止 · ✕ 退出软件（两段确认）
 *
 * 注意：双屏入口写成「▶ 双屏同放…」，前面不再用特殊符号（旧版 ◫ 在小雕字体里显示成乱码）；
 * 播放/暂停也不再依赖系统彩色 emoji 字形，而是 Canvas 自绘图标，两机一致。
 *
 * 导航：物理键只送 display 0，下屏控件拿不到系统焦点，所以自己维护「落点」：
 *   ↑↓ 换排（首尾回滚）、←→ 行内换控件（进度卡上 ±10 秒、滑条卡上 ±5%）、A 执行落点。
 */
public class ControlView extends LinearLayout {

    public interface Listener {
        void onPlayPause();

        void onSeekTo(int ms);

        void onSkip(int seconds);

        void onPrev();

        void onNext();

        /** 回片单继续浏览，上屏不断片。 */
        void onExit();

        /** 停止播放（回到片单/首页）。 */
        void onStopPlay();

        /** 彻底退出软件（两段确认后才会回调）。 */
        void onQuitApp();

        /** 进入双屏模式：下屏也放一部（第二部）。 */
        void onEnterDual();

        /** 打开「键位与操作说明」整页。 */
        void onHelp();

        /** 亮度滑条：目标百分比 5..100。 */
        void onBrightnessSet(int pct);

        /** 上屏 A 音量滑条：目标百分比 0..100（只改 A 那一路 App 增益）。 */
        void onVolumeTopSet(int pct);

        /** 下屏 B 音量滑条：目标百分比 0..100（只改 B 那一路 App 增益）。 */
        void onVolumeBotSet(int pct);

        /** 倍速按钮：在 0.75× / 1.0× / 1.25× / 1.5× / 2.0× 之间切换（v1.88）。 */
        void onSpeedCycle();

        /** 字幕按钮：开/关当前集的外挂字幕（v1.88）。 */
        void onSubtitleToggle();

        /** 从头重播当前这一集（v1.88）。v1.96 改名：原 onRestart 与 Activity 生命周期撞名，会触发 SuperNotCalledException。 */
        void onRestartPlay();

        /** v2.00：后台播放开关（开 = 退到后台继续出声；关 = 退后台自动暂停，回来接着放）。 */
        void onBgPlayToggle();
    }

    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private LinearLayout headerCard;
    private TextView battView;
    private TextView tagView;
    private TextView epView;
    private TextView titleView;
    private TextView stateView;
    private TextView capView;
    private PosterThumb poster;
    private SeekCard seekCard;
    private LinearLayout buttonsRow;
    private LinearLayout gadgetRow;
    private LinearLayout dualRow;
    private LinearLayout bottomRow;
    private TileBtn prevBtn;
    private TileBtn back10;
    private TileBtn playBtn;
    private TileBtn fwd10;
    private TileBtn nextBtn;
    private TileBtn dualBtn;
    private TileBtn helpBtn;
    private TileBtn speedBtn;      // v1.88 倍速
    private TileBtn subBtn;        // v1.88 外挂字幕开关
    private TileBtn restartBtn;    // v1.88 从头播放
    private TileBtn bgBtn;         // v2.00 后台播放开关
    private TileBtn exitBtn;
    private TileBtn stopBtn;
    private TileBtn quitBtn;
    private GadgetSlider brightSlider;
    /** v1.97：上屏 A / 下屏 B 分开两条音量滑条（各自 MediaPlayer 独立增益）。 */
    private GadgetSlider volTopSlider;
    private GadgetSlider volBotSlider;

    private boolean playing = false;
    private String stateText = L.t("正在播放");
    private String nextTitle = "";
    /** v1.88：续播提示（如「已从 12:34 继续」），显示在状态行最前面。 */
    private String resumeNote = "";
    private boolean dragging;
    private long duration = 1;
    /** 儿童模式：隐藏退出/双屏/说明等入口，孩子只能在「播放键 + 滑条 + 返回选集 / 停止」里活动。 */
    private boolean kidMode;
    /** 手指正在拖某条滑条时，别用外部刷新把进度抢回去。 */
    private boolean gadgetDrag;

    // 退出软件的两段确认
    private boolean quitArmed;
    private Runnable quitDisarm;

    // ---- 手柄落点导航 ----
    private static final int RING = Theme.ACCENT;
    private static final int QUIT_STROKE = 0xFFC25A68;

    private static final class Nav {
        static final int K_BTN = 0;
        static final int K_SEEK = 1;
        static final int K_BRIGHT = 2;
        static final int K_VOL = 3;
        static final int K_VOL_B = 4;

        final View v;
        final int kind;

        Nav(View v, int kind) {
            this.v = v;
            this.kind = kind;
        }
    }

    private final java.util.List<java.util.List<Nav>> rows = new java.util.ArrayList<>();
    private final java.util.List<Nav> rowSeek = new java.util.ArrayList<>();
    private final java.util.List<Nav> rowBtns = new java.util.ArrayList<>();
    private final java.util.List<Nav> rowBright = new java.util.ArrayList<>();
    private final java.util.List<Nav> rowVol = new java.util.ArrayList<>();
    private final java.util.List<Nav> rowVolB = new java.util.ArrayList<>();
    private final java.util.List<Nav> rowDual = new java.util.ArrayList<>();
    private final java.util.List<Nav> rowExit = new java.util.ArrayList<>();
    private int navRow = -1;
    private int navCol = 0;
    /** 每行上次停留的列：上/下换行时回到那一行自己的落点（五键行默认回播放键），不会莫名其妙跳到最左。 */
    private int[] lastCol = new int[0];

    public ControlView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setOrientation(VERTICAL);
        setBackgroundColor(Ui.BG);
        setPadding(dp(24), dp(14), dp(24), dp(12));
        build();
        applyMetrics();
    }

    private void build() {
        // ---- ① 正在看什么：整张圆角信息卡 ----
        headerCard = new LinearLayout(getContext());
        headerCard.setOrientation(HORIZONTAL);
        headerCard.setGravity(Gravity.CENTER_VERTICAL);
        headerCard.setBackground(Ui.round(0xFF25344C, 0xFF3A4F6E, dpf(1.2f), dpf(18)));
        headerCard.setPadding(dp(10), dp(9), dp(12), dp(9));
        addView(headerCard, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(98)));

        poster = new PosterThumb(getContext());
        LayoutParams pLp = new LayoutParams(dp(138), dp(78));
        pLp.rightMargin = dp(12);
        headerCard.addView(poster, pLp);

        LinearLayout infoCol = new LinearLayout(getContext());
        infoCol.setOrientation(VERTICAL);
        infoCol.setGravity(Gravity.CENTER_VERTICAL);
        headerCard.addView(infoCol, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        LinearLayout pillRow = new LinearLayout(getContext());
        pillRow.setOrientation(HORIZONTAL);
        pillRow.setGravity(Gravity.CENTER_VERTICAL);
        infoCol.addView(pillRow, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        tagView = new TextView(getContext());
        tagView.setText(L.t("正在播放 · 上屏 A"));
        tagView.setTextColor(Theme.ACCENT_SUB);
        ts(tagView, 11f);
        tagView.setGravity(Gravity.CENTER);
        tagView.setBackground(Ui.round(Theme.TAG_BG, dp(10)));
        tagView.setPadding(dp(10), dp(3), dp(10), dp(3));
        pillRow.addView(tagView, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        epView = new TextView(getContext());
        epView.setTextColor(Theme.ACCENT_TXT);
        ts(epView, 10.5f);
        epView.setGravity(Gravity.CENTER);
        epView.setBackground(Ui.round(0xFF2B425E, dp(10)));
        epView.setPadding(dp(9), dp(3), dp(9), dp(3));
        epView.setVisibility(GONE);
        LayoutParams epLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        epLp.leftMargin = dp(6);
        pillRow.addView(epView, epLp);

        // v1.96：副屏常显电量百分比（信息卡状态行最右）
        View battSp = new View(getContext());
        pillRow.addView(battSp, new LayoutParams(0, 1, 1f));
        battView = new TextView(getContext());
        battView.setTextColor(Theme.TXT_SUB);
        ts(battView, 10.5f);
        battView.setGravity(Gravity.CENTER);
        battView.setBackground(Ui.round(0xFF2B425E, dp(10)));
        battView.setPadding(dp(9), dp(3), dp(9), dp(3));
        battView.setText(Batt.text(getContext()));
        pillRow.addView(battView, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        titleView = new TextView(getContext());
        titleView.setTextColor(Theme.TXT);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ts(titleView, 18f);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LayoutParams tLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(5);
        infoCol.addView(titleView, tLp);

        stateView = new TextView(getContext());
        stateView.setTextColor(Theme.TXT_SUB);
        ts(stateView, 12f);
        stateView.setSingleLine(true);
        stateView.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams sLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(3);
        infoCol.addView(stateView, sLp);

        // ---- ② 看到哪了：圆角进度卡 ----
        seekCard = new SeekCard(getContext(), SCALE);
        seekCard.setListener(new SeekCard.Listener() {
            public void onSeekMove(int progress) {
                if (duration <= 0) return;
                long t = (long) progress * duration / 1000L;
                seekCard.setTimes(t, duration);
            }

            public void onSeekStart() {
                dragging = true;
            }

            public void onSeekEnd(int progress) {
                dragging = false;
                if (duration <= 0) return;
                if (listener != null) listener.onSeekTo((int) ((long) progress * duration / 1000L));
            }
        });
        LayoutParams seekLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        seekLp.topMargin = dp(10);
        addView(seekCard, seekLp);

        // ---- ③ 怎么放：五颗大键（自绘图标 + 小字说明）----
        buttonsRow = new LinearLayout(getContext());
        buttonsRow.setOrientation(HORIZONTAL);
        buttonsRow.setGravity(Gravity.CENTER);
        LayoutParams rowLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(68));
        rowLp.topMargin = dp(10);
        addView(buttonsRow, rowLp);

        prevBtn = makeTile(TileBtn.ICON_PREV, "", L.t("上一集"), 15f, Ui.BTN_SOFT, 0xFF3C516E, 16f,
                new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onPrev();
                    }
                });
        buttonsRow.addView(prevBtn, weightLp(1f, 5, 5));

        back10 = makeTile(TileBtn.ICON_NONE, "-10s", L.t("快退"), 15f, Ui.BTN_SOFT, 0xFF3C516E, 16f,
                new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onSkip(-10);
                    }
                });
        buttonsRow.addView(back10, weightLp(1f, 5, 5));

        playBtn = makeTile(TileBtn.ICON_PLAY, "", L.t("播放"), 16f, Ui.BTN_PRIMARY, Theme.BLUE_STROKE, 16f,
                new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onPlayPause();
                    }
                });
        buttonsRow.addView(playBtn, weightLp(1f, 5, 5));

        fwd10 = makeTile(TileBtn.ICON_NONE, "+10s", L.t("快进"), 15f, Ui.BTN_SOFT, 0xFF3C516E, 16f,
                new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onSkip(10);
                    }
                });
        buttonsRow.addView(fwd10, weightLp(1f, 5, 5));

        nextBtn = makeTile(TileBtn.ICON_NEXT, "", L.t("下一集"), 15f, Ui.BTN_SOFT, 0xFF3C516E, 16f,
                new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onNext();
                    }
                });
        buttonsRow.addView(nextBtn, weightLp(1f, 5, 5));

        // ---- ④ 画面与声音 ----
        capView = new TextView(getContext());
        capView.setText(L.t("画面与声音"));
        capView.setTextColor(Theme.TXT_DIM);
        ts(capView, 10.5f);
        capView.setLetterSpacing(0.08f);
        capView.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams capLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16));
        capLp.topMargin = dp(8);
        addView(capView, capLp);

        gadgetRow = new LinearLayout(getContext());
        gadgetRow.setOrientation(HORIZONTAL);
        LayoutParams blockLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(72));
        blockLp.topMargin = dp(4);
        addView(gadgetRow, blockLp);

        brightSlider = new GadgetSlider(getContext(), SCALE, L.t("亮度"), 5, 100, 5);
        brightSlider.setValue(60);
        brightSlider.setListener(new GadgetSlider.Listener() {
            public void onValueChanged(GadgetSlider s, int value) {
                if (listener != null) listener.onBrightnessSet(value);
            }

            public void onDragState(GadgetSlider s, boolean dragging) {
                gadgetDrag = dragging;
            }
        });
        LayoutParams bLp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        bLp.rightMargin = dp(4);
        gadgetRow.addView(brightSlider, bLp);

        // v1.97：上屏 / 下屏音量分开两条，互不影响；机身音量键管系统总音量
        volTopSlider = new GadgetSlider(getContext(), SCALE, L.t("音量·上屏 A"), 0, 100, 1);   // v2.00：1% 步进
        volTopSlider.setValue(100);
        volTopSlider.setListener(new GadgetSlider.Listener() {
            public void onValueChanged(GadgetSlider s, int value) {
                if (listener != null) listener.onVolumeTopSet(value);
            }

            public void onDragState(GadgetSlider s, boolean dragging) {
                gadgetDrag = dragging;
            }
        });
        LayoutParams vtLp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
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
            }
        });
        LayoutParams vbLp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        vbLp.leftMargin = dp(4);
        gadgetRow.addView(volBotSlider, vbLp);

        // 弹性空白：把底部两排按钮稳稳压在屏幕下沿，页面永远不溢出
        addView(new View(getContext()), new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- ⑤ 附加入口（v1.88 起 5 颗）：从头 / 倍速 / 字幕 / 双屏同放 / 键位说明（儿童模式整行隐藏）----
        dualRow = new LinearLayout(getContext());
        dualRow.setOrientation(HORIZONTAL);
        LayoutParams dualLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        dualLp.topMargin = dp(6);
        addView(dualRow, dualLp);

        restartBtn = makeTile(TileBtn.ICON_NONE, L.t("↺ 从头"), "", 12.5f,
                Ui.BTN_SOFT, 0xFF3C516E, 16f, new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onRestartPlay();
                    }
                });
        dualRow.addView(restartBtn, weightLp(1.0f, 0, 5));

        speedBtn = makeTile(TileBtn.ICON_NONE, L.t("1.0× 倍速"), "", 12.5f,
                Ui.BTN_SOFT, 0xFF3C516E, 16f, new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onSpeedCycle();
                    }
                });
        dualRow.addView(speedBtn, weightLp(1.08f, 5, 5));

        subBtn = makeTile(TileBtn.ICON_NONE, L.t("字幕 关"), "", 12.5f,
                Ui.BTN_SOFT, 0xFF3C516E, 16f, new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onSubtitleToggle();
                    }
                });
        dualRow.addView(subBtn, weightLp(0.98f, 5, 5));

        dualBtn = makeTile(TileBtn.ICON_NONE, L.t("▶ 双屏同放"), "", 12.5f,
                Theme.BTN_TEAL, 0xFF5C8FA8, 16f, new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onEnterDual();
                    }
                });
        dualRow.addView(dualBtn, weightLp(1.32f, 5, 5));

        bgBtn = makeTile(TileBtn.ICON_NONE, L.t("后台播放·关"), "", 12.5f,
                Ui.BTN_SOFT, 0xFF3C516E, 16f, new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onBgPlayToggle();
                    }
                });
        dualRow.addView(bgBtn, weightLp(1.16f, 5, 5));

        helpBtn = makeTile(TileBtn.ICON_NONE, L.t("☰ 说明"), "", 12f,
                Ui.BTN_SOFT, 0xFF3C516E, 16f, new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onHelp();
                    }
                });
        dualRow.addView(helpBtn, weightLp(0.86f, 5, 0));

        // ---- ⑥ 出口：返回播放 / 停止 / 退出软件 ----
        bottomRow = new LinearLayout(getContext());
        bottomRow.setOrientation(HORIZONTAL);
        LayoutParams exitLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        exitLp.topMargin = dp(8);
        addView(bottomRow, exitLp);

        exitBtn = makeTile(TileBtn.ICON_NONE, L.t("▶ 返回播放（上屏继续）"), "", 15f,
                Ui.BTN_PRIMARY, Theme.BLUE_STROKE, 16f, new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onExit();
                    }
                });
        bottomRow.addView(exitBtn, weightLp(1.8f, 0, 5));

        stopBtn = makeTile(TileBtn.ICON_NONE, L.t("■ 停止"), "", 13.5f,
                Ui.BTN_DANGER, Theme.DANGER_STROKE, 16f, new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onStopPlay();
                    }
                });
        bottomRow.addView(stopBtn, weightLp(0.8f, 5, 5));

        quitBtn = makeTile(TileBtn.ICON_NONE, L.t("✕ 退出软件"), "", 13f,
                Theme.QUIT, QUIT_STROKE, 16f, new OnClickListener() {
                    public void onClick(View v) {
                        onQuitTap();
                    }
                });
        bottomRow.addView(quitBtn, weightLp(0.82f, 5, 0));

        rowDy();
    }

    /** 退出软件：按一下进入待确认，3.4 秒内再按一下才真正退出（防误触）。 */
    private void onQuitTap() {
        if (quitArmed) {
            quitArmed = false;
            if (quitDisarm != null) ui.removeCallbacks(quitDisarm);
            quitBtn.setLabel(L.t("✕ 退出软件"), "");
            quitBtn.setTextColor(0xFFFFFFFF);
            if (listener != null) listener.onQuitApp();
            return;
        }
        quitArmed = true;
        quitBtn.setLabel(L.t("再按一次 · 确认退出"), "");
        quitBtn.setTextColor(Theme.DANGER_TXT_LT3);
        Toast.makeText(getContext(), L.t("再按一下彻底退出软件（3 秒内有效）"), Toast.LENGTH_SHORT).show();
        android.util.Log.i("DualPlayer", "quit button armed");
        quitDisarm = new Runnable() {
            public void run() {
                if (!quitArmed) return;
                quitArmed = false;
                quitBtn.setLabel(L.t("✕ 退出软件"), "");
                quitBtn.setTextColor(0xFFFFFFFF);
            }
        };
        ui.postDelayed(quitDisarm, 3400);
    }

    /** 按屏幕从上到下的顺序登记落点行。 */
    private void rowDy() {
        rows.clear();
        rowSeek.clear();
        rowBtns.clear();
        rowBright.clear();
        rowVol.clear();
        rowVolB.clear();
        rowDual.clear();
        rowExit.clear();

        rowSeek.add(new Nav(seekCard, Nav.K_SEEK));
        // 儿童模式也给完整一排：上一集 / -10s / 暂停 / +10s / 下一集（都在当前儿童片单内）
        rowBtns.add(new Nav(prevBtn, Nav.K_BTN));
        rowBtns.add(new Nav(back10, Nav.K_BTN));
        rowBtns.add(new Nav(playBtn, Nav.K_BTN));
        rowBtns.add(new Nav(fwd10, Nav.K_BTN));
        rowBtns.add(new Nav(nextBtn, Nav.K_BTN));
        // 三张滑条卡在同一视觉行里，但作为三个逻辑落点：↑↓ 逐个换，←→ 调当前那条
        rowBright.add(new Nav(brightSlider, Nav.K_BRIGHT));
        rowVol.add(new Nav(volTopSlider, Nav.K_VOL));
        rowVolB.add(new Nav(volBotSlider, Nav.K_VOL_B));
        if (!kidMode && dualBtn != null) {
            rowDual.add(new Nav(restartBtn, Nav.K_BTN));
            rowDual.add(new Nav(speedBtn, Nav.K_BTN));
            rowDual.add(new Nav(subBtn, Nav.K_BTN));
            rowDual.add(new Nav(dualBtn, Nav.K_BTN));
            if (bgBtn != null) rowDual.add(new Nav(bgBtn, Nav.K_BTN));
            rowDual.add(new Nav(helpBtn, Nav.K_BTN));
        }
        rowExit.add(new Nav(exitBtn, Nav.K_BTN));
        rowExit.add(new Nav(stopBtn, Nav.K_BTN));
        if (!kidMode && quitBtn != null) rowExit.add(new Nav(quitBtn, Nav.K_BTN));

        rows.add(rowSeek);
        rows.add(rowBtns);
        rows.add(rowBright);
        rows.add(rowVol);
        rows.add(rowVolB);
        if (!rowDual.isEmpty()) rows.add(rowDual);
        rows.add(rowExit);
        lastCol = new int[Math.max(1, rows.size())];
        if (rows.size() > 1) lastCol[1] = 2;   // 五键行默认回播放键
        // 原来双源入口行的下标 4 现在是下屏音量行；最后一个附加行改为按实际位置落最左
        if (!rowDual.isEmpty()) lastCol[rows.size() - 2] = 0;
    }

    private void applyMetrics() {
        float top = kidMode ? 16 : 14;
        float bottom = kidMode ? 14 : 12;
        setPadding(dp(24), dp(top), dp(24), dp(bottom));
        setLp(headerCard, kidMode ? 106 : 98, 0);
        setLp(seekCard, kidMode ? 60 : 56, kidMode ? 12 : 10);
        setLp(buttonsRow, kidMode ? 74 : 68, kidMode ? 12 : 10);
        setLp(capView, kidMode ? 18 : 16, kidMode ? 10 : 8);
        setLp(gadgetRow, kidMode ? 82 : 72, 4);
        setLp(dualRow, 42, 6);
        setLp(bottomRow, kidMode ? 58 : 54, kidMode ? 10 : 8);
    }

    private void setLp(View v, float hDp, float topMarginDp) {
        if (v == null) return;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null) return;
        lp.height = dp(hDp);
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) lp).topMargin = dp(topMarginDp);
        }
        v.setLayoutParams(lp);
    }

    /**
     * 儿童模式控制台：保留「上一集 / ±10s / 暂停 / 下一集」+ 两张滑条卡 +「返回选集 / 停止」；
     * 隐藏退出软件 / 双屏 / 键位说明，并把行高、间距放大一点，看起来不挤。
     */
    public void setKidMode(boolean on) {
        if (kidMode == on) return;
        kidMode = on;
        if (dualRow != null) dualRow.setVisibility(on ? GONE : VISIBLE);
        if (quitBtn != null) quitBtn.setVisibility(on ? GONE : VISIBLE);
        if (exitBtn != null) exitBtn.setLabel(on ? L.t("☰ 返回选集（继续播）") : L.t("▶ 返回播放（上屏继续）"), "");
        if (capView != null) capView.setText(on ? L.t("亮度与音量") : L.t("画面与声音"));
        applyMetrics();
        navRow = -1;
        navCol = 0;
        rowDy();
        focusDefault();
    }

    /**
     * 控制台的手柄导航：↑↓ 换行（首尾回滚）、←→ 行内换控件（进度条行上是 ±10 秒）、A 执行落点。
     * 返回 true = 这个键被控制台吃掉了。
     */
    public boolean nav(int keyCode) {
        if (navRow < 0) focusDefault();
        if (rows.isEmpty()) return false;
        int r = Math.max(0, Math.min(navRow, rows.size() - 1));
        java.util.List<Nav> row = rows.get(r);
        if (row.isEmpty()) return false;
        navRow = r;
        if (navCol >= row.size()) navCol = row.size() - 1;
        Nav cur = row.get(Math.max(0, navCol));

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                int dir = keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
                int n = (r + dir + rows.size()) % rows.size();   // 首尾回滚
                if (n == r) {
                    paintNav();
                    return true;
                }
                if (navRow >= 0 && navRow < lastCol.length) lastCol[navRow] = navCol;
                navRow = n;
                int want = n < lastCol.length ? lastCol[n] : 0;
                navCol = Math.max(0, Math.min(want, rows.get(n).size() - 1));
                paintNav();
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (cur.kind == Nav.K_SEEK) { nudge(-10); return true; }
                if (cur.kind == Nav.K_BRIGHT || cur.kind == Nav.K_VOL || cur.kind == Nav.K_VOL_B) {
                    slide(cur, -1); return true;
                }
                navCol = (navCol - 1 + row.size()) % row.size();
                paintNav();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (cur.kind == Nav.K_SEEK) { nudge(10); return true; }
                if (cur.kind == Nav.K_BRIGHT || cur.kind == Nav.K_VOL || cur.kind == Nav.K_VOL_B) {
                    slide(cur, 1); return true;
                }
                navCol = (navCol + 1) % row.size();
                paintNav();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (cur.kind == Nav.K_SEEK) {
                    if (listener != null) listener.onPlayPause();
                    return true;
                }
                if (cur.kind == Nav.K_BRIGHT || cur.kind == Nav.K_VOL || cur.kind == Nav.K_VOL_B) {
                    return true;        // 滑条行：A 不起作用，用 ←→ 调值（防误触）
                }
                cur.v.performClick();
                return true;
        }
        return false;
    }

    /** 落点在进度卡上时，左右微调 10 秒。 */
    private void nudge(int seconds) {
        if (listener == null) return;
        long pos = (long) seekCard.getProgress() * duration / 1000L;
        long t = pos + seconds * 1000L;
        if (t < 0) t = 0;
        if (t > duration) t = duration;
        listener.onSeekTo((int) t);
        seekCard.setProgress(duration <= 0 ? 0 : (int) (t * 1000 / duration));
        seekCard.setTimes(t, duration);
    }

    /** 画落点高亮：当前落点加亮蓝描边，其余恢复。 */
    private void paintNav() {
        for (int i = 0; i < rows.size(); i++) {
            java.util.List<Nav> row = rows.get(i);
            for (int j = 0; j < row.size(); j++) {
                Nav n = row.get(j);
                boolean on = i == navRow && j == navCol;
                if (n.v instanceof GadgetSlider) {
                    ((GadgetSlider) n.v).setFocusRing(on);
                } else if (n.v instanceof SeekCard) {
                    ((SeekCard) n.v).setFocused(on);
                } else if (n.v instanceof TileBtn) {
                    ((TileBtn) n.v).setFocused(on);
                }
            }
        }
    }

    private LayoutParams weightLp(float weight, float leftDp, float rightDp) {
        LayoutParams lp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(leftDp), 0, dp(rightDp), 0);
        return lp;
    }

    private TileBtn makeTile(int icon, String text, String sub, float sp, int fill, int stroke,
                             float radiusDp, OnClickListener l) {
        TileBtn b = new TileBtn(getContext());
        b.icon = icon;
        b.text = text == null ? "" : text;
        b.sub = sub == null ? "" : sub;
        b.mainSp = sp;
        b.fill = fill;
        b.stroke = stroke;
        b.radiusDp = radiusDp;
        b.setOnClickListener(l);
        return b;
    }

    private void slide(Nav cur, int dir) {
        if (!(cur.v instanceof GadgetSlider)) return;
        ((GadgetSlider) cur.v).step(dir);
    }

    /** 外部状态变化时同步三条滑条卡片（亮度 5..100，上屏/下屏音量 0..100）。 */
    /** v2.00：后台播放开关按钮文字（开 / 关）。 */
    public void setBgPlay(boolean on) {
        if (bgBtn != null) bgBtn.setLabel(on ? L.t("后台播放·开") : L.t("后台播放·关"), "");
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
    public void refreshBattery() {
        if (battView == null) return;
        String t = Batt.text(getContext());
        if (!t.equals(battView.getText().toString())) battView.setText(t);
    }

    private static final float SCALE = 960f / 522f;

    private int dp(float v) {
        return (int) (v * SCALE + 0.5f);
    }

    private float dpf(float v) {
        return v * SCALE;
    }

    private void ts(TextView v, float sp) {
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp * SCALE);
    }

    /**
     * 手柄还是触摸操作后，焦点会掉到没人管的地方；这里把焦点落到「播放/暂停」上，
     * 这样一进控制台按 A 就是播放暂停，方向键再往上下走。
     */
    public void focusDefault() {
        if (playBtn == null) return;
        if (navRow >= 0) return;
        navRow = 1;          // 播放键那一排
        navCol = 2;          // 「暂停/播放」
        paintNav();
    }

    /** 界面重建时把落点也复位（进控制台默认落在播放/暂停）。 */
    public void resetNav() {
        navRow = -1;
        navCol = 0;
        focusDefault();
    }

    /** 顶部标签临时改文案（比如儿童模式的「第 k / N 集」）；传 null 恢复默认。 */
    public void setNotice(String text) {
        if (tagView == null) return;
        if (text == null || text.length() == 0) {
            tagView.setText(L.t("正在播放 · 上屏 A"));
            tagView.setBackground(Ui.round(Theme.TAG_BG, dp(10)));
            tagView.setTextColor(Theme.ACCENT_SUB);
        } else {
            tagView.setText(text);
            tagView.setBackground(Ui.round(Theme.TAG_BG_ALT, dp(10)));
            tagView.setTextColor(Ui.ACCENT);
        }
    }

    /** 片单里的第几集 / 下一集标题（没有就传 total<=0 清掉）。 */
    public void setEpisodeInfo(int index, int total, String next) {
        nextTitle = next == null ? "" : next;
        if (epView != null) {
            if (total > 0 && index >= 0) {
                epView.setText(L.t("第 ") + (index + 1) + " / " + total + L.t(" 集"));
                epView.setVisibility(VISIBLE);
            } else {
                epView.setVisibility(GONE);
            }
        }
        refreshState();
    }

    /** 倍速按钮文字（1.0× 倍速 / 1.25× 倍速 …）。 */
    public void setSpeedLabel(float speed) {
        if (speedBtn == null) return;
        String v;
        float r = Math.round(speed * 100f) / 100f;
        if (Math.abs(r - Math.round(r)) < 0.001f) v = String.valueOf((int) Math.round(r));
        else {
            v = String.format(java.util.Locale.US, "%.2f", r);
            while (v.endsWith("0")) v = v.substring(0, v.length() - 1);
            if (v.endsWith(".")) v = v.substring(0, v.length() - 1);
        }
        speedBtn.setLabel(v + L.t("× 倍速"), "");
    }

    /** 字幕按钮状态：has=这一集有没有同名外挂字幕；on=字幕开/关。 */
    public void setSubtitleState(boolean has, boolean on) {
        if (subBtn == null) return;
        if (!has) {
            subBtn.setLabel(L.t("字幕 · 无文件"), "");
            subBtn.setTextColor(0xFF93A6BE);
        } else if (on) {
            subBtn.setLabel(L.t("字幕 · 开"), "");
            subBtn.setTextColor(0xFFFFFFFF);
        } else {
            subBtn.setLabel(L.t("字幕 · 关"), "");
            subBtn.setTextColor(0xFF93A6BE);
        }
    }

    /** 续播提示（如「已从 12:34 继续」）；传空串清掉。 */
    public void setResumeNote(String note) {
        resumeNote = note == null ? "" : note;
        refreshState();
    }

    private void refreshState() {
        if (stateView == null) return;
        String s = stateText == null ? "" : stateText;
        // v2.02：开播回调的「已从 m:ss 继续播放」已经带同样信息，不再叠加 resumeNote 前缀
        if (resumeNote != null && resumeNote.length() > 0 && !s.contains(resumeNote)) s = resumeNote + " · " + s;
        if (nextTitle != null && nextTitle.length() > 0) {
            s = s + L.t("  ·  下一集  ") + nextTitle;
        }
        stateView.setText(s);
    }

    public void setVideoInfo(String title, long durationMs) {
        duration = Math.max(1, durationMs);
        // v1.88：不在这里清 resumeNote —— 动画/刷新会再调 setVideoInfo，清掉会把「已从 m:ss 继续」抹没；
        // 换集/从头时由 MainActivity.onVideoInfo 按 player.resumedFromMs() 重新写（0 就写空串）。
        if (titleView != null) titleView.setText(title);
        if (poster != null) poster.setTitle(title);
        if (seekCard != null) {
            seekCard.setProgress(0);
            seekCard.setTimes(0, duration);
        }
    }

    /** 控制台左上那张封面卡：有缓存首帧就画出来，没有就画渐变占位 + 片名首字。 */
    public void setCover(Bitmap bmp, String path) {
        if (poster == null) return;
        String t = titleView != null && titleView.getText() != null ? titleView.getText().toString() : "";
        poster.setCover(bmp, t);
    }

    public void setProgress(long positionMs) {
        if (seekCard == null || dragging || seekCard.isTracking() || duration <= 0) return;
        int p = (int) (positionMs * 1000 / duration);
        if (p < 0) p = 0;
        if (p > 1000) p = 1000;
        seekCard.setProgress(p);
        seekCard.setTimes(positionMs, duration);
    }

    public void setPlaying(boolean p) {
        playing = p;
        stateText = p ? L.t("正在播放") : L.t("已暂停");
        if (playBtn != null) {
            playBtn.setIcon(p ? TileBtn.ICON_PAUSE : TileBtn.ICON_PLAY);
            playBtn.setLabel("", p ? L.t("暂停") : L.t("播放"));
        }
        refreshState();
    }

    public void setStateText(String t) {
        stateText = t == null ? "" : t;
        refreshState();
    }

    /* ================= 自绘按钮（图标 + 主文字 + 小字） ================= */

    private final class TileBtn extends View {
        static final int ICON_NONE = 0;
        static final int ICON_PLAY = 1;
        static final int ICON_PAUSE = 2;
        static final int ICON_PREV = 3;
        static final int ICON_NEXT = 4;

        String text = "";
        String sub = "";
        int icon = ICON_NONE;
        int fill = Ui.BTN_SOFT;
        int stroke = 0xFF3C516E;
        int textColor = 0xFFFFFFFF;
        float mainSp = 14f;
        float subSp = 10.5f;
        float radiusDp = 16f;
        boolean focused;

        private final Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tri = new Path();
        private final RectF card = new RectF();

        TileBtn(Context c) {
            super(c);
            setClickable(true);
            setFocusable(false);
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }

        void setLabel(String t, String s) {
            text = t == null ? "" : t;
            sub = s == null ? "" : s;
            invalidate();
        }

        void setIcon(int ic) {
            if (icon == ic) return;
            icon = ic;
            invalidate();
        }

        void setTextColor(int c) {
            textColor = c;
            invalidate();
        }

        void setFocused(boolean on) {
            if (focused == on) return;
            focused = on;
            invalidate();
        }

        @Override
        public void setPressed(boolean pressed) {
            super.setPressed(pressed);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float rad = Math.min(dpf(radiusDp), h / 2f);
            card.set(dpf(1.5f), dpf(1.5f), w - dpf(1.5f), h - dpf(1.5f));
            bp.setShader(null);
            bp.setStyle(Paint.Style.FILL);
            // v2.06：选中高亮、没选中暗 —— 只有光标落点的那颗用它的功能色（暂停蓝 / 双屏同放青 /
            // 停止·退出红）；其它没选中的按钮一律中性暗底灰边，不再一直亮着抢「选中」的辨识度。
            bp.setColor(focused ? fill : 0xFF243247);
            canvas.drawRoundRect(card, rad, rad, bp);
            if (focused) {
                bp.setColor(0x1AFFFFFF);
                canvas.drawRoundRect(card, rad, rad, bp);
            } else if (isPressed()) {
                bp.setColor(0x22000000);
                canvas.drawRoundRect(card, rad, rad, bp);
            }
            bp.setStyle(Paint.Style.STROKE);
            bp.setStrokeWidth(dpf(focused ? 2.6f : 1.1f));
            bp.setColor(focused ? RING : 0xFF3E5068);
            canvas.drawRoundRect(card, rad, rad, bp);
            bp.setStyle(Paint.Style.FILL);

            float cx = w / 2f;
            boolean twoLine = sub.length() > 0;
            int txtC = focused ? textColor : 0xFFC5D3E6;
            int subC = focused ? 0xB8E8F2FF : 0x99BACAE0;
            if (icon != ICON_NONE) {
                float cy = twoLine ? h * 0.40f : h * 0.5f;
                drawIcon(canvas, cx, cy, icon, txtC);
                if (twoLine) {
                    tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                    tp.setTextSize(dpf(subSp));
                    tp.setColor(subC);
                    tp.setTextAlign(Paint.Align.CENTER);
                    Paint.FontMetrics fm = tp.getFontMetrics();
                    float sy = h * 0.74f;
                    canvas.drawText(sub, cx, sy - (fm.ascent + fm.descent) / 2f, tp);
                    tp.setTextAlign(Paint.Align.LEFT);
                }
            } else if (twoLine) {
                tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tp.setTextSize(dpf(mainSp));
                tp.setColor(txtC);
                tp.setTextAlign(Paint.Align.CENTER);
                Paint.FontMetrics fm = tp.getFontMetrics();
                float my = h * 0.39f;
                canvas.drawText(text, cx, my - (fm.ascent + fm.descent) / 2f, tp);
                tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                tp.setTextSize(dpf(subSp));
                tp.setColor(subC);
                Paint.FontMetrics sm = tp.getFontMetrics();
                float sy = h * 0.72f;
                canvas.drawText(sub, cx, sy - (sm.ascent + sm.descent) / 2f, tp);
                tp.setTextAlign(Paint.Align.LEFT);
            } else {
                tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tp.setTextSize(dpf(mainSp));
                tp.setColor(txtC);
                tp.setTextAlign(Paint.Align.CENTER);
                Paint.FontMetrics fm = tp.getFontMetrics();
                canvas.drawText(text, cx, h / 2f - (fm.ascent + fm.descent) / 2f, tp);
                tp.setTextAlign(Paint.Align.LEFT);
            }
        }

        private void drawIcon(Canvas canvas, float cx, float cy, int ic, int color) {
            bp.setColor(color);
            bp.setStyle(Paint.Style.FILL);
            tri.reset();
            if (ic == ICON_PLAY) {
                float s = dpf(9.5f);
                tri.moveTo(cx - s * 0.55f, cy - s);
                tri.lineTo(cx + s * 0.95f, cy);
                tri.lineTo(cx - s * 0.55f, cy + s);
                tri.close();
                canvas.drawPath(tri, bp);
            } else if (ic == ICON_PAUSE) {
                float bw = dpf(6.2f), bh = dpf(17f), gap = dpf(5.2f);
                float l = cx - gap / 2f - bw, r = cx + gap / 2f;
                canvas.drawRoundRect(l, cy - bh / 2f, l + bw, cy + bh / 2f, dpf(1.8f), dpf(1.8f), bp);
                canvas.drawRoundRect(r, cy - bh / 2f, r + bw, cy + bh / 2f, dpf(1.8f), dpf(1.8f), bp);
            } else if (ic == ICON_PREV || ic == ICON_NEXT) {
                float s = dpf(7.2f);
                float dir = ic == ICON_PREV ? -1f : 1f;
                float base = cx - dir * dpf(8.5f);      // 三角块的中心基准
                // 竖条
                float barW = dpf(3.2f);
                float bx = ic == ICON_PREV ? cx - dpf(11f) : cx + dpf(11f) - barW;
                canvas.drawRoundRect(bx, cy - s, bx + barW, cy + s, dpf(1.2f), dpf(1.2f), bp);
                // 两个三角
                for (int i = 0; i < 2; i++) {
                    float ox = base + dir * (i * dpf(8.2f));
                    tri.reset();
                    if (dir < 0) {
                        tri.moveTo(ox + dpf(4.6f), cy - s);
                        tri.lineTo(ox + dpf(4.6f), cy + s);
                        tri.lineTo(ox - dpf(3.2f), cy);
                    } else {
                        tri.moveTo(ox - dpf(4.6f), cy - s);
                        tri.lineTo(ox - dpf(4.6f), cy + s);
                        tri.lineTo(ox + dpf(3.2f), cy);
                    }
                    tri.close();
                    canvas.drawPath(tri, bp);
                }
            }
        }
    }

    /* ================= 自绘封面卡 ================= */

    /** 圆角封面缩略图：16:9 卡片，有真实首帧就 center-crop，没有就渐变 + 首字。 */
    private final class PosterThumb extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Rect src = new Rect();
        private final Rect dst = new Rect();
        private final Path clip = new Path();
        private Bitmap cover;
        private String fallback = "";

        PosterThumb(Context c) {
            super(c);
            setFocusable(false);
            setClickable(false);
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        }

        void setCover(Bitmap b, String title) {
            this.cover = b;
            this.fallback = title == null ? "" : title;
            invalidate();
        }

        void setTitle(String title) {
            String t = title == null ? "" : title;
            if (t.equals(fallback)) return;
            fallback = t;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            p.setStyle(Paint.Style.FILL);
            p.setAlpha(255);
            p.setShader(null);
            r.set(0, 0, w, h);
            float rad = dpf(12);
            clip.reset();
            clip.addRoundRect(r, rad, rad, Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(clip);
            boolean ok = cover != null && !cover.isRecycled() && cover.getWidth() > 0;
            if (ok) {
                float target = (float) w / h;
                float cw = cover.getWidth(), ch = cover.getHeight();
                float sw, sh;
                if (cw / ch > target) { sh = ch; sw = ch * target; }
                else { sw = cw; sh = cw / target; }
                float sx = (cw - sw) / 2f, sy = (ch - sh) / 2f;
                src.set((int) sx, (int) sy, (int) (sx + sw), (int) (sy + sh));
                dst.set(0, 0, w, h);
                p.setFilterBitmap(true);
                canvas.drawBitmap(cover, src, dst, p);
            } else {
                int[] pal = {0xFF3D5C9E, 0xFF6A4C9C, 0xFF2E7268, 0xFF8C6236, 0xFF8A4866, 0xFF38708F};
                int base = pal[Math.abs(fallback.hashCode()) % pal.length];
                p.setShader(new LinearGradient(0, 0, w, h, base, 0xFF16202F, Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, h, p);
                p.setShader(null);
                String g = fallback.isEmpty() ? "▶" : fallback.substring(0, 1);
                tp.setTextSize(h * 0.44f);
                tp.setColor(0xCCFFFFFF);
                tp.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(g, w / 2f, h * 0.5f + h * 0.16f, tp);
                tp.setTextAlign(Paint.Align.LEFT);
            }
            p.setShader(new LinearGradient(0, h * 0.55f, 0, h, 0x00000000, 0x77000000, Shader.TileMode.CLAMP));
            canvas.drawRect(0, h * 0.55f, w, h, p);
            p.setShader(null);
            canvas.restore();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dpf(1.5f));
            p.setColor(0x778AD6FF);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        }
    }
}
