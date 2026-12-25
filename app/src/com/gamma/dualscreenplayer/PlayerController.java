package com.gamma.dualscreenplayer;

import android.app.Activity;
import android.graphics.Matrix;
import android.graphics.drawable.GradientDrawable;
import android.graphics.SurfaceTexture;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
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
 * 上屏视频播放器。做成普通控制器而不是 Activity，
 * 这样整个应用只有一个 Activity，切"页面"不触发跨 Activity 转场
 * （这台机器跨 Activity 时下屏绘制会阻塞数秒）。
 */
public class PlayerController {

    private static final String TAG = "DSP";

    public interface Callback {
        void onVideoInfo(String title, long durationMs);

        void onProgress(long positionMs, long durationMs);

        void onPlayingChanged(boolean playing);

        void onState(String text);
    }

    private final Activity activity;
    private final Callback callback;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final FrameLayout root;
    private final TextureView texture;
    private final TextView hint;

    private MediaPlayer player;
    private Surface surface;
    private final ArrayList<String> playlist = new ArrayList<String>();
    private int index;
    private int videoW, videoH;
    private boolean prepared;
    private boolean released;
    /** v1.97：儿童时间锁 / 护眼休息期间挂起：不许开播、不许自动连播、不许 toggle 起播。 */
    private boolean hold;
    /** 双源音源路由：本路期望音量（0-1），换片重建 MediaPlayer 后仍会重新应用。 */
    private float streamVolume = 1.0f;

    public void setHold(boolean h) {
        hold = h;
    }

    public boolean isHeld() {
        return hold;
    }

    /** 底层 MediaPlayer 真实是否在出声（不受 hold 影响，兜底静音用）。 */
    public boolean isPlayingRaw() {
        try {
            return player != null && prepared && player.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    /* ---- v1.88：倍速 / 外挂字幕 / 进度记忆 ---- */
    private float speed = 1.0f;
    private SubtitleTrack subs;
    private TextView subView;
    private boolean subOn = true;
    private String lastSubText = null;
    private long resumeFromMs = 0L;
    private long lastSaveAt = 0L;
    private long lastProgressCbAt = 0L;
    private boolean savedCleared = false;   // 刚播完的这集已被清掉进度，别再写回去
    /* v1.98：已看累计的连续性追踪（快进 / 拖动导致位置跳变时不累计那一段） */
    private String lastTickPath = null;
    private long lastTickPos = -1L;
    private long lastTickUptime = 0L;

    private final Runnable ticker = new Runnable() {
        public void run() {
            if (player != null && prepared && callback != null) {
                try {
                    long dur = player.getDuration();
                    if (dur > 0) {
                        long pos = player.getCurrentPosition();
                        long now = SystemClock.uptimeMillis();
                        if (now - lastProgressCbAt >= 380L) {
                            lastProgressCbAt = now;
                            callback.onProgress(pos, dur);
                        }
                        if (now - lastSaveAt >= 3000L) {
                            lastSaveAt = now;
                            WatchProgress.save(activity, currentPath(), pos, dur);
                        }
                        // v1.98：累加「正常连续播放」的时长；seek/快进造成的跳变不计入（≥95% 才标已看）
                        String wp = currentPath();
                        boolean playingNow = player.isPlaying();
                        if (playingNow && wp != null && !wp.isEmpty()) {
                            if (wp.equals(lastTickPath) && lastTickPos >= 0) {
                                long dPos = pos - lastTickPos;
                                long dTime = Math.max(1L, now - lastTickUptime);
                                // 正常倍速最慢 0.5x / 最快 2.0x；放一点余量，超过视为拖动 / seek 跳变
                                if (dPos > 0 && dPos <= Math.max(1600L, dTime * 3L + 600L)) {
                                    WatchProgress.addPlayed(activity, wp, dPos, dur);
                                }
                            }
                            lastTickPath = wp;
                            lastTickPos = pos;
                            lastTickUptime = now;
                        } else {
                            lastTickPath = null;
                            lastTickPos = -1L;
                        }
                        updateSubtitle(pos);
                    }
                } catch (Exception ignored) {
                }
            }
            ui.postDelayed(this, 200);
        }
    };

    public PlayerController(Activity a, Callback cb) {
        this.activity = a;
        this.callback = cb;

        root = new FrameLayout(a);
        root.setBackgroundColor(0xFF000000);

        texture = new TextureView(a);
        root.addView(texture, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        hint = new TextView(a);
        hint.setTextColor(Theme.TXT_PLACEHOLDER);
        hint.setTextSize(15);
        hint.setText(L.t("正在打开…"));
        root.addView(hint, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        // 外挂字幕：贴在画面下沿，白字 + 半透明圆角底 + 阴影
        subView = new TextView(a);
        subView.setTextColor(0xFFFFFFFF);
        subView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 44f);
        subView.setGravity(Gravity.CENTER);
        subView.setMaxLines(3);
        subView.setShadowLayer(6f, 0f, 2f, 0xE6000000);
        GradientDrawable sg = new GradientDrawable();
        sg.setColor(0x99000000);
        sg.setCornerRadius(12f);
        subView.setBackground(sg);
        subView.setPadding(30, 10, 30, 12);
        subView.setVisibility(View.GONE);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        slp.leftMargin = 96;
        slp.rightMargin = 96;
        slp.bottomMargin = 44;
        root.addView(subView, slp);

        texture.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                toggle();
            }
        });
        // 触摸点击仍然有效，但不让上屏画面拿键盘焦点（否则 A/确认会被它当点击吃掉）
        texture.setFocusable(false);
        texture.setFocusableInTouchMode(false);

        texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                surface = new Surface(st);
                if (player == null) openAt(index);
                else player.setSurface(surface);
            }

            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                applyAspect();
            }

            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                if (surface != null) {
                    surface.release();
                    surface = null;
                }
                return true;
            }

            public void onSurfaceTextureUpdated(SurfaceTexture st) {
            }
        });
    }

    public View getView() {
        return root;
    }

    public String currentTitle() {
        if (playlist.isEmpty()) return "";
        return new File(playlist.get(index)).getName();
    }

    /** 当前在播放队列里的第几集（0 起）；儿童控制台显示「第 k / N 集」用。 */
    public int currentIndex() {
        return index;
    }

    /** 当前正在播放的文件路径（双源模式用来决定 B 从哪一集开始）。 */
    public String currentPath() {
        if (playlist.isEmpty()) return "";
        return playlist.get(index);
    }

    /** 片单快照（双源模式在文件夹/单文件播放时借用）。 */
    public java.util.List<String> playlistSnapshot() {
        return new ArrayList<String>(playlist);
    }

    public void setPlaylist(List<String> paths, int start) {
        playlist.clear();
        playlist.addAll(paths);
        index = Math.max(0, Math.min(start, playlist.size() - 1));
    }

    /** 下一次开播要跳到的位置（毫秒）；-1 = 从头。一次性，用完清空。 */
    private int pendingStart = -1;

    /** 上下屏对调时用：换片的同时从原进度接着放。 */
    public void setStartPosition(int ms) { pendingStart = Math.max(-1, ms); }

    public void start() {
        if (surface != null && surface.isValid()) openAt(index);
        ui.removeCallbacks(ticker);  // 只留一条 ticker 链（对调会再次 start）
        ui.post(ticker);
    }

    public void stopTicker() {
        ui.removeCallbacks(ticker);
    }

    public boolean isPlaying() {
        try {
            return !hold && player != null && prepared && player.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    public int videoWidth() { return videoW; }

    public int videoHeight() { return videoH; }

    /** 上屏是不是 4K 片源（本机同时只能解一路 4K，双源要据此提示）。 */
    public boolean is4K() { return Math.max(videoW, videoH) >= 3400; }

    public boolean isPrepared() {
        return prepared && player != null;
    }

    public long position() {
        try {
            return player == null ? 0 : player.getCurrentPosition();
        } catch (Exception e) {
            return 0;
        }
    }

    public long duration() {
        try {
            return player == null ? 0 : player.getDuration();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 开播前的闸门（与 SecondPlayer.Guard 对称）：返回非空 = 这部不能在上屏放。 */
    public interface Guard { String reasonFor(String path); }

    private Guard guard;

    public void setGuard(Guard g) { guard = g; }

    private void openAt(int idx) {
        if (playlist.isEmpty() || released) return;
        if (prepared) saveCurrentProgress();
        int newIdx = Math.max(0, Math.min(idx, playlist.size() - 1));
        final String path = playlist.get(newIdx);
        File f = new File(path);
        if (!f.canRead()) {
            index = newIdx;
            releasePlayer();
            videoW = videoH = 0;
            subs = null;
            lastSubText = null;
            if (subView != null) {
                subView.setText("");
                subView.setVisibility(View.GONE);
            }
            hint.setVisibility(View.VISIBLE);
            hint.setText(L.t("无法读取：\n") + path);
            if (callback != null) {
                callback.onState(L.t("文件无法读取"));
                callback.onPlayingChanged(false);   // releasePlayer 已停掉上一路，播放键要回 ▶
            }
            return;
        }
        // 闸门：下屏正在放 4K 时，上屏再开 4K 一样会把第二路解码器卡死。
        // 拦下时保持正在放的这一集不动（不 release、不改 index）。
        String blocked = guard == null ? null : guard.reasonFor(path);
        if (blocked != null) {
            hint.setVisibility(View.VISIBLE);
            hint.setText(blocked);
            if (callback != null) callback.onState(blocked);
            Log.w(TAG, "A blocked: " + f.getName());
            // 底下还在放片时，这段提示 4.5 秒后自己收掉，别一直挡着画面
            hint.postDelayed(new Runnable() {
                public void run() { if (prepared) hint.setVisibility(View.GONE); }
            }, 4500);
            return;
        }
        index = newIdx;
        releasePlayer();
        videoW = videoH = 0;
        resumeFromMs = 0L;
        savedCleared = false;
        lastSaveAt = 0L;
        lastProgressCbAt = 0L;
        // 同目录同名 .srt / .vtt 字幕
        subs = SubtitleTrack.load(f);
        lastSubText = null;
        if (subView != null) {
            subView.setText("");
            subView.setVisibility(View.GONE);
        }

        hint.setVisibility(View.VISIBLE);
        hint.setText(L.t("正在打开 ") + f.getName());
        if (callback != null) {
            callback.onVideoInfo(f.getName(), 1);
            callback.onState(L.t("正在打开…"));
        }

        player = new MediaPlayer();
        player.setAudioStreamType(AudioManager.STREAM_MUSIC);
        player.setScreenOnWhilePlaying(true);
        player.setVolume(streamVolume, streamVolume);

        try {
            player.setDataSource(path);
        } catch (Exception e) {
            hint.setText(L.t("打开失败：") + e.getMessage());
            Log.e(TAG, "setDataSource failed", e);
            return;
        }

        player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            public void onPrepared(MediaPlayer mp) {
                prepared = true;
                videoW = mp.getVideoWidth();
                videoH = mp.getVideoHeight();
                Log.i(TAG, "prepared " + videoW + "x" + videoH + " dur=" + mp.getDuration());
                applyAspect();
                long dur = mp.getDuration();
                long to = -1L;
                if (pendingStart > 0) {          // 换片对调：从原进度接着放
                    to = pendingStart;
                    pendingStart = -1;
                } else {
                    pendingStart = -1;
                    long saved = WatchProgress.pos(activity, path);   // 上次看到哪了
                    if (saved > 5000L && saved < dur - 2000L) to = saved;
                }
                resumeFromMs = 0L;
                if (to > 0 && to < dur - 1500L) {
                    try {
                        mp.seekTo((int) to);
                        resumeFromMs = to;
                    } catch (Throwable ignored) {
                    }
                }
                lastTickPath = null;
                lastTickPos = -1L;
                hint.setVisibility(View.GONE);
                lastProgressCbAt = SystemClock.uptimeMillis();
                lastSaveAt = lastProgressCbAt;
                if (hold) {
                    // v1.97：prepared 时已经被时间锁/护眼休息挂起：只准备好不 start，杜绝「锁屏后后台还有声音」
                    mp.pause();
                    Log.i(TAG, "A prepared but held (kid gate)");
                    if (callback != null) {
                        callback.onVideoInfo(new File(path).getName(), dur);
                        callback.onPlayingChanged(false);
                    }
                    return;
                }
                mp.start();
                applySpeed();
                if (callback != null) {
                    callback.onVideoInfo(new File(path).getName(), dur);
                    callback.onPlayingChanged(true);
                    callback.onProgress(resumeFromMs > 0 ? resumeFromMs : 0, dur);
                    if (resumeFromMs > 0) {
                        callback.onState(L.t("已从 ") + WatchProgress.timeText(resumeFromMs) + L.t(" 继续播放"));
                    }
                }
            }
        });

        player.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
            public void onVideoSizeChanged(MediaPlayer mp, int w, int h) {
                videoW = w;
                videoH = h;
                applyAspect();
            }
        });

        player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            public void onCompletion(MediaPlayer mp) {
                // v1.98：先按「实际累计 ≥95%」复核已看，再清续播进度（已看记录单独存，不清）
                try {
                    WatchProgress.onCompleted(activity, path, mp.getDuration());
                } catch (Throwable ignored) {
                }
                WatchProgress.clear(activity, path);
                savedCleared = true;
                lastTickPath = null;
                lastTickPos = -1L;
                // v1.97：时间锁/休息期间绝不再自动连播下一集（原来会绕过锁屏在后台继续放）
                if (hold) {
                    if (callback != null) callback.onPlayingChanged(false);
                    return;
                }
                if (index + 1 < playlist.size()) openAt(index + 1);
                else if (callback != null) callback.onPlayingChanged(false);
            }
        });

        player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            public boolean onError(MediaPlayer mp, int what, int extra) {
                Log.e(TAG, "player error what=" + what + " extra=" + extra);
                hint.setVisibility(View.VISIBLE);
                hint.setText(L.t("播放出错 (") + what + "/" + extra + ")");
                if (callback != null) {
                    callback.onState(L.t("播放出错 ") + what + "/" + extra);
                    callback.onPlayingChanged(false);
                }
                return true;
            }
        });

        if (surface != null && surface.isValid()) player.setSurface(surface);

        try {
            player.prepareAsync();
        } catch (Exception e) {
            hint.setText(L.t("准备失败：") + e.getMessage());
            Log.e(TAG, "prepareAsync failed", e);
        }
    }

    /** 等比自适应：保持原始宽高比，居中，多余区域留黑边。 */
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
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.reset();
            } catch (Exception ignored) {
            }
            player.release();
            player = null;
        }
        prepared = false;
        lastTickPath = null;
        lastTickPos = -1L;
    }

    /** 设置本路音量（0-1），实时生效；换片重建后会沿用该值。 */
    public void setStreamVolume(float v) {
        streamVolume = Math.max(0f, Math.min(1f, v));
        if (player != null) {
            try { player.setVolume(streamVolume, streamVolume); } catch (Exception ignored) {}
        }
    }

    /** 只暂停不切换（儿童锁 / 护眼用）：已经在暂停或还没 prepared 也安全。 */
    public void pause() {
        if (player == null || !prepared) return;
        try {
            if (player.isPlaying()) {
                player.pause();
                saveCurrentProgress();
                if (callback != null) callback.onPlayingChanged(false);
            }
        } catch (Exception ignored) {
        }
    }

    /** v2.00：后台暂停后回到前台接着放（只恢复、不切换；hold / 没 prepared 时安全忽略）。 */
    public void resume() {
        if (hold) return;
        if (player == null || !prepared) return;
        try {
            if (!player.isPlaying()) {
                player.start();
                applySpeed();
                if (callback != null) callback.onPlayingChanged(true);
            }
        } catch (Exception ignored) {
        }
    }

    public void toggle() {
        if (hold) return;
        if (player == null || !prepared) return;
        try {
            if (player.isPlaying()) {
                player.pause();
                saveCurrentProgress();
                if (callback != null) callback.onPlayingChanged(false);
            } else {
                if (savedCleared) {
                    savedCleared = false;
                    try { player.seekTo(0); } catch (Exception ignored) {}
                    resumeFromMs = 0L;
                }
                player.start();
                applySpeed();
                if (callback != null) callback.onPlayingChanged(true);
            }
        } catch (Exception ignored) {
        }
    }

    public void seekTo(int ms) {
        if (player == null || !prepared) return;
        try {
            player.seekTo(ms);
            // v1.98：拖动 / ±10s / 快进都不算「看过」；重置连续性基线，seek 造成的跳变被 dPos 上限过滤
            lastTickPath = null;
            lastTickPos = -1L;
        } catch (Exception ignored) {
        }
    }

    public void skip(int seconds) {
        if (player == null || !prepared) return;
        long target = position() + seconds * 1000L;
        long dur = duration();
        if (target < 0) target = 0;
        if (dur > 0 && target > dur) target = dur;
        seekTo((int) target);
        if (callback != null) callback.onProgress(target, dur);
    }

    public void next() {
        if (index + 1 < playlist.size()) openAt(index + 1);
    }

    public void prev() {
        if (index > 0) openAt(index - 1);
    }

    /* ================= v1.88：进度记忆 / 倍速 / 外挂字幕 ================= */

    /** 把当前这一集的位置写进进度库（暂停 / 切集 / 停止时调用）。 */
    private void saveCurrentProgress() {
        try {
            if (savedCleared || player == null || playlist.isEmpty()) return;
            if (index < 0 || index >= playlist.size()) return;
            WatchProgress.save(activity, playlist.get(index), player.getCurrentPosition(),
                    player.getDuration());
            WatchProgress.prune(activity);
        } catch (Throwable ignored) {
        }
    }

    /** 这次开播是不是从上次进度续播的（毫秒）；0 = 从头。 */
    public long resumedFromMs() {
        return resumeFromMs;
    }

    /** 从头重播当前这一集（清掉已保存的进度）。 */
    public void restartCurrent() {
        if (player == null || !prepared || playlist.isEmpty()) return;
        savedCleared = false;
        String path = playlist.get(index);
        WatchProgress.clear(activity, path);
        resumeFromMs = 0L;
        lastTickPath = null;
        lastTickPos = -1L;
        try {
            player.seekTo(0);
        } catch (Exception ignored) {
        }
        if (!player.isPlaying()) {
            try {
                player.start();
                applySpeed();
                if (callback != null) callback.onPlayingChanged(true);
            } catch (Exception ignored) {
            }
        }
        long dur = duration();
        if (callback != null) {
            callback.onProgress(0, dur);
            callback.onState(L.t("已从头播放"));
        }
    }

    public float speed() {
        return speed;
    }

    /** 设置倍速（0.5x..2.0x），立即生效并沿用到后面的集。 */
    public void setSpeed(float s) {
        float v = Math.max(0.5f, Math.min(2.0f, s));
        if (Math.abs(v - speed) < 0.001f) return;
        speed = v;
        applySpeed();
    }

    private void applySpeed() {
        if (player == null || !prepared) return;
        try {
            boolean wasPlaying = player.isPlaying();
            PlaybackParams pp = player.getPlaybackParams();
            if (pp == null) pp = new PlaybackParams();
            pp.setSpeed(speed);
            player.setPlaybackParams(pp);
            // 部分机型 setPlaybackParams 会把暂停的片子唤醒，这里按原状态恢复
            if (!wasPlaying && player.isPlaying()) player.pause();
            if (Math.abs(speed - 1.0f) < 0.001f) {
                lastSaveAt = SystemClock.uptimeMillis();
            }
        } catch (Throwable t) {
            Log.w(TAG, "setSpeed(" + speed + ") failed: " + t);
        }
    }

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
        lastSubText = null;     // 强制下一帧刷新
        if (!subOn && subView != null) {
            subView.setVisibility(View.GONE);
            subView.setText("");
        } else if (subOn && player != null && prepared) {
            updateSubtitle(position());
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

    public void release() {
        if (prepared) saveCurrentProgress();
        released = true;
        stopTicker();
        releasePlayer();
        if (surface != null) {
            surface.release();
            surface = null;
        }
    }
}
