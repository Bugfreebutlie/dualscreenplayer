package com.gamma.dualscreenplayer;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;

/**
 * 下屏界面统一外观：圆角卡片、圆角按钮、按压水波。
 *
 * 全部用代码画 drawable，不依赖 xml 资源，改一个配色这里改就行。
 */
final class Ui {

    /* ---- 配色 ---- */
    static final int BG = Theme.BG;          // 页面底色
    static final int BAR = Theme.BAR;         // 顶栏 / 底栏
    static final int CARD = Theme.CARD;        // 列表卡片
    static final int CARD_DIM = Theme.CARD_DIM;    // 置灰的卡片
    static final int CARD_SEL = Theme.CARD_SEL;    // 选中卡片
    static final int BTN = Theme.BTN;         // 普通按钮
    static final int BTN_SOFT = Theme.BTN_SOFT;    // 更淡的按钮（行内小键）
    static final int BTN_PRIMARY = Theme.BTN_PRIMARY; // 主按钮（播放）
    static final int BTN_DANGER = Theme.BTN_DANGER;  // 危险按钮（停止 / 删除）
    static final int TXT = Theme.TXT;
    static final int TXT_SUB = Theme.TXT_SUB;
    static final int ACCENT = Theme.ACCENT_TXT;

    private Ui() {
    }

    /**
     * v1.97：整个 Activity 全屏沉浸（隐藏状态栏 + 底部系统导航栏，手势划出临时条）。
     *
     * 下屏（1280x960）底部原本被 48px NavigationBar 占着：窗口帧虽然是 960，
     * 但 AppBounds 只有 912，ControlView 按 912 排版，最下面就露出 48px 黑条（用户截图里的底部空隙）。
     * 上屏 1920x1080 同样被 55px 系统栏吃掉。隐藏后内容真正铺满整块屏，ControlView 的比例也按完整高度走。
     */
    static void hideSystemBars(Activity a) {
        if (a == null) return;
        try {
            Window w = a.getWindow();
            if (w == null) return;
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                View d = w.getDecorView();
                d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
            w.setStatusBarColor(android.graphics.Color.TRANSPARENT);
            w.setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        } catch (Throwable t) {
            android.util.Log.w("DSP", "hideSystemBars failed: " + t);
        }
    }

    static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /**
     * 纯色圆角。
     *
     * 不用 GradientDrawable：小雕（GammaOS Nano）上不带描边的 GradientDrawable
     * 圆角会画成「上面平、下面圆」，导致密码键盘数字键、普通卡片四个角不一致。
     * 这里自己用 Canvas.drawRoundRect 路径画，四角严格一致、两机表现相同。
     */
    static Drawable round(int fill, float radiusPx) {
        return new RoundRect(fill, 0, 0f, radiusPx);
    }

    /** 带描边的圆角（描边完整收在边界内，不溢出）。 */
    static Drawable round(int fill, int stroke, float strokePx, float radiusPx) {
        return new RoundRect(fill, stroke, strokePx, radiusPx);
    }

    /** 自绘圆角矩形：填充与描边都用 drawPath 画，避免系统 GradientDrawable 的圆角缺陷。 */
    static final class RoundRect extends Drawable {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();
        private final float radius;
        private final float strokeW;

        RoundRect(int fill, int stroke, float strokePx, float radiusPx) {
            radius = Math.max(0f, radiusPx);
            strokeW = Math.max(0f, strokePx);
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(fill);
            if (strokeW > 0f) {
                strokePaint.setStyle(Paint.Style.STROKE);
                strokePaint.setStrokeWidth(strokeW);
                strokePaint.setColor(stroke);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            final float w = b.width();
            final float h = b.height();
            final float r = Math.min(radius, Math.min(w, h) / 2f);

            rect.set(b);
            path.reset();
            if (r > 0f) path.addRoundRect(rect, r, r, Path.Direction.CW);
            else path.addRect(rect, Path.Direction.CW);
            canvas.drawPath(path, fillPaint);

            if (strokeW > 0f) {
                rect.inset(strokeW / 2f, strokeW / 2f);
                final float sr = Math.max(0f, r - strokeW / 2f);
                path.reset();
                if (sr > 0f) path.addRoundRect(rect, sr, sr, Path.Direction.CW);
                else path.addRect(rect, Path.Direction.CW);
                canvas.drawPath(path, strokePaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            fillPaint.setColorFilter(cf);
            strokePaint.setColorFilter(cf);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public void getOutline(Outline outline) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float r = Math.min(radius, Math.min(b.width(), b.height()) / 2f);
            outline.setRoundRect(b, r);
        }
    }

    /** 圆角 + 按下水波（比死板的纯色块手感好很多）。 */
    static Drawable press(int fill, float radiusPx) {
        Drawable content = round(fill, radiusPx);
        Drawable mask = round(Theme.TXT, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, mask);
    }

    static Drawable press(int fill, int stroke, float strokePx, float radiusPx) {
        Drawable content = round(fill, stroke, strokePx, radiusPx);
        Drawable mask = round(Theme.TXT, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, mask);
    }

    /**
     * 带焦点环的按压水波：手柄/方向键把焦点移上来时，会多出一圈亮色描边。
     *
     * 之前按钮全用 press()，Drawable 里没有 focused 状态，所以按键虽然能把焦点移上去，
     * 屏幕上看不出焦点在哪（用户原话「不知道选到哪了」）。Focus 态必须是 StateListDrawable。
     */
    static Drawable pressFocus(Context c, int fill, float radiusDp) {
        int radiusPx = dp(c, radiusDp);
        int ring = Theme.ACCENT;
        Drawable normal = press(fill, radiusPx);
        Drawable focused = new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
                round(fill, ring, dp(c, 2.4f), radiusPx), round(Theme.TXT, radiusPx));
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_focused}, focused);
        sl.addState(new int[]{}, normal);
        return sl;
    }

    /** 同 pressFocus，但常态带一圈彩色描边（主按钮 / 停止键这种有轮廓的按钮用）。 */
    static Drawable pressFocus(Context c, int fill, int stroke, float radiusDp) {
        int radiusPx = dp(c, radiusDp);
        int ring = Theme.ACCENT;
        Drawable normal = press(fill, stroke, dp(c, 1.2f), radiusPx);
        Drawable focused = new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
                round(fill, ring, dp(c, 2.4f), radiusPx), round(Theme.TXT, radiusPx));
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_focused}, focused);
        sl.addState(new int[]{}, normal);
        return sl;
    }

    /** 统一按钮样式：圆角胶囊 + 水波 + 无系统内边距。 */
    static Button button(Button b, int fill, float radiusDp) {
        int r = dp(b.getContext(), radiusDp);
        b.setAllCaps(false);
        b.setBackground(press(fill, r));
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        b.setBackgroundTintList(null);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return b;
    }

    static Button button(Button b, int fill, int stroke, float radiusDp) {
        int r = dp(b.getContext(), radiusDp);
        b.setAllCaps(false);
        b.setBackground(press(fill, stroke, dp(b.getContext(), 1.2f), r));
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        b.setBackgroundTintList(null);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return b;
    }

    /** 圆角小方块（列表行里的 ⋯ / ✕ / ↑ / ↓）。 */
    static void chip(View v, int fill, float radiusDp) {
        v.setBackground(press(fill, dp(v.getContext(), radiusDp)));
        if (v instanceof Button) {
            ((Button) v).setBackgroundTintList(null);
            ((Button) v).setStateListAnimator(null);
            ((Button) v).setPadding(0, 0, 0, 0);
            ((Button) v).setMinWidth(0);
            ((Button) v).setMinimumWidth(0);
            ((Button) v).setMinHeight(0);
            ((Button) v).setMinimumHeight(0);
        }
    }
}
