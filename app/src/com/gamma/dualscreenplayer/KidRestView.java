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
 * 护眼休息层：连续看满设定时长自动盖上来，暂停播放，倒计时 20 秒。
 *
 * v1.97：倒计时结束自动收起并恢复播放，不需要家长密码；
 * 只有每日总时长用完 / 不在可看时段（KidLockView 时间锁）才要家长密码。
 *
 * 叠在下屏最上层，下面的播放画面保持不动（只是被暂停）。
 */
public class KidRestView extends LinearLayout {

    public interface Listener {
        /** 倒计时结束：自动收起休息层并恢复播放（不再弹家长密码）。 */
        void onRestDone();
    }

    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView countView;
    private TextView msgView;
    private int left;
    private boolean done;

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
        ui.removeCallbacks(ticker);
        done = false;
        left = KidMode.REST_COUNTDOWN_SEC;
        msgView.setText(L.t("倒计时结束后自动继续播放"));
        tick();
    }

    private final Runnable ticker = new Runnable() {
        public void run() {
            if (done) return;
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
            msgView.setText(L.t("休息结束，自动继续播放"));
            if (done) return;
            done = true;
            // 显示一下 ✓ 再收起（约 0.45 秒），避免画面突然跳变
            ui.postDelayed(new Runnable() {
                public void run() {
                    if (listener != null) listener.onRestDone();
                }
            }, 450);
        }
    }

    /** 休息期间孩子按任何键都吞掉；倒计时到自动恢复，不需要按键。 */
    public boolean onKey(boolean isA) {
        return true;
    }

    /** 收起 / 重建时停掉计时回调。 */
    public void stop() {
        done = true;
        ui.removeCallbacks(ticker);
        ui.removeCallbacksAndMessages(null);
    }
}
