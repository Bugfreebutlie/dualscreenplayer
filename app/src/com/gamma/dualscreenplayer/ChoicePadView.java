package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * 下屏可视化「选择菜单」（v1.79）：替代原生 AlertDialog 的条目列表。
 *
 * 原来「片单菜单 / 新建列表 / 建列表方式」用的是系统 AlertDialog，只能触摸点选，
 * 手柄方向键和 A 落不到条目上。这里统一改成叠在下屏最上层的自绘整页：
 * ↑↓ 选条目、A 确认、B 取消，手指点条目也能直接选。
 */
public class ChoicePadView extends View {

    public interface Listener {
        void onPick(int index);

        void onCancel();
    }

    private final Listener listener;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    private String title = "";
    private String sub = "";
    private String[] items = new String[0];
    private int focus = 0;

    private static final int FOCUS_BG = 0xFF2C476F;
    private static final int FOCUS_LINE = 0xFF8AD6FF;

    public ChoicePadView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setClickable(true);
        // v2.04：整页自绘视图 setClickable 后默认可聚焦；一按方向键系统退出触摸模式、
        // 把焦点给到这层铺满全屏的 View，并叠一层 12% 白的「默认焦点高亮」
        // （framework 的 default_focus_highlight）→ 整屏发白。就是用户报的
        // 「进去更多一按按键就屏幕变白」。按键本来就由 Activity.handleKey 统一分发，不需要焦点。
        setFocusable(false);
        setFocusableInTouchMode(false);
        setDefaultFocusHighlightEnabled(false);
    }

    private float dp(float v) {
        return v * (960f / 522f);
    }

    public void setContent(String title, String sub, String[] items) {
        this.title = title == null ? "" : title;
        this.sub = sub == null ? "" : sub;
        this.items = items == null ? new String[0] : items.clone();
        focus = 0;
        invalidate();
    }

    public boolean nav(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (items.length > 0) {
                    focus = (focus + items.length - 1) % items.length;
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (items.length > 0) {
                    focus = (focus + 1) % items.length;
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (focus >= 0 && focus < items.length && listener != null) listener.onPick(focus);
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BACK:
                if (listener != null) listener.onCancel();
                return true;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
            int hit = rowAt(ev.getX(), ev.getY());
            if (hit >= 0 && hit < items.length) {
                if (listener != null) listener.onPick(hit);
            }
            return true;
        }
        return true;
    }

    /* ---------------- 布局 ---------------- */

    private float marginX() {
        return dp(40);
    }

    private float rowH() {
        return dp(48);
    }

    private float rowGap() {
        return dp(8);
    }

    private float listTop() {
        return dp(104);
    }

    private float rowTop(int i) {
        return listTop() + i * (rowH() + rowGap());
    }

    private int rowAt(float x, float y) {
        int w = getWidth();
        if (x < marginX() || x > w - marginX()) return -1;
        for (int i = 0; i < items.length; i++) {
            float top = rowTop(i);
            if (y >= top && y <= top + rowH()) return i;
        }
        return -1;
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
        // 小标签
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(11.5f));
        tp.setColor(Theme.ACCENT_TXT);
        String pill = L.t("选择");
        float pw = tp.measureText(pill) + dp(22), ph = dp(22);
        r.set(x, dp(14), x + pw, dp(14) + ph);
        p.setColor(0xFF2A3E59);
        canvas.drawRoundRect(r, ph / 2, ph / 2, p);
        Paint.FontMetrics fm = tp.getFontMetrics();
        canvas.drawText(pill, x + dp(11), dp(14) + ph / 2 - (fm.ascent + fm.descent) / 2, tp);

        // 标题
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(20));
        tp.setColor(Theme.TXT);
        canvas.drawText(ellipsize(title, w - 2 * x), x, dp(60), tp);

        // 副标题 / 操作提示
        String s = (sub == null || sub.isEmpty()) ? L.t("↑↓ 选择 · A 确认 · B 取消") : sub;
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(11.5f));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(ellipsize(s, w - 2 * x), x, dp(80), tp);

        // 条目
        for (int i = 0; i < items.length; i++) {
            boolean sel = i == focus;
            float top = rowTop(i);
            // 防止条目太多超出屏幕：滚动式裁掉底部（正常最多 6 条不会超）
            r.set(x, top, w - x, top + rowH());
            float rad = dp(12);
            p.setColor(sel ? FOCUS_BG : Theme.CARD);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sel ? dp(2.4f) : dp(1.1f));
            p.setColor(sel ? FOCUS_LINE : Theme.LINE);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);

            // 序号圆点
            float cx = x + dp(22), cy = top + rowH() / 2;
            p.setColor(sel ? FOCUS_LINE : 0xFF33465F);
            canvas.drawCircle(cx, cy, dp(11), p);
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tp.setTextSize(dp(11.5f));
            tp.setColor(sel ? 0xFF10243C : 0xFFD6E0EF);
            tp.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics nfm = tp.getFontMetrics();
            canvas.drawText(String.valueOf(i + 1), cx, cy - (nfm.ascent + nfm.descent) / 2, tp);
            tp.setTextAlign(Paint.Align.LEFT);

            // 文本
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(14.5f));
            tp.setColor(sel ? 0xFFFFFFFF : 0xFFD6E0EF);
            Paint.FontMetrics tfm = tp.getFontMetrics();
            canvas.drawText(ellipsize(items[i], w - 2 * x - dp(64)),
                    x + dp(44), cy - (tfm.ascent + tfm.descent) / 2, tp);
        }
    }

    private String ellipsize(String s, float maxW) {
        if (s == null) return "";
        if (tp.measureText(s) <= maxW) return s;
        return TextUtils.ellipsize(s, tp, Math.max(0, maxW), TextUtils.TruncateAt.END).toString();
    }
}
