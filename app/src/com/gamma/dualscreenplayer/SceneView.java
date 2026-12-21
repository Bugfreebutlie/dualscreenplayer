package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/**
 * 下屏首页「场景层」：普通观看 / 儿童守护两张大卡。
 *
 * 这是真正的返回栈底——所有 B 键返回最终回到这里，退出统一走「退出软件」按钮。
 * 儿童进出都走这张卡（选「儿童守护」进、进来后卡变「退出儿童模式」），
 * 不再有旧版「顶栏小按钮进、L1+R1 隐藏组合键退」的进出不对称。
 *
 * 焦点自己维护（物理键只投上屏，下屏 Button 收不到系统焦点），
 * 和 KidPinView / ControlView 一致：←→ 选卡、A 进入，手指也能点。
 * 尺寸固定基准 960/522，两机下屏物理高度都是 960px，显示一致。
 */
public class SceneView extends LinearLayout {

    public interface Listener {
        void onNormal();
        void onKid();
        void onContinue();
        /** 场景层选中「儿童守护」时按 X / 点卡片里的「家长设置」。 */
        void onKidSettings();

        /** 场景层右上角「✕ 退出软件」（两段确认后由 QuitConfirm 回调）。 */
        void onQuitApp();
    }

    private final Listener listener;
    private final LinearLayout[] cards = new LinearLayout[3];
    private final TextView[] cardNames = new TextView[3];
    private TextView titleView;
    private TextView subView;
    private TextView hintView;
    private String hintBase = "";   // v1.96：电量前缀（电量变化时重拼）
    private TextView settingsLink;
    private Button exitBtn;
    /** 落点是否在右上角「✕ 退出软件」上（↑ 回卡片）。 */
    private boolean exitHot;
    /** 场景卡下标：0 普通观看、1 儿童守护、2 继续观看（无续播时隐藏）。 */
    private int focus = 0;
    private boolean kidMode;
    private String continueTitle;
    private boolean hasContinue;

    private static final int[] FILL = {
            Theme.CARD_SEL,  // 普通观看：主色蓝
            Theme.GREEN_CARD,  // 儿童守护：柔和绿
            Theme.PURPLE_CARD   // 继续观看：紫
    };
    private static final int[] LINE = {
            Theme.ACCENT_TXT, Theme.GREEN_TXT, Theme.PURPLE_TXT
    };

    public SceneView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setOrientation(VERTICAL);
        setBackgroundColor(Ui.BG);
        setPadding((int) dp(24), (int) dp(20), (int) dp(24), (int) dp(16));
        build();
    }

    private float dp(float v) {
        return v * (960f / 522f);
    }

    private void build() {
        // 标题行：标题居中 + 右上角「✕ 退出软件」（普通模式才有；儿童模式退出走家长密码卡）
        FrameLayout head = new FrameLayout(getContext());
        titleView = new TextView(getContext());
        titleView.setText(L.t("双览 · 选择场景"));
        titleView.setTextColor(Ui.TXT);
        titleView.setTextSize(21);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setGravity(Gravity.CENTER);
        head.addView(titleView, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT,
                Gravity.CENTER));

        exitBtn = new Button(getContext());
        exitBtn.setText(L.t("✕ 退出软件"));
        exitBtn.setTextSize(12.5f);
        exitBtn.setTextColor(Theme.DANGER_TXT_LT);
        exitBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        exitBtn.setSingleLine(true);
        exitBtn.setPadding(0, 0, 0, 0);
        exitBtn.setFocusable(false);
        exitBtn.setFocusableInTouchMode(false);
        exitBtn.setBackground(Ui.press(0xFF3A2A34, 0xFF7A4650, dp(1.2f), dp(16)));
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams((int) dp(110), (int) dp(34),
                Gravity.END | Gravity.CENTER_VERTICAL);
        head.addView(exitBtn, elp);
        QuitConfirm.wrap(exitBtn, L.t("✕ 退出软件"), new Runnable() {
            public void run() {
                if (listener != null) listener.onQuitApp();
            }
        });
        addView(head, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        subView = new TextView(getContext());
        subView.setText(L.t("上屏看片 · 下屏操作 · 选一个场景开始"));
        subView.setTextColor(Ui.TXT_SUB);
        subView.setTextSize(12.5f);
        subView.setGravity(Gravity.CENTER);
        LayoutParams subLp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        subLp.topMargin = (int) dp(5);
        addView(subView, subLp);

        // ---- 两张场景卡（横排）----
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams rowLp = new LayoutParams(MATCH_PARENT, (int) dp(204));
        rowLp.topMargin = (int) dp(24);
        addView(row, rowLp);

        String[] icons = {"▶", "◈"};
        String[] names = {L.t("普通观看"), L.t("儿童守护")};
        String[] descs = {L.t("全部片单 · 完整操作"), L.t("只看儿童片单 · 护眼休息")};
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            LinearLayout card = makeCard(icons[i], names[i], descs[i], i);
            card.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    focus = idx;
                    paint();
                    if (idx == 0) listener.onNormal();
                    else listener.onKid();
                }
            });
            if (i == 1) {
                // 家长设置入口：只给大人看的一颗小文字链（点它同样要家长密码）
                settingsLink = new TextView(getContext());
                settingsLink.setText(L.t("⚙ 家长设置"));
                settingsLink.setTextSize(11.5f);
                settingsLink.setTextColor(Ui.ACCENT);
                settingsLink.setGravity(Gravity.CENTER);
                settingsLink.setPadding((int) dp(10), (int) dp(4), (int) dp(10), (int) dp(4));
                settingsLink.setBackground(Ui.round(0x333F6FB5, dp(12)));
                settingsLink.setOnClickListener(new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onKidSettings();
                    }
                });
                LayoutParams slp = new LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
                slp.topMargin = (int) dp(7);
                card.addView(settingsLink, slp);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1f);
            if (i == 1) lp.leftMargin = (int) dp(14);
            row.addView(card, lp);
            cards[i] = card;
            cardNames[i] = (TextView) card.getChildAt(1);
        }

        // ---- 继续观看（有续播时才显示）----
        LinearLayout cont = makeCard("⟳", L.t("继续观看"), "", 2);
        cont.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (!hasContinue) return;
                focus = 2;
                paint();
                listener.onContinue();
            }
        });
        LayoutParams contLp = new LayoutParams(MATCH_PARENT, (int) dp(86));
        contLp.topMargin = (int) dp(14);
        addView(cont, contLp);
        cards[2] = cont;
        cardNames[2] = (TextView) cont.getChildAt(1);

        hintView = new TextView(getContext());
        hintBase = L.t("←→↑↓ 选场景 · A 进入 · 退出软件在右上角");
        hintView.setTextColor(Ui.TXT_SUB);
        hintView.setTextSize(12.5f);
        hintView.setGravity(Gravity.CENTER);
        LayoutParams hintLp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        hintLp.topMargin = (int) dp(14);
        addView(hintView, hintLp);
        applyHint();

        paint();
    }

    /** v1.96：提示行末尾带电量百分比。 */
    private void applyHint() {
        if (hintView == null) return;
        hintView.setText(hintBase + " · " + Batt.text(getContext()));
    }

    /** v1.96：电量变化时刷新。 */
    public void refreshBattery() {
        applyHint();
    }

    private LinearLayout makeCard(String icon, String name, String desc, int kind) {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding((int) dp(10), (int) dp(10), (int) dp(10), (int) dp(10));

        TextView ic = new TextView(getContext());
        ic.setText(icon);
        ic.setTextSize(34);
        ic.setTextColor(LINE[kind]);
        ic.setGravity(Gravity.CENTER);
        card.addView(ic, new LayoutParams(WRAP_CONTENT, WRAP_CONTENT));

        TextView nm = new TextView(getContext());
        nm.setText(name);
        nm.setTextSize(19);
        nm.setTextColor(Ui.TXT);
        nm.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        nm.setGravity(Gravity.CENTER);
        LayoutParams nlp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        nlp.topMargin = (int) dp(8);
        card.addView(nm, nlp);

        TextView ds = new TextView(getContext());
        ds.setText(desc);
        ds.setTextSize(12);
        ds.setTextColor(Ui.TXT_SUB);
        ds.setGravity(Gravity.CENTER);
        LayoutParams dlp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        dlp.topMargin = (int) dp(4);
        card.addView(ds, dlp);
        return card;
    }

    /** 由 MainActivity 在渲染场景页时调用，刷新卡文案与续播状态。 */
    public void setState(boolean kidMode, String continueTitle) {
        this.kidMode = kidMode;
        this.continueTitle = continueTitle;
        // 儿童模式不显示「继续观看」：孩子不能借它绕过白名单去播片单外的片子
        this.hasContinue = !kidMode && continueTitle != null && continueTitle.length() > 0;
        if (settingsLink != null) settingsLink.setVisibility(kidMode ? View.GONE : View.VISIBLE);
        if (exitBtn != null) exitBtn.setVisibility(kidMode ? View.GONE : View.VISIBLE);
        if (kidMode) exitHot = false;
        if (kidMode) {
            if (titleView != null) titleView.setText(L.t("双览 · 儿童守护"));
            if (subView != null) subView.setText(L.t("退出或改设置需要家长密码"));
            hintBase = L.t("←→↑↓ 选卡 · A 确认 · B 返回");
            applyHint();
            cardNames[0].setText(L.t("退出儿童模式"));
            ((TextView) cards[0].getChildAt(0)).setText("←");
            ((TextView) cards[0].getChildAt(2)).setText(L.t("家长密码验证后退出"));
            cardNames[1].setText(L.t("继续看动画"));
            ((TextView) cards[1].getChildAt(2)).setText(L.t("回到儿童片单继续选片"));
        } else {
            if (titleView != null) titleView.setText(L.t("双览 · 选择场景"));
            if (subView != null) subView.setText(L.t("上屏看片 · 下屏操作 · 选一个场景开始"));
            hintBase = L.t("←→↑↓ 选场景 · A 进入 · 退出软件在右上角");
            applyHint();
            cardNames[1].setText(L.t("儿童守护"));
            ((TextView) cards[1].getChildAt(2)).setText(L.t("只看儿童文件夹 · 时长管理"));
            cardNames[0].setText(L.t("普通观看"));
            ((TextView) cards[0].getChildAt(0)).setText("▶");
            ((TextView) cards[0].getChildAt(2)).setText(L.t("全部片单 · 完整操作"));
        }
        cards[2].setVisibility(hasContinue ? View.VISIBLE : View.GONE);
        if (hasContinue) {
            cardNames[2].setText(L.t("继续观看 · ") + continueTitle);
        }
        if (focus == 2 && !hasContinue) focus = 0;
        paint();
    }

    private void paint() {
        for (int i = 0; i < cards.length; i++) {
            boolean hot = focus == i && !exitHot;
            cards[i].setBackground(hot
                    ? Ui.round(FILL[i], LINE[i], dp(2.6f), dp(16))
                    : Ui.round(Ui.CARD, dp(16)));
        }
        if (exitBtn != null) {
            exitBtn.setBackground(exitHot
                    ? Ui.press(0xFF4A2530, Theme.ACCENT, dp(2.4f), dp(16))
                    : Ui.press(0xFF3A2A34, 0xFF7A4650, dp(1.2f), dp(16)));
        }
    }

    /**
     * 手柄导航：方向键在「场景卡 + 右上角退出软件」组成的环上循环（首尾回滚）；
     * ← / ↑ 上一项，→ / ↓ 下一项，A 确认。返回 true 表示按键被吃掉。
     */
    public boolean nav(int keyCode) {
        int n = hasContinue ? 3 : 2;
        boolean exitVis = exitBtn != null && exitBtn.getVisibility() == View.VISIBLE;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_UP:
                stepScene(-1, n, exitVis);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                stepScene(1, n, exitVis);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (exitHot) {
                    if (exitBtn != null) exitBtn.performClick();
                } else {
                    activate();
                }
                return true;
        }
        return false;
    }

    /** 在「场景卡（0..n-1）↔ 退出软件」这个环上走一步，两端都回滚。 */
    private void stepScene(int dir, int n, boolean exitVis) {
        if (n <= 0) return;
        if (exitHot) {
            exitHot = false;
            focus = dir > 0 ? 0 : n - 1;
        } else if (dir > 0) {
            if (focus < n - 1) focus++;
            else if (exitVis) exitHot = true;
            else focus = 0;
        } else {
            if (focus > 0) focus--;
            else if (exitVis) exitHot = true;
            else focus = n - 1;
        }
        paint();
    }

    private void activate() {
        if (focus == 0) {
            // 儿童态第一张卡是「退出儿童模式」，onNormal() 内部会按 kidMode 走家长密码验证
            listener.onNormal();
        } else if (focus == 1) {
            listener.onKid();
        } else if (focus == 2 && hasContinue) {
            listener.onContinue();
        }
    }

    public int focus() {
        return focus;
    }

    public void setFocus(int f) {
        focus = f;
        exitHot = false;
        paint();
    }
}
