package com.gamma.dualscreenplayer;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 观看进度记忆（v1.88）：按视频文件路径记住上次看到的位置（毫秒），
 * 下次打开同一集自动从该位置续播；首页操作条显示「继续观看」。
 *
 * 口径：
 *   · 5 秒以内不算进度（刚点开就退出不记）；
 *   · 最后 12 秒 / 98% 之后视为看完，自动清掉；
 *   · 最多保留 80 条，超出按时间淘汰最旧的。
 */
public final class WatchProgress {

    private static final String PREF = "watch_progress";
    private static final int MAX_ENTRIES = 80;

    private WatchProgress() {
    }

    public static class Entry {
        public String path;
        public long posMs;
        public long durMs;
        public long atMs;
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static String key(String path) {
        return "p" + Integer.toHexString(path.hashCode());
    }

    /** 记录一次进度；太靠前或快看完会自动清掉。 */
    public static void save(Context c, String path, long posMs, long durMs) {
        if (c == null || path == null || path.isEmpty()) return;
        if (durMs <= 0 || posMs <= 0) return;
        if (posMs < 5000L || posMs > durMs - 12000L || posMs > (long) (durMs * 0.985)) {
            clear(c, path);
            return;
        }
        try {
            sp(c).edit().putString(key(path),
                    posMs + "\t" + durMs + "\t" + System.currentTimeMillis() + "\t" + path).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void clear(Context c, String path) {
        if (c == null || path == null || path.isEmpty()) return;
        try {
            sp(c).edit().remove(key(path)).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 上次看到的位置（毫秒）；没有或无效返回 -1。 */
    public static long pos(Context c, String path) {
        Entry e = get(c, path);
        return e == null ? -1L : e.posMs;
    }

    public static Entry get(Context c, String path) {
        if (c == null || path == null || path.isEmpty()) return null;
        try {
            String v = sp(c).getString(key(path), null);
            if (v == null) return null;
            String[] f = v.split("\t");
            if (f.length < 4) return null;
            int p = v.lastIndexOf('\t');
            if (p < 0 || !path.equals(v.substring(p + 1))) return null;
            Entry e = new Entry();
            e.path = path;
            e.posMs = Long.parseLong(f[0]);
            e.durMs = Long.parseLong(f[1]);
            e.atMs = Long.parseLong(f[2]);
            if (e.posMs < 3000L || e.durMs <= 0 || e.posMs >= e.durMs) return null;
            return e;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 最近一条有效进度（首页「继续观看」用）；没有返回 null。 */
    public static Entry latest(Context c) {
        if (c == null) return null;
        try {
            Entry best = null;
            for (Map.Entry<String, ?> en : sp(c).getAll().entrySet()) {
                Object v = en.getValue();
                if (!(v instanceof String)) continue;
                String s = (String) v;
                int p = s.lastIndexOf('\t');
                if (p < 0) continue;
                Entry e = get(c, s.substring(p + 1));
                if (e != null && (best == null || e.atMs > best.atMs)) best = e;
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 清理超出上限的旧记录。 */
    public static void prune(Context c) {
        if (c == null) return;
        try {
            List<Entry> all = new ArrayList<Entry>();
            for (Map.Entry<String, ?> en : sp(c).getAll().entrySet()) {
                Object v = en.getValue();
                if (!(v instanceof String)) continue;
                String s = (String) v;
                int p = s.lastIndexOf('\t');
                if (p < 0) continue;
                Entry e = get(c, s.substring(p + 1));
                if (e != null) all.add(e);
            }
            if (all.size() <= MAX_ENTRIES) return;
            java.util.Collections.sort(all, new Comparator<Entry>() {
                public int compare(Entry a, Entry b) {
                    return a.atMs < b.atMs ? -1 : (a.atMs > b.atMs ? 1 : 0);
                }
            });
            SharedPreferences.Editor ed = sp(c).edit();
            for (int i = 0; i < all.size() - MAX_ENTRIES; i++) ed.remove(key(all.get(i).path));
            ed.apply();
        } catch (Throwable ignored) {
        }
    }

    /* ================= v1.98：已看标记（实际播完 ≥95% 才算，快进 / 拖动不计） ================= */

    private static final String PREF_SEEN = "watch_seen";
    /** 完整看完判定：累计实际播放时长 / 总时长 ≥ 95%，或累计缺口 ≤ 1.2 秒（短片起步一个 tick 的误差容限）。 */
    private static final int COMPLETE_PCT = 95;
    private static final long TAIL_GRACE_MS = 1200L;

    private static boolean complete(long playedMs, long durMs) {
        return playedMs * 100L >= durMs * COMPLETE_PCT || durMs - playedMs <= TAIL_GRACE_MS;
    }

    /** 单集观看累计：playedMs 只累加「播放中且位置连续前进」的时长，拖动 / 快进跳过的部分不计入。 */
    public static class Seen {
        public String path;
        public long playedMs;
        public long durMs;
        public boolean watched;
        public long atMs;
    }

    private static SharedPreferences spSeen(Context c) {
        return c.getSharedPreferences(PREF_SEEN, Context.MODE_PRIVATE);
    }

    private static String seenKey(String path) {
        return "s" + Integer.toHexString(path.hashCode());
    }

    /** 某一集的观看累计；没有返回 null。 */
    public static Seen seen(Context c, String path) {
        if (c == null || path == null || path.isEmpty()) return null;
        try {
            String v = spSeen(c).getString(seenKey(path), null);
            if (v == null) return null;
            String[] f = v.split("\t");
            if (f.length < 5) return null;
            if (!path.equals(f[4])) return null;
            Seen s = new Seen();
            s.path = path;
            s.playedMs = Long.parseLong(f[0]);
            s.durMs = Long.parseLong(f[1]);
            s.watched = "1".equals(f[2]);
            s.atMs = Long.parseLong(f[3]);
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isWatched(Context c, String path) {
        Seen s = seen(c, path);
        return s != null && s.watched;
    }

    /**
     * 累加实际播放时长（只应在播放中且本次位置增量是正常前进时调用）。
     * 累计覆盖达到该集时长 95% 即记为「已看」。暂停 / 退出再续播会接着累计；
     * 拖进度条 / 快进跳过的那段不会被加进来，所以拖到结尾不算看完。
     */
    public static void addPlayed(Context c, String path, long deltaMs, long durMs) {
        if (c == null || path == null || path.isEmpty()) return;
        if (deltaMs <= 0 || durMs <= 0) return;
        try {
            Seen s = seen(c, path);
            if (s == null || Math.abs(s.durMs - durMs) > 2500L) {
                // 第一次看，或同名文件被换成了时长不同的另一部：重新累计（旧的已看标记作废）
                s = new Seen();
                s.path = path;
                s.durMs = durMs;
            }
            s.playedMs = Math.min(durMs, s.playedMs + deltaMs);
            if (complete(s.playedMs, s.durMs)) s.watched = true;
            s.atMs = System.currentTimeMillis();
            spSeen(c).edit().putString(seenKey(path),
                    s.playedMs + "\t" + s.durMs + "\t" + (s.watched ? "1" : "0") + "\t" + s.atMs + "\t" + path)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** 自然播到片尾时再复核一次：只有累计覆盖 ≥95% 才标已看（快进到片尾不算）。 */
    public static void onCompleted(Context c, String path, long durMs) {
        if (c == null || path == null || path.isEmpty() || durMs <= 0) return;
        try {
            Seen s = seen(c, path);
            if (s != null && Math.abs(s.durMs - durMs) <= 2500L
                    && complete(s.playedMs, s.durMs)) {
                s.watched = true;
                s.atMs = System.currentTimeMillis();
                spSeen(c).edit().putString(seenKey(path),
                        s.playedMs + "\t" + s.durMs + "\t1\t" + s.atMs + "\t" + path).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 毫秒 → "m:ss" 或 "h:mm:ss"。 */
    public static String timeText(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long m = sec / 60L, s = sec % 60L;
        if (m >= 60L) return String.format(Locale.US, "%d:%02d:%02d", m / 60L, m % 60L, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }
}
