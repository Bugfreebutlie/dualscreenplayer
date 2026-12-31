package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/**
 * 儿童守护的家长密码键盘（整页覆盖层，叠在下屏最上层）。
 *
 * 不用 EditText / IME：这台掌机的软键盘会挡住下屏、且手柄焦点进不去。
 * 直接用 3x4 数字键网格，手柄方向键移焦点 + A 确认，手指也能点。
 *
 * 尺寸换算和 ControlView 一致：固定系数 960/522，两机下屏物理高度都是 960px，
 * 这样小雕（density 1.84）和中雕（density 2.0）显示一致，不会像旧版那样在中雕溢出。
 *
 * 焦点自己维护（物理键只投上屏，下屏 Button 收不到系统焦点），
 * 用亮色底 + 描边高亮当前键；A = 按下当前键，B = 取消。
 * 圆角统一走 Ui.round（自绘 RoundRect），四角一致。
 */
public class KidPinView extends LinearLayout {

    public interface Listener {
        /** 4 位输满后自动提交（或按 ✓）。 */
        void onPin(String pin);
        /** 用户按 B / 取消。 */
        void onCancel();
    }

    private final Listener listener;
    private TextView titleView;
    private TextView subView;
    private TextView errorView;
    private final TextView[] slots = new TextView[4];
    private final TextView[] keys = new TextView[12];
    /** v1.97：每位/每键的背景预先画好复用，按键换焦点时不再每次 new Drawable（减少卡顿）。 */
    private final Drawable[] keyBgNormal = new Drawable[12];
    private final Drawable[] keyBgFocus = new Drawable[12];
    private Drawable[] slotBg = new Drawable[4];
    private static final String[] KEY_LABELS = {
            "1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"
    };
    private final StringBuilder input = new StringBuilder();
    // v1.82.1：刚打开时不高亮任何键（以前默认落在「5」，5 一亮像被按过，用户反馈是 bug）；
    // 第一次按方向键才亮起「5」作为起点，之后照常 3×4 环形移动。
    private int focus = -1;
    private String title;
    private String sub;

    public KidPinView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setOrientation(VERTICAL);
        setBackgroundColor(Ui.BG);
        setGravity(Gravity.CENTER);
        setPadding((int) dp(26), (int) dp(10), (int) dp(26), (int) dp(6));
        build();
    }

    private float dp(float v) {
        // 固定基准：下屏物理高 960px / 522dp ≈ 1.839，两机一致
        return v * (960f / 522f);
    }

    private void build() {
        titleView = new TextView(getContext());
        titleView.setText(L.t("家长密码"));
        titleView.setTextColor(Ui.TXT);
        titleView.setTextSize(24);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setGravity(Gravity.CENTER);
        addView(titleView, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        subView = new TextView(getContext());
        subView.setText(L.t("输入 4 位数字密码"));
        subView.setTextColor(Ui.TXT_SUB);
        subView.setTextSize(13);
        subView.setGravity(Gravity.CENTER);
        LayoutParams subLp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        subLp.topMargin = (int) dp(6);
        addView(subView, subLp);

        // ---- 4 个密码位 ----
        LinearLayout slotRow = new LinearLayout(getContext());
        slotRow.setOrientation(HORIZONTAL);
        slotRow.setGravity(Gravity.CENTER);
        LayoutParams slotRowLp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        slotRowLp.topMargin = (int) dp(16);
        for (int i = 0; i < 4; i++) {
            TextView s = new TextView(getContext());
            s.setText("");
            s.setTextColor(Ui.ACCENT);
            s.setTextSize(28);
            s.setGravity(Gravity.CENTER);
            s.setIncludeFontPadding(false);
            slotBg[i] = Ui.round(Ui.CARD, Theme.KID_KEY_STROKE, dp(1.6f), dp(14));
            s.setBackground(slotBg[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) dp(56), (int) dp(56));
            lp.leftMargin = (int) dp(10);
            lp.rightMargin = (int) dp(10);
            slotRow.addView(s, lp);
            slots[i] = s;
        }
        addView(slotRow, slotRowLp);

        // ---- 错误提示（固定占位，避免出现/消失时整页跳动） ----
        errorView = new TextView(getContext());
        errorView.setText("");
        errorView.setTextColor(Theme.WARN);
        errorView.setTextSize(13);
        errorView.setGravity(Gravity.CENTER);
        LayoutParams errLp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        errLp.topMargin = (int) dp(6);
        addView(errorView, errLp);

        // ---- 3x4 数字键盘 ----
        LinearLayout grid = new LinearLayout(getContext());
        grid.setOrientation(VERTICAL);
        grid.setGravity(Gravity.CENTER);
        LayoutParams gridLp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        gridLp.topMargin = (int) dp(6);
        for (int row = 0; row < 4; row++) {
            LinearLayout kr = new LinearLayout(getContext());
            kr.setOrientation(HORIZONTAL);
            // 只做水平居中，不能设 Gravity.CENTER：按键带 bottomMargin 时
            // 垂直居中会把按键顶到父行上方 9px，被父行 clipChildren 截掉顶部 → 上平下圆
            kr.setGravity(Gravity.CENTER_HORIZONTAL);
            for (int col = 0; col < 3; col++) {
                int idx = row * 3 + col;
                TextView k = new TextView(getContext());
                k.setText(KEY_LABELS[idx]);
                k.setTextColor(Ui.TXT);
                k.setTextSize(24);
                k.setGravity(Gravity.CENTER);
                k.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                k.setIncludeFontPadding(false);
                // v2.04：非焦点键一律同款中性底（包括 ✓），只有当前焦点键才亮蓝 —— 整个界面只留一处亮光
                keyBgNormal[idx] = Ui.round(Ui.BTN, dp(14));
                keyBgFocus[idx] = Ui.round(Ui.BTN_PRIMARY, Ui.ACCENT, dp(2.4f), dp(14));
                k.setBackground(keyBgNormal[idx]);
                // v2.04：不让系统在按键上叠默认焦点高亮（12% 白）
                k.setDefaultFocusHighlightEnabled(false);
                final int my = idx;
                k.setOnClickListener(new OnClickListener() {
                    public void onClick(View v) {
                        focus = my;
                        press(my);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        (int) dp(96), (int) dp(52));
                lp.leftMargin = (int) dp(6);
                lp.rightMargin = (int) dp(6);
                lp.bottomMargin = (int) dp(6);
                kr.addView(k, lp);
                keys[idx] = k;
            }
            grid.addView(kr, new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        }
        addView(grid, gridLp);

        // ---- 底部提示 ----
        TextView hint = new TextView(getContext());
        hint.setText(L.t("方向键循环选键 · A 确认 · B 取消"));
        hint.setTextColor(Ui.TXT_SUB);
        hint.setTextSize(12);
        hint.setGravity(Gravity.CENTER);
        LayoutParams hintLp = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        hintLp.topMargin = (int) dp(4);
        addView(hint, hintLp);

        redraw();
    }

    /** 设置标题与副标题（设置密码 / 确认 / 进入 / 退出 / 休息解锁 各不同）。 */
    public void setText(String title, String sub) {
        this.title = title;
        this.sub = sub;
        if (titleView != null) titleView.setText(title);
        if (subView != null) subView.setText(sub);
        showError("");
    }

    /** 在密码位下方显示错误提示（传空串清除）。 */
    public void showError(String msg) {
        if (errorView != null) errorView.setText(msg == null ? "" : msg);
    }

    /** 每次打开都清空重来，且不高亮任何键（等第一次按方向键再亮）。 */
    public void rewind() {
        input.setLength(0);
        focus = -1;
        showError("");
        redraw();
    }

    /** B / 取消：由外部按键分发调用，走和触摸取消一样的回调。 */
    public void onCancel() {
        if (listener != null) listener.onCancel();
    }

    private void press(int idx) {
        // KEY_LABELS: idx 0..8 = 数字 1..9, idx 9 = ⌫, idx 10 = 0, idx 11 = ✓
        if (idx >= 0 && idx <= 10) {
            showError("");   // 重新输入时清掉上一次的错误提示
        }
        if (idx >= 0 && idx <= 8) {
            if (input.length() < 4) input.append(KEY_LABELS[idx]);   // 数字 1..9
        } else if (idx == 9) {            // ⌫ 删除
            if (input.length() > 0) input.deleteCharAt(input.length() - 1);
        } else if (idx == 10) {           // 0
            if (input.length() < 4) input.append("0");
        } else if (idx == 11) {           // ✓ 确定
            if (input.length() == 4) {
                if (listener != null) listener.onPin(input.toString());
            } else {
                showError(L.t("请输入 4 位密码"));
            }
            return;
        }
        redraw();
        // 输满 4 位自动提交，少按一次确定（和网页 PIN 一致的手感）
        if (input.length() == 4 && listener != null) {
            listener.onPin(input.toString());
        }
    }

    /** 手柄方向键移焦点：3 列 4 行，上下左右都首尾回滚。 */
    public boolean nav(int keyCode) {
        int k = keyCode;
        if (k != android.view.KeyEvent.KEYCODE_DPAD_UP && k != android.view.KeyEvent.KEYCODE_DPAD_DOWN
                && k != android.view.KeyEvent.KEYCODE_DPAD_LEFT && k != android.view.KeyEvent.KEYCODE_DPAD_RIGHT) {
            return false;
        }
        // v1.97：还没亮过键时，从中心「5」出发直接走到目标键（按左亮 4、按右亮 6、按上亮 2、按下亮 8）。
        // 旧逻辑先把「5」点亮又不移动，用户看到的是「中间的 5 自己亮了」。
        int row = focus < 0 ? 1 : focus / 3;
        int col = focus < 0 ? 1 : focus % 3;
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_DPAD_UP:
                row = (row + 3) % 4; break;
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                row = (row + 1) % 4; break;
            case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                col = (col + 2) % 3; break;
            case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                col = (col + 1) % 3; break;
            default:
                return false;
        }
        focus = Math.max(0, Math.min(11, row * 3 + col));
        redraw();
        return true;
    }

    /** A 键 = 按下当前聚焦的键；还没选键时不做「先亮 5」的中间态（避免 5 自己亮起来）。 */
    public boolean confirmFocused() {
        if (focus < 0) return true;
        press(focus);
        return true;
    }

    private void redraw() {
        for (int i = 0; i < 4; i++) {
            boolean filled = i < input.length();
            slots[i].setText(filled ? "●" : "");
        }
        for (int i = 0; i < 12; i++) {
            TextView k = keys[i];
            if (k == null) continue;
            k.setBackground(i == focus ? keyBgFocus[i] : keyBgNormal[i]);
        }
    }

    /** 取消键提示用（MainActivity 统一显示 Toast，这里只提供文案）。 */
    public static String cancelHint() {
        return L.t("儿童模式已取消");
    }
}
