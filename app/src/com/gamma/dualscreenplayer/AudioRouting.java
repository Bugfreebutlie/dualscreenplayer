package com.gamma.dualscreenplayer;

import android.util.Log;

/**
 * 双源音源路由：协调上屏 A 与下屏 B 两路音量，四种模式实时切换。
 * 只改 MediaPlayer.setVolume，不重新 prepare，切换零延迟。
 * 已实机验证：两路 MediaPlayer 可同时 started、同设备输出且不被系统音频焦点 duck。
 *
 * v1.97 双屏分路音量（全部机型统一）：
 *   · 系统 STREAM_MUSIC 是「总音量」，只交给机身音量键调（App 内不拦截音量键，不再抢成软件增益）。
 *   · 上屏 A / 下屏 B 各有一路独立的 App 增益（topPct / botPct，0..100），
 *     直接乘在各自 MediaPlayer 的 setVolume 上，单独拖动任一滑条都能听见那一路变。
 * v2.00 音量曲线：
 *   · topPct / botPct 现在是「响度百分比」（0..100），内部按平方映射成 MediaPlayer 的线性幅度
 *     （gain = pct² / 10000）。旧版直接拿 pct/100 当幅度，最低几档（7% ≈ -23dB）就已经很响；
 *     平方后 7% ≈ -46dB、20% ≈ -28dB、50% ≈ -12dB、100% = 满幅，低档才真的轻得下来。
 *   · 系统 STREAM_MUSIC 仍是机身总音量（控制中心 / 系统面板也能调它），App 只乘自己这两路增益。
 */
final class AudioRouting {
    private static final String TAG = "DualPlayer";

    static final int MODE_A = 0;      // 只上屏出声
    static final int MODE_B = 1;      // 只下屏出声
    static final int MODE_BOTH = 2;   // 两路一起出（各压到 0.6 防削波）
    static final int MODE_MUTE = 3;   // 全静音

    static final String[] NAMES = {L.t("上屏 A"), L.t("下屏 B"), L.t("两屏一起"), L.t("全部静音")};

    static int mode = MODE_A;
    /** v1.99：最近一次非静音模式；「全部静音」下按音量 + 用它恢复出声。 */
    static int lastAudible = MODE_A;
    static PlayerController top;     // 上屏 A
    static SecondPlayer bot;         // 下屏 B

    /** 上屏 A / 下屏 B 各自的 App 内音量（0..100，默认 100）。 */
    static int topPct = 100;
    static int botPct = 100;

    static String name() {
        return mode >= 0 && mode < NAMES.length ? NAMES[mode] : "?";
    }

    static void cycle() {
        mode = (mode + 1) % 4;
        if (mode != MODE_MUTE) lastAudible = mode;
        apply();
        Log.i(TAG, "audio route -> " + name());
    }

    static void set(int m) {
        mode = Math.max(0, Math.min(3, m));
        if (mode != MODE_MUTE) lastAudible = mode;
        apply();
    }

    /** v1.99：全部静音时按音量 + → 退回最近一次出声的模式（此前只改 pct、模式仍静音，按了没反应）。 */
    static void unmute() {
        if (mode == MODE_MUTE) set(lastAudible);
    }

    static void apply() {
        float a = 0f, b = 0f;
        switch (mode) {
            case MODE_A: a = 1f; break;
            case MODE_B: b = 1f; break;
            case MODE_BOTH: a = 0.6f; b = 0.6f; break;
            default: break;
        }
        a *= loudnessGain(clampPct(topPct));
        b *= loudnessGain(clampPct(botPct));
        if (top != null) top.setStreamVolume(a);
        if (bot != null) bot.setVolume(b);
    }

    /** v2.00：响度百分比（0..100）→ 线性幅度（平方曲线，低档明显更轻）。 */
    static float loudnessGain(int pct) {
        float x = clampPct(pct) / 100f;
        return x * x;
    }

    /** 退出双源：恢复上屏单路出声。 */
    static void resetTop() {
        mode = MODE_A;
        apply();
    }

    static int clampPct(int v) {
        return Math.max(0, Math.min(100, v));
    }
}
