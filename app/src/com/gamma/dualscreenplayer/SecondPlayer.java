package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 下屏第二路视频播放器：跑在 BottomActivity（display 1）上，独立 MediaPlayer + TextureView。
 * 结构对齐 PlayerController，便于音源路由统一调度；上屏 A 不受影响。
 *
 * 实机（GammaOS Next Lite）：Activity 方式在下屏持续刷视频稳定 29-30fps，
 * 无 dequeueBuffer -110 卡死（Presentation 方式才会卡，故不用 Presentation）。
 */
public class SecondPlayer implements TextureView.SurfaceTextureListener {

    private static final String TAG = "DualPlayer";

    public interface Callback {
        void onBInfo(String title, long durationMs);
        void onBProgress(long pos, long dur);
        void onBPlaying(boolean playing);
        void onBState(String text);
        /** 这一部被闸门拦下（两路 4K）：上屏要弹窗把原因说清楚。 */
        void onBBlocked(String path, String reason);
    }

    /**
     * 开播前的闸门：返回非空 = 这个文件不能在下屏放（原因就是返回值）。
     *
     * 本机同一时刻只能硬解一路 4K：上屏在放 4K 时，下屏再开任何 4K（不管是续播、
     * 换片、上一集下一集、还是自动连播）第二路解码器都会直接卡死。
     * 所有开播路径最终都走 openAt，闸门放在这里才不会有漏网的入口。
     */
    public interface Guard {
        String reasonFor(String path);
    }

    private final Context ctx;
    private final Callback cb;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final FrameLayout root;
    private final TextureView texture;
    private final TextView hint;
    private final TextView subView;

    /* v1.89 对齐单屏控制台：外挂字幕 / 倍速 / 从头 */
    private SubtitleTrack subs;
    private boolean subOn = true;
    private String lastSubText;
    private float speed = 1f;

    private Surface surface;
    private MediaPlayer mp;
    private final ArrayList<String> playlist = new ArrayList<String>();
    private int index;
    private int videoW, videoH;
    private int lastTexW, lastTexH;
    private boolean prepared;
    private boolean released;
    /** 下一次 openAt 要跳到的位置（续播用）；一次性，用完清空。 */
    private int pendingStart = -1;
    /** 当前这一次 openAt 生效的起播位置。 */
    private int openStartMs = -1;
    /** 每次 openAt 递增：看门狗/回调只看自己那一代，旧的一律作废。 */
    private int prepareToken;
    /** false = surface 就绪也不要自动开播（4K 两路冲突被拦下时用，等用户换片）。 */
    private boolean autoStart = true;
    /** 开播闸门（两路 4K 拦截）；由 MainActivity 装上，null = 不拦。 */
    private Guard guard;
    /** 解码看门狗：这么久还没 prepared 就认定第二路解码器起不来，给提示而不是干等。 */
    private static final long PREPARE_TIMEOUT_MS = 9000;
    private float volume = 0f;   // 默认静音，由 AudioRouting 决定
    /** v1.97：儿童时间锁 / 护眼休息期间挂起：不许开播、不许自动连播下一集、不许 toggle 起播。 */
    private boolean hold;

    public void setHold(boolean h) {
        hold = h;
    }

    public boolean isHeld() {
        return hold;
    }

    /** 底层 MediaPlayer 真实是否在出声（不受 hold 影响，兜底静音用）。 */
    public boolean isPlayingRaw() {
        try { return mp != null && prepared && mp.isPlaying(); } catch (Exception e) { return false; }
    }

    private final Runnable ticker = new Runnable() {
        public void run() {
            if (mp != null && prepared) {
                try {
                    int pos = mp.getCurrentPosition();
                    long d = mp.getDuration();
                    if (cb != null && d > 0) cb.onBProgress(pos, d);
                    updateSubtitle(pos);
                } catch (Exception ignored) {}
            }
            // 面板收起/展开会让画面区域尺寸变化，尺寸一变就重算等比缩放（兜底，部分机型不回调）
            int tw = texture.getWidth(), th = texture.getHeight();
            if (tw != lastTexW || th != lastTexH) {
                lastTexW = tw;
                lastTexH = th;
                applyAspect();
            }
            ui.postDelayed(this, 250);
        }
    };

    public SecondPlayer(Context c, Callback cb) {
        this.ctx = c;
        this.cb = cb;
        root = new FrameLayout(c);
        root.setBackgroundColor(0xFF000000);
        texture = new TextureView(c);
        texture.setOpaque(true);
        root.addView(texture, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        hint = new TextView(c);
        hint.setTextColor(Theme.TXT_PLACEHOLDER);
        hint.setTextSize(16);
        hint.setText(L.t("副屏：正在打开…"));
        root.addView(hint, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        // 外挂字幕：和上屏同款（白字 + 半透明圆角底 + 阴影），贴画面下沿居中
        subView = new TextView(c);
        subView.setTextColor(0xFFFFFFFF);
        subView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 32f);
        subView.setGravity(Gravity.CENTER);
        subView.setMaxLines(3);
        subView.setShadowLayer(5f, 0f, 2f, 0xE6000000);
        GradientDrawable sg = new GradientDrawable();
        sg.setColor(0x99000000);
        sg.setCornerRadius(10f);
        subView.setBackground(sg);
        subView.setPadding(24, 8, 24, 10);
        subView.setVisibility(View.GONE);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        slp.leftMargin = 64;
        slp.rightMargin = 64;
        slp.bottomMargin = 36;
        root.addView(subView, slp);
        // 快捷条/面板显隐会让画面区尺寸变化：布局一变立刻重算等比缩放（不等 250ms ticker）
        texture.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                if (r - l != or - ol || b - t != ob - ot) applyAspect();
            }
        });
        texture.setSurfaceTextureListener(this);
    }

    public View getView() { return root; }

    public void setPlaylist(List<String> paths, int start) {
        playlist.clear();
        playlist.addAll(paths);
        index = Math.max(0, Math.min(start, playlist.size() - 1));
    }

    public String currentTitle() {
        if (playlist.isEmpty()) return "";
        return new File(playlist.get(index)).getName();
    }

    public String currentPath() {
        if (playlist.isEmpty()) return null;
        return playlist.get(index);
    }

    public int index() { return index; }

    public java.util.List<String> playlistSnapshot() { return new ArrayList<String>(playlist); }

    /** 记住下次开播要跳到哪（退出双源后一键续播用）。 */
    public void setStartPosition(int ms) { pendingStart = Math.max(-1, ms); }

    public void setAutoStart(boolean b) { autoStart = b; }

    public void setGuard(Guard g) { guard = g; }

    /** 这个文件能不能在下屏放；null/空 = 能。 */
    private String blockedReason(String path) {
        return guard == null ? null : guard.reasonFor(path);
    }

    public boolean isPrepared() { return prepared && mp != null; }

    public int videoWidth() { return videoW; }
    public int videoHeight() { return videoH; }
    /** 是否 4K 级片源（本机同时只能解一路 4K，用于提示）。 */
    public boolean is4K() { return Math.max(videoW, videoH) >= 3400; }

    /** 黑屏时至少给一句人话，而不是一片黑。 */
    public void showHint(String text) {
        if (hint == null) return;
        hint.setVisibility(View.VISIBLE);
        hint.setText(text);
    }

    public void start() {
        ui.removeCallbacks(ticker);  // 只留一条 ticker 链（重复 post 会让进度/字幕刷新叠成每 125ms 一次）
        ui.post(ticker);
        if (mp != null) return;      // surface 回调已经开播，别再来一次（会丢掉续播位置）
        if (surface != null && surface.isValid()) openAt(index);
    }

    /**
     * 强制按当前片单重开一遍（上下对调专用）。
     * start() 在「已经在播」时会直接早退，否则续播位置会被冲掉；但对调时片单已经换过、
     * 必须真的换片，所以这里走 openAt —— 它一进来就 releaseMp，顺带把旧解码器释放掉。
     */
    public void reload() {
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        if (surface != null && surface.isValid()) openAt(index);
    }

    public void setVolume(float v) {
        volume = Math.max(0f, Math.min(1f, v));
        if (mp != null) {
            try { mp.setVolume(volume, volume); } catch (Exception ignored) {}
        }
    }

    /** 等比自适应：保持原始宽高比，居中，多余区域留黑边（与上屏 PlayerController 一致）。 */
    private void applyAspect() {
        if (videoW <= 0 || videoH <= 0) return;
        int vw = texture.getWidth();
        int vh = texture.getHeight();
        if (vw <= 0 || vh <= 0) return;
        float scale = Math.min((float) vw / videoW, (float) vh / videoH);
        float dw = videoW * scale;
        float dh = videoH * scale;
        Matrix m = new Matrix();
        m.setScale(dw / vw, dh / vh);
        m.postTranslate((vw - dw) / 2f, (vh - dh) / 2f);
        texture.setTransform(m);
        Log.i(TAG, "B aspect v=" + videoW + "x" + videoH + " tex=" + vw + "x" + vh
                + " -> " + Math.round(dw) + "x" + Math.round(dh)
                + " bars=" + Math.round((vh - dh) / 2f) + "x" + Math.round((vw - dw) / 2f));
    }

    /** 外部（面板收起/展开后）主动重算一次等比缩放。 */
    public void refreshAspect() {
        applyAspect();
    }

    private void releaseMp() {
        if (mp != null) {
            try { mp.stop(); } catch (Exception ignored) {}
            try { mp.release(); } catch (Exception ignored) {}
            mp = null;
        }
        prepared = false;
    }

    private void openAt(int idx) {
        if (playlist.isEmpty() || released) return;
        // 选片台直接 switchTo→openAt 时不会走 start()，这里统一保证进度/字幕 ticker 在跑（去掉重复）
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        index = ((idx % playlist.size()) + playlist.size()) % playlist.size();
        openStartMs = pendingStart > 0 ? pendingStart : -1;
        pendingStart = -1;
        releaseMp();
        videoW = videoH = 0;
        final int token = ++prepareToken;
        final String path = playlist.get(index);
        File f = new File(path);
        if (!f.canRead()) {
            // 上一集的字幕别留在新一集上；面板状态也一起清掉
            subs = null;
            lastSubText = null;
            if (subView != null) {
                subView.setText("");
                subView.setVisibility(View.GONE);
            }
            hint.setVisibility(View.VISIBLE);
            hint.setText(L.t("副屏无法读取：\n") + path);
            if (cb != null) {
                cb.onBInfo(f.getName(), 1);
                cb.onBPlaying(false);        // 上一路已经 release：播放键不能还停在 ⏸
                cb.onBState(L.t("下屏读不到：") + f.getName());
            }
            return;
        }
        hint.setVisibility(View.VISIBLE);
        hint.setText(L.t("副屏：正在打开 ") + f.getName());
        // 闸门：两路 4K 一定起不来（第二路解码器 configure 就卡死）。宁可这块屏明说，
        // 也不要把整个系统拖进「画面冻住、只能重启」。先判再加载字幕，被拦下的片子
        // 不该带着「字幕 · 开」的状态。
        String blocked = blockedReason(path);
        if (blocked != null) {
            subs = null;
            lastSubText = null;
            if (subView != null) {
                subView.setText("");
                subView.setVisibility(View.GONE);
            }
            hint.setText(blocked);
            if (cb != null) {
                cb.onBInfo(f.getName(), 1);
                cb.onBPlaying(false);
                cb.onBState(L.t("下屏已拦下：") + f.getName() + L.t("（两路 4K）"));
                cb.onBBlocked(path, blocked);
            }
            Log.w(TAG, "B blocked: " + f.getName() + " (two 4K streams)");
            return;                       // 不建 MediaPlayer，硬件解码器一个都不占
        }
        // 外挂字幕：换集时重新按「同目录同名 / 语言后缀」规则找一次
        subs = SubtitleTrack.load(f);
        lastSubText = null;
        if (subView != null) {
            subView.setText("");
            subView.setVisibility(View.GONE);
        }
        if (cb != null) cb.onBInfo(f.getName(), 1);

        MediaPlayer p = new MediaPlayer();
        try {
            p.setAudioStreamType(AudioManager.STREAM_MUSIC);
            p.setDataSource(path);
            p.setScreenOnWhilePlaying(true);
            p.setLooping(false);
            p.setVolume(volume, volume);
            p.setSurface(surface);
            p.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer m) {
                    if (token != prepareToken) return;      // 已经换到别的片了，这一代作废
                    prepared = true;
                    videoW = m.getVideoWidth();
                    videoH = m.getVideoHeight();
                    long dur = m.getDuration();
                    applyAspect();
                    hint.setVisibility(View.GONE);
                    if (openStartMs > 0) {
                        try { m.seekTo(openStartMs); } catch (Exception ignored) {}
                        Log.i(TAG, "B resume seek -> " + openStartMs + "ms");
                        openStartMs = -1;
                    }
                    if (hold) {
                        // v1.97：挂起中只准备不播，杜绝锁屏后下屏这一路还在后台出声
                        Log.i(TAG, "B prepared but held (kid gate)");
                        if (cb != null) {
                            cb.onBInfo(new File(path).getName(), dur);
                            cb.onBPlaying(false);
                        }
                        return;
                    }
                    try { m.start(); } catch (Exception ignored) {}
                    applySpeed();
                    if (cb != null) {
                        cb.onBInfo(new File(path).getName(), dur);
                        cb.onBPlaying(true);
                        cb.onBProgress(0, dur);
                    }
                    Log.i(TAG, "B prepared " + new File(path).getName());
                }
            });
            p.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                public void onVideoSizeChanged(MediaPlayer m, int w, int h) {
                    videoW = w;
                    videoH = h;
                    applyAspect();
                }
            });
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer m) {
                    if (token != prepareToken) return;
                    // v1.97：挂起期间不许自动连播下一集（否则锁屏/休息后 B 路仍在后台响）
                    if (hold) {
                        if (cb != null) cb.onBPlaying(false);
                        return;
                    }
                    if (index + 1 < playlist.size()) {
                        String why = blockedReason(playlist.get(index + 1));
                        if (why != null) {          // 自动连播的下一集是 4K：停在这里并说明
                            showBlocked(playlist.get(index + 1), why);
                            if (cb != null) cb.onBPlaying(false);
                        } else {
                            openAt(index + 1);
                        }
                    } else if (cb != null) cb.onBPlaying(false);
                }
            });
            p.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer m, int what, int extra) {
                    if (token != prepareToken) return true;      // 已经换片，旧实例的报错忽略
                    prepared = false;
                    hint.setVisibility(View.VISIBLE);
                    hint.setText(L.t("副屏播放出错 ") + what + "/" + extra);
                    if (cb != null) {
                        cb.onBPlaying(false);
                        cb.onBState(L.t("副屏出错 ") + what + "/" + extra);
                    }
                    Log.e(TAG, "B error " + what + "/" + extra);
                    return true;
                }
            });
            p.prepareAsync();
            mp = p;
            // 看门狗：第二路解码器起不来时 prepareAsync 可能永远不回调（就是「卡死」的样子）。
            // 到点还没 prepared，就在下屏明说，并且把这一路放掉，不去跟硬件硬耗。
            ui.postDelayed(new Runnable() {
                public void run() {
                    if (token != prepareToken || prepared || released || mp == null) return;
                    hint.setVisibility(View.VISIBLE);
                    hint.setText(L.t("下屏这一路没能起来（多半是上屏在放 4K）\n")
                            + L.t("本机同一时刻只能硬解一路 4K\n")
                            + L.t("· 下屏请选 1080p / 720p；或\n")
                            + L.t("· 上屏先换成 1080p 再让下屏放这部"));
                    if (cb != null) cb.onBState(L.t("下屏解码超时，已停下屏"));
                    Log.w(TAG, "B prepare timeout (" + PREPARE_TIMEOUT_MS + "ms): " + new File(path).getName());
                    final MediaPlayer dead = mp;
                    mp = null;
                    prepared = false;
                    // 卡死的解码器在后台放掉：主线程调 release 可能也会被拖住
                    new Thread(new Runnable() {
                        public void run() {
                            try { dead.reset(); } catch (Throwable ignored) {}
                            try { dead.release(); } catch (Throwable ignored) {}
                        }
                    }, "B-dead-codec").start();
                }
            }, PREPARE_TIMEOUT_MS);
        } catch (Exception e) {
            hint.setText(L.t("副屏打开失败：") + e.getMessage());
            Log.e(TAG, "B open exception", e);
            try { p.release(); } catch (Exception ignored) {}
        }
    }

    /** v2.00：后台暂停后回到前台接着放（只恢复、不切换）。 */
    public void resume() {
        if (hold) return;
        if (mp == null || !prepared) return;
        try {
            if (!mp.isPlaying()) {
                mp.start();
                applySpeed();
                if (cb != null) cb.onBPlaying(true);
            }
        } catch (Exception ignored) {}
    }

    public void toggle() {
        if (hold) return;
        if (mp == null || !prepared) return;
        try {
            if (mp.isPlaying()) { pause(); }
            else {
                mp.start();
                applySpeed();     // 暂停期间换过倍速，恢复播放时补一次（和上屏一致）
                if (cb != null) cb.onBPlaying(true);
            }
        } catch (Exception ignored) {}
    }

    /** 只暂停不切换（护眼休息用）：已经在暂停态也不会误启动。 */
    public void pause() {
        if (mp == null || !prepared) return;
        try {
            if (mp.isPlaying()) { mp.pause(); if (cb != null) cb.onBPlaying(false); }
        } catch (Exception ignored) {}
    }

    public void seekTo(int ms) {
        if (mp == null || !prepared) return;
        try { mp.seekTo(ms); } catch (Exception ignored) {}
    }

    public void skip(int seconds) {
        if (mp == null || !prepared) return;
        try {
            long t = mp.getCurrentPosition() + seconds * 1000L;
            long d = mp.getDuration();
            if (t < 0) t = 0;
            if (d > 0 && t > d) t = d;
            mp.seekTo((int) t);
        } catch (Exception ignored) {}
    }

    /**
     * 上一集 / 下一集。目标被闸门拦下时：**不换集、不释放正在放的这一集**，
     * 只在下屏显示原因（否则 4K 那集一走 openAt 就把当前画面顶黑，还可能卡死解码器）。
     */
    public void next() {
        if (index + 1 >= playlist.size()) return;
        String why = blockedReason(playlist.get(index + 1));
        if (why != null) { showBlocked(playlist.get(index + 1), why); return; }
        openAt(index + 1);
    }

    public void prev() {
        if (index <= 0) return;
        String why = blockedReason(playlist.get(index - 1));
        if (why != null) { showBlocked(playlist.get(index - 1), why); return; }
        openAt(index - 1);
    }

    private void showBlocked(String path, String why) {
        // 正在放的那一集画面不动：只有黑屏（没在播）时才把原因整段盖上去
        if (!prepared) {
            hint.setVisibility(View.VISIBLE);
            hint.setText(why);
        }
        if (cb != null) {
            cb.onBState(L.t("下屏不能放「") + new File(path).getName() + L.t("」：上屏在放 4K，本机同时只能解一路"));
            cb.onBBlocked(path, why);
        }
        Log.w(TAG, "B episode blocked: " + new File(path).getName());
    }

    /** 下屏自己那份清单的集数（面板上点上一曲/下一曲到底时用来提示，别让人以为是上屏的边界）。 */
    public int playlistSize() { return playlist.size(); }

    /**
     * 选片态单片指定：B 已经附着在 TextureView 上，这里只换数据源重开，
     * 不动 surface / view 树，画面黑一下即可，A 完全不受影响。
     */
    public void switchTo(String path) {
        switchTo(path, -1);
    }

    /** 换片并指定起播位置（-1 = 从头）。 */
    public void switchTo(String path, int startMs) {
        if (path == null) return;
        int idx = playlist.indexOf(path);
        if (idx < 0) {
            playlist.add(0, path);
            idx = 0;
        }
        if (startMs > 0) pendingStart = startMs;
        openAt(idx);
    }

    /**
     * 换片时把「清单」也一起换掉。
     *
     * 旧逻辑只换数据源（playlist.add(0, path)），清单还是进双源时那一份 —— 通常就是上屏正在放的那份，
     * 于是面板上的「上一曲 / 下一曲」会跑回上屏的清单里（用户反馈：点上一曲播的是上屏列表的上一集）。
     * 现在由调用方传入「这一集所在的整份清单」，B 的上一曲/下一曲就只在它自己的清单里走。
     */
    public void switchTo(String path, List<String> list) {
        if (path == null) return;
        if (list == null || list.isEmpty()) {
            switchTo(path);
            return;
        }
        playlist.clear();
        playlist.addAll(list);
        int i = playlist.indexOf(path);
        if (i < 0) {
            playlist.add(0, path);
            i = 0;
        }
        index = i;
        Log.i(TAG, "B playlist <- " + list.size() + " items, idx=" + i + " " + new File(path).getName());
        openAt(i);
    }

    /* ---- v1.89：对齐单屏控制台的外挂字幕 / 倍速 / 从头 ---- */

    public boolean hasSubtitle() {
        return subs != null && subs.size() > 0;
    }

    public boolean subtitleOn() {
        return subOn;
    }

    public String subtitleLabel() {
        return subs == null ? "" : subs.label();
    }

    /** 字幕开/关（只影响显示，不换片）。 */
    public void toggleSubtitle() {
        subOn = !subOn;
        lastSubText = null;
        if (!subOn && subView != null) {
            subView.setVisibility(View.GONE);
            subView.setText("");
        } else if (subOn && mp != null && prepared) {
            updateSubtitle(mp.getCurrentPosition());
        }
    }

    private void updateSubtitle(long posMs) {
        if (subView == null) return;
        if (subs == null || !subOn) {
            if (subView.getVisibility() != View.GONE) subView.setVisibility(View.GONE);
            lastSubText = null;
            return;
        }
        String t = subs.textAt(posMs);
        if (t == null) {
            if (subView.getVisibility() != View.GONE) subView.setVisibility(View.GONE);
            lastSubText = null;
            return;
        }
        if (!t.equals(lastSubText)) {
            lastSubText = t;
            subView.setText(t);
            subView.setVisibility(View.VISIBLE);
        } else if (subView.getVisibility() != View.VISIBLE) {
            subView.setVisibility(View.VISIBLE);
        }
    }

    public float speed() { return speed; }

    /** 设置倍速（0.75x..2.0x），立即生效并在换集后沿用。 */
    public void setSpeed(float s) {
        float v = Math.max(0.5f, Math.min(2.0f, s));
        if (Math.abs(v - speed) < 0.001f) return;
        speed = v;
        applySpeed();
    }

    private void applySpeed() {
        if (mp == null || !prepared) return;
        try {
            boolean wasPlaying = mp.isPlaying();
            PlaybackParams pp = mp.getPlaybackParams();
            if (pp == null) pp = new PlaybackParams();
            pp.setSpeed(speed);
            mp.setPlaybackParams(pp);
            if (!wasPlaying && mp.isPlaying()) mp.pause();
        } catch (Throwable t) {
            Log.w(TAG, "B setSpeed(" + speed + ") failed: " + t);
        }
    }

    /** 从头重播下屏当前这一集。 */
    public void restartCurrent() {
        if (mp == null || !prepared) return;
        try {
            mp.seekTo(0);
            if (!mp.isPlaying()) {
                mp.start();
                if (cb != null) cb.onBPlaying(true);
            }
            if (cb != null) {
                cb.onBProgress(0, duration());
                cb.onBState(L.t("下屏已从头播放"));
            }
        } catch (Exception ignored) {}
    }

    public boolean isPlaying() { try { return !hold && mp != null && mp.isPlaying(); } catch (Exception e) { return false; } }
    public long position() { try { return mp == null ? 0 : mp.getCurrentPosition(); } catch (Exception e) { return 0; } }
    public long duration() { try { return mp == null ? 0 : mp.getDuration(); } catch (Exception e) { return 0; } }

    public void release() {
        released = true;
        ui.removeCallbacks(ticker);
        releaseMp();
        if (surface != null) { surface.release(); surface = null; }
    }

    // ---------------- TextureView ----------------
    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        surface = new Surface(st);
        if (mp == null && autoStart) openAt(index);
        else try { mp.setSurface(surface); } catch (Exception ignored) {}
    }
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
        applyAspect();
    }
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        releaseMp();
        if (surface != null) { surface.release(); surface = null; }
        return true;
    }
    public void onSurfaceTextureUpdated(SurfaceTexture st) {}
}
