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

import java.util.ArrayList;
import java.util.List;

/**
 * 家长设置（儿童守护）：叠在下屏最上层的整页覆盖层。
 *
 * 行式卡片：↑↓ 选行、←→ 调值、A 修改/确认、B 关闭。
 * 三处入口（都要家长密码）：① 首次设置第 3 步「定好时间计划」；② 场景层 → 儿童守护 → 家长设置；
 * ③ 儿童模式卡片墙上按 R2 / 点右下角「R2 家长设置」。孩子端没有免密入口。
 */
public class KidSettingsView extends View {

    public interface Listener {
        /** dir: 0 = 确认/进入，-1 = 左调，+1 = 右调。 */
        void onItem(int index, int dir);

        void onClose();
    }

    public static class Item {
        public String title;
        public String sub;
        public String value;
        public boolean adjust;

        public Item(String title, String sub, String value, boolean adjust) {
            this.title = title;
            this.sub = sub;
            this.value = value;
            this.adjust = adjust;
        }
    }

    private static final int FOCUS_COLOR = 0xFFF6C445;

    private final Listener listener;
    private final List<Item> items = new ArrayList<Item>();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private int focus = 0;
    private static final String DEF_PILL = L.t("家长设置");
    private static final String DEF_TITLE = L.t("儿童守护 · 家长设置");
    private static final String DEF_SUB = L.t("改片单、改时长、改密码都在这里 · 需要家长密码");
    private static final String DEF_HINT = L.t("↑↓ 选择 · ←→ 调整 · A 确认 · B 关闭");
    private String hPill = DEF_PILL;
    private String hTitle = DEF_TITLE;
    private String hSub = DEF_SUB;
    private String hHint = DEF_HINT;

    public KidSettingsView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setClickable(true);
        // v2.04：铺满全屏的自绘 View 不接焦点，免得按键一来整屏被系统焦点高亮刷白
        setFocusable(false);
        setFocusableInTouchMode(false);
        setDefaultFocusHighlightEnabled(false);
    }

    /** 换页眉文案（首次设置的「时间计划」页 / 儿童模式内打开的家长设置共用这一层）。 */
    public void setHeader(String pill, String title, String sub, String hint) {
        hPill = pill == null ? "" : pill;
        hTitle = title == null ? "" : title;
        hSub = sub == null ? "" : sub;
        hHint = hint == null ? "" : hint;
        invalidate();
    }

    /** 恢复默认页眉（家长设置）。 */
    public void resetHeader() {
        hPill = DEF_PILL;
        hTitle = DEF_TITLE;
        hSub = DEF_SUB;
        hHint = DEF_HINT;
        invalidate();
    }

    private float dp(float v) {
        return v * (960f / 522f);
    }

    public void setItems(List<Item> list) {
        items.clear();
        if (list != null) items.addAll(list);
        if (focus >= items.size()) focus = Math.max(0, items.size() - 1);
        invalidate();
    }

    public void setFocus(int idx) {
        focus = Math.max(0, Math.min(idx, Math.max(0, items.size() - 1)));
        invalidate();
    }

    public boolean nav(int keyCode) {
        if (items.isEmpty()) return true;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                focus = (focus > 0) ? focus - 1 : items.size() - 1;   // 首尾回滚
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                focus = (focus < items.size() - 1) ? focus + 1 : 0;   // 首尾回滚
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (items.get(focus).adjust && listener != null) listener.onItem(focus, -1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (items.get(focus).adjust && listener != null) listener.onItem(focus, 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (listener != null) listener.onItem(focus, 0);
                return true;
        }
        return false;
    }

    /* ---------------- 尺寸 ---------------- */

    private float marginX() {
        return dp(26);
    }

    private float listTop() {
        return dp(86);
    }

    private float rowH() {
        return dp(52);
    }

    private float rowGap() {
        return dp(6);
    }

    private float rowTop(int i) {
        return listTop() + i * (rowH() + rowGap());
    }

    /* ---------------- 绘制 ---------------- */

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF22314A, Theme.BG, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setColor(0x128AD6FF);
        canvas.drawCircle(w * 0.93f, 0, w * 0.3f, p);

        float x = marginX();

        // 顶部小标签
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(11.5f));
        tp.setColor(Theme.ACCENT_TXT);
        float pw = tp.measureText(hPill) + dp(22), ph = dp(22);
        r.set(x, dp(16), x + pw, dp(16) + ph);
        p.setColor(0xFF2A3E59);
        canvas.drawRoundRect(r, ph / 2, ph / 2, p);
        Paint.FontMetrics fm = tp.getFontMetrics();
        canvas.drawText(hPill, x + dp(11), dp(16) + ph / 2 - (fm.ascent + fm.descent) / 2, tp);

        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(21));
        tp.setColor(Theme.TXT);
        canvas.drawText(hTitle, x, dp(58), tp);

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(ellipsize(hSub, w - 2 * x), x, dp(77), tp);

        // 行
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            boolean sel = i == focus;
            float top = rowTop(i);
            r.set(x, top, w - x, top + rowH());
            float rad = dp(14);
            p.setColor(sel ? Theme.CARD_SEL : Theme.CARD);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sel ? dp(2.6f) : dp(1.2f));
            p.setColor(sel ? FOCUS_COLOR : Theme.LINE);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);

            // 标题
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(16));
            tp.setColor(Theme.TXT);
            float ty = it.sub == null || it.sub.isEmpty() ? top + rowH() / 2 - (tp.getFontMetrics().ascent + tp.getFontMetrics().descent) / 2 : top + dp(23);
            canvas.drawText(it.title, x + dp(16), ty, tp);

            // 副标题
            if (it.sub != null && !it.sub.isEmpty()) {
                tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                tp.setTextSize(dp(11.5f));
                tp.setColor(sel ? 0xFFD9E6F5 : Theme.TXT_DIM);
                String sub = it.sub;
                float maxSub = (w - 2 * x) - dp(170);
                canvas.drawText(ellipsize(sub, maxSub), x + dp(16), top + dp(42), tp);
            }

            // 右侧值 + 可调箭头
            if (it.value != null && !it.value.isEmpty()) {
                tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tp.setTextSize(dp(15));
                tp.setColor(sel ? 0xFFEAF4FF : Theme.ACCENT_TXT);
                tp.setTextAlign(Paint.Align.RIGHT);
                float vx = w - x - (it.adjust ? dp(38) : dp(16));
                Paint.FontMetrics vfm = tp.getFontMetrics();
                canvas.drawText(it.value, vx, top + rowH() / 2 - (vfm.ascent + vfm.descent) / 2, tp);
                tp.setTextAlign(Paint.Align.LEFT);
            }
            if (it.adjust) {
                float ax = w - x - dp(13);
                float ay = top + rowH() / 2;
                int ac = sel ? FOCUS_COLOR : Theme.TXT_DIM;
                drawArrow(canvas, ax - dp(12), ay, -1, ac);
                drawArrow(canvas, ax, ay, 1, ac);
            }
        }

        // 底部提示
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.TXT_DIM);
        tp.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(hHint, w / 2f, h - dp(10), tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private void drawArrow(Canvas canvas, float cx, float cy, int dir, int color) {
        float s = dp(4.5f);
        Path t = new Path();
        if (dir < 0) {
            t.moveTo(cx + s * 0.6f, cy - s);
            t.lineTo(cx - s * 0.7f, cy);
            t.lineTo(cx + s * 0.6f, cy + s);
        } else {
            t.moveTo(cx - s * 0.6f, cy - s);
            t.lineTo(cx + s * 0.7f, cy);
            t.lineTo(cx - s * 0.6f, cy + s);
        }
        t.close();
        p.setColor(color);
        canvas.drawPath(t, p);
    }

    private String ellipsize(String s, float maxW) {
        if (s == null) return "";
        if (tp.measureText(s) <= maxW) return s;
        return TextUtils.ellipsize(s, tp, Math.max(0, maxW), TextUtils.TruncateAt.END).toString();
    }

    /* ---------------- 触摸 ---------------- */

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int w = getWidth();
        if (w <= 0) return super.onTouchEvent(ev);
        if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
            float y = ev.getY();
            for (int i = 0; i < items.size(); i++) {
                float top = rowTop(i);
                if (y >= top - rowGap() / 2 && y <= top + rowH() + rowGap() / 2) {
                    focus = i;
                    invalidate();
                    if (listener != null) listener.onItem(i, 0);
                    break;
                }
            }
            return true;
        }
        return true;
    }

    /** 当前聚焦项索引。 */
    public int focusIndex() {
        return focus;
    }
}
