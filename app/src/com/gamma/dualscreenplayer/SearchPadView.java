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
import java.util.Locale;

/**
 * 片单内搜索覆盖层（v1.88）：整页自绘的屏幕键盘，方向键移动 / A 输入，
 * 支持片名、拼音全拼、拼音首字母（如 aqjz → 安全警长）。
 *
 * 输入过程中下方实时显示前几条匹配标题；A 在「确定」上 = 应用过滤并关掉，B = 取消。
 * 快捷键：X 退格，Y 清空；手指也可以直接点按键。
 */
public class SearchPadView extends View {

    public interface Listener {
        /** 查询词变化：调用方刷新预览（setMatches）。 */
        void onQueryChanged(String q);

        /** 按「确定」：把过滤条件应用到片单列表。 */
        void onConfirm(String q);

        /** B / 返回：不应用过滤，直接关掉。 */
        void onCancel();
    }

    private static final String[] KEYS = {
            "A", "B", "C", "D", "E", "F", "G", "H", "I", "J",
            "K", "L", "M", "N", "O", "P", "Q", "R", "S", "T",
            "U", "V", "W", "X", "Y", "Z", "0", "1", "2", "3",
            "4", "5", "6", "7", "8", "9", L.t("退格"), L.t("清空"), L.t("确定")
    };

    private final Listener listener;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path tri = new Path();
    private final StringBuilder query = new StringBuilder();
    private final List<String> preview = new ArrayList<String>();
    private int focus = 0;
    private String title = "";
    private int matchCount = 0;
    private int totalCount = 0;

    public SearchPadView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setClickable(true);
        // v2.04：铺满全屏的自绘 View 不接焦点，免得按键一来整屏被系统焦点高亮刷白
        setFocusable(false);
        setFocusableInTouchMode(false);
        setDefaultFocusHighlightEnabled(false);
    }

    private float dp(float v) {
        return v * (960f / 522f);
    }

    /** 打开时复位：标题 +（可选）回填上次查询词。 */
    public void reset(String titleText, String initial) {
        title = titleText == null ? "" : titleText;
        query.setLength(0);
        if (initial != null && initial.length() > 0 && initial.length() <= 18) {
            query.append(initial.toLowerCase(Locale.ROOT));
        }
        focus = 0;
        preview.clear();
        matchCount = 0;
        totalCount = 0;
        invalidate();
    }

    public String query() {
        return query.toString();
    }

    /** 实时预览：匹配到的前几条标题 + 匹配数 / 总数。 */
    public void setMatches(List<String> titles, int count, int total) {
        preview.clear();
        if (titles != null) {
            for (int i = 0; i < titles.size() && i < 4; i++) preview.add(titles.get(i));
        }
        matchCount = Math.max(0, count);
        totalCount = Math.max(0, total);
        invalidate();
    }

    /* ---------------- 按键处理 ---------------- */

    public boolean nav(int keyCode) {
        int n = KEYS.length;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                focus = (focus - 1 + n) % n;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                focus = (focus + 1) % n;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP: {
                int col = focus % 10, row = focus / 10;
                int nr = (row + 3) % 4;
                int idx = nr * 10 + col;
                if (idx >= n) idx = n - 1;
                focus = idx;
                invalidate();
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                int col = focus % 10, row = focus / 10;
                int nr = (row + 1) % 4;
                int idx = nr * 10 + col;
                if (idx >= n) idx = n - 1;
                focus = idx;
                invalidate();
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                press(focus);
                return true;
            case KeyEvent.KEYCODE_BUTTON_X:
                backspace();
                return true;
            case KeyEvent.KEYCODE_BUTTON_Y:
                clearAll();
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_BUTTON_B:
                if (listener != null) listener.onCancel();
                return true;
            default:
                return true;
        }
    }

    private void press(int i) {
        if (i < 0 || i >= KEYS.length) return;
        String k = KEYS[i];
        if (L.t("退格").equals(k)) {
            backspace();
            return;
        }
        if (L.t("清空").equals(k)) {
            clearAll();
            return;
        }
        if (L.t("确定").equals(k)) {
            if (listener != null) listener.onConfirm(query.toString());
            return;
        }
        if (query.length() >= 18) return;
        query.append(k.toLowerCase(Locale.ROOT));
        if (listener != null) listener.onQueryChanged(query.toString());
        invalidate();
    }

    private void backspace() {
        if (query.length() == 0) return;
        query.setLength(query.length() - 1);
        if (listener != null) listener.onQueryChanged(query.toString());
        invalidate();
    }

    private void clearAll() {
        if (query.length() == 0) return;
        query.setLength(0);
        if (listener != null) listener.onQueryChanged(query.toString());
        invalidate();
    }

    /* ---------------- 触摸 ---------------- */

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int w = getWidth();
        if (w <= 0) return super.onTouchEvent(ev);
        if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
            float kw = keyW(w), kh = keyH(), gx = gapX(), gy = gapY(), px0 = padX();
            float x = ev.getX(), y = ev.getY();
            if (x < px0 || y < gridTop()) return true;
            int col = (int) ((x - px0) / (kw + gx));
            int row = (int) ((y - gridTop()) / (kh + gy));
            if (col < 0 || col > 9 || row < 0 || row > 3) return true;
            float lx = px0 + col * (kw + gx), ly = gridTop() + row * (kh + gy);
            if (x - lx > kw || y - ly > kh) return true;
            int idx = row * 10 + col;
            if (idx >= 0 && idx < KEYS.length) {
                focus = idx;
                press(idx);
            }
        }
        return true;
    }

    /* ---------------- 布局 ---------------- */

    private float padX() {
        return dp(22);
    }

    private float gridTop() {
        return dp(250);
    }

    private float keyH() {
        return dp(46);
    }

    private float gapX() {
        return dp(6);
    }

    private float gapY() {
        return dp(8);
    }

    private float keyW(int w) {
        return (w - 2 * padX() - 9 * gapX()) / 10f;
    }

    private final RectF kr = new RectF();

    private RectF keyRect(int i, int w) {
        int row = i / 10, col = i % 10;
        float kw = keyW(w), kh = keyH();
        float x = padX() + col * (kw + gapX());
        float y = gridTop() + row * (kh + gapY());
        kr.set(x, y, x + kw, y + kh);
        return kr;
    }

    /* ---------------- 绘制 ---------------- */

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float x0 = padX();
        float innerW = w - 2 * x0;

        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF22314A, Theme.BG, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setColor(0x128AD6FF);
        canvas.drawCircle(w * 0.92f, 0, w * 0.3f, p);
        p.setColor(0x0F5FD08A);
        canvas.drawCircle(w * 0.05f, h, w * 0.26f, p);

        // 顶部小标签 + 标题
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(11f));
        tp.setColor(Theme.ACCENT_TXT);
        String pill = L.t("片单搜索");
        float pw = tp.measureText(pill) + dp(22), ph = dp(21);
        r.set(x0, dp(12), x0 + pw, dp(12) + ph);
        p.setColor(0xFF2A3E59);
        canvas.drawRoundRect(r, ph / 2, ph / 2, p);
        Paint.FontMetrics fm = tp.getFontMetrics();
        canvas.drawText(pill, x0 + dp(11), dp(12) + ph / 2 - (fm.ascent + fm.descent) / 2, tp);

        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(18));
        tp.setColor(Theme.TXT);
        String t = L.t("在「") + title + L.t("」里搜索");
        canvas.drawText(ellipsize(t, innerW), x0, dp(53), tp);

        // 查询框
        float qTop = dp(62), qH = dp(46);
        r.set(x0, qTop, x0 + innerW, qTop + qH);
        p.setColor(0xFF182A40);
        canvas.drawRoundRect(r, dp(14), dp(14), p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.6f));
        p.setColor(0xFF4A729F);
        canvas.drawRoundRect(r, dp(14), dp(14), p);
        p.setStyle(Paint.Style.FILL);

        String qs = query.toString();
        if (qs.isEmpty()) {
            tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tp.setTextSize(dp(13.5f));
            tp.setColor(0xFF7E93AE);
            String hold = L.t("输入片名 / 拼音全拼 / 首字母（如 aqjz → 安全警长）");
            Paint.FontMetrics hfm = tp.getFontMetrics();
            canvas.drawText(ellipsize(hold, innerW - dp(28)), x0 + dp(14),
                    qTop + qH / 2 - (hfm.ascent + hfm.descent) / 2, tp);
        } else {
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tp.setTextSize(dp(20));
            tp.setColor(0xFFFFFFFF);
            String show = qs.toUpperCase(Locale.ROOT) + "▏";
            Paint.FontMetrics qfm = tp.getFontMetrics();
            canvas.drawText(ellipsize(show, innerW - dp(150)), x0 + dp(14),
                    qTop + qH / 2 - (qfm.ascent + qfm.descent) / 2, tp);
        }
        if (totalCount > 0) {
            String cnt = L.t("匹配 ") + matchCount + " / " + totalCount + L.t(" 集");
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(12));
            tp.setColor(matchCount > 0 ? Theme.ACCENT_TXT : 0xFF93A6BE);
            tp.setTextAlign(Paint.Align.RIGHT);
            Paint.FontMetrics cfm = tp.getFontMetrics();
            canvas.drawText(cnt, x0 + innerW - dp(14),
                    qTop + qH / 2 - (cfm.ascent + cfm.descent) / 2, tp);
            tp.setTextAlign(Paint.Align.LEFT);
        }

        // 预览框
        float pvTop = dp(116), pvBot = dp(236);
        r.set(x0, pvTop, x0 + innerW, pvBot);
        p.setColor(0xFF1A2B40);
        canvas.drawRoundRect(r, dp(12), dp(12), p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.1f));
        p.setColor(0xFF31465F);
        canvas.drawRoundRect(r, dp(12), dp(12), p);
        p.setStyle(Paint.Style.FILL);

        if (preview.isEmpty()) {
            tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tp.setTextSize(dp(12.5f));
            tp.setColor(0xFF7E93AE);
            String l1 = qs.isEmpty() ? L.t("支持：中文片名 · 拼音全拼 · 拼音首字母") : L.t("没有找到匹配「") + qs + L.t("」的集");
            String l2 = qs.isEmpty() ? L.t("例：输入 anquan 或 aqjz 都能找到「安全警长…」") : L.t("按 X 退格改一下，或按 Y 清空重输");
            Paint.FontMetrics efm = tp.getFontMetrics();
            float cyMid = (pvTop + pvBot) / 2f;
            canvas.drawText(ellipsize(l1, innerW - dp(28)), x0 + dp(14), cyMid - dp(10), tp);
            tp.setColor(0xFF62778F);
            canvas.drawText(ellipsize(l2, innerW - dp(28)), x0 + dp(14), cyMid + dp(14), tp);
        } else {
            float lineH = dp(24);
            float ty = pvTop + dp(9);
            for (int i = 0; i < preview.size(); i++) {
                String line = (i == 0 ? "▶ " : "· ") + preview.get(i);
                tp.setTypeface(Typeface.create(i == 0 ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
                tp.setTextSize(dp(12.5f));
                tp.setColor(i == 0 ? 0xFFFFFFFF : 0xFFC5D3E6);
                Paint.FontMetrics lfm = tp.getFontMetrics();
                float base = ty + lineH / 2 - (lfm.ascent + lfm.descent) / 2;
                canvas.drawText(ellipsize(line, innerW - dp(28)), x0 + dp(14), base, tp);
                ty += lineH;
            }
            if (matchCount > preview.size()) {
                tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                tp.setTextSize(dp(10.5f));
                tp.setColor(0xFF7E93AE);
                tp.setTextAlign(Paint.Align.RIGHT);
                canvas.drawText(L.t("还有 ") + (matchCount - preview.size()) + L.t(" 集 · 按「确定」查看全部"),
                        x0 + innerW - dp(14), pvBot - dp(8), tp);
                tp.setTextAlign(Paint.Align.LEFT);
            }
        }

        // 屏幕键盘 10 列 × 4 行
        float kw = keyW(w), kh = keyH();
        for (int i = 0; i < KEYS.length; i++) {
            RectF k = keyRect(i, w);
            String lab = KEYS[i];
            boolean sel = i == focus;
            boolean special = i >= 36;
            boolean ok = L.t("确定").equals(lab);
            float rad = dp(11);
            r.set(k);
            p.setColor(ok ? (sel ? 0xFF3FA377 : 0xFF2E7358) : (special ? (sel ? 0xFF3B567A : 0xFF283C58)
                    : (sel ? 0xFF2F5280 : 0xFF223650)));
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sel ? dp(2.6f) : dp(1.1f));
            p.setColor(sel ? (ok ? 0xFF9FEDB2 : Theme.ACCENT) : (ok ? 0xFF4FBF95 : 0xFF3B5578));
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);

            tp.setTypeface(Typeface.create("sans-serif-medium", sel || !special ? Typeface.BOLD : Typeface.NORMAL));
            tp.setTextSize(special ? dp(12.5f) : dp(17));
            tp.setColor(ok ? 0xFFFFFFFF : (sel ? 0xFFEAF4FF : 0xFFD3E0F0));
            tp.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics kfm = tp.getFontMetrics();
            canvas.drawText(lab, k.centerX(), k.centerY() - (kfm.ascent + kfm.descent) / 2, tp);
            tp.setTextAlign(Paint.Align.LEFT);
        }

        // 底部操作提示
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(11.5f));
        tp.setColor(Theme.TXT_DIM);
        tp.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(L.t("方向键 移动 · A 输入 · X 退格 · Y 清空 · B 取消"),
                w / 2f, h - dp(10), tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private String ellipsize(String s, float maxW) {
        if (s == null) return "";
        if (tp.measureText(s) <= maxW) return s;
        return TextUtils.ellipsize(s, tp, Math.max(0, maxW), TextUtils.TruncateAt.END).toString();
    }
}
