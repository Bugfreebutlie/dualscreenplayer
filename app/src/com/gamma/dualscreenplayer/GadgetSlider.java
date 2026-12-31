package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * 亮度 / 音量滑条卡片（自绘，单屏控制台与双源面板共用）。
 *
 * 为什么不用系统 SeekBar：
 *   · 旧版是两条竖排的细线，左边挤一个固定宽度的文字标签，横向拉满整屏，比例很难看；
 *   · SeekBar 整行都是点击区，手指/误碰点在轨道任意位置，数值会瞬间跳到那个点，
 *     紧挨着大播放键时特别容易被误触到全黑或静音。
 *
 * 现在做成两张并排的圆角卡片：上行「名称 + 大号百分比」，下行粗轨道 + 大圆滑块。
 * 触摸只认「从按下点开始的水平相对拖动」：轻点、误碰都不改数值，必须拖过阈值才生效；
 * 手柄则用 ←→ 每次 ±1 档（5%），由外部焦点环高亮当前卡片。
 */
public class GadgetSlider extends View {

    public interface Listener {
        /** 用户拖动 / 手柄步进导致数值变化。 */
        void onValueChanged(GadgetSlider s, int value);

        /** 手指开始/结束有效拖动（外部用来暂停回写、延迟收起面板）。 */
        void onDragState(GadgetSlider s, boolean dragging);
    }

    private final float scale;
    private String name;
    private final int min;
    private final int max;
    private final int step;

    private int value;
    private boolean focused;
    private Listener listener;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF card = new RectF();
    private final RectF track = new RectF();
    private final RectF fill = new RectF();

    private float downX, downY;
    private int downValue;
    private boolean dragging;
    private float trackLeft, trackRight, trackCy, trackH, thumbR;
    private int slop;

    public GadgetSlider(Context c, float scale, String name, int min, int max, int step) {
        super(c);
        this.scale = scale;
        this.name = name;
        this.min = min;
        this.max = Math.max(min + step, max);
        this.step = Math.max(1, step);
        this.value = min;
        this.slop = (int) (8f * scale);
        setClickable(true);
        setFocusable(false);
        setFocusableInTouchMode(false);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    private float dp(float v) {
        return v * scale;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** v1.96：动态改标题（分路音量机型上音量卡随音源显示「音量·上屏 A / 下屏 B / 两屏」）。 */
    public void setName(String n) {
        if (n == null || n.equals(name)) return;
        name = n;
        invalidate();
    }

    public int getValue() {
        return value;
    }

    /** 外部同步数值（不回调 onValueChanged；保留外部给的精确读数，只有用户操作才按 5% 档走）。 */
    public void setValue(int v) {
        int nv = Math.max(min, Math.min(max, v));
        if (nv == value) return;
        value = nv;
        invalidate();
    }

    /** 手柄 ←→：±1 档。返回是否真的变了。 */
    public boolean step(int dir) {
        int nv = clampSnap(value + dir * step);
        if (nv == value) return false;
        value = nv;
        invalidate();
        if (listener != null) listener.onValueChanged(this, value);
        return true;
    }

    public void setFocusRing(boolean on) {
        if (focused == on) return;
        focused = on;
        invalidate();
    }

    private int clampSnap(int v) {
        int x = Math.max(min, Math.min(max, v));
        int steps = Math.round((x - min) / (float) step);
        x = min + steps * step;
        return Math.max(min, Math.min(max, x));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 卡片底
        float pad = dp(1.5f);
        card.set(pad, pad, w - pad, h - pad);
        float rad = dp(15);
        p.setStyle(Paint.Style.FILL);
        p.setColor(focused ? 0xFF2C405C : 0xFF263650);
        canvas.drawRoundRect(card, rad, rad, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(focused ? 2.4f : 1.1f));
        p.setColor(focused ? Theme.ACCENT : 0xFF3C516E);
        canvas.drawRoundRect(card, rad, rad, p);
        p.setStyle(Paint.Style.FILL);

        // 上行：名称 + 百分比
        float textLeft = dp(15);
        tp.setTextSize(dp(13.5f));
        tp.setColor(focused ? Theme.TXT : Theme.TXT_MED);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextAlign(Paint.Align.LEFT);
        Paint.FontMetrics fm = tp.getFontMetrics();
        float labelCy = dp(20);
        canvas.drawText(name, textLeft, labelCy - (fm.ascent + fm.descent) / 2f, tp);

        String val = value + "%";
        tp.setTextSize(dp(17));
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        // v2.06：没焦点时数值/进度条也压暗，只有光标落到的这张滑条卡才亮
        tp.setColor(focused ? Theme.ACCENT : 0xFF7EA0C8);
        tp.setTextAlign(Paint.Align.RIGHT);
        Paint.FontMetrics vfm = tp.getFontMetrics();
        canvas.drawText(val, w - dp(15), labelCy - (vfm.ascent + vfm.descent) / 2f, tp);
        tp.setTextAlign(Paint.Align.LEFT);

        // 下行：轨道 + 填充 + 大圆滑块
        float side = dp(15);
        thumbR = dp(12.5f);
        trackH = dp(9);
        trackLeft = side + thumbR;
        trackRight = w - side - thumbR;
        trackCy = h - dp(24);
        float frac = (value - min) / (float) (max - min);
        float cx = trackLeft + (trackRight - trackLeft) * frac;

        // 轨道底
        track.set(trackLeft, trackCy - trackH / 2f, trackRight, trackCy + trackH / 2f);
        p.setColor(0xFF3A4C67);
        canvas.drawRoundRect(track, trackH / 2f, trackH / 2f, p);

        // 已填充段
        if (cx > trackLeft) {
            fill.set(trackLeft, trackCy - trackH / 2f, cx, trackCy + trackH / 2f);
            p.setColor(focused ? Theme.ACCENT : 0xFF4E7FB5);
            canvas.drawRoundRect(fill, trackH / 2f, trackH / 2f, p);
        }

        // 滑块（外层淡光晕 + 白芯蓝边）
        p.setColor(0x335FA9F0);
        canvas.drawCircle(cx, trackCy, thumbR + dp(5), p);
        p.setColor(0xFFF3F8FF);
        canvas.drawCircle(cx, trackCy, thumbR, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(2.2f));
        p.setColor(focused ? Theme.ACCENT : 0xFF4E7FB5);
        canvas.drawCircle(cx, trackCy, thumbR, p);
        p.setStyle(Paint.Style.FILL);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                downValue = value;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (!dragging) {
                    if (Math.abs(dx) < slop) return true;
                    if (Math.abs(dy) > Math.abs(dx) * 1.2f) return true;   // 明显竖着划：不算调值
                    dragging = true;
                    if (listener != null) listener.onDragState(this, true);
                }
                float len = Math.max(1f, trackRight - trackLeft);
                float units = dx / len * ((max - min) / (float) step);
                int nv = clampSnap(downValue + Math.round(units) * step);
                if (nv != value) {
                    value = nv;
                    invalidate();
                    if (listener != null) listener.onValueChanged(this, value);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    if (listener != null) listener.onDragState(this, false);
                }
                return true;
        }
        return super.onTouchEvent(ev);
    }
}
