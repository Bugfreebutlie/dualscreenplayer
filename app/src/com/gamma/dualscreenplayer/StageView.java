package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * 上屏「四态舞台」（v1.80）。
 *
 * 覆盖在上屏最顶层的自绘 View —— 视频在播时它是透明的，只在按键那一两秒浮出底部信息条；
 * 没在播时它就是整块舞台，按当前情境切四种画面：
 *
 *   · 空闲（IDLE）  ：大时钟 + 日期 + 电量 + 操作提示（停在场景层 / 无片可选时）
 *   · 浏览（BROWSE）：下屏焦点选中哪一集，上屏就静帧/封面预览哪一集（不抢音频、不点解码器）
 *   · 儿童休息（KID_REST）：护眼休息画面，画面压暗 + 呼吸圈 + 提示
 *   · 儿童时间锁（KID_LOCK）：今日时长用完 / 不在可看时段，请家长输密码
 *
 * 为什么浏览预览只用缓存首帧/封面：
 *   上屏是解码器大户，随手开个 MediaPlayer 预览既抢音频又会把两路解码器挤爆（4K 会卡死），
 *   而且切一下停一下很费电。这里只拿 ShelfView 已经抽好的缩略帧（LRU 缓存）直接画，
 *   切换是纯内存位图绘制，零解码、零声音、即时切换。
 */
public class StageView extends View {

    public static final int MODE_IDLE = 0;
    public static final int MODE_BROWSE = 1;
    public static final int MODE_KID_REST = 2;
    public static final int MODE_KID_LOCK = 3;

    private static final long INFO_MS = 3000L;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tpBold = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final RectF r2 = new RectF();
    private final Rect srcR = new Rect();
    private final Rect dstR = new Rect();
    private final Path clip = new Path();

    private int mode = MODE_IDLE;
    private String sub = "";
    private String hint = "";
    private String title = "";
    private String meta = "";
    private String playlist = "";
    private String badge = "";
    private Bitmap cover;
    private int epIndex = -1;
    private int epTotal = 0;
    private final List<String> nextTitles = new ArrayList<String>();
    private String lockTitle = "";
    private String lockText = "";
    private int lockReason = 0;

    /* ---- 视频在播时的信息条 ---- */
    private boolean videoActive;
    private String infoTitle = "";
    private long infoPos, infoDur;
    private boolean infoPlaying = true;
    private long infoUntil;
    private float infoAlpha;

    /* ---- 上屏首页翻页时钟 ---- */
    private int clkMinuteKey = -1;
    private final int[] clkShown = new int[4];
    private final int[] clkFrom = new int[4];
    private final int[] clkTo = new int[4];
    private long clkFlipStart = 0L;
    private long clkLastSeen = 0L;
    private static final long FLIP_MS = 480L;

    /* ---- 空闲看板上的小兔子（v1.85）：不定时跑出来，沿随机路点满屏无规则蹦跳，再蹦出屏幕 ---- */
    private boolean rabOn = false;
    private boolean rabFast = false;
    private long rabNextAt = 0L, rabStart = 0L, rabDur = 1L, rabElapsed = 0L;
    private float rabAmp = 0f;
    /* 每次出现重抽一组路径：[随机入口边, 3~4 个全屏随机路点, 随机出口边] */
    private final float[] rtX = new float[8];
    private final float[] rtY = new float[8];
    private final float[] rtSegLen = new float[8];
    private final float[] rtHop = new float[8];
    private int rtN = 0;
    private float rtTotal = 0f;
    private float edgeX2, edgeY2;
    private final Random rabRnd = new Random();

    private final SimpleDateFormat clockFmt = new SimpleDateFormat("HH:mm", Locale.US);
    private final SimpleDateFormat dateFmt = new SimpleDateFormat(L.t("M月d日 EEEE"), Locale.CHINA);

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!isAttachedToWindow()) return;
            if (mode == MODE_IDLE || mode == MODE_KID_REST || mode == MODE_KID_LOCK) {
                invalidate();
            }
            ui.postDelayed(this, 1000);
        }
    };

    private final Runnable hideInfo = new Runnable() {
        @Override
        public void run() {
            invalidate();
        }
    };

    public StageView(Context c) {
        super(c);
        setFocusable(false);
        setClickable(false);
        setFocusableInTouchMode(false);
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tpBold.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    @Override
    protected void onDetachedFromWindow() {
        ui.removeCallbacks(ticker);
        super.onDetachedFromWindow();
    }

    /* ================= 对外接口 ================= */

    /** 空闲看板：时钟 + 副标题 + 底部提示。 */
    public void setIdle(String subText, String hintText) {
        boolean ch = mode != MODE_IDLE || !eq(sub, subText) || !eq(hint, hintText);
        mode = MODE_IDLE;
        sub = nz(subText);
        hint = nz(hintText);
        cover = null;
        if (ch) invalidate();
    }

    /** 浏览态预览：聚焦项的封面（可空）+ 标题 + 片单/集数信息 + 后续几集。 */
    public void setBrowse(Bitmap coverBmp, String titleText, String subText, String metaText,
                          String playlistName, int index, int total, List<String> next,
                          String hintText, String badgeText) {
        mode = MODE_BROWSE;
        cover = coverBmp;
        title = nz(titleText);
        sub = nz(subText);
        meta = nz(metaText);
        playlist = nz(playlistName);
        epIndex = index;
        epTotal = total;
        hint = nz(hintText);
        badge = nz(badgeText);
        nextTitles.clear();
        if (next != null) nextTitles.addAll(next);
        invalidate();
    }

    /** 儿童休息 / 时间锁画面。 */
    public void setKidBlock(boolean rest, String lockTitleText, String lockTextValue, int reason) {
        mode = rest ? MODE_KID_REST : MODE_KID_LOCK;
        lockTitle = nz(lockTitleText);
        lockText = nz(lockTextValue);
        lockReason = reason;
        invalidate();
    }

    /** 上屏是否正在显示视频画面（决定本视图是整块舞台还是只画一条信息条）。 */
    public void setVideoActive(boolean on) {
        if (videoActive == on) return;
        videoActive = on;
        if (on) infoUntil = 0;
        invalidate();
    }

    public boolean isVideoActive() {
        return videoActive;
    }

    /** 浮出底部信息条 3 秒（播放/暂停/快进/切集时调用）。 */
    public void flashInfo(String titleText, long pos, long dur, boolean playing, String stateTag) {
        infoTitle = nz(titleText);
        infoPos = Math.max(0, pos);
        infoDur = Math.max(0, dur);
        infoPlaying = playing;
        meta = nz(stateTag);
        infoUntil = android.os.SystemClock.uptimeMillis() + INFO_MS;
        infoAlpha = 1f;
        ui.removeCallbacks(hideInfo);
        ui.postDelayed(hideInfo, INFO_MS + 60);
        invalidate();
    }

    /** 信息条显示期间同步进度（不延长显示时间）。 */
    public void updateInfoProgress(long pos, long dur) {
        if (android.os.SystemClock.uptimeMillis() >= infoUntil) return;
        infoPos = Math.max(0, pos);
        if (dur > 0) infoDur = dur;
        invalidate();
    }

    /* ================= 绘制 ================= */

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        // 每帧复位画笔：setColor 会把 alpha 带进画笔，上一帧半透明描边/光斑的 alpha
        // 如果留下来，会让后面的渐变底色变成半透明（休息画面会透出底下视频）。
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
        p.setShader(null);
        if (videoActive) {
            drawInfoBarIfNeeded(canvas, w, h);
            return;
        }
        switch (mode) {
            case MODE_BROWSE:
                drawBrowse(canvas, w, h);
                break;
            case MODE_KID_REST:
            case MODE_KID_LOCK:
                drawKidBlock(canvas, w, h);
                break;
            default:
                drawIdle(canvas, w, h);
                break;
        }
    }

    private float s(float v, int h) {
        return v * (h / 1080f);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private void bgStage(Canvas canvas, int w, int h) {
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
        p.setShader(new LinearGradient(0, 0, w, h,
                0xFF1C2637, Theme.STAGE, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setAlpha(255);
        // 柔光装饰：右上冷光 + 左下暖光
        p.setColor(0x1A5FA9F0);
        canvas.drawCircle(w * 0.86f, h * 0.10f, h * 0.46f, p);
        p.setColor(0x14F0B45C);
        canvas.drawCircle(w * 0.10f, h * 0.98f, h * 0.40f, p);
        // 暗角
        p.setShader(new LinearGradient(0, h * 0.55f, 0, h,
                0x00000000, 0x66000000, Shader.TileMode.CLAMP));
        canvas.drawRect(0, h * 0.55f, w, h, p);
        p.setShader(null);
    }

    /* ---------- 空闲：翻页时钟看板（v1.82） ---------- */

    private void drawIdle(Canvas canvas, int w, int h) {
        bgStage(canvas, w, h);
        long nowMs = System.currentTimeMillis();
        long nowUp = SystemClock.uptimeMillis();
        advanceRabbit(nowUp, w, h);
        Date d = new Date(nowMs);
        int hh = d.getHours(), mm = d.getMinutes(), ss = d.getSeconds();
        int[] target = {hh / 10, hh % 10, mm / 10, mm % 10};
        int minuteKey = hh * 60 + mm;
        if (clkMinuteKey != minuteKey) {
            if (clkMinuteKey < 0 || nowMs - clkLastSeen > 4000L) {
                for (int i = 0; i < 4; i++) {
                    clkShown[i] = target[i];
                    clkFrom[i] = target[i];
                    clkTo[i] = target[i];
                }
                clkFlipStart = 0L;
            } else {
                for (int i = 0; i < 4; i++) {
                    clkFrom[i] = clkShown[i];
                    clkTo[i] = target[i];
                }
                clkFlipStart = nowMs;
            }
            clkMinuteKey = minuteKey;
        }
        boolean flipping = false;
        float flipT = 1f;
        long elapsed = nowMs - clkFlipStart;
        if (clkFlipStart > 0L && elapsed < FLIP_MS) {
            flipping = true;
            flipT = elapsed / (float) FLIP_MS;
        } else if (clkFlipStart > 0L) {
            for (int i = 0; i < 4; i++) clkShown[i] = clkTo[i];
            clkFlipStart = 0L;
        }
        clkLastSeen = nowMs;

        float left = w * 0.070f;
        // 眉题 + 一小段渐隐强调线
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(s(25, h));
        tp.setColor(Theme.ACCENT);
        canvas.drawText(L.t("双 览   ·   D U A L   S C R E E N"), left, h * 0.200f, tp);
        p.setShader(new LinearGradient(left, 0, left + w * 0.24f, 0,
                Theme.ACCENT, 0x008AD6FF, Shader.TileMode.CLAMP));
        canvas.drawRect(left, h * 0.222f, left + w * 0.24f, h * 0.222f + Math.max(2f, s(2, h)), p);
        p.setShader(null);

        // 翻页时钟：4 张数字牌 + 两个冒号点
        float cardH = h * 0.300f;
        float cardW = h * 0.198f;
        float gap = h * 0.018f;
        float colonW = h * 0.070f;
        float totalW = cardW * 4 + gap * 4 + colonW;
        float topY = h * 0.272f;
        float x0 = left;
        float x1 = x0 + cardW + gap;
        float colonX = x1 + cardW + gap;
        float x2 = colonX + colonW + gap;
        float x3 = x2 + cardW + gap;
        float[] xs = {x0, x1, x2, x3};
        for (int i = 0; i < 4; i++) {
            r.set(xs[i], topY, xs[i] + cardW, topY + cardH);
            if (!flipping) drawFlipCard(canvas, r, target[i], target[i], 1f);
            else drawFlipCard(canvas, r, clkFrom[i], clkTo[i], flipT);
        }
        // 冒号（跟秒闪烁）
        boolean blink = (nowMs / 500) % 2 == 0;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(blink ? 0xFFBFE2FF : 0x66BFE2FF);
        float ccx = colonX + colonW / 2f;
        float ccw = s(13, h);
        canvas.drawRoundRect(ccx - ccw / 2f, topY + cardH * 0.36f - ccw / 2f,
                ccx + ccw / 2f, topY + cardH * 0.36f + ccw / 2f, ccw / 2f, ccw / 2f, p);
        canvas.drawRoundRect(ccx - ccw / 2f, topY + cardH * 0.64f - ccw / 2f,
                ccx + ccw / 2f, topY + cardH * 0.64f + ccw / 2f, ccw / 2f, ccw / 2f, p);

        // 日期 + 电量胶囊
        String date = dateFmt.format(d);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(s(44, h));
        tp.setColor(Theme.TXT_SOFT);
        float dateY = h * 0.735f;
        canvas.drawText(date, left, dateY, tp);
        float dateW = tp.measureText(date);

        int pct = batteryPct();
        String batt = pct < 0 ? L.t("电量 --") : L.t("电量 ") + pct + "%";
        tp.setTextSize(s(28, h));
        float bw = tp.measureText(batt) + s(62, h), bh = s(50, h);
        float bx = left + dateW + s(30, h), by = dateY - s(38, h);
        r.set(bx, by, bx + bw, by + bh);
        p.setColor(0x22FFFFFF);
        canvas.drawRoundRect(r, bh / 2f, bh / 2f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, s(1.6f, h)));
        p.setColor(0x44FFFFFF);
        canvas.drawRoundRect(r, bh / 2f, bh / 2f, p);
        p.setStyle(Paint.Style.FILL);
        int bc = pct < 0 ? Theme.TXT_DIM : (pct <= 15 ? Theme.DANGER_TXT : (pct <= 30 ? Theme.WARN : Theme.GREEN_LT));
        p.setColor(bc);
        canvas.drawCircle(r.left + s(27, h), r.centerY(), s(7.5f, h), p);
        tp.setColor(Theme.TXT_SUB);
        Paint.FontMetrics bfm = tp.getFontMetrics();
        canvas.drawText(batt, r.left + s(44, h), r.centerY() - (bfm.ascent + bfm.descent) / 2f, tp);

        // 副标题
        if (!sub.isEmpty()) {
            tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tp.setTextSize(s(34, h));
            tp.setColor(Theme.TXT_MED);
            canvas.drawText(sub, left, h * 0.862f, tp);
        }

        // 底部说明
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(s(25, h));
        tp.setColor(Theme.TXT_DIM);
        canvas.drawText(L.t("上屏看片  ·  下屏选片  ·  所见即所播"), left, h * 0.945f, tp);

        // 小兔子画在最上层（会从时钟/提示卡前面跑过）
        drawRabbitScene(canvas, w, h, nowUp);

        if (flipping) postInvalidateOnAnimation();
    }

    /* ---------- 小兔子（v1.85）：不定时出现，沿随机路点满屏无规则移动 ---------- */

    private float bunU(int h) {
        return Math.max(1f, h * 0.00120f);
    }

    private void rtAdd(float x, float y) {
        if (rtN >= rtX.length) return;
        if (rtN > 0) {
            float dx = x - rtX[rtN - 1], dy = y - rtY[rtN - 1];
            float len = (float) Math.sqrt(dx * dx + dy * dy);
            rtSegLen[rtN - 1] = len;
            rtTotal += len;
        }
        rtX[rtN] = x;
        rtY[rtN] = y;
        rtN++;
    }

    /** 随机挑一条屏幕边外侧的点（写入 edgeX2/edgeY2）。side：0 左 1 右 2 上 3 下。 */
    private void edgePoint(int side, int w, int h) {
        float f = 0.14f + rabRnd.nextFloat() * 0.72f;
        float m = 0.12f;
        if (side == 0) {
            edgeX2 = -w * m;
            edgeY2 = h * f;
        } else if (side == 1) {
            edgeX2 = w * (1f + m);
            edgeY2 = h * f;
        } else if (side == 2) {
            edgeX2 = w * f;
            edgeY2 = -h * m;
        } else {
            edgeX2 = w * f;
            edgeY2 = h * (1f + m);
        }
    }

    private void advanceRabbit(long now, int w, int h) {
        if (rabNextAt == 0L) rabNextAt = now + 2500L + rabRnd.nextInt(3500);
        if (!rabOn) {
            if (now < rabNextAt) return;
            startRabbit(now, w, h);
        }
        rabElapsed = now - rabStart;
        if (rabElapsed >= rabDur) {
            rabOn = false;
            rabNextAt = now + 3500L + rabRnd.nextInt(8500);
        }
    }

    private void startRabbit(long now, int w, int h) {
        rabOn = true;
        rabStart = now;
        rabElapsed = 0L;
        rtN = 0;
        rtTotal = 0f;
        // 随机入口边 → 屏内 3~4 个随机路点 → 随机出口边
        int inSide = rabRnd.nextInt(4);
        int outSide = (inSide + 1 + rabRnd.nextInt(3)) % 4;
        edgePoint(inSide, w, h);
        rtAdd(edgeX2, edgeY2);
        int pts = 3 + rabRnd.nextInt(2);
        float px = w * 0.5f, py = h * 0.5f;
        for (int i = 0; i < pts; i++) {
            float x, y;
            int guard = 0;
            do {
                x = w * (0.06f + rabRnd.nextFloat() * 0.88f);
                y = h * (0.14f + rabRnd.nextFloat() * 0.74f);
                guard++;
            } while (guard < 6 && Math.abs(x - px) < w * 0.18f && Math.abs(y - py) < h * 0.18f);
            rtAdd(x, y);
            px = x;
            py = y;
        }
        edgePoint(outSide, w, h);
        rtAdd(edgeX2, edgeY2);
        // 两种走法随机：连蹦（跳得高） / 小碎步快窜（跳得低、更快）
        rabFast = rabRnd.nextBoolean();
        rabAmp = h * (rabFast ? 0.030f : 0.058f);
        float speed = h * (rabFast ? 0.84f : 0.58f);
        rabDur = (long) Math.max(2600f, Math.min(7200f, rtTotal / speed * 1000f));
        float stride = h * (rabFast ? 0.105f : 0.155f);
        for (int i = 0; i < rtN - 1; i++) {
            rtHop[i] = Math.max(1f, Math.round(rtSegLen[i] / stride));
        }
    }

    private void drawRabbitScene(Canvas canvas, int w, int h, long now) {
        if (!rabOn || rtN < 2 || rtTotal <= 0.01f) return;
        float t = clamp01(rabElapsed / (float) Math.max(1L, rabDur));
        float dist = t * rtTotal;
        int seg = 0;
        while (seg < rtN - 2 && dist > rtSegLen[seg]) {
            dist -= rtSegLen[seg];
            seg++;
        }
        float lt = rtSegLen[seg] <= 0.01f ? 1f : clamp01(dist / rtSegLen[seg]);
        float ax = rtX[seg], ay = rtY[seg], bx = rtX[seg + 1], by = rtY[seg + 1];
        int hops = Math.max(1, (int) rtHop[seg]);
        float ft = lt * hops;
        int k = Math.min(hops - 1, (int) ft);
        float kt = clamp01(ft - k);
        float u = (k + kt) / hops;
        float x = lerp(ax, bx, u);
        float ground = lerp(ay, by, u);
        float hopH = Math.abs((float) Math.sin(kt * (float) Math.PI)) * rabAmp;
        int dir = bx >= ax ? 1 : -1;
        float phase = kt * (float) Math.PI;
        drawBunnyEx(canvas, x, ground - hopH, ground, hopH, dir, phase, h);
        if (rabOn) postInvalidateOnAnimation();
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /* ---------- 自绘小兔子本体：本地坐标脚底 = (0,0)，向上为负 ---------- */

    private void drawBunnyEx(Canvas canvas, float x, float footY, float groundY, float hop,
                             int dir, float phase, int h) {
        float u = bunU(h);
        // 影子：跳得越高影子越小越淡
        float shrink = Math.max(0.45f, 1f - hop / (h * 0.22f));
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setColor(0x36000000);
        p.setAlpha((int) (0x36 * (0.5f + 0.5f * shrink)));
        canvas.drawOval(x - 28 * u * shrink, groundY - 5 * u,
                x + 28 * u * shrink, groundY + 5 * u, p);
        p.setAlpha(255);

        boolean air = hop > h * 0.010f;
        canvas.save();
        canvas.translate(x, footY);
        canvas.scale(dir * u, u);
        float tilt = air ? -9f : (float) Math.sin(phase) * 2.5f;
        canvas.rotate(tilt);

        final int FUR = 0xFFF8F4EC;
        final int FUR_DIM = 0xFFE3D8C6;
        final int EAR_IN = 0xFFF2A9BA;
        final int INK = 0xFF26303D;

        float earBackDeg = -20f + (float) Math.sin(phase) * 5f;
        float earFrontDeg = 10f + (float) Math.sin(phase + 0.7f) * 5f;

        // 远侧耳朵、远侧两条腿
        drawBunnyEar(canvas, 11f, -66f, earBackDeg, 38f, 12f, FUR_DIM, EAR_IN);
        drawBunnyLeg(canvas, -18f, -20f, air ? -28f : -(float) Math.sin(phase) * 34f, FUR_DIM, 1.05f);
        drawBunnyLeg(canvas, 15f, -19f, air ? 30f : (float) Math.sin(phase) * 34f, FUR_DIM, 0.95f);
        // 圆尾巴
        p.setColor(FUR);
        canvas.drawCircle(-34f, -31f, 10f, p);
        p.setColor(0xFFEDE4D6);
        canvas.drawCircle(-37f, -31f, 4.2f, p);
        // 身体
        p.setColor(FUR);
        canvas.drawOval(-31f, -53f, 28f, -11f, p);
        p.setColor(0xFFEDE5D8);
        canvas.drawOval(-20f, -27f, 16f, -12f, p);
        // 近侧两条腿
        drawBunnyLeg(canvas, -20f, -19f, air ? 34f : -(float) Math.sin(phase) * 40f, FUR, 1.1f);
        drawBunnyLeg(canvas, 14f, -18f, air ? -34f : (float) Math.sin(phase) * 40f, FUR, 1f);
        // 头
        p.setColor(FUR);
        canvas.drawCircle(24f, -53f, 17.5f, p);
        p.setColor(0x55F2A9BA);
        canvas.drawOval(24f, -50f, 36f, -40f, p);
        // 近侧耳朵
        drawBunnyEar(canvas, 25f, -68f, earFrontDeg, 40f, 12.5f, FUR, EAR_IN);
        // 眼睛
        p.setColor(INK);
        canvas.drawCircle(31f, -57f, 2.9f, p);
        p.setColor(0xFFFFFFFF);
        canvas.drawCircle(31.8f, -57.9f, 0.95f, p);
        // 鼻子
        p.setColor(0xFFE88CA3);
        canvas.drawOval(39.5f, -51.5f, 45.5f, -47.5f, p);

        canvas.restore();
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setAlpha(255);
    }

    private void drawBunnyEar(Canvas canvas, float bx, float by, float deg, float len, float wid,
                              int outer, int inner) {
        canvas.save();
        canvas.translate(bx, by);
        canvas.rotate(deg);
        p.setStyle(Paint.Style.FILL);
        p.setColor(outer);
        canvas.drawRoundRect(-wid / 2f, -len, wid / 2f, 6f, wid / 2f, wid / 2f, p);
        p.setColor(inner);
        canvas.drawRoundRect(-wid * 0.24f, -len + 5f, wid * 0.24f, -3f, wid * 0.24f, wid * 0.24f, p);
        canvas.restore();
    }

    private void drawBunnyLeg(Canvas canvas, float hx, float hy, float deg, int color, float scaleX) {
        canvas.save();
        canvas.translate(hx, hy);
        canvas.rotate(deg);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        canvas.drawRoundRect(-5.5f * scaleX, -5f, 5.5f * scaleX, 15f, 5.5f * scaleX, 5.5f * scaleX, p);
        canvas.restore();
    }

    /** 画一张翻页数字牌：fromD → toD，t = 0..1 的翻页进度。 */
    private void drawFlipCard(Canvas canvas, RectF card, int fromD, int toD, float t) {
        int hh = getHeight();
        float rad = s(24, hh);
        Path cardPath = new Path();
        cardPath.addRoundRect(card, rad, rad, Path.Direction.CW);

        // 牌底阴影
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x55060B12);
        r2.set(card.left + s(4, hh), card.top + s(10, hh), card.right + s(4, hh), card.bottom + s(10, hh));
        canvas.drawRoundRect(r2, rad, rad, p);

        // 牌面渐变
        p.setShader(new LinearGradient(card.left, card.top, card.left, card.bottom,
                0xFF2D3C57, 0xFF172133, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(card, rad, rad, p);
        p.setShader(null);
        // 上半略亮
        p.setColor(0x0CFFFFFF);
        int sv = canvas.save();
        canvas.clipPath(cardPath);
        canvas.clipRect(card.left, card.top, card.right, card.centerY());
        canvas.drawRect(card.left, card.top, card.right, card.centerY(), p);
        canvas.restoreToCount(sv);

        float midY = card.centerY();
        String from = String.valueOf(fromD);
        String to = String.valueOf(toD);
        tpBold.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tpBold.setTextAlign(Paint.Align.CENTER);
        tpBold.setTextSize(card.height() * 0.62f);
        tpBold.setColor(0xFFF4F8FF);

        if (fromD == toD || t >= 1f || t <= 0f) {
            drawDigitHalf(canvas, card, cardPath, to, midY, true, 1f);
            drawDigitHalf(canvas, card, cardPath, to, midY, false, 1f);
        } else if (t < 0.5f) {
            float ph = t / 0.5f;
            // 上半：新的底 + 旧的翻页片往下折
            drawDigitHalf(canvas, card, cardPath, to, midY, true, 1f);
            drawDigitHalf(canvas, card, cardPath, from, midY, true, Math.max(0.03f, 1f - ph));
            // 下半：还是旧的
            drawDigitHalf(canvas, card, cardPath, from, midY, false, 1f);
            // 翻页片阴影
            int a = (int) (0x4A * ph);
            p.setColor((a << 24) | 0x000A111C);
            int sv2 = canvas.save();
            canvas.clipPath(cardPath);
            canvas.clipRect(card.left, card.top, card.right, midY);
            canvas.drawRect(card.left, card.top, card.right, midY, p);
            canvas.restoreToCount(sv2);
        } else {
            float ph = (t - 0.5f) / 0.5f;
            // 上半：新的
            drawDigitHalf(canvas, card, cardPath, to, midY, true, 1f);
            // 下半：旧底 + 新的翻页片从折缝向下展开
            drawDigitHalf(canvas, card, cardPath, from, midY, false, 1f);
            drawDigitHalf(canvas, card, cardPath, to, midY, false, Math.max(0.03f, ph));
        }

        // 中缝 + 高光
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xE60A111C);
        canvas.drawRect(card.left + s(4, hh), midY - s(2f, hh), card.right - s(4, hh), midY + s(2f, hh), p);
        p.setColor(0x26FFFFFF);
        canvas.drawRect(card.left + s(4, hh), midY - s(3.6f, hh), card.right - s(4, hh), midY - s(2.2f, hh), p);
        // 描边
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, s(2, hh)));
        p.setColor(0x884A6A96);
        canvas.drawRoundRect(card, rad, rad, p);
        p.setStyle(Paint.Style.FILL);
        // 两侧转轴
        p.setColor(0xFF0E1725);
        canvas.drawCircle(card.left + s(3, hh), midY, s(5f, hh), p);
        canvas.drawCircle(card.right - s(3, hh), midY, s(5f, hh), p);
        tpBold.setTextAlign(Paint.Align.LEFT);
    }

    /** 把数字裁在牌面上/下半并居中，scaleY<1 时以中缝为轴做翻页压缩。 */
    private void drawDigitHalf(Canvas canvas, RectF card, Path cardPath, String digit,
                               float midY, boolean top, float scaleY) {
        int hh = getHeight();
        int save = canvas.save();
        canvas.clipPath(cardPath);
        if (top) canvas.clipRect(card.left - s(2, hh), card.top - s(2, hh), card.right + s(2, hh), midY);
        else canvas.clipRect(card.left - s(2, hh), midY, card.right + s(2, hh), card.bottom + s(2, hh));
        if (scaleY < 0.999f) canvas.scale(1f, scaleY, card.centerX(), midY);
        Paint.FontMetrics fm = tpBold.getFontMetrics();
        float base = card.centerY() - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(digit, card.centerX(), base, tpBold);
        canvas.restoreToCount(save);
    }

    /* ---------- 浏览态：静帧/封面预览 ---------- */

    private void drawBrowse(Canvas canvas, int w, int h) {
        bgStage(canvas, w, h);

        float margin = w * 0.055f;
        float posterW = w * 0.47f;
        float posterH = posterW * 9f / 16f;
        float posterX = margin;
        float posterY = (h - posterH) / 2f - s(10, h);
        r.set(posterX, posterY, posterX + posterW, posterY + posterH);

        // 卡片阴影底
        r2.set(r.left + s(8, h), r.top + s(14, h), r.right + s(8, h), r.bottom + s(14, h));
        p.setColor(0x55000000);
        canvas.drawRoundRect(r2, s(28, h), s(28, h), p);

        clip.reset();
        clip.addRoundRect(r, s(26, h), s(26, h), Path.Direction.CW);
        int save = canvas.save();
        canvas.clipPath(clip);
        boolean hasCover = false;
        if (cover != null && !cover.isRecycled() && cover.getWidth() > 0 && cover.getHeight() > 0) {
            hasCover = true;
            // center-crop 铺满 16:9
            float cw = cover.getWidth(), chh = cover.getHeight();
            float target = posterW / posterH;
            float srcW, srcH;
            if (cw / chh > target) {
                srcH = chh;
                srcW = chh * target;
            } else {
                srcW = cw;
                srcH = cw / target;
            }
            float sx = (cw - srcW) / 2f, sy = (chh - srcH) / 2f;
            srcR.set((int) sx, (int) sy, (int) (sx + srcW), (int) (sy + srcH));
            dstR.set((int) r.left, (int) r.top, (int) r.right, (int) r.bottom);
            p.setFilterBitmap(true);
            canvas.drawBitmap(cover, srcR, dstR, p);
        } else {
            // 占位海报：渐变色块 + 名称首字
            int seed = title.hashCode();
            int[] PAL = {0xFF3D5C9E, 0xFF6A4C9C, 0xFF2E7268, 0xFF8C6236, 0xFF8A4866, 0xFF38708F};
            int base = PAL[Math.abs(seed) % PAL.length];
            p.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
                    base, 0xFF141C2B, Shader.TileMode.CLAMP));
            canvas.drawRect(r, p);
            p.setShader(null);
            String glyph = title.isEmpty() ? "▶" : title.substring(0, 1);
            tpBold.setTextSize(posterH * 0.36f);
            tpBold.setColor(0xCCFFFFFF);
            tpBold.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(glyph, r.centerX(), r.centerY() + posterH * 0.12f, tpBold);
            tpBold.setTextAlign(Paint.Align.LEFT);
        }
        // 底部压暗，方便角标
        p.setShader(new LinearGradient(0, r.bottom - s(150, h), 0, r.bottom,
                0x00000000, 0xAA000000, Shader.TileMode.CLAMP));
        canvas.drawRect(r.left, r.bottom - s(150, h), r.right, r.bottom, p);
        p.setShader(null);
        canvas.restore();

        // 描边
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(s(3, h));
        p.setColor(0x668AD6FF);
        canvas.drawRoundRect(r, s(26, h), s(26, h), p);
        p.setStyle(Paint.Style.FILL);

        // 静帧角标
        String tag = badge.isEmpty() ? (hasCover ? L.t("静帧预览") : L.t("封面预览")) : badge;
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(s(26, h));
        float tw = tp.measureText(tag) + s(36, h);
        r2.set(r.left + s(20, h), r.top + s(20, h), r.left + s(20, h) + tw, r.top + s(20, h) + s(46, h));
        p.setColor(0xCC142033);
        canvas.drawRoundRect(r2, s(23, h), s(23, h), p);
        tp.setColor(Theme.ACCENT);
        canvas.drawText(tag, r2.left + s(18, h), r2.centerY() + s(9, h), tp);

        // 时长角标（有就画右下）
        if (!meta.isEmpty() && meta.startsWith(L.t("时长"))) {
            String durText = meta.substring(2).trim();
            tp.setTextSize(s(28, h));
            float dw = tp.measureText(durText) + s(28, h);
            r2.set(r.right - s(20, h) - dw, r.bottom - s(20, h) - s(44, h),
                    r.right - s(20, h), r.bottom - s(20, h));
            p.setColor(0xCC0E1626);
            canvas.drawRoundRect(r2, s(12, h), s(12, h), p);
            tp.setColor(Theme.TXT_SOFT);
            canvas.drawText(durText, r2.left + s(14, h), r2.centerY() + s(10, h), tp);
        } else if (epTotal > 0) {
            String num = (epIndex + 1) + " / " + epTotal;
            tp.setTextSize(s(28, h));
            float dw = tp.measureText(num) + s(28, h);
            r2.set(r.right - s(20, h) - dw, r.bottom - s(20, h) - s(44, h),
                    r.right - s(20, h), r.bottom - s(20, h));
            p.setColor(0xCC0E1626);
            canvas.drawRoundRect(r2, s(12, h), s(12, h), p);
            tp.setColor(Theme.TXT_SOFT);
            canvas.drawText(num, r2.left + s(14, h), r2.centerY() + s(10, h), tp);
        }

        // 右侧信息栏
        float rx = r.right + w * 0.042f;
        float rw = w - rx - margin;
        float top = posterY + s(6, h);

        if (!playlist.isEmpty()) {
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tp.setTextSize(s(26, h));
            float pw = Math.min(rw, tp.measureText(playlist) + s(40, h));
            r2.set(rx, top, rx + pw, top + s(46, h));
            p.setColor(0x334E8CD0);
            canvas.drawRoundRect(r2, s(23, h), s(23, h), p);
            tp.setColor(Theme.ACCENT_TXT);
            canvas.drawText(ellipsize(playlist, rw - s(40, h), tp), rx + s(20, h), top + s(31, h), tp);
            top += s(68, h);
        }

        // 标题（最多两行）
        tpBold.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tpBold.setTextSize(s(56, h));
        tpBold.setColor(Theme.TXT);
        int lines = drawWrapped(canvas, title, rx, top + s(50, h), rw, s(70, h), 2,
                new TextPaint(tpBold));
        top += s(50, h) + lines * s(70, h);

        // 副标题
        if (!sub.isEmpty()) {
            tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tp.setTextSize(s(32, h));
            tp.setColor(Theme.TXT_MED);
            drawWrapped(canvas, sub, rx, top + s(8, h), rw, s(46, h), 2, tp);
            top += s(8, h) + s(46, h) * Math.min(2, wrapCount(sub, rw, tp));
        }

        // 分隔线
        top += s(26, h);
        p.setColor(0x33FFFFFF);
        canvas.drawRect(rx, top, rx + rw, top + Math.max(1, s(2, h)), p);
        top += s(34, h);

        // 接下来
        if (!nextTitles.isEmpty() && top < h * 0.80f) {
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tp.setTextSize(s(26, h));
            tp.setColor(Theme.TXT_DIM);
            canvas.drawText(L.t("接下来"), rx, top, tp);
            top += s(44, h);
            tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tp.setTextSize(s(30, h));
            int max = Math.min(3, nextTitles.size());
            for (int i = 0; i < max; i++) {
                if (top > h * 0.86f) break;
                tp.setColor(Theme.TXT_SUB);
                canvas.drawText("▸", rx, top, tp);
                tp.setColor(Theme.TXT_SOFT);
                canvas.drawText(ellipsize(nextTitles.get(i), rw - s(36, h), tp),
                        rx + s(36, h), top, tp);
                top += s(46, h);
            }
        }

        // 底部提示条
        if (!hint.isEmpty()) {
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(s(28, h));
            float hw = tp.measureText(hint) + s(56, h);
            float hx = (w - hw) / 2f, hy = h - s(104, h);
            r2.set(hx, hy, hx + hw, hy + s(52, h));
            p.setColor(0xB3152134);
            canvas.drawRoundRect(r2, s(26, h), s(26, h), p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(s(2, h));
            p.setColor(0x44FFFFFF);
            canvas.drawRoundRect(r2, s(26, h), s(26, h), p);
            p.setStyle(Paint.Style.FILL);
            tp.setColor(Theme.ACCENT_BANNER);
            canvas.drawText(hint, hx + s(28, h), hy + s(35, h), tp);
        }
    }

    /* ---------- 儿童休息 / 时间锁 ---------- */

    private void drawKidBlock(Canvas canvas, int w, int h) {
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
        if (mode == MODE_KID_REST) {
            p.setShader(new LinearGradient(0, 0, 0, h, 0xFF101B2C, 0xFF172A3C, Shader.TileMode.CLAMP));
        } else {
            p.setShader(new LinearGradient(0, 0, w, h, 0xFF1A2236, 0xFF2A2338, Shader.TileMode.CLAMP));
        }
        canvas.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setAlpha(255);
        // 呼吸圈
        long t = System.currentTimeMillis();
        float phase = (t % 4000) / 4000f;
        float rad = h * (0.20f + 0.05f * phase);
        int ringColor = mode == MODE_KID_REST ? 0x33F6C445 : 0x33C9A7FF;
        p.setColor(ringColor);
        canvas.drawCircle(w / 2f, h * 0.40f, rad, p);
        p.setColor(mode == MODE_KID_REST ? 0x55F6C445 : 0x55C9A7FF);
        canvas.drawCircle(w / 2f, h * 0.40f, h * 0.13f, p);

        String icon = mode == MODE_KID_REST ? "☕" : "⏰";
        tpBold.setTextSize(h * 0.11f);
        tpBold.setColor(Theme.TXT);
        tpBold.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(icon, w / 2f, h * 0.40f + h * 0.042f, tpBold);

        tpBold.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tpBold.setTextSize(h * 0.075f);
        tpBold.setColor(mode == MODE_KID_REST ? Theme.AMBER_TXT : Theme.PURPLE_TXT);
        canvas.drawText(lockTitle.isEmpty()
                ? (mode == MODE_KID_REST ? L.t("休息一下") : L.t("现在不能看动画啦")) : lockTitle,
                w / 2f, h * 0.66f, tpBold);
        tpBold.setTextAlign(Paint.Align.LEFT);

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(h * 0.036f);
        tp.setColor(Theme.TXT_SUB);
        tp.setTextAlign(Paint.Align.CENTER);
        if (!lockText.isEmpty()) {
            String[] parts = lockText.split("\n");
            float y = h * 0.745f;
            for (String line : parts) {
                if (y > h * 0.90f) break;
                canvas.drawText(line, w / 2f, y, tp);
                y += h * 0.055f;
            }
        }
        tp.setTextAlign(Paint.Align.LEFT);
    }

    /* ---------- 视频在播：底部信息条（3 秒淡出） ---------- */

    private void drawInfoBarIfNeeded(Canvas canvas, int w, int h) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now >= infoUntil || infoTitle.isEmpty()) return;
        long left = infoUntil - now;
        float alpha = left < 450 ? Math.max(0f, left / 450f) : 1f;
        if (left < 460) ui.postDelayed(hideInfo, 90);

        float m = w * 0.035f;
        float barH = h * 0.155f;
        float top = h - barH - h * 0.045f;
        r.set(m, top, w - m, top + barH);

        int a = (int) (alpha * 0xE6);
        p.setColor((a << 24) | 0x172233);
        canvas.drawRoundRect(r, h * 0.035f, h * 0.035f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2, s(2, h)));
        p.setColor((int) (alpha * 0x88) << 24 | 0x5C8FCC);
        canvas.drawRoundRect(r, h * 0.035f, h * 0.035f, p);
        p.setStyle(Paint.Style.FILL);

        // 标题 + 状态
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(h * 0.034f);
        tp.setColor(withAlpha(Theme.TXT, alpha));
        String state = infoPlaying ? L.t("▶ 正在播放") : L.t("⏸ 已暂停");
        String rightTag = state + (meta.isEmpty() ? "" : " · " + meta);
        tp.setTextSize(h * 0.026f);
        float tagW = tp.measureText(rightTag);
        tp.setTextSize(h * 0.034f);
        float titleMax = r.width() - h * 0.09f - tagW - h * 0.05f;
        canvas.drawText(ellipsize(infoTitle, titleMax, tp), r.left + h * 0.045f, r.top + h * 0.052f, tp);
        tp.setTextSize(h * 0.026f);
        tp.setColor(withAlpha(infoPlaying ? Theme.GREEN_LT2 : Theme.WARN, alpha));
        canvas.drawText(rightTag, r.right - h * 0.045f - tagW, r.top + h * 0.050f, tp);

        // 粗进度条
        float laneL = r.left + h * 0.045f, laneR = r.right - h * 0.045f;
        float laneY = r.top + h * 0.082f, laneH = Math.max(h * 0.014f, s(8, h));
        float ratio = infoDur > 0 ? Math.max(0f, Math.min(1f, infoPos / (float) infoDur)) : 0f;
        p.setColor(withAlpha(0x55FFFFFF, alpha));
        canvas.drawRoundRect(laneL, laneY, laneR, laneY + laneH, laneH / 2f, laneH / 2f, p);
        if (ratio > 0f) {
            p.setColor(withAlpha(Theme.ACCENT, alpha));
            canvas.drawRoundRect(laneL, laneY, laneL + Math.max(laneH, (laneR - laneL) * ratio),
                    laneY + laneH, laneH / 2f, laneH / 2f, p);
            p.setColor(withAlpha(Theme.TXT, alpha));
            canvas.drawCircle(laneL + (laneR - laneL) * ratio, laneY + laneH / 2f, laneH * 0.95f, p);
        }

        // 时间
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(h * 0.026f);
        tp.setColor(withAlpha(Theme.TXT_SUB, alpha));
        canvas.drawText(fmt(infoPos) + "  /  " + fmt(infoDur), laneL, r.bottom - h * 0.022f, tp);
    }

    private static int withAlpha(int color, float a) {
        int al = (int) (((color >>> 24) & 0xFF) * a);
        return (al << 24) | (color & 0x00FFFFFF);
    }

    private static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long sec = ms / 1000;
        long hh = sec / 3600, mm = (sec % 3600) / 60, ss = sec % 60;
        if (hh > 0) return String.format(Locale.US, "%d:%02d:%02d", hh, mm, ss);
        return String.format(Locale.US, "%02d:%02d", mm, ss);
    }

    private int batteryPct() {
        try {
            BatteryManager bm = (BatteryManager) getContext().getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int v = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (v >= 0) return v;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private String ellipsize(String text, float maxW, TextPaint paint) {
        if (text == null) return "";
        if (paint.measureText(text) <= maxW) return text;
        String ell = "…";
        float ew = paint.measureText(ell);
        int lo = 0, hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (paint.measureText(text, 0, mid) + ew <= maxW) lo = mid;
            else hi = mid - 1;
        }
        if (lo <= 0) return ell;
        return text.substring(0, lo) + ell;
    }

    private int wrapCount(String text, float maxW, TextPaint paint) {
        return wrapLines(text, maxW, paint).size();
    }

    /** 按宽度折行绘制，返回实际行数。 */
    private int drawWrapped(Canvas canvas, String text, float x, float firstBaseline,
                            float maxW, float lineH, int maxLines, TextPaint paint) {
        List<String> lines = wrapLines(text, maxW, paint);
        int n = Math.min(maxLines, lines.size());
        for (int i = 0; i < n; i++) {
            String ln = lines.get(i);
            if (i == n - 1 && lines.size() > maxLines) ln = ln + "…";
            canvas.drawText(ln, x, firstBaseline + i * lineH, paint);
        }
        return Math.max(1, n);
    }

    private List<String> wrapLines(String text, float maxW, TextPaint paint) {
        List<String> out = new ArrayList<String>();
        if (text == null || text.isEmpty()) return out;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                out.add(cur.toString());
                cur.setLength(0);
                continue;
            }
            cur.append(c);
            if (paint.measureText(cur.toString()) > maxW && cur.length() > 1) {
                cur.setLength(cur.length() - 1);
                out.add(cur.toString());
                cur.setLength(0);
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
}
