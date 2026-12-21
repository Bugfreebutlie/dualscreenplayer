package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * 儿童模式「时间锁」整页覆盖层（叠在播放/首页之上）。
 *
 * 两个状态：
 *   · 锁屏（mode=0）：今天时长用完 / 不在可看时段 → 画面暂停并盖住，孩子按什么都出不去，
 *     只有家长按 A 输密码（onUnlockRequest）。
 *   · 选择（mode=1）：密码验证通过后，家长选「再给 10 分钟 / 今天解除限制 / 保持锁定」。
 */
public class KidLockView extends View {

    public interface Listener {
        /** 锁屏状态：请求输入家长密码。 */
        void onUnlockRequest();

        /** 选择状态：0 再给 10 分钟；1 今天解除限制；2 保持锁定。 */
        void onChoose(int which);
    }

    public static final int MODE_LOCK = 0;
    public static final int MODE_CHOICE = 1;

    private static final int FOCUS_COLOR = 0xFFF6C445;

    private static final String[] CHOICE_TITLE = {L.t("再给 10 分钟"), L.t("今天解除限制"), L.t("保持锁定")};
    private static final String[] CHOICE_SUB = {
            L.t("到时间会再次锁住"), L.t("今天不再计时、不限时段（连续休息仍在）"), L.t("回到锁屏，明天再来")
    };

    private final Listener listener;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    private int mode = MODE_LOCK;
    private int reason = 1;
    private String title = L.t("今天看够啦");
    private String sub = "";
    private String detail = "";
    private int focus = 0;

    public KidLockView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setClickable(true);
    }

    private float dp(float v) {
        return v * (960f / 522f);
    }

    public void setLock(int reason, String title, String sub, String detail) {
        this.mode = MODE_LOCK;
        this.reason = reason;
        this.title = title == null ? "" : title;
        this.sub = sub == null ? "" : sub;
        this.detail = detail == null ? "" : detail;
        invalidate();
    }

    public void setChoice() {
        this.mode = MODE_CHOICE;
        this.focus = 0;
        invalidate();
    }

    public int mode() {
        return mode;
    }

    public int reason() {
        return reason;
    }

    /** 按键统一入口：返回 true = 已消费。 */
    public boolean handleKey(int keyCode) {
        if (mode == MODE_LOCK) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BUTTON_A:
                    if (listener != null) listener.onUnlockRequest();
                    return true;
                default:
                    return true;   // 锁屏时其余键一律吞掉
            }
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                focus = (focus + 2) % 3;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                focus = (focus + 1) % 3;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (listener != null) listener.onChoose(focus);
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_BUTTON_B:
                if (listener != null) listener.onChoose(2);
                return true;
            default:
                return true;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF19273C, 0xFF121A28, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setColor(0x14FFD68C);
        canvas.drawCircle(w * 0.5f, h * 0.28f, w * 0.42f, p);
        p.setColor(0x108AD6FF);
        canvas.drawCircle(w * 0.95f, h * 0.95f, w * 0.3f, p);

        if (mode == MODE_LOCK) drawLock(canvas, w, h);
        else drawChoice(canvas, w, h);
    }

    private void drawLock(Canvas canvas, int w, int h) {
        float cx = w / 2f;

        // 顶部小标
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.TXT_DIM);
        tp.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(L.t("儿童守护 · 观看时间"), cx, dp(44), tp);

        // 锁的图形
        float iy = dp(146);
        p.setColor(0xFF243753);
        canvas.drawCircle(cx, iy, dp(52), p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(2));
        p.setColor(0xFF3E5A82);
        canvas.drawCircle(cx, iy, dp(52), p);
        p.setStyle(Paint.Style.FILL);
        // 锁梁
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(6));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(0xFFFFD68C);
        r.set(cx - dp(19), iy - dp(28), cx + dp(19), iy + dp(8));
        canvas.drawArc(r, 180, 180, false, p);
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);
        // 锁身
        r.set(cx - dp(28), iy - dp(6), cx + dp(28), iy + dp(30));
        p.setColor(0xFFFFD68C);
        canvas.drawRoundRect(r, dp(8), dp(8), p);
        // 锁孔
        p.setColor(0xFF243753);
        canvas.drawCircle(cx, iy + dp(9), dp(5), p);
        r.set(cx - dp(2.2f), iy + dp(9), cx + dp(2.2f), iy + dp(22));
        canvas.drawRoundRect(r, dp(2.2f), dp(2.2f), p);

        // 标题
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(29));
        tp.setColor(Theme.TXT);
        canvas.drawText(title, cx, dp(244), tp);

        // 副标题
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(15));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(ellipsize(sub, w - dp(70)), cx, dp(278), tp);

        // 详情
        if (detail != null && !detail.isEmpty()) {
            tp.setTextSize(dp(12.5f));
            tp.setColor(Theme.TXT_DIM);
            canvas.drawText(ellipsize(detail, w - dp(90)), cx, dp(304), tp);
        }

        // 底部提示按钮
        String hint = L.t("家长解锁 · 按 A 输入密码");
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(15));
        tp.setColor(FOCUS_COLOR);
        float tw = tp.measureText(hint);
        float bw = tw + dp(56), bh = dp(50);
        r.set(cx - bw / 2, h - dp(74), cx + bw / 2, h - dp(74) + bh);
        p.setColor(0xFF332F2A);
        canvas.drawRoundRect(r, bh / 2, bh / 2, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.8f));
        p.setColor(FOCUS_COLOR);
        canvas.drawRoundRect(r, bh / 2, bh / 2, p);
        p.setStyle(Paint.Style.FILL);
        Paint.FontMetrics fm = tp.getFontMetrics();
        tp.setColor(0xFFFFE6AE);
        canvas.drawText(hint, cx, r.top + bh / 2 - (fm.ascent + fm.descent) / 2, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private void drawChoice(Canvas canvas, int w, int h) {
        float cx = w / 2f;
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(24));
        tp.setColor(Theme.TXT);
        canvas.drawText(L.t("家长验证通过"), cx, dp(70), tp);
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(13.5f));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(L.t("这次怎么处理？"), cx, dp(96), tp);

        float x = dp(74);
        float top = dp(126);
        float bw = w - 2 * x, bh = dp(64), gap = dp(13);
        for (int i = 0; i < 3; i++) {
            boolean sel = i == focus;
            r.set(x, top + i * (bh + gap), x + bw, top + i * (bh + gap) + bh);
            float rad = dp(16);
            p.setColor(sel ? Theme.CARD_SEL : Theme.CARD);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sel ? dp(2.8f) : dp(1.2f));
            p.setColor(sel ? FOCUS_COLOR : Theme.LINE);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);

            tp.setTextAlign(Paint.Align.LEFT);
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(17));
            tp.setColor(Theme.TXT);
            canvas.drawText(CHOICE_TITLE[i], x + dp(22), r.top + dp(27), tp);

            tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tp.setTextSize(dp(12));
            tp.setColor(sel ? 0xFFDCE8F6 : Theme.TXT_DIM);
            canvas.drawText(CHOICE_SUB[i], x + dp(22), r.top + dp(49), tp);

            if (sel) {
                // 右侧小指示三角
                float ax = x + bw - dp(26), ay = r.top + bh / 2;
                Path t = new Path();
                t.moveTo(ax - dp(4), ay - dp(6));
                t.lineTo(ax + dp(6), ay);
                t.lineTo(ax - dp(4), ay + dp(6));
                t.close();
                p.setColor(FOCUS_COLOR);
                canvas.drawPath(t, p);
            }
        }

        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.TXT_DIM);
        canvas.drawText(L.t("↑↓ 选择 · A 确认 · B 保持锁定"), cx, h - dp(16), tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private String ellipsize(String s, float maxW) {
        if (s == null) return "";
        if (tp.measureText(s) <= maxW) return s;
        return TextUtils.ellipsize(s, tp, Math.max(0, maxW), TextUtils.TruncateAt.END).toString();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int w = getWidth(), h = getHeight();
        if (w <= 0) return super.onTouchEvent(ev);
        if (ev.getActionMasked() != MotionEvent.ACTION_UP) return true;
        if (mode == MODE_LOCK) {
            if (listener != null) listener.onUnlockRequest();
            return true;
        }
        float y = ev.getY(), x = ev.getX();
        float top = dp(126), bh = dp(64), gap = dp(13), bx = dp(74);
        if (x < bx || x > w - bx) return true;
        for (int i = 0; i < 3; i++) {
            float t = top + i * (bh + gap);
            if (y >= t && y <= t + bh) {
                focus = i;
                invalidate();
                if (listener != null) listener.onChoose(i);
                break;
            }
        }
        return true;
    }
}
