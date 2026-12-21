package com.gamma.dualscreenplayer;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 儿童守护模式的状态与设置（纯数据，不碰 UI）。
 *
 * 单独存一个 SharedPreferences 文件，和片单库 "library" / 界面偏好 "ui_state" 都分开，
 * 免得 Library.write() 的 editor.clear() 或偏好改动把儿童设置清掉。
 *
 * 设计口径（v1.74 起重做）：
 *   · 儿童模式只认「一个文件夹」（dir），里面（含子文件夹）的视频就是孩子的全部片源，
 *     不再绑定某个片单，孩子端没有任何编辑/换源入口。
 *   · 家长密码（pin）只守「出口和设置」：退出儿童模式、改设置、时间锁解锁、护眼解锁；
 *     进入儿童模式不需要密码（首次设置时设好密码和文件夹就直接进）。
 *   · 时间锁：每日总时长 dailyMin（0=不限）、可看时段 winStart..winEnd（-1=不限）、
 *     连续观看休息 restMin（到点休息 20 秒，护眼底）。
 *   · 只统计真正在播放的秒数；跨天自动清零（按 dayKey 判断）。
 */
public final class KidMode {

    private static final String PREF = "kid_mode";

    private static final String K_PIN = "pin";
    private static final String K_DIR = "dir";          // 儿童文件夹绝对路径（白名单）
    private static final String K_ON = "on";            // 儿童态是否开启（跨重启保持）
    private static final String K_WATCH = "watchSec";   // 本次连续观看秒数（护眼计时）

    /** 时间锁设置。 */
    private static final String K_REST_MIN = "restMin";     // 连续观看休息阈值（分钟）
    private static final String K_DAILY_MIN = "dailyMin";   // 每日总时长（分钟，0=不限）

    private static final String K_WIN_START = "winStart";   // 可看时段起（当天分钟数，-1=不限）
    private static final String K_WIN_END = "winEnd";       // 可看时段止

    private static final String K_DAY_KEY = "dayKey";       // 当前累计日期 yyyy-MM-dd
    private static final String K_DAY_USED = "dayUsedSec";  // 当天累计播放秒数
    private static final String K_TODAY_FREE = "todayFree"; // 当天已由家长解除限制的日期
    private static final String K_TEMP_PASS = "tempPassUntil"; // 家长临时放行到什么时刻(ms)

    /** 每日总时长可选值（分钟），0 = 不限。 */
    static final int[] DAILY_OPTIONS = {0, 1, 2, 3, 5, 8, 10, 15, 20, 25, 30, 45, 60, 90, 120};   // 0=不限，其余从 1 分钟起
    /** 连续观看休息可选值（分钟）。 */
    static final int[] REST_OPTIONS = {15, 20, 30};
    /** 可看时段步进（v1.88）：开始/结束都能按半小时自定义，结束最晚 24:00，支持跨零点。 */
    static final int WIN_STEP = 30;
    static final int WIN_DAY_END = 24 * 60;
    /** 连续休息的倒计时秒数（休息层）。 */
    static final int REST_COUNTDOWN_SEC = 20;

    private KidMode() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /* ---------------- 基础：密码 / 文件夹 / 开关 ---------------- */

    /** 是否已经完成设置：有 4 位家长密码 + 至少一个儿童文件夹片单。 */
    public static boolean configured(Context c) {
        String p = sp(c).getString(K_PIN, "");
        return p != null && p.length() == 4 && !folders(c).isEmpty();
    }

    public static String pin(Context c) {
        return sp(c).getString(K_PIN, "");
    }

    public static void setPin(Context c, String p) {
        sp(c).edit().putString(K_PIN, p).commit();
    }

    private static final String K_FL_COUNT = "fl_count";
    private static final String K_FL_NAME = "fl_n";
    private static final String K_FL_PATH = "fl_p";

    /**
     * 儿童片单：一组文件夹（v1.79 起支持多个；孩子能看到的全部内容 = 这些文件夹的合集）。
     * 旧数据只有一个 dir：读的时候自动包装成 1 个文件夹片单，不用迁移。
     */
    public static java.util.List<FolderPlaylists.Item> folders(Context c) {
        SharedPreferences p = sp(c);
        java.util.List<FolderPlaylists.Item> out = FolderPlaylists.read(p, K_FL_COUNT, K_FL_NAME, K_FL_PATH);
        if (out.isEmpty()) {
            String d = p.getString(K_DIR, "");
            if (d != null && d.length() > 0) {
                out.add(new FolderPlaylists.Item(new File(d).getName(), d));
            }
        }
        return out;
    }

    /** 整组替换儿童文件夹片单（同时把第一个同步到旧字段 dir，兼容旧读取处）。 */
    public static void setFolders(Context c, java.util.List<FolderPlaylists.Item> items) {
        if (items == null) items = new java.util.ArrayList<FolderPlaylists.Item>();
        SharedPreferences.Editor e = sp(c).edit();
        e.remove(K_FL_COUNT);
        for (int i = 0; i < 64; i++) {
            e.remove(K_FL_NAME + i);
            e.remove(K_FL_PATH + i);
        }
        FolderPlaylists.write(e, items, K_FL_COUNT, K_FL_NAME, K_FL_PATH);
        e.putString(K_DIR, items.isEmpty() ? "" : items.get(0).path);
        e.commit();
    }

    /** 再加一个文件夹片单；返回下标（已存在则返回原下标）。 */
    public static int addFolder(Context c, String path) {
        java.util.List<FolderPlaylists.Item> fs = folders(c);
        for (int i = 0; i < fs.size(); i++) {
            if (fs.get(i).path.equals(path)) return i;
        }
        fs.add(new FolderPlaylists.Item(new File(path).getName(), path));
        setFolders(c, fs);
        return fs.size() - 1;
    }

    public static void removeFolder(Context c, String path) {
        java.util.List<FolderPlaylists.Item> fs = folders(c);
        for (int i = 0; i < fs.size(); i++) {
            if (fs.get(i).path.equals(path)) {
                fs.remove(i);
                setFolders(c, fs);
                return;
            }
        }
    }

    public static void renameFolder(Context c, String path, String name) {
        java.util.List<FolderPlaylists.Item> fs = folders(c);
        for (int i = 0; i < fs.size(); i++) {
            if (fs.get(i).path.equals(path)) {
                if (name != null && name.trim().length() > 0) fs.get(i).name = name.trim();
                setFolders(c, fs);
                return;
            }
        }
    }

    /** 儿童文件夹绝对路径；未设置返回空串。 */
    public static String dirPath(Context c) {
        return sp(c).getString(K_DIR, "");
    }

    public static File dir(Context c) {
        String d = dirPath(c);
        return d.isEmpty() ? null : new File(d);
    }

    public static void setDir(Context c, String path) {
        if (path == null || path.isEmpty()) {
            setFolders(c, new java.util.ArrayList<FolderPlaylists.Item>());
        } else {
            java.util.List<FolderPlaylists.Item> fs = new java.util.ArrayList<FolderPlaylists.Item>();
            fs.add(new FolderPlaylists.Item(new File(path).getName(), path));
            setFolders(c, fs);
        }
    }

    public static boolean enabled(Context c) {
        return sp(c).getBoolean(K_ON, false);
    }

    public static void setEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean(K_ON, on).commit();
    }

    public static int watchSec(Context c) {
        return sp(c).getInt(K_WATCH, 0);
    }

    public static void setWatchSec(Context c, int sec) {
        sp(c).edit().putInt(K_WATCH, Math.max(0, sec)).commit();
    }

    /** 清空全部儿童守护配置（密码/文件夹/时间计划/当天累计），回未设置状态。 */
    public static void reset(Context c) {
        sp(c).edit().clear().commit();
    }

    /** 检查家长密码是否正确。 */
    public static boolean check(Context c, String input) {
        if (input == null || input.length() != 4) return false;
        return input.equals(pin(c));
    }

    /* ---------------- 时间锁设置 ---------------- */

    public static int restMin(Context c) {
        int v = sp(c).getInt(K_REST_MIN, 20);
        return v == 15 || v == 20 || v == 30 ? v : 20;
    }

    public static void setRestMin(Context c, int min) {
        sp(c).edit().putInt(K_REST_MIN, min).commit();
    }

    public static int restAfterSec(Context c) {
        return restMin(c) * 60;
    }

    /** 每日总时长（分钟），0 = 不限。 */
    public static int dailyMin(Context c) {
        return Math.max(0, sp(c).getInt(K_DAILY_MIN, 0));
    }

    public static void setDailyMin(Context c, int min) {
        sp(c).edit().putInt(K_DAILY_MIN, Math.max(0, min)).commit();
    }

    public static int winStart(Context c) {
        return sp(c).getInt(K_WIN_START, -1);
    }

    public static int winEnd(Context c) {
        return sp(c).getInt(K_WIN_END, -1);
    }

    public static void setWindow(Context c, int start, int end) {
        sp(c).edit().putInt(K_WIN_START, start).putInt(K_WIN_END, end).commit();
    }

    /** 可看开始可选值：-1(不限)、00:00、00:30 … 23:30。 */
    public static int[] winStartOptions() {
        int[] a = new int[49];
        a[0] = -1;
        for (int i = 1; i < a.length; i++) a[i] = (i - 1) * WIN_STEP;
        return a;
    }

    /** 可看结束可选值：-1(不限)、00:30、01:00 … 24:00。 */
    public static int[] winEndOptions() {
        int[] a = new int[49];
        a[0] = -1;
        for (int i = 1; i < a.length; i++) a[i] = i * WIN_STEP;
        return a;
    }

    /** 分钟数 → "HH:MM"（1440 → 24:00；-1 → 不限）。 */
    public static String timeLabel(int min) {
        if (min < 0) return L.t("不限");
        return String.format(Locale.US, "%02d:%02d", min / 60, min % 60);
    }

    /**
     * 调「可看开始」（v1.88）：按半小时循环；从「不限」调出时自动把结束设成 2 小时后；
     * 如果和结束撞成同一时刻，结束自动顺延半小时（避免出现零长度时段）。
     */
    public static void cycleWindowStart(Context c, int delta) {
        int s = winStart(c), e = winEnd(c);
        if (s < 0 || e < 0) {
            s = -1;
            e = -1;
        }
        int[] opts = winStartOptions();
        int i = 0;
        for (int k = 0; k < opts.length; k++) {
            if (opts[k] == s) {
                i = k;
                break;
            }
        }
        i = ((i + delta) % opts.length + opts.length) % opts.length;
        int ns = opts[i];
        if (ns < 0) {
            setWindow(c, -1, -1);
            return;
        }
        if (e < 0) {
            e = Math.min(WIN_DAY_END, ns + 120);
            if (e <= ns) e = Math.min(WIN_DAY_END, ns + WIN_STEP);
        }
        if (ns == e) {
            int ne = ns + WIN_STEP;
            if (ne <= WIN_DAY_END) {
                e = ne;
            } else {
                ns = Math.max(0, ns - WIN_STEP);
            }
        }
        setWindow(c, ns, e);
    }

    /** 调「可看结束」（v1.88）：按半小时循环；从「不限」调出时自动把开始设成 2 小时前。 */
    public static void cycleWindowEnd(Context c, int delta) {
        int s = winStart(c), e = winEnd(c);
        if (s < 0 || e < 0) {
            s = -1;
            e = -1;
        }
        int[] opts = winEndOptions();
        int i = 0;
        for (int k = 0; k < opts.length; k++) {
            if (opts[k] == e) {
                i = k;
                break;
            }
        }
        i = ((i + delta) % opts.length + opts.length) % opts.length;
        int ne = opts[i];
        if (ne < 0) {
            setWindow(c, -1, -1);
            return;
        }
        if (s < 0) {
            s = Math.max(0, ne - 120);
            if (s >= ne) s = Math.max(0, ne - WIN_STEP);
        }
        if (s == ne) {
            if (ne - WIN_STEP >= 0) {
                s = ne - WIN_STEP;
            } else {
                ne = WIN_STEP;
            }
        }
        setWindow(c, s, ne);
    }

    /* ---------------- 每日累计 ---------------- */

    static String todayKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    /** 当天已累计播放秒数（跨天自动归零）。 */
    public static int usedTodaySec(Context c) {
        SharedPreferences p = sp(c);
        String today = todayKey();
        if (!today.equals(p.getString(K_DAY_KEY, ""))) {
            p.edit().putString(K_DAY_KEY, today)
                    .putInt(K_DAY_USED, 0)
                    .remove(K_TODAY_FREE)
                    .remove(K_TEMP_PASS)
                    .commit();
            return 0;
        }
        return Math.max(0, p.getInt(K_DAY_USED, 0));
    }

    public static void addUsedSec(Context c, int delta) {
        SharedPreferences p = sp(c);
        int used = usedTodaySec(c);
        p.edit().putString(K_DAY_KEY, todayKey())
                .putInt(K_DAY_USED, Math.max(0, used + delta)).commit();
    }

    /** 今天还剩多少秒（-1 = 不限时）。 */
    public static int dailyRemainingSec(Context c) {
        int daily = dailyMin(c);
        if (daily <= 0) return -1;
        return Math.max(0, daily * 60 - usedTodaySec(c));
    }

    /** 家长「今天解除限制」：当天不再计每日时长 / 不卡时段（连续休息仍生效）。 */
    public static boolean todayFree(Context c) {
        return todayKey().equals(sp(c).getString(K_TODAY_FREE, ""));
    }

    public static void setTodayFree(Context c, boolean free) {
        if (free) sp(c).edit().putString(K_TODAY_FREE, todayKey()).commit();
        else sp(c).edit().remove(K_TODAY_FREE).commit();
    }

    /** 家长「再给 10 分钟」等临时放行，到点后重新锁。 */
    public static long tempPassUntil(Context c) {
        return sp(c).getLong(K_TEMP_PASS, 0L);
    }

    public static void grantTempPass(Context c, long durationMs) {
        sp(c).edit().putLong(K_TEMP_PASS, System.currentTimeMillis() + Math.max(0L, durationMs)).commit();
    }

    public static void clearTempPass(Context c) {
        sp(c).edit().remove(K_TEMP_PASS).commit();
    }

    /* ---------------- 时段与锁定判断 ---------------- */

    public static int minuteOfDay(long nowMs) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        return cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
    }

    /** 当前是否在可看时段内（未设时段恒为 true）。 */
    public static boolean inWindow(Context c, int minuteOfDay) {
        int s = winStart(c), e = winEnd(c);
        if (s < 0 || e < 0 || s == e) return true;
        if (s < e) return minuteOfDay >= s && minuteOfDay < e;
        return minuteOfDay >= s || minuteOfDay < e;   // 跨零点时段（如 20:00–07:00）
    }

    /** 当前锁定时段文案（如 "18:00–20:00"）；未设时段返回空串。 */
    public static String windowLabel(Context c) {
        int s = winStart(c), e = winEnd(c);
        if (s < 0 || e < 0 || s == e) return "";
        return String.format(Locale.US, "%02d:%02d–%02d:%02d", s / 60, s % 60, e / 60, e % 60);
    }

    /**
     * 现在能不能看：0 = 可以；1 = 今天时长用完；2 = 不在可看时段。
     * 只给儿童模式用。
     */
    public static int lockReason(Context c) {
        long now = System.currentTimeMillis();
        if (todayFree(c)) return 0;
        if (now < tempPassUntil(c)) return 0;
        int daily = dailyMin(c);
        if (daily > 0 && usedTodaySec(c) >= daily * 60) return 1;
        if (winStart(c) >= 0 && winEnd(c) >= 0 && !inWindow(c, minuteOfDay(now))) return 2;
        return 0;
    }
}
