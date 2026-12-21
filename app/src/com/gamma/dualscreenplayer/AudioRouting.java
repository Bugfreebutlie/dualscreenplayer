package com.gamma.dualscreenplayer;

import android.util.Log;

/**
 * 双源音源路由：协调上屏 A 与下屏 B 两路音量，四种模式实时切换。
 * 只改 MediaPlayer.setVolume，不重新 prepare，切换零延迟。
 * 已实机验证：两路 MediaPlayer 可同时 started、同设备输出且不被系统音频焦点 duck。
 *
 * v1.96 双屏分路音量（AYN Thor 等把上下屏做成两路独立系统音量的固件）：
 *   这类固件把「上屏音量 = 系统媒体音量」和「下屏音量 = Settings.System.secondary_screen_volume_level」
 *   拆成两个独立通道：系统音量键和 setStreamVolume 只动得到上屏那一路，下屏的声音只能进系统音量面板去调
 *   （用户反馈：滑块和机身音量键都调不了正在放的声音）。
 *   所以探测到这种固件（splitVolume=true）时，两路各自由 App 软件增益（0..100%）控制：
 *   滑块和音量键直接改「当前出声那一路」的增益，不管它走的是固件的哪一条系统通道都能听见变化；
 *   普通机型 splitVolume=false，增益恒为 1，行为与旧版完全一致。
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

    /** v1.96：本机固件是否把上下屏拆成两路独立系统音量（AYN Thor）。 */
    static boolean splitVolume;
    /** v1.96：分路音量机型上，上屏 A / 下屏 B 各自的 App 内音量（0..100，默认 100）。 */
    static int topPct = 100;
    static int botPct = 100;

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
        if (splitVolume) {
            a *= clampPct(topPct) / 100f;
            b *= clampPct(botPct) / 100f;
        }
        if (top != null) top.setStreamVolume(a);
        if (bot != null) bot.setVolume(b);
    }

    /** 退出双源：恢复上屏单路出声。 */
    static void resetTop() {
        mode = MODE_A;
        apply();
    }

    // ---------------- v1.96：分路音量机型上，滑块 / 音量键调的是「当前出声那一路」 ----------------

    /** 现在实际出声的位掩码：1=上屏 A，2=下屏 B，3=两屏一起，0=全部静音。 */
    static int audibleMask() {
        switch (mode) {
            case MODE_A: return 1;
            case MODE_B: return 2;
            case MODE_BOTH: return 3;
            default: return 0;
        }
    }

    /**
     * 当前滑块 / 音量键该操作哪一路：跟着「出声的那一路」走，保证调了一定听得见。
     * 全部静音时没有出声路，退而求其次调正在控的那块屏（fallbackSide：0=上屏，1=下屏），取消静音即生效。
     */
    static int activeMask(int fallbackSide) {
        int m = audibleMask();
        if (m != 0) return m;
        return fallbackSide == 1 ? 2 : 1;
    }

    static int pctForMask(int mask) {
        // 两路一起时显示上屏读数（拖一下两路会同步到同一档）
        return (mask & 2) != 0 && (mask & 1) == 0 ? clampPct(botPct) : clampPct(topPct);
    }

    static void setPctForMask(int mask, int pct) {
        pct = clampPct(pct);
        if ((mask & 1) != 0) topPct = pct;
        if ((mask & 2) != 0) botPct = pct;
        apply();
    }

    private static int clampPct(int v) {
        return Math.max(0, Math.min(100, v));
    }
}
