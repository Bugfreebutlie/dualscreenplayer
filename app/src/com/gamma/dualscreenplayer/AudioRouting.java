package com.gamma.dualscreenplayer;

import android.util.Log;

/**
 * 双源音源路由：协调上屏 A 与下屏 B 两路音量，四种模式实时切换。
 * 只改 MediaPlayer.setVolume，不重新 prepare，切换零延迟。
 * 已实机验证：两路 MediaPlayer 可同时 started、同设备输出且不被系统音频焦点 duck。
 */
final class AudioRouting {
    private static final String TAG = "DualPlayer";

    static final int MODE_A = 0;      // 只上屏出声
    static final int MODE_B = 1;      // 只下屏出声
    static final int MODE_BOTH = 2;   // 两路一起出（各压到 0.6 防削波）
    static final int MODE_MUTE = 3;   // 全静音

    static final String[] NAMES = {L.t("上屏 A"), L.t("下屏 B"), L.t("两屏一起"), L.t("全部静音")};

    static int mode = MODE_A;
    static PlayerController top;     // 上屏 A
    static SecondPlayer bot;         // 下屏 B

    static String name() {
        return mode >= 0 && mode < NAMES.length ? NAMES[mode] : "?";
    }

    static void cycle() {
        mode = (mode + 1) % 4;
        apply();
        Log.i(TAG, "audio route -> " + name());
    }

    static void set(int m) {
        mode = Math.max(0, Math.min(3, m));
        apply();
    }

    static void apply() {
        float a = 0f, b = 0f;
        switch (mode) {
            case MODE_A: a = 1f; break;
            case MODE_B: b = 1f; break;
            case MODE_BOTH: a = 0.6f; b = 0.6f; break;
            default: break;
        }
        if (top != null) top.setStreamVolume(a);
        if (bot != null) bot.setVolume(b);
    }

    /** 退出双源：恢复上屏满音量。 */
    static void resetTop() {
        mode = MODE_A;
        if (top != null) top.setStreamVolume(1f);
    }
}
