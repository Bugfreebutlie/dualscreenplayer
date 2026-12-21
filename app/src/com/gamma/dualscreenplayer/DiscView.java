package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * 上屏待机页的「影碟」：代码画的同心圆碟片 + 中心标签 + 缓慢自转。
 *
 * 不用图片、不用缩略图：零解码、零卡顿，片名 hash 决定配色，
 * 下屏选中项变化时换色 + 换中心标签，动画有生命感。
 * 用 postDelayed 30fps 自转，只在待机时挂循环；播放时这个 View 会被容器摘掉。
 */
public class DiscView extends View {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float angle = 0f;
    private String label = L.t("双览");
    private String sub = L.t("选择场景开始");
    private int seed = 0;
    private boolean spinning;

    /** 深空蓝灰 + 青蓝点缀的碟面色环，按片名 hash 取。 */
    private static final int[][] RINGS = {
            {Theme.BTN_PRIMARY, Theme.BLUE_MID, Theme.ACCENT_TXT},   // 蓝
            {Theme.GREEN_DARK, Theme.GREEN_MID, Theme.GREEN_TXT},   // 绿
            {Theme.PURPLE_DARK, Theme.PURPLE_MID, Theme.PURPLE_TXT},   // 紫
            {Theme.AMBER_DARK, Theme.AMBER_MID, Theme.AMBER_TXT},   // 琥珀
            {Theme.PINK_DARK, Theme.PINK_MID, Theme.PINK_TXT}    // 粉
    };

    private final Runnable spin = new Runnable() {
        public void run() {
            if (!spinning) return;
            angle = (angle + 0.55f) % 360f;
            invalidate();
            postDelayed(this, 33);
        }
    };

    public DiscView(Context c) {
        super(c);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    /** 下屏选中项变化时调用：label 进中心，seed 决定配色。 */
    public void setDisc(String label, String sub, int seed) {
        this.label = label == null ? "" : label;
        this.sub = sub == null ? "" : sub;
        this.seed = Math.abs(seed);
        invalidate();
    }

    public void startSpin() {
        if (spinning) return;
        spinning = true;
        removeCallbacks(spin);
        post(spin);
    }

    public void stopSpin() {
        spinning = false;
        removeCallbacks(spin);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) * 0.46f;
        int[] ring = RINGS[seed % RINGS.length];

        // 盘底投影
        p.setStyle(Paint.Style.FILL);
        p.setColor(Theme.DISC_SHADOW);
        c.drawCircle(cx + r * 0.04f, cy + r * 0.05f, r, p);

        // 外盘（深色）
        p.setColor(Theme.DISC_BODY);
        c.drawCircle(cx, cy, r, p);

        // 唱片纹路环：从外到内多条同心细环
        for (int i = 8; i >= 1; i--) {
            float rr = r * (0.40f + 0.60f * i / 9f);
            int col = (i % 2 == 0) ? ring[0] : ring[1];
            p.setColor(col);
            p.setAlpha(60 + (i % 3) * 18);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.5f, r * 0.012f));
            c.drawCircle(cx, cy, rr, p);
        }
        p.setAlpha(255);

        // 转动的彩虹高光弧（跟随 angle）
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.055f);
        p.setColor(ring[2]);
        p.setAlpha(150);
        RectF arc = new RectF(cx - r * 0.88f, cy - r * 0.88f, cx + r * 0.88f, cy + r * 0.88f);
        c.drawArc(arc, angle, 46, false, p);
        p.setStrokeWidth(r * 0.03f);
        p.setColor(Color.WHITE);
        p.setAlpha(90);
        c.drawArc(arc, angle + 200, 24, false, p);
        p.setAlpha(255);

        // 中心标签
        float lr = r * 0.36f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFEDE7D8);
        c.drawCircle(cx, cy, lr, p);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(ring[1]);
        p.setStrokeWidth(Math.max(2f, r * 0.018f));
        c.drawCircle(cx, cy, lr, p);
        // 中心孔
        p.setStyle(Paint.Style.FILL);
        p.setColor(Theme.DISC_BODY);
        c.drawCircle(cx, cy, lr * 0.12f, p);

        // 标签文字（沿标签环上下排，避开中心孔）
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(0xFF1B1B2F);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        float nameSize = Math.max(20f, lr * 0.42f);
        p.setTextSize(nameSize);
        String name = fit(p, label, (int) (lr * 1.55f));
        c.drawText(name, cx, cy - lr * 0.22f, p);
        p.setColor(0xFF5A6070);
        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(Math.max(14f, lr * 0.26f));
        String s = fit(p, sub, (int) (lr * 1.6f));
        c.drawText(s, cx, cy + lr * 0.42f, p);
    }

    /** 按最大宽度裁剪文字，超长加省略号。 */
    private String fit(Paint paint, String text, int maxW) {
        if (text == null) return "";
        if (paint.measureText(text) <= maxW) return text;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            b.append(text.charAt(i));
            if (paint.measureText(b.toString() + "…") > maxW) {
                b.deleteCharAt(b.length() - 1);
                break;
            }
        }
        return b.toString() + "…";
    }
}
