package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;

/**
 * 护眼休息层：连续看满 20 分钟自动盖上来，暂停播放，倒计时 20 秒。
 * 倒计时结束后必须家长密码才能继续（孩子按 B / A 都出不去）。
 *
 * 叠在下屏最上层，下面的播放画面保持不动（只是被暂停）。
 */
public class KidRestView extends LinearLayout {

    public interface Listener {
        /** 倒计时结束，请求家长密码解锁（MainActivity 弹出 PIN 键盘）。 */
        void onNeedPin();
    }

    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView countView;
    private TextView msgView;
    private int left;
    private boolean unlocked;

    public KidRestView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        setBackgroundColor(Theme.STAGE);
        setPadding((int) dp(30), (int) dp(30), (int) dp(30), (int) dp(30));
        build();
    }

    private float dp(float v) {
        return v * (960f / 522f);
    }

    private void build() {
        TextView title = new TextView(getContext());
        title.setText(L.t("休息一下"));
        title.setTextColor(Ui.TXT);
        title.setTextSize(30);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setGravity(Gravity.CENTER);
        addView(title, new LayoutParams(MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView sub = new TextView(getContext());
        sub.setText(L.t("看远处 20 秒，让眼睛歇一歇"));
        sub.setTextColor(Ui.TXT_SUB);
        sub.setTextSize(15);
        sub.setGravity(Gravity.CENTER);
        LayoutParams subLp = new LayoutParams(MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        subLp.topMargin = (int) dp(14);
        addView(sub, subLp);

        countView = new TextView(getContext());
        countView.setTextColor(Ui.ACCENT);
        countView.setTextSize(72);
        countView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        countView.setGravity(Gravity.CENTER);
        LayoutParams cLp = new LayoutParams(MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        cLp.topMargin = (int) dp(36);
        addView(countView, cLp);

        msgView = new TextView(getContext());
        msgView.setTextColor(Ui.TXT_SUB);
        msgView.setTextSize(14);
        msgView.setGravity(Gravity.CENTER);
        LayoutParams mLp = new LayoutParams(MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        mLp.topMargin = (int) dp(30);
        addView(msgView, mLp);
    }

    /** 开始一次休息：重置倒计时。 */
    public void start() {
        unlocked = false;
        left = KidMode.REST_COUNTDOWN_SEC;
        msgView.setText(L.t("倒计时结束后，需要家长密码才能继续"));
        tick();
    }

    private final Runnable ticker = new Runnable() {
        public void run() {
            if (unlocked) return;
            left--;
            tick();
        }
    };

    private void tick() {
        if (left > 0) {
            countView.setText(String.valueOf(left));
            ui.postDelayed(ticker, 1000);
        } else {
            countView.setText("✓");
            msgView.setText(L.t("按 A 输入家长密码继续观看"));
        }
    }

    /** 倒计时是否已结束（MainActivity 据此决定 A 键是否响应）。 */
    public boolean ready() {
        return !unlocked && left <= 0;
    }

    /** 孩子按 A/B：倒计时没结束就吞掉；结束了按 A 去输家长密码（取消了还能再按 A 重开）。 */
    public boolean onKey(boolean isA) {
        if (!ready() && !unlocked) return true;   // 休息中，一律吞掉
        if (isA) {
            unlocked = true;
            if (listener != null) listener.onNeedPin();
        }
        return true;
    }

    /** 家长密码通过后由 MainActivity 调用，停掉计时回调。 */
    public void stop() {
        unlocked = true;
        ui.removeCallbacks(ticker);
    }
}
