package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * 圆角进度卡（自绘）：粗轨道 + 大滑块 + 卡内左右时间。
 * 单屏控制台（ControlView）和双屏面板（DualView）共用同一张卡，两处手感/外观完全一致。
 *
 * 触摸规则：
 *   · 轻点轨道任意位置 → 跳到那一点并提交；
 *   · 按住拖动 → 按「相对位移」调进度（不会因为按下瞬间偏离手指而跳变）；
 *   · 手柄 ←→ 由宿主调 nudge 微调（不走这里）。
 */
public class SeekCard extends View {

    public interface Listener {
        /** 拖动中 / 点按后（0..1000）。 */
        void onSeekMove(int progress);

        /** 手指按下（宿主可据此暂停回写进度）。 */
        void onSeekStart();

        /** 松手 / 点按完成：提交跳转（0..1000）。 */
        void onSeekEnd(int progress);
    }

    private final float scale;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private int progress = 0;
    private long curMs = 0, totalMs = 0;
    private Listener cb;
    private boolean tracking;
    private boolean moved;
    private boolean focused;
    private float downX;
    private int downProg;

    public SeekCard(Context c, float scale) {
        super(c);
        this.scale = scale;
        setClickable(true);
        setFocusable(false);
        setFocusableInTouchMode(false);
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
    }

    public void setListener(Listener l) {
        cb = l;
    }

    /** 外部设定进度（0..1000）。拖拽中由宿主自行跳过，别抢手指。 */
    public void setProgress(int pr) {
        int nv = Math.max(0, Math.min(1000, pr));
        if (nv == progress) return;
        progress = nv;
        invalidate();
    }

    public int getProgress() {
        return progress;
    }

    public void setTimes(long posMs, long durMs) {
        curMs = Math.max(0, posMs);
        totalMs = Math.max(0, durMs);
        invalidate();
    }

    /** 手指正按着（拖或点）。宿主刷新进度前先看这个。 */
    public boolean isTracking() {
        return tracking;
    }

    public void setFocused(boolean on) {
        if (focused == on) return;
        focused = on;
        invalidate();
    }

    private float dp(float v) {
        return v * scale;
    }

    private float laneL() {
        return dp(16);
    }

    private float laneR() {
        return Math.max(laneL() + dp(10), getWidth() - dp(16));
    }

    private float laneY() {
        return dp(21);
    }

    private int progAt(float x) {
        float l = laneL(), rr = laneR();
        if (rr <= l) return 0;
        float ratio = (x - l) / (rr - l);
        return (int) Math.max(0, Math.min(1000, ratio * 1000f));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setAlpha(255);

        // 卡片底
        r.set(0, 0, w, h);
        p.setColor(Theme.CARD);
        canvas.drawRoundRect(r, dp(16), dp(16), p);
        if (focused) {
            r.set(dp(1.5f), dp(1.5f), w - dp(1.5f), h - dp(1.5f));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(2.4f));
            p.setColor(Theme.ACCENT);
            canvas.drawRoundRect(r, dp(15), dp(15), p);
            p.setStyle(Paint.Style.FILL);
            r.set(0, 0, w, h);
        }

        float l = laneL(), rr = laneR(), y = laneY();
        float lh = dp(11);
        // 轨道
        p.setColor(Theme.BTN);
        canvas.drawRoundRect(l, y - lh / 2f, rr, y + lh / 2f, lh / 2f, lh / 2f, p);
        float ratio = progress / 1000f;
        float kx = l + (rr - l) * ratio;
        // 已播段
        if (ratio > 0f) {
            p.setColor(Theme.BLUE);
            float end = Math.max(l + lh, kx);
            canvas.drawRoundRect(l, y - lh / 2f, end, y + lh / 2f, lh / 2f, lh / 2f, p);
        }
        // 滑块：外圈淡光 + 亮环 + 白芯
        float kR = dp(11) * ((tracking && moved) ? 1.15f : 1f);
        p.setColor(0x335FA9F0);
        canvas.drawCircle(kx, y, kR + dp(5), p);
        p.setColor(Theme.ACCENT);
        canvas.drawCircle(kx, y, kR, p);
        p.setColor(Theme.TXT);
        canvas.drawCircle(kx, y, dp(5) * ((tracking && moved) ? 1.15f : 1f), p);

        // 时间（卡内左右）
        tp.setTextSize(dp(12.5f));
        tp.setColor(Theme.TXT_MED);
        tp.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(fmt(curMs), l + dp(2), h - dp(11), tp);
        tp.setColor(Theme.TXT_DIM);
        tp.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(fmt(totalMs), rr - dp(2), h - dp(11), tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downProg = progress;
                tracking = true;
                moved = false;
                if (cb != null) cb.onSeekStart();
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getX() - downX;
                if (!moved && Math.abs(dx) > dp(6)) moved = true;
                if (moved) {
                    float len = Math.max(1f, laneR() - laneL());
                    int pr = (int) Math.max(0, Math.min(1000, downProg + dx * 1000f / len));
                    if (pr != progress) {
                        progress = pr;
                        invalidate();
                        if (cb != null) cb.onSeekMove(progress);
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                boolean wasMoved = moved;
                tracking = false;
                moved = false;
                if (wasMoved) {
                    if (cb != null) cb.onSeekEnd(progress);
                } else {
                    progress = progAt(ev.getX());
                    invalidate();
                    if (cb != null) cb.onSeekMove(progress);
                    if (cb != null) cb.onSeekEnd(progress);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                tracking = false;
                moved = false;
                invalidate();
                return true;
        }
        return super.onTouchEvent(ev);
    }

    static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, sec)
                : String.format("%02d:%02d", m, sec);
    }
}
