package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 儿童模式首页：动画卡片墙（自绘，整页 Canvas）。
 *
 * 头部常显：儿童守护胶囊 / 时钟 / 今日可看时长胶囊 + 一条「时间计划条」
 * （每日时长与已看、可看时段、连续观看休息），让家长一眼看清今天的安排（v1.77）。
 * 主体是 3 列大图卡片墙（真实首帧封面 / 彩色占位图 + 时长角标 + 标题条），
 * 亮黄描边表示当前选中；方向键在网格里移动、自动平滑滚动，A / 手指点卡片直接开播。
 * 底部右下角有「R2 家长设置」入口（可点，也可按手柄 R2），进去要输家长密码。
 *
 * 孩子端只有「选集」和「播放」两件事，没有列表编辑、没有来源切换。
 * 尺寸按 960/522 固定换算（两机下屏物理高度都是 960px），显示一致。
 */
public class KidHomeView extends View {

    public interface Listener {
        /** 选中卡片并确认播放。 */
        void onPick(File file);

        /** 点右下角「R2 家长设置」= 输家长密码后打开家长设置。 */
        void onSettings();
    }

    private static final class Item {
        File file;
        String name;
        Bitmap thumb;
        String dur;
    }

    private static final class Thumb {
        Bitmap bmp;
        String dur;
    }

    /** 缩略帧缓存（路径+修改时间+大小 -> 帧/时长），上限 36 张，跨页面保留。 */
    private static final LinkedHashMap<String, Thumb> CACHE =
            new LinkedHashMap<String, Thumb>(48, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Thumb> eldest) {
                    return size() > 36;
                }
            };

    /** 占位封面配色：{底, 亮色}，孩子看的画面用稍微明快一点的色。 */
    private static final int[][] PALETTE = {
            {0xFF3D5C9E, 0xFFB7D2FF},
            {0xFF6A4C9C, 0xFFD5BDFF},
            {0xFF2E7268, 0xFFA9F0CF},
            {0xFF8C6236, 0xFFFFD89A},
            {0xFF8A4866, 0xFFFFB9CF},
            {0xFF38708F, 0xFFB5E4FF},
    };

    private static final int FOCUS_COLOR = 0xFFF6C445;   // 暖黄描边（选中）
    private static final int CARD_BAR = 0xFF25344B;

    private final Listener listener;
    private final List<Item> items = new ArrayList<Item>();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    // v2.08：未选中卡片去饱和 + 压暗用（同 ShelfView）
    private static final ColorMatrixColorFilter DIM_FILTER = new ColorMatrixColorFilter(new ColorMatrix(new float[]{
            0.45f * 0.51f, 0.45f * 0.41f, 0.45f * 0.08f, 0, 0,
            0.45f * 0.51f, 0.45f * 0.41f, 0.45f * 0.08f, 0, 0,
            0.45f * 0.51f, 0.45f * 0.41f, 0.45f * 0.08f, 0, 0,
            0, 0, 0, 1, 0
    }));
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final RectF r2 = new RectF();
    private final android.graphics.Rect srcRect = new android.graphics.Rect();
    private final android.graphics.Rect dstRect = new android.graphics.Rect();
    private final Path clip = new Path();
    private final Matrix mx = new Matrix();

    private int focus = 0;
    private float scrollY = 0f;
    private float scrollTarget = 0f;
    private boolean animating = false;

    private static final java.text.SimpleDateFormat CLOCK_FMT =
            new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US);
    /** 右下角「R2 家长设置」按钮区域（触摸用）。 */
    private final RectF setRect = new RectF();

    private String folderName = "";
    private String chip = L.t("今日不限时");
    private String signature = "";
    private int loadGen = 0;
    private boolean loading = false;

    /* 拖拽滚动 */
    private float downX, downY, dragStartScroll;
    private boolean dragging;

    private final int cols = 3;

    public KidHomeView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setFocusable(false);
        setClickable(true);
    }

    private float dp(float v) {
        return v * (960f / 522f);
    }

    /* ---------------- 对外接口 ---------------- */

    public void setMeta(String folderName, String chip) {
        this.folderName = folderName == null ? "" : folderName;
        this.chip = chip == null ? "" : chip;
        invalidate();
    }

    public void setItems(List<File> files) {
        StringBuilder sb = new StringBuilder();
        List<Item> next = new ArrayList<Item>();
        if (files != null) {
            for (File f : files) {
                String key = cacheKey(f);
                sb.append(key).append('\n');
                Item it = new Item();
                it.file = f;
                it.name = f.getName();
                synchronized (CACHE) {
                    Thumb t = CACHE.get(key);
                    if (t != null) {
                        it.thumb = t.bmp;
                        it.dur = t.dur;
                    }
                }
                next.add(it);
            }
        }
        String sig = sb.toString();
        if (sig.equals(signature)) return;   // 片源没变，不重置选中与滚动
        signature = sig;
        items.clear();
        items.addAll(next);
        if (focus >= items.size()) focus = Math.max(0, items.size() - 1);
        scrollTarget = 0f;
        scrollY = 0f;
        ensureVisible(false);
        loadThumbs();
        invalidate();
    }

    public int focusIndex() {
        return focus;
    }

    /** 方向键导航；返回 true 表示按键已被消费。 */
    public boolean nav(int keyCode) {
        if (items.isEmpty()) return true;
        int old = focus;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (focus % cols > 0) focus--;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (focus % cols < cols - 1 && focus + 1 < items.size()) focus++;
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (focus - cols >= 0) focus -= cols;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (focus + cols < items.size()) focus += cols;
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (focus >= 0 && focus < items.size() && listener != null) {
                    listener.onPick(items.get(focus).file);
                }
                return true;
            default:
                return false;
        }
        if (focus != old) {
            ensureVisible(true);
            invalidate();
        }
        return true;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!items.isEmpty()) loadThumbs();
    }

    @Override
    protected void onDetachedFromWindow() {
        loadGen++;      // 取消还在排队的加载
        loading = false;
        super.onDetachedFromWindow();
    }

    /* ---------------- 布局尺寸 ---------------- */

    private float headerTop() {
        return dp(14);
    }

    private float gridTop() {
        return dp(146);
    }

    private float footH() {
        return dp(34);
    }

    private float marginX() {
        return dp(22);
    }

    private float gapX() {
        return dp(14);
    }

    private float gapY() {
        return dp(16);
    }

    private float colW(int w) {
        return (w - 2 * marginX() - (cols - 1) * gapX()) / cols;
    }

    private float thumbH(int w) {
        return colW(w) * 9f / 16f;
    }

    private float cardH(int w) {
        return thumbH(w) + dp(42);
    }

    private float gridH(int h) {
        return h - gridTop() - footH();
    }

    private void ensureVisible(boolean animate) {
        int w = getWidth();
        if (w <= 0) return;
        int h = getHeight();
        int row = focus / cols;
        float cardH = cardH(w);
        float top = row * (cardH + gapY());
        float visH = gridH(h);
        float maxScroll = Math.max(0, totalRows() * cardH + Math.max(0, totalRows() - 1) * gapY()
                - visH + dp(4));
        if (top < scrollTarget) scrollTarget = top;
        else if (top + cardH > scrollTarget + visH) scrollTarget = top + cardH - visH + dp(4);
        scrollTarget = Math.max(0f, Math.min(maxScroll, scrollTarget));
        if (!animate) {
            scrollY = scrollTarget;
        } else {
            animating = true;
            postInvalidateOnAnimation();
        }
    }

    private int totalRows() {
        return (items.size() + cols - 1) / cols;
    }

    /* ---------------- 绘制 ---------------- */

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 背景：深蓝青渐变 + 两个低透明装饰圆，避免整页死黑
        p.setShader(new LinearGradient(0, 0, w, h, 0xFF243550, Theme.STAGE, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setColor(0x148AD6FF);
        canvas.drawCircle(w * 0.94f, -h * 0.06f, w * 0.34f, p);
        p.setColor(0x105FD08A);
        canvas.drawCircle(w * 0.04f, h * 1.03f, w * 0.28f, p);

        // 平滑滚动
        if (animating) {
            float d = scrollTarget - scrollY;
            if (Math.abs(d) > 0.6f) {
                scrollY += d * 0.3f;
                postInvalidateOnAnimation();
            } else {
                scrollY = scrollTarget;
                animating = false;
            }
        }

        drawHeader(canvas, w);

        if (items.isEmpty()) {
            drawEmpty(canvas, w, h);
            drawFooter(canvas, w, h);
            return;
        }

        int first = Math.max(0, (int) ((scrollY) / (cardH(w) + gapY())) - 1);
        int last = Math.min(totalRows() - 1,
                (int) ((scrollY + gridH(h)) / (cardH(w) + gapY())) + 1);

        canvas.save();
        canvas.clipRect(0, gridTop() - dp(4), w, h - footH());
        for (int row = first; row <= last; row++) {
            for (int col = 0; col < cols; col++) {
                int idx = row * cols + col;
                if (idx >= items.size()) break;
                float x0 = marginX() + col * (colW(w) + gapX());
                float y0 = gridTop() + row * (cardH(w) + gapY()) - scrollY;
                drawCard(canvas, idx, x0, y0, w);
            }
        }
        canvas.restore();

        drawFooter(canvas, w, h);
    }

    private void drawHeader(Canvas canvas, int w) {
        float x = marginX();
        float top = headerTop();
        float rowH = dp(26);
        Paint.FontMetrics fm;

        // ---- 第一行左：儿童守护胶囊 ----
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.GREEN_TXT);
        String pill = L.t("儿童守护");
        float pw = tp.measureText(pill) + dp(24);
        r.set(x, top, x + pw, top + rowH);
        p.setColor(0xFF274C47);
        canvas.drawRoundRect(r, rowH / 2, rowH / 2, p);
        p.setColor(Theme.GREEN_TXT);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.2f));
        canvas.drawRoundRect(r, rowH / 2, rowH / 2, p);
        p.setStyle(Paint.Style.FILL);
        fm = tp.getFontMetrics();
        canvas.drawText(pill, x + dp(12), top + rowH / 2 - (fm.ascent + fm.descent) / 2, tp);

        // ---- 第一行右：今日可看时长胶囊 + 时钟胶囊（时钟在最右）----
        float right = w - marginX();

        String clock = CLOCK_FMT.format(new java.util.Date());
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(13));
        float ckw = tp.measureText(clock) + dp(24);
        r2.set(right - ckw, top, right, top + rowH);
        p.setColor(0xFF243247);
        canvas.drawRoundRect(r2, rowH / 2, rowH / 2, p);
        p.setColor(0xFF44597A);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.1f));
        canvas.drawRoundRect(r2, rowH / 2, rowH / 2, p);
        p.setStyle(Paint.Style.FILL);
        tp.setColor(0xFFEAF2FF);
        fm = tp.getFontMetrics();
        canvas.drawText(clock, r2.left + dp(12), top + rowH / 2 - (fm.ascent + fm.descent) / 2, tp);
        right = r2.left - dp(8);

        if (!chip.isEmpty()) {
            boolean warn = chip.startsWith(L.t("今日时间已用完"));
            boolean off = chip.startsWith(L.t("今日不限时"));
            int bg = warn ? 0xFF5A2F38 : (off ? 0xFF2C3B50 : 0xFF2D4663);
            int fg = warn ? Theme.DANGER_TXT_LT : (off ? Theme.TXT_SUB : Theme.ACCENT_TXT);
            int line = warn ? 0xFF7A4650 : (off ? 0xFF3E5068 : 0xFF4A729F);
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(12));
            tp.setColor(fg);
            float cpw = tp.measureText(chip) + dp(24);
            r.set(right - cpw, top, right, top + rowH);
            p.setColor(bg);
            canvas.drawRoundRect(r, rowH / 2, rowH / 2, p);
            p.setColor(line);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.2f));
            canvas.drawRoundRect(r, rowH / 2, rowH / 2, p);
            p.setStyle(Paint.Style.FILL);
            Paint.FontMetrics cfm = tp.getFontMetrics();
            canvas.drawText(chip, r.left + dp(12), top + rowH / 2 - (cfm.ascent + cfm.descent) / 2, tp);
        }

        // ---- 标题 ----
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(24));
        tp.setColor(Theme.TXT);
        canvas.drawText(L.t("今天看什么？"), x, top + dp(54), tp);

        // ---- 副标题：文件夹 + 数量 ----
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12.5f));
        tp.setColor(Theme.TXT_SUB);
        String sub = (folderName.isEmpty() ? L.t("儿童文件夹") : folderName) + " · " + items.size() + L.t(" 部动画");
        canvas.drawText(ellipsize(sub, w - x * 2), x, top + dp(73), tp);

        // ---- 时间计划条（每日时长 / 可看时段 / 连续休息，一眼看清今天的安排）----
        drawPlanStrip(canvas, w, top + dp(82));
    }

    /** 时间计划条：三段式一行卡片。 */
    private void drawPlanStrip(Canvas canvas, int w, float y) {
        Context c = getContext();
        float x = marginX();
        float sw = w - 2 * x;
        float sh = dp(36);
        float rad = dp(12);
        r.set(x, y, x + sw, y + sh);
        p.setColor(0xCC152538);
        canvas.drawRoundRect(r, rad, rad, p);
        p.setColor(0xFF2E4764);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.1f));
        canvas.drawRoundRect(r, rad, rad, p);
        p.setStyle(Paint.Style.FILL);

        int daily = KidMode.dailyMin(c);
        int usedMin = KidMode.usedTodaySec(c) / 60;
        String s1;
        if (KidMode.todayFree(c)) {
            s1 = L.t("今日已解除限制");
        } else if (daily > 0) {
            s1 = L.t("每日 ") + daily + L.t(" 分钟 · 已看 ") + usedMin + L.t(" 分钟");
        } else {
            s1 = L.t("每日时长 不限");
        }
        String wl = KidMode.windowLabel(c);
        String s2 = wl.isEmpty() ? L.t("可看时段 全天") : L.t("可看时段 ") + wl;
        String s3 = L.t("连续看 ") + KidMode.restMin(c) + L.t(" 分钟 · 休息 20 秒");

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        float inner = sw - dp(28);
        float ts = dp(11.5f);
        float divW = dp(22);
        float tw;
        for (; ; ) {
            tp.setTextSize(ts);
            tw = tp.measureText(s1) + tp.measureText(s2) + tp.measureText(s3) + 2 * divW;
            if (tw <= inner || ts <= dp(9.6f)) break;
            ts -= dp(0.4f);
        }
        if (tw > inner) {   // 极端长文案：压缩第一段
            s1 = ellipsize(s1, Math.max(dp(40), tp.measureText(s1) - (tw - inner)));
            tw = tp.measureText(s1) + tp.measureText(s2) + tp.measureText(s3) + 2 * divW;
        }
        float tx = x + (sw - tw) / 2f;
        float cy = y + sh / 2f;
        Paint.FontMetrics fm = tp.getFontMetrics();
        float base = cy - (fm.ascent + fm.descent) / 2f;
        tp.setColor(0xFFDCE9F8);
        float w1 = tp.measureText(s1);
        canvas.drawText(s1, tx, base, tp);
        tx += w1;
        for (int i = 0; i < 2; i++) {
            float dx = tx + divW / 2f;
            p.setColor(0xFF46618A);
            canvas.drawRect(dx - dp(1), cy - dp(7), dx + dp(1), cy + dp(7), p);
            tx += divW;
            String seg = i == 0 ? s2 : s3;
            canvas.drawText(seg, tx, base, tp);
            tx += tp.measureText(seg);
        }
    }

    private void drawCard(Canvas canvas, int idx, float x0, float y0, int w) {
        Item it = items.get(idx);
        boolean sel = idx == focus;
        float cw = colW(w), th = thumbH(w), ch = cardH(w);
        float lift = sel ? -dp(2) : 0f;
        float top = y0 + lift;
        float rad = dp(16);

        // 选中卡片下方一点投影，有一点「浮起来」的感觉
        if (sel) {
            r.set(x0 + dp(2), top + dp(4), x0 + cw - dp(2), top + ch + dp(4));
            p.setColor(0x55060B12);
            canvas.drawRoundRect(r, rad, rad, p);
        }

        r.set(x0, top, x0 + cw, top + ch);
        clip.reset();
        clip.addRoundRect(r, rad, rad, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);

        // --- 封面区 ---
        r2.set(x0, top, x0 + cw, top + th);
        if (it.thumb != null && !it.thumb.isRecycled()) {
            if (!sel) p.setColorFilter(DIM_FILTER);
            drawCenterCrop(canvas, it.thumb, r2);
            p.setColorFilter(null);
            // 底部压一点暗角，让时长角标更清楚
            p.setShader(new LinearGradient(0, top + th * 0.55f, 0, top + th,
                    0x00000000, 0x66060B12, Shader.TileMode.CLAMP));
            canvas.drawRect(r2, p);
            p.setShader(null);
        } else {
            int hc = it.name.hashCode();
            int pi = (hc & 0x7fffffff) % PALETTE.length;
            int base = PALETTE[pi][0], accent = PALETTE[pi][1];
            p.setColor(base);
            canvas.drawRect(r2, p);
            // 装饰圆
            p.setColor((accent & 0x00FFFFFF) | 0x33000000);
            canvas.drawCircle(x0 + cw * 0.86f, top + th * 0.18f, th * 0.55f, p);
            p.setColor((accent & 0x00FFFFFF) | 0x22000000);
            canvas.drawCircle(x0 + cw * 0.10f, top + th * 0.94f, th * 0.42f, p);
            // 中间大圆播放符号 + 首字
            p.setColor((accent & 0x00FFFFFF) | 0x33000000);
            canvas.drawCircle(x0 + cw / 2, top + th / 2, th * 0.30f, p);
            p.setColor(accent);
            Path tri = new Path();
            float cx = x0 + cw / 2, cy = top + th / 2;
            float s = th * 0.13f;
            tri.moveTo(cx - s * 0.75f, cy - s);
            tri.lineTo(cx + s * 1.05f, cy);
            tri.lineTo(cx - s * 0.75f, cy + s);
            tri.close();
            canvas.drawPath(tri, p);
            // 左上角首字水印
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tp.setTextSize(dp(24));
            tp.setColor((accent & 0x00FFFFFF) | 0x55000000);
            String first = it.name.isEmpty() ? "" : it.name.substring(0, 1).toUpperCase();
            canvas.drawText(first, x0 + dp(10), top + dp(30), tp);
        }

        // 时长角标（右下）
        if (it.dur != null && !it.dur.isEmpty()) {
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(11.5f));
            tp.setColor(0xFFF4F8FF);
            float dw = tp.measureText(it.dur);
            float dh = dp(21);
            r2.set(x0 + cw - dw - dp(22), top + th - dh - dp(7),
                    x0 + cw - dp(7), top + th - dp(7));
            p.setColor(0xB3101622);
            canvas.drawRoundRect(r2, dh / 2, dh / 2, p);
            Paint.FontMetrics dfm = tp.getFontMetrics();
            canvas.drawText(it.dur, r2.left + dp(7.5f),
                    r2.top + dh / 2 - (dfm.ascent + dfm.descent) / 2, tp);
        }

        // --- 底部标题条 ---
        r2.set(x0, top + th, x0 + cw, top + ch);
        p.setColor(CARD_BAR);
        canvas.drawRect(r2, p);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(14));
        tp.setColor(sel ? 0xFFFFF2C8 : Theme.TXT);
        String title = ellipsize(it.name, cw - dp(24));
        Paint.FontMetrics tfm = tp.getFontMetrics();
        canvas.drawText(title, x0 + dp(12),
                top + th + dp(21) - (tfm.ascent + tfm.descent) / 2, tp);

        // v2.08：选中卡提亮，未选卡重压暗（同 ShelfView）
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
        if (!sel) {
            p.setColor(0xC2121B28);
            canvas.drawRect(x0, top, x0 + cw, top + ch, p);
        } else {
            p.setColor(0x18FFFFFF);
            canvas.drawRect(x0, top, x0 + cw, top + ch, p);
        }

        canvas.restore();

        // --- 描边：普通淡线，选中亮黄粗框 + 光晕 ---
        if (sel) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(10));
            p.setColor(0x55F6C445);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStrokeWidth(dp(3.6f));
            p.setColor(FOCUS_COLOR);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);

            // 选中角上的小播放徽章
            float bx = x0 + dp(18), by = top + dp(18);
            p.setColor(0xE6192233);
            canvas.drawCircle(bx, by, dp(12), p);
            p.setColor(FOCUS_COLOR);
            Path bt = new Path();
            bt.moveTo(bx - dp(3.6f), by - dp(5.5f));
            bt.lineTo(bx + dp(5.5f), by);
            bt.lineTo(bx - dp(3.6f), by + dp(5.5f));
            bt.close();
            canvas.drawPath(bt, p);
        } else {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.4f));
            p.setColor(0x33FFFFFF);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        }
    }

    private void drawEmpty(Canvas canvas, int w, int h) {
        float cx = w / 2f, cy = gridTop() + gridH(h) / 2f - dp(10);
        // 大圆形插画
        p.setColor(0xFF2B3E58);
        canvas.drawCircle(cx, cy - dp(46), dp(46), p);
        p.setColor(0xFF3C587C);
        canvas.drawCircle(cx, cy - dp(46), dp(36), p);
        p.setColor(Theme.ACCENT_TXT);
        Path tri = new Path();
        tri.moveTo(cx - dp(10), cy - dp(64));
        tri.lineTo(cx + dp(16), cy - dp(46));
        tri.lineTo(cx - dp(10), cy - dp(28));
        tri.close();
        canvas.drawPath(tri, p);

        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(22));
        tp.setColor(Theme.TXT);
        tp.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(L.t("还没有动画片"), cx, cy + dp(30), tp);

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(13));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(L.t("请家长把视频放进儿童文件夹："), cx, cy + dp(58), tp);
        String path = KidMode.dirPath(getContext());
        if (path == null || path.isEmpty()) path = L.t("（还没设置文件夹）");
        tp.setColor(Theme.ACCENT_TXT);
        tp.setTextSize(dp(12.5f));
        canvas.drawText(ellipsize(path, w - dp(80)), cx, cy + dp(80), tp);
        tp.setColor(Theme.TXT_DIM);
        tp.setTextSize(dp(12));
        canvas.drawText(L.t("放好后回到这里会自动出现"), cx, cy + dp(104), tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private void drawFooter(Canvas canvas, int w, int h) {
        float baseY = h - dp(11);
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.TXT_DIM);
        canvas.drawText(L.t("共 ") + items.size() + L.t(" 部"), marginX(), baseY, tp);

        // 右下：R2 家长设置按钮（可选择会弹家长密码）
        String setTxt = L.t("R2 家长设置");
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(11.5f));
        float tw = tp.measureText(setTxt);
        float bh = dp(24), bw = tw + dp(22);
        setRect.set(w - marginX() - bw, h - footH() + dp(3), w - marginX(), h - footH() + dp(3) + bh);
        p.setColor(0x332D4663);
        canvas.drawRoundRect(setRect, bh / 2, bh / 2, p);
        p.setColor(0x664A7BB5);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1f));
        canvas.drawRoundRect(setRect, bh / 2, bh / 2, p);
        p.setStyle(Paint.Style.FILL);
        tp.setColor(Theme.ACCENT_TXT);
        Paint.FontMetrics fm = tp.getFontMetrics();
        canvas.drawText(setTxt, setRect.left + dp(11), setRect.top + bh / 2 - (fm.ascent + fm.descent) / 2, tp);

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.TXT_SUB);
        tp.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(L.t("方向键选择 · A 播放 · B 返回"), w / 2f - dp(6), baseY, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private void drawCenterCrop(Canvas canvas, Bitmap bmp, RectF dst) {
        if (bmp == null || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) return;
        float bw = bmp.getWidth(), bh = bmp.getHeight();
        float dw = dst.width(), dh = dst.height();
        float scale = Math.max(dw / bw, dh / bh);
        float sw = dw / scale, sh = dh / scale;
        float left = (bw - sw) / 2f, top = (bh - sh) / 2f;
        srcRect.set((int) left, (int) top, (int) (left + sw), (int) (top + sh));
        dstRect.set((int) dst.left, (int) dst.top, (int) dst.right, (int) dst.bottom);
        canvas.drawBitmap(bmp, srcRect, dstRect, p);
    }

    private String ellipsize(String s, float maxW) {
        if (s == null) return "";
        if (tp.measureText(s) <= maxW) return s;
        return TextUtils.ellipsize(s, tp, Math.max(0, maxW), TextUtils.TruncateAt.END).toString();
    }

    /* ---------------- 触摸：点卡片播放 / 上下拖滚动 ---------------- */

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int w = getWidth();
        if (w <= 0) return super.onTouchEvent(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                dragStartScroll = scrollTarget;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = ev.getY() - downY;
                if (Math.abs(dy) > dp(8) || dragging) {
                    dragging = true;
                    animating = false;
                    float maxScroll = maxScroll(w);
                    scrollTarget = Math.max(0f, Math.min(maxScroll, dragStartScroll - dy));
                    scrollY = scrollTarget;
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!dragging) {
                    // 右下角「R2 家长设置」按钮
                    if (setRect.contains(ev.getX(), ev.getY())) {
                        dragging = false;
                        if (listener != null) listener.onSettings();
                        return true;
                    }
                    float gy = ev.getY() - gridTop() + scrollY;
                    float gx = ev.getX() - marginX();
                    float cw = colW(w), chh = cardH(w);
                    int col = (int) (gx / (cw + gapX()));
                    int row = (int) (gy / (chh + gapY()));
                    if (col >= 0 && col < cols && row >= 0 && gx - col * (cw + gapX()) <= cw) {
                        int idx = row * cols + col;
                        if (idx >= 0 && idx < items.size()) {
                            focus = idx;
                            ensureVisible(true);
                            invalidate();
                            if (listener != null) listener.onPick(items.get(idx).file);
                        }
                    }
                }
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
        }
        return super.onTouchEvent(ev);
    }

    private float maxScroll(int w) {
        int h = getHeight();
        if (h <= 0) return 0f;
        float ch = cardH(w);
        return Math.max(0f, totalRows() * ch + Math.max(0, totalRows() - 1) * gapY()
                - gridH(h) + dp(4));
    }

    /* ---------------- 后台抽帧 + 时长 ---------------- */

    private static String cacheKey(File f) {
        return f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length();
    }

    private void loadThumbs() {
        final int gen = ++loadGen;
        final List<Item> snapshot = new ArrayList<Item>(items);
        loading = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                int w = getWidth();
                int tw = w > 0 ? (int) (colW(w) * 1.6f) : 440;
                int th = w > 0 ? (int) (thumbH(w) * 1.6f) : 248;
                for (int i = 0; i < snapshot.size(); i++) {
                    if (gen != loadGen) return;
                    final Item it = snapshot.get(i);
                    String key = cacheKey(it.file);
                    Thumb td;
                    synchronized (CACHE) {
                        td = CACHE.get(key);
                    }
                    if (td == null) {
                        td = extract(it.file, tw, th);
                        synchronized (CACHE) {
                            CACHE.put(key, td);
                        }
                    }
                    final Thumb ftd = td;
                    final int idx = i;
                    post(new Runnable() {
                        @Override
                        public void run() {
                            if (gen != loadGen) return;
                            if (idx >= 0 && idx < items.size()
                                    && items.get(idx).file.equals(it.file)) {
                                items.get(idx).thumb = ftd.bmp;
                                items.get(idx).dur = ftd.dur;
                                invalidate();
                            }
                        }
                    });
                }
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen == loadGen) loading = false;
                    }
                });
            }
        }, "KidThumbLoader");
        t.setDaemon(true);
        t.start();
    }

    private static Thumb extract(File f, int tw, int th) {
        Thumb td = new Thumb();
        MediaMetadataRetriever mm = new MediaMetadataRetriever();
        try {
            mm.setDataSource(f.getAbsolutePath());
            String d = mm.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) {
                try {
                    long ms = Long.parseLong(d);
                    long s = ms / 1000;
                    td.dur = String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60);
                } catch (Throwable ignored) {
                }
            }
            Bitmap b = null;
            try {
                if (Build.VERSION.SDK_INT >= 27) {
                    b = mm.getScaledFrameAtTime(1_500_000L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th);
                }
            } catch (Throwable ignored) {
            }
            if (b == null) {
                try {
                    b = mm.getFrameAtTime(1_500_000L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                } catch (Throwable ignored) {
                }
            }
            td.bmp = b;
        } catch (Throwable ignored) {
        } finally {
            try {
                mm.release();
            } catch (Throwable ignored) {
            }
        }
        return td;
    }
}
