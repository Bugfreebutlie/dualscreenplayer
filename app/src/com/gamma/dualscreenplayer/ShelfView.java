package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 下屏「匣子双栏」操作台（v1.79）：普通模式和儿童模式共用的一张整页 Canvas。
 *
 *   ┌──────────┬──────────────────────────┐
 *   │ 片单匣    │  当前片单的封面卡片网格     │
 *   │ 多张片单  │  （真实首帧封面 / 时长 / 标题）│
 *   │ ＋ 添加   │                          │
 *   └──────────┴──────────────────────────┘
 *
 * 左栏「片单匣」：文件夹片单（内容跟着文件夹实时扫描更新）+ 手动片单（普通模式）。
 * 右栏：16:9 封面网格，选中卡片描亮边；A / 点卡片直接播。
 * 焦点：← 从网格回片单匣，→ / A 进网格，↑↓ 在片单匣里换片单；普通模式 ↑ 到顶栏按钮。
 * 两种模式差异只在皮肤和按钮：儿童模式显示时钟 + 时间计划条 + R2 家长设置；普通模式顶栏有
 * 存储 / 说明 / ＋新建，底部是 A 播放 / X 菜单 / B 返回。
 */
public class ShelfView extends View {

    public static final int AREA_TOP = 0;
    public static final int AREA_RAIL = 1;
    public static final int AREA_GRID = 2;
    public static final int AREA_RIBBON = 3;
    /** v1.98：儿童模式「正在播放」条（可按 ↑ 落上来，A 回控制台）。 */
    public static final int AREA_NOW = 4;

    public interface Listener {
        /** 片单匣焦点移到 index（index == playlists.size() 表示「＋ 添加文件夹片单」这一项）。 */
        void onPlaylistFocus(int index);

        /** 播放 playlistIndex 这张片单的第 episodeIndex 集。 */
        void onPlay(int playlistIndex, int episodeIndex);

        /** 顶栏按钮（普通模式）：传按钮上的文字（儿童守护 / 家长设置 / 退出软件 / 存储 / 多选 / 搜索 / 说明 / 新建 / 全选 / 完成）。 */
        void onTopAction(String label);

        /** 儿童模式右下角「R2 家长设置」。 */
        void onSettings();

        /** 焦点换到另一集 / 换片单 / 封面抽好：通知上屏刷新浏览预览。 */
        void onEpisodeFocus();

        /** 首页操作条「回播放台」：回到正在播放的控制台。 */
        void onNowPlaying();

        /** 首页操作条「继续观看」：打开上次看到一半的那一集并续播（v1.88）。 */
        void onResumeWatch();

        /** 首页操作条「搜索」：弹出下屏屏幕键盘，过滤当前片单的网格（v1.88）。 */
        void onSearch();

        /** 搜索过滤态下点操作条「✕ 清除」：恢复全部集（v1.89）。 */
        void onSearchClear();
    }

    /** 当前焦点项的预览信息（上屏静帧/封面预览用）。 */
    public static class FocusInfo {
        public File file;
        public String title = "";
        public String dur = "";
        public String playlist = "";
        public Bitmap cover;
        public int index = 0;
        public int total = 0;
        /** v1.98：这一集是否已经完整看过（实际播放累计 ≥95%）。 */
        public boolean watched;
    }

    /** 一张片单（folder：kind=0 文件夹片单，path 有效；manual：kind=1 手动片单，ref 是 Library 下标）。 */
    public static class Playlist {
        public int kind;
        public int ref;
        public String name = "";
        public String path = "";
        public int count = -1;
        public boolean kid;
    }

    private static final class Item {
        File file;
        String name;
        Bitmap thumb;
        String dur;
        boolean watched;      // v1.98：已看（实际播完 ≥95%）
        long playedMs;        // v1.98：累计实际播放时长（快进/拖动不计）
        long durMs;
    }

    private static final class Thumb {
        Bitmap bmp;
        String dur;
    }

    /** 缩略帧缓存（路径+修改时间+大小 -> 帧/时长），上限 48 张，跨页面保留。 */
    private static final LinkedHashMap<String, Thumb> CACHE =
            new LinkedHashMap<String, Thumb>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Thumb> eldest) {
                    return size() > 48;
                }
            };

    /** 占位封面配色：{底, 亮色}。 */
    private static final int[][] PALETTE = {
            {0xFF3D5C9E, 0xFFB7D2FF},
            {0xFF6A4C9C, 0xFFD5BDFF},
            {0xFF2E7268, 0xFFA9F0CF},
            {0xFF8C6236, 0xFFFFD89A},
            {0xFF8A4866, 0xFFFFB9CF},
            {0xFF38708F, 0xFFB5E4FF},
    };

    /** 片单匣小色块配色（亮一点，深底上才看得清）。 */
    private static final int[] RAIL_DOT = {
            0xFFF0B45C, 0xFF6FB6FF, 0xFF7BDCAB, 0xFFE08BD0, 0xFFB79CFF, 0xFF7FD5E8, 0xFFFF9C8C
    };

    private static final int FOCUS_KID = 0xFFF6C445;      // 儿童模式选中描边（暖黄）
    private static final int CARD_BAR = 0xFF25344B;
    private static final int RAIL_BG = 0xCC152538;
    private static final int RAIL_LINE = 0xFF2E4764;

    private final Listener listener;
    private final List<Playlist> playlists = new ArrayList<Playlist>();
    private final List<Item> items = new ArrayList<Item>();       // 当前显示（可能被搜索过滤）
    private final List<Item> allItems = new ArrayList<Item>();    // 整张片单的完整列表（v1.88 搜索）
    private String filterQuery = "";                               // 非空 = 正按它过滤网格
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    // v2.08：未选中卡片去饱和 + 压暗用（整体亮度降到约 45%，和焦点卡拉开差距）
    private static final ColorMatrixColorFilter DIM_FILTER = new ColorMatrixColorFilter(new ColorMatrix(new float[]{
            0.45f * 0.51f, 0.45f * 0.41f, 0.45f * 0.08f, 0, 0,
            0.45f * 0.51f, 0.45f * 0.41f, 0.45f * 0.08f, 0, 0,
            0.45f * 0.51f, 0.45f * 0.41f, 0.45f * 0.08f, 0, 0,
            0, 0, 0, 1, 0
    }));
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final RectF r2 = new RectF();
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();
    private final Path clip = new Path();
    private final Matrix mx = new Matrix();

    private final RectF[] topRects = {new RectF(), new RectF(), new RectF(), new RectF(), new RectF(), new RectF(), new RectF(), new RectF(), new RectF(), new RectF()};
    private final RectF setRect = new RectF();     // 儿童模式右下「R2 家长设置」
    private final RectF nowBarRect = new RectF();  // v1.98：儿童模式「正在播放 / 回播放台」条

    private boolean kidMode;
    private String kidChip = "";
    private String nowTitle = "";
    /** v2.00：正在播放那一集的完整路径（在网格里给那一张卡片标「▶ 正在播放」，不再跟着光标跑）。 */
    private String nowPath = "";

    /** 普通模式「多选片单」：左片单匣每行画勾选框，A 勾选 / 取消；X 全选；Y 删除；B 完成。 */
    private boolean selMode;
    private final java.util.TreeSet<Integer> selSet = new java.util.TreeSet<Integer>();

    private int area = AREA_GRID;
    private int railFocus = 0;
    private int gridFocus = 0;
    private int topFocus = 0;
    private int ribbonFocus = 0;
    private final RectF[] ribbonRects = {new RectF(), new RectF(), new RectF(), new RectF(), new RectF(), new RectF()};
    /** v1.88：上次观看记录（片名 · 12:34），空串 = 没有「继续观看」按钮。 */
    private String resumeLabel = "";
    private boolean sortDesc;
    private long spaceAt;
    private String spaceLine = "";
    private int loadedIdx = -1;
    private boolean loadedOk = false;
    private boolean loading = false;
    private String loadingText = "";

    private float scrollY = 0f;
    private float scrollTarget = 0f;
    private boolean animating = false;
    private float railScroll = 0f;

    private String signature = "";
    private int loadGen = 0;

    private float downX, downY, dragStartScroll, dragStartRail;
    private boolean dragging;
    private int downZone = -1;     // 0 顶栏 1 片单匣 2 网格 3 底栏

    private static final java.text.SimpleDateFormat CLOCK_FMT =
            new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US);

    private final int cols = 3;

    public ShelfView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setFocusable(false);
        setClickable(true);
    }

    private float dp(float v) {
        return v * (960f / 522f);
    }

    /* ================= 对外接口 ================= */

    public List<Playlist> playlists() {
        return playlists;
    }

    public int playlistCount() {
        return playlists.size();
    }

    public int railFocus() {
        return railFocus;
    }

    public int gridFocus() {
        return gridFocus;
    }

    public int area() {
        return area;
    }

    public int topFocus() {
        return topFocus;
    }

    public List<File> episodes() {
        List<File> out = new ArrayList<File>();
        for (Item it : items) out.add(it.file);
        return out;
    }

    public int episodeCount() {
        return items.size();
    }

    /** 整张片单的全部集（不受搜索过滤影响；搜索预览用）。 */
    public List<File> allEpisodes() {
        List<File> out = new ArrayList<File>();
        for (Item it : allItems) out.add(it.file);
        return out;
    }

    /** 当前搜索过滤词（空串 = 没过滤）。 */
    public String filter() {
        return filterQuery;
    }

    /** 按 q 过滤网格：原文 / 拼音全拼 / 首字母都能命中；空串恢复全部。 */
    public void setFilter(String q) {
        String nq = SearchText.norm(q);
        if (nq.equals(filterQuery)) return;
        filterQuery = nq;
        rebuildFiltered(true);
        loadThumbs();
        invalidate();
        notifyFocus();
    }

    /** 按 filterQuery 从 allItems 重建 items；reset=true 时焦点/滚动回顶。 */
    private void rebuildFiltered(boolean reset) {
        items.clear();
        for (Item it : allItems) {
            if (filterQuery.length() == 0
                    || SearchText.match(it.name, filterQuery)
                    || SearchText.match(it.file.getName(), filterQuery)) {
                items.add(it);
            }
        }
        if (reset) {
            gridFocus = 0;
            scrollTarget = 0f;
            scrollY = 0f;
            animating = false;
        } else if (gridFocus >= items.size()) {
            gridFocus = Math.max(0, items.size() - 1);
        }
    }

    /** 当前焦点所在的那一集（含封面 / 时长 / 第几集）；还没载入或没有节目时返回 null。 */
    public FocusInfo focusedInfo() {
        if (items.isEmpty() || gridFocus < 0 || gridFocus >= items.size()) return null;
        Item it = items.get(gridFocus);
        FocusInfo fi = new FocusInfo();
        fi.file = it.file;
        fi.title = it.name == null ? "" : it.name;
        fi.dur = it.dur == null ? "" : it.dur;
        fi.playlist = currentPlaylistName();
        fi.cover = it.thumb;
        fi.index = gridFocus;
        fi.total = items.size();
        fi.watched = it.watched;
        return fi;
    }

    /** 下一集（最多 n 条）的标题，用于上屏「接下来」列表。 */
    public java.util.List<String> comingTitles(int n) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (int i = gridFocus + 1; i < items.size() && out.size() < n; i++) {
            out.add(items.get(i).name);
        }
        return out;
    }

    /** 从缓存按路径取已经抽好的首帧（没有就返回 null，不在这里现抽）。 */
    public static Bitmap cachedThumb(String path) {
        if (path == null) return null;
        File f = new File(path);
        String key = cacheKey(f);
        synchronized (CACHE) {
            Thumb t = CACHE.get(key);
            return t == null ? null : t.bmp;
        }
    }

    public static String cachedDur(String path) {
        if (path == null) return "";
        String key = cacheKey(new File(path));
        synchronized (CACHE) {
            Thumb t = CACHE.get(key);
            return t == null || t.dur == null ? "" : t.dur;
        }
    }

    private void notifyFocus() {
        ensureFocusThumb();
        if (listener != null) listener.onEpisodeFocus();
    }

    /** 当前片单里某一集的首帧（优先用内存里已抽好的那张；没有再看公共缓存）。 */
    public Bitmap coverOf(String path) {
        if (path == null) return null;
        for (Item it : items) {
            if (it.thumb != null && it.file.getAbsolutePath().equals(path)) return it.thumb;
        }
        return cachedThumb(path);
    }

    private final java.util.HashSet<String> thumbPending = new java.util.HashSet<String>();

    /**
     * 只给「当前焦点」补抽首帧（滚动/切焦点时才做）。
     * 整张 400 部的片单如果一上来全部抽帧，几百张位图会把内存吃掉一大半；
     * 现在只预抽首屏附近 60 张，其余点到哪张再补哪张。
     */
    private void ensureFocusThumb() {
        if (gridFocus < 0 || gridFocus >= items.size()) return;
        final Item it = items.get(gridFocus);
        if (it.thumb != null) return;
        final String key = cacheKey(it.file);
        synchronized (CACHE) {
            Thumb t = CACHE.get(key);
            if (t != null) {
                it.thumb = t.bmp;
                it.dur = t.dur;
                return;
            }
        }
        if (!thumbPending.add(key)) return;
        final int w = getWidth();
        final int tw = w > 0 ? (int) (colW(w) * 1.5f) : 480;
        final int th = w > 0 ? (int) (thumbH(w) * 1.5f) : 270;
        final int idx = gridFocus;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                final Thumb ftd = extract(it.file, tw, th);
                synchronized (CACHE) {
                    CACHE.put(key, ftd);
                }
                thumbPending.remove(key);
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (idx >= 0 && idx < items.size()
                                && items.get(idx).file.equals(it.file)) {
                            items.get(idx).thumb = ftd.bmp;
                            items.get(idx).dur = ftd.dur;
                            invalidate();
                            if (idx == gridFocus) notifyFocus();
                        }
                    }
                });
            }
        }, "ShelfFocusThumb");
        t.setDaemon(true);
        t.start();
    }

    public String currentPlaylistName() {
        if (railFocus >= 0 && railFocus < playlists.size()) return playlists.get(railFocus).name;
        return "";
    }

    public String currentPlaylistPath() {
        if (railFocus >= 0 && railFocus < playlists.size()) return playlists.get(railFocus).path;
        return "";
    }

    public boolean loadedFor(int idx) {
        return loadedOk && loadedIdx == idx && !loading;
    }

    /* ---- 首页操作条：全部播放 / 随机一集 / 名称排序 / 回播放台（普通模式） ---- */

    private boolean ribbonVisible() {
        return !kidMode && !selMode;
    }

    /** v1.88：设置「继续观看」提示（片名 · 时间）；传空串隐藏该按钮。 */
    public void setResumeLabel(String label) {
        String v = label == null ? "" : label;
        if (v.equals(resumeLabel)) return;
        resumeLabel = v;
        invalidate();
    }

    private String[] ribbonLabels() {
        if (!ribbonVisible()) return new String[0];
        String sort = sortDesc ? L.t("名称↓") : L.t("名称↑");
        if (filterQuery.length() > 0) {
            // 搜索过滤态：只做「清除 / 在结果里播放 / 随机 / 排序」，左侧信息行显示命中数
            return new String[]{L.t("✕ 清除"), L.t("▶ 全部播放"), L.t("随机一集"), sort};
        }
        boolean hasNow = nowTitle != null && nowTitle.length() > 0;
        java.util.ArrayList<String> ls = new java.util.ArrayList<String>();
        if (hasNow) ls.add(L.t("▶ 回播放台"));
        else if (resumeLabel != null && resumeLabel.length() > 0) ls.add(L.t("▶ 继续观看"));
        ls.add(L.t("▶ 全部播放"));
        ls.add(L.t("随机一集"));
        ls.add(sort);
        return ls.toArray(new String[ls.size()]);
    }

    public int ribbonFocus() {
        return ribbonFocus;
    }

    private void activateRibbon(int idx) {
        String[] ls = ribbonLabels();
        if (idx < 0 || idx >= ls.length) return;
        String lb = ls[idx];
        if (lb.startsWith(L.t("▶ 继续观看"))) {
            if (listener != null) listener.onResumeWatch();
        } else if (lb.startsWith(L.t("✕ 清除"))) {
            if (listener != null) listener.onSearchClear();
        } else if (lb.startsWith(L.t("▶ 回播放台"))) {
            if (listener != null) listener.onNowPlaying();
        } else if (lb.startsWith(L.t("▶ 全部"))) {
            if (!items.isEmpty() && listener != null) listener.onPlay(railFocus, 0);
        } else if (L.t("随机一集").equals(lb)) {
            randomPlay();
        } else if (lb.startsWith(L.t("名称"))) {
            toggleSort();
        }
    }

    /** 随机播放一集（首页 R2 / 操作条「随机一集」共用）。 */
    public void randomPlay() {
        if (items.isEmpty() || listener == null) return;
        int n = items.size();
        int pick = n <= 1 ? 0 : (int) (Math.random() * n);
        if (n > 1 && pick == gridFocus) pick = (pick + 1) % n;
        listener.onPlay(railFocus, pick);
    }

    /** 名称升序 / 降序切换（只改当前这张片单的显示顺序，不动文件）。 */
    public void toggleSort() {
        sortDesc = !sortDesc;
        java.util.Collections.reverse(allItems);
        rebuildFiltered(true);
        invalidate();
        notifyFocus();
    }

    public void setKidMode(boolean kid) {
        if (kidMode == kid) return;
        kidMode = kid;
        if (kid || area == AREA_NOW) area = AREA_GRID;
        invalidate();
    }

    public void setKidChip(String chip) {
        this.kidChip = chip == null ? "" : chip;
        invalidate();
    }

    public void setNowTitle(String title) {
        setNowPlaying(title, nowPath);
    }

    /**
     * v2.00：同步「正在播放的是哪一集」（标题给儿童模式正在播放条 / 顶栏副标题，路径给网格卡片徽标）。
     * 光标（蓝框）与正在播放（▶ 正在播放）从此是两个独立标记：光标只跟上下选片走，▶ 只在真正在播的那张卡上。
     */
    public void setNowPlaying(String title, String path) {
        String nt = title == null ? "" : title;
        String np = path == null ? "" : path;
        if (nt.equals(nowTitle) && np.equals(nowPath)) return;
        boolean wasBar = kidMode && !nowTitle.isEmpty();
        nowTitle = nt;
        nowPath = np;
        boolean nowBar = nowBarVisible();
        if (!nowBar && area == AREA_NOW) area = AREA_GRID;
        if (wasBar != nowBar) ensureVisible(false);
        invalidate();
    }

    /** v2.00：回片单时光标落到正在播的这一集（在另一个片单 / 找不到就保持原位）。 */
    public boolean focusPath(String path) {
        if (path == null || path.isEmpty() || items.isEmpty()) return false;
        for (int i = 0; i < items.size(); i++) {
            if (path.equals(items.get(i).file.getAbsolutePath())) {
                gridFocus = i;
                scrollTarget = scrollY;   // 先按当前滚动位算，不贴边就保持不动
                ensureVisible(false);
                invalidate();
                notifyFocus();
                return true;
            }
        }
        return false;
    }

    /** v1.98：儿童模式正在播放时，在顶栏下面常显「正在播放：剧名 + 回播放台」条。 */
    private boolean nowBarVisible() {
        return kidMode && nowTitle != null && !nowTitle.isEmpty();
    }

    /* ---- 多选片单（普通模式） ---- */

    public boolean selMode() {
        return selMode;
    }

    public int selectedCount() {
        return selSet.size();
    }

    public java.util.List<Integer> selectedIndices() {
        return new java.util.ArrayList<Integer>(selSet);
    }

    public void setSelMode(boolean on) {
        boolean nv = on && !kidMode;
        if (selMode == nv) return;
        boolean was = selMode;
        selMode = nv;
        selSet.clear();
        topFocus = 0;
        if (selMode) {
            area = AREA_RAIL;
            if (railFocus >= playlists.size()) railFocus = Math.max(0, playlists.size() - 1);
            ensureRailVisible();
        } else if (was && railFocus < playlists.size() && listener != null) {
            // v1.94：多选时移动片单焦点不加载右栏，退出多选时把当前高亮这张补上
            listener.onPlaylistFocus(railFocus);
        }
        invalidate();
    }

    public void toggleSelAt(int idx) {
        if (idx < 0 || idx >= playlists.size()) return;
        Integer k = Integer.valueOf(idx);
        if (selSet.contains(k)) selSet.remove(k);
        else selSet.add(k);
        android.util.Log.i("DualPlayer", "shelf sel toggle " + idx + " -> " + selSet.size());
        invalidate();
    }

    public void selectAllToggle() {
        int n = playlists.size();
        if (n <= 0) return;
        if (selSet.size() == n) {
            selSet.clear();
        } else {
            selSet.clear();
            for (int i = 0; i < n; i++) selSet.add(Integer.valueOf(i));
        }
        invalidate();
    }

    /** 顶栏按钮文字，v2.10 按用途分两排（右对齐、两排同宽）：
     *  上排（系统入口）：◈ 儿童守护 / ⚙ 家长设置 / ✕ 退出软件（红色）；
     *  下排（片单工具）：存储 / 多选 / 搜索 / 说明 / 新建。
     *  多选态只留右上「全选 / 完成」。 */
    public String[] topLabels() {
        if (kidMode) return new String[0];
        if (selMode) return new String[]{L.t("全选"), L.t("完成")};
        return new String[]{L.t("◈ 儿童守护"), L.t("⚙ 家长设置"), L.t("✕ 退出软件"),
                L.t("存储"), L.t("多选"), L.t("搜索"), L.t("说明"), L.t("新建")};
    }

    /** 按下当前顶栏落点（MENU / START / Y 用）。 */
    public void activateTop() {
        String[] ls = topLabels();
        if (ls.length == 0) return;
        int f = Math.max(0, Math.min(topFocus, ls.length - 1));
        if (listener != null) listener.onTopAction(ls[f]);
    }

    /** 整组设置片单；selectIndex 为要选中的片单下标。 */
    public void setPlaylists(List<Playlist> ps, int selectIndex) {
        playlists.clear();
        if (ps != null) playlists.addAll(ps);
        int max = Math.max(0, playlists.size() - 1);
        railFocus = Math.max(0, Math.min(max, selectIndex));
        ensureRailVisible();
        invalidate();
        notifyFocus();
    }

    public void focusPlaylist(int idx) {
        if (idx < 0 || idx >= playlists.size()) return;
        if (railFocus == idx) return;
        railFocus = idx;
        loadedIdx = -1;
        loadedOk = false;
        loading = false;
        filterQuery = "";
        gridFocus = 0;
        scrollTarget = 0f;
        scrollY = 0f;
        animating = false;
        ensureRailVisible();
        invalidate();
        notifyFocus();
    }

    public void setCount(int idx, int count) {
        if (idx >= 0 && idx < playlists.size()) {
            playlists.get(idx).count = count;
            invalidate();
        }
    }

    public void setLoading(int idx, String text) {
        if (idx != railFocus) return;
        loading = true;
        loadedOk = false;
        loadingText = text == null ? "" : text;
        filterQuery = "";
        items.clear();
        allItems.clear();
        signature = "";
        gridFocus = 0;
        scrollTarget = 0f;
        scrollY = 0f;
        animating = false;
        invalidate();
    }

    /** 设置当前片单的节目（index 必须等于当前 railFocus，否则丢弃过期结果）。 */
    public void setEpisodes(List<File> files, int index) {
        if (index != railFocus) return;
        boolean firstLoad = loadedIdx != index;
        loading = false;
        loadedIdx = index;
        loadedOk = true;
        StringBuilder sb = new StringBuilder();
        List<Item> next = new ArrayList<Item>();
        if (files != null) {
            for (File f : files) {
                String key = cacheKey(f);
                sb.append(key).append('\n');
                Item it = new Item();
                it.file = f;
                it.name = prettyEpisodeName(f.getName());
                synchronized (CACHE) {
                    Thumb t = CACHE.get(key);
                    if (t != null) {
                        it.thumb = t.bmp;
                        it.dur = t.dur;
                    }
                }
                next.add(it);
            }
        }
        String sig = sb.toString();
        if (sig.equals(signature)) {
            if (firstLoad && focusNowInItems()) { scrollTarget = 0f; ensureVisible(false); }
            refreshSeen();
            invalidate();
            notifyFocus();
            return;
        }
        signature = sig;
        allItems.clear();
        allItems.addAll(next);
        if (sortDesc && allItems.size() > 1) java.util.Collections.reverse(allItems);
        // v2.00：同一张片单重新扫到新文件时保留当前光标，不再粗暴跳回第 1 集；首次载入则落到正在播的那一集
        rebuildFiltered(false);
        if (firstLoad && focusNowInItems()) { scrollTarget = 0f; ensureVisible(false); }
        refreshSeen();
        loadThumbs();
        invalidate();
        notifyFocus();
    }

    /** v2.00：把光标移到「正在播放」的那一集（在当前网格里才移动）。 */
    private boolean focusNowInItems() {
        if (nowPath == null || nowPath.isEmpty() || items.isEmpty()) return false;
        for (int i = 0; i < items.size(); i++) {
            if (nowPath.equals(items.get(i).file.getAbsolutePath())) {
                gridFocus = i;
                return true;
            }
        }
        return false;
    }

    /** v1.98：从观看记录刷新每集的「已看」标记与累计进度（回到片单 / 播完换集时调用）。 */
    public void refreshSeen() {
        if (allItems.isEmpty()) return;
        Context c = getContext();
        boolean changed = false;
        for (Item it : allItems) {
            WatchProgress.Seen s = WatchProgress.seen(c, it.file.getAbsolutePath());
            boolean w = s != null && s.watched;
            long p = s == null ? 0L : s.playedMs;
            long d = s == null ? 0L : s.durMs;
            if (it.watched != w || it.playedMs != p || it.durMs != d) {
                it.watched = w;
                it.playedMs = p;
                it.durMs = d;
                changed = true;
            }
        }
        if (changed) invalidate();
    }

    /* ================= 布局尺寸 ================= */

    private float headerH() {
        return kidMode ? dp(140) : dp(88);   // v2.11：顶栏双排再加留白（74→88），两排间 9dp、上下各 10dp+
    }

    private float railLeft() {
        return dp(16);
    }

    private float railW() {
        return dp(186);
    }

    private float barH() {
        return kidMode ? dp(34) : dp(48);
    }

    private float bodyTop() {
        // v1.98：儿童模式正在播放时，在顶栏下给「正在播放 / 回播放台」条留出 44dp
        return headerH() + dp(2) + (nowBarVisible() ? dp(44) : 0f);
    }

    private float railBottom(int h) {
        return h - barH() - dp(4);
    }

    private float gridLeft() {
        return railLeft() + railW() + dp(12);
    }

    private float gridRight(int w) {
        return w - dp(14);
    }

    private float gridBottom(int h) {
        return h - barH() - dp(2);
    }

    private float gridW(int w) {
        return Math.max(dp(60), gridRight(w) - gridLeft());
    }

    private float colW(int w) {
        return (gridW(w) - (cols - 1) * gapX()) / cols;
    }

    private float gapX() {
        return dp(12);
    }

    private float gapY() {
        return dp(12);
    }

    private float thumbH(int w) {
        return colW(w) * 9f / 16f;
    }

    private float cardH(int w) {
        return thumbH(w) + dp(28);
    }

    private float ribbonH() {
        return ribbonVisible() ? dp(46) : 0f;
    }

    /** 右栏网格的起点：普通模式在顶栏下面还压着一条「全部播放/随机/排序」操作条。 */
    private float contentTop() {
        return (kidMode || selMode) ? bodyTop() : bodyTop() + ribbonH();
    }

    private float gridH(int h) {
        return gridBottom(h) - contentTop();
    }

    private int railEntryCount() {
        return playlists.size() + (kidMode ? 0 : 1);
    }

    private float railItemH() {
        return dp(48);
    }

    private float railGap() {
        return dp(5);
    }

    private float railItemsTop() {
        return bodyTop() + dp(30);
    }

    private float railFooterH() {
        return kidMode ? 0f : dp(24);
    }

    private float railItemsH(int h) {
        return railBottom(h) - railItemsTop() - railFooterH();
    }

    private int totalRows() {
        return (items.size() + cols - 1) / cols;
    }

    private void ensureRailVisible() {
        int h = getHeight();
        if (h <= 0) return;
        float itemH = railItemH() + railGap();
        float visH = railItemsH(h);
        float top = railFocus * itemH;
        float maxScroll = Math.max(0, railEntryCount() * itemH - visH);
        if (top < railScroll) railScroll = top;
        else if (top + railItemH() > railScroll + visH) railScroll = top + railItemH() - visH + dp(2);
        railScroll = Math.max(0f, Math.min(maxScroll, railScroll));
    }

    private void scrollGridToTop() {
        if (getHeight() <= 0) return;
        if (scrollY > 0.5f || scrollTarget > 0.5f) {
            scrollTarget = 0f;
            animating = true;
            postInvalidateOnAnimation();
        }
    }

    private void ensureVisible(boolean animate) {
        int w = getWidth();
        if (w <= 0) return;
        int h = getHeight();
        if (items.isEmpty()) return;
        int row = gridFocus / cols;
        float cardH = cardH(w);
        float top = row * (cardH + gapY());
        float visH = gridH(h);
        float maxScroll = Math.max(0, totalRows() * cardH + Math.max(0, totalRows() - 1) * gapY()
                - visH + dp(4));
        if (top < scrollTarget) scrollTarget = top;
        else if (top + cardH > scrollTarget + visH) scrollTarget = top + cardH - visH + dp(4);
        scrollTarget = Math.max(0f, Math.min(maxScroll, scrollTarget));
        if (!animate) {
            scrollY = scrollTarget;
        } else {
            animating = true;
            postInvalidateOnAnimation();
        }
    }

    private float maxScroll(int w) {
        int h = getHeight();
        if (h <= 0) return 0f;
        float ch = cardH(w);
        return Math.max(0f, totalRows() * ch + Math.max(0, totalRows() - 1) * gapY()
                - gridH(h) + dp(4));
    }

    /* ================= 按键 ================= */

    public boolean nav(int keyCode) {
        int oldArea = area, oldRail = railFocus, oldGrid = gridFocus;
        boolean handled = navInner(keyCode);
        if (handled && (oldArea != area || oldRail != railFocus || oldGrid != gridFocus)) notifyFocus();
        return handled;
    }

    private int lastGridSameCol() {
        if (items.isEmpty()) return 0;
        int col = Math.max(0, gridFocus % cols);
        int lastRow = (items.size() - 1) / cols;
        int idx = lastRow * cols + col;
        if (idx >= items.size()) idx = items.size() - 1;
        return idx;
    }

    private int firstGridSameCol() {
        if (items.isEmpty()) return 0;
        int col = Math.max(0, gridFocus % cols);
        return Math.min(col, items.size() - 1);
    }

    private void focusTop(int[] labelsLen) {
        int n = topLabels().length;
        topFocus = n <= 0 ? 0 : Math.max(0, Math.min(topFocus, n - 1));
    }

    private boolean navInner(int keyCode) {
        // v1.94：多选态的按键走自己的导航（A 勾选 / 顶栏全选·完成），
        // 之前漏了这一步，navSel 成了死代码——按 A 实际走普通逻辑进了片单/网格。
        if (selMode) return navSel(keyCode);
        // v1.98：儿童模式正在播放时，↑ 从网格第一行落到「正在播放」条，A 回控制台
        if (nowBarVisible()) {
            if (area == AREA_NOW) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_BUTTON_A:
                        if (listener != null) listener.onNowPlaying();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        if (!items.isEmpty()) {
                            area = AREA_GRID;
                            if (gridFocus >= items.size()) gridFocus = Math.max(0, items.size() - 1);
                            ensureVisible(false);
                        } else if (!playlists.isEmpty()) {
                            area = AREA_RAIL;
                        }
                        invalidate();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        return true;
                }
            } else if (area == AREA_GRID && keyCode == KeyEvent.KEYCODE_DPAD_UP && gridFocus < cols) {
                area = AREA_NOW;
                invalidate();
                return true;
            }
        }
        int entries = railEntryCount();
        if (entries <= 0) return false;
        boolean ribbon = ribbonVisible();
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (area == AREA_TOP) {
                    activateTop();
                } else if (area == AREA_RIBBON) {
                    activateRibbon(ribbonFocus);
                } else if (area == AREA_RAIL) {
                    if (railFocus >= playlists.size()) {
                        if (listener != null) listener.onPlaylistFocus(railFocus);
                    } else if (!items.isEmpty()) {
                        area = AREA_GRID;
                        invalidate();
                    }
                } else {
                    if (gridFocus >= 0 && gridFocus < items.size() && listener != null) {
                        listener.onPlay(railFocus, gridFocus);
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (area == AREA_TOP) {
                    if (topMoveVertical(-1)) { invalidate(); return true; }   // 下排 → 上排
                    // 顶栏最上排再往上 = 回滚到最底：有网格回最后一行，没网格去片单匣最底
                    if (!items.isEmpty()) {
                        area = AREA_GRID;
                        gridFocus = lastGridSameCol();
                        ensureVisible(true);
                    } else if (ribbon) {
                        area = AREA_RAIL;
                        setRailFocus(entries - 1);
                    }
                    invalidate();
                    return true;
                }
                if (area == AREA_RIBBON) {
                    area = AREA_TOP;
                    focusTop(null);
                    invalidate();
                    return true;
                }
                if (area == AREA_RAIL) {
                    if (railFocus > 0) setRailFocus(railFocus - 1);
                    else setRailFocus(entries - 1);     // 回滚：片单匣最上 → 最下
                    return true;
                }
                // 网格：先上移一行；已经在第一行 → 普通模式进操作条，儿童模式回滚到最底行
                if (gridFocus - cols >= 0) {
                    gridFocus -= cols;
                    ensureVisible(true);
                    invalidate();
                } else if (ribbon) {
                    area = AREA_RIBBON;
                    ribbonFocus = Math.max(0, Math.min(ribbonFocus, ribbonLabels().length - 1));
                    invalidate();
                } else if (!items.isEmpty()) {
                    gridFocus = lastGridSameCol();
                    ensureVisible(true);
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (area == AREA_TOP) {
                    if (topMoveVertical(1)) { invalidate(); return true; }    // 上排 → 下排
                    if (ribbon) {
                        area = AREA_RIBBON;
                        ribbonFocus = 0;
                    } else {
                        area = AREA_GRID;
                        if (gridFocus >= items.size()) gridFocus = Math.max(0, items.size() - 1);
                    }
                    invalidate();
                    return true;
                }
                if (area == AREA_RIBBON) {
                    if (!items.isEmpty()) {
                        area = AREA_GRID;
                        gridFocus = firstGridSameCol();
                        ensureVisible(false);
                    } else {
                        area = AREA_RAIL;
                    }
                    invalidate();
                    return true;
                }
                if (area == AREA_RAIL) {
                    if (railFocus < entries - 1) setRailFocus(railFocus + 1);
                    else setRailFocus(0);               // 回滚：片单匣最下 → 最上
                    return true;
                }
                // 网格：先下移一行；已经在最后一行 → 普通模式回滚到顶栏，儿童模式回滚到第一行
                if (gridFocus + cols < items.size()) {
                    gridFocus += cols;
                    ensureVisible(true);
                    invalidate();
                } else if (ribbon) {
                    area = AREA_TOP;
                    focusTop(null);
                    // v1.82.1：从网格最末行回滚到顶栏时，列表也要跟着回到最顶，
                    // 否则焦点到了「存储」而下面还停在最后几行（用户反馈像卡住/乱跳）。
                    scrollGridToTop();
                    invalidate();
                } else if (!items.isEmpty()) {
                    gridFocus = firstGridSameCol();
                    ensureVisible(true);
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (area == AREA_TOP) {
                    topMoveHorizontal(-1);
                    invalidate();
                    return true;
                }
                if (area == AREA_RIBBON) {
                    int n = ribbonLabels().length;
                    if (n > 0) ribbonFocus = (Math.max(0, Math.min(ribbonFocus, n - 1)) - 1 + n) % n;
                    invalidate();
                    return true;
                }
                if (area == AREA_RAIL) return true;
                if (gridFocus % cols > 0) {
                    gridFocus--;
                    ensureVisible(true);
                    invalidate();
                } else {
                    area = AREA_RAIL;
                    ensureRailVisible();
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (area == AREA_TOP) {
                    topMoveHorizontal(1);
                    invalidate();
                    return true;
                }
                if (area == AREA_RIBBON) {
                    int n = ribbonLabels().length;
                    if (n > 0) ribbonFocus = (Math.max(0, Math.min(ribbonFocus, n - 1)) + 1) % n;
                    invalidate();
                    return true;
                }
                if (area == AREA_RAIL) {
                    if (railFocus < playlists.size() && !items.isEmpty()) {
                        area = AREA_GRID;
                        invalidate();
                    }
                    return true;
                }
                if (gridFocus + 1 < items.size() && gridFocus % cols < cols - 1) {
                    gridFocus++;
                    ensureVisible(true);
                    invalidate();
                } else if (gridFocus + 1 < items.size()) {
                    // 行尾继续按右：流到下一行第一张
                    gridFocus++;
                    ensureVisible(true);
                    invalidate();
                } else if (!items.isEmpty()) {
                    // 最后一张再按右：回滚到第一张
                    gridFocus = 0;
                    ensureVisible(true);
                    invalidate();
                }
                return true;
        }
        return false;
    }

    /** 多选态导航：顶栏（全选/完成）↔ 片单匣，首尾回滚；A 在片单匣上就是勾选/取消。 */
    private boolean navSel(int keyCode) {
        int n = playlists.size();
        String[] ls = topLabels();
        int tc = ls.length;
        int tf = tc == 0 ? 0 : Math.max(0, Math.min(topFocus, tc - 1));
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (area == AREA_TOP) {
                    if (listener != null && tc > 0) listener.onTopAction(ls[tf]);
                } else if (n > 0) {
                    railFocus = Math.max(0, Math.min(railFocus, n - 1));
                    toggleSelAt(railFocus);
                    ensureRailVisible();
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (area == AREA_TOP) {
                    if (n > 0) {
                        area = AREA_RAIL;
                        setRailFocus(n - 1);
                    }
                    return true;
                }
                if (railFocus > 0) {
                    setRailFocus(railFocus - 1);
                } else if (tc > 0) {
                    area = AREA_TOP;
                    topFocus = 0;
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (area == AREA_TOP) {
                    if (n > 0) {
                        area = AREA_RAIL;
                        setRailFocus(0);
                    }
                    invalidate();
                    return true;
                }
                if (railFocus < n - 1) {
                    setRailFocus(railFocus + 1);
                } else if (tc > 0) {
                    area = AREA_TOP;
                    topFocus = 0;
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (area == AREA_TOP && tc > 0) {
                    topFocus = (tf - 1 + tc) % tc;
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (area == AREA_TOP && tc > 0) {
                    topFocus = (tf + 1) % tc;
                    invalidate();
                }
                return true;
        }
        return false;
    }

    private void setRailFocus(int idx) {
        if (idx < 0 || idx >= railEntryCount()) return;
        if (railFocus == idx) return;
        railFocus = idx;
        loadedIdx = -1;
        loadedOk = false;
        loading = false;
        gridFocus = 0;
        scrollTarget = 0f;
        scrollY = 0f;
        animating = false;
        ensureRailVisible();
        // v1.94：多选态下方向键只是在挑片单，别每挪一格就扫一次文件夹
        if (!selMode && idx < playlists.size() && listener != null) listener.onPlaylistFocus(idx);
        invalidate();
        notifyFocus();
    }

    /** L1/R1（普通模式）：直接切上一张 / 下一张片单。 */
    public boolean cyclePlaylist(int dir) {
        int n = playlists.size();
        if (n <= 1) return false;
        int base = Math.min(railFocus, n - 1);
        int ni = (base + (dir < 0 ? -1 : 1) + n) % n;
        if (area == AREA_TOP) area = AREA_GRID;
        if (railFocus != ni) {
            railFocus = ni;
            loadedIdx = -1;
            loadedOk = false;
            loading = false;
            gridFocus = 0;
            scrollTarget = 0f;
            scrollY = 0f;
            animating = false;
            ensureRailVisible();
            if (listener != null) listener.onPlaylistFocus(ni);
            invalidate();
            notifyFocus();
        }
        return true;
    }

    /* ================= 触摸 ================= */

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return super.onTouchEvent(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                dragStartScroll = scrollTarget;
                dragStartRail = railScroll;
                dragging = false;
                downZone = zoneAt(ev.getX(), ev.getY(), w, h);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = ev.getY() - downY;
                if (Math.abs(dy) > dp(8) || dragging) {
                    dragging = true;
                    animating = false;
                    if (downZone == 1) {
                        float maxR = Math.max(0f, railEntryCount() * (railItemH() + railGap())
                                - railItemsH(h));
                        railScroll = Math.max(0f, Math.min(maxR, dragStartRail - dy));
                    } else if (downZone == 2) {
                        scrollTarget = Math.max(0f, Math.min(maxScroll(w), dragStartScroll - dy));
                        scrollY = scrollTarget;
                    }
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!dragging) handleTap(ev.getX(), ev.getY(), w, h);
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
        }
        return super.onTouchEvent(ev);
    }

    private int zoneAt(float x, float y, int w, int h) {
        if (y < bodyTop()) return 0;
        if (y > h - barH()) return 3;
        if (x < railLeft() + railW() + dp(4)) return 1;
        return 2;
    }

    private void handleTap(float x, float y, int w, int h) {
        // 0) 儿童模式「正在播放」条：点条 / 点「回播放台」都回控制台（v1.98）
        if (nowBarVisible() && nowBarRect.contains(x, y)) {
            if (listener != null) listener.onNowPlaying();
            return;
        }
        // 1) 儿童模式右下「R2 家长设置」
        if (kidMode && setRect.contains(x, y)) {
            if (listener != null) listener.onSettings();
            return;
        }
        // 2) 普通模式顶栏按钮
        if (!kidMode && y < headerH()) {
            String[] labels = topLabels();
            for (int i = 0; i < labels.length && i < topRects.length; i++) {
                if (topRects[i].width() > 0 && topRects[i].contains(x, y)) {
                    if (listener != null) listener.onTopAction(labels[i]);
                    return;
                }
            }
        }
        // 2b) 右栏顶部操作条（全部播放 / 随机一集 / 名称排序 / 回播放台）
        if (!kidMode && !selMode && y >= bodyTop() && y < bodyTop() + ribbonH() && x >= gridLeft()) {
            String[] ls = ribbonLabels();
            for (int i = 0; i < ls.length && i < ribbonRects.length; i++) {
                if (!ribbonRects[i].isEmpty() && ribbonRects[i].contains(x, y)) {
                    area = AREA_RIBBON;
                    ribbonFocus = i;
                    invalidate();
                    activateRibbon(i);
                    return;
                }
            }
            return;
        }
        // 3) 片单匣
        if (x >= railLeft() && x <= railLeft() + railW()
                && y >= railItemsTop() && y <= railBottom(h)) {
            float itemH = railItemH() + railGap();
            int idx = (int) ((y - railItemsTop() + railScroll) / itemH);
            if (idx >= 0 && idx < railEntryCount()) {
                if (selMode) {
                    if (idx < playlists.size()) {
                        railFocus = idx;
                        ensureRailVisible();
                        toggleSelAt(idx);
                    }
                    return;
                }
                if (idx >= playlists.size()) {
                    area = AREA_RAIL;
                    if (listener != null) listener.onPlaylistFocus(idx);
                    invalidate();
                    return;
                }
                if (railFocus != idx) {
                    railFocus = idx;
                    loadedIdx = -1;
                    loadedOk = false;
                    loading = false;
                    gridFocus = 0;
                    scrollTarget = 0f;
                    scrollY = 0f;
                    animating = false;
                    if (listener != null) listener.onPlaylistFocus(idx);
                }
                area = AREA_GRID;
                invalidate();
                notifyFocus();
            }
            return;
        }
        // 4) 网格卡片（多选态只操作左边片单匣，网格不响应点击）
        if (!selMode && x >= gridLeft() && x <= gridRight(w) && y >= contentTop() && y <= gridBottom(h)
                && !items.isEmpty() && railFocus < playlists.size()) {
            float cw = colW(w), chh = cardH(w);
            float gx = x - gridLeft();
            float gy = y - contentTop() + scrollY;
            int col = (int) (gx / (cw + gapX()));
            int row = (int) (gy / (chh + gapY()));
            if (col >= 0 && col < cols && row >= 0
                    && gx - col * (cw + gapX()) <= cw
                    && gy - row * (chh + gapY()) <= chh) {
                int idx = row * cols + col;
                if (idx >= 0 && idx < items.size()) {
                    gridFocus = idx;
                    area = AREA_GRID;
                    notifyFocus();
                    if (listener != null) listener.onPlay(railFocus, idx);
                }
            }
        }
    }

    /* ================= 绘制 ================= */

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        ensureRailVisible();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!items.isEmpty()) loadThumbs();
    }

    @Override
    protected void onDetachedFromWindow() {
        loadGen++;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 背景：深蓝青渐变 + 两个低透明装饰圆（和儿童卡片墙一致）
        p.setShader(new LinearGradient(0, 0, w, h, 0xFF243550, Theme.STAGE, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setColor(0x148AD6FF);
        canvas.drawCircle(w * 0.94f, -h * 0.06f, w * 0.34f, p);
        p.setColor(0x105FD08A);
        canvas.drawCircle(w * 0.04f, h * 1.03f, w * 0.28f, p);

        if (animating) {
            float d = scrollTarget - scrollY;
            if (Math.abs(d) > 0.6f) {
                scrollY += d * 0.3f;
                postInvalidateOnAnimation();
            } else {
                scrollY = scrollTarget;
                animating = false;
            }
        }

        if (kidMode) drawKidHeader(canvas, w);
        else drawNormalHeader(canvas, w);
        if (nowBarVisible()) drawNowBar(canvas, w);

        drawRail(canvas, w, h);
        if (ribbonVisible()) drawRibbon(canvas, w, h);
        drawGrid(canvas, w, h);
        if (selMode) drawSelOverlay(canvas, w, h);
        drawBar(canvas, w, h);
    }

    /** 多选态：右栏压暗 + 居中操作说明，眼睛只需要看左边片单匣的勾选框。 */
    private void drawSelOverlay(Canvas canvas, int w, int h) {
        float gx0 = gridLeft(), gx1 = gridRight(w);
        float gy0 = bodyTop(), gy1 = gridBottom(h);
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setAlpha(255);
        r.set(gx0 - dp(2), gy0, gx1 + dp(2), gy1);
        p.setColor(0xB80E1624);
        canvas.drawRoundRect(r, dp(14), dp(14), p);
        float cx = (gx0 + gx1) / 2f, cy = (gy0 + gy1) / 2f;
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(20));
        tp.setColor(Theme.TXT);
        tp.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(L.t("多选片单 · 已选 ") + selSet.size() + L.t(" 张"), cx, cy - dp(8), tp);
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12.5f));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(L.t("在左侧片单匣用 A 勾选 / 取消"), cx, cy + dp(20), tp);
        canvas.drawText(L.t("X 全选 · Y 删除选中 · B 完成"), cx, cy + dp(40), tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    /* ---------- 顶栏 ---------- */

    /**
     * v1.98：儿童模式「正在播放」条（顶栏下方、片单匣/网格上方通栏）。
     * 左边「▶ 正在播放：剧名」，右边一颗「▶ 回播放台」胶囊；整条都能点，点哪都回控制台。
     * 键盘：网格第一行按 ↑ 落在这条上（黄框），A 回控制台；再按 ↓ 回到网格。
     */
    private void drawNowBar(Canvas canvas, int w) {
        float x0 = dp(16), x1 = w - dp(16);
        float top = headerH() + dp(5);
        float bh = dp(35);
        nowBarRect.set(x0, top, x1, top + bh);
        r.set(nowBarRect);
        float rad = dp(12);
        boolean focus = area == AREA_NOW;
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(x0, 0, x1, 0, 0xFF173A3E, 0xFF1D3B4E, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(r, rad, rad, p);
        p.setShader(null);

        float cy = top + bh / 2f;
        // 左：播放三角 + 「正在播放：」
        p.setColor(0xFF63E0AB);
        Path tri = new Path();
        tri.moveTo(x0 + dp(14), cy - dp(5.5f));
        tri.lineTo(x0 + dp(23), cy);
        tri.lineTo(x0 + dp(14), cy + dp(5.5f));
        tri.close();
        canvas.drawPath(tri, p);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(11.5f));
        tp.setColor(0xFF93EBC5);
        Paint.FontMetrics fm = tp.getFontMetrics();
        float leadX = x0 + dp(31);
        float base = cy - (fm.ascent + fm.descent) / 2f;
        String lead = L.t("正在播放：");
        canvas.drawText(lead, leadX, base, tp);
        float leadW = tp.measureText(lead);

        // 右：「▶ 回播放台」胶囊
        String act = L.t("▶ 回播放台");
        float aw = tp.measureText(act) + dp(24);
        float ah = dp(25);
        float ax1 = x1 - dp(6), ax0 = ax1 - aw;
        r2.set(ax0, cy - ah / 2f, ax1, cy + ah / 2f);
        p.setColor(focus ? 0xFF2F8F69 : 0xFF256A54);
        canvas.drawRoundRect(r2, ah / 2f, ah / 2f, p);
        p.setColor(0xFF8BF0C2);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.2f));
        canvas.drawRoundRect(r2, ah / 2f, ah / 2f, p);
        p.setStyle(Paint.Style.FILL);
        tp.setColor(0xFFF0FFF8);
        fm = tp.getFontMetrics();
        canvas.drawText(act, r2.left + dp(12), cy - (fm.ascent + fm.descent) / 2f, tp);

        // 中：正在播放的剧名（去扩展名，太长中间省略）
        String title = nowTitle == null ? "" : nowTitle;
        int dot = title.lastIndexOf('.');
        if (dot > 0) title = title.substring(0, dot);
        float titleMax = ax0 - (leadX + leadW) - dp(8);
        if (titleMax > dp(24)) {
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tp.setTextSize(dp(13.5f));
            tp.setColor(0xFFF4FFF9);
            fm = tp.getFontMetrics();
            canvas.drawText(ellipsizeMid(title, titleMax), leadX + leadW + dp(2),
                    cy - (fm.ascent + fm.descent) / 2f, tp);
        }

        // 焦点描边（↑ 落上来时）
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(focus ? dp(2.4f) : dp(1.1f));
        p.setColor(focus ? FOCUS_KID : 0x554ED6A8);
        canvas.drawRoundRect(r, rad, rad, p);
        p.setStyle(Paint.Style.FILL);
    }

    private void drawNormalHeader(Canvas canvas, int w) {
        float x = dp(16);
        float top = dp(6);
        float rightEdge = w - dp(16);

        // ---- 1) 量右侧按钮块：上排系统入口（3 颗，30dp 高）、下排片单工具（5 颗，28dp 高）----
        String[] labels = topLabels();
        int n = labels.length;
        for (RectF q : topRects) q.setEmpty();
        if (n == 0) return;
        int tf = Math.max(0, Math.min(topFocus, n - 1));
        boolean sel = selMode;
        int n1 = sel ? n : Math.min(3, n);          // 上排数量（多选态只有一排 全选/完成）
        int n2 = n - n1;
        float h1 = sel ? dp(32) : dp(30);
        float h2 = dp(28);
        float y1 = sel ? (headerH() - h1) / 2f : dp(11);
        float y2 = dp(50);
        float gap1 = dp(10), gap2 = dp(10);

        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        float[] ws = new float[n];
        float sum1 = 0, sum2 = 0;
        for (int i = 0; i < n; i++) {
            boolean r1 = i < n1;
            tp.setTextSize(r1 ? dp(12.5f) : dp(12));
            ws[i] = tp.measureText(labels[i]) + (r1 ? dp(34) : dp(30));
            if (r1) sum1 += ws[i]; else sum2 += ws[i];
        }
        float w1 = n1 > 0 ? sum1 + gap1 * (n1 - 1) : 0f;
        float w2 = n2 > 0 ? sum2 + gap2 * (n2 - 1) : 0f;
        float blockW = Math.max(w1, w2);
        // 给左侧标题区至少留出空间；极端窄屏 / 超长语言时标题区优先
        blockW = Math.min(blockW, Math.max(0f, w - x - dp(150)));
        float blockLeft = rightEdge - blockW;

        // 两排同宽对齐：较窄的一排在按钮间摊开多出的空隙（不拉长按钮本身）
        float extra1 = (n1 > 1 && w1 < blockW) ? (blockW - w1) / (n1 - 1) : 0f;
        float extra2 = (n2 > 1 && w2 < blockW) ? (blockW - w2) / (n2 - 1) : 0f;

        // ---- 2) 左侧标题 + 副标题（按按钮块让位，过长省略）----
        float textMax = Math.max(dp(70), blockLeft - x - dp(14));
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(21));
        tp.setColor(Theme.TXT);
        canvas.drawText(ellipsize(sel ? L.t("多选片单") : L.t("我的列表"), textMax), x, top + dp(29), tp);

        int total = 0;
        for (Playlist pl : playlists) total += Math.max(0, pl.count);
        String sub;
        if (sel) {
            sub = L.t("已选 ") + selSet.size() + " / " + playlists.size()
                    + L.t(" 张 · A 勾选 · X 全选 · Y 删除 · B 完成");
        } else {
            sub = playlists.size() + L.t(" 张片单 · ") + total + L.t(" 部");
            sub += " · " + Batt.text(getContext());   // v1.96：副屏常显电量百分比
            String sp = freeSpaceLine();
            if (!sp.isEmpty()) sub += " · " + sp;
            if (nowTitle != null && nowTitle.length() > 0) sub += L.t(" · ▶ 正在播放");
        }
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(ellipsize(sub, textMax), x, top + dp(53), tp);

        // ---- 3) 布局命中矩形：右对齐，上排 / 下排各自从右往左 ----
        float rr = rightEdge;
        for (int i = n1 - 1; i >= 0; i--) {
            r.set(rr - ws[i], y1, rr, y1 + h1);
            topRects[i].set(r);
            rr -= ws[i] + gap1 + extra1;
        }
        rr = rightEdge;
        for (int i = n - 1; i >= n1; i--) {
            r.set(rr - ws[i], y2, rr, y2 + h2);
            topRects[i].set(r);
            rr -= ws[i] + gap2 + extra2;
        }

        // ---- 4) 绘制：只有光标所在那颗亮（v2.04 规则），退出键用红色 ----
        for (int i = 0; i < n; i++) {
            boolean focus = area == AREA_TOP && tf == i;
            int kind;
            if (sel) kind = KIND_ACCENT;
            else if (i == 0) kind = KIND_KID;
            else if (i == 1) kind = KIND_PARENT;
            else if (i == 2) kind = KIND_QUIT;
            else kind = KIND_TOOL;
            drawTopPill(canvas, topRects[i], labels[i], focus, i < n1 ? h1 : h2, kind);
        }
    }

    private static final int KIND_KID = 0, KIND_PARENT = 1, KIND_QUIT = 2, KIND_TOOL = 3, KIND_ACCENT = 4;

    /** 顶栏胶囊（v2.10）：按用途分色 —— 儿童守护绿、退出软件红、片单工具弱化中性、其余蓝灰；
     *  始终只有焦点那颗亮（焦点 = 亮底 + 亮边 + 外发光 + 亮字）。 */
    private void drawTopPill(Canvas canvas, RectF rc, String lb, boolean focus, float h, int kind) {
        int bg, line, fg;
        if (kind == KIND_QUIT) {
            bg = focus ? 0xFFC0303F : 0xFF3A1F25;
            line = focus ? 0xFFFFB3BB : 0xFF783A44;
            fg = focus ? 0xFFFFFFFF : 0xFFF2A3AC;
        } else if (kind == KIND_KID) {
            bg = focus ? 0xFF1F5C4E : 0xFF203A39;
            line = focus ? Theme.GREEN_TXT : 0xFF38685F;
            fg = focus ? 0xFFF4FFF9 : 0xFFC4E6DA;
        } else if (kind == KIND_TOOL) {
            bg = focus ? 0xFF2C4763 : 0xFF1D2A3C;
            line = focus ? Theme.ACCENT : 0xFF32445B;
            fg = focus ? Theme.ACCENT_TXT : 0xFF93A8C2;
        } else {
            bg = focus ? 0xFF2C4763 : 0xFF243247;
            line = focus ? Theme.ACCENT : 0xFF3E5068;
            fg = focus ? Theme.ACCENT_TXT : 0xFFC5D3E6;
        }
        float rad = h / 2f;
        p.setShader(null);
        p.setAlpha(255);
        // v2.11：片单工具组（下排）非焦点时不画边框和实底，只留极淡底 + 弱文字，
        // 让它退到「次级文字入口」，不再和上排 3 颗主按钮抢重量（原来 8 颗全带描边像堆了两排药丸）。
        boolean flatTool = (kind == KIND_TOOL && !focus);
        p.setStyle(Paint.Style.FILL);
        p.setColor(flatTool ? 0x1A2C4763 : bg);
        canvas.drawRoundRect(rc, rad, rad, p);
        if (!flatTool) {
            if (focus) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(5f));
                p.setColor((line & 0x00FFFFFF) | 0x55000000);
                canvas.drawRoundRect(rc, rad, rad, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(focus ? dp(2f) : dp(1.1f));
            p.setColor(line);
            canvas.drawRoundRect(rc, rad, rad, p);
        }
        p.setStyle(Paint.Style.FILL);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(kind == KIND_TOOL ? dp(12) : dp(12.5f));
        tp.setColor(fg);
        Paint.FontMetrics fm = tp.getFontMetrics();
        canvas.drawText(lb, rc.centerX() - tp.measureText(lb) / 2f,
                rc.centerY() - (fm.ascent + fm.descent) / 2f, tp);
    }

    /** v2.10：顶栏双排几何导航 —— 左右在同一排内移动到相邻那颗；没有就停住（不回卷到另一排）。 */
    private boolean topMoveHorizontal(int dir) {
        String[] ls = topLabels();
        int n = ls.length;
        if (n <= 0) return false;
        int cur = Math.max(0, Math.min(topFocus, n - 1));
        RectF c = topRects[cur];
        if (c.isEmpty()) {
            topFocus = (cur + dir + n) % n;
            return true;
        }
        int best = -1;
        float bestDist = Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            if (i == cur) continue;
            RectF q = topRects[i];
            if (q.isEmpty()) continue;
            if (Math.abs(q.centerY() - c.centerY()) > dp(10)) continue;   // 不同排
            float d = dir > 0 ? q.left - c.right : c.left - q.right;
            if (d >= -dp(1) && d < bestDist) { bestDist = d; best = i; }
        }
        if (best >= 0) { topFocus = best; return true; }
        return false;
    }

    /** v2.10：上下在两排之间跳（就近水平对齐）；已在最外排时返回 false 交给原有回滚逻辑。 */
    private boolean topMoveVertical(int dir) {
        String[] ls = topLabels();
        int n = ls.length;
        if (n <= 0) return false;
        int cur = Math.max(0, Math.min(topFocus, n - 1));
        RectF c = topRects[cur];
        if (c.isEmpty()) return false;
        int best = -1;
        float bestScore = Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            if (i == cur) continue;
            RectF q = topRects[i];
            if (q.isEmpty()) continue;
            float dy = dir > 0 ? q.top - c.bottom : c.top - q.bottom;
            if (dy < -dp(1) || dy > dp(24)) continue;      // 只跳到紧邻的另一排
            float score = Math.abs(q.centerX() - c.centerX()) + dy * 0.2f;
            if (score < bestScore) { bestScore = score; best = i; }
        }
        if (best >= 0) { topFocus = best; return true; }
        return false;
    }

    private void drawKidHeader(Canvas canvas, int w) {
        float x = dp(16);
        float top = dp(14);
        float rowH = dp(26);
        float right = w - dp(16);
        Paint.FontMetrics fm;

        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        String pill = L.t("儿童守护");
        float pw = tp.measureText(pill) + dp(24);
        r.set(x, top, x + pw, top + rowH);
        p.setColor(0xFF274C47);
        canvas.drawRoundRect(r, rowH / 2, rowH / 2, p);
        p.setColor(Theme.GREEN_TXT);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.2f));
        canvas.drawRoundRect(r, rowH / 2, rowH / 2, p);
        p.setStyle(Paint.Style.FILL);
        tp.setColor(Theme.GREEN_TXT);
        fm = tp.getFontMetrics();
        canvas.drawText(pill, x + dp(12), top + rowH / 2 - (fm.ascent + fm.descent) / 2, tp);

        // 时钟（最右）
        String clock = CLOCK_FMT.format(new java.util.Date());
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(13));
        float ckw = tp.measureText(clock) + dp(24);
        r2.set(right - ckw, top, right, top + rowH);
        p.setColor(0xFF243247);
        canvas.drawRoundRect(r2, rowH / 2, rowH / 2, p);
        p.setColor(0xFF44597A);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.1f));
        canvas.drawRoundRect(r2, rowH / 2, rowH / 2, p);
        p.setStyle(Paint.Style.FILL);
        tp.setColor(0xFFEAF2FF);
        fm = tp.getFontMetrics();
        canvas.drawText(clock, r2.left + dp(12), top + rowH / 2 - (fm.ascent + fm.descent) / 2, tp);
        right = r2.left - dp(8);

        // v1.96：电量百分比胶囊（紧挨时钟左侧，副屏常显）
        String battTxt = Batt.text(getContext());
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        float bw = tp.measureText(battTxt) + dp(24);
        r2.set(right - bw, top, right, top + rowH);
        p.setColor(0xFF243247);
        canvas.drawRoundRect(r2, rowH / 2, rowH / 2, p);
        p.setColor(0xFF44597A);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.1f));
        canvas.drawRoundRect(r2, rowH / 2, rowH / 2, p);
        p.setStyle(Paint.Style.FILL);
        tp.setColor(Theme.TXT_SUB);
        fm = tp.getFontMetrics();
        canvas.drawText(battTxt, r2.left + dp(12), top + rowH / 2 - (fm.ascent + fm.descent) / 2, tp);
        right = r2.left - dp(8);

        if (!kidChip.isEmpty()) {
            boolean warn = kidChip.startsWith(L.t("今日时间已用完"));
            boolean off = kidChip.startsWith(L.t("今日不限时"));
            int bg = warn ? 0xFF5A2F38 : (off ? 0xFF2C3B50 : 0xFF2D4663);
            int fg = warn ? Theme.DANGER_TXT_LT : (off ? Theme.TXT_SUB : Theme.ACCENT_TXT);
            int line = warn ? 0xFF7A4650 : (off ? 0xFF3E5068 : 0xFF4A729F);
            tp.setTextSize(dp(12));
            tp.setColor(fg);
            float cpw = tp.measureText(kidChip) + dp(24);
            r.set(right - cpw, top, right, top + rowH);
            p.setColor(bg);
            canvas.drawRoundRect(r, rowH / 2, rowH / 2, p);
            p.setColor(line);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.2f));
            canvas.drawRoundRect(r, rowH / 2, rowH / 2, p);
            p.setStyle(Paint.Style.FILL);
            Paint.FontMetrics cfm = tp.getFontMetrics();
            canvas.drawText(kidChip, r.left + dp(12), top + rowH / 2 - (cfm.ascent + cfm.descent) / 2, tp);
        }

        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(24));
        tp.setColor(Theme.TXT);
        canvas.drawText(L.t("今天看什么？"), x, top + dp(54), tp);

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12.5f));
        tp.setColor(Theme.TXT_SUB);
        String name = currentPlaylistName();
        if (name.isEmpty()) name = L.t("儿童片单");
        String sub = name + " · " + items.size() + L.t(" 部动画");
        if (nowBarVisible()) sub += L.t(" · ▶ 正在播放");
        canvas.drawText(ellipsize(sub, w - 2 * x), x, top + dp(73), tp);

        drawPlanStrip(canvas, w, top + dp(82));
    }

    private void drawPlanStrip(Canvas canvas, int w, float y) {
        Context c = getContext();
        float x = dp(16);
        float sw = w - 2 * x;
        float sh = dp(36);
        float rad = dp(12);
        r.set(x, y, x + sw, y + sh);
        p.setColor(0xCC152538);
        canvas.drawRoundRect(r, rad, rad, p);
        p.setColor(0xFF2E4764);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.1f));
        canvas.drawRoundRect(r, rad, rad, p);
        p.setStyle(Paint.Style.FILL);

        int daily = KidMode.dailyMin(c);
        int usedMin = KidMode.usedTodaySec(c) / 60;
        String s1;
        if (KidMode.todayFree(c)) {
            s1 = L.t("今日已解除限制");
        } else if (daily > 0) {
            s1 = L.t("每日 ") + daily + L.t(" 分钟 · 已看 ") + usedMin + L.t(" 分钟");
        } else {
            s1 = L.t("每日时长 不限");
        }
        String wl = KidMode.windowLabel(c);
        String s2 = wl.isEmpty() ? L.t("可看时段 全天") : L.t("可看时段 ") + wl;
        String s3 = L.t("连续看 ") + KidMode.restMin(c) + L.t(" 分钟 · 休息 20 秒");

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        float inner = sw - dp(28);
        float ts = dp(11.5f);
        float divW = dp(22);
        float tw;
        for (; ; ) {
            tp.setTextSize(ts);
            tw = tp.measureText(s1) + tp.measureText(s2) + tp.measureText(s3) + 2 * divW;
            if (tw <= inner || ts <= dp(9.6f)) break;
            ts -= dp(0.4f);
        }
        if (tw > inner) {
            s1 = ellipsize(s1, Math.max(dp(40), tp.measureText(s1) - (tw - inner)));
            tw = tp.measureText(s1) + tp.measureText(s2) + tp.measureText(s3) + 2 * divW;
        }
        float tx = x + (sw - tw) / 2f;
        float cy = y + sh / 2f;
        Paint.FontMetrics fm = tp.getFontMetrics();
        float base = cy - (fm.ascent + fm.descent) / 2f;
        tp.setColor(0xFFDCE9F8);
        float w1 = tp.measureText(s1);
        canvas.drawText(s1, tx, base, tp);
        tx += w1;
        for (int i = 0; i < 2; i++) {
            float dx = tx + divW / 2;
            p.setColor(0xFF46618A);
            canvas.drawRect(dx - dp(1), cy - dp(7), dx + dp(1), cy + dp(7), p);
            tx += divW;
            String seg = i == 0 ? s2 : s3;
            canvas.drawText(seg, tx, base, tp);
            tx += tp.measureText(seg);
        }
    }

    /* ---------- 片单匣（左栏） ---------- */

    private void drawRail(Canvas canvas, int w, int h) {
        float x0 = railLeft(), x1 = railLeft() + railW();
        float y0 = bodyTop(), y1 = railBottom(h);
        r.set(x0, y0, x1, y1);
        p.setColor(RAIL_BG);
        canvas.drawRoundRect(r, dp(14), dp(14), p);
        p.setColor(RAIL_LINE);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.1f));
        canvas.drawRoundRect(r, dp(14), dp(14), p);
        p.setStyle(Paint.Style.FILL);

        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(11.5f));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(L.t("片单匣"), x0 + dp(12), y0 + dp(21), tp);
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(10.5f));
        tp.setColor(0xFF8FA2BC);
        tp.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(L.t("↑↓ 换片单"), x1 - dp(12), y0 + dp(21), tp);
        tp.setTextAlign(Paint.Align.LEFT);

        canvas.save();
        canvas.clipRect(x0 + dp(1), y0 + dp(28), x1 - dp(1), y1 - dp(1) - railFooterH());
        int entries = railEntryCount();
        float itemH = railItemH();
        float step = itemH + railGap();
        float il = x0 + dp(7), ir = x1 - dp(7);
        for (int i = 0; i < entries; i++) {
            float top = railItemsTop() + i * step - railScroll;
            if (top + itemH < y0 + dp(26) || top > y1) continue;
            r.set(il, top, ir, top + itemH);
            boolean focused = (area == AREA_RAIL && railFocus == i);
            if (i >= playlists.size()) {
                // 「＋ 添加文件夹片单」：v2.05 起没焦点时保持暗色（以前亮蓝描边比选中的片单还显眼，像被选中）
                p.setColor(focused ? 0xFF243247 : 0x00000000);
                canvas.drawRoundRect(r, dp(10), dp(10), p);
                p.setColor(focused ? Theme.ACCENT : 0xFF2C4460);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(focused ? dp(2) : dp(1.1f));
                canvas.drawRoundRect(r, dp(10), dp(10), p);
                p.setStyle(Paint.Style.FILL);
                tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tp.setTextSize(dp(12));
                tp.setColor(focused ? Theme.ACCENT_TXT : 0xFF8AA3C2);
                String t = L.t("＋ 添加文件夹片单");
                Paint.FontMetrics fm = tp.getFontMetrics();
                canvas.drawText(t, r.left + dp(12), r.centerY() - (fm.ascent + fm.descent) / 2, tp);
                continue;
            }
            Playlist pl = playlists.get(i);
            boolean sel = railFocus == i;          // 选中的片单（网格里显示的就是它）
            boolean checked = selMode && selSet.contains(i);
            if (checked) {
                p.setColor(0x992C5A8C);
                canvas.drawRoundRect(r, dp(10), dp(10), p);
            }
            // v2.05：选中高亮、没选中暗 —— 选中的片单永远满底 + 左侧亮竖条（不管光标在不在片单匣）；
            // 光标真的落进片单匣时，下方再补一圈 2dp 焦点描边。未选中的片单不加任何底色。
            if (sel) {
                p.setColor(checked ? 0xE62C5080 : 0xE62C476F);
                canvas.drawRoundRect(r, dp(10), dp(10), p);
                // 左侧强调竖条（多选态勾选区已经占位，不再画竖条）
                if (!selMode) {
                    r2.set(il, top + dp(8), il + dp(3), top + itemH - dp(8));
                    p.setColor(kidMode ? FOCUS_KID : Theme.ACCENT);
                    canvas.drawRoundRect(r2, dp(1.5f), dp(1.5f), p);
                }
            }
            if (selMode) {
                // 勾选框
                float bx = il + dp(9), by = top + itemH / 2 - dp(8);
                r2.set(bx, by, bx + dp(16), by + dp(16));
                if (checked) {
                    p.setColor(Theme.ACCENT);
                    canvas.drawRoundRect(r2, dp(4), dp(4), p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dp(2.2f));
                    p.setColor(0xFF10202F);
                    Path ck = new Path();
                    ck.moveTo(bx + dp(3.6f), by + dp(8.4f));
                    ck.lineTo(bx + dp(7f), by + dp(11.6f));
                    ck.lineTo(bx + dp(12.4f), by + dp(4.6f));
                    canvas.drawPath(ck, p);
                    p.setStyle(Paint.Style.FILL);
                } else {
                    p.setColor(0x00000000);
                    canvas.drawRoundRect(r2, dp(4), dp(4), p);
                    p.setColor(0xFF7C93B2);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dp(1.4f));
                    canvas.drawRoundRect(r2, dp(4), dp(4), p);
                    p.setStyle(Paint.Style.FILL);
                }
            } else {
                // 色块
                int dotColor;
                if (pl.kind == 1) dotColor = 0xFF8A97AB;
                else dotColor = RAIL_DOT[(pl.name.hashCode() & 0x7fffffff) % RAIL_DOT.length];
                r2.set(il + dp(11), top + itemH / 2 - dp(5), il + dp(21), top + itemH / 2 + dp(5));
                p.setColor(dotColor);
                canvas.drawRoundRect(r2, dp(3), dp(3), p);
            }

            // 名字（选中 = 亮白；没选中 = 暗灰蓝）
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(13.5f));
            tp.setColor((sel || checked) ? 0xFFFFFFFF : 0xFF9FB3CC);
            float countW = dp(34);
            float nameLeft = il + (selMode ? dp(32) : dp(28));
            float nameMax = (ir - il) - (selMode ? dp(36) : dp(28)) - countW - dp(6);
            String nm = ellipsizeMid(pl.name, nameMax);
            Paint.FontMetrics fm = tp.getFontMetrics();
            float base = top + itemH / 2 - (fm.ascent + fm.descent) / 2;
            canvas.drawText(nm, nameLeft, base, tp);

            // 数量
            tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tp.setTextSize(dp(11.5f));
            tp.setColor((sel || checked) ? 0xFFCFE3FA : 0xFF7F94B0);
            tp.setTextAlign(Paint.Align.RIGHT);
            String cnt = pl.count < 0 ? "…" : String.valueOf(pl.count);
            canvas.drawText(cnt, ir - dp(10), top + itemH / 2 - (fm.ascent + fm.descent) / 2 + dp(0.5f), tp);
            tp.setTextAlign(Paint.Align.LEFT);

            if (focused) {
                r.set(il, top, ir, top + itemH);
                p.setColor(kidMode ? FOCUS_KID : Theme.ACCENT);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(2));
                canvas.drawRoundRect(r, dp(10), dp(10), p);
                p.setStyle(Paint.Style.FILL);
            }
        }
        canvas.restore();

        // 片单匣底部状态行：共几张 / 多少集（多选态显示已选数）
        if (!kidMode) {
            float fy = y1 - dp(8);
            p.setColor(0x332E4764);
            canvas.drawRect(x0 + dp(10), y1 - dp(25), x1 - dp(10), y1 - dp(24), p);
            tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tp.setTextSize(dp(10.5f));
            tp.setColor(0xFF8FA2BC);
            int totalEp = 0;
            for (Playlist pl : playlists) totalEp += Math.max(0, pl.count);
            String foot = selMode
                    ? (L.t("已选 ") + selSet.size() + " / " + playlists.size() + L.t(" 张"))
                    : (L.t("共 ") + playlists.size() + L.t(" 张片单 · ") + totalEp + L.t(" 集"));
            canvas.drawText(ellipsize(foot, railW() - dp(24)), x0 + dp(12), fy, tp);
        }
    }

    /* ---------- 右栏顶部操作条 ---------- */

    private void drawRibbon(Canvas canvas, int w, int h) {
        String[] labels = ribbonLabels();
        for (int i = 0; i < ribbonRects.length; i++) ribbonRects[i].setEmpty();
        if (labels.length == 0) return;
        float gx0 = gridLeft(), gx1 = gridRight(w);
        float top = bodyTop() + dp(3);
        float rh = dp(30);
        float right = gx1;
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(11.6f));
        Paint.FontMetrics fm = tp.getFontMetrics();
        int rf = Math.max(0, Math.min(ribbonFocus, labels.length - 1));
        for (int i = labels.length - 1; i >= 0; i--) {
            String lb = labels[i];
            float tw = tp.measureText(lb);
            float bw = tw + dp(22);
            r.set(right - bw, top, right, top + rh);
            ribbonRects[i].set(r);
            boolean focus = area == AREA_RIBBON && rf == i;
            boolean primary = lb.startsWith(L.t("▶ 回播放台"));
            boolean teal = lb.startsWith(L.t("▶ 全部")) || lb.startsWith(L.t("✕ 清除"));
            boolean resume = lb.startsWith(L.t("▶ 继续观看"));
            // v2.04：只有光标所在那一颗发亮。以前「继续观看 / 回播放台 / 全部播放」不管有没有焦点
            // 都画彩色底 + 亮描边，和光标那颗一起亮成一片（「多重选定亮光」的来源之一）。
            int fillC, lineC, txtC;
            if (focus) {
                fillC = resume ? Theme.GREEN_DARK : (primary ? Theme.BTN_PRIMARY : (teal ? Theme.BTN_TEAL : 0xFF2C4763));
                lineC = resume ? Theme.GREEN : (kidMode ? FOCUS_KID : Theme.ACCENT);
                txtC = Theme.ACCENT_TXT;
            } else {
                fillC = 0xFF243247;
                lineC = 0xFF3E5068;
                txtC = 0xFFC5D3E6;
            }
            p.setStyle(Paint.Style.FILL);
            p.setShader(null);
            p.setAlpha(255);
            p.setColor(fillC);
            canvas.drawRoundRect(r, rh / 2f, rh / 2f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(focus ? dp(2f) : dp(1.1f));
            p.setColor(lineC);
            canvas.drawRoundRect(r, rh / 2f, rh / 2f, p);
            p.setStyle(Paint.Style.FILL);
            tp.setColor(txtC);
            canvas.drawText(lb, r.left + dp(11), r.centerY() - (fm.ascent + fm.descent) / 2f, tp);
            right = r.left - dp(8);
        }
        // 左侧一行：搜索态显示命中数；否则显示「预览 · 光标这集的片名」（= 上屏静帧预览 / 光标卡片，
        // 两者永远是同一集）；v2.00 不再在这里写正在播放的片名（那个由卡片上的「▶ 正在播放」徽标标出）
        String info;
        String plName = currentPlaylistName();
        if (filterQuery.length() > 0) {
            info = L.t("搜索「") + filterQuery + "」" + items.size() + "/" + allItems.size() + L.t(" · B 清除");
        } else if (focusedInfo() != null) {
            FocusInfo fi = focusedInfo();
            info = L.t("预览") + " · " + fi.title;
        } else if (nowTitle != null && nowTitle.length() > 0) {
            info = "▶ " + nowTitle;
        } else if (resumeLabel != null && resumeLabel.length() > 0) {
            info = L.t("上次看到 ") + resumeLabel;
        } else if (!plName.isEmpty()) {
            info = plName + " · " + items.size() + L.t(" 集");
        } else {
            info = "";
        }
        if (!info.isEmpty() && right - gx0 > dp(46)) {
            tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tp.setTextSize(dp(11));
            tp.setColor(Theme.TXT_SUB);
            canvas.drawText(ellipsize(info, right - gx0 - dp(10)), gx0 + dp(2),
                    top + rh / 2f - (tp.getFontMetrics().ascent + tp.getFontMetrics().descent) / 2f, tp);
        }
    }

    private String freeSpaceLine() {
        long now = android.os.SystemClock.uptimeMillis();
        if (spaceAt != 0 && now - spaceAt < 8000) return spaceLine;
        spaceAt = now;
        try {
            String p = null;
            for (Playlist pl : playlists) {
                if (pl.kind == 0 && pl.path != null && !pl.path.isEmpty()) {
                    p = pl.path;
                    break;
                }
            }
            File f = p != null ? new File(p) : android.os.Environment.getExternalStorageDirectory();
            android.os.StatFs sf = new android.os.StatFs(f.getAbsolutePath());
            long av = sf.getAvailableBytes(), tot = sf.getTotalBytes();
            if (tot > 0) spaceLine = L.t("存储可用 ") + gbText(av) + " / " + gbText(tot);
            else spaceLine = "";
        } catch (Throwable t) {
            spaceLine = "";
        }
        return spaceLine;
    }

    private static String gbText(long bytes) {
        double g = bytes / 1073741824.0;
        if (g >= 100) return String.format(java.util.Locale.US, "%.0fGB", g);
        if (g >= 10) return String.format(java.util.Locale.US, "%.0fGB", g);
        if (g >= 1) return String.format(java.util.Locale.US, "%.1fGB", g);
        return String.format(java.util.Locale.US, "%.0fMB", bytes / 1048576.0);
    }

    /* ---------- 内容区（右栏） ---------- */

    private void drawGrid(Canvas canvas, int w, int h) {
        float gx0 = gridLeft(), gx1 = gridRight(w);
        float gy0 = contentTop(), gy1 = gridBottom(h);

        if (railFocus >= playlists.size()) {
            drawCenterHint(canvas, gx0, gx1, gy0, gy1,
                    L.t("添加文件夹片单"),
                    L.t("选一个文件夹就多一张片单"),
                    L.t("里面的视频（含子文件夹）自动同步，不用一集一集加"),
                    Theme.ACCENT_TXT);
            return;
        }
        if (loading) {
            drawCenterHint(canvas, gx0, gx1, gy0, gy1,
                    L.t("正在扫描…"),
                    loadingText,
                    L.t("视频多的时候稍等几秒"),
                    Theme.TXT_SUB);
            return;
        }
        if (items.isEmpty()) {
            if (filterQuery.length() > 0 && !allItems.isEmpty()) {
                drawCenterHint(canvas, gx0, gx1, gy0, gy1,
                        L.t("没有匹配「") + filterQuery + L.t("」的集"),
                        L.t("按 B 清除搜索，回来看全部 ") + allItems.size() + L.t(" 集"),
                        L.t("支持片名原文 / 拼音全拼 / 首字母（如 aqjz → 安全警长）"),
                        Theme.ACCENT_TXT);
                return;
            }
            String path = currentPlaylistPath();
            if (path == null || path.isEmpty()) path = L.t("（还没设置文件夹）");
            if (kidMode) {
                drawCenterHint(canvas, gx0, gx1, gy0, gy1,
                        L.t("还没有动画片"),
                        L.t("请家长把视频放进这个文件夹："),
                        path + L.t("  ·  放好后回到这里会自动出现"),
                        Theme.ACCENT_TXT);
            } else {
                drawCenterHint(canvas, gx0, gx1, gy0, gy1,
                        L.t("这张片单还是空的"),
                        path,
                        L.t("← 回片单匣换个片单 · 放视频进文件夹会自动同步"),
                        Theme.ACCENT_TXT);
            }
            return;
        }

        canvas.save();
        canvas.clipRect(gx0 - dp(4), gy0 - dp(2), gx1 + dp(4), gy1 + dp(2));
        int first = Math.max(0, (int) (scrollY / (cardH(w) + gapY())) - 1);
        int last = Math.min(totalRows() - 1,
                (int) ((scrollY + gridH(h)) / (cardH(w) + gapY())) + 1);
        for (int row = first; row <= last; row++) {
            for (int col = 0; col < cols; col++) {
                int idx = row * cols + col;
                if (idx >= items.size()) break;
                float x0 = gx0 + col * (colW(w) + gapX());
                float y0 = gy0 + row * (cardH(w) + gapY()) - scrollY;
                drawCard(canvas, idx, x0, y0, w);
            }
        }
        canvas.restore();

        // 滚动条：内容多时右侧一根细条
        float totalH = totalRows() * cardH(w) + Math.max(0, totalRows() - 1) * gapY();
        if (totalH > gridH(h) + dp(2)) {
            float trackH = gridH(h) - dp(8);
            float thumbH2 = Math.max(dp(24), trackH * gridH(h) / totalH);
            float maxS = maxScroll(w);
            float ty = gy0 + dp(4) + (maxS <= 0 ? 0 : (trackH - thumbH2) * (scrollY / maxS));
            r2.set(gx1 + dp(4), ty, gx1 + dp(7), ty + thumbH2);
            p.setColor(0x66A9C6EA);
            canvas.drawRoundRect(r2, dp(1.5f), dp(1.5f), p);
        }

        // 内容不足一屏：网格下方空位补一张片单概览卡（v1.87）
        if (ribbonVisible() && scrollY <= 0.5f) {
            float ovTop = gy0 + totalH + dp(10);
            if (gy1 - ovTop > dp(70)) drawOverviewCard(canvas, gx0, gx1, ovTop, gy1 - dp(4));
        }
    }

    /** 网格不足一屏时，在空白处补一张「本片单概览」卡：片单名 / 来源路径 · 集数 / 快捷键提示（v1.87）。 */
    private void drawOverviewCard(Canvas canvas, float x0, float x1, float top, float bottom) {
        r.set(x0, top, x1, bottom);
        p.setShader(null);
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x12FFFFFF);
        canvas.drawRoundRect(r, dp(12), dp(12), p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.1f));
        p.setColor(0x2A8FB8E8);
        canvas.drawRoundRect(r, dp(12), dp(12), p);
        p.setStyle(Paint.Style.FILL);
        // 左侧强调条
        p.setColor(Theme.ACCENT);
        canvas.drawRoundRect(x0 + dp(13), top + dp(14), x0 + dp(17), top + dp(32), dp(2), dp(2), p);

        String name = currentPlaylistName();
        if (name.isEmpty()) name = L.t("当前片单");
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(12.5f));
        tp.setColor(Theme.TXT);
        canvas.drawText(ellipsize(name, (x1 - x0) - dp(110)), x0 + dp(26), top + dp(25), tp);

        String src;
        int n = playlists.size();
        Playlist pl = railFocus < n ? playlists.get(railFocus) : null;
        if (pl != null && pl.kind == 0 && pl.path != null && !pl.path.isEmpty()) {
            src = L.t("文件夹片单 · ") + pl.path;
        } else {
            src = L.t("手动片单 · 本片单 ") + items.size() + L.t(" 集");
        }
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(10.5f));
        tp.setColor(Theme.TXT_DIM);
        canvas.drawText(ellipsize(src, (x1 - x0) - dp(40)), x0 + dp(26), top + dp(45), tp);

        // 右侧集数
        String cnt = filterQuery.length() > 0
                ? items.size() + " / " + allItems.size() + L.t(" 集")
                : items.size() + L.t(" 集");
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(16));
        float cw2 = tp.measureText(cnt);
        tp.setColor(Theme.ACCENT_TXT);
        canvas.drawText(cnt, x1 - dp(16) - cw2, top + dp(29), tp);

        // 底部快捷提示
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(10.5f));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(L.t("A 播放 · R2 随机一集 · L2 名称排序 · X 片单菜单"),
                x0 + dp(26), bottom - dp(12), tp);
    }

    private void drawCenterHint(Canvas canvas, float x0, float x1, float y0, float y1,
                                String title, String l1, String l2, int lineColor) {
        float cx = (x0 + x1) / 2f;
        float cy = (y0 + y1) / 2f - dp(8);
        p.setColor(0xFF2B3E58);
        canvas.drawCircle(cx, cy - dp(34), dp(34), p);
        p.setColor(0xFF3C587C);
        canvas.drawCircle(cx, cy - dp(34), dp(26), p);
        p.setColor(Theme.ACCENT_TXT);
        Path tri = new Path();
        tri.moveTo(cx - dp(7), cy - dp(46));
        tri.lineTo(cx + dp(12), cy - dp(34));
        tri.lineTo(cx - dp(7), cy - dp(22));
        tri.close();
        canvas.drawPath(tri, p);

        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextSize(dp(20));
        tp.setColor(Theme.TXT);
        tp.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(title, cx, cy + dp(18), tp);

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12.5f));
        tp.setColor(Theme.TXT_SUB);
        canvas.drawText(ellipsize(l1, x1 - x0 - dp(20)), cx, cy + dp(42), tp);
        tp.setTextSize(dp(11.5f));
        tp.setColor(lineColor);
        canvas.drawText(ellipsize(l2, x1 - x0 - dp(20)), cx, cy + dp(63), tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private void drawCard(Canvas canvas, int idx, float x0, float y0, int w) {
        Item it = items.get(idx);
        boolean sel = area == AREA_GRID && idx == gridFocus;
        // v2.00：正在播放只看「路径」，不再把光标卡当成正在播放
        boolean now = nowPath != null && !nowPath.isEmpty() && nowPath.equals(it.file.getAbsolutePath());
        float cw = colW(w), th = thumbH(w), ch = cardH(w);
        float lift = sel ? -dp(2) : 0f;
        float top = y0 + lift;
        float rad = dp(12);

        if (sel) {
            r.set(x0 + dp(2), top + dp(4), x0 + cw - dp(2), top + ch + dp(4));
            p.setColor(0x55060B12);
            canvas.drawRoundRect(r, rad, rad, p);
        }

        r.set(x0, top, x0 + cw, top + ch);
        clip.reset();
        clip.addRoundRect(r, rad, rad, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);

        // 封面区
        r2.set(x0, top, x0 + cw, top + th);
        if (it.thumb != null && !it.thumb.isRecycled()) {
            if (!sel) p.setColorFilter(DIM_FILTER);
            drawCenterCrop(canvas, it.thumb, r2);
            p.setColorFilter(null);
            p.setShader(new LinearGradient(0, top + th * 0.55f, 0, top + th,
                    0x00000000, 0x66060B12, Shader.TileMode.CLAMP));
            canvas.drawRect(r2, p);
            p.setShader(null);
        } else {
            int pi = (it.name.hashCode() & 0x7fffffff) % PALETTE.length;
            int base = PALETTE[pi][0], accent = PALETTE[pi][1];
            p.setColor(base);
            canvas.drawRect(r2, p);
            p.setColor((accent & 0x00FFFFFF) | 0x33000000);
            canvas.drawCircle(x0 + cw * 0.86f, top + th * 0.18f, th * 0.55f, p);
            p.setColor((accent & 0x00FFFFFF) | 0x22000000);
            canvas.drawCircle(x0 + cw * 0.10f, top + th * 0.94f, th * 0.42f, p);
            p.setColor((accent & 0x00FFFFFF) | 0x33000000);
            canvas.drawCircle(x0 + cw / 2, top + th / 2, th * 0.30f, p);
            p.setColor(accent);
            Path tri = new Path();
            float cx = x0 + cw / 2, cy = top + th / 2;
            float s = th * 0.13f;
            tri.moveTo(cx - s * 0.75f, cy - s);
            tri.lineTo(cx + s * 1.05f, cy);
            tri.lineTo(cx - s * 0.75f, cy + s);
            tri.close();
            canvas.drawPath(tri, p);
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tp.setTextSize(dp(18));
            tp.setColor((accent & 0x00FFFFFF) | 0x55000000);
            String first = it.name.isEmpty() ? "" : it.name.substring(0, 1).toUpperCase();
            canvas.drawText(first, x0 + dp(9), top + dp(24), tp);
        }

        // 时长角标
        if (it.dur != null && !it.dur.isEmpty()) {
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(10.5f));
            tp.setColor(0xFFF4F8FF);
            float dw = tp.measureText(it.dur);
            float dh = dp(19);
            r2.set(x0 + cw - dw - dp(18), top + th - dh - dp(6),
                    x0 + cw - dp(6), top + th - dp(6));
            p.setColor(0xB3101622);
            canvas.drawRoundRect(r2, dh / 2, dh / 2, p);
            Paint.FontMetrics dfm = tp.getFontMetrics();
            canvas.drawText(it.dur, r2.left + dp(6),
                    r2.top + dh / 2 - (dfm.ascent + dfm.descent) / 2, tp);
        }

        // v1.98：已看标记（实际播完 ≥95% 才亮；拖到片尾不算）；没看完但看过一段 → 封面底边画进度细条
        if (it.watched) {
            String seenTxt = "✓ " + L.t("已看");
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(10.5f));
            float sw2 = tp.measureText(seenTxt) + dp(16);
            float sh2 = dp(19);
            r2.set(x0 + cw - sw2 - dp(6), top + dp(6), x0 + cw - dp(6), top + dp(6) + sh2);
            p.setColor(0xE6113B2B);
            canvas.drawRoundRect(r2, sh2 / 2, sh2 / 2, p);
            p.setColor(0xFF4ED08A);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.1f));
            canvas.drawRoundRect(r2, sh2 / 2, sh2 / 2, p);
            p.setStyle(Paint.Style.FILL);
            tp.setColor(0xFFB8F7D2);
            Paint.FontMetrics sfm = tp.getFontMetrics();
            canvas.drawText(seenTxt, r2.left + dp(8),
                    r2.top + sh2 / 2 - (sfm.ascent + sfm.descent) / 2, tp);
        } else if (it.playedMs > 3000 && it.durMs > 0) {
            float frac = Math.max(0f, Math.min(1f, (float) it.playedMs / (float) it.durMs));
            float ph = dp(3.2f);
            p.setColor(0xCC0B1118);
            canvas.drawRect(x0, top + th - ph, x0 + cw, top + th, p);
            p.setColor(0xFF56C7FF);
            canvas.drawRect(x0, top + th - ph, x0 + cw * frac, top + th, p);
        }

        // v2.00：正在播放徽标（只在真正在播的那张卡左上角，和光标蓝框分开）
        if (now) {
            String nowTxt = "▶ " + L.t("正在播放");
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tp.setTextSize(dp(10.5f));
            float nw2 = tp.measureText(nowTxt) + dp(16);
            float nh2 = dp(19);
            r2.set(x0 + dp(6), top + dp(6), x0 + dp(6) + nw2, top + dp(6) + nh2);
            p.setColor(0xE62B2412);
            canvas.drawRoundRect(r2, nh2 / 2, nh2 / 2, p);
            p.setColor(0xFFFFC857);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.1f));
            canvas.drawRoundRect(r2, nh2 / 2, nh2 / 2, p);
            p.setStyle(Paint.Style.FILL);
            tp.setColor(0xFFFFE2A6);
            Paint.FontMetrics nfm = tp.getFontMetrics();
            canvas.drawText(nowTxt, r2.left + dp(8),
                    r2.top + nh2 / 2 - (nfm.ascent + nfm.descent) / 2, tp);
        }

        // 标题条
        r2.set(x0, top + th, x0 + cw, top + ch);
        p.setColor(CARD_BAR);
        canvas.drawRect(r2, p);
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(sel ? 0xFFFFF2C8 : Theme.TXT);
        String title = ellipsize(it.name, cw - dp(16));
        Paint.FontMetrics tfm = tp.getFontMetrics();
        canvas.drawText(title, x0 + dp(8),
                top + th + dp(14) - (tfm.ascent + tfm.descent) / 2, tp);

        // v2.08：选中卡提亮一层，未选卡重压暗（72%）——就算封面原本很黑（比如黑底时钟画面），
        // 被框住的那张也一定是整屏最亮的；未选卡再亮也会被压成灰暗的次级。
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
        if (!sel) {
            p.setColor(0xC2121B28);
            canvas.drawRect(x0, top, x0 + cw, top + ch, p);
        } else {
            p.setColor(0x18FFFFFF);
            canvas.drawRect(x0, top, x0 + cw, top + ch, p);
        }

        canvas.restore();

        // 描边：只有光标（蓝框 + 轻微浮起）；v2.00 起不再在光标上画 ▶ 圆标（那个位置让人以为光标 = 正在播放）
        int focusCol = kidMode ? FOCUS_KID : Theme.ACCENT;
        if (sel) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(9));
            p.setColor((focusCol & 0x00FFFFFF) | 0x55000000);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStrokeWidth(dp(3.4f));
            p.setColor(focusCol);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        } else {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.2f));
            p.setColor(0x33FFFFFF);
            canvas.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        }
    }

    private void drawCenterCrop(Canvas canvas, Bitmap bmp, RectF dst) {
        if (bmp == null || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) return;
        float bw = bmp.getWidth(), bh = bmp.getHeight();
        float dw = dst.width(), dh = dst.height();
        float scale = Math.max(dw / bw, dh / bh);
        float sw = dw / scale, sh = dh / scale;
        float left = (bw - sw) / 2f, top = (bh - sh) / 2f;
        srcRect.set((int) left, (int) top, (int) (left + sw), (int) (top + sh));
        dstRect.set((int) dst.left, (int) dst.top, (int) dst.right, (int) dst.bottom);
        canvas.drawBitmap(bmp, srcRect, dstRect, p);
    }

    /* ---------- 底栏 / 页脚 ---------- */

    private void drawBar(Canvas canvas, int w, int h) {
        if (kidMode) {
            drawKidFooter(canvas, w, h);
            return;
        }
        float barTop = h - barH();
        p.setColor(0x660E1624);
        canvas.drawRect(0, barTop, w, h, p);
        p.setColor(0xFF2E4764);
        canvas.drawRect(0, barTop, w, barTop + dp(1), p);

        // 左：键帽 + 说明（多选态换一套）
        float x = dp(16);
        float cy = barTop + barH() / 2f;
        String[][] keys = selMode
                ? new String[][]{{"A", L.t("勾选")}, {"X", L.t("全选")}, {"Y", L.t("删除选中")}, {"B", L.t("完成")}}
                : new String[][]{{"A", L.t("播放")}, {"X", L.t("菜单/删除")}, {"Y", L.t("搜索")}, {"B", L.t("返回")}};
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(11.5f));
        for (int i = 0; i < keys.length; i++) {
            float kw = dp(20), kh = dp(20);
            r.set(x, cy - kh / 2, x + kw, cy + kh / 2);
            p.setColor(i == 0 ? 0xFF2A5C8F : 0xFF33465F);
            canvas.drawRoundRect(r, dp(5), dp(5), p);
            p.setColor(i == 0 ? Theme.ACCENT : 0xFF5C7191);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.1f));
            canvas.drawRoundRect(r, dp(5), dp(5), p);
            p.setStyle(Paint.Style.FILL);
            tp.setColor(i == 0 ? 0xFFFFFFFF : 0xFFD6E0EF);
            Paint.FontMetrics fm = tp.getFontMetrics();
            tp.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(keys[i][0], r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2, tp);
            tp.setTextAlign(Paint.Align.LEFT);
            x += kw + dp(5);
            tp.setTextSize(dp(11.5f));
            tp.setColor(i == 0 ? Theme.ACCENT_TXT : 0xFFB7C6DA);
            canvas.drawText(keys[i][1], x, r.centerY() - (fm.ascent + fm.descent) / 2, tp);
            x += tp.measureText(keys[i][1]) + dp(14);
        }

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(11));
        tp.setColor(0xFF8FA2BC);
        tp.setTextAlign(Paint.Align.RIGHT);
        String rightHint = selMode
                ? (L.t("已选 ") + selSet.size() + " / " + playlists.size() + L.t(" 张"))
                : L.t("← 回片单匣 · L1/R1 换片单 · R2 随机 · L2 排序");
        canvas.drawText(rightHint, w - dp(16), cy - (tp.getFontMetrics().ascent + tp.getFontMetrics().descent) / 2, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private void drawKidFooter(Canvas canvas, int w, int h) {
        float baseY = h - dp(10);
        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.TXT_DIM);
        canvas.drawText(L.t("共 ") + items.size() + L.t(" 部"), dp(16), baseY, tp);

        String setTxt = L.t("R2 家长设置");
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setTextSize(dp(11.5f));
        float tw = tp.measureText(setTxt);
        float bh = dp(24), bw = tw + dp(22);
        float footTop = h - dp(34);
        setRect.set(w - dp(16) - bw, footTop + dp(2), w - dp(16), footTop + dp(2) + bh);
        p.setColor(0x332D4663);
        canvas.drawRoundRect(setRect, bh / 2, bh / 2, p);
        p.setColor(0x664A7BB5);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1f));
        canvas.drawRoundRect(setRect, bh / 2, bh / 2, p);
        p.setStyle(Paint.Style.FILL);
        tp.setColor(Theme.ACCENT_TXT);
        Paint.FontMetrics fm = tp.getFontMetrics();
        canvas.drawText(setTxt, setRect.left + dp(11), setRect.top + bh / 2 - (fm.ascent + fm.descent) / 2, tp);

        tp.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tp.setTextSize(dp(12));
        tp.setColor(Theme.TXT_SUB);
        tp.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(nowBarVisible()
                ? L.t("A 播放 · ↑ 回播放台 · R2 家长设置")
                : L.t("方向键选片 · A 播放 · ← 回片单匣 · R2 家长设置"), w / 2f - dp(10), baseY, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private String ellipsize(String s, float maxW) {
        if (s == null) return "";
        if (tp.measureText(s) <= maxW) return s;
        return TextUtils.ellipsize(s, tp, Math.max(0, maxW), TextUtils.TruncateAt.END).toString();
    }

    /** 中间省略：优先保留末尾 3 个字，让「……第一季 / ……第二季」这种后缀差异能看见。 */
    private String ellipsizeMid(String s, float maxW) {
        if (s == null) return "";
        if (tp.measureText(s) <= maxW) return s;
        int n = s.length();
        for (int tail = Math.min(3, n - 1); tail >= 0; tail--) {
            String suffix = "…" + s.substring(n - tail);
            if (tp.measureText(suffix) > maxW) continue;
            int best = 0;
            for (int head = 1; head <= n - tail - 1; head++) {
                if (tp.measureText(s.substring(0, head) + suffix) <= maxW) best = head;
                else break;
            }
            if (best >= 1) return s.substring(0, best) + suffix;
        }
        return "…";
    }

    /** 卡片标题：把「系列名 第N集 副标题」里的系列名去掉，优先露出集数和副标题。 */
    public static String prettyEpisodeName(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        int best = -1;
        int i = 0;
        while ((i = stem.indexOf('第', i)) >= 0) {
            int j = i + 1;
            while (j < stem.length()) {
                char ch = stem.charAt(j);
                if (Character.isDigit(ch) || "零一二三四五六七八九十百千两".indexOf(ch) >= 0) j++;
                else break;
            }
            if (j > i + 1 && j < stem.length() && stem.charAt(j) == '集') best = i;
            i++;
        }
        if (best > 0) {
            String tail = stem.substring(best).trim();
            if (tail.length() > 0) return tail;
        }
        return name;
    }

    /* ---------- 后台抽帧 + 时长（和儿童卡片墙同一套缓存） ---------- */

    private static String cacheKey(File f) {
        return f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length();
    }

    private void loadThumbs() {
        final int gen = ++loadGen;
        final List<Item> snapshot = new ArrayList<Item>(allItems);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                int w = getWidth();
                int tw = w > 0 ? (int) (colW(w) * 1.5f) : 300;
                int th = w > 0 ? (int) (thumbH(w) * 1.5f) : 170;
                int batch = Math.min(snapshot.size(), 60);
                for (int i = 0; i < batch; i++) {
                    if (gen != loadGen) return;
                    final Item it = snapshot.get(i);
                    String key = cacheKey(it.file);
                    Thumb td;
                    synchronized (CACHE) {
                        td = CACHE.get(key);
                    }
                    if (td == null) {
                        td = extract(it.file, tw, th);
                        synchronized (CACHE) {
                            CACHE.put(key, td);
                        }
                    }
                    final Thumb ftd = td;
                    final int idx = i;
                    post(new Runnable() {
                        @Override
                        public void run() {
                            if (gen != loadGen) return;
                            it.thumb = ftd.bmp;
                            it.dur = ftd.dur;
                            invalidate();
                            if (gridFocus >= 0 && gridFocus < items.size()
                                    && items.get(gridFocus).file.equals(it.file)) {
                                notifyFocus();
                            }
                        }
                    });
                }
            }
        }, "ShelfThumbLoader");
        t.setDaemon(true);
        t.start();
    }

    private static Thumb extract(File f, int tw, int th) {
        Thumb td = new Thumb();
        MediaMetadataRetriever mm = new MediaMetadataRetriever();
        try {
            mm.setDataSource(f.getAbsolutePath());
            String d = mm.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) {
                try {
                    long ms = Long.parseLong(d);
                    long s = ms / 1000;
                    td.dur = String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60);
                } catch (Throwable ignored) {
                }
            }
            Bitmap b = null;
            try {
                if (Build.VERSION.SDK_INT >= 27) {
                    b = mm.getScaledFrameAtTime(1_500_000L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th);
                }
            } catch (Throwable ignored) {
            }
            if (b == null) {
                try {
                    b = mm.getFrameAtTime(1_500_000L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                } catch (Throwable ignored) {
                }
            }
            td.bmp = b;
        } catch (Throwable ignored) {
        } finally {
            try {
                mm.release();
            } catch (Throwable ignored) {
            }
        }
        return td;
    }
}
