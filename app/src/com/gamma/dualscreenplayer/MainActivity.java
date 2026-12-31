package com.gamma.dualscreenplayer;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 上屏（1920x1080）：只负责「看」。
 * 下屏是操作区：我的列表 / 文件夹浏览 / 单个片单 / 播放控制台。
 *
 * 播放和浏览是解耦的：上屏在播的时候，下屏可以随便翻列表选片，不会打断当前播放；
 * 只有真的点了另一个视频才切过去。
 */
public class MainActivity extends Activity
        implements ListScreen.Listener, ControlView.Listener, PlayerController.Callback,
        SecondPlayer.Callback, DualView.Listener, HelpView.Listener, SceneView.Listener {

    private static final String EXTRA_ON_TOP = "on_top";

    /**
     * 界面偏好单独一个文件。
     *
     * 以前这些键和片单挤在同一个 "library" 里，而 {@link Library#write} 每次保存片单都会
     * editor.clear() 一下（为了删掉多余的 nN/pN）—— 顺手把 dir_sort、help_seen 也清掉了：
     * 排序设置永远存不住，说明页也会每次都被当成「第一次」。分开存才干净。
     */
    private static final String PREF_UI = "ui_state";

    private static final int PAGE_SCENE = 3;  // 首页场景层（普通观看 / 儿童守护）——真正的返回栈底
    private static final int PAGE_HOME = 0;   // 我的列表
    private static final int PAGE_DIR = 1;    // 文件夹浏览
    private static final int PAGE_LIST = 2;   // 某个片单里的视频
    private static final int PAGE_KID = 4;    // 儿童模式首页：儿童文件夹的动画卡片墙
    private static final int PAGE_KIDPICK = 5; // 选儿童文件夹（目录选择页）
    private static final int PAGE_KIDLISTS = 6; // 儿童片单管理（多个文件夹片单：添加 / 改名 / 移除）

    /** 虚拟的「选存储」页：current 设成它时，目录列表 = 内部存储 + TF 卡 两个卷。 */
    private static final String STORAGE_VIRTUAL_ROOT = "/storage";

    private static final String[] VIDEO_EXT = {
            ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm", ".ts", ".m4v", ".mpg", ".mpeg", ".rmvb", ".3gp"
    };

    private boolean relocating;   // 正在把自己从下屏搬回上屏
    /** v2.01：搬屏重开自己时的防抖（系统硬把界面丢回下屏时别无限重开）。 */
    private static long lastRelocateAt;
    private static int relocateTries;

    private FrameLayout container;
    private LinearLayout idle;
    private DiscView discView;
    private TextView idlePath;
    private TextView idleStat;
    private TextView idleSel;
    /** 上屏四态舞台（v1.80）：时钟看板 / 浏览静帧预览 / 视频+信息条 / 儿童休息与时间锁。 */
    private StageView stageView;

    // 下屏状态
    private int page = PAGE_HOME;    // v2.03：启动直接进片单首页（大界面）；儿童模式启动时仍覆盖为 PAGE_KID
    private boolean showCtl;          // 下屏是否显示控制台（仅播放时有效）
    private boolean editing;          // 片单编辑态（行内出现 ↑ ↓ ✕）
    private boolean adding;           // 文件夹浏览的「追加到片单」态
    private Library.Item addTarget;
    private SceneView sceneView;
    private ListScreen screen;
    private ControlView controls;
    private final List<ListScreen.Row> rows = new ArrayList<ListScreen.Row>();
    private int selectedPos;
    private int dirSort = Sort.BY_NAME_ASC;   // 文件夹浏览的排序方式（全局）

    // 删除撤销
    private final List<String> undoPaths = new ArrayList<String>();
    private final List<Integer> undoIndex = new ArrayList<Integer>();
    /** 每次删除操作（单条=1、批量=N）压一个数字，撤销时按批恢复，不用点 N 次。 */
    private final List<Integer> undoBatches = new ArrayList<Integer>();

    /* ---- 批量多选：首页选片单、片单里选集数。selSet 里存的是「当前页面的行下标」。 ---- */
    private boolean selMode;
    private final java.util.TreeSet<Integer> selSet = new java.util.TreeSet<Integer>();

    // 数据
    private List<Library.Item> lists = new ArrayList<Library.Item>();
    private Library.Item curList;
    private File current;
    private final List<File> entries = new ArrayList<File>();

    private PlayerController player;
    private boolean playing;

    /* ---- 双源模式 ---- */
    private SecondPlayer second;       // 下屏 B 播放器
    private DualView dualView;         // 下屏双源面板
    private boolean dualMode;          // 是否处于双源模式
    private List<String> dualList;     // B 的片单（进入时定，退出时释放）
    private boolean pendingEnterDual;  // 调试入口：A 起播后自动进双源
    /** 调试入口：--es b_path '<绝对路径>' 指定下屏 B 先播哪个（跳过选片） */
    /** 调试入口：--es b_path '<绝对路径>' 指定下屏 B 先播哪个（跳过选片） */

    /* v1.81：不再记「上次下屏那部」—— 双屏只有一个入口「双屏同放」，
       退出 / 停止双屏后状态一次清干净，下屏控制台不再残留「续上次 / 换一部」。 */
    /** 非空表示这次进双源时 B 因「两路 4K 解不了」被拦下，值是要给用户看的说明。 */
    private String dualBlockMsg;
    private String debugBPath;
    /** 媒体头信息缓存：path -> {w, h, isHevc}（探针只读文件头，几毫秒）。 */
    private final java.util.HashMap<String, int[]> probeCache = new java.util.HashMap<String, int[]>();

    /* ---- 下屏选片态（叠加在 dualView 之上，B 在底层继续播） ---- */
    private boolean bPickMode;         // 下屏是否显示选片列表
    /**
     * 选片是「从控制台点『≡ 换一部』」进来的（此时 B 一帧都还没播）。
     *
     * 这个状态下按返回 = 取消换片，回控制台；不能像「双源里按 X 换片」那样收面板留在 B 画面上。
     * 旧版没区分这两条路，控制台点「换一部」会直接把 B 拉起来播（还静音，听不出来），
     * 用户按返回看到的当然是「B 在播」而不是控制台。
     */
    private boolean pickFromCtl;
    private ListScreen pickScreen;     // 选片覆盖层
    private final List<ListScreen.Row> pickRows = new ArrayList<ListScreen.Row>();
    private int pickSel;
    private int pickSource;            // 0=当前片单 1=其他片单 2=本机目录
    private int pickListIdx = -1;      // 来源1：>=0 表示正在看某个片单的视频
    private File pickDir;              // 来源2：当前浏览目录

    private final Handler ui = new Handler(Looper.getMainLooper());


    /* v2.12：目录视频数的后台统计（修小雕 v2.11 卡死 / ANR）。
       v2.11 及以前 fillRows() 在主线程对每个子文件夹调 countVideos()（递归 File.listFiles）；
       小雕上点进 TF 卡根（Roms 目录 19645 项实测 21.7 秒、内部存储 RetroArch 39512 项 13.4 秒）
       主线程阻塞超过 5 秒 → 系统报 Input dispatching timed out 的 ANR 并把进程杀掉。
       现在：主线程只查缓存（cachedDirCount），没缓存先显示占位文字并丢给后台单线程统计，
       算完回主线程只改那一行的副标题（applyDirCount），不重建列表、不动选中。 */
    private final java.util.HashMap<String, Integer> dirCountCache = new java.util.HashMap<String, Integer>();
    private final java.util.HashSet<String> dirCountPending = new java.util.HashSet<String>();
    private java.util.concurrent.ExecutorService dirCountExec;

    private Integer peekDirCount(File dir) {
        if (dir == null) return null;
        synchronized (dirCountCache) {
            return dirCountCache.get(dir.getAbsolutePath());
        }
    }

    private void putDirCount(File dir, int n) {
        if (dir == null) return;
        synchronized (dirCountCache) {
            if (dirCountCache.size() > 4000) dirCountCache.clear();
            dirCountCache.put(dir.getAbsolutePath(), Integer.valueOf(n));
        }
    }

    /** 主线程用：命中缓存直接返回数量；没命中返回 -1 并把目录丢给后台统计（同一目录只排一次）。 */
    private int cachedDirCount(final File dir) {
        Integer c = peekDirCount(dir);
        if (c != null) return c.intValue();
        if (dir == null) return -1;
        final String key = dir.getAbsolutePath();
        synchronized (dirCountPending) {
            if (!dirCountPending.add(key)) return -1;
        }
        if (dirCountExec == null) {
            dirCountExec = java.util.concurrent.Executors.newSingleThreadExecutor(
                    new java.util.concurrent.ThreadFactory() {
                        public Thread newThread(Runnable r) {
                            Thread t = new Thread(r, "DirCount");
                            t.setDaemon(true);
                            return t;
                        }
                    });
        }
        dirCountExec.execute(new Runnable() {
            public void run() {
                int n = 0;
                try {
                    n = countVideos(dir, 1);
                } catch (Throwable ignored) {
                }
                final int fn = n;
                putDirCount(dir, fn);
                synchronized (dirCountPending) {
                    dirCountPending.remove(key);
                }
                ui.post(new Runnable() {
                    public void run() {
                        applyDirCount(key, fn);
                    }
                });
            }
        });
        return -1;
    }

    /** 后台统计完一个目录：只改当前列表里对应那一行的副标题并局部刷新。 */
    private void applyDirCount(String key, int n) {
        if (screen == null || rows == null || rows.isEmpty()) return;
        boolean changed = false;
        for (int i = 0; i < rows.size(); i++) {
            ListScreen.Row r = rows.get(i);
            if (r == null || r.tag == null) continue;
            String tp;
            if (r.tag instanceof File) tp = ((File) r.tag).getAbsolutePath();
            else if (r.tag instanceof String) tp = (String) r.tag;
            else continue;
            if (!key.equals(tp)) continue;
            String sub;
            if (page == PAGE_KIDLISTS) {
                sub = n + L.t(" 部视频 · 跟着文件夹自动更新");
            } else {
                sub = n > 0 ? n + L.t(" 个视频 ›") : L.t("文件夹 ›");
            }
            if (!sub.equals(r.sub)) {
                r.sub = sub;
                changed = true;
            }
            break;
        }
        if (changed) screen.refreshRows();
    }

    /* 上屏 MainActivity 和下屏 BottomActivity 都会把按键转给 handleKey()，
       同一次按下可能来两遍（方向键会跳两行）。用 80ms 窗口按 keyCode 去重。
       长按产生的重复事件（repeatCount>0）不参与去重，否则长按滚动会失灵。 */
    private int lastDownKey = -1;
    private long lastDownAt = 0;

    /** 有对话框（下屏 AlertDialog）开着时，按键必须交给对话框自己，别被全局按键逻辑吃掉。 */
    private boolean modalOpen;
    /** 下屏可视化选择菜单（ChoicePadView）开着：手柄 ↑↓ / A / B 独占。 */
    private boolean choicePadOpen;
    private ChoicePadView choicePad;
    /** 下屏覆盖层自己弹的改名/确认框：手柄 B 关掉、A 确认（避免按键穿透把底下页面退走）。 */
    private AlertDialog padDlg;
    private Runnable padDlgOk;
    /** 手柄 B 关覆盖层后系统还会补发一个 BACK（同一个 B 的副作用），短时间内吞掉它，别把底页一起退走。 */
    private long swallowBackAt;
    /** 4K 拦截弹窗（下屏）。它开着时按键由我们自己消化：手柄 A / B / 确认都直接关掉。 */
    private AlertDialog blockDlg;

    /* ---- 双源播放态的按键控制目标 ---- */
    /** 0 = 上屏 A，1 = 下屏 B。默认 B：全屏看的就是 B。X 键 / 点面板上的标签可切换。 */
    private int dualTarget = 1;
    /** 扳机轴兜底用：如果固件没把 L2/R2 报成按键，就走 AXIS_LTRIGGER/BRAKE。 */
    private long lastL2KeyAt, lastR2KeyAt;
    private boolean axisL2Down, axisR2Down;

    /** 主界面当前是否在前台（onResume~onPause）。判断「下屏丢了」时要用，别在后台误退出。 */
    private boolean resumed;

    /** 上屏左上角那块常显小条：双源时写「按键控：上屏 A / 下屏 B」。两块屏都能看见按键到底控谁。 */
    private TextView hudA;

    /* ---- 键位说明（下屏整页覆盖层） ---- */
    private boolean helpOpen;
    private HelpView helpView;
    /** 第一次打开应用时自动弹一次说明，之后只在用户点「说明」时出现。 */
    private boolean helpAutoPending;

    /* ---- 儿童守护模式（v1.74 重做：文件夹白名单 + 出口/设置才验密码 + 时间锁） ---- */
    /** 当前是否处于儿童模式（孩子只看儿童文件夹里的动画）。 */
    private boolean kidMode;
    /** PIN 键盘当前用途：1=设新密码 2=确认新密码 3=退出验证 4=休息解锁 5=进入家长设置 7=时间锁解锁。 */
    private int kidPinPurpose;
    /** PIN 键盘是不是正开着（下屏容器重建后 ensureKidOverlays 据此补回）。 */
    private boolean kidPinOpen;
    /** 设密码第一次输入暂存，用来和第二次比对。 */
    private String kidPinFirst;
    /** 设完/确认完密码后要做什么："setup_enter" 首次设置直接进儿童模式；"change_pin" 改密后回设置。 */
    private String kidPinAfter;
    /** 护眼计时：本次连续观看秒数（按秒累加，只在实际播放时走）。 */
    private int kidWatchSec;
    /** 休息层是否正在显示（用 BottomActivity 实例判断，这里只记「已触发」防止重复弹）。 */
    private boolean kidResting;
    /** 护眼暂停的是哪一路（解锁后只恢复这些，不误启动原本没播的那路）。 */
    private boolean restPausedA, restPausedB;

    /** 时间锁：0=未锁；1=今日时长用完；2=不在可看时段。 */
    private int kidLockReason;
    /** 时间锁触发时暂停的是哪一路（解锁后恢复）。 */
    private boolean kidLockPausedA, kidLockPausedB;
    /** 下屏匣子双栏操作台（普通模式我的列表 / 儿童模式首页共用）。 */
    private ShelfView shelf;
    /** 当前片单扫出来的节目（给孩子/用户播放时的队列）。 */
    private List<File> shelfEpisodes = new ArrayList<File>();
    private int shelfScanGen;
    private int shelfIndex;
    private int shelfSelectOnce = -1;
    private String shelfBuiltSig = "___";
    private String shelfLoadedKey = "";
    private long shelfLoadedAt;
    private boolean shelfAutoPlay;
    /** 家长设置覆盖层是否开着。 */
    private boolean kidSettingsOpen;
    private KidSettingsView kidSettingsView;
    /** 选文件夹之后去哪："setup" 首次设置 / "settings" 改文件夹。 */
    private String kidPickAfter;
    /** 首次设置时选好的文件夹，设完密码再提交。 */
    private String kidSetupDir;
    /** 首次设置第 3 步「时间计划」是否正开着（多一个开始入口、B=取消设置）。 */
    private boolean kidSetupPlan;
    /** 首次设置时两次输入一致的密码，点「开始儿童模式」才落盘。 */
    private String kidSetupPin;
    /** 「收进儿童文件夹」后台搬运中。 */
    private boolean kidIngestBusy;
    /** 「收进儿童文件夹」确认框（手柄 A=移动 / X=复制 / B=取消 在 handleKey 里直接处理）。 */
    private AlertDialog kidIngestDlg;
    private File kidIngestFile, kidIngestDir;

    /* ---- 亮度 / 音量（控制台里那排 −/+ 按钮直接调）---- */
    private android.media.AudioManager audioManager;
    private Toast volToast;   // v1.98：音量键调节时的轻提示（上一次先 cancel 避免排队）
    /* v1.99：离开 App 时把系统媒体音量还回去（「顶满」只是 App 前台期间的临时状态，
     * 不带去桌面 / 别的应用）。static：搬屏重开新实例时沿用同一份会话状态。 */
    private static int volBaseSys = -1;        // 进前台时（顶满前）的系统媒体音量档
    private static boolean volTouched;          // 本次前台期间是否动过音量（滑条 / 音量键）
    private static boolean volLeftRestored;     // 本次退后台已还原过（防 onStop / onDestroy 重复写）
    private static int volSetByUs = -1;         // v2.00：我们最后一次写入的系统媒体音量档（用来识别「控制中心 / 系统面板改过」）
    /** v1.96：副屏电量百分比定时刷新计数（watchTicker 每 5 秒刷一次）。 */
    private int battTick;
    /** 亮度百分比 5..100；-1 = 还没调过，跟随系统亮度（不覆盖）。这台机两屏在系统层绑定，改上屏窗口亮度即可同时控两屏。 */
    private int brightPct = -1;

    /** v1.88：播放倍速（0.5~2.0，跨集沿用、记住上次选择）。 */
    private float playSpeed = 1f;

    /* ---- v2.00：后台播放开关（默认关：退到后台自动暂停，回来接着放） ---- */
    private boolean bgPlay;
    /** 这次退后台是我们主动暂停的（onStart 回到前台时恢复播放）。 */
    private boolean pausedForBg;

    /* ---- v1.88：片单内搜索（中文片名 / 拼音全拼 / 拼音首字母） ---- */
    private boolean searchOpen;
    private SearchPadView searchView;
    private String listQuery = "";        // PAGE_LIST（旧列表页）的过滤词
    private String shelfQuery = "";       // 首页网格（匣子双栏）的过滤词（v1.88）
    private boolean searchHome;           // 屏幕键盘当前是给首页网格用，还是给旧列表页用


    /** 选片列表专用回调：和主片单的 ListScreen.Listener 彻底隔离，点选不会动到上屏 A。 */
    private final ListScreen.Listener pickListener = new ListScreen.Listener() {
        public void onBack() { pickGoBack(); }
        public void onAction(int which) {
            String[] t = pickTopActions();
            if (which < 0 || which >= t.length) return;
            if (L.t("⇄ 来源").equals(t[which])) pickSourceMenu();
            else if (L.t("✓ 完成").equals(t[which])) closePick();
        }
        public void onTool() {}
        public void onTool2() {}
            public void onPick(ListScreen.Row row) { pickChoose(row); }
        public void onLongPick(ListScreen.Row row) {}
        public void onRowAction(ListScreen.Row row, int which) {}
        public void onNowPlaying() { closePick(); }
    };

    public static MainActivity inst;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 从下屏的 Gamma 应用列表启动时，这个界面会被丢到下屏，上屏就黑了；
        // 发现不在主屏就换到主屏重开一次。
        if (b == null && relocateToTop()) return;
        Nano.claimBottom(getPackageName());
        // 下屏桌面的「空闲 30 秒自动休眠下屏」会把背光关掉（退出后黑屏但触摸还能用），设成永不
        Nano.disableBottomIdleSleep();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // v1.97：上屏也隐藏系统栏，视频/舞台真正铺满 1920x1080（原来底部被 55px 系统栏占着）
        Ui.hideSystemBars(this);

        container = new FrameLayout(this);
        container.setBackgroundColor(Theme.STAGE);
        stageView = new StageView(this);
        container.addView(stageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        buildHudA();

        setContentView(container);
        // v1.97：setContentView 装好 decor 后再隐藏一次（onCreate 里第一次调用时导航栏请求会被 decor 安装覆盖掉）
        Ui.hideSystemBars(this);
        inst = this;

        lists = Library.load(this);
        android.content.SharedPreferences uiPref = getSharedPreferences(PREF_UI, MODE_PRIVATE);
        dirSort = uiPref.getInt("dir_sort", Sort.BY_NAME_ASC);
        // 第一次装/升级到这一版：自动把说明翻一次，之后不再打扰
        helpAutoPending = uiPref.getInt("help_seen", 0) == 0;
        audioManager = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        // v1.98：上/下屏各一路 App 音量（0..100），所有机型统一；系统媒体音量在 App 前台顶满，
        // 机身音量键由 App 接管调「总音量」（见 onHardwareVolumeKey）
        // v1.99：顶满改到 onStart（onVolEnterForeground），退后台由 onStop 还回去
        // （onVolLeaveForeground），不再让「顶满」留在系统里带到桌面 / 别的应用
        AudioRouting.topPct = AudioRouting.clampPct(uiPref.getInt("vol_top", 100));
        AudioRouting.botPct = AudioRouting.clampPct(uiPref.getInt("vol_bot", 100));
        android.util.Log.i("DualPlayer", "app volume topPct=" + AudioRouting.topPct
                + " botPct=" + AudioRouting.botPct);
        brightPct = uiPref.getInt("brightness", -1);
        if (brightPct > 0) applyBrightness();   // 没调过就不覆盖，跟随系统亮度
        playSpeed = uiPref.getFloat("play_speed", 1f);
        if (playSpeed < 0.5f || playSpeed > 2.0f) playSpeed = 1f;
        bgPlay = uiPref.getBoolean("bg_play", false);   // v2.00：后台继续播放，默认关
        // 儿童模式跨进程重启保持：上次开着就继续开着（孩子关不掉，退出必须家长密码）
        kidMode = KidMode.enabled(this);
        // 自愈：儿童态开着却没有家长密码（旧测试遗留/数据不完整）→ 直接退出，绝不把孩子和家长锁在里面
        if (kidMode && !KidMode.configured(this)) {
            KidMode.setEnabled(this, false);
            kidMode = false;
        }
        kidWatchSec = KidMode.watchSec(this);
        // 儿童模式跨重启保持：上次开着就直接进儿童动画墙，不停在场景层（孩子不该看到模式切换入口）
        if (kidMode) page = PAGE_KID;
        ui.post(watchTicker);
        ensurePermission();
        handleViewIntent(getIntent());
    }

    /** 护眼 / 每日时长计时：每秒一次，只在实际播放时累加；顺带每秒复核时间锁。 */
    private final Runnable watchTicker = new Runnable() {
        @Override
        public void run() {
            // v1.96：副屏电量百分比每 5 秒刷一次
            if (++battTick >= 5) { battTick = 0; refreshBottomBattery(); }
            if (kidMode) {
                if (kidBlocking()) {
                    // v1.97 兜底：锁屏 / 休息期间如果任何一路还在出声（比如挂起前已 prepare 完成、
                    // 自动连播或外部路径又把它拉起来），这里每秒复核并立刻按住，绝不漏音。
                    boolean aRaw = player != null && player.isPlayingRaw();
                    boolean bRaw = second != null && second.isPlayingRaw();
                    if (aRaw || bRaw) {
                        if (player != null) player.setHold(true);
                        if (second != null) second.setHold(true);
                        if (aRaw) {
                            player.pause();
                            if (kidResting) restPausedA = true; else kidLockPausedA = true;
                        }
                        if (bRaw) {
                            second.pause();
                            if (kidResting) restPausedB = true; else kidLockPausedB = true;
                        }
                        android.util.Log.i("DualPlayer", "kid gate enforced silence A=" + aRaw + " B=" + bRaw
                                + " rest=" + kidResting + " lock=" + kidLockReason);
                    }
                }
                if (!kidResting && kidLockReason == 0 && isAnyPlaying()) {
                    kidWatchSec++;
                    KidMode.setWatchSec(MainActivity.this, kidWatchSec);
                    KidMode.addUsedSec(MainActivity.this, 1);
                    if (kidWatchSec >= KidMode.restAfterSec(MainActivity.this)) {
                        triggerRest();
                    }
                }
                if (!kidResting) evaluateKidLock();
                if (kidMode && page == PAGE_KID && shelf != null) {
                    // 时钟整分跳一次 + 剩余时长跟着走（顶部常显时钟与计划条）
                    int minute = KidMode.minuteOfDay(System.currentTimeMillis());
                    if (minute != kidClockMin) {
                        kidClockMin = minute;
                        shelf.setKidChip(kidLimitChip());
                        shelf.invalidate();
                    }
                }
            }
            ui.postDelayed(this, 1000);
        }
    };
    private int kidClockMin = -1;

    private boolean isAnyPlaying() {
        try {
            if (player != null && player.isPlaying()) return true;
        } catch (Throwable t) { }
        try {
            if (second != null && second.isPlaying()) return true;
        } catch (Throwable t) { }
        return false;
    }

    /* ---- 显示与音量：亮度（系统层两屏绑定，设上屏窗口即可同时控两屏）---- */
    private void applyBrightness() {
        if (brightPct <= 0) return;
        android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = brightPct / 100f;
        getWindow().setAttributes(lp);
        android.util.Log.i("DualPlayer", "brightness -> " + brightPct + "%");
    }

    /** 面板上显示的当前亮度：调过就用自己存的，没调过就折算系统亮度。 */
    private int currentBrightPct() {
        if (brightPct > 0) return brightPct;
        try {
            int sys = android.provider.Settings.System.getInt(getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(5, Math.min(100, Math.round(sys * 100f / 255f)));
        } catch (Throwable t) {
            return 50;
        }
    }

    /* ---- v2.00：音量模型（全部机型统一） ----
     *   · 系统 STREAM_MUSIC = 机身「总音量」：进 App（onStart）临时顶满；RP 控制中心 / 系统音量面板
     *     调它时两路一起变大变小，App 滑条 / 音量键操作不会再把系统总音量顶回去，退后台也不会
     *     把用户刚用控制中心调的总音量盖掉（volSetByUs 识别「是不是我们写进去的」）。
     *   · 上屏 A / 下屏 B 各一条 App 增益（0..100 响度%，平方曲线 → 线性幅度，低档才真的轻）：
     *     只乘在各自 MediaPlayer 的 setVolume 上，单独调那一路，和控制中心的总音量互不干扰。
     *   · 机身音量键被固件拦截，App 接管：20 档（每档 5%），同时把两路对齐到这一档；
     *     之后拖某条滑条（1% 步进）只微调那一路，再按音量键两路又收回同一档。
     *   · 退后台：后台播放关闭（默认）→ 暂停播放并还原系统媒体音量；开了后台播放 → 不停播、
     *     也不还原系统媒体音量（否则「退后台声音突然变小」）。 */

    /* ---- v1.99：进前台记基准并顶满；退后台按「你刚设的档位」还原（没调过就还原进 App 前的值） ----
     * v1.98 的做法是进 App / 拖滑条 / 音量键时把 STREAM_MUSIC 顶满后就不管了：用户在 App 里把音量调小，
     * 一退到桌面 / 别的应用，系统媒体音量仍是满格 →「到外面音量突然增大到最大」（群友实测反馈）。
     * 现在：
     *   · 进前台：记下当前系统媒体音量 volBaseSys（基准），再把系统顶满；volTouched 清零；
     *   · 前台内拖滑条 / 按音量键：volTouched = true（只是 App 内相对档位变化，系统仍顶满）；
     *   · 退后台：调过音量 → 把当前整体档位（上屏 A / 下屏 B / 两屏一起×0.6 / 静音=0）换算成系统档写回；
     *             没调过 → 原样写回进 App 前的基准档（开一下 App 不会把系统音量改掉）。
     * 再次进前台会把「上次写回的值」当作新基准，进出多次不会漂移。 */

    /** 进入前台：记录系统媒体音量基准（仅会话开始时），再把系统顶满。 */
    private void onVolEnterForeground() {
        if (audioManager == null) return;
        try {
            int max = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            if (max <= 0) return;
            int cur = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
            // 搬屏重开的新实例：沿用原会话的基准 / touched（旧实例 onStop 因 relocating 跳过还原）
            if (volBaseSys < 0 || volLeftRestored) {
                volBaseSys = Math.max(0, Math.min(max, cur));
                volTouched = false;
            } else if (volSetByUs >= 0 && cur != volSetByUs) {
                // v2.00：退后台 / 后台播放期间用户用 RP 控制中心或系统音量面板改过总音量 → 认它为新基准
                volBaseSys = Math.max(0, Math.min(max, cur));
                volTouched = false;
            }
            volLeftRestored = false;
            if (cur < max) {
                audioManager.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, max, 0);
                android.util.Log.i("DualPlayer", "vol enter: system " + cur + " -> " + max
                        + " (base=" + volBaseSys + ", pct " + AudioRouting.topPct + "/" + AudioRouting.botPct
                        + ", mode=" + AudioRouting.name() + ")");
            } else {
                android.util.Log.i("DualPlayer", "vol enter: system already " + max
                        + " (base=" + volBaseSys + ", pct " + AudioRouting.topPct + "/" + AudioRouting.botPct
                        + ", mode=" + AudioRouting.name() + ")");
            }
            volSetByUs = max;
        } catch (Throwable t) {
            android.util.Log.w("DualPlayer", "vol enter failed: " + t);
        }
    }

    /** App 内当前「整体音量」百分比（退后台写回系统媒体音量用）。 */
    private int volEffectivePct() {
        int a = AudioRouting.clampPct(AudioRouting.topPct);
        int b = AudioRouting.clampPct(AudioRouting.botPct);
        switch (AudioRouting.mode) {
            case AudioRouting.MODE_A: return a;
            case AudioRouting.MODE_B: return b;
            case AudioRouting.MODE_BOTH: return Math.round(Math.max(a, b) * 0.6f);
            case AudioRouting.MODE_MUTE: return 0;
            default: return Math.max(a, b);
        }
    }

    /** 离开前台：把系统媒体音量还原（调过音量按当前档位，没调过还原基准档）。 */
    private void onVolLeaveForeground(String why) {
        if (audioManager == null || volLeftRestored) return;
        volLeftRestored = true;
        try {
            int max = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            if (max <= 0) return;
            int cur = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
            if (volSetByUs >= 0 && cur != volSetByUs) {
                // v2.00：前台期间用户用 RP 控制中心 / 系统音量面板改过总音量（两路一起变小或变大）→
                // 以用户改的为准，不再按 App 档位把它盖回去
                volBaseSys = Math.max(0, Math.min(max, cur));
                volSetByUs = cur;
                volTouched = false;
                android.util.Log.i("DualPlayer", "vol leave(" + why + "): external master " + cur + " kept"
                        + " (base=" + volBaseSys + ")");
                return;
            }
            int want;
            if (volTouched) {
                want = Math.round(max * volEffectivePct() / 100f);
            } else if (volBaseSys >= 0) {
                want = volBaseSys;
            } else {
                return;
            }
            want = Math.max(0, Math.min(max, want));
            if (cur != want) audioManager.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, want, 0);
            volSetByUs = want;
            android.util.Log.i("DualPlayer", "vol leave(" + why + "): system " + cur + " -> " + want
                    + " (touched=" + volTouched + ", eff=" + volEffectivePct() + "%, top=" + AudioRouting.topPct
                    + ", bot=" + AudioRouting.botPct + ", mode=" + AudioRouting.name() + ")");
        } catch (Throwable t) {
            android.util.Log.w("DualPlayer", "vol leave failed: " + t);
        }
    }

    private int volumeTopPct() {
        return AudioRouting.clampPct(AudioRouting.topPct);
    }

    private int volumeBotPct() {
        return AudioRouting.clampPct(AudioRouting.botPct);
    }

    /** side: 0=上屏 A，1=下屏 B。只改对应一路的 App 音量，实时生效并记住。 */
    private void setScreenVolumePct(int side, int pct) {
        pct = AudioRouting.clampPct(pct);
        volTouched = true;   // v1.99：退后台时按当前档位写回系统媒体音量
        // v2.00：拖滑条不再把系统总音量顶回去 —— 只剩 onStart 顶一次；控制中心 / 系统面板
        // 把总音量调小后，这里只改这一路 App 增益，两者互不覆盖（总音量 × App 增益 = 更细的档位）
        if (side == 0) AudioRouting.topPct = pct;
        else AudioRouting.botPct = pct;
        AudioRouting.apply();
        saveVolPrefs();
        android.util.Log.i("DualPlayer", "screen volume " + (side == 0 ? "top" : "bot")
                + " -> " + pct + "% (A=" + AudioRouting.topPct + ", B=" + AudioRouting.botPct + ")");
    }

    private void saveVolPrefs() {
        getSharedPreferences(PREF_UI, MODE_PRIVATE).edit()
                .putInt("vol_top", AudioRouting.topPct)
                .putInt("vol_bot", AudioRouting.botPct).apply();
    }

    /**
     * v1.98：机身音量键由 App 接管调「总音量」。
     * 小雕 / 大雕这类 Retroid 双屏固件会把音量键拦下来发 dual_screen_action.volume.key.event 广播给
     * 双屏助手，并不会改 STREAM_MUSIC —— 把音量键交给系统等于没反应（v1.97 的 bug）。
     * 现在按一下 = 总音量 ±1 档（按系统媒体音量档数换算成百分比），并把上/下屏两条滑条一起对齐到这一档
     * （以音量键为准）；之后再用手指拖某一条滑条，只单独微调那一路，再按音量键两路又收回同一档。
     */
    public void onHardwareVolumeKey(int dir) {
        if (dir == 0) return;
        volTouched = true;   // v1.99：退后台时按当前档位写回系统媒体音量
        // v1.99：全部静音时按「音量 +」先退出静音（否则只改 pct、模式仍是静音 → 按了没声音）
        if (dir > 0 && AudioRouting.mode == AudioRouting.MODE_MUTE) AudioRouting.unmute();
        // v2.00：20 档（每档 5%，两路一起对齐）；配合平方音量曲线，低档更轻、档间更细
        int step = 5;
        int base;
        if (AudioRouting.mode == AudioRouting.MODE_B) base = AudioRouting.botPct;
        else if (AudioRouting.mode == AudioRouting.MODE_BOTH)
            base = Math.max(AudioRouting.topPct, AudioRouting.botPct);
        else base = AudioRouting.topPct;
        base = AudioRouting.clampPct(base);
        int next = Math.max(0, Math.min(100, base + dir * step));
        AudioRouting.topPct = next;
        AudioRouting.botPct = next;
        AudioRouting.apply();
        saveVolPrefs();
        refreshGadget();
        showVolumeToast(next);
        android.util.Log.i("DualPlayer", "volkey " + (dir > 0 ? "+" : "-") + " base=" + base
                + " -> " + next + "% (top=bot=" + next + ", mode=" + AudioRouting.name() + ")");
    }

    /** 音量键反馈：只在主屏弹一条短暂提示，不排队（连按直接替换）。 */
    private void showVolumeToast(int pct) {
        try {
            if (volToast != null) volToast.cancel();
            String txt = pct <= 0 ? L.t("已静音") : L.t("音量 ") + pct + "%";
            volToast = Toast.makeText(this, txt, Toast.LENGTH_SHORT);
            volToast.show();
        } catch (Throwable ignored) {
        }
    }


    /**
     * 把自己搬回上屏（display 0）。从下屏启动时系统会把 Activity 放到下屏，必须纠正。
     *
     * v2.01 修「从下屏桌面/应用列表启动后卡死在 display 2」：
     * 旧做法是带着 EXTRA_ON_TOP + NEW_TASK|MULTIPLE_TASK 再 startActivity 一次；结果系统把这次启动
     * 并回了同一个任务（LAUNCH_SINGLE_TOP），落点仍是下屏，还把 on_top 写进了任务 Intent。
     * 此后这个实例的 relocateToTop() 一看到 on_top 就直接放弃 → 主界面永远留在 display 2：
     * 下屏被主界面占着，BottomActivity 每次被拉起到同一块屏 → 主界面 onStop 又把它 stop 掉 →
     * 无限循环（logcat 里 BottomActivity 每 2.2 秒 START 一次，SurfaceFlinger 刷 Out of order buffers）。
     * 新做法：先把错误屏上的任务整块摘掉（finishAndRemoveTask），隔一小会儿从 app 上下文重建一个
     * 干净任务并显式 launchDisplayId=0；on_top 不再作为「已在上屏」的判据（只认实际 getDisplay()）。
     */
    private boolean relocateToTop() {
        android.view.Display d = getDisplay();
        if (d == null || d.getDisplayId() == android.view.Display.DEFAULT_DISPLAY) return false;
        if (relocating) return false;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastRelocateAt < 4000) {
            if (++relocateTries > 3) {
                android.util.Log.w("DualPlayer", "relocate give up: still on display " + d.getDisplayId()
                        + " after " + relocateTries + " tries");
                return false;
            }
        } else {
            relocateTries = 1;
        }
        lastRelocateAt = now;
        relocating = true;
        final int fromDisp = d.getDisplayId();
        final Intent i = new Intent(getIntent());
        i.setClass(this, MainActivity.class);
        i.removeExtra(EXTRA_ON_TOP);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        final android.os.Bundle opts = android.app.ActivityOptions.makeBasic()
                .setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle();
        final android.content.Context app = getApplicationContext();
        try {
            finishAndRemoveTask();   // 先摘掉下屏上的任务，否则新启动还会被并回这里
        } catch (Throwable t) {
            finish();
        }
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    app.startActivity(i, opts);
                    android.util.Log.i("DualPlayer", "relocated to display 0 (was " + fromDisp + ")");
                } catch (Throwable t) {
                    android.util.Log.w("DualPlayer", "relocate failed: " + t);
                }
            }
        }, 250);
        return true;
    }

    /** 上屏待机页。 */
    /**
     * 上屏左上角的「按键控：X」常显小条。
     *
     * 用户的困惑是「A 屏 B 屏到底谁动」：下屏有胶囊，上屏什么都没有，两块屏信息不对称，
     * 连着操作几次就分不清了。现在两边写同一句话、同一个颜色（蓝 = 上屏 A，绿 = 下屏 B）。
     */
    private void buildHudA() {
        hudA = new TextView(this);
        hudA.setTextSize(13);
        hudA.setSingleLine(true);
        hudA.setPadding(dp(11), dp(6), dp(11), dp(6));
        hudA.setBackground(Ui.press(Theme.HUD_BG, dp(18)));
        hudA.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        lp.setMargins(dp(16), dp(14), 0, 0);
        container.addView(hudA, lp);
    }

    /**
     * 上屏小条：只在「需要知道」的那一两秒出现，然后自己淡出——不再常显。
     *
     * 常显的问题是占着画面又没信息量（大部分时候你本来就知道自己在控哪块屏），
     * 用户原话「一直显示就很搞笑」。真正需要它的时刻只有两种：
     *   ① 刚切换作用屏（R3 / 点胶囊）；② 刚按了 ⏮⏭ / ±10s / 播放暂停（回执）。
     * 所以改成事件驱动：说一句，2 秒内淡出，画面回到干净状态。
     */
    private void hudFlash(String text, boolean isB, long ms) {
        if (hudA == null) return;
        if (!dualMode) { hideHudA(); return; }
        hudA.removeCallbacks(hudHide);
        hudA.animate().cancel();
        hudA.setAlpha(1f);
        hudA.setScaleX(1f);
        hudA.setScaleY(1f);
        hudA.setText(text);
        hudA.setTextColor(isB ? Theme.GREEN_LT2 : Theme.ACCENT_BANNER);
        hudA.setBackground(Ui.press(Theme.HUD_BG, isB ? Theme.GREEN : Theme.BLUE, dp(2), dp(18)));
        hudA.setVisibility(View.VISIBLE);
        if (hudA.getParent() == container) container.bringChildToFront(hudA);
        hudA.postDelayed(hudHide, ms);
    }

    private final Runnable hudHide = new Runnable() {
        public void run() {
            if (hudA == null) return;
            hudA.animate().cancel();
            hudA.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
                public void run() {
                    if (hudA != null) {
                        hudA.setVisibility(View.GONE);
                        hudA.setAlpha(1f);
                    }
                }
            }).start();
        }
    };

    private void hideHudA() {
        if (hudA == null) return;
        hudA.removeCallbacks(hudHide);
        hudA.animate().cancel();
        hudA.setAlpha(1f);
        hudA.setVisibility(View.GONE);
    }

    private void buildIdle() {
        idle = new LinearLayout(this);
        idle.setOrientation(LinearLayout.VERTICAL);
        idle.setGravity(Gravity.CENTER);
        idle.setBackgroundColor(Theme.STAGE);

        // 放映台：左碟片 + 右预演信息卡（上下两屏职责：上屏只展示，不接光标）
        int minPx = Math.min(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels);
        int discSize = (int) (minPx * 0.58f);
        int cardW = (int) (minPx * 0.52f);

        LinearLayout stage = new LinearLayout(this);
        stage.setOrientation(LinearLayout.HORIZONTAL);
        stage.setGravity(Gravity.CENTER_VERTICAL);

        // 自转影碟（代码画，零解码零卡顿），下屏选中项变化时换色换标签
        discView = new DiscView(this);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(discSize, discSize);
        dLp.rightMargin = dp(26);
        stage.addView(discView, dLp);

        // 右侧预演信息卡
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(26), dp(22), dp(26), dp(22));
        card.setBackground(Ui.round(Theme.CARD, Theme.LINE, dp(1), dp(24)));
        card.setLayoutParams(new LinearLayout.LayoutParams(cardW,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView en = new TextView(this);
        en.setText(L.t("双 览 · L A Y E R V I E W"));
        en.setTextColor(Theme.TXT_DIM);
        en.setTextSize(12);
        card.addView(en, wrap());

        idlePath = new TextView(this);
        idlePath.setTextColor(Theme.ACCENT_TXT);
        idlePath.setTextSize(26);
        idlePath.setSingleLine(true);
        idlePath.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams pLp = wrap();
        pLp.topMargin = dp(10);
        card.addView(idlePath, pLp);

        idleStat = new TextView(this);
        idleStat.setTextColor(Theme.TXT_SUB);
        idleStat.setTextSize(15);
        LinearLayout.LayoutParams sLp = wrap();
        sLp.topMargin = dp(6);
        card.addView(idleStat, sLp);

        View sep = new View(this);
        sep.setBackgroundColor(Theme.LINE);
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lineLp.topMargin = dp(14);
        lineLp.bottomMargin = dp(12);
        card.addView(sep, lineLp);

        idleSel = new TextView(this);
        idleSel.setTextColor(Theme.TXT_SOFT);
        idleSel.setTextSize(15);
        idleSel.setMaxLines(2);
        idleSel.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(idleSel, wrap());

        stage.addView(card);
        idle.addView(stage, wrap());

        // 底边落碟槽提示
        TextView slot = new TextView(this);
        slot.setText(L.t("▬  按 A 把碟片插上上屏播放  ▬"));
        slot.setTextColor(Theme.TXT_DIM);
        slot.setTextSize(14);
        slot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slotLp = wrap();
        slotLp.topMargin = dp(28);
        idle.addView(slot, slotLp);

        // 装到没有第二块屏的机器上时，至少说清楚为什么没有操作区
        if (BottomActivity.pick(this) == null) {
            TextView noSecond = new TextView(this);
            noSecond.setText(L.t("未检测到第二块屏幕\n本应用是给双屏掌机用的：上屏看片、下屏选片和操作"));
            noSecond.setTextColor(Theme.WARN);
            noSecond.setTextSize(16);
            noSecond.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams nLp = wrap();
            nLp.topMargin = dp(26);
            idle.addView(noSecond, nLp);
        }
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ---------------- 生命周期 ----------------

    /** v2.00：后台播放关闭（默认）时，退到后台先暂停两路；回来 onStart 的 resumeFromBackground 接着放。 */
    private void pauseForBackground() {
        boolean any = false;
        if (player != null && player.isPlayingRaw()) {
            player.pause();
            any = true;
        }
        if (dualMode && second != null && second.isPlayingRaw()) {
            second.pause();
            any = true;
        }
        if (any) {
            pausedForBg = true;
            android.util.Log.i("DualPlayer", "bg play off: paused in background");
        }
    }

    /** v2.00：回到前台，把刚才因退后台暂停的两路接着放。 */
    private void resumeFromBackground() {
        if (!pausedForBg) return;
        pausedForBg = false;
        if (player != null) player.resume();
        if (dualMode && second != null) second.resume();
        android.util.Log.i("DualPlayer", "bg play off: resumed in foreground");
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (relocating) return;   // 这个实例马上要关掉，别再去上下屏的面板（否则留下孤儿任务）
        onVolEnterForeground();   // v1.99：记基准并顶满系统媒体音量（退后台 onStop 还原）
        resumeFromBackground();   // v2.00：后台播放关闭时退后台会自动暂停，这里接着放
        // 先登记成「双屏应用」，否则 nano 会自己盖住下屏并抢走下屏触摸
        Nano.claimBottom(getPackageName());
        BottomActivity.ensureRunning(this);
        Nano.watch(this);
        ui.removeCallbacks(placementCheck);
        ui.postDelayed(placementCheck, 1200);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (relocating) return;
        resumed = true;
        Ui.hideSystemBars(this);
        Nano.uiVisible(this);
        BottomActivity.ensureRunning(this);
        if (stageView != null) stageView.invalidate();
        renderBottom(0);
    }

    /** 下屏面板消失一小会儿没回来 → 先抢回；抢不回来才当作「用户要走」，正常退出。 */
    private Runnable bottomGoneTask;
    /** 连续抢回次数：误触（长按返回）一般一次就够，2 次还不行就当真的要走。 */
    private int reclaimTries;
    /** 退出应用的二次确认（防连按返回一路退出去）。 */
    private long lastExitAskAt;

    /** 下屏面板退场（被 Gamma 的下屏桌面顶掉等）。 */
    public void onBottomGone() {
        if (!resumed || isFinishing() || quitting) return;
        if (bottomGoneTask != null) ui.removeCallbacks(bottomGoneTask);
        bottomGoneTask = new Runnable() {
            @Override
            public void run() {
                bottomGoneTask = null;
                if (!resumed || isFinishing() || relocating) return;
                BottomActivity b = BottomActivity.instance;
                if (b != null && b.hasWindowFocus()) { reclaimTries = 0; return; }   // 回来了，当作抖动
                // 这台机器「长按返回」= 下屏 HOME：Gamma 的下屏桌面会插到我们前面，
                // 我们的面板被压下去、下屏先黑一下，旧版 1.5 秒后直接 finish ——
                // 用户只是连按/长按返回，整个应用却没了。先抢回（最多 2 次），抢不回再退。
                if (reclaimTries < 2) {
                    reclaimTries++;
                    android.util.Log.w("DualPlayer", "bottom panel lost -> reclaim #" + reclaimTries);
                    if (b != null) b.reclaim();
                    else BottomActivity.ensureRunning(MainActivity.this, true);
                    onBottomGone();          // 再来一轮：下一轮还丢着就继续抢/退出
                    return;
                }
                reclaimTries = 0;
                android.util.Log.w("DualPlayer", "bottom panel lost -> exit to desktop");
                finish();
            }
        };
        ui.postDelayed(bottomGoneTask, 700);
    }

    /** 下屏面板回来了。 */
    public void onBottomBack() {
        if (bottomGoneTask != null) {
            ui.removeCallbacks(bottomGoneTask);
            bottomGoneTask = null;
        }
        reclaimTries = 0;
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        // 退出应用时立刻把桌面还回去（不等 onStop）：下屏桌面会抢在我们前面 force-stop。
        if (isFinishing()) Nano.releaseAsync();
        // 只到 PAUSED 不等于退到后台（下屏面板抢焦点时也会走这里），
        // 真正的收尾交给 Nano 的看门狗：两个界面都 pause 满 2 秒才动覆盖层。
        Nano.uiHidden(this);
    }


    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // 重新拿到焦点（切回应用、关掉系统弹窗）时顺手确认一次覆盖层没被抬起来
        if (hasFocus) {
            Ui.hideSystemBars(this);
            Nano.dismiss();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        ui.removeCallbacks(placementCheck);
        // 正在搬家的旧实例不能去关面板：此时静态 instance 已经指向新实例了
        if (!relocating) {
            // v2.00：后台播放开关（默认关）—— 关：退到后台自动暂停两路（回来 onStart 接着放）；
            //        开：不停播，系统媒体音量也保持不动（不写回，避免切到后台声音突然变小）
            if (playing && !bgPlay) pauseForBackground();
            if (bgPlay && playing) {
                android.util.Log.i("DualPlayer", "bg play: keep audio in background (mode=" + AudioRouting.name() + ")");
            } else {
                onVolLeaveForeground("onStop");   // v1.99：退后台 / 退到别的应用时把系统媒体音量还原
            }
            // 先明确告诉 Nano「主界面退场了」，看门狗会在 2 秒后无条件把覆盖层还回去。
            // 不能只靠 watchStop：下屏 Activity 被系统直接销毁时它不会被调用，
            // LIVE 永远清不干净，覆盖层就一直停在 0 = 整屏全黑。
            Nano.markBackground();
            Nano.watchStop(this);
            BottomActivity.stop(this);
            // 直接退出（用户按返回把界面关掉）时立刻还，不等看门狗。
            if (isFinishing()) Nano.shutdown();
        }
        screen = null;
        controls = null;
    }

    /**
     * 屏幕归属看守：上屏主界面必须待在 display 0，下屏面板必须待在下屏。
     * 系统在任务回收/退出时会把下屏任务搬回默认屏（表现：控制面板跑到上屏、
     * 下屏留着残影、点下屏却在操作上屏），这里每秒纠一次。
     */
    private final Runnable placementCheck = new Runnable() {
        @Override
        public void run() {
            // 退出中：别再纠屏、更别再补拉下屏面板（见 quitApp 注释里的 12-14 21:34 事故）
            if (quitting || isFinishing()) return;
            checkPlacement();
            ui.postDelayed(this, 1000);
        }
    };

    private void checkPlacement() {
        if (quitting || isFinishing()) return;
        android.view.Display d = getDisplay();
        if (d != null && d.getDisplayId() != android.view.Display.DEFAULT_DISPLAY && !relocating) {
            android.util.Log.w("DualPlayer", "main activity drifted to display "
                    + d.getDisplayId() + " -> back to 0");
            if (relocateToTop()) return;
        } else {
            relocateTries = 0;   // v2.01：已经在上屏，搬屏重试计数归零
        }
        BottomActivity b = BottomActivity.instance;
        if (b == null) {
            // 面板还没起来（或者刚被销毁），补一个
            BottomActivity.ensureRunning(this);
        } else if (b.isOnPrimary()) {
            android.util.Log.w("DSP", "bottom activity sat on primary display -> rebuild on secondary");
            BottomActivity.stop(this);
            BottomActivity.ensureRunning(this, true);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleViewIntent(intent);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (isFinishing() && !relocating) {
            onVolLeaveForeground("destroy");   // v1.99：兜底（onStop 已还原则跳过）
            // 先把下屏任务整块摘掉，再去把覆盖层还给 Gamma，避免留下搬屏的窗口
            BottomActivity.stop(this);
            Nano.shutdown();
        }
        ui.removeCallbacksAndMessages(null);
        if (inst == this) inst = null;
        if (second != null) { second.release(); second = null; }
        AudioRouting.top = null;
        AudioRouting.bot = null;
        if (player != null) player.release();
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        // v1.98：机身音量键在 Retroid 固件里会被 PhoneWindowManager 转成广播，不改 STREAM_MUSIC；
        // 这里先吃掉（按下调一档，抬起也吞掉避免系统再发广播 / 弹系统音量条）。
        int vk = e.getKeyCode();
        if (vk == KeyEvent.KEYCODE_VOLUME_UP || vk == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                onHardwareVolumeKey(vk == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1);
            }
            return true;
        }
        // v1.75 修复：按键必须先走 handleKey，再进视图树。
        // 否则上屏 TextureView 可点击（点一下=暂停/播放）一旦拿到焦点，A/确认键会被它
        // 当成「点击」直接吃掉（不弹密码、不切卡片），Activity.onKeyDown 根本收不到。
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            int code = e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A
                    ? KeyEvent.KEYCODE_DPAD_CENTER : e.getKeyCode();
            if (handleKey(code, e.getRepeatCount())) return true;
            // 控制台和双源的界面都在下屏。如果用户刚摸过上面这块屏，按键焦点会回到上屏，
            // 而上屏没有任何可聚焦控件，按键就凭空消失了（表现就是「按了没反应」）。
            // 这里把方向/确认键转给下屏窗口的视图树，让焦点照常走。
            if ((playing && showCtl) || dualMode) {
                if (forwardKeyToBottom(e)) return true;
            }
            return super.dispatchKeyEvent(e);
        }
        return super.dispatchKeyEvent(e);
    }

    /** 手柄扳机如果被固件报成模拟轴，走这里（效果同 L2/R2 键：播放中上一集/下一集）。 */
    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent ev) {
        if (handleMotion(ev)) return true;
        return super.dispatchGenericMotionEvent(ev);
    }

    /** 把方向键/确认键转给下屏窗口（只在这些键上做，避免把 BACK 也拐走）。 */
    private boolean forwardKeyToBottom(KeyEvent event) {
        BottomActivity b = BottomActivity.instance;
        if (b == null || b.getWindow() == null) return false;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                break;
            default:
                return false;
        }
        View root = b.getWindow().getDecorView();
        return root != null && root.dispatchKeyEvent(event);
    }

    /** 下屏返回键也走这里。 */
    public void handleBack() {
        // 手柄 B 会先被系统 PhoneWindowManager 当成 BACK 按下、把 sys.gammaos.nano.pending_exit 写成 1；
        // 不立刻清掉，退出时 Gamma 就会把「退出瞬间又按过返回」当成异常退出（见 Nano.clearPendingExit）。
        Nano.clearPendingExit();
        if (android.os.SystemClock.uptimeMillis() < swallowBackAt) {
            swallowBackAt = 0;
            return;
        }
        if (choicePadOpen && BottomActivity.instance != null && BottomActivity.instance.choicePadShown()) {
            hideChoicePad();
            return;
        }
        if (padDlg != null && padDlg.isShowing()) {
            padDlg.dismiss();
            return;
        }
        if (kidMode) {                    // 儿童模式：B 逐层回，不退出应用；退出走场景层的家长密码
            if (!KidMode.configured(this)) {   // 没设好密码/文件夹：直接放行退出，不做死胡同
                exitKidMode();
                return;
            }
            if (page == PAGE_SCENE) return;                   // 已在儿童场景层，停住
            if (page == PAGE_KIDLISTS) { kidListsBack(); return; } // 儿童片单管理：回家长设置
            if (page == PAGE_KIDPICK) { kidPickBack(); return; } // 选文件夹：返回=回上级/取消
            if (playing && showCtl) {                         // 控制台 → 露出下面的动画墙（视频继续播）
                showCtl = false;
                renderBottom(0);
                return;
            }
            if (page == PAGE_KID) { goScene(); return; }      // 动画墙 → 儿童场景层（退出卡/继续看）
            toast(L.t("要退出儿童模式：回场景层选「退出儿童模式」并输入家长密码"));
            return;
        }
        if (page == PAGE_KIDLISTS) {       // 儿童片单管理：返回 = 回家长设置
            kidListsBack();
            return;
        }
        if (page == PAGE_KIDPICK) {       // 选儿童文件夹：返回 = 回上级 / 取消
            kidPickBack();
            return;
        }
        if (blockDlg != null && blockDlg.isShowing()) {   // 4K 说明框开着：返回只是关它
            blockDlg.dismiss();
            return;
        }
        if (helpOpen) {          // 说明页开着：返回 = 关掉说明，别顺手退出应用
            closeHelp();
            return;
        }
        if (dualMode) {
            if (bPickMode) { pickGoBack(); return; }   // 选片态里返回：先退回 B 列表/上级，不直接退双源
            // 面板开着：B 只收起面板回全屏（和「▽ 全屏看片」一样），再按一次 B 才退出双源。
            // 以前一按 B 就整块退出，用户想关个菜单结果把下屏画面也关了。
            if (dualView != null && dualView.isPanelOpen()) {
                dualView.setPanelOpen(false);
                return;
            }
            onExitDual();
            return;
        }
        if (playing && showCtl) {
            showCtl = false;          // 回列表，视频继续播
            renderBottom(0);
            return;
        }
        if (adding) {
            finishAdding();
            return;
        }
        if (page == PAGE_HOME && shelf != null && shelf.selMode()) {
            exitShelfSel();           // 片单匣多选：B = 完成退出多选
            return;
        }
        if (page == PAGE_HOME && shelf != null && shelf.filter().length() > 0) {
            clearShelfSearch(true);   // 首页网格正过滤着：B = 先清除搜索（v1.88）
            return;
        }
        if (editing) {
            exitEdit();
            return;
        }
        if (page == PAGE_LIST) {
            goHome();
            return;
        }
        if (page == PAGE_DIR) {
            dirBack();
            return;
        }
        if (page == PAGE_HOME) {
            // v2.03：片单首页就是栈底（场景层二选一已收掉）——B 不再跳场景层、也不会误退应用；
            // 退出统一走顶栏最右「✕ 退出软件」（两段确认）。
            long now3 = android.os.SystemClock.uptimeMillis();
            if (now3 - lastExitAskAt > 4000) {
                lastExitAskAt = now3;
                toast(L.t("已在首页 · 要退出请点右上角「✕ 退出软件」"));
            }
            return;
        }
        // 已在场景层（栈底）：B 不再一路退到退出应用。
        // 手柄 B 同时发 BACK，连按很容易误退（12-14 事故：两屏全黑）。
        // 退出统一走「✕ 退出软件」按钮（两段确认），场景层按 B 只给提示。
        long now2 = android.os.SystemClock.uptimeMillis();
        if (now2 - lastExitAskAt > 4000) {
            lastExitAskAt = now2;
            toast(L.t("已在首页 · 要退出请用「✕ 退出软件」按钮"));
        }
        return;
    }

    public boolean handleKey(int keyCode) {
        return handleKey(keyCode, 0);
    }

    /**
     * 全应用的按键入口（上屏 Activity、下屏 BottomActivity、列表页都走这里）。
     *
     * @param repeatCount 长按重复次数，0 = 本次按下的第一个事件
     */
    public boolean handleKey(int keyCode, int repeatCount) {
        android.util.Log.i("DualPlayer", "key=" + keyCode + " rc=" + repeatCount
                + " dual=" + dualMode + " pick=" + bPickMode + " modal=" + modalOpen);
        // v1.98：音量键统一由 App 调总音量（dispatchKeyEvent 已优先拦一次，这里兜底其它调用方）
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            onHardwareVolumeKey(keyCode == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1);
            return true;
        }
        // 长按返回会连发一串 BACK，旧版每一发都往下退一层（列表→首页→退出），
        // 退出的瞬间 Gamma 的下屏桌面会顶上来并 force-stop 我们，覆盖层来不及还 → 全黑。
        // 所以长按只认第一下。
        if (keyCode == KeyEvent.KEYCODE_BACK && repeatCount > 0) return true;
        if (keyCode == KeyEvent.KEYCODE_BACK && android.os.SystemClock.uptimeMillis() < swallowBackAt) {
            swallowBackAt = 0;
            return true;
        }
        if (blockDlg != null && blockDlg.isShowing()) {
            // 这个弹窗只有「知道了」，手柄 A / B / 确认 / 返回任意一个都关掉；其余键吞掉，
            // 免得弹窗后面还在选片、把片子切走。
            switch (keyCode) {
                case KeyEvent.KEYCODE_BUTTON_A:
                case KeyEvent.KEYCODE_BUTTON_B:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BACK:
                    if (dup(keyCode, repeatCount)) return true;
                    blockDlg.dismiss();
                    return true;
            }
            return true;
        }
        // 「收进儿童文件夹」确认框：手柄 A=移动 / X=复制 / B=取消（对话框在下屏，物理键只投上屏，
        // 所以必须在 handleKey 里接，等系统把按键送进 Dialog 是靠不住的）
        if (kidIngestDlg != null && kidIngestDlg.isShowing()) {
            final File sf = kidIngestFile, sd = kidIngestDir;
            switch (keyCode) {
                case KeyEvent.KEYCODE_BUTTON_A:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    kidIngestDlg.dismiss();
                    kidIngestAsync(sf, sd, true);
                    return true;
                case KeyEvent.KEYCODE_BUTTON_X:
                    kidIngestDlg.dismiss();
                    kidIngestAsync(sf, sd, false);
                    return true;
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_BUTTON_B:
                    kidIngestDlg.dismiss();
                    return true;
                default:
                    return true;
            }
        }
        if (modalOpen) return false;     // 其他对话框自己在处理方向键/确认键
        // 下屏可视化选择菜单（片单菜单 / 新建列表 / 建列表方式）：手柄 ↑↓ 选、A 确认、B 取消
        if (choicePadOpen && BottomActivity.instance != null && BottomActivity.instance.choicePadShown()) {
            if (dup(keyCode, repeatCount)) return true;
            if (keyCode == KeyEvent.KEYCODE_BUTTON_B || keyCode == KeyEvent.KEYCODE_BACK) {
                swallowBackAt = android.os.SystemClock.uptimeMillis() + 350;
            }
            ChoicePadView cp = BottomActivity.instance.choicePad();
            if (cp != null) cp.nav(keyCode);
            return true;
        }
        // 下屏改名/确认框：B 关闭、A 确认（改名需触摸/软键盘输入）；其余键吞掉不穿透到底页
        if (padDlg != null && padDlg.isShowing()) {
            if (dup(keyCode, repeatCount)) return true;
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B) {
                swallowBackAt = android.os.SystemClock.uptimeMillis() + 350;
                padDlg.dismiss();
                return true;
            }
            if (padDlgOk != null && (keyCode == KeyEvent.KEYCODE_BUTTON_A
                    || keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
                final Runnable r = padDlgOk;
                padDlg.dismiss();
                if (r != null) r.run();
                return true;
            }
            return true;
        }

        /* ===== 儿童守护：覆盖层各自独占按键，优先级 PIN > 休息 > 时间锁（PIN 永远叠在最上面） ===== */
        boolean kidPinOpen = BottomActivity.instance != null && BottomActivity.instance.kidPinShown();
        boolean kidRestOpen = BottomActivity.instance != null && BottomActivity.instance.kidRestShown()
                && !kidPinOpen;
        if (kidRestOpen) {
            // 休息中：孩子按什么都被吞，只有倒计时结束后按 A 才弹家长密码
            KidRestView rv = null;
            // 通过 instance 拿不到 view 引用时用 ready 判断；这里重新取
            rv = kidRestViewRef();
            boolean isA = keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_BUTTON_A;
            if (dup(keyCode, repeatCount)) return true;
            if (rv != null) return rv.onKey(isA);
            return true;
        }
        if (kidPinOpen) {
            KidPinView pv = kidPinViewRef();
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (dup(keyCode, repeatCount)) return true;
                    if (pv != null) pv.nav(keyCode);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BUTTON_A:
                    if (dup(keyCode, repeatCount)) return true;
                    if (pv != null) pv.confirmFocused();
                    return true;
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_BUTTON_B:
                case KeyEvent.KEYCODE_MENU:
                    if (dup(keyCode, repeatCount)) return true;
                    if (pv != null) pv.onCancel();
                    return true;
                default:
                    return true;
            }
        }
        // 时间锁覆盖层（儿童模式）：锁屏只认 A（家长输密码）；选择态自己导航
        boolean kidLockOpen = BottomActivity.instance != null && BottomActivity.instance.kidLockShown();
        if (kidLockOpen) {
            if (dup(keyCode, repeatCount)) return true;
            KidLockView lv = BottomActivity.instance.kidLock();
            if (lv != null) lv.handleKey(keyCode);
            return true;
        }
        // 家长设置覆盖层（只会在普通模式打开）
        if (kidSettingsOpen && BottomActivity.instance != null && BottomActivity.instance.kidSettingsShown()) {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B) {
                if (dup(keyCode, repeatCount)) return true;
                swallowBackAt = android.os.SystemClock.uptimeMillis() + 350;
                closeKidSettings();
                return true;
            }
            if (dup(keyCode, repeatCount)) return true;
            KidSettingsView sv = BottomActivity.instance.kidSettings();
            if (sv != null) sv.nav(keyCode);
            return true;
        }
        if (kidMode) {
            // 儿童模式按键锁：只保留 ↑↓ 选集、A 播放、B 逐层返回、音量、暂停；
            // L1+R1 是家长退出组合键，其余（MENU 面板、Y 对调、X 换片、删除等）全吞。
            // B 交给 handleBack 逐层退：剧集列表→片单列表→场景层（那里有家长密码退出卡）。
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B) {
                if (dup(keyCode, repeatCount)) return true;
                handleBack();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_BUTTON_L1 || keyCode == KeyEvent.KEYCODE_BUTTON_R1) {
                if (dup(keyCode, repeatCount)) return true;
                return kidLrCombo(keyCode == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1);
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                return true;   // 已在 handleKey 入口统一处理（App 调总音量）
            }
            // R2 = 家长设置入口（先输家长密码；改时间计划/换文件夹/改密码都在里面）
            if (keyCode == KeyEvent.KEYCODE_BUTTON_R2) {
                if (dup(keyCode, repeatCount)) return true;
                openKidPin(5);
                return true;
            }
            // 家长设置里点「儿童文件夹」→ 选文件夹页：照常导航，X 确认 / B 回上级
            if (page == PAGE_KIDPICK) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_BUTTON_A:
                        if (dup(keyCode, repeatCount)) return true;
                        if (screen != null && screen.nav(keyCode)) {
                            selectedPos = screen.selectedPos();
                            updateIdle();
                        }
                        return true;
                    case KeyEvent.KEYCODE_BUTTON_X:
                        if (dup(keyCode, repeatCount)) return true;
                        confirmKidFolderPick(current);
                        return true;
                    default:
                        return true;
                }
            }
            // 儿童片单管理（家长密码之后才进得来）：方向键移动，X = 改名当前行
            if (page == PAGE_KIDLISTS) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_BUTTON_A:
                        if (dup(keyCode, repeatCount)) return true;
                        if (screen != null && screen.nav(keyCode)) {
                            selectedPos = screen.selectedPos();
                            updateIdle();
                        }
                        return true;
                    case KeyEvent.KEYCODE_BUTTON_X: {
                        if (dup(keyCode, repeatCount)) return true;
                        int sp = selectedPos;
                        if (sp >= 0 && sp < rows.size() && rows.get(sp).tag instanceof String) {
                            kidRenameFolderDialog((String) rows.get(sp).tag, rows.get(sp).label);
                        }
                        return true;
                    }
                    default:
                        return true;
                }
            }
            // 播放中：方向键 / A 交给控制台自己的落点（危险按钮已隐藏）
            if (playing && showCtl && controls != null && controls.getParent() != null) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_BUTTON_A:
                        if (dup(keyCode, repeatCount)) return true;
                        return controls.nav(keyCode);
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    case KeyEvent.KEYCODE_HEADSETHOOK:
                        if (dup(keyCode, repeatCount)) return true;
                        onPlayPause(); return true;
                    default:
                        return true;
                }
            }
            // 儿童场景层 / 动画卡片墙：方向键移动、A 确认
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BUTTON_A:
                    if (dup(keyCode, repeatCount)) return true;
                    if (page == PAGE_SCENE && sceneView != null && sceneView.getParent() != null) {
                        return sceneView.nav(keyCode);
                    }
                    if (page == PAGE_KID && shelf != null && shelf.getParent() != null) {
                        return shelf.nav(keyCode);
                    }
                    return true;
                default:
                    return true;    // 其余一律吞掉
            }
        }

        if (helpOpen) {
            // 说明页开着时它独占按键：A / B 关掉，方向键与肩键用来翻页，
            // 其他键（暂停、换片、切作用屏）一律不响应，免得边看说明边把片子搞乱。
            switch (keyCode) {
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_BUTTON_B:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BUTTON_A:
                    if (dup(keyCode, repeatCount)) return true;
                    if (keyCode == KeyEvent.KEYCODE_BUTTON_B || keyCode == KeyEvent.KEYCODE_BACK) {
                        swallowBackAt = android.os.SystemClock.uptimeMillis() + 350;
                    }
                    closeHelp();
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (helpView != null) helpView.scroll(1, false);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (helpView != null) helpView.scroll(-1, false);
                    return true;
                case KeyEvent.KEYCODE_BUTTON_R1:
                case KeyEvent.KEYCODE_BUTTON_R2:
                    if (helpView != null) helpView.scroll(1, true);
                    return true;
                case KeyEvent.KEYCODE_BUTTON_L1:
                case KeyEvent.KEYCODE_BUTTON_L2:
                    if (helpView != null) helpView.scroll(-1, true);
                    return true;
                default:
                    return true;
            }
        }
        // 片单搜索屏幕键盘（v1.88）：独占按键
        if (searchOpen && BottomActivity.instance != null && BottomActivity.instance.searchShown()) {
            if (dup(keyCode, repeatCount)) return true;
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B) {
                swallowBackAt = android.os.SystemClock.uptimeMillis() + 350;
            }
            if (searchView != null) searchView.nav(keyCode);
            return true;
        }
        if (dualMode) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (dup(keyCode, repeatCount)) return true;
                // 统一走 handleBack：面板开着只收起面板，不会一按 B 就把下屏画面整块关掉
                handleBack();
                return true;
            }
            if (bPickMode) {
                // 选片态：肩键整块翻（L1/R1 ±10 行，L2 一步回顶栏，R2 跳列表最底）
                if (isPickJumpKey(keyCode)) {
                    if (dup(keyCode, repeatCount)) return true;
                    ListScreen s0 = pickScreen;
                    if (s0 != null) {
                        int d = keyCode == KeyEvent.KEYCODE_BUTTON_L1 ? -10
                                : keyCode == KeyEvent.KEYCODE_BUTTON_R1 ? 10
                                : keyCode == KeyEvent.KEYCODE_BUTTON_L2 ? -99999 : 99999;
                        pickSel = s0.jump(d);
                        android.util.Log.i("DualPlayer", "pick jump -> " + pickSel);
                    }
                    return true;
                }
                // 选片态：下屏的列表只是画出来的，不接收焦点，必须由这里驱动。
                if (!isPickKey(keyCode)) return false;
                // 长按 ↑ / ↓ 加速滚动：按住约 0.4 秒后每步 5 行、再久一点每步 15 行，
                // 几百集的片单不用一下一下点（配合 L2 一步回顶栏）
                if ((keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
                        && repeatCount > 0 && pickScreen != null
                        && pickScreen.area() == ListScreen.AREA_LIST && pickScreen.rowCount() > 0) {
                    int step = repeatCount >= 14 ? 15 : (repeatCount >= 5 ? 5 : 1);
                    pickSel = pickScreen.jump(keyCode == KeyEvent.KEYCODE_DPAD_UP ? -step : step);
                    return true;
                }
                if (dup(keyCode, repeatCount)) return true;
                // 方向键在「顶栏（返回/来源/完成）↔ 列表 ↔ 底栏」之间移落点，A 才执行
                ListScreen s = pickScreen;
                if (s != null && s.nav(keyCode)) {
                    pickSel = s.selectedPos();           // nav 里可能已经把选片页关掉了，用局部引用
                    android.util.Log.i("DualPlayer", "pick nav sel=" + pickSel + " area=" + s.area());
                    return true;
                }
                return handlePickKey(keyCode);
            }
            // 播放态：按键作用于「当前控制目标」（默认下屏 B —— 全屏看的就是它；X 键切上屏 A）。
            // 菜单键（MENU / START / Y / MODE）开关下屏面板，面板开着再按一次就收起。
            if (dualView != null && repeatCount == 0) dualView.keepPanel();
            // 面板展开时：方向键/确认键先交给面板做「移落点 → A 执行」，
            // 否则在面板里按方向键只会快进快退，永远选不到按钮（用户反馈就是这个）。
            // 此时快进/快退用 L1/R1，或者把落点移到进度条上用左右微调。
            if (dualView != null && dualView.isPanelOpen()) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_BUTTON_A:
                        if (dup(keyCode, repeatCount)) return true;
                        if (dualView.nav(keyCode)) return true;
                        break;
                }
            }
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_HEADSETHOOK:
                    if (dup(keyCode, repeatCount)) return true;
                    dualPlayPause(); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_BUTTON_L1:
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    if (dup(keyCode, repeatCount)) return true;
                    // L1 单按 = -10 秒；L1 + R1 一起按 = 上下屏对调（见 lrCombo）
                    if (keyCode == KeyEvent.KEYCODE_BUTTON_L1) return lrCombo(-1);
                    dualSkip(-10); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_BUTTON_R1:
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    if (dup(keyCode, repeatCount)) return true;
                    if (keyCode == KeyEvent.KEYCODE_BUTTON_R1) return lrCombo(1);
                    dualSkip(10); return true;
                case KeyEvent.KEYCODE_BUTTON_L2:
                    lastL2KeyAt = android.os.SystemClock.uptimeMillis();
                    if (dup(keyCode, repeatCount)) return true;
                    dualPrev(); return true;   // v2.00：播放中 L2/R2 = 上一集 / 下一集
                case KeyEvent.KEYCODE_BUTTON_R2:
                    lastR2KeyAt = android.os.SystemClock.uptimeMillis();
                    if (dup(keyCode, repeatCount)) return true;
                    dualNext(); return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    if (dup(keyCode, repeatCount)) return true;
                    dualPrev(); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    if (dup(keyCode, repeatCount)) return true;
                    dualNext(); return true;
                // 菜单：机器 MENU 键 / 手柄 START（双 S 键）/ MODE 全部认，按一次开、再按收起
                // （Y 从「开面板」改成「上下对调」：开面板还有 MENU / START / 左摇杆按下三处，
                //  而 Y 是右手拇指一伸就到，单键换片比 L1 + R1 两只手一起按省事 —— 用户反馈）
                case KeyEvent.KEYCODE_BUTTON_Y:
                    if (dup(keyCode, repeatCount)) return true;
                    swapScreens();
                    return true;
                case KeyEvent.KEYCODE_MENU:
                case KeyEvent.KEYCODE_BUTTON_START:
                case KeyEvent.KEYCODE_BUTTON_MODE:
                    if (dup(keyCode, repeatCount)) return true;
                    if (dualView != null) dualView.togglePanel();
                    return true;
                // 双 S 键的另一半：切音源（上屏 A / 下屏 B / 都静音）
                case KeyEvent.KEYCODE_BUTTON_SELECT:
                    if (dup(keyCode, repeatCount)) return true;
                    onAudioCycle();
                    Toast.makeText(dlgCtx(), L.t("音源：") + AudioRouting.name(), Toast.LENGTH_SHORT).show();
                    return true;
                // X：换片（等于面板上的「≡ 换片」，不用再摸屏幕去点）
                case KeyEvent.KEYCODE_BUTTON_X:
                    if (dup(keyCode, repeatCount)) return true;
                    openPick();
                    return true;
                // 右摇杆按下：切换按键控制哪块屏（低频操作放到摇杆上，不占 X）
                case KeyEvent.KEYCODE_BUTTON_THUMBR:
                    if (dup(keyCode, repeatCount)) return true;
                    dualTargetToggle(); return true;
                // 左摇杆按下 = 唤菜单
                case KeyEvent.KEYCODE_BUTTON_THUMBL:
                    if (dup(keyCode, repeatCount)) return true;
                    if (dualView != null) dualView.togglePanel();
                    return true;
            }
            return false;
        }

        if (playing && showCtl) {
            // 单屏控制台画在下屏，但这台机器的物理按键只会送到上屏窗口（display 0），
            // 系统的按键焦点永远轮不到下屏那些按钮 —— 表现就是「方向键完全没反应」。
            // 所以方向/确认键交给控制台自己维护的落点（和双源面板同一套：移过去 + A 执行）。
            if (controls != null && controls.getParent() != null && controls.isShown()) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_BUTTON_A:
                        if (dup(keyCode, repeatCount)) return true;
                        if (controls.nav(keyCode)) return true;
                        break;
                }
            }
            // 单屏控制台：方向键和确认键必须留给焦点系统，否则手柄永远点不到
            // 「双源播放」「返回播放」这些按钮（旧版把 CENTER 吃成了播放/暂停）。
            // 注意这里 return false 之前绝对不要记 dup，否则下屏窗口拿到的同一次按键会被吞掉，
            // 焦点根本不动（这个坑踩过一次）。
            // 快进/快退改到 LB / RB（媒体键仍然有效）。
            switch (keyCode) {
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_HEADSETHOOK:
                    if (dup(keyCode, repeatCount)) return true;
                    onPlayPause(); return true;
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    if (dup(keyCode, repeatCount)) return true;
                    onNext(); return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    if (dup(keyCode, repeatCount)) return true;
                    onPrev(); return true;
                case KeyEvent.KEYCODE_BUTTON_L1:
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    if (dup(keyCode, repeatCount)) return true;
                    onSkip(-10); return true;
                case KeyEvent.KEYCODE_BUTTON_R1:
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    if (dup(keyCode, repeatCount)) return true;
                    onSkip(10); return true;
                // v2.00：播放中扳机 = 上一集 / 下一集（kl 里 L2/R2 是数字键；报成轴的情况见 dispatchGenericMotionEvent）
                case KeyEvent.KEYCODE_BUTTON_L2:
                    lastL2KeyAt = android.os.SystemClock.uptimeMillis();
                    if (dup(keyCode, repeatCount)) return true;
                    onPrev(); return true;
                case KeyEvent.KEYCODE_BUTTON_R2:
                    lastR2KeyAt = android.os.SystemClock.uptimeMillis();
                    if (dup(keyCode, repeatCount)) return true;
                    onNext(); return true;
                // 菜单键：进入「双屏同放」（选片台，给下屏挑一部，选好即开播）
                case KeyEvent.KEYCODE_MENU:
                case KeyEvent.KEYCODE_BUTTON_START:
                    if (dup(keyCode, repeatCount)) return true;
                    onEnterDual();
                    return true;
                // Y 全程只表示「上下对调」。单屏时没有第二路可换，就明说一句，
                // 绝不偷偷把用户拽回上次那部 —— v1.57 之前 Y 在单屏等于「续播下屏」，
                // 用户按 Y 想对调，结果画面直接跳回上次退出的 01:18，以为视频根本没关。
                case KeyEvent.KEYCODE_BUTTON_Y:
                    if (dup(keyCode, repeatCount)) return true;
                    onSwapCtl();
                    return true;
                // 双 S 键的另一半：单屏只有上屏 A 在放，切音源没意义，直接复位并说明
                case KeyEvent.KEYCODE_BUTTON_SELECT:
                    if (dup(keyCode, repeatCount)) return true;
                    AudioRouting.set(AudioRouting.MODE_A);
                    toast(L.t("音源：上屏 A（进了双源才能切）"));
                    return true;
                // X：回列表继续浏览，上屏不断片（等于「▶ 返回播放」按钮）
                case KeyEvent.KEYCODE_BUTTON_X:
                    if (dup(keyCode, repeatCount)) return true;
                    onExit(); return true;
            }
            return false;
        }

        // 首页场景层：方向键在两张场景卡之间移动，A 进入。上屏哪怕还在播，下屏停在场景层也照常响应。
        if (page == PAGE_SCENE && sceneView != null && sceneView.getParent() != null) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BUTTON_A:
                    if (dup(keyCode, repeatCount)) return true;
                    return sceneView.nav(keyCode);
                case KeyEvent.KEYCODE_BUTTON_X:
                    if (dup(keyCode, repeatCount)) return true;
                    if (!kidMode && sceneView.focus() == 1) {
                        onKidSettingsClick();     // 儿童守护卡上按 X = 家长设置（要家长密码）
                        return true;
                    }
                    return false;
            }
            return false;
        }

        // 我的列表：匣子双栏自己管焦点（左片单匣 ↔ 右封面网格 ↔ 顶栏），和旧的整页列表分开走
        if (page == PAGE_HOME && shelf != null && shelf.getParent() != null) {
            if (handleShelfKey(keyCode, repeatCount)) return true;
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                // 长按 ↑ / ↓ 加速滚动（同选片页）：按住约 0.4 秒后每步 5 行、再久每步 15 行
                if ((keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
                        && repeatCount > 0 && screen != null
                        && screen.area() == ListScreen.AREA_LIST && screen.rowCount() > 0) {
                    int step = repeatCount >= 14 ? 15 : (repeatCount >= 5 ? 5 : 1);
                    selectedPos = screen.jump(keyCode == KeyEvent.KEYCODE_DPAD_UP ? -step : step);
                    updateIdle();
                    return true;
                }
                if (dup(keyCode, repeatCount)) return true;
                // 与选片页同一套：方向键移落点（顶栏「返回/新建/全播…」↔ 列表 ↔ 底栏），A 确认
                ListScreen cur = screen;
                if (cur != null && cur.nav(keyCode)) {
                    selectedPos = cur.selectedPos();
                    updateIdle();
                    android.util.Log.i("DualPlayer", "list nav sel=" + selectedPos + " area=" + cur.area());
                    return true;
                }
                return false;
            // X：普通模式下把选中的视频「收进儿童文件夹」；选文件夹页里 = 确认当前文件夹；
            // v1.94：片单编辑态 = 移除勾选的集（没勾选就删当前这一集）
            case KeyEvent.KEYCODE_BUTTON_X:
                if (dup(keyCode, repeatCount)) return true;
                if (page == PAGE_KIDPICK) {
                    confirmKidFolderPick(current);
                    return true;
                }
                if (page == PAGE_LIST && editing && curList != null) {
                    if (!selSet.isEmpty()) {
                        onTool2();
                        return true;
                    }
                    if (selectedPos >= 0 && selectedPos < rows.size()
                            && rows.get(selectedPos).tag instanceof String) {
                        int idx = curList.paths.indexOf((String) rows.get(selectedPos).tag);
                        if (idx >= 0) {
                            removeEpisode(idx);
                            return true;
                        }
                    }
                    toast(L.t("先用 A 勾选要移除的集，或选到某一集再按 X"));
                    return true;
                }
                if (tryKidIngestSelectedRow()) return true;
                return false;
            // 肩键翻页：L1/R1 走 10 行，L2 一步回顶栏（第一行+顶栏按钮高亮），R2 直接跳列表最底
            case KeyEvent.KEYCODE_BUTTON_L1:
                if (dup(keyCode, repeatCount)) return true;
                return listJump(-10);
            case KeyEvent.KEYCODE_BUTTON_R1:
                if (dup(keyCode, repeatCount)) return true;
                return listJump(10);
            case KeyEvent.KEYCODE_BUTTON_L2:
                if (dup(keyCode, repeatCount)) return true;
                return listJump(-99999);
            case KeyEvent.KEYCODE_BUTTON_R2:
                if (dup(keyCode, repeatCount)) return true;
                return listJump(99999);
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                if (dup(keyCode, repeatCount)) return true;
                if (playing) {
                    onAudioCycle();
                    toast(L.t("音源：") + AudioRouting.name());
                    return true;
                }
                return false;
            // 菜单键（MENU / START / Y）= 当前页面的「更多」
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (page == PAGE_HOME && selectedPos >= 0 && selectedPos < rows.size()) {
                    Object t = rows.get(selectedPos).tag;
                    if (t instanceof Integer) {
                        if (dup(keyCode, repeatCount)) return true;
                        showListMenu(((Integer) t).intValue());
                        return true;
                    }
                    return false;
                }
                if (page == PAGE_LIST && curList != null) {
                    if (dup(keyCode, repeatCount)) return true;
                    if (editing) exitEdit();
                    else enterEdit();
                    return true;
                }
                return false;
        }
        return false;
    }

    /** 肩键翻页：让列表整块跳，落点回到列表里。 */
    private boolean listJump(int delta) {
        ListScreen cur = screen;
        if (cur == null || cur.rowCount() == 0) return false;
        selectedPos = cur.jump(delta);
        updateIdle();
        android.util.Log.i("DualPlayer", "list jump " + delta + " -> " + selectedPos
                + "/" + cur.rowCount());
        return true;
    }

    /**
     * 扳机兜底：有些固件把 L2/R2 报成模拟轴（AXIS_LTRIGGER / AXIS_BRAKE）而不是按键。
     * 这里做「按下沿」检测，效果和 BUTTON_L2/R2 一样（v2.00：播放中上一集/下一集）；如果同一时刻已经收到过
     * 对应的按键事件（300ms 内），就跳过，避免一次扣扳机快进两次。
     */
    public boolean handleMotion(android.view.MotionEvent ev) {
        if (ev == null) return false;
        if ((ev.getSource() & android.view.InputDevice.SOURCE_JOYSTICK)
                != android.view.InputDevice.SOURCE_JOYSTICK) return false;
        float l = Math.max(ev.getAxisValue(android.view.MotionEvent.AXIS_LTRIGGER),
                ev.getAxisValue(android.view.MotionEvent.AXIS_GAS));
        float r = Math.max(ev.getAxisValue(android.view.MotionEvent.AXIS_RTRIGGER),
                ev.getAxisValue(android.view.MotionEvent.AXIS_BRAKE));
        final float ON = 0.55f, OFF = 0.35f;
        long now = android.os.SystemClock.uptimeMillis();
        boolean used = false;
        if (l > ON && !axisL2Down && now - lastL2KeyAt > 300) {
            axisL2Down = true;
            trigSkip(-1);
            used = true;
        } else if (l < OFF) {
            axisL2Down = false;
        }
        if (r > ON && !axisR2Down && now - lastR2KeyAt > 300) {
            axisR2Down = true;
            trigSkip(1);
            used = true;
        } else if (r < OFF) {
            axisR2Down = false;
        }
        return used;
    }

    private void trigSkip(int dir) {
        if (dualMode && !bPickMode) {
            if (dir < 0) dualPrev(); else dualNext();   // v2.00：播放中 = 上一集 / 下一集
            return;
        }
        if (playing && showCtl) {
            if (dir < 0) onPrev(); else onNext();       // v2.00：播放中 = 上一集 / 下一集
            return;
        }
        // 列表页 / 选片页：有些固件把 L2/R2 报成模拟轴（见 handleMotion），这里同样让它们
        // 一步回顶栏 / 跳列表最底，和 BUTTON_L2/R2 一个效果。
        if (dualMode && bPickMode) {
            if (pickScreen != null) pickSel = pickScreen.jump(dir < 0 ? -99999 : 99999);
            return;
        }
        listJump(dir < 0 ? -99999 : 99999);
    }

    /**
     * 同一次按下会被上屏 MainActivity 和下屏 BottomActivity 各转一遍（方向键会跳两行）。
     * 只在「真的要处理这个键」的分支里调用；要放行给焦点的键不能算，否则焦点永远动不了。
     * 长按重复事件（repeatCount > 0）不参与。
     */
    private boolean dup(int keyCode, int repeatCount) {
        if (repeatCount != 0) return false;
        long now = android.os.SystemClock.uptimeMillis();
        if (keyCode == lastDownKey && now - lastDownAt < 80) return true;
        lastDownKey = keyCode;
        lastDownAt = now;
        return false;
    }

    private boolean isPickJumpKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_L1:
            case KeyEvent.KEYCODE_BUTTON_R1:
            case KeyEvent.KEYCODE_BUTTON_L2:
            case KeyEvent.KEYCODE_BUTTON_R2:
                return true;
        }
        return false;
    }

    private boolean isPickKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_BUTTON_Y:
            case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_BUTTON_MODE:
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                return true;
        }
        return false;
    }

    /**
     * 选片态的兜底按键：方向键和 A 已经交给 ListScreen.nav() 处理，这里只剩菜单键。
     * （左右键不再「直接换片源」——按用户的说法，先移高亮到「⇄ 来源」，再按 A。）
     */
    private boolean handlePickKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_BUTTON_Y:
            case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_BUTTON_MODE:
                pickSourceMenu();
                return true;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                pickSourceMenu();   // 选片态里 SELECT 也用来换来源，少一次摸顶栏
                return true;
        }
        return false;
    }

    private void handleViewIntent(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra("enter_dual", false)) pendingEnterDual = true;
        // 调试入口：--ez kid_clear true（清空儿童守护全部配置：密码/文件夹/时间计划/当天累计，回普通场景层）
        if (intent.getBooleanExtra("kid_clear", false)) {
            KidMode.reset(this);
            kidMode = false;
            kidSetupDir = null;
            kidSetupPin = null;
            kidSetupPlan = false;
            kidSettingsOpen = false;
            kidPinAfter = null;
            kidLockReason = 0;
            kidResting = false;
            page = PAGE_SCENE;
            goScene();
            toast(L.t("儿童守护配置已清空"));
            return;
        }
        // 调试入口：--ez kid_limit_test true（把今日已看顶到每日上限，验证时间锁）
        if (intent.getBooleanExtra("kid_limit_test", false)) {
            int dm = KidMode.dailyMin(this);
            if (dm <= 0) { dm = 30; KidMode.setDailyMin(this, dm); }
            int used = KidMode.usedTodaySec(this);
            KidMode.addUsedSec(this, Math.max(0, dm * 60 - used));
        }
        // 调试入口：--ez kid_window_test true（把可看时段挪到 1 小时之后，验证时段锁）
        if (intent.getBooleanExtra("kid_window_test", false)) {
            int nm = KidMode.minuteOfDay(System.currentTimeMillis());
            KidMode.setWindow(this, (nm + 60) % 1440, (nm + 120) % 1440);
        }
        // 调试入口：--ez kid_rest_test true 直接把观看计时顶到阈值，验证护眼休息层
        if (intent.getBooleanExtra("kid_rest_test", false) && kidMode) {
            kidWatchSec = KidMode.restAfterSec(this) - 1;
            KidMode.setWatchSec(this, kidWatchSec);
        }
        // 调试入口：--ez kid_test_setup true [--es kid_test_folder /sdcard/Movies/TestV] [--es kid_test_pin 1234]
        // 直接写入一套测试用儿童配置（测试用：日常给孩子用还是走界面正常设置）
        if (intent.getBooleanExtra("kid_test_setup", false)) {
            String kf = intent.getStringExtra("kid_test_folder");
            if (kf == null || kf.isEmpty()) kf = "/sdcard/Movies/TestV";
            String kp = intent.getStringExtra("kid_test_pin");
            if (kp == null || kp.length() != 4) kp = "1234";
            KidMode.reset(this);
            KidMode.setPin(this, kp);
            KidMode.setDir(this, kf);
            KidMode.setRestMin(this, 60);
            KidMode.setDailyMin(this, 0);
            KidMode.setWindow(this, -1, -1);
            KidMode.setEnabled(this, true);
            kidMode = true;
            kidWatchSec = 0;
            kidResting = false;
            kidLockReason = 0;
            kidLockPausedA = kidLockPausedB = false;
            restPausedA = restPausedB = false;
            setPlayersHold(false);
            kidClockMin = -1;
            shelfBuiltSig = "___";
            shelfLoadedKey = "";
            shelfIndex = 0;
            page = PAGE_KID;
            showCtl = false;
            goKidHome();
            toast(L.t("测试用儿童配置已写入"));
            android.util.Log.i("DualPlayer", "kid test setup folder=" + kf);
            return;
        }
        if (intent.hasExtra("b_path")) debugBPath = intent.getStringExtra("b_path");
        String listFolder = intent.getStringExtra("list_folder");
        if (listFolder != null) {
            File d = new File(listFolder);
            if (d.isDirectory()) addFolderToList(d, intent.getStringExtra("list_name"));
            return;
        }
        // 调试入口：am start ... --es ask_save_folder '<绝对路径>'（直接弹「怎么建列表」）
        String ask = intent.getStringExtra("ask_save_folder");
        if (ask != null) {
            File d = new File(ask);
            if (d.isDirectory()) {
                current = d;
                page = PAGE_DIR;
                loadEntries(d);
                renderBottom(0);
                saveCurrentDirAsList();
            }
            return;
        }
        // 调试入口：am start ... --es split_folder '<绝对路径>'
        String splitFolder = intent.getStringExtra("split_folder");
        if (splitFolder != null) {
            File d = new File(splitFolder);
            if (d.isDirectory()) {
                List<File> subs = new ArrayList<File>();
                File[] fs = d.listFiles();
                if (fs != null) {
                    for (File f : fs) {
                        if (!f.getName().startsWith(".") && f.isDirectory() && countVideos(f, 1) > 0) {
                            subs.add(f);
                        }
                    }
                }
                Collections.sort(subs, new Comparator<File>() {
                    public int compare(File a, File b) {
                        return Sort.natural(a.getName(), b.getName());
                    }
                });
                splitFolderToLists(d, subs);
            }
            return;
        }
        // 调试入口：am start ... --es open_list '布鲁伊' [--ez edit true] [--ei sort 0..6]
        String open = intent.getStringExtra("open_list");
        if (open != null) {
            for (int i = 0; i < lists.size(); i++) {
                if (lists.get(i).name.equals(open)) {
                    openList(i);
                    int sm = intent.getIntExtra("sort", -1);
                    if (sm >= 0 && curList != null) {
                        curList.sort = sm;
                        Sort.sortPaths(curList.paths, sm);
                        Library.save(this, lists);
                        renderBottom(0);
                    }
                    if (intent.getBooleanExtra("edit", false)) enterEdit();
                    break;
                }
            }
            return;
        }
        if (intent.getData() == null) return;
        String p = intent.getData().getPath();
        if (p == null || !new File(p).isFile()) return;
        File f = new File(p);
        File dir = f.getParentFile();
        if (dir != null) {
            current = dir;
            loadEntries(dir);
            page = PAGE_DIR;
        }
        List<String> pl = new ArrayList<String>();
        int idx = 0;
        for (File e : entries) {
            if (e.isFile()) {
                if (e.getAbsolutePath().equals(p)) idx = pl.size();
                pl.add(e.getAbsolutePath());
            }
        }
        if (pl.isEmpty()) pl.add(p);
        startPlayback(p, pl, idx);
    }

    // ---------------- 下屏渲染 ----------------

    private void renderBottom(final int attempt) {
        renderBottomInner(attempt);
        ensureKidOverlays();
    }

    /** 儿童守护的覆盖层（设置 / 锁 / 休息 / PIN）始终压在最上面；底层页面重建后补回来。 */
    private void ensureKidOverlays() {
        BottomActivity b = BottomActivity.instance;
        if (b == null || quitting || isFinishing()) return;
        if (kidSettingsOpen) {
            if (b.kidSettingsShown()) {
                // 已挂在树上，不动焦点
            } else if (!b.restoreKidSettings()) {
                kidSettingsView = b.showKidSettings(kidSettingsListener);
                if (kidSettingsView != null) {
                    KidSettingsView sv = kidSettingsView;
                    if (kidSetupPlan) {
                        sv.setHeader(L.t("第 3 步 · 共 3 步"), L.t("定好时间计划"),
                                L.t("之后在儿童首页按 R2 输家长密码还能改 · 左右调值"),
                                L.t("↑↓ 选择 · ←→ 调整 · A 开始儿童模式 · B 取消设置"));
                        sv.setItems(buildKidSetupPlanItems());
                    } else {
                        sv.resetHeader();
                        sv.setItems(buildKidSettingItems());
                    }
                    sv.setFocus(0);
                }
            }
        }
        if (kidMode && kidLockReason != 0) {
            if (!b.kidLockShown()) {
                if (!b.restoreKidLock()) showKidLockOverlay(kidLockReason);
            }
        }
        if (kidResting && !b.kidRestShown()) {
            b.restoreKidRest();
        }
        if (kidPinOpen && !b.kidPinShown()) {
            b.restoreKidPin();
        }
    }

    private void renderBottomInner(final int attempt) {
        // 彻底退出中：下屏已经摘掉任务了，绝不能再「没看到面板就补一个」把它拉回来
        if (quitting || isFinishing()) return;
        if (BottomActivity.instance == null) {
            if (attempt < 20) {
                if (attempt % 4 == 0) BottomActivity.ensureRunning(this);
                ui.postDelayed(new Runnable() {
                    public void run() {
                        renderBottom(attempt + 1);
                    }
                }, 200);
            }
            return;
        }
        // 说明页是「叠上去」的覆盖层：开着就别重建下层，只保证它还在最上面
        //（下屏 Activity 被重建时容器会清空，这里把它补回去）。
        if (helpOpen) {
            helpView = BottomActivity.instance.showHelp(this);
            if (helpView != null) {
                BottomActivity.instance.dumpTree("help");
                return;
            }
            helpOpen = false;   // 下屏起不来，放弃说明页，正常渲染
        }
        if (dualMode && second != null && BottomActivity.instance != null) {
            controls = null;
            screen = null;
            dualView = BottomActivity.instance.showDual(this, second.getView());
            if (dualView != null) {
                // 双源面板里的亮度/上屏/下屏音量滑条按当前真实值落位（和单屏控制台同一份数据）
                dualView.setGadgetValues(currentBrightPct(), volumeTopPct(), volumeBotPct());
                dualView.setBgPlay(bgPlay);
                dualView.refreshBattery();
            }
            applyTarget();
            if (bPickMode) {
                renderPick();
            } else {
                BottomActivity.instance.hidePick();
                pickScreen = null;
            }
            BottomActivity.instance.dumpTree(bPickMode ? "pick" : "dual");
            return;
        }
        if (playing && showCtl) {
            controls = BottomActivity.instance.showControls(this);
            controls.setKidMode(kidMode);   // 儿童模式：隐藏退出/停止/双源等危险按钮
            screen = null;
            updateIdle();
            if (player != null) {
                controls.setVideoInfo(player.currentTitle(), player.duration());
                updateControlsEpisodeInfo();
                controls.setPlaying(player.isPlaying());
                controls.setProgress(player.position());
                controls.setSpeedLabel(player.speed());
                controls.setSubtitleState(player.hasSubtitle(), player.subtitleOn());
                controls.setResumeNote(player.resumedFromMs() > 0
                        ? L.t("已从 ") + WatchProgress.timeText(player.resumedFromMs()) + L.t(" 继续") : "");
            }
            // 儿童模式顶部常显「第 k / N 集」；普通模式用默认标签「正在播放 · 上屏 A」。
            controls.setNotice(kidMode ? dualStateLine() : null);
            controls.setGadgetValues(currentBrightPct(), volumeTopPct(), volumeBotPct());
            controls.setBgPlay(bgPlay);
            controls.refreshBattery();
            if (player != null) {
                String cp = player.currentPath();
                controls.setCover(shelf != null ? shelf.coverOf(cp) : ShelfView.cachedThumb(cp), cp);
            }
            controls.focusDefault();      // 手柄一进控制台，焦点落在播放/暂停上
            BottomActivity.instance.dumpTree("controls");
            return;
        }
        // 我的列表（普通模式）/ 儿童模式首页：同一张「匣子双栏」操作台（左片单匣 + 右封面网格）
        if (page == PAGE_KID || page == PAGE_HOME) {
            shelf = BottomActivity.instance.showShelf(shelfListener);
            sceneView = null;
            screen = null;
            controls = null;
            kidSettingsView = null;
            if (shelf != null && kidMode) shelf.setSelMode(false);   // 儿童模式不做多选
            if (shelf != null) refreshShelf(false);
            updateIdle();
            BottomActivity.instance.dumpTree(page == PAGE_KID ? "kid" : "shelf");
            return;
        }
        // 首页场景层是真正的返回栈底：没在双源、没在控制台时先看到它。
        // 从这里选「普通观看」才进片单列表，选「儿童守护」进家长流程——进出都走这一层，
        // 不再有旧版「顶栏进、L1+R1 退」的不对称。
        if (page == PAGE_SCENE) {
            sceneView = BottomActivity.instance.showScene(this);
            controls = null;
            screen = null;
            if (sceneView != null) {
                sceneView.setState(kidMode, playing ? nowTitle() : null);
                sceneView.setFocus(0);
            }
            updateIdle();
            BottomActivity.instance.dumpTree("scene");
            return;
        }
        screen = BottomActivity.instance.showList(this);
        sceneView = null;
        controls = null;
        fillRows();
        screen.setRows(rows);
        screen.setSelectMode(selMode && (page == PAGE_HOME || page == PAGE_LIST));
        screen.render(headerTitle(), headerSub(), backText(), topActions(), toolText(), toolText2(),
                selectedPos, playing ? nowTitle() : null);
        screen.scrollToSelected();
        updateIdle();
        BottomActivity.instance.dumpTree("list");
        // 第一次装这一版：列表出来的那一刻自动翻一次说明（之后就只认「说明」按钮）
        if (helpAutoPending && page == PAGE_HOME) {
            helpAutoPending = false;
            getSharedPreferences(PREF_UI, MODE_PRIVATE).edit().putInt("help_seen", 1).apply();
            ui.postDelayed(new Runnable() {
                public void run() {
                    if (!isFinishing() && !helpOpen) openHelp();
                }
            }, 600);
        }
    }

    // ---------------- 键位说明 ----------------

    /**
     * 打开说明页。它是下屏最上面的一层覆盖层，下面正在放什么（列表 / 控制台 / 双源画面）
     * 都不动，所以任何时候都能翻，双源时也不会打断下屏那一路。
     */
    private void openHelp() {
        if (BottomActivity.instance == null) {
            BottomActivity.ensureRunning(this);
            toast(L.t("下屏还没起来，稍等一下再试"));
            return;
        }
        if (helpOpen) return;
        helpOpen = true;
        renderBottom(0);
        android.util.Log.i("DualPlayer", "help open (dual=" + dualMode
                + " pick=" + bPickMode + " page=" + page + ")");
    }

    private void closeHelp() {
        if (!helpOpen) return;
        helpOpen = false;
        helpView = null;
        if (BottomActivity.instance != null) BottomActivity.instance.hideHelp();
        // 关掉后落回原来的页面：列表页会把落点放回列表，双源则继续放 B 的画面
        renderBottom(0);
        android.util.Log.i("DualPlayer", "help closed");
    }

    public void onHelpClose() {
        closeHelp();
    }

    // ---------------- 亮度 / 音量：控制台里的两条滑条 ----------------

    /** 控制台「亮度」滑条：0..20 档已折成 5..100%，调完立即生效并记住；两屏系统层联动。 */
    public void onBrightnessSet(int pct) {
        brightPct = Math.max(5, Math.min(100, pct));
        applyBrightness();
        getSharedPreferences(PREF_UI, MODE_PRIVATE).edit().putInt("brightness", brightPct).apply();
        refreshGadget();
    }

    /** 控制台 / 双源面板「音量·上屏 A」滑条：只调上屏 A 那一路的 App 音量。 */
    public void onVolumeTopSet(int pct) {
        setScreenVolumePct(0, pct);
        refreshGadget();
    }

    /** 控制台 / 双源面板「音量·下屏 B」滑条：只调下屏 B 那一路的 App 音量。 */
    public void onVolumeBotSet(int pct) {
        setScreenVolumePct(1, pct);
        refreshGadget();
    }

    private void refreshGadget() {
        int b = currentBrightPct(), vt = volumeTopPct(), vb = volumeBotPct();
        if (controls != null) {
            controls.setGadgetValues(b, vt, vb);
            controls.refreshBattery();
        }
        if (dualView != null) {
            dualView.setGadgetValues(b, vt, vb);
            dualView.refreshBattery();
        }
    }

    /** v1.96：副屏各页的电量百分比定时刷新（watchTicker 每 5 秒调一次）。 */
    private void refreshBottomBattery() {
        if (controls != null) controls.refreshBattery();
        if (dualView != null) dualView.refreshBattery();
        if (screen != null) screen.refreshBattery();
        if (shelf != null && (page == PAGE_HOME || page == PAGE_KID)) shelf.invalidate();
        if (sceneView != null && page == PAGE_SCENE) sceneView.refreshBattery();
    }

    // ---------------- 下屏选片态 ----------------

    private void renderPick() {
        if (BottomActivity.instance == null) return;
        pickScreen = BottomActivity.instance.showPick(pickListener);
        if (pickScreen == null) return;
        fillPickRows();
        if (pickSel >= pickRows.size()) pickSel = pickRows.size() - 1;
        if (pickSel < 0) pickSel = 0;
        pickScreen.setRows(pickRows);
        pickScreen.setSelectMode(false);
        pickScreen.render(L.t("为下屏选片"), pickHeaderSub(), pickBackText(),
                pickTopActions(), null, null, pickSel, null);
        pickScreen.scrollToSelected();
    }

    private String[] pickTopActions() {
        return new String[]{L.t("⇄ 来源"), L.t("✓ 完成")};
    }

    private String pickBackText() {
        if (pickSource == 1 && pickListIdx >= 0) return L.t("← 片单列表");
        if (pickSource == 2) return L.t("⬆ 上级");
        return pickFromCtl ? L.t("← 取消换片") : L.t("← 回播放");
    }

    private String pickHeaderSub() {
        if (dualBlockMsg != null || (player != null && player.is4K()))
            return L.t("⚠ 上屏在放 4K · 下屏只能选 1080p 及以下（本机同时只解一路 4K，两路 4K 会卡死）");
        if (pickFromCtl) return L.t("选一部新片给下屏 B · 现在没在播 · 选好即开播 · 返回 = 取消");
        if (pickSource == 0) return L.t("当前片单 · 点一集交给下屏 B");
        if (pickSource == 1) {
            if (pickListIdx >= 0 && pickListIdx < lists.size())
                return L.t("片单「") + lists.get(pickListIdx).name + L.t("」· 点一集交给下屏 B");
            return L.t("选一个片单，再挑一集给下屏 B");
        }
        return L.t("本机目录 · 点视频交给下屏 B（上屏继续播）");
    }

    private void fillPickRows() {
        pickRows.clear();
        if (pickSource == 0) {
            if (dualList != null) {
                for (String p : dualList) addPickVideoRow(p);
            }
        } else if (pickSource == 1) {
            if (pickListIdx < 0) {
                for (int i = 0; i < lists.size(); i++) {
                    Library.Item it = lists.get(i);
                    ListScreen.Row r = new ListScreen.Row("🎞", it.name, it.paths.size() + L.t(" 集"),
                            Integer.valueOf(i));
                    r.dir = true;
                    pickRows.add(r);
                }
            } else if (pickListIdx < lists.size()) {
                for (String p : lists.get(pickListIdx).paths) addPickVideoRow(p);
            }
        } else {
            File dir = pickDir == null ? Environment.getExternalStorageDirectory() : pickDir;
            File[] fs = dir.listFiles();
            List<File> dirs = new ArrayList<File>();
            List<File> vids = new ArrayList<File>();
            if (fs != null) {
                for (File f : fs) {
                    if (f.getName().startsWith(".")) continue;
                    if (f.isDirectory()) dirs.add(f);
                    else if (isVideo(f)) vids.add(f);
                }
            }
            Collections.sort(dirs, new Comparator<File>() {
                public int compare(File a, File b) { return Sort.natural(a.getName(), b.getName()); }
            });
            Collections.sort(vids, new Comparator<File>() {
                public int compare(File a, File b) { return Sort.natural(a.getName(), b.getName()); }
            });
            for (File d : dirs) {
                ListScreen.Row r = new ListScreen.Row("📁", d.getName(), L.t("文件夹 ›"), d);
                r.dir = true;
                pickRows.add(r);
            }
            for (File f : vids) addPickVideoRow(f.getAbsolutePath());
        }
        warmPickProbes();
        android.util.Log.i("DualPlayer", "pick rows src=" + pickSource
                + " listIdx=" + pickListIdx + " n=" + pickRows.size());
        if (pickRows.isEmpty()) {
            ListScreen.Row r = new ListScreen.Row("", L.t("这里没有可选的视频"), L.t("点「⇄ 来源」换一处找"), null);
            r.dim = true;
            pickRows.add(r);
        }
    }

    private boolean probeWarming;
    private final java.util.HashSet<String> probeWarmSet = new java.util.HashSet<String>();

    /**
     * 上屏在放 4K 时，后台把选片列表里还没读过的文件头读一遍（只读索引），
     * 读完自动刷新列表：会被拦的 4K 行随之变灰并注明原因。全部在子线程，界面不等它。
     */
    private void warmPickProbes() {
        if (player == null || !player.is4K() || probeWarming) return;
        final ArrayList<String> todo = new ArrayList<String>();
        for (ListScreen.Row r : pickRows) {
            if (!(r.tag instanceof String)) continue;
            String p = (String) r.tag;
            boolean cached;
            synchronized (probeCache) { cached = probeCache.containsKey(p); }
            if (!cached && probeWarmSet.add(p)) todo.add(p);
        }
        if (todo.isEmpty()) return;
        probeWarming = true;
        new Thread(new Runnable() {
            public void run() {
                for (String p : todo) probe(p);
                probeWarming = false;
                ui.post(new Runnable() {
                    public void run() {
                        if (bPickMode) renderBottom(0);   // 探测完重画一次，4K 行变灰
                    }
                });
            }
        }, "probe-4k").start();
    }

    private void addPickVideoRow(String p) {
        File f = new File(p);
        String sub = f.canRead() ? mb(f.length()) : L.t("已移动或删除");
        boolean now = second != null && second.isPrepared() && p.equals(second.currentPath());
        boolean block = f.canRead() && blockTwo4Kcached(p);
        ListScreen.Row r = new ListScreen.Row("🎬", f.getName(),
                now ? L.t("▶ 正在下屏播 · ") + sub : (block ? L.t("4K · 和上屏抢解码器，下屏放不了") : sub), p);
        if (!f.canRead() || block) r.dim = true;
        pickRows.add(r);
    }

    private void pickChoose(ListScreen.Row row) {
        Object tag = row.tag;
        if (tag == null) return;
        if (tag instanceof Integer) {
            pickListIdx = ((Integer) tag).intValue();
            pickSel = 0;
            renderBottom(0);
            return;
        }
        if (tag instanceof File) {
            File f = (File) tag;
            if (f.isDirectory()) {
                pickDir = f;
                pickSel = 0;
                renderBottom(0);
            }
            return;
        }
        if (tag instanceof String) {
            String path = (String) tag;
            if (second == null) return;
            if (blockTwo4K(path)) {
                // 选了另一部 4K：先弹窗说明原因（用户要求：选的时候就要提示，别等退出来才知道）
                dualBlockMsg = blockText();
                second.showHint(dualBlockMsg);
                renderBottom(0);
                promptBBlocked(path);
                return;
            }
            dualBlockMsg = null;
            // 关键：把「这一集所在的整份清单」一起交给 B。
            // 只换单个文件的话，B 的清单还停在进双源时那一份（多半是上屏的清单），
            // 面板上点上一曲/下一曲就会跑到上屏那边去 —— 用户反馈的就是这个。
            List<String> src = pickSourceList();
            second.setAutoStart(true);      // 换片台阶段被关掉的自动起播，挑完这一下要还回来
            second.switchTo(path, src);
            if (src != null && !src.isEmpty()) dualList = new ArrayList<String>(src);
            pickFromCtl = false;
            closePick();
            if (dualView != null) dualView.showBanner(L.t("按键控：下屏 B · 底部快捷条可点 · 菜单开面板"), 1800);
            Toast.makeText(dlgCtx(), L.t("下屏已切换：") + new File(path).getName(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 当前选片来源对应的整份清单（换片时一起交给 B，上一曲/下一曲才不会跑错清单）。 */
    private List<String> pickSourceList() {
        if (pickSource == 0) return dualList;
        if (pickSource == 1) {
            if (pickListIdx >= 0 && pickListIdx < lists.size()) return lists.get(pickListIdx).paths;
            return null;
        }
        // 本机目录：把这个文件夹里的视频按和列表里完全一样的顺序拼成清单
        File dir = pickDir == null ? Environment.getExternalStorageDirectory() : pickDir;
        File[] fs = dir.listFiles();
        List<File> vids = new ArrayList<File>();
        if (fs != null) {
            for (File f : fs) {
                if (f.getName().startsWith(".")) continue;
                if (!f.isDirectory() && isVideo(f)) vids.add(f);
            }
        }
        Collections.sort(vids, new Comparator<File>() {
            public int compare(File a, File b) { return Sort.natural(a.getName(), b.getName()); }
        });
        List<String> out = new ArrayList<String>();
        for (File f : vids) out.add(f.getAbsolutePath());
        return out;
    }

    private void pickGoBack() {
        if (pickSource == 1 && pickListIdx >= 0) {
            pickListIdx = -1;
            pickSel = 0;
            renderBottom(0);
        } else if (pickSource == 2 && pickDir != null) {
            File p = pickDir.getParentFile();
            if (p != null && p.canRead() && !isRoot(p)) {
                pickDir = p;
                pickSel = 0;
                renderBottom(0);
            } else {
                cancelPickOrBackToDual();
            }
        } else {
            cancelPickOrBackToDual();
        }
    }

    /** 选片台的最外层按返回：从控制台进来的回控制台；在双源里按 X 换片的，收起列表回 B 画面。 */
    private void cancelPickOrBackToDual() {
        if (pickFromCtl) {
            pickFromCtl = false;
            onExitDual();                    // 取消给下屏选片 → 回控制台（B 从没开播，直接释放）
            android.util.Log.i("DualPlayer", "pick cancelled from ctl -> back to control view");
            return;
        }
        closePick(true);
    }

    private void pickSourceMenu() {
        final String[] names = {L.t("当前片单"), L.t("其他片单"), L.t("本机目录")};
        AlertDialog dlg = new AlertDialog.Builder(dlgCtx())
                .setTitle(L.t("下屏 B 从哪里选片"))
                .setSingleChoiceItems(names, pickSource, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        pickSource = which;
                        pickListIdx = -1;
                        pickDir = Environment.getExternalStorageDirectory();
                        pickSel = 0;
                        d.dismiss();
                        renderBottom(0);
                    }
                })
                .setNegativeButton(L.t("取消"), null)
                .create();
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) { modalOpen = false; }
        });
        modalOpen = true;
        dlg.show();
    }

    private void openPick() {
        if (!dualMode || second == null) return;
        bPickMode = true;
        pickSel = 0;
        renderBottom(0);
    }

    private void closePick() { closePick(false); }

    /**
     * 收起选片列表。showPanel=true 时顺手把控制条展开——从选片列表按返回时用这个，
     * 让用户一眼看到「⇤ 回控制台」，不会再出现「回到画面后不知道怎么退双源」。
     */
    private void closePick(boolean showPanel) {
        bPickMode = false;
        pickFromCtl = false;
        pickScreen = null;
        if (BottomActivity.instance != null) BottomActivity.instance.hidePick();
        renderBottom(0);
        if (dualView != null) dualView.setPanelOpen(showPanel);
    }

    private String nowTitle() {
        return player == null ? null : player.currentTitle();
    }

    private String headerTitle() {
        if (page == PAGE_KIDPICK) {
            if ("new_folderlist".equals(kidPickAfter)) return L.t("选择文件夹当片单");
            if ("kidlists".equals(kidPickAfter)) return L.t("添加儿童片单");
            return L.t("选择儿童文件夹");
        }
        if (page == PAGE_KIDLISTS) return L.t("儿童片单（") + KidMode.folders(this).size() + L.t(" 个）");
        if (page == PAGE_DIR) {
            if (adding && addTarget != null) return L.t("添加到「") + addTarget.name + "」";
            if (isStorageRoot(current)) return L.t("选择存储");
            if (current == null) return "";
            if (isVolumeRoot(current)) return volumeLabel(current);
            return current.getName();
        }
        if (page == PAGE_LIST) {
            String n = curList == null ? "" : curList.name;
            return editing ? L.t("编辑：") + n : n;
        }
        return L.t("我的列表");
    }

    private String headerSub() {
        if (page == PAGE_KIDLISTS) {
            int n = KidMode.folders(this).size();
            return n + L.t(" 个文件夹片单 · 孩子能看到的就是这些文件夹里的视频");
        }
        if (page == PAGE_KIDPICK) {
            if (current == null) return "";
            if (isStorageRoot(current)) return L.t("内部存储 / TF 卡");
            if (isVolumeRoot(current)) return volumeLabel(current);
            return current.getAbsolutePath();
        }
        if (page == PAGE_DIR) {
            if (isStorageRoot(current)) return L.t("内部存储 / TF 卡 · 进入后选文件夹");
            int d = 0, v = 0;
            for (File f : entries) {
                if (f.isDirectory()) d++;
                else v++;
            }
            if (adding) return L.t("点视频就加进列表 · 点文件夹继续往下");
            String loc = current == null ? "" : (isVolumeRoot(current) ? volumeLabel(current)
                    : current.getAbsolutePath());
            return d + L.t(" 个文件夹 · ") + v + L.t(" 个视频") + (loc.isEmpty() ? "" : " · " + loc);
        }
        if (page == PAGE_LIST) {
            if (curList == null) return "";
            if (selMode || editing) {
                return L.t("共 ") + curList.paths.size() + L.t(" 集 · ") + (selSet.isEmpty()
                        ? L.t("A 勾选 · X 移除当前 · 底栏批量移除")
                        : L.t("已勾 ") + selSet.size() + L.t(" 集 · X 或底栏「🗑」移除"));
            }
            if (!listQuery.isEmpty()) {
                return L.t("搜索「") + listQuery + L.t("」· 匹配 ") + matchedListCount(listQuery)
                        + " / " + curList.paths.size() + L.t(" 集 · 顶栏「✕ 清除」恢复全部");
            }
            return curList.paths.size() + L.t(" 集");
        }
        if (kidMode && page == PAGE_HOME) return L.t("儿童模式 · ") + rows.size() + L.t(" 个片单");
        if (selMode) {
            return lists.size() + L.t(" 个列表 · ") + (selSet.isEmpty()
                    ? L.t("点行勾选，底部批量删除") : L.t("已勾 ") + selSet.size() + L.t(" 个"));
        }
        return lists.size() + L.t(" 个列表");
    }

    private String backText() {
        if (page == PAGE_KIDLISTS) return L.t("← 设置");
        if (page == PAGE_KIDPICK) {
            if (isStorageRoot(current)) return L.t("取消");
            if (isVolumeRoot(current)) return storageVolumes().size() > 1 ? L.t("⬆ 存储") : L.t("取消");
            return L.t("⬆ 上级");
        }
        if (page == PAGE_DIR) {
            if (adding) return L.t("← 返回");
            if (isStorageRoot(current)) return L.t("← 列表");
            if (isVolumeRoot(current)) return storageVolumes().size() > 1 ? L.t("⬆ 存储") : L.t("← 列表");
            return L.t("⬆ 上级");
        }
        if (page == PAGE_LIST) return editing ? "" : L.t("← 列表");
        return "";
    }

    /** 顶栏按钮：首页「存储 / 说明 / 新建」；目录「存储 / 排序 / 存为列表」；片单「全播 / 编辑 / 排序」；编辑态「撤销 / 全选 / 完成」。 */
    private String[] topActions() {
        if (page == PAGE_KIDLISTS) return new String[]{L.t("＋ 添加")};
        if (page == PAGE_KIDPICK) {
            if (isStorageRoot(current)) return new String[]{L.t("✓ 选当前文件夹")};
            // 卷根（TF 卡 / 内部存储最顶层）不能直接当片单：按钮不显示，标题栏提示已说明「按 A 进文件夹」
            if (isVolumeRoot(current)) return new String[]{L.t("存储")};
            return new String[]{L.t("存储"), L.t("✓ 选当前文件夹")};
        }
        if (page == PAGE_HOME) {
            // 儿童入口已归位到首页场景层，这里不再重复放按钮（避免「模式散落」）
            return selMode ? new String[]{L.t("全选"), L.t("完成")} : new String[]{L.t("存储"), L.t("说明"), L.t("☑ 多选"), L.t("＋ 新建")};
        }
        if (page == PAGE_DIR) {
            if (isStorageRoot(current)) return adding ? new String[]{L.t("✓ 完成")} : new String[0];
            if (adding) return new String[]{L.t("存储"), L.t("✓ 完成")};
            // 卷根只做「往下进文件夹」：不显示「＋存为列表」。
            // v1.93 修复：以前在 TF 卡根 / 内部存储根也能点「＋存为列表」，会建出一张
            // 以卷 UUID（00000000-…-0001）命名、把整张卡视频全塞进去的大杂烩片单。
            if (isVolumeRoot(current)) return new String[]{"⇅"};
            return new String[]{L.t("存储"), "⇅", L.t("＋存为列表")};
        }
        // 片单：编辑态本身就是多选态（行首 ☐ 勾选，底部批量移除）
        if (selMode || editing) {
            return undoBatches.isEmpty()
                    ? new String[]{L.t("全选"), L.t("完成")}
                    : new String[]{L.t("↩ 撤销"), L.t("全选"), L.t("完成")};
        }
        if (page == PAGE_LIST) {
            if (!listQuery.isEmpty()) {
                return new String[]{L.t("▶ 全播"), L.t("▤ 编辑"), L.t("搜索"), L.t("✕ 清除")};
            }
            if (!kidMode && curList != null && curList.paths.size() >= 12) {
                return new String[]{L.t("▶ 全播"), L.t("▤ 编辑"), "⇅", L.t("搜索")};
            }
        }
        return new String[]{L.t("▶ 全播"), L.t("▤ 编辑"), "⇅"};
    }

    private String toolText() {
        if (page == PAGE_LIST && editing && curList != null) return L.t("＋ 添加视频到列表");
        if (page == PAGE_HOME && selMode) return L.t("☑ 全选 ") + rows.size() + L.t(" 个列表");
        if (page == PAGE_DIR && adding && addTarget != null) {
            if (isStorageRoot(current)) return null;   // 正在「选存储」这一层，不显示已加入
            return L.t("✓ 已加入 ") + addTarget.paths.size() + L.t(" 集 · 点这里回到列表");
        }
        return null;
    }

    /** 底部第二个按钮：多选时的「🗑 删除选中的 N 项」。 */
    private String toolText2() {
        if (!selMode) return null;
        int n = selSet.size();
        if (page == PAGE_HOME) return n > 0 ? L.t("🗑 删除这 ") + n + L.t(" 个列表") : L.t("🗑 删除列表（先勾选）");
        if (page == PAGE_LIST) return n > 0 ? L.t("🗑 移除这 ") + n + L.t(" 集") : L.t("🗑 移除（先勾选）");
        return null;
    }

    /* ---------------- v1.88：片单内搜索（中文 / 拼音全拼 / 首字母） ---------------- */

    /** 为片名建立搜索索引：原文 + 全拼（仅 a-z0-9） + 拼音首字母（含数字）。 */
    private String searchIndex(String name) {
        return SearchText.index(name);
    }

    private boolean searchMatch(String name, String q) {
        return SearchText.match(name, q);
    }

    private int matchedListCount(String q) {
        if (curList == null) return 0;
        int n = 0;
        for (String p : curList.paths) {
            if (searchMatch(new File(p).getName(), q)) n++;
        }
        return n;
    }

    private void updateSearchPreview() {
        if (searchView == null) return;
        String q = SearchText.norm(searchView.query());
        List<File> src = new ArrayList<File>();
        if (searchHome) {
            if (shelf != null) src = shelf.allEpisodes();
        } else if (curList != null) {
            for (String p : curList.paths) src.add(new File(p));
        }
        List<String> pv = new ArrayList<String>();
        int n = 0;
        for (File f : src) {
            String nm = f.getName();
            if (q.isEmpty() || searchMatch(nm, q)) {
                n++;
                if (pv.size() < 4) pv.add(nm);
            }
        }
        searchView.setMatches(pv, n, src.size());
    }

    private final SearchPadView.Listener searchPadListener = new SearchPadView.Listener() {
        public void onQueryChanged(String q) {
            updateSearchPreview();
        }

        public void onConfirm(String q) {
            String nq = SearchText.norm(q);
            boolean home = searchHome;
            if (home) {
                shelfQuery = nq;
                closeSearchPad();
                if (shelf != null) shelf.setFilter(nq);
                if (nq.isEmpty()) {
                    toast(L.t("已显示全部集"));
                    return;
                }
                int n = shelf == null ? 0 : shelf.episodeCount();
                toast(n > 0 ? L.t("搜索「") + nq + L.t("」：找到 ") + n + L.t(" 集")
                        : L.t("没有找到匹配「") + nq + L.t("」的集"));
                return;
            }
            listQuery = nq;
            closeSearchPad();
            selectedPos = 0;
            renderBottom(0);
            if (!listQuery.isEmpty()) {
                int n = (curList == null) ? 0 : matchedListCount(listQuery);
                toast(n > 0 ? L.t("搜索「") + listQuery + L.t("」：找到 ") + n + L.t(" 集")
                        : L.t("没有找到匹配「") + listQuery + L.t("」的集"));
            }
        }

        public void onCancel() {
            closeSearchPad();
            toast(L.t("已取消搜索"));
        }
    };

    private void openListSearch() {
        if (page != PAGE_LIST || curList == null || editing || selMode) return;
        if (BottomActivity.instance == null) {
            toast(L.t("下屏还没起来，稍等一下再试"));
            return;
        }
        searchOpen = true;
        searchHome = false;
        searchView = BottomActivity.instance.showSearchPad(searchPadListener);
        if (searchView == null) {
            searchOpen = false;
            return;
        }
        searchView.reset(curList.name, listQuery);
        updateSearchPreview();
        android.util.Log.i("DualPlayer", "search open list=" + curList.name + " n=" + curList.paths.size());
    }

    /** 首页网格的片单搜索：键盘叠在匣子双栏上，确认后只留匹配的集（v1.88）。 */
    private void openShelfSearch() {
        if (page != PAGE_HOME || shelf == null || kidMode || shelf.selMode()) return;
        if (BottomActivity.instance == null) {
            toast(L.t("下屏还没起来，稍等一下再试"));
            return;
        }
        searchOpen = true;
        searchHome = true;
        searchView = BottomActivity.instance.showSearchPad(searchPadListener);
        if (searchView == null) {
            searchOpen = false;
            searchHome = false;
            return;
        }
        searchView.reset(shelf.currentPlaylistName(), shelfQuery);
        updateSearchPreview();
        android.util.Log.i("DualPlayer", "search open shelf=" + shelf.currentPlaylistName()
                + " n=" + shelf.allEpisodes().size() + " q=" + shelfQuery);
    }

    /** 清掉首页网格的搜索过滤（B 键 / 离开首页时调用）。 */
    private void clearShelfSearch(boolean say) {
        boolean had = !shelfQuery.isEmpty() || (shelf != null && shelf.filter().length() > 0);
        shelfQuery = "";
        if (shelf != null) shelf.setFilter("");
        if (say && had) {
            toast(L.t("已清除搜索"));
            updateIdle();
        }
    }

    private void closeSearchPad() {
        searchOpen = false;
        searchHome = false;
        searchView = null;
        if (BottomActivity.instance != null) BottomActivity.instance.hideSearchPad();
    }

    private void fillRows() {
        rows.clear();
        if (page == PAGE_KIDLISTS) {
            for (FolderPlaylists.Item it : KidMode.folders(this)) {
                // v2.12：主线程只查缓存，没有就后台统计（cachedDirCount）
                int n = cachedDirCount(new File(it.path));
                ListScreen.Row r = new ListScreen.Row("📁", it.name,
                        n >= 0 ? n + L.t(" 部视频 · 跟着文件夹自动更新") : L.t("正在统计…"), it.path);
                r.actions = new String[]{L.t("改名"), "✕"};
                rows.add(r);
            }
            if (rows.isEmpty()) {
                ListScreen.Row r = new ListScreen.Row("", L.t("还没有儿童片单"),
                        L.t("点右上「＋ 添加」选一个文件夹（内部存储或 TF 卡都行）"), null);
                r.dim = true;
                rows.add(r);
            }
        } else if (page == PAGE_KIDPICK) {
            if (isStorageRoot(current)) {          // 先选内部存储还是 TF 卡
                addVolumeRows();
            } else {
                File[] fs = current == null ? null : current.listFiles();
                List<File> dirs = new ArrayList<File>();
                if (fs != null) {
                    for (File f : fs) {
                        if (f.getName().startsWith(".")) continue;
                        if (f.isDirectory()) dirs.add(f);
                    }
                }
                Collections.sort(dirs, new Comparator<File>() {
                    public int compare(File a, File b) {
                        return Sort.natural(a.getName(), b.getName());
                    }
                });
                for (File f : dirs) {
                    int n = cachedDirCount(f);     // v2.12：不再主线程扫盘
                    ListScreen.Row r = new ListScreen.Row("📁", f.getName(),
                            n > 0 ? n + L.t(" 个视频 ›") : L.t("文件夹 ›"), f);
                    r.dir = true;
                    rows.add(r);
                }
                if (dirs.isEmpty()) {
                    ListScreen.Row r = new ListScreen.Row("", L.t("这里没有子文件夹"),
                            L.t("点右上「✓ 选当前文件夹」就用现在所在的文件夹"), null);
                    r.dim = true;
                    rows.add(r);
                }
            }
        } else if (page == PAGE_HOME) {
            // 首页只列普通模式的片单（儿童模式走独立动画墙，不经过这里）
            for (int i = 0; i < lists.size(); i++) {
                Library.Item it = lists.get(i);
                ListScreen.Row r = new ListScreen.Row("🎞", it.name, it.paths.size() + L.t(" 集"), Integer.valueOf(i));
                r.dir = true;
                r.card = true;
                r.actions = selMode ? null : new String[]{"⋯"};
                r.checked = selMode && selSet.contains(i);
                rows.add(r);
            }
            if (lists.isEmpty()) {
                ListScreen.Row r = new ListScreen.Row("", L.t("还没有列表"),
                        L.t("顶栏「新建」可以建一个"), null);
                r.dim = true;
                r.card = true;
                rows.add(r);
            }
        } else if (page == PAGE_DIR) {
            if (isStorageRoot(current)) {          // 选存储页：内部存储 / TF 卡
                addVolumeRows();
            } else {
                for (File f : entries) {
                    if (f.isDirectory()) {
                        int n = cachedDirCount(f);    // v2.12：不再主线程扫盘
                        ListScreen.Row r = new ListScreen.Row("📁", f.getName(),
                                n > 0 ? n + L.t(" 个视频 ›") : L.t("文件夹 ›"), f);
                        r.dir = true;
                        rows.add(r);
                    } else {
                        boolean in = adding && addTarget != null
                                && addTarget.paths.contains(f.getAbsolutePath());
                        ListScreen.Row r = new ListScreen.Row("🎬", f.getName(),
                                in ? L.t("✓ 已加入") : mb(f.length()), f);
                        if (!kidMode && !adding && !selMode) r.actions = new String[]{L.t("收")};
                        rows.add(r);
                    }
                }
                if (entries.isEmpty()) {
                    ListScreen.Row r = new ListScreen.Row("", L.t("这里没有视频或文件夹"), "", null);
                    r.dim = true;
                    rows.add(r);
                }
            }
        } else {
            if (curList != null) {
                String q = (editing || selMode) ? "" : listQuery;
                for (int i = 0; i < curList.paths.size(); i++) {
                    String p = curList.paths.get(i);
                    File f = new File(p);
                    String name = f.getName();
                    if (!q.isEmpty() && !searchMatch(name, q)) continue;
                    String sub = f.canRead() ? mb(f.length()) : L.t("已移动或删除");
                    ListScreen.Row r = new ListScreen.Row("🎬", name, sub, p);
                    if (!f.canRead()) r.dim = true;
                    r.checked = selMode && selSet.contains(i);
                    if (editing) r.actions = new String[]{"↑", "↓", "✕"};
                    else if (!kidMode && !selMode) r.actions = new String[]{L.t("收")};
                    rows.add(r);
                }
                if (curList.paths.isEmpty()) {
                    ListScreen.Row r = new ListScreen.Row("", L.t("这个列表是空的"),
                            editing ? L.t("下面点「＋ 添加视频到列表」") : L.t("点「▤ 编辑」→ 添加视频"), null);
                    r.dim = true;
                    rows.add(r);
                } else if (rows.isEmpty()) {
                    ListScreen.Row r = new ListScreen.Row("", L.t("没有匹配「") + listQuery + L.t("」的集"),
                            L.t("按顶栏「搜索」改关键词，或点「✕ 清除」显示全部"), null);
                    r.dim = true;
                    rows.add(r);
                }
            }
        }
        if (selectedPos >= rows.size()) selectedPos = rows.size() - 1;
        if (selectedPos < 0) selectedPos = 0;
    }

    private void updateIdle() {
        if (stageView == null) return;
        // 儿童休息 / 时间锁：上屏切到对应画面（即使刚才在放片，也盖掉视频画面）
        if (kidMode && kidResting) {
            stageView.setVideoActive(false);
            stageView.setKidBlock(true, L.t("该休息一下啦"), L.t("让眼睛看看远处、眨眨眼\n休息结束会自动继续播放"), 0);
            return;
        }
        if (kidMode && kidLockReason != 0) {
            stageView.setVideoActive(false);
            if (kidLockReason == 1) {
                stageView.setKidBlock(false, L.t("今天的时间用完啦"), L.t("明天再来吧\n请家长输入密码（或明天再来看）"), 1);
            } else {
                stageView.setKidBlock(false, L.t("现在不是看片时间"), L.t("到了可看时段再来看吧 · 可看 ") + KidMode.windowLabel(this), 2);
            }
            return;
        }
        // 正在播放：上屏是视频画面，舞台只在按键时浮出 3 秒信息条
        if (playing && player != null) {
            stageView.setVideoActive(true);
            return;
        }
        stageView.setVideoActive(false);

        if (page == PAGE_SCENE) {
            stageView.setIdle(kidMode ? L.t("儿童模式 · 选片看片") : L.t("选一个场景开始"),
                    kidMode ? L.t("←→↑↓ 选卡 · A 确认\nB 返回") : L.t("←→↑↓ 选场景 · A 进入\n右上角「退出软件」"));
            return;
        }
        if (page == PAGE_HOME || page == PAGE_KID) {
            ShelfView.FocusInfo fi = shelf == null ? null : shelf.focusedInfo();
            if (fi != null) {
                String meta = fi.dur.isEmpty() ? "" : L.t("时长 ") + fi.dur;
                if (fi.watched) meta = meta.isEmpty() ? L.t("已看") : meta + " · " + L.t("已看");
                String hint = kidMode ? L.t("A 播放 · B 返回 · 在下方继续挑选")
                        : (shelf != null && shelf.selMode()
                                ? L.t("多选片单 · A 勾选/取消 · X 全选 · Y 删除选中 · B 完成")
                                : L.t("A 播放 · X 片单菜单（可删除） · Y 搜索 · B 返回"));
                stageView.setBrowse(fi.cover, fi.title,
                        (fi.index + 1) + " / " + fi.total + (fi.dur.isEmpty() ? "" : " · " + fi.dur),
                        meta, fi.playlist, fi.index, fi.total, shelf.comingTitles(3), hint, L.t("静帧预览"));
                return;
            }
            int n = shelf == null ? 0 : shelf.playlistCount();
            stageView.setIdle((kidMode ? L.t("儿童片单 · ") : L.t("我的列表 · ")) + n + L.t(" 张片单"),
                    kidMode ? L.t("在下方屏幕选一部动画 · A 播放") : L.t("在下方屏幕选片单和封面 · A 播放"));
            return;
        }
        if (page == PAGE_LIST && selectedPos >= 0 && selectedPos < rows.size()) {
            ListScreen.Row row = rows.get(selectedPos);
            if (!row.dim) {
                java.util.List<String> next = new java.util.ArrayList<String>();
                for (int i = selectedPos + 1; i < rows.size() && next.size() < 3; i++) {
                    next.add(rows.get(i).label);
                }
                String pl = editing ? L.t("编辑 · ") + headerTitle() : headerTitle();
                // v1.94：把「删单集 / 多选删」的按键写清楚，别让用户摸黑
                String phint;
                if (editing) {
                    phint = selSet.isEmpty()
                            ? L.t("A 勾选 · X 移除这集 · 底栏「🗑」批量移除 · B 完成")
                            : L.t("已勾 ") + selSet.size() + L.t(" 集 · X 或底栏「🗑」移除 · A 取消勾选");
                } else {
                    phint = L.t("A 播放 · Y 编辑（删单集 / 多选删） · B 返回");
                }
                stageView.setBrowse(null, row.label == null ? "" : row.label,
                        (selectedPos + 1) + " / " + rows.size() + (row.sub == null ? "" : " · " + row.sub),
                        "", pl, selectedPos, rows.size(), next,
                        phint, L.t("预览"));
                return;
            }
            stageView.setIdle(headerTitle(), headerSub() + L.t("\n在下方屏幕选一集"));
            return;
        }
        if (page == PAGE_DIR && selectedPos >= 0 && selectedPos < rows.size()) {
            ListScreen.Row row = rows.get(selectedPos);
            if (!row.dim && row.tag instanceof File && !((File) row.tag).isDirectory()) {
                java.util.List<String> next = new java.util.ArrayList<String>();
                for (int i = selectedPos + 1; i < rows.size() && next.size() < 3; i++) {
                    ListScreen.Row r2 = rows.get(i);
                    if (r2.tag instanceof File && !((File) r2.tag).isDirectory()) next.add(r2.label);
                }
                stageView.setBrowse(null, row.label == null ? "" : row.label,
                        (selectedPos + 1) + " / " + rows.size() + (row.sub == null ? "" : " · " + row.sub),
                        "", headerTitle(), selectedPos, rows.size(), next,
                        (adding ? L.t("A 加入片单") : L.t("A 播放")) + L.t(" · ↑↓ 在下方挑选 · B 返回"), L.t("预览"));
                return;
            }
        }
        String title = headerTitle();
        String sub2 = headerSub();
        String hint = L.t("B 返回 · 在下方屏幕挑选");
        if (page == PAGE_KIDPICK) hint = L.t("A 进入文件夹 · X 选当前文件夹 · B 返回");
        else if (page == PAGE_KIDLISTS) hint = L.t("A 确认 · X 改名 · 右上「＋ 添加」");
        else if (page == PAGE_DIR) hint = isRoot(current)
                ? L.t("A 进入文件夹 · B 返回")
                : L.t("A 进入/播放 · X 收进儿童文件夹 · B 返回");
        stageView.setIdle(title + (sub2.isEmpty() ? "" : " · " + sub2), hint);
    }

    // ================= 儿童守护模式 =================
    // v1.74：儿童模式 = 一个「儿童文件夹」白名单；家长密码只守出口和设置；
    // 时间锁（每日总时长 / 可看时段 / 连续休息）见 KidMode 与 watchTicker。

    /** PIN 键盘回调。 */
    private final KidPinView.Listener kidPinListener = new KidPinView.Listener() {
        @Override
        public void onPin(String pin) {
            handleKidPin(pin);
        }

        @Override
        public void onCancel() {
            int p = kidPinPurpose;
            closeKidPin();
            switch (p) {
                case 3:
                    toast(L.t("已取消退出 · 仍在儿童模式"));
                    break;
                case 1:
                case 2:
                    if ("setup_enter".equals(kidPinAfter)) {
                        kidPinAfter = null;
                        kidSetupDir = null;
                        goScene();
                        toast(L.t("已取消儿童守护设置"));
                    } else {
                        toast(L.t("已取消修改密码"));
                    }
                    break;
                case 5:
                    toast(L.t("已取消打开家长设置"));
                    break;
                case 7:
                    toast(L.t("已取消解锁"));
                    break;
            }
        }
    };

    /** 休息层回调（v1.97）：倒计时结束自动收起并恢复播放，不再弹家长密码。 */
    private final KidRestView.Listener kidRestListener = new KidRestView.Listener() {
        @Override
        public void onRestDone() {
            onKidRestDone();
        }
    };

    /** 时间锁回调：锁屏按 A = 输密码；选择态 = 再给 X 分钟 / 今天解除 / 保持锁定。 */
    private final KidLockView.Listener kidLockListener = new KidLockView.Listener() {
        @Override
        public void onUnlockRequest() {
            openKidPin(7);
        }

        @Override
        public void onChoose(int which, int addMin) {
            if (which == 0) {
                if (addMin <= 0) addMin = 10;
                KidMode.grantTempPass(MainActivity.this, addMin * 60 * 1000L);
                toast(L.t("再给 ") + addMin + L.t(" 分钟 · 到时会再次锁住"));
                unlockKid();
            } else if (which == 1) {
                KidMode.setTodayFree(MainActivity.this, true);
                toast(L.t("今天已解除限制"));
                unlockKid();
            } else {
                int r = KidMode.lockReason(MainActivity.this);
                kidLockReason = r == 0 ? 1 : r;
                showKidLockOverlay(kidLockReason);
            }
        }
    };

    /** 家长设置列表回调。 */
    private final KidSettingsView.Listener kidSettingsListener = new KidSettingsView.Listener() {
        @Override
        public void onItem(int index, int dir) {
            handleKidSettingAction(index, dir);
        }

        @Override
        public void onClose() {
            closeKidSettings();
        }
    };

    /** 匣子双栏（普通模式我的列表 / 儿童模式首页共用）回调。 */
    private final ShelfView.Listener shelfListener = new ShelfView.Listener() {
        @Override
        public void onPlaylistFocus(int index) {
            List<ShelfView.Playlist> ps = shelf == null ? null : shelf.playlists();
            if (ps == null) return;
            if (index >= ps.size()) {          // 「＋ 添加文件夹片单」虚拟项
                if (!kidMode) shelfOpenAddFolder();
                return;
            }
            shelfIndex = index;
            if (!shelfQuery.isEmpty()) {
                shelfQuery = "";
                if (shelf != null) shelf.setFilter("");
            }
            shelfLoadPlaylist(index, false);
            updateIdle();
        }

        @Override
        public void onPlay(int playlistIndex, int episodeIndex) {
            shelfPlay(playlistIndex, episodeIndex);
        }

        @Override
        public void onTopAction(String label) {
            shelfTopAction(label);
        }

        @Override
        public void onSettings() {
            if (kidMode) openKidPin(5);
        }

        @Override
        public void onEpisodeFocus() {
            updateIdle();
        }

        @Override
        public void onNowPlaying() {
            MainActivity.this.onNowPlaying();
        }

        @Override
        public void onResumeWatch() {
            WatchProgress.Entry e = WatchProgress.latest(MainActivity.this);
            if (e == null) {
                toast(L.t("还没有观看记录"));
                return;
            }
            if (kidMode) {
                evaluateKidLock();
                if (kidLockReason != 0) {
                    toast(L.t("现在不能看 · 请家长解锁"));
                    return;
                }
            }
            List<String> pl = new ArrayList<String>();
            if (shelf != null) {
                for (File f : shelf.episodes()) pl.add(f.getAbsolutePath());
            }
            int idx = pl.indexOf(e.path);
            if (idx < 0) {
                pl.clear();
                pl.add(e.path);
                idx = 0;
            }
            startPlayback(e.path, pl, idx);
        }

        @Override
        public void onSearch() {
            openShelfSearch();
        }

        @Override
        public void onSearchClear() {
            clearShelfSearch(true);
        }
    };

    /**
     * v1.97：护眼休息倒计时结束 → 自动收起并恢复刚才为休息暂停的那一路，不再要家长密码。
     * 如果此刻恰好撞上每日时长 / 可看时段锁，则交给时间锁（那时才需要家长密码）。
     */
    private void onKidRestDone() {
        if (!kidResting) return;
        kidResting = false;
        kidWatchSec = 0;
        KidMode.setWatchSec(this, 0);
        if (BottomActivity.instance != null) BottomActivity.instance.hideKidRest();
        boolean heldByRestA = restPausedA, heldByRestB = restPausedB;
        restPausedA = restPausedB = false;
        releaseKidHoldIfUnlocked();
        evaluateKidLock();     // 休息结束如果正好到点/出时段，直接上时间锁
        if (kidLockReason != 0) {
            // 本来休息完该恢复的那一路，现在被时间锁接管：交给解锁时恢复
            kidLockPausedA = heldByRestA;
            kidLockPausedB = heldByRestB;
        } else {
            resumeHeldPlayback(heldByRestA, heldByRestB);
        }
        updateIdle();
        toast(L.t("休息结束 · 已自动继续播放"));
        android.util.Log.i("DualPlayer", "kid rest auto-resumed A=" + heldByRestA + " B=" + heldByRestB
                + " lock=" + kidLockReason);
    }

    private void openKidPin(int purpose) {
        kidPinPurpose = purpose;
        if (purpose == 1) kidPinFirst = null;
        if (BottomActivity.instance == null) {
            BottomActivity.ensureRunning(this);
            toast(L.t("下屏还没起来，稍等一下再试"));
            return;
        }
        KidPinView v = BottomActivity.instance.showKidPin(kidPinListener);
        if (v == null) return;
        kidPinOpen = true;
        switch (purpose) {
            case 1: v.setText(L.t("设置家长密码"), L.t("由你自己设 4 位数字，记牢 · 退出和改设置都要它")); break;
            case 2: v.setText(L.t("再输一次密码"), L.t("确认刚才自己设的 4 位数字")); break;
            case 3: v.setText(L.t("退出儿童模式"), L.t("输入你自己设置的 4 位家长密码")); break;
            case 4: v.setText(L.t("休息结束 · 家长解锁"), L.t("输入 4 位家长密码继续看")); break;
            case 5: v.setText(L.t("家长设置"), L.t("输入 4 位家长密码")); break;
            case 7: v.setText(L.t("家长解锁"), L.t("输入 4 位家长密码，给这次看片放行")); break;
            default: v.setText(L.t("家长密码"), L.t("输入 4 位家长密码")); break;
        }
        android.util.Log.i("DualPlayer", "kid pin open purpose=" + purpose);
    }

    private void closeKidPin() {
        kidPinOpen = false;
        if (BottomActivity.instance != null) BottomActivity.instance.hideKidPin();
        renderBottom(0);
    }

    /** 密码不对：清空重输 + 页内提示。 */
    private void kidPinWrong() {
        KidPinView pv = kidPinViewRef();
        if (pv != null) {
            pv.rewind();
            pv.showError(L.t("密码不对，请重新输入"));
        }
    }

    /** 收到 4 位密码，按用途分支处理。 */
    private void handleKidPin(String pin) {
        switch (kidPinPurpose) {
            case 1:
                kidPinFirst = pin;
                closeKidPin();
                openKidPin(2);
                break;
            case 2:
                if (!pin.equals(kidPinFirst)) {
                    closeKidPin();
                    openKidPin(1);
                    KidPinView pv2 = kidPinViewRef();
                    if (pv2 != null) pv2.showError(L.t("两次输入不一样，请重新设置"));
                    return;
                }
                {
                    String after = kidPinAfter;
                    kidPinAfter = null;
                    closeKidPin();
                    if ("setup_enter".equals(after)) {
                        // v1.77：密码一致 → 先定时间计划（第 3 步），点「开始儿童模式」才落盘进入
                        if (kidSetupDir == null || kidSetupDir.isEmpty()) {
                            toast(L.t("还没选儿童文件夹"));
                            startKidSetup();
                            return;
                        }
                        kidSetupPin = pin;
                        openKidSetupPlan();
                    } else {
                        KidMode.setPin(this, pin);
                        toast(L.t("家长密码已改好"));
                        if (kidSettingsOpen) updateKidSettingsView();
                    }
                }
                break;
            case 3:
                if (!KidMode.check(this, pin)) { kidPinWrong(); return; }
                closeKidPin();
                exitKidMode();
                break;
            case 4:
                if (!KidMode.check(this, pin)) { kidPinWrong(); return; }
                kidResting = false;
                kidWatchSec = 0;
                KidMode.setWatchSec(this, 0);
                if (BottomActivity.instance != null) BottomActivity.instance.hideKidRest();
                closeKidPin();
                updateIdle();
                try { if (restPausedA && player != null) player.toggle(); } catch (Throwable t) { }
                try { if (restPausedB && second != null) second.toggle(); } catch (Throwable t) { }
                restPausedA = restPausedB = false;
                evaluateKidLock();     // 休息解锁后如果正好到点/出时段，直接上时间锁
                toast(L.t("可以继续看了（计时已重置）"));
                break;
            case 5:
                if (!KidMode.check(this, pin)) { kidPinWrong(); return; }
                closeKidPin();
                openKidSettings();
                break;
            case 7:
                if (!KidMode.check(this, pin)) { kidPinWrong(); return; }
                closeKidPin();
                if (BottomActivity.instance != null) {
                    KidLockView lv = BottomActivity.instance.kidLock();
                    if (lv != null) lv.setChoice();
                }
                break;
        }
    }

    /* ---------------- 进入 / 退出 / 首页 ---------------- */

    /** 场景层「儿童守护」：没设好 → 去设置；设好了 → 直接进（不需要密码）。 */
    private void enterKidFlow() {
        if (kidMode) { goKidHome(); return; }
        if (!KidMode.configured(this)) startKidSetup();
        else enterKidMode();
    }

    private void startKidSetup() {
        if (kidMode) return;
        kidSetupDir = null;
        kidPinAfter = null;
        kidPickAfter = "setup";
        toast(L.t("先选一个文件夹当作儿童动画片源"));
        startKidFolderPick(KidMode.dir(this));
    }

    private void enterKidMode() {
        if (!KidMode.configured(this)) {
            toast(L.t("先把儿童片单和家长密码设好"));
            startKidSetup();
            return;
        }
        List<FolderPlaylists.Item> fs = KidMode.folders(this);
        boolean anyDir = false;
        for (FolderPlaylists.Item it : fs) {
            if (new File(it.path).isDirectory()) { anyDir = true; break; }
        }
        if (!anyDir) {
            toast(L.t("儿童片单的文件夹都找不到了，请重新选择"));
            startKidSetup();
            return;
        }
        kidMode = true;
        kidWatchSec = 0;
        KidMode.setWatchSec(this, 0);
        kidResting = false;
        kidLockReason = 0;
        kidLockPausedA = kidLockPausedB = false;
        restPausedA = restPausedB = false;
        setPlayersHold(false);   // v1.97：进入后马上 evaluateKidLock 决定要不要重新挂起
        KidMode.setEnabled(this, true);
        kidClockMin = -1;
        shelfBuiltSig = "___";
        shelfLoadedKey = "";
        shelfIndex = 0;
        goKidHome();
        evaluateKidLock();      // 一进来就已经超时/不在时段 → 直接上锁
        toast(L.t("儿童守护已开启 · 顶部常显时间计划，R2 可改"));
        android.util.Log.i("DualPlayer", "kid mode ON playlists=" + fs.size());
    }

    /** 退出儿童模式（家长密码已验证）。 */
    private void exitKidMode() {
        kidMode = false;
        kidResting = false;
        kidWatchSec = 0;
        KidMode.setEnabled(this, false);
        KidMode.setWatchSec(this, 0);
        kidLockReason = 0;
        kidSettingsOpen = false;
        kidSettingsView = null;
        if (BottomActivity.instance != null) {
            BottomActivity.instance.hideKidRest();
            BottomActivity.instance.hideKidLock();
            BottomActivity.instance.hideKidSettings();
        }
        boolean a = kidLockPausedA || restPausedA, b = kidLockPausedB || restPausedB;
        kidLockPausedA = kidLockPausedB = false;
        restPausedA = restPausedB = false;
        setPlayersHold(false);   // v1.97：退出儿童模式解除挂起，再恢复被暂停的那几路
        resumeHeldPlayback(a, b);
        goScene();
        toast(L.t("已退出儿童模式"));
        android.util.Log.i("DualPlayer", "kid mode OFF");
    }

    /** 儿童模式首页：匣子双栏（左儿童片单匣 + 右动画卡片墙）。 */
    private void goKidHome() {
        page = PAGE_KID;
        showCtl = false;
        editing = false;
        adding = false;
        selMode = false;
        selSet.clear();
        sceneView = null;
        renderBottom(0);
    }

    /* ---------------- 匣子双栏（普通模式我的列表 / 儿童模式首页） ---------------- */

    /** 文件夹片单的部数（列表页角标用，快速估算：最多数到 400）。 */
    private int folderCount(String path) {
        if (path == null || path.isEmpty()) return 0;
        return FolderPlaylists.count(new File(path));
    }

    /** 按当前模式拼出片单匣：儿童模式 = 儿童文件夹片单；普通模式 = 文件夹片单 + 手动片单。 */
    private List<ShelfView.Playlist> buildShelfPlaylists() {
        List<ShelfView.Playlist> out = new ArrayList<ShelfView.Playlist>();
        if (kidMode) {
            for (FolderPlaylists.Item it : KidMode.folders(this)) {
                ShelfView.Playlist p = new ShelfView.Playlist();
                p.kind = 0;
                p.kid = true;
                p.name = it.name;
                p.path = it.path;
                p.count = folderCount(it.path);
                out.add(p);
            }
            return out;
        }
        for (FolderPlaylists.Item it : FolderPlaylists.load(this)) {
            ShelfView.Playlist p = new ShelfView.Playlist();
            p.kind = 0;
            p.kid = false;
            p.name = it.name;
            p.path = it.path;
            p.count = folderCount(it.path);
            out.add(p);
        }
        for (int i = 0; i < lists.size(); i++) {
            Library.Item li = lists.get(i);
            ShelfView.Playlist p = new ShelfView.Playlist();
            p.kind = 1;
            p.ref = i;
            p.name = li.name;
            p.count = li.paths.size();
            out.add(p);
        }
        return out;
    }

    private String shelfSignature(List<ShelfView.Playlist> ps) {
        StringBuilder sb = new StringBuilder();
        sb.append(kidMode ? "K|" : "N|");
        for (ShelfView.Playlist p : ps) {
            sb.append(p.kind).append('|').append(p.ref).append('|').append(p.name)
                    .append('|').append(p.path).append('|').append(p.count).append('\n');
        }
        return sb.toString();
    }

    /** 重画匣子：片单表变了就重建；当前片单没载入过就载入节目。 */
    private void refreshShelf(boolean forceEpisodes) {
        if (shelf == null) return;
        List<ShelfView.Playlist> ps = buildShelfPlaylists();
        int idx = shelfIndex;
        if (shelfSelectOnce >= 0 && shelfSelectOnce < ps.size()) {
            idx = shelfSelectOnce;
            shelfSelectOnce = -1;
        }
        if (idx < 0 || idx >= ps.size()) idx = 0;
        shelfIndex = idx;
        shelf.setPlaylists(ps, idx);
        shelf.setKidMode(page == PAGE_KID);
        if (page == PAGE_KID) shelf.setKidChip(kidLimitChip());
        shelf.setNowPlaying(playing ? nowTitle() : null,
                playing && player != null ? player.currentPath() : null);
        shelf.refreshSeen();   // v1.98：回到片单时刷新「已看」标记 / 未看完的进度条
        WatchProgress.Entry rp = WatchProgress.latest(MainActivity.this);
        String rl = "";
        if (rp != null && rp.path != null) {
            rl = WatchProgress.timeText(rp.posMs) + " · " + new File(rp.path).getName();
        }
        shelf.setResumeLabel(rl);
        String sig = shelfSignature(ps);
        boolean listChanged = !sig.equals(shelfBuiltSig);
        if (listChanged) shelfBuiltSig = sig;
        if (idx < ps.size()) {
            boolean need = forceEpisodes || listChanged || !shelf.loadedFor(idx);
            if (need) shelfLoadPlaylist(idx, forceEpisodes || listChanged);
            else shelf.invalidate();
        } else {
            shelf.invalidate();
        }
    }

    /** 载入第 idx 张片单的节目：手动片单直接读路径，文件夹片单后台扫描（含子文件夹）。 */
    private void shelfLoadPlaylist(final int idx, boolean force) {
        if (shelf == null) return;
        List<ShelfView.Playlist> ps = shelf.playlists();
        if (idx < 0 || idx >= ps.size()) return;
        final ShelfView.Playlist p = ps.get(idx);
        final int gen = ++shelfScanGen;
        if (p.kind == 1) {
            if (p.ref < 0 || p.ref >= lists.size()) return;
            List<File> fs = new ArrayList<File>();
            for (String s2 : lists.get(p.ref).paths) fs.add(new File(s2));
            shelfEpisodes = fs;
            shelfLoadedKey = "m:" + p.ref;
            shelfLoadedAt = System.currentTimeMillis();
            shelf.setEpisodes(fs, idx);
            maybeShelfAutoPlay();
            updateIdle();
            return;
        }
        final String key = "f:" + p.path;
        if (!force && key.equals(shelfLoadedKey)
                && System.currentTimeMillis() - shelfLoadedAt < 2000) {
            shelf.setEpisodes(new ArrayList<File>(shelfEpisodes), idx);
            maybeShelfAutoPlay();
            return;
        }
        shelf.setLoading(idx, p.path);
        new Thread(new Runnable() {
            public void run() {
                final List<File> fs = FolderPlaylists.scan(new File(p.path));
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (isFinishing() || isDestroyed() || gen != shelfScanGen) return;
                        shelfEpisodes = fs;
                        shelfLoadedKey = key;
                        shelfLoadedAt = System.currentTimeMillis();
                        if (shelf != null) {
                            shelf.setEpisodes(fs, idx);
                            shelf.setCount(idx, fs.size());
                        }
                        maybeShelfAutoPlay();
                        updateIdle();
                        android.util.Log.i("DualPlayer", "shelf scan: " + fs.size() + " in " + p.path);
                    }
                });
            }
        }, "ShelfScan").start();
    }

    private void maybeShelfAutoPlay() {
        if (!shelfAutoPlay) return;
        shelfAutoPlay = false;
        if (shelfEpisodes.isEmpty()) {
            toast(L.t("这张片单里还没有视频"));
            return;
        }
        shelfPlay(shelfIndex, 0);
    }

    /** 播当前片单的第 epIndex 集，队列 = 整张片单（下一集/上一集在片单内切）。 */
    private void shelfPlay(int playlistIndex, int epIndex) {
        if (shelfEpisodes.isEmpty()) return;
        if (kidMode) {
            evaluateKidLock();
            if (kidLockReason != 0) {
                toast(L.t("现在不能看 · 请家长解锁"));
                return;
            }
        }
        List<File> srcEp = shelfEpisodes;
        if (shelf != null && shelf.filter().length() > 0) {
            List<File> vis = shelf.episodes();
            if (!vis.isEmpty()) srcEp = vis;     // 正搜索过滤：播放/队列只用筛出来的这几集
        }
        int want = Math.max(0, Math.min(epIndex, srcEp.size() - 1));
        File wantFile = srcEp.get(want);
        File target = null;
        List<String> queue = new ArrayList<String>();
        int qi = 0;
        for (File k : srcEp) {
            if (!k.isFile() || !k.canRead()) continue;
            if (kidMode && !isVideo(k)) continue;
            if (target == null && k.equals(wantFile)) {
                target = k;
                qi = queue.size();
            }
            queue.add(k.getAbsolutePath());
        }
        if (target == null) {
            if (!wantFile.canRead()) {
                toast(L.t("这部视频读不到了，检查存储卡或文件夹"));
                return;
            }
            target = wantFile;
            qi = queue.size();
            queue.add(wantFile.getAbsolutePath());
        }
        startPlayback(target.getAbsolutePath(), queue, qi);
    }

    /** 普通模式顶栏按钮（v2.10 双排）：上排 儿童守护 / 家长设置 / 退出软件；下排 存储 / 多选 / 搜索 / 说明 / 新建；多选态：全选 / 完成。 */
    private void shelfTopAction(String label) {
        if (label == null) return;
        if (L.t("存储").equals(label)) openStorageRoot();
        else if (L.t("多选").equals(label) || L.t("☑ 多选").equals(label)) enterShelfSel();
        else if (L.t("搜索").equals(label) || L.t("🔍 搜索").equals(label)) openShelfSearch();
        else if (L.t("说明").equals(label)) openHelp();
        else if (L.t("新建").equals(label) || L.t("＋ 新建").equals(label)) newListMenu();
        else if (L.t("◈ 儿童守护").equals(label)) enterKidFlow();
        else if (L.t("⚙ 家长设置").equals(label)) onKidSettingsClick();
        else if (L.t("✕ 退出软件").equals(label)) confirmQuitFromHome();
        else if (L.t("全选").equals(label)) {
            if (shelf != null) {
                shelf.selectAllToggle();
                updateIdle();
            }
        } else if (L.t("完成").equals(label)) exitShelfSel();
    }

    /**
     * v2.03：首页顶栏「⋯ 更多」——儿童守护从「启动二选一」降级成辅助入口收在这里，
     * 顺带承载「家长设置」和「退出软件」（原先都在场景层卡片/右上角上）。
     */
    private void openShelfMoreMenu() {
        showChoiceDialog(L.t("更多"), new String[]{
                L.t("◈ 儿童守护"),
                L.t("⚙ 家长设置"),
                L.t("✕ 退出软件")
        }, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int which) {
                if (which == 0) enterKidFlow();
                else if (which == 1) onKidSettingsClick();
                else if (which == 2) confirmQuitFromHome();
            }
        });
    }

    /** 首页退出的二次确认（和场景层退出按钮一样是两段确认，防误触）。 */
    private void confirmQuitFromHome() {
        showChoiceDialog(L.t("退出软件？"), new String[]{
                L.t("✕ 确认退出"),
                L.t("取消")
        }, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int which) {
                if (which == 0) onQuitApp();
            }
        });
    }

    /** 片单匣进入多选态（普通模式）：左侧片单匣每行带勾选框；A 勾选 / X 全选 / Y 删除 / B 完成。 */
    private void enterShelfSel() {
        if (kidMode || shelf == null) return;
        shelf.setSelMode(true);
        updateIdle();
        toast(L.t("多选片单 · A 勾选/取消 · X 全选 · Y 删除选中 · B 完成"));
        android.util.Log.i("DualPlayer", "shelf sel mode ON");
    }

    private void exitShelfSel() {
        if (shelf != null) shelf.setSelMode(false);
        updateIdle();
        android.util.Log.i("DualPlayer", "shelf sel mode OFF");
    }

    /** 多选态按 Y：把勾中的片单（文件夹片单 / 手动片单）一次删掉，只删片单不动视频文件。 */
    private void shelfDeleteSelected() {
        if (shelf == null || !shelf.selMode()) return;
        List<ShelfView.Playlist> ps = shelf.playlists();
        List<Integer> idxs = shelf.selectedIndices();
        if (idxs.isEmpty()) {
            toast(L.t("先用 A 勾选要删的片单"));
            return;
        }
        final List<Library.Item> delManual = new ArrayList<Library.Item>();
        final List<String> delFolders = new ArrayList<String>();
        for (int k = 0; k < idxs.size(); k++) {
            int i = idxs.get(k).intValue();
            if (i < 0 || i >= ps.size()) continue;
            ShelfView.Playlist p = ps.get(i);
            if (p.kind == 1) {
                if (p.ref >= 0 && p.ref < lists.size()) delManual.add(lists.get(p.ref));
            } else if (p.path != null && !p.path.isEmpty()) {
                delFolders.add(p.path);
            }
        }
        final int total = delManual.size() + delFolders.size();
        if (total <= 0) return;
        // v1.94：改用下屏选择菜单（↑↓ 选择 · A 确认 · B 取消），触摸也能点
        showChoiceDialog(L.t("删除选中的 ") + total + L.t(" 张片单？"),
                new String[]{L.t("🗑 只删这 ") + total + L.t(" 张片单（不动视频文件）"), L.t("取消")},
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which != 0) return;
                        for (int i = 0; i < delManual.size(); i++) lists.remove(delManual.get(i));
                        if (!delManual.isEmpty()) Library.save(MainActivity.this, lists);
                        for (int i = 0; i < delFolders.size(); i++) {
                            FolderPlaylists.remove(MainActivity.this, delFolders.get(i));
                        }
                        shelfBuiltSig = "___";
                        if (shelf != null) shelf.setSelMode(false);
                        shelfIndex = 0;
                        refreshShelf(true);
                        updateIdle();
                        toast(L.t("已删除 ") + total + L.t(" 张片单"));
                        android.util.Log.i("DualPlayer", "shelf delete selected: manual=" + delManual.size()
                                + " folder=" + delFolders.size());
                    }
                });
    }

    /** X / 菜单键：在片单匣 = 片单菜单；在网格 = 把这一集收进儿童文件夹。 */
    private void shelfContextAction() {
        if (shelf == null || kidMode) return;
        if (shelf.area() == ShelfView.AREA_TOP) {
            shelf.activateTop();
            return;
        }
        if (shelf.area() == ShelfView.AREA_RAIL) {
            int idx = shelf.railFocus();
            if (idx >= shelf.playlistCount()) {
                shelfOpenAddFolder();
                return;
            }
            shelfPlaylistMenu(idx);
            return;
        }
        // 网格里 X 也是「片单菜单」：和底栏提示一致，对当前这张片单操作（播放全部 / 编辑 / 改名 / 移除）
        if (shelf.railFocus() < shelf.playlistCount()) shelfPlaylistMenu(shelf.railFocus());
    }

    private boolean handleShelfKey(int keyCode, int repeatCount) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (dup(keyCode, repeatCount)) return true;
                if (shelf != null && shelf.nav(keyCode)) {
                    updateIdle();
                    return true;
                }
                return false;
            case KeyEvent.KEYCODE_BUTTON_X:
                if (dup(keyCode, repeatCount)) return true;
                if (shelf != null && shelf.selMode()) {   // 多选：X = 全选 / 取消全选
                    shelf.selectAllToggle();
                    updateIdle();
                    return true;
                }
                shelfContextAction();
                return true;
            case KeyEvent.KEYCODE_BUTTON_L1:
                if (dup(keyCode, repeatCount)) return true;
                if (shelf != null && shelf.selMode()) return true;
                if (shelf != null) shelf.cyclePlaylist(-1);
                return true;
            case KeyEvent.KEYCODE_BUTTON_R1:
                if (dup(keyCode, repeatCount)) return true;
                if (shelf != null && shelf.selMode()) return true;
                if (shelf != null) shelf.cyclePlaylist(1);
                return true;
            case KeyEvent.KEYCODE_BUTTON_R2:
                if (kidMode) return false;   // 儿童首页 R2 = 家长设置
                if (dup(keyCode, repeatCount)) return true;
                if (shelf != null && shelf.selMode()) return true;
                if (shelf != null) shelf.randomPlay();
                return true;
            case KeyEvent.KEYCODE_BUTTON_L2:
                if (kidMode) return false;
                if (dup(keyCode, repeatCount)) return true;
                if (shelf != null && shelf.selMode()) return true;
                if (shelf != null) shelf.toggleSort();
                return true;
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (dup(keyCode, repeatCount)) return true;
                if (shelf != null && shelf.selMode()) {   // 多选：Y = 删除选中
                    shelfDeleteSelected();
                    return true;
                }
                if (!kidMode && shelf != null) {          // 普通模式 Y = 打开片单搜索（v1.89）
                    openShelfSearch();
                    return true;
                }
                if (shelf != null && shelf.area() == ShelfView.AREA_TOP) shelf.activateTop();
                else shelfContextAction();
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_BUTTON_START:
                if (dup(keyCode, repeatCount)) return true;
                if (shelf != null && shelf.selMode()) {   // 多选：MENU / START = 删除选中
                    shelfDeleteSelected();
                    return true;
                }
                if (shelf != null && shelf.area() == ShelfView.AREA_TOP) {
                    shelf.activateTop();
                } else {
                    shelfContextAction();
                }
                return true;
        }
        return false;
    }

    /** 普通模式：选一个文件夹当新的文件夹片单（复用选文件夹页）。 */
    private void shelfOpenAddFolder() {
        if (kidMode) return;
        kidPickAfter = "new_folderlist";
        startKidFolderPick(null);
    }

    /** 片单匣上按 X 的片单菜单（普通模式）。 */
    private void shelfPlaylistMenu(final int idx) {
        if (shelf == null) return;
        List<ShelfView.Playlist> ps = shelf.playlists();
        if (idx < 0 || idx >= ps.size()) return;
        final ShelfView.Playlist p = ps.get(idx);
        if (p.kind == 1) {
            final int ref = p.ref;
            showChoiceDialog(L.t("片单「") + p.name + "」",
                    new String[]{L.t("▶ 播放全部"), L.t("▤ 编辑这个列表（增删 / 排序）"), L.t("✎ 重命名"), L.t("🗑 删除列表")},
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            if (which == 0) {
                                shelfIndex = idx;
                                shelfAutoPlay = true;
                                shelfLoadPlaylist(idx, true);
                            } else if (which == 1) {
                                openList(ref);
                                enterEdit();
                            } else if (which == 2) {
                                shelfRenameManual(ref);
                            } else {
                                showDelete(ref);
                            }
                        }
                    });
        } else {
            showChoiceDialog(L.t("文件夹片单「") + p.name + "」",
                    new String[]{L.t("▶ 播放全部"), L.t("📁 在文件夹里浏览"), L.t("✎ 重命名片单"), L.t("✕ 移除这个文件夹片单")},
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            if (which == 0) {
                                shelfIndex = idx;
                                shelfAutoPlay = true;
                                shelfLoadPlaylist(idx, true);
                            } else if (which == 1) {
                                openDir(new File(p.path));
                            } else if (which == 2) {
                                shelfRenameFolder(p.path);
                            } else {
                                shelfRemoveFolder(p);
                            }
                        }
                    });
        }
    }

    private void shelfRenameManual(final int ref) {
        if (ref < 0 || ref >= lists.size()) return;
        final Library.Item it = lists.get(ref);
        final EditText et = new EditText(dlgCtx());
        et.setText(it.name);
        et.setSelection(it.name.length());
        AlertDialog dlg = new AlertDialog.Builder(dlgCtx())
                .setTitle(L.t("重命名列表"))
                .setView(et)
                .setNegativeButton(L.t("取消"), null)
                .setPositiveButton(L.t("确定"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String n = et.getText().toString().trim();
                        if (n.length() == 0) return;
                        it.name = n;
                        Library.save(MainActivity.this, lists);
                        shelfBuiltSig = "___";
                        refreshShelf(false);
                    }
                })
                .create();
        trackPadDlg(dlg, null);
        dlg.show();
    }

    private void shelfRenameFolder(final String path) {
        String cur = new File(path).getName();
        FolderPlaylists.Item old = FolderPlaylists.find(FolderPlaylists.load(this), path);
        if (old != null) cur = old.name;
        final EditText et = new EditText(dlgCtx());
        et.setText(cur);
        et.setSelection(cur.length());
        AlertDialog dlg = new AlertDialog.Builder(dlgCtx())
                .setTitle(L.t("重命名文件夹片单"))
                .setView(et)
                .setNegativeButton(L.t("取消"), null)
                .setPositiveButton(L.t("确定"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        FolderPlaylists.rename(MainActivity.this, path, et.getText().toString());
                        shelfBuiltSig = "___";
                        refreshShelf(false);
                    }
                })
                .create();
        trackPadDlg(dlg, null);
        dlg.show();
    }

    private void shelfRemoveFolder(final ShelfView.Playlist p) {
        // v1.94：统一走下屏选择菜单（↑↓ 选择 · A 确认 · B 取消）
        showChoiceDialog(L.t("移除文件夹片单「") + p.name + "」？",
                new String[]{L.t("✕ 移除这张片单（不动文件夹和视频）"), L.t("取消")},
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which != 0) return;
                        FolderPlaylists.remove(MainActivity.this, p.path);
                        shelfBuiltSig = "___";
                        refreshShelf(false);
                        toast(L.t("已移除文件夹片单「") + p.name + "」");
                        android.util.Log.i("DualPlayer", "remove folder playlist " + p.path);
                    }
                });
    }

    /** 下屏改名/确认框登记：手柄 B 关闭、A 确认；关闭后自动清掉引用。 */
    private void trackPadDlg(final AlertDialog dlg, final Runnable ok) {
        padDlg = dlg;
        padDlgOk = ok;
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) {
                if (padDlg == dlg) {
                    padDlg = null;
                    padDlgOk = null;
                }
            }
        });
    }

    /* ---------------- 儿童片单管理（家长密码后进入） ---------------- */

    private void goKidLists() {
        page = PAGE_KIDLISTS;
        selectedPos = 0;
        selMode = false;
        editing = false;
        adding = false;
        renderBottom(0);
    }

    /** 离开儿童片单管理：回儿童首页/场景层 + 重新打开家长设置。 */
    private void kidListsBack() {
        if (kidMode) goKidHome();
        else goScene();
        openKidSettings();
    }

    private void kidRenameFolderDialog(final String path, String cur) {
        final EditText et = new EditText(dlgCtx());
        et.setText(cur == null ? "" : cur);
        et.setSelection(et.getText().length());
        AlertDialog dlg = new AlertDialog.Builder(dlgCtx())
                .setTitle(L.t("重命名儿童片单"))
                .setView(et)
                .setNegativeButton(L.t("取消"), null)
                .setPositiveButton(L.t("确定"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String n = et.getText().toString().trim();
                        if (n.length() == 0) return;
                        KidMode.renameFolder(MainActivity.this, path, n);
                        KidMode.setEnabled(MainActivity.this, kidMode);
                        renderBottom(0);
                    }
                })
                .create();
        trackPadDlg(dlg, null);
        dlg.show();
    }

    private void kidRemoveFolderDialog(final String path, final String name) {
        if (KidMode.folders(this).size() <= 1) {
            Toast.makeText(dlgCtx(), L.t("至少保留一个儿童片单；要换文件夹请先「＋ 添加」新的再移除这个"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        final Runnable ok = new Runnable() {
            public void run() {
                KidMode.removeFolder(MainActivity.this, path);
                shelfBuiltSig = "___";
                shelfLoadedKey = "";
                selectedPos = Math.max(0, Math.min(selectedPos, rows.size() - 1));
                renderBottom(0);
            }
        };
        AlertDialog dlg = new AlertDialog.Builder(dlgCtx())
                .setTitle(L.t("移除儿童片单「") + name + "」？")
                .setMessage(L.t("只从儿童模式里移除，文件夹和视频都不删。"))
                .setNegativeButton(L.t("取消"), null)
                .setPositiveButton(L.t("移除"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        ok.run();
                    }
                })
                .create();
        trackPadDlg(dlg, ok);
        dlg.show();
    }

    /** 右上角胶囊：今日还能看多久。 */
    private String kidLimitChip() {
        if (KidMode.todayFree(this)) return L.t("今日不限时 · 已解除");
        long pass = KidMode.tempPassUntil(this);
        long now = System.currentTimeMillis();
        if (pass > now) {
            int pm = (int) ((pass - now + 59999) / 60000);
            if (pm < 1) pm = 1;
            return L.t("临时放行 · 还剩 ") + pm + L.t(" 分钟");
        }
        int daily = KidMode.dailyMin(this);
        if (daily <= 0) return L.t("今日不限时");
        int rem = KidMode.dailyRemainingSec(this);
        if (rem <= 0) return L.t("今日时间已用完");
        int m = (rem + 59) / 60;
        return L.t("今日还可看 ") + m + L.t(" 分钟");
    }

    /* ---------------- 时间锁（每日时长 / 可看时段） ---------------- */

    /** v1.97：儿童时间锁 / 护眼休息正在生效 → 两路播放器都必须挂起。 */
    private boolean kidBlocking() {
        return kidMode && (kidLockReason != 0 || kidResting);
    }

    private void setPlayersHold(boolean h) {
        if (player != null) player.setHold(h);
        if (second != null) second.setHold(h);
    }

    /** 锁 / 休息都解除后放开两路播放器的 hold。 */
    private void releaseKidHoldIfUnlocked() {
        if (!kidBlocking()) setPlayersHold(false);
    }

    /** 恢复之前被儿童锁 / 休息按住的那几路（只恢复本来在播的）。 */
    private void resumeHeldPlayback(boolean a, boolean b) {
        try {
            if (a && player != null && !player.isPlaying()) player.toggle();
        } catch (Throwable t) { }
        try {
            if (b && second != null && !second.isPlaying()) second.toggle();
        } catch (Throwable t) { }
    }

    /** 每秒复核：该锁就暂停 + 盖锁层；限制解除（时段到了 / 跨天）自动放行。 */
    private void evaluateKidLock() {
        if (!kidMode) return;
        if (kidSettingsOpen) return;   // 家长正开着设置页改值：先不弹锁，关设置时再按新设置复核
        int r = KidMode.lockReason(this);
        if (r == 0) {
            if (kidLockReason != 0 || (BottomActivity.instance != null && BottomActivity.instance.kidLockShown())) {
                unlockKid();
            }
            return;
        }
        if (r == kidLockReason && BottomActivity.instance != null && BottomActivity.instance.kidLockShown()) return;
        kidLockReason = r;
        if (!kidResting) {
            boolean aPlay = player != null && player.isPlayingRaw();
            boolean bPlay = second != null && second.isPlayingRaw();
            kidLockPausedA = aPlay;
            kidLockPausedB = bPlay;
            // 先挂起再暂停：preparing 中的那一路 prepare 完也不会自己 start
            setPlayersHold(true);
            if (player != null) player.pause();
            if (second != null) second.pause();
            showKidLockOverlay(r);
        }
        updateIdle();
    }

    private void showKidLockOverlay(int r) {
        if (BottomActivity.instance == null) return;
        KidLockView v = BottomActivity.instance.showKidLock(kidLockListener);
        if (v == null) return;
        if (r == 1) {
            int daily = KidMode.dailyMin(this);
            int used = KidMode.usedTodaySec(this);
            v.setLock(1, L.t("今天看够啦"), L.t("明天再来吧，眼睛也要休息一下"),
                    L.t("每日限时 ") + daily + L.t(" 分钟 · 今天已看 ") + (used / 60) + L.t(" 分钟"));
        } else {
            v.setLock(2, L.t("现在不是看片时间"), L.t("到了可看时段再来看吧"),
                    L.t("可看时段 ") + KidMode.windowLabel(this));
        }
        android.util.Log.i("DualPlayer", "kid lock shown reason=" + r);
    }

    /** 解除时间锁（家长放行 / 限制自然解除）：放开 hold，并恢复被锁暂停的那一路。 */
    private void unlockKid() {
        boolean hadLock = kidLockReason != 0
                || (BottomActivity.instance != null && BottomActivity.instance.kidLockShown());
        boolean a = kidLockPausedA, b = kidLockPausedB;
        kidLockReason = 0;
        kidLockPausedA = kidLockPausedB = false;
        if (BottomActivity.instance != null) BottomActivity.instance.hideKidLock();
        releaseKidHoldIfUnlocked();
        if (hadLock) resumeHeldPlayback(a, b);
        if (page == PAGE_KID && shelf != null) {
            shelf.setKidChip(kidLimitChip());
            shelf.invalidate();
        }
        updateIdle();
    }

    /**
     * 护眼休息触发：挂起并暂停播放 + 盖休息层。
     * v1.97：倒计时结束自动恢复（onKidRestDone），不再要家长密码；时间锁仍照旧要密码。
     */
    private void triggerRest() {
        if (kidResting) return;
        kidResting = true;
        pauseForRest();
        if (BottomActivity.instance == null) return;
        if (BottomActivity.instance.showKidRest(kidRestListener) != null) {
            android.util.Log.i("DualPlayer", "kid rest triggered at " + kidWatchSec + "s");
        }
        updateIdle();
    }

    private void pauseForRest() {
        boolean aPlay = player != null && player.isPlayingRaw();
        boolean bPlay = second != null && second.isPlayingRaw();
        restPausedA = aPlay;
        restPausedB = bPlay;
        setPlayersHold(true);
        if (player != null) player.pause();
        if (second != null) second.pause();
    }

    /* ---------------- 家长设置（场景层 → 儿童守护 → 家长设置） ---------------- */

    private void onKidSettingsClick() {
        if (kidMode) return;
        if (!KidMode.configured(this)) {
            startKidSetup();
            return;
        }
        openKidPin(5);
    }

    private void openKidSettings() {
        if (!KidMode.configured(this)) return;
        if (BottomActivity.instance == null) {
            toast(L.t("下屏还没起来，稍等一下再试"));
            return;
        }
        kidSetupPlan = false;
        kidSettingsOpen = true;
        kidSettingsView = BottomActivity.instance.showKidSettings(kidSettingsListener);
        if (kidSettingsView != null) {
            kidSettingsView.resetHeader();
            kidSettingsView.setItems(buildKidSettingItems());
            kidSettingsView.setFocus(0);
        }
        android.util.Log.i("DualPlayer", "kid settings open kidMode=" + kidMode);
    }

    private void closeKidSettings() {
        if (!kidSettingsOpen) return;
        if (kidSetupPlan) {           // 首次设置第 3 步按 B：取消整次设置，不落盘
            cancelKidSetup();
            return;
        }
        kidSettingsOpen = false;
        if (BottomActivity.instance != null) BottomActivity.instance.hideKidSettings();
        kidSettingsView = null;
        android.util.Log.i("DualPlayer", "kid settings closed");
        if (page == PAGE_KIDPICK) {
            // 在选文件夹页（改文件夹途中被 B 关设置）：当作取消这次选文件夹
            kidPickAfter = null;
            if (kidMode) goKidHome(); else goScene();
            return;
        }
        if (kidMode && page == PAGE_SCENE) page = PAGE_KID;   // 儿童态下关设置回动画墙
        renderBottom(0);
        evaluateKidLock();            // 关设置后按最新设置复核时间锁（改完时段/时长不再在设置里被打断）
    }

    private void updateKidSettingsView() {
        if (!kidSettingsOpen || BottomActivity.instance == null) return;
        KidSettingsView v = BottomActivity.instance.kidSettings();
        if (v == null) return;
        int keep = v.focusIndex();
        v.setItems(kidSetupPlan ? buildKidSetupPlanItems() : buildKidSettingItems());
        v.setFocus(keep);
    }

    private List<KidSettingsView.Item> buildKidSettingItems() {
        List<KidSettingsView.Item> out = new ArrayList<KidSettingsView.Item>();
        List<FolderPlaylists.Item> kfs = KidMode.folders(this);
        String kfSub;
        if (kfs.isEmpty()) {
            kfSub = L.t("（还没有设置儿童片单）");
        } else if (kfs.size() == 1) {
            kfSub = kfs.get(0).name + " · " + kfs.get(0).path;
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < kfs.size(); i++) {
                if (i > 0) sb.append(L.t("、"));
                sb.append(kfs.get(i).name);
            }
            kfSub = kfs.size() + L.t(" 个文件夹片单：") + sb;
        }
        out.add(new KidSettingsView.Item(L.t("儿童片单（动画文件夹）"), kfSub, L.t("管理 ›"), false));

        int daily = KidMode.dailyMin(this);
        int usedMin = KidMode.usedTodaySec(this) / 60;
        String dsub;
        if (KidMode.todayFree(this)) dsub = L.t("今日已由家长解除限制（今天看过 ") + usedMin + L.t(" 分钟）");
        else if (daily > 0) dsub = L.t("今日已看 ") + usedMin + " / " + daily + L.t(" 分钟");
        else dsub = L.t("今日已看 ") + usedMin + L.t(" 分钟 · 不设上限");
        out.add(new KidSettingsView.Item(L.t("每日观看时长"), dsub,
                daily <= 0 ? L.t("不限") : daily + L.t(" 分钟"), true));

        int ws = KidMode.winStart(this), we = KidMode.winEnd(this);
        String wl = KidMode.windowLabel(this);
        out.add(new KidSettingsView.Item(L.t("可看时段 · 开始"), wl.isEmpty() ? L.t("不限时段（任何时间都能看）")
                        : L.t("时段外暂停并上锁，需家长密码 · 当前 ") + wl,
                KidMode.timeLabel(ws < 0 || we < 0 ? -1 : ws), true));
        out.add(new KidSettingsView.Item(L.t("可看时段 · 结束"), L.t("半小时步进 · 支持跨零点（如 20:00–07:00）"),
                KidMode.timeLabel(ws < 0 || we < 0 ? -1 : we), true));
        out.add(new KidSettingsView.Item(L.t("连续观看休息"), L.t("连续看到点休息 20 秒，之后自动继续播放"),
                L.t("每 ") + KidMode.restMin(this) + L.t(" 分钟"), true));
        out.add(new KidSettingsView.Item(L.t("修改家长密码"), L.t("换成新的 4 位数字"), L.t("修改 ›"), false));
        out.add(new KidSettingsView.Item(L.t("完成"), kidMode ? L.t("回到儿童片单首页") : L.t("回到场景层"), "", false));
        return out;
    }

    /* ---------------- 首次设置第 3 步：时间计划 ---------------- */

    /** 两次密码设好之后、进儿童模式之前：先把时间计划定下来（以后可在首页 R2 里改）。 */
    private void openKidSetupPlan() {
        if (kidMode) return;
        if (BottomActivity.instance == null) {
            toast(L.t("下屏还没起来，稍等一下再试"));
            return;
        }
        kidSetupPlan = true;
        kidSettingsOpen = true;
        kidSettingsView = BottomActivity.instance.showKidSettings(kidSettingsListener);
        if (kidSettingsView != null) {
            kidSettingsView.setHeader(L.t("第 3 步 · 共 3 步"), L.t("定好时间计划"),
                    L.t("之后在儿童首页按 R2 输家长密码还能改 · 左右调值"),
                    L.t("↑↓ 选择 · ←→ 调整 · A 开始儿童模式 · B 取消设置"));
            kidSettingsView.setItems(buildKidSetupPlanItems());
            kidSettingsView.setFocus(0);
        }
        android.util.Log.i("DualPlayer", "kid setup plan open");
    }

    private List<KidSettingsView.Item> buildKidSetupPlanItems() {
        List<KidSettingsView.Item> out = new ArrayList<KidSettingsView.Item>();
        int daily = KidMode.dailyMin(this);
        out.add(new KidSettingsView.Item(L.t("每日观看总时长"),
                daily <= 0 ? L.t("不设上限（到点也不会锁）") : L.t("到点自动暂停并上锁，需家长密码解锁"),
                daily <= 0 ? L.t("不限") : daily + L.t(" 分钟"), true));
        int ws = KidMode.winStart(this), we = KidMode.winEnd(this);
        String wl = KidMode.windowLabel(this);
        out.add(new KidSettingsView.Item(L.t("可看时段 · 开始"),
                wl.isEmpty() ? L.t("不限时段（任何时间都能看）") : L.t("时段外暂停并上锁 · 当前 ") + wl,
                KidMode.timeLabel(ws < 0 || we < 0 ? -1 : ws), true));
        out.add(new KidSettingsView.Item(L.t("可看时段 · 结束"), L.t("半小时步进 · 支持跨零点（如 20:00–07:00）"),
                KidMode.timeLabel(ws < 0 || we < 0 ? -1 : we), true));
        out.add(new KidSettingsView.Item(L.t("连续观看休息"), L.t("连续看到点休息 20 秒，结束自动继续播放"),
                L.t("每 ") + KidMode.restMin(this) + L.t(" 分钟"), true));
        out.add(new KidSettingsView.Item(L.t("开始儿童模式"), L.t("进儿童片单首页 · 首页顶部常显时间计划，R2 可改"), L.t("A 开始"), false));
        return out;
    }

    /** 时间计划页的按键：0 每日时长 1 可看开始 2 可看结束 3 连续休息 4 开始。 */
    private void handleKidSetupPlanAction(int index, int dir) {
        int delta = dir == 0 ? 1 : dir;
        switch (index) {
            case 0: {
                int cur = KidMode.dailyMin(this);
                int i = 0;
                for (int k = 0; k < KidMode.DAILY_OPTIONS.length; k++) {
                    if (KidMode.DAILY_OPTIONS[k] == cur) { i = k; break; }
                }
                i = (i + delta + KidMode.DAILY_OPTIONS.length) % KidMode.DAILY_OPTIONS.length;
                KidMode.setDailyMin(this, KidMode.DAILY_OPTIONS[i]);
                break;
            }
            case 1:
                KidMode.cycleWindowStart(this, delta);
                break;
            case 2:
                KidMode.cycleWindowEnd(this, delta);
                break;
            case 3: {
                int cur = KidMode.restMin(this);
                int i = 0;
                for (int k = 0; k < KidMode.REST_OPTIONS.length; k++) {
                    if (KidMode.REST_OPTIONS[k] == cur) { i = k; break; }
                }
                i = (i + delta + KidMode.REST_OPTIONS.length) % KidMode.REST_OPTIONS.length;
                KidMode.setRestMin(this, KidMode.REST_OPTIONS[i]);
                break;
            }
            case 4:
                if (dir == 0) finishKidSetup();
                return;
            default:
                return;
        }
        updateKidSettingsView();
        if (BottomActivity.instance != null) {
            KidSettingsView v = BottomActivity.instance.kidSettings();
            if (v != null) v.setFocus(index);
        }
    }

    /** 点「开始儿童模式」：此时才把文件夹 + 密码 + 时间计划正式落盘并进入。 */
    private void finishKidSetup() {
        if (kidSetupDir == null || kidSetupDir.isEmpty() || kidSetupPin == null) {
            toast(L.t("设置步骤丢失，请重新设置"));
            cancelKidSetup();
            return;
        }
        KidMode.setPin(this, kidSetupPin);
        KidMode.setDir(this, kidSetupDir);
        KidMode.setEnabled(this, false);
        kidSetupDir = null;
        kidSetupPin = null;
        kidPinFirst = null;
        kidSetupPlan = false;
        kidSettingsOpen = false;
        if (BottomActivity.instance != null) BottomActivity.instance.hideKidSettings();
        kidSettingsView = null;
        enterKidMode();
    }

    /** 首次设置在时间计划页按 B：整次取消，不留下半套配置。 */
    private void cancelKidSetup() {
        kidSetupPlan = false;
        kidSettingsOpen = false;
        kidSetupDir = null;
        kidSetupPin = null;
        kidPinFirst = null;
        kidPinAfter = null;
        KidMode.setPin(this, "");
        KidMode.setDir(this, "");
        if (BottomActivity.instance != null) BottomActivity.instance.hideKidSettings();
        kidSettingsView = null;
        if (page != PAGE_SCENE) goScene(); else renderBottom(0);
        toast(L.t("已取消儿童守护设置"));
    }

    private void handleKidSettingAction(int index, int dir) {
        if (kidSetupPlan) {
            handleKidSetupPlanAction(index, dir);
            return;
        }
        int delta = dir == 0 ? 1 : dir;
        switch (index) {
            case 0:
                if (dir != 0) return;
                kidSettingsOpen = false;
                if (BottomActivity.instance != null) BottomActivity.instance.hideKidSettings();
                kidSettingsView = null;
                goKidLists();
                return;
            case 1: {
                int cur = KidMode.dailyMin(this);
                int i = 0;
                for (int k = 0; k < KidMode.DAILY_OPTIONS.length; k++) {
                    if (KidMode.DAILY_OPTIONS[k] == cur) { i = k; break; }
                }
                i = (i + delta + KidMode.DAILY_OPTIONS.length) % KidMode.DAILY_OPTIONS.length;
                KidMode.setDailyMin(this, KidMode.DAILY_OPTIONS[i]);
                KidMode.clearTempPass(this);
                KidMode.setTodayFree(this, false);   // 家长改了限制 → 今天解除/临时放行作废，新设置立即生效
                break;
            }
            case 2:
                KidMode.cycleWindowStart(this, delta);
                KidMode.clearTempPass(this);
                KidMode.setTodayFree(this, false);
                break;
            case 3:
                KidMode.cycleWindowEnd(this, delta);
                KidMode.clearTempPass(this);
                KidMode.setTodayFree(this, false);
                break;
            case 4: {
                int cur = KidMode.restMin(this);
                int i = 0;
                for (int k = 0; k < KidMode.REST_OPTIONS.length; k++) {
                    if (KidMode.REST_OPTIONS[k] == cur) { i = k; break; }
                }
                i = (i + delta + KidMode.REST_OPTIONS.length) % KidMode.REST_OPTIONS.length;
                KidMode.setRestMin(this, KidMode.REST_OPTIONS[i]);
                break;
            }
            case 5:
                if (dir != 0) return;
                kidPinAfter = "change_pin";
                openKidPin(1);
                return;
            case 6:
                if (dir != 0) return;
                closeKidSettings();
                return;
        }
        updateKidSettingsView();
        if (BottomActivity.instance != null) {
            KidSettingsView v = BottomActivity.instance.kidSettings();
            if (v != null) v.setFocus(index);
        }
    }

    /* ---------------- 选儿童文件夹（目录选择页） ---------------- */

    private void startKidFolderPick(File start) {
        List<File> vols = storageVolumes();
        if (start != null && start.isDirectory() && isUnderAnyVolume(start) && !isStorageRoot(start)) {
            current = start;
        } else if (vols.size() > 1) {
            current = new File(STORAGE_VIRTUAL_ROOT);   // 先选内部存储还是 TF 卡
        } else {
            current = vols.isEmpty() ? new File("/storage/emulated/0") : vols.get(0);
        }
        entries.clear();
        selectedPos = 0;
        selMode = false;
        editing = false;
        adding = false;
        page = PAGE_KIDPICK;
        renderBottom(0);
        if (isStorageRoot(current)) toast(L.t("先选内部存储还是 TF 卡，再进到动画文件夹"));
        else toast(L.t("按 A 进入文件夹，进去后按 X 或点「✓ 选当前文件夹」"));
    }

    /** 选文件夹页返回：逐级往上；卷根回「选存储」；选存储页本身再按 B 才是取消。 */
    private void kidPickBack() {
        if (page != PAGE_KIDPICK) return;
        if (!isStorageRoot(current)) {
            if (isVolumeRoot(current)) {
                if (storageVolumes().size() > 1) {
                    current = new File(STORAGE_VIRTUAL_ROOT);
                    entries.clear();
                    selectedPos = 0;
                    renderBottom(0);
                    return;
                }
            } else {
                File par = current == null ? null : current.getParentFile();
                if (par != null && par.canRead() && isUnderAnyVolume(par)) {
                    current = par;
                    entries.clear();
                    selectedPos = 0;
                    renderBottom(0);
                    return;
                }
            }
        }
        String after = kidPickAfter;
        kidPickAfter = null;
        if ("settings".equals(after)) {
            if (kidMode) goKidHome(); else goScene();
            openKidSettings();
        } else if ("new_folderlist".equals(after)) {
            goHome();
            toast(L.t("已取消添加文件夹片单"));
        } else if ("kidlists".equals(after)) {
            goKidLists();
        } else {
            kidSetupDir = null;
            kidPinAfter = null;
            goScene();
            toast(L.t("已取消儿童守护设置"));
        }
    }

    private void confirmKidFolderPick(File dir) {
        if (isStorageRoot(dir)) {
            toast(L.t("先进入内部存储或 TF 卡，再选里面的文件夹"));
            return;
        }
        if (isVolumeRoot(dir)) {
            toast(L.t("先按 A 进到一个具体文件夹（比如「动画片」），再按 X /「✓ 选当前文件夹」"));
            return;
        }
        if (dir == null || !dir.isDirectory() || !isUnderAnyVolume(dir)) {
            toast(L.t("这个文件夹读不了"));
            return;
        }
        String after = kidPickAfter;
        kidPickAfter = null;
        String path = dir.getAbsolutePath();
        if ("new_folderlist".equals(after)) {
            int idx = FolderPlaylists.add(this, path);
            shelfBuiltSig = "___";
            shelfLoadedKey = "";
            shelfSelectOnce = idx;
            shelfIndex = idx;
            goHome();
            toast(L.t("已添加文件夹片单：") + dir.getName());
        } else if ("kidlists".equals(after)) {
            KidMode.addFolder(this, path);
            shelfBuiltSig = "___";
            shelfLoadedKey = "";
            goKidLists();
            toast(L.t("已添加儿童片单：") + dir.getName());
        } else if ("settings".equals(after)) {
            java.util.List<FolderPlaylists.Item> kfs = KidMode.folders(this);
            if (kfs.isEmpty()) KidMode.addFolder(this, path);
            else {
                kfs.get(0).path = path;
                kfs.get(0).name = dir.getName();
                KidMode.setFolders(this, kfs);
            }
            shelfBuiltSig = "___";
            shelfLoadedKey = "";
            toast(L.t("儿童片单已改为：") + dir.getName());
            if (kidMode) goKidHome(); else goScene();
            openKidSettings();
        } else {
            kidSetupDir = path;
            kidPinAfter = "setup_enter";   // v1.74 修复：漏设导致两次密码输完不进儿童模式
            goScene();
            openKidPin(1);
        }
    }

    /* ---------------- 收进儿童文件夹（普通模式快捷操作） ---------------- */

    /** X 键：把当前列表里选中的视频收进儿童文件夹。 */
    private boolean tryKidIngestSelectedRow() {
        if (kidMode || screen == null) return false;
        if (editing || adding || selMode) return false;
        if (selectedPos < 0 || selectedPos >= rows.size()) return false;
        ListScreen.Row row = rows.get(selectedPos);
        File f = null;
        if (page == PAGE_DIR && row.tag instanceof File && !((File) row.tag).isDirectory()) {
            f = (File) row.tag;
        } else if (page == PAGE_LIST && row.tag instanceof String) {
            f = new File((String) row.tag);
        }
        if (f == null) return false;
        showKidIngestDialog(f);
        return true;
    }

    /** 问答层：A=移动（推荐）· X=复制 · B=取消；也可以手指点按钮。 */
    private void showKidIngestDialog(final File f) {
        if (f == null || !f.isFile()) return;
        final File kd = KidMode.dir(this);
        if (kd == null || !kd.isDirectory()) {
            toast(L.t("还没设儿童文件夹：到首页顶栏「⚙ 家长设置」里选一个"));
            return;
        }
        if (kidIngestBusy) {
            toast(L.t("上一个视频还在搬，稍等一下"));
            return;
        }
        if (f.getParentFile() != null
                && f.getParentFile().getAbsolutePath().equals(kd.getAbsolutePath())) {
            toast(L.t("已经在儿童文件夹里了"));
            return;
        }
        kidIngestFile = f;
        kidIngestDir = kd;
        final AlertDialog dlg = new AlertDialog.Builder(dlgCtx())
                .setTitle(L.t("收进儿童文件夹"))
                .setMessage("「" + f.getName() + "」\n→ " + kd.getAbsolutePath()
                        + L.t("\n\nA 移动（推荐 · 不占双份空间）\nX 复制（原文件保留）\nB 取消"))
                .setPositiveButton(L.t("移动"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { kidIngestAsync(f, kd, true); }
                })
                .setNegativeButton(L.t("复制"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { kidIngestAsync(f, kd, false); }
                })
                .setNeutralButton(L.t("取消"), null)
                .create();
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) {
                modalOpen = false;
                if (kidIngestDlg == dlg) {
                    kidIngestDlg = null;
                    kidIngestFile = null;
                    kidIngestDir = null;
                }
            }
        });
        kidIngestDlg = dlg;
        modalOpen = true;
        dlg.show();
    }

    private void kidIngestAsync(final File src, final File kidDir, final boolean move) {
        if (kidIngestBusy) {
            toast(L.t("上一个视频还在搬，稍等一下"));
            return;
        }
        kidIngestBusy = true;
        toast((move ? L.t("正在移入儿童文件夹：") : L.t("正在复制到儿童文件夹：")) + src.getName());
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                String err = null;
                File dst = null;
                try {
                    if (!kidDir.exists() && !kidDir.mkdirs()) throw new java.io.IOException(L.t("建不了文件夹"));
                    String base = src.getName();
                    int dot = base.lastIndexOf('.');
                    String stem = dot > 0 ? base.substring(0, dot) : base;
                    String ext = dot > 0 ? base.substring(dot) : "";
                    String name = base;
                    int n = 2;
                    dst = new File(kidDir, name);
                    while (dst.exists()) {
                        name = stem + " (" + n + ")" + ext;
                        dst = new File(kidDir, name);
                        n++;
                    }
                    if (move) {
                        ok = src.renameTo(dst);
                        if (!ok) {
                            ok = copyFile(src, dst);
                            if (ok) {
                                try { src.delete(); } catch (Throwable ignored) { }
                            }
                        }
                    } else {
                        ok = copyFile(src, dst);
                    }
                    if (!ok && dst.exists()) {
                        try { dst.delete(); } catch (Throwable ignored) { }
                    }
                } catch (Throwable t) {
                    err = t.getMessage();
                }
                final boolean fok = ok;
                final String ferr = err;
                final File fdst = dst;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        kidIngestBusy = false;
                        shelfBuiltSig = "___";
                        shelfLoadedKey = "";
                        if (page == PAGE_KID && shelf != null) refreshShelf(true);
                        if (fok) {
                            String msg = (move ? L.t("已移入儿童文件夹：") : L.t("已复制到儿童文件夹："))
                                    + (fdst == null ? "" : fdst.getName());
                            Toast.makeText(dlgCtx(), msg, Toast.LENGTH_LONG).show();
                            if (page == PAGE_DIR && current != null && src.getParentFile() != null
                                    && src.getParentFile().getAbsolutePath().equals(current.getAbsolutePath())) {
                                loadEntries(current);
                                renderBottom(0);
                            }
                            if (move && page == PAGE_LIST && curList != null) {
                                int idx = curList.paths.indexOf(src.getAbsolutePath());
                                if (idx >= 0 && fdst != null) {
                                    curList.paths.set(idx, fdst.getAbsolutePath());
                                    Library.save(MainActivity.this, lists);
                                }
                                renderBottom(0);
                            }
                        } else {
                            Toast.makeText(dlgCtx(), L.t("没收进去：") + (ferr == null ? L.t("移动/复制失败") : ferr),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "KidIngest");
        t.setDaemon(true);
        t.start();
    }

    private static boolean copyFile(File src, File dst) {
        java.io.FileInputStream in = null;
        java.io.FileOutputStream out = null;
        try {
            in = new java.io.FileInputStream(src);
            out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            return dst.length() == src.length();
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            try { if (out != null) out.close(); } catch (Throwable ignored) { }
        }
    }

    private KidPinView kidPinViewRef() {
        return BottomActivity.instance == null ? null : BottomActivity.instance.kidPin();
    }

    private KidRestView kidRestViewRef() {
        return BottomActivity.instance == null ? null : BottomActivity.instance.kidRest();
    }

    /** 儿童模式的 L1+R1 退出组合键：220ms 内两侧都按到就弹家长密码。 */
    private long kidL1At, kidR1At;

    private boolean kidLrCombo(int dir) {
        long now = android.os.SystemClock.uptimeMillis();
        if (!KidMode.configured(this)) {   // 没设好密码：不许卡死，直接退出儿童模式
            kidL1At = 0; kidR1At = 0;
            exitKidMode();
            return true;
        }
        if (dir < 0) {
            if (kidR1At > 0 && now - kidR1At <= LR_COMBO_MS) {
                kidR1At = 0; kidL1At = 0;
                openKidPin(3);
                return true;
            }
            kidL1At = now;
            return true;
        }
        if (kidL1At > 0 && now - kidL1At <= LR_COMBO_MS) {
            kidL1At = 0; kidR1At = 0;
            openKidPin(3);
            return true;
        }
        kidR1At = now;
        return true;
    }

    // ---------------- 首页场景层回调 ----------------

    @Override
    public void onNormal() {
        if (kidMode) {
            // 儿童态第一张卡 = 退出儿童模式：要家长密码
            if (!KidMode.configured(this)) { exitKidMode(); return; }
            openKidPin(3);
            return;
        }
        // 普通观看：进片单列表
        page = PAGE_HOME;
        selectedPos = 0;
        renderBottom(0);
    }

    @Override
    public void onKid() {
        if (kidMode) {
            // 儿童态第二张卡 = 回到动画卡片墙
            goKidHome();
            return;
        }
        enterKidFlow();
    }

    @Override
    public void onKidSettings() {
        onKidSettingsClick();
    }

    @Override
    public void onContinue() {
        if (kidMode) return;   // 双保险：儿童态不允许从这里跳出白名单
        if (nowTitle() != null) onNowPlaying();
    }

    // ---------------- 页面跳转 ----------------

    private void goHome() {
        page = PAGE_HOME;
        curList = null;
        editing = false;
        adding = false;
        addTarget = null;
        if (shelf != null) shelf.setSelMode(false);
        selMode = false;
        selSet.clear();
        undoPaths.clear();
        undoIndex.clear();
        undoBatches.clear();
        selectedPos = 0;
        listQuery = "";
        shelfQuery = "";
        if (shelf != null) shelf.setFilter("");
        if (searchOpen) closeSearchPad();
        renderBottom(0);
    }

    /** 回到栈底：普通模式 = 片单首页（v2.03：不再有场景二选一）；儿童模式 = 儿童场景层（退出卡/继续看）。 */
    private void goScene() {
        if (!kidMode) {
            showCtl = false;
            goHome();
            return;
        }
        page = PAGE_SCENE;
        curList = null;
        editing = false;
        adding = false;
        addTarget = null;
        if (shelf != null) shelf.setSelMode(false);
        selMode = false;
        selSet.clear();
        showCtl = false;
        selectedPos = 0;
        listQuery = "";
        shelfQuery = "";
        if (shelf != null) shelf.setFilter("");
        if (searchOpen) closeSearchPad();
        renderBottom(0);
    }

    private void openList(int index) {
        if (index < 0 || index >= lists.size()) return;
        curList = lists.get(index);
        page = PAGE_LIST;
        shelfQuery = "";
        if (shelf != null) shelf.setFilter("");
        editing = false;
        adding = false;
        addTarget = null;
        selMode = false;
        selSet.clear();
        undoPaths.clear();
        undoIndex.clear();
        undoBatches.clear();
        selectedPos = 0;
        listQuery = "";
        if (searchOpen) closeSearchPad();
        renderBottom(0);
    }

    private void openDir(File dir) {
        if (dir == null) return;
        current = dir;
        loadEntries(dir);
        page = PAGE_DIR;
        selectedPos = 0;
        renderBottom(0);
    }

    private void loadEntries(File dir) {
        entries.clear();
        File[] fs = dir.listFiles();
        if (fs == null) return;
        List<File> dirs = new ArrayList<File>();
        List<File> files = new ArrayList<File>();
        for (File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) dirs.add(f);
            else if (isVideo(f)) files.add(f);
        }
        Collections.sort(dirs, new Comparator<File>() {
            public int compare(File a, File b) {
                return Sort.natural(a.getName(), b.getName());
            }
        });
        Sort.sortFiles(files, dirSort);
        entries.addAll(dirs);
        entries.addAll(files);
    }

    // ---------------- ListScreen.Listener ----------------

    public void onBack() {
        if (page == PAGE_KIDLISTS) {
            kidListsBack();
            return;
        }
        if (page == PAGE_KIDPICK) {
            kidPickBack();
            return;
        }
        if (adding) {
            finishAdding();
            return;
        }
        if (editing) {
            exitEdit();
            return;
        }
        if (selMode) {          // 首页多选：B 先退出多选，不要一下就退出应用
            exitSel();
            return;
        }
        if (page == PAGE_LIST) {
            if (!listQuery.isEmpty()) {
                listQuery = "";
                selectedPos = 0;
                renderBottom(0);
                toast(L.t("已取消搜索"));
                return;
            }
            goHome();
        } else if (page == PAGE_DIR) {
            dirBack();
        }
    }

    public void onAction(int which) {
        String[] t = topActions();
        if (which < 0 || which >= t.length) return;
        String label = t[which];
        android.util.Log.i("DualPlayer", "action=" + label + " page=" + page
                + " dir=" + (current == null ? "-" : current.getAbsolutePath())
                + " actions=" + TextUtils.join("|", t));
        if (L.t("＋ 添加").equals(label) && page == PAGE_KIDLISTS) {
            kidPickAfter = "kidlists";
            startKidFolderPick(null);
            Toast.makeText(dlgCtx(), L.t("选一个文件夹加进儿童片单"), Toast.LENGTH_SHORT).show();
        } else if ((L.t("✓ 选这里").equals(label) || L.t("✓ 选当前文件夹").equals(label)) && page == PAGE_KIDPICK) {
            confirmKidFolderPick(current);
        } else if (L.t("存储").equals(label)) {
            if (page == PAGE_KIDPICK) {
                current = new File(STORAGE_VIRTUAL_ROOT);
                entries.clear();
                selectedPos = 0;
                renderBottom(0);
            } else {
                openStorageRoot();
            }
        } else if ("⇅".equals(label)) {
            showSortMenu();
        } else if (L.t("↩ 撤销").equals(label)) {
            undoRemove();
        } else if (L.t("✓ 完成").equals(label) || L.t("完成").equals(label)) {
            if (adding) finishAdding();
            else if (editing) exitEdit();
            else if (selMode) exitSel();
        } else if (L.t("▶ 全播").equals(label)) {
            playWholeList();
        } else if (L.t("▤ 编辑").equals(label)) {
            enterEdit();
        } else if (L.t("＋存为列表").equals(label)) {
            saveCurrentDirAsList();
        } else if (L.t("＋ 新建").equals(label)) {
            newListMenu();
        } else if (L.t("☑ 多选").equals(label)) {
            enterSel();
        } else if (L.t("说明").equals(label)) {
            if (kidMode) toast(L.t("儿童模式：选片看片就好"));
            else openHelp();
        } else if (L.t("全选").equals(label)) {
            selectAll();
        } else if (L.t("搜索").equals(label)) {
            openListSearch();
        } else if (L.t("✕ 清除").equals(label)) {
            listQuery = "";
            selectedPos = 0;
            renderBottom(0);
            toast(L.t("已清除搜索"));
        }
    }

    // ---------------- 批量多选 ----------------

    /** 进多选（首页的片单列表）：点行勾选，底部一键删掉。 */
    private void enterSel() {
        selMode = true;
        selSet.clear();
        renderBottom(0);
        Toast.makeText(dlgCtx(), L.t("点行前面的方框勾选，底部「🗑 删除」一次删掉"), Toast.LENGTH_LONG).show();
        android.util.Log.i("DualPlayer", "sel mode ON (home)");
    }

    private void exitSel() {
        selMode = false;
        selSet.clear();
        selectedPos = Math.min(selectedPos, Math.max(0, rows.size() - 1));
        renderBottom(0);
        android.util.Log.i("DualPlayer", "sel mode OFF");
    }

    /** 当前页面能勾选的行数（首页=片单数，片单=集数）。 */
    private int selectableCount() {
        if (page == PAGE_HOME) return lists.size();
        if (page == PAGE_LIST && curList != null) return curList.paths.size();
        return 0;
    }

    /** 全选 / 再按一次取消全选。 */
    private void selectAll() {
        int n = selectableCount();
        if (n <= 0) return;
        if (selSet.size() == n) {
            selSet.clear();
        } else {
            selSet.clear();
            for (int i = 0; i < n; i++) selSet.add(Integer.valueOf(i));
        }
        renderBottom(0);
        android.util.Log.i("DualPlayer", "sel all -> " + selSet.size() + "/" + n);
    }

    private void toggleSel(int pos) {
        if (pos < 0) return;
        if (selSet.contains(pos)) selSet.remove(Integer.valueOf(pos));
        else selSet.add(Integer.valueOf(pos));
        renderBottom(0);
        android.util.Log.i("DualPlayer", "sel toggle " + pos + " -> " + selSet.size());
    }

    /** 底部「🗑 删除选中的 N 项」：首页删片单，片单里移除集数。 */
    public void onTool2() {
        if (!selMode) return;
        if (selSet.isEmpty()) {
            Toast.makeText(dlgCtx(), L.t("先按 A 勾选要移除的集（或直接按 X 移除当前这一集）"), Toast.LENGTH_SHORT).show();
            android.util.Log.i("DualPlayer", "batch delete aborted: nothing selected");
            return;
        }
        if (page == PAGE_HOME) batchDeleteLists();
        else if (page == PAGE_LIST) batchRemoveEpisodes();
    }

    private void batchDeleteLists() {
        final List<Library.Item> del = new ArrayList<Library.Item>();
        for (Integer i : selSet) {
            int idx = i.intValue();
            if (idx >= 0 && idx < lists.size()) del.add(lists.get(idx));
        }
        if (del.isEmpty()) return;
        // v1.94：改用下屏选择菜单（↑↓ 选择 · A 确认 · B 取消）
        showChoiceDialog(L.t("删除这 ") + del.size() + L.t(" 个列表？"),
                new String[]{L.t("🗑 删除这 ") + del.size() + L.t(" 个列表（不动视频文件）"), L.t("取消")},
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which != 0) return;
                        lists.removeAll(del);
                        Library.save(MainActivity.this, lists);
                        android.util.Log.i("DualPlayer", "batch delete lists: " + del.size()
                                + " -> left " + lists.size());
                        selSet.clear();
                        selMode = false;
                        if (curList != null && !lists.contains(curList)) {
                            curList = null;
                            page = PAGE_HOME;
                            editing = false;
                        }
                        selectedPos = Math.max(0, Math.min(selectedPos, lists.size() - 1));
                        renderBottom(0);
                        Toast.makeText(dlgCtx(), L.t("已删除 ") + del.size() + L.t(" 个列表"), Toast.LENGTH_SHORT).show();
                    }
                });
    }

    private void batchRemoveEpisodes() {
        if (curList == null) return;
        final List<Integer> idxs = new ArrayList<Integer>(selSet);
        final int n = idxs.size();
        // v1.94：改用下屏选择菜单（↑↓ 选择 · A 确认 · B 取消），按键也能确认
        showChoiceDialog(L.t("从「") + curList.name + L.t("」移除这 ") + n + L.t(" 集？"),
                new String[]{L.t("✓ 移除这 ") + n + L.t(" 集（不动视频文件，可点 ↩ 撤销）"), L.t("取消")},
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which != 0) return;
                        int removed = 0;
                        // 倒序删，前面的下标不会跟着变
                        for (int k = idxs.size() - 1; k >= 0; k--) {
                            int i = idxs.get(k).intValue();
                            if (i < 0 || i >= curList.paths.size()) continue;
                            String p = curList.paths.remove(i);
                            undoPaths.add(p);
                            undoIndex.add(Integer.valueOf(i));
                            removed++;
                        }
                        if (removed > 0) undoBatches.add(Integer.valueOf(removed));
                        Library.save(MainActivity.this, lists);
                        android.util.Log.i("DualPlayer", "batch remove eps: " + removed
                                + " -> left " + curList.paths.size());
                        selSet.clear();
                        selectedPos = Math.max(0, Math.min(selectedPos, curList.paths.size() - 1));
                        renderBottom(0);
                        Toast.makeText(dlgCtx(), L.t("已移除 ") + removed + L.t(" 集"), Toast.LENGTH_SHORT).show();
                    }
                });
    }

    /** 「⇅」排序菜单：片单存自己的排序方式，文件夹排序是全局的。 */
    private void showSortMenu() {
        if (page == PAGE_LIST && curList != null) {
            int checked = curList.sort;
            if (checked < 0 || checked >= Sort.NAMES_LIST.length) checked = 0;
            new AlertDialog.Builder(dlgCtx())
                    .setTitle(L.t("「") + curList.name + L.t("」排序方式"))
                    .setSingleChoiceItems(Sort.NAMES_LIST, checked, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            curList.sort = which;
                            Sort.sortPaths(curList.paths, which);
                            Library.save(MainActivity.this, lists);
                            d.dismiss();
                            selectedPos = 0;
                            renderBottom(0);
                        }
                    })
                    .setNegativeButton(L.t("取消"), null)
                    .show();
            return;
        }
        if (page == PAGE_DIR) {
            int checked = dirSort;
            if (checked >= Sort.NAMES_DIR.length) checked = 0;
            new AlertDialog.Builder(dlgCtx())
                    .setTitle(L.t("文件夹排序"))
                    .setSingleChoiceItems(Sort.NAMES_DIR, checked, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            dirSort = which;
                            getSharedPreferences(PREF_UI, MODE_PRIVATE)
                                    .edit().putInt("dir_sort", which).apply();
                            d.dismiss();
                            if (current != null) loadEntries(current);
                            selectedPos = 0;
                            renderBottom(0);
                        }
                    })
                    .setNegativeButton(L.t("取消"), null)
                    .show();
        }
    }

    public void onTool() {
        if (page == PAGE_LIST && editing) {
            startAddTo(curList);
        } else if (page == PAGE_DIR && adding) {
            finishAdding();
        } else if (page == PAGE_HOME && selMode) {
            selectAll();
        }
    }

    public void onPick(ListScreen.Row row) {
        selectedPos = rows.indexOf(row);
        android.util.Log.i("DualPlayer", "pick row[" + selectedPos + "]: " + row.label
                + " tag=" + (row.tag instanceof File ? ((File) row.tag).getName() : row.tag));
        if (page == PAGE_KIDLISTS) {
            Toast.makeText(dlgCtx(), L.t("右边「改名 / ✕」管理这一行；顶部「＋ 添加」再加一个文件夹片单"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        // 选儿童文件夹：点文件夹 = 进下一级（确认用顶栏「✓ 选这里」或 X）
        if (page == PAGE_KIDPICK) {
            if (row.tag instanceof File) {
                File f = (File) row.tag;
                if (f.isDirectory()) {
                    current = f;
                    entries.clear();
                    selectedPos = 0;
                    renderBottom(0);
                }
            }
            return;
        }
        // 多选态：点行 = 勾选 / 取消勾选，不打开
        if (selMode && (page == PAGE_HOME || page == PAGE_LIST)) {
            if (row.tag == null) return;
            toggleSel(selectedPos);
            return;
        }
        if (row.tag == null) return;
        if (page == PAGE_LIST && editing) {
            Toast.makeText(dlgCtx(), L.t("正在编辑：点右边 ✕ 删除、↑↓ 调顺序"), Toast.LENGTH_SHORT).show();
            return;
        }
        pick(row.tag);
    }

    public void onLongPick(ListScreen.Row row) {
        if (selMode && row.tag != null && (page == PAGE_HOME || page == PAGE_LIST)) {
            toggleSel(rows.indexOf(row));
            return;
        }
        if (page == PAGE_HOME) {
            Object t = row.tag;
            if (!(t instanceof Integer)) return;
            showListMenu(((Integer) t).intValue());
        } else if (page == PAGE_LIST && editing && curList != null && row.tag instanceof String) {
            removeEpisode(curList.paths.indexOf((String) row.tag));
        } else if (page == PAGE_DIR && row.tag instanceof File) {
            if (isStorageRoot(current)) return;      // 「选存储」这一层只是列卷，别弹存为列表
            final File f = (File) row.tag;
            if (!f.isDirectory()) return;
            new AlertDialog.Builder(dlgCtx())
                    .setTitle(L.t("把「") + f.getName() + L.t("」存成列表？"))
                    .setMessage(L.t("会把这个文件夹里的视频都收进列表。"))
                    .setNegativeButton(L.t("取消"), null)
                    .setPositiveButton(L.t("存为列表"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            addFolderToList(f);
                        }
                    })
                    .show();
        }
    }

    public void onRowAction(ListScreen.Row row, int which) {
        if (page == PAGE_KIDLISTS && row.tag instanceof String) {
            String path = (String) row.tag;
            if (which == 0) kidRenameFolderDialog(path, row.label);
            else kidRemoveFolderDialog(path, row.label);
            return;
        }
        if (page == PAGE_HOME && row.tag instanceof Integer) {
            showListMenu(((Integer) row.tag).intValue());
            return;
        }
        // 「收」：把这一条视频收进儿童文件夹
        if (L.t("收").equals(which == 0 && row.actions != null && row.actions.length > 0 ? row.actions[0] : null)) {
            File vf = null;
            if (page == PAGE_DIR && row.tag instanceof File && !((File) row.tag).isDirectory()) vf = (File) row.tag;
            else if (page == PAGE_LIST && !editing && row.tag instanceof String) vf = new File((String) row.tag);
            if (vf != null) { showKidIngestDialog(vf); return; }
        }
        if (page == PAGE_LIST && editing && curList != null && row.tag instanceof String) {
            int idx = curList.paths.indexOf((String) row.tag);
            if (idx < 0) return;
            if (which == 0) moveEpisode(idx, -1);
            else if (which == 1) moveEpisode(idx, 1);
            else removeEpisode(idx);
        }
    }

    public void onNowPlaying() {
        if (!playing) return;
        showCtl = true;
        renderBottom(0);
    }

    // ---------------- 片单编辑 ----------------

    private void enterEdit() {
        if (curList == null) return;
        editing = true;
        adding = false;
        selMode = true;           // 编辑态就是多选态：行首 ☐ 勾选，底部批量移除
        selSet.clear();
        undoPaths.clear();
        undoIndex.clear();
        undoBatches.clear();
        renderBottom(0);
        toast(L.t("编辑/多选：A 勾选 · X 移除这集（已勾选则移除勾选的） · B 完成"));
        android.util.Log.i("DualPlayer", "enter edit list=" + curList.name);
    }

    private void exitEdit() {
        editing = false;
        selMode = false;
        selSet.clear();
        undoPaths.clear();
        undoIndex.clear();
        undoBatches.clear();
        renderBottom(0);
    }

    private void moveEpisode(int idx, int delta) {
        if (curList == null) return;
        int to = idx + delta;
        if (idx < 0 || idx >= curList.paths.size()) return;
        if (to < 0 || to >= curList.paths.size()) return;
        String p = curList.paths.remove(idx);
        curList.paths.add(to, p);
        Library.save(this, lists);
        selectedPos = to;
        renderBottom(0);
    }

    private void removeEpisode(int idx) {
        if (curList == null || idx < 0 || idx >= curList.paths.size()) return;
        String p = curList.paths.remove(idx);
        undoPaths.add(p);
        undoIndex.add(Integer.valueOf(idx));
        undoBatches.add(Integer.valueOf(1));
        Library.save(this, lists);
        if (selectedPos >= curList.paths.size()) {
            selectedPos = Math.max(0, curList.paths.size() - 1);
        }
        selSet.clear();          // 单删后旧的勾选下标会错位，直接清掉
        renderBottom(0);
        Toast.makeText(dlgCtx(), L.t("已移除：") + new File(p).getName(), Toast.LENGTH_SHORT).show();
        android.util.Log.i("DualPlayer", "remove episode idx=" + idx + " -> left "
                + curList.paths.size() + " (" + new File(p).getName() + ")");
    }

    /** 撤销：一次撤回最近一批（单条删=1 条，批量删=N 条一起回来）。 */
    private void undoRemove() {
        if (curList == null || undoBatches.isEmpty()) return;
        int n = undoBatches.remove(undoBatches.size() - 1).intValue();
        int restored = 0;
        for (int k = 0; k < n && !undoPaths.isEmpty(); k++) {
            int last = undoPaths.size() - 1;
            String p = undoPaths.remove(last);
            int idx = undoIndex.remove(last).intValue();
            if (idx > curList.paths.size()) idx = curList.paths.size();
            if (idx < 0) idx = 0;
            if (!curList.paths.contains(p)) {
                curList.paths.add(idx, p);
                restored++;
            }
        }
        Library.save(this, lists);
        selSet.clear();
        renderBottom(0);
        Toast.makeText(dlgCtx(), L.t("已恢复 ") + restored + L.t(" 集"), Toast.LENGTH_SHORT).show();
    }

    /** 进入「往片单里加视频」模式。 */
    private void startAddTo(Library.Item it) {
        if (it == null) return;
        addTarget = it;
        adding = true;
        editing = false;
        undoPaths.clear();
        undoIndex.clear();
        File start = null;
        if (!it.paths.isEmpty()) {
            File f = new File(it.paths.get(0)).getParentFile();
            if (f != null && f.canRead() && isUnderAnyVolume(f)) start = f;
        }
        if (start != null) openDir(start);
        else openStorageRoot();          // 空片单：先选内部存储还是 TF 卡
    }

    private void finishAdding() {
        adding = false;
        addTarget = null;
        if (curList != null) {
            page = PAGE_LIST;
            editing = true;
        } else {
            page = PAGE_HOME;
        }
        selectedPos = 0;
        renderBottom(0);
    }

    /** 把一个片单按「共同上级目录的子文件夹」拆成多个列表（比如三季拆成三个）。 */
    private void splitCurList() {
        if (curList == null || curList.paths.size() < 2) return;
        final String base = commonDir(curList.paths);
        if (base == null) {
            Toast.makeText(dlgCtx(), L.t("这些视频不在同一个文件夹下，没法按季拆"), Toast.LENGTH_LONG).show();
            return;
        }
        final List<String> keys = new ArrayList<String>();
        final List<List<String>> groups = new ArrayList<List<String>>();
        for (String p : curList.paths) {
            String rel = p.substring(base.length());
            if (rel.startsWith("/")) rel = rel.substring(1);
            int slash = rel.indexOf('/');
            String k = slash < 0 ? "" : rel.substring(0, slash);
            int at = keys.indexOf(k);
            if (at < 0) {
                keys.add(k);
                List<String> g = new ArrayList<String>();
                g.add(p);
                groups.add(g);
            } else {
                groups.get(at).add(p);
            }
        }
        if (groups.size() < 2) {
            Toast.makeText(dlgCtx(), L.t("这个列表的视频都在同一层，没有子文件夹可拆"), Toast.LENGTH_LONG).show();
            return;
        }
        final List<Integer> order = new ArrayList<Integer>();
        for (int i = 0; i < keys.size(); i++) order.add(Integer.valueOf(i));
        Collections.sort(order, new Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                return Sort.natural(keys.get(a.intValue()), keys.get(b.intValue()));
            }
        });
        final File baseDir = new File(base);
        showChoiceDialog(L.t("拆成 ") + groups.size() + L.t(" 个列表？按「") + baseDir.getName() + L.t("」下的子文件夹分"),
                new String[]{L.t("拆分并保留原列表"), L.t("拆分并删除原列表")},
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int which) {
                                int n = 0;
                                for (int oi = 0; oi < order.size(); oi++) {
                                    int i = order.get(oi).intValue();
                                    String k = keys.get(i);
                                    String nm = k.length() == 0
                                            ? baseDir.getName()
                                            : listNameFor(baseDir, new File(baseDir, k));
                                    Library.addOrAppend(MainActivity.this, lists, nm, groups.get(i));
                                    n++;
                                }
                                if (which == 1) {
                                    lists.remove(curList);
                                    Library.save(MainActivity.this, lists);
                                }
                                curList = null;
                                page = PAGE_HOME;
                                editing = false;
                                selectedPos = 0;
                                renderBottom(0);
                                Toast.makeText(dlgCtx(), L.t("已拆成 ") + n + L.t(" 个列表"), Toast.LENGTH_SHORT).show();
                            }
                        });
    }

    /** 一组文件路径的最长公共目录。 */
    private static String commonDir(List<String> paths) {
        if (paths == null || paths.isEmpty()) return null;
        String common = new File(paths.get(0)).getParent();
        for (String p : paths) {
            String d = new File(p).getParent();
            if (d == null) return null;
            while (common != null && !d.equals(common) && !d.startsWith(common + "/")) {
                common = new File(common).getParent();
            }
            if (common == null) return null;
        }
        return common;
    }
    /**
     * 选项弹窗统一入口。
     * 注意：AlertDialog 里 setMessage 和 setItems 争同一个内容位，同时用会导致选项不显示，
     * 所以一律用本方法（标题承载说明文字，内容只放选项）。
     */
    private void showChoiceDialog(String title, final String[] items,
                                  final DialogInterface.OnClickListener onClick) {
        // v1.79：优先用下屏可视化选择菜单（手柄 ↑↓ / A / B 可用，手指也能点条目）
        if (BottomActivity.instance != null && items != null && items.length > 0) {
            choicePadOpen = true;
            choicePad = BottomActivity.instance.showChoicePad(new ChoicePadView.Listener() {
                public void onPick(int index) {
                    hideChoicePad();
                    if (onClick != null) onClick.onClick(null, index);
                }

                public void onCancel() {
                    hideChoicePad();
                }
            });
            if (choicePad != null) {
                choicePad.setContent(title, L.t("↑↓ 选择 · A 确认 · B 取消"), items);
                return;
            }
            choicePadOpen = false;
        }
        final AlertDialog d = new AlertDialog.Builder(dlgCtx())
                .setTitle(title)
                .setItems(items, onClick)
                .setNegativeButton(L.t("取消"), null)
                .create();
        d.show();
        final android.view.Window w = d.getWindow();
        if (w != null) {
            w.getDecorView().postDelayed(new Runnable() {
                public void run() {
                    android.widget.ListView lv = d.getListView();
                    android.util.Log.i("DSP", "choice dialog: items=" + items.length
                            + " list=" + (lv != null)
                            + " count=" + (lv == null ? -1 : lv.getCount())
                            + " shown=" + (lv != null && lv.isShown())
                            + " h=" + (lv == null ? -1 : lv.getHeight()));
                }
            }, 600);
        }
    }

    private void hideChoicePad() {
        choicePadOpen = false;
        choicePad = null;
        if (BottomActivity.instance != null) BottomActivity.instance.hideChoicePad();
    }

    // ---------------- 列表管理 ----------------

    /** 首页「＋ 新建」。 */
    private void newListMenu() {
        showChoiceDialog(L.t("新建列表"),
                new String[]{L.t("📂 文件夹片单（跟着文件夹实时同步）"),
                        L.t("📁 从文件夹建列表（拍快照，可手动增删）"),
                        L.t("✚ 新建空列表（手动挑）")},
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            shelfOpenAddFolder();
                        } else if (which == 1) {
                            Toast.makeText(dlgCtx(),
                                    L.t("选内部存储或 TF 卡，进到片子的文件夹点右上「＋存为列表」"),
                                    Toast.LENGTH_LONG).show();
                            openStorageRoot();
                        } else {
                            showCreateEmpty();
                        }
                    }
                });
    }

    private void showCreateEmpty() {
        final EditText et = new EditText(dlgCtx());
        et.setHint(L.t("列表名字，比如：布鲁伊"));
        new AlertDialog.Builder(dlgCtx())
                .setTitle(L.t("新建空列表"))
                .setView(et)
                .setNegativeButton(L.t("取消"), null)
                .setPositiveButton(L.t("创建"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String n = et.getText().toString().trim();
                        if (n.length() == 0) n = L.t("新列表");
                        Library.Item it = new Library.Item(n);
                        lists.add(it);
                        Library.save(MainActivity.this, lists);
                        curList = it;
                        page = PAGE_LIST;
                        editing = true;
                        selectedPos = 0;
                        renderBottom(0);
                        Toast.makeText(dlgCtx(), L.t("点下面「＋ 添加视频到列表」开始挑片子"),
                                Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    /** 列表行的「⋯」菜单。 */
    private void showListMenu(final int idx) {
        if (idx < 0 || idx >= lists.size()) return;
        final Library.Item it = lists.get(idx);
        showChoiceDialog(it.name + L.t("（") + it.paths.size() + L.t(" 集）"),
                new String[]{
                        L.t("▶ 打开播放"),
                        L.t("▤ 编辑内容（删除 / 排序 / 添加）"),
                        L.t("⇅ 排序方式"),
                        L.t("✂ 按子文件夹拆成多个列表"),
                        L.t("✎ 重命名"),
                        L.t("🗑 删除列表")
                }, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            openList(idx);
                        } else if (which == 1) {
                            openList(idx);
                            enterEdit();
                        } else if (which == 2) {
                            openList(idx);
                            showSortMenu();
                        } else if (which == 3) {
                            openList(idx);
                            splitCurList();
                        } else if (which == 4) {
                            showRename(idx);
                        } else {
                            showDelete(idx);
                        }
                    }
                });
    }

    private void showRename(final int idx) {
        if (idx < 0 || idx >= lists.size()) return;
        final Library.Item it = lists.get(idx);
        final EditText et = new EditText(dlgCtx());
        et.setText(it.name);
        et.setSelection(it.name.length());
        new AlertDialog.Builder(dlgCtx())
                .setTitle(L.t("重命名列表"))
                .setView(et)
                .setNegativeButton(L.t("取消"), null)
                .setPositiveButton(L.t("确定"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String n = et.getText().toString().trim();
                        if (n.length() == 0) return;
                        it.name = n;
                        Library.save(MainActivity.this, lists);
                        renderBottom(0);
                    }
                })
                .show();
    }

    private void showDelete(final int idx) {
        if (idx < 0 || idx >= lists.size()) return;
        final Library.Item it = lists.get(idx);
        // v1.94：统一走「下屏选择菜单」（↑↓ 选择 · A 确认 · B 取消），触摸也能点
        showChoiceDialog(L.t("删除片单「") + it.name + "」？",
                new String[]{L.t("🗑 删除这个片单（不动视频文件）"), L.t("取消")},
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which != 0) return;
                        lists.remove(it);
                        Library.save(MainActivity.this, lists);
                        if (curList == it) {
                            curList = null;
                            page = PAGE_HOME;
                            editing = false;
                        }
                        selectedPos = 0;
                        shelfBuiltSig = "___";
                        if (page == PAGE_HOME) refreshShelf(false);
                        renderBottom(0);
                        toast(L.t("已删除片单「") + it.name + "」");
                        android.util.Log.i("DualPlayer", "delete list " + it.name);
                    }
                });
    }

    // ---------------- 片单构建 ----------------

    /** 确认框弹在下屏（用户手指所在的那块屏）。 */
    private android.content.Context dlgCtx() {
        return BottomActivity.instance != null ? BottomActivity.instance : this;
    }

    /** 「＋存为列表」：如果有分季的子文件夹，先问是合并还是分开建。 */
    private void saveCurrentDirAsList() {
        final File dir = current;
        if (dir == null) return;
        // 兜底：卷根 / 选存储页不是具体文件夹，绝不当成片单名（否则会建出以 UUID 命名的整卡片单）
        if (isRoot(dir)) {
            android.util.Log.i("DualPlayer", "saveDirAsList: refuse root " + dir.getAbsolutePath());
            toast(L.t("先点进一个具体文件夹，再点「＋存为列表」"));
            return;
        }
        // v2.12：子目录统计（countVideos 递归）全部挪到后台线程，统计完回主线程弹「合并 / 分开」。
        // 以前在主线程直接扫：TF 卡 Roms / 内部存储 RetroArch 这种上万文件的目录会卡 5 秒以上（ANR）。
        Toast.makeText(dlgCtx(), L.t("正在统计文件夹…"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                final List<File> subs = new ArrayList<File>();
                int direct = 0;
                File[] fs = dir.listFiles();
                if (fs != null) {
                    for (File f : fs) {
                        if (f.getName().startsWith(".")) continue;
                        if (f.isDirectory()) {
                            Integer c = peekDirCount(f);
                            if (c == null) {
                                int k = countVideos(f, 1);
                                putDirCount(f, k);
                                c = Integer.valueOf(k);
                            }
                            if (c.intValue() > 0) subs.add(f);
                        } else if (isVideo(f)) {
                            direct++;
                        }
                    }
                }
                Collections.sort(subs, new Comparator<File>() {
                    public int compare(File a, File b) {
                        return Sort.natural(a.getName(), b.getName());
                    }
                });
                int tot = direct;
                for (File subDir : subs) {
                    Integer c = peekDirCount(subDir);
                    if (c == null) {
                        int k = countVideos(subDir, 1);
                        putDirCount(subDir, k);
                        c = Integer.valueOf(k);
                    }
                    tot += c.intValue();
                }
                final int fDirect = direct;
                final int total = tot;
                android.util.Log.i("DualPlayer", "saveDirAsList: dir=" + dir.getAbsolutePath()
                        + " subs=" + subs.size() + " direct=" + fDirect + " total=" + total
                        + " -> " + ((subs.size() >= 2 || (subs.size() >= 1 && fDirect > 0)) ? "ask" : "mergeAll"));
                ui.post(new Runnable() {
                    public void run() {
                        if (isFinishing()) return;
                        if (subs.size() >= 2 || (subs.size() >= 1 && fDirect > 0)) {
                            final int groups = subs.size() + (fDirect > 0 ? 1 : 0);
                            String msg = subs.size() + L.t(" 个子文件夹") +
                                    (fDirect > 0 ? "、" + fDirect + L.t(" 个散在根下的视频") : "");
                            showChoiceDialog("「" + dir.getName() + L.t("」怎么建列表？（") + msg + "）",
                                    new String[]{
                                            L.t("合并成一个列表（共 ") + total + L.t(" 集）"),
                                            L.t("按子文件夹分开建（") + groups + L.t(" 个列表）")
                                    },
                                    new DialogInterface.OnClickListener() {
                                        public void onClick(DialogInterface d, int which) {
                                            if (which == 0) addFolderToList(dir);
                                            else splitFolderToLists(dir, subs);
                                        }
                                    });
                            return;
                        }
                        addFolderToList(dir);
                    }
                });
            }
        }, "SaveDirCount").start();
    }

    /** 每个子文件夹各建一个列表，名字像「第一季」就直接用它。 */
    private void splitFolderToLists(final File dir, final List<File> subs) {
        Toast.makeText(dlgCtx(), L.t("正在按子文件夹建列表…"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                final List<String> names = new ArrayList<String>();
                final List<List<String>> groups = new ArrayList<List<String>>();

                List<String> loose = new ArrayList<String>();
                File[] fs = dir.listFiles();
                if (fs != null) {
                    for (File f : fs) {
                        if (f.isFile() && !f.getName().startsWith(".") && isVideo(f)) {
                            loose.add(f.getAbsolutePath());
                        }
                    }
                }
                if (!loose.isEmpty()) {
                    Collections.sort(loose, new Comparator<String>() {
                        public int compare(String a, String b) {
                            return Sort.natural(new File(a).getName(), new File(b).getName());
                        }
                    });
                    names.add(dir.getName());
                    groups.add(loose);
                }
                for (File sub : subs) {
                    List<String> got = new ArrayList<String>();
                    collect(sub, got, 3000);
                    if (got.isEmpty()) continue;
                    names.add(listNameFor(dir, sub));
                    groups.add(got);
                }

                ui.post(new Runnable() {
                    public void run() {
                        int n = 0;
                        for (int i = 0; i < names.size(); i++) {
                            Library.addOrAppend(MainActivity.this, lists, names.get(i), groups.get(i));
                            n++;
                        }
                        Toast.makeText(dlgCtx(), L.t("已建 ") + n + L.t(" 个列表：") + TextUtils.join("、", names),
                                Toast.LENGTH_LONG).show();
                        page = PAGE_HOME;
                        curList = null;
                        editing = false;
                        adding = false;
                        addTarget = null;
                        selectedPos = 0;
                        renderBottom(0);
                    }
                });
            }
        }).start();
    }

    /** 子文件夹名本身就是「XX 第一季」时直接用，否则带上父文件夹名区分。 */
    private static String listNameFor(File parent, File sub) {
        String p = parent.getName();
        String s = sub.getName();
        String up = s.toUpperCase();
        if (s.contains("季") || up.contains("SEASON") || up.matches("^S\\d+.*")) return s;
        if (s.startsWith(p)) return s;
        return p + " " + s;
    }

    /** 后台递归收集视频，避免大文件夹卡 UI。 */
    private void addFolderToList(final File dir) {
        addFolderToList(dir, null);
    }

    /** nameOverride 为 null 时用文件夹名当列表名。 */
    private void addFolderToList(final File dir, final String nameOverride) {
        Toast.makeText(dlgCtx(), L.t("正在收集「") + dir.getName() + "」…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                final List<String> found = new ArrayList<String>();
                collect(dir, found, 3000);
                ui.post(new Runnable() {
                    public void run() {
                        if (found.isEmpty()) {
                            Toast.makeText(dlgCtx(), L.t("这个文件夹里没有视频"), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        String nm = (nameOverride == null || nameOverride.length() == 0)
                                ? dir.getName() : nameOverride;
                        Library.Item it = Library.addOrAppend(MainActivity.this, lists, nm, found);
                        Toast.makeText(dlgCtx(),
                                L.t("已保存列表「") + it.name + L.t("」共 ") + it.paths.size() + L.t(" 集"),
                                Toast.LENGTH_SHORT).show();
                        curList = it;
                        page = PAGE_LIST;
                        editing = false;
                        adding = false;
                        selectedPos = 0;
                        renderBottom(0);
                    }
                });
            }
        }).start();
    }

    private static void collect(File dir, List<String> out, int limit) {
        if (out.size() >= limit) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        List<File> dirs = new ArrayList<File>();
        List<File> files = new ArrayList<File>();
        for (File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) dirs.add(f);
            else if (isVideo(f)) files.add(f);
        }
        Comparator<File> cmp = new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        };
        Collections.sort(dirs, cmp);
        Collections.sort(files, cmp);
        for (File f : files) {
            if (out.size() >= limit) return;
            out.add(f.getAbsolutePath());
        }
        for (File d : dirs) {
            if (out.size() >= limit) return;
            collect(d, out, limit);
        }
    }

    private void playWholeList() {
        if (curList == null || curList.paths.isEmpty()) return;
        int idx = 0;
        for (int i = 0; i < curList.paths.size(); i++) {
            if (new File(curList.paths.get(i)).canRead()) {
                idx = i;
                break;
            }
        }
        startPlayback(curList.paths.get(idx), curList.paths, idx);
    }

    // ---------------- 播放 ----------------

    private void pick(Object tag) {
        if (tag == null) return;
        if (tag instanceof Integer) {
            openList(((Integer) tag).intValue());
        } else if (tag instanceof File) {
            File f = (File) tag;
            if (f.isDirectory()) {
                openDir(f);
            } else if (adding && addTarget != null) {
                String p = f.getAbsolutePath();
                if (addTarget.paths.contains(p)) {
                    Toast.makeText(dlgCtx(), L.t("已经在列表里了"), Toast.LENGTH_SHORT).show();
                    return;
                }
                addTarget.paths.add(p);
                Sort.sortPaths(addTarget.paths, addTarget.sort);
                Library.save(this, lists);
                Toast.makeText(dlgCtx(),
                        L.t("已加入 ") + f.getName() + L.t("（共 ") + addTarget.paths.size() + L.t(" 集）"),
                        Toast.LENGTH_SHORT).show();
                renderBottom(0);
            } else {
                List<String> pl = new ArrayList<String>();
                int idx = 0;
                for (File e : entries) {
                    if (e.isFile()) {
                        if (e.getAbsolutePath().equals(f.getAbsolutePath())) idx = pl.size();
                        pl.add(e.getAbsolutePath());
                    }
                }
                if (pl.isEmpty()) pl.add(f.getAbsolutePath());
                startPlayback(f.getAbsolutePath(), pl, idx);
            }
        } else if (tag instanceof String) {
            String p = (String) tag;
            if (curList == null) return;
            int idx = curList.paths.indexOf(p);
            if (idx < 0) idx = 0;
            startPlayback(p, curList.paths, idx);
        }
    }

    private void startPlayback(String path, List<String> playlist, int idx) {
        if (kidMode) {
            evaluateKidLock();
            if (kidBlocking()) {
                toast(L.t("现在不能看 · 请家长解锁"));
                return;
            }
        }
        if (dualMode) onExitDual();
        if (player != null) {
            player.release();
            if (player.getView().getParent() != null) container.removeView(player.getView());
            player = null;
        }
        player = new PlayerController(this, this);
        player.setSpeed(playSpeed);
        player.setHold(kidBlocking());   // v1.97：儿童锁/休息生效时不自动起播
        // v1.97：上屏 A 归音源路由管（按「上屏音量」App 增益输出，系统媒体音量顶满）
        AudioRouting.top = player;
        AudioRouting.mode = AudioRouting.MODE_A;
        AudioRouting.apply();
        // 对称闸门：下屏 B 正在放 4K 时，上屏 A 也不许再开 4K（否则一样卡死）
        player.setGuard(new PlayerController.Guard() {
            public String reasonFor(String p) {
                if (second == null || !second.is4K() || p == null) return null;
                int[] a = probe(p);
                if (a == null || !is4KRes(a[0], a[1])) return null;
                return L.t("上屏放不了这部 4K\n下屏正在放 4K。本机同一时刻只能硬解一路 4K。\n· 请选 1080p / 720p 的片；或\n· 先让下屏换成 1080p 再放这部");
            }
        });
        player.setPlaylist(playlist, idx);

        container.addView(player.getView(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (stageView != null) {
            stageView.setVideoActive(true);
            stageView.bringToFront();
            if (hudA != null) hudA.bringToFront();
        }
        playing = true;
        showCtl = true;
        renderBottom(0);
        player.start();
    }

    private void stopPlayback() {
        playing = false;
        showCtl = false;
        if (dualMode) onExitDual();
        if (player != null) {
            player.release();
            if (player.getView().getParent() != null) container.removeView(player.getView());
            player = null;
        }
        AudioRouting.top = null;
        if (stageView != null) {
            stageView.setVideoActive(false);
            stageView.bringToFront();
            if (hudA != null) hudA.bringToFront();
        }
        updateIdle();
        renderBottom(0);
    }

    // ---------------- ControlView.Listener ----------------

    /** v2.00：控制台 / 双源面板的「后台播放」开关（默认关）。开 = 退到后台继续出声；关 = 退后台自动暂停。 */
    public void onBgPlayToggle() {
        bgPlay = !bgPlay;
        getSharedPreferences(PREF_UI, MODE_PRIVATE).edit().putBoolean("bg_play", bgPlay).apply();
        if (controls != null) controls.setBgPlay(bgPlay);
        if (dualView != null) dualView.setBgPlay(bgPlay);
        toast(L.t(bgPlay ? "后台播放：开 · 退到桌面 / 别的应用也继续出声"
                : "后台播放：关 · 退到后台自动暂停，回来接着放"));
        android.util.Log.i("DualPlayer", "bg play -> " + bgPlay);
    }

    public void onPlayPause() {
        if (player != null) player.toggle();
    }

    public void onSeekTo(int ms) {
        if (player != null) {
            player.seekTo(ms);
            if (stageView != null) stageView.flashInfo(player.currentTitle(), ms, player.duration(),
                    player.isPlaying(), L.t("跳转"));
        }
    }

    public void onSkip(int seconds) {
        if (player != null) {
            player.skip(seconds);
            if (stageView != null) stageView.flashInfo(player.currentTitle(), player.position(),
                    player.duration(), player.isPlaying(), (seconds > 0 ? "+" : "") + seconds + L.t(" 秒"));
        }
    }


    public void onPrev() {
        if (player != null) player.prev();
    }

    public void onNext() {
        if (player != null) player.next();
    }

    /** 返回片单：不打断播放。 */
    public void onExit() {
        if (!playing) return;
        showCtl = false;
        renderBottom(0);
        // v2.00：回片单时光标落到正在播的这一集（新起的片单视图默认焦点是第 1 集，会和正在播的错开）
        if (shelf != null && player != null) shelf.focusPath(player.currentPath());
    }

    public void onStopPlay() {
        stopPlayback();
    }

    /** v1.88：倍速在 0.75× / 1.0× / 1.25× / 1.5× / 2.0× 之间循环。 */
    public void onSpeedCycle() {
        if (player == null) return;
        final float[] opts = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
        int next = 0;
        for (int i = 0; i < opts.length; i++) {
            if (Math.abs(opts[i] - playSpeed) < 0.02f) {
                next = (i + 1) % opts.length;
                break;
            }
        }
        playSpeed = opts[next];
        player.setSpeed(playSpeed);
        getSharedPreferences(PREF_UI, MODE_PRIVATE).edit().putFloat("play_speed", playSpeed).apply();
        if (controls != null) controls.setSpeedLabel(playSpeed);
        if (dualView != null) syncDualExtras();
        String t = Math.abs(playSpeed - Math.round(playSpeed)) < 0.01f
                ? String.valueOf((int) Math.round(playSpeed))
                : String.valueOf(playSpeed);
        toast(L.t("倍速 ") + t + "×");
    }

    /** v1.88：外挂字幕开/关（这一集没有同名 .srt / .vtt 时提示一下）。 */
    public void onSubtitleToggle() {
        if (player == null) return;
        if (!player.hasSubtitle()) {
            Toast.makeText(dlgCtx(),
                    L.t("这一集旁边没找到字幕\n把 .srt / .vtt 放到视频同一个文件夹，文件名改成和视频一样：\n例如 第1集.mp4 → 第1集.srt（或 第1集.zh.srt）"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        player.toggleSubtitle();
        if (controls != null) controls.setSubtitleState(true, player.subtitleOn());
        if (dualView != null) syncDualExtras();
        toast(player.subtitleOn() ? L.t("字幕：开（") + player.subtitleLabel() + "）" : L.t("字幕：关"));
    }

    /**
     * v1.88：从头重播当前这一集（同时清掉已记的进度）。
     * v1.96：改名 onRestartPlay —— 原名 onRestart() 正好覆盖了 Activity.onRestart() 生命周期，
     * 没有调 super.onRestart()，切后台再回来 / 起播时触发 SuperNotCalledException 闪退。
     */
    public void onRestartPlay() {
        if (player == null) return;
        player.restartCurrent();
        if (controls != null) controls.setResumeNote("");
        if (dualView != null) syncDualExtras();
        if (stageView != null) {
            stageView.flashInfo(player.currentTitle(), 0, player.duration(), player.isPlaying(), L.t("从头播放"));
        }
        toast(L.t("已从头播放"));
    }

    /** 控制台 / 双源面板上的「✕ 退出软件」（两段确认后才会走到这里）。 */
    public void onQuitApp() {
        quitApp();
    }

    /** 是否正在彻底退出（或已经在收尾）。下屏面板的补拉入口要据此收手。 */
    static boolean isQuitting() {
        MainActivity m = inst;
        return m != null && (m.quitting || m.isFinishing() || m.isDestroyed());
    }

    /** 是否已经在走「彻底退出」流程（防止连点两次重复收尾）。 */
    private boolean quitting;

    /**
     * 彻底退出软件：停播 + 收界面 + 把桌面还给 Gamma + 摘掉任务 + 结束进程。
     *
     * 和按返回退出的区别：返回只是 finish 上屏界面，任务还留在最近任务里、进程也还在；
     * 这里明确把「上屏、下屏、两路播放器、nano 覆盖层」全部收干净，再把任务从最近任务里
     * 摘掉，最后让进程自己退出，做到「点了就真的不在了」。
     *
     * 顺序不能乱：
     *   1) 先退双源（会记进度、释放下屏 B、把下屏画面摘掉）
     *   2) 再放上屏 A 的播放器
     *   3) 把 nano 覆盖层还回去（show_overlay=1），否则下屏桌面出不来 = 全黑
     *   4) 摘掉下屏任务、结束上屏任务，最后才杀进程
     * 杀进程必须放在 3) 之后：属性已经在 releaseAsync() 里同步写完了，进程没了桌面也在。
     */
    public void quitApp() {
        if (quitting) return;
        quitting = true;
        // 先掐掉所有还会「补拉下屏 / 重画界面」的定时任务：
        // 后面 release 播放器会阻塞主线程一两百毫秒，这期间排队到点的 placementCheck 会在
        // quitApp 返回后立刻执行 —— 那时 BottomActivity.instance 已经被 stop() 清空，
        // 它就会把下屏面板重新拉起来（12-14 21:34 的事故：退出瞬间又起了一个 BottomActivity，
        // 被 Gamma 判成「异常退出」→ pending_exit → 强制停止 + 弹出「Suspended software 双览」）。
        resumed = false;
        ui.removeCallbacks(placementCheck);
        if (bottomGoneTask != null) {
            ui.removeCallbacks(bottomGoneTask);
            bottomGoneTask = null;
        }
        android.util.Log.i("DualPlayer", "quitApp: full exit requested (dual=" + dualMode
                + " playing=" + playing + ")");
        // 0) 先扣住覆盖层交还：后面 onPause/onStop/onDestroy 里的 release 全部忽略，
        //    绝不能在界面还看得见的时候写 show_overlay=1（会被 Gamma 当成按 HOME → 挂起卡片卡死）。
        Nano.holdForQuit();
        onVolLeaveForeground("quitApp");   // v1.99：彻底退出前先还原系统媒体音量
        // 1) 双源在播就先走正规退出双源（记下 B 的进度、释放下屏 B、清下屏画面）
        try {
            if (dualMode) onExitDual();
        } catch (Throwable t) {
            android.util.Log.w("DualPlayer", "quitApp: exit dual failed: " + t);
        }
        // 关掉可能还开着的说明框（它挂在界面上，界面结束前先收掉）
        try {
            if (blockDlg != null && blockDlg.isShowing()) blockDlg.dismiss();
        } catch (Throwable ignored) {
        }
        // 2) 上屏 A 的播放器释放掉，别让解码器跟着进程残留
        try {
            if (player != null) {
                player.release();
                if (player.getView() != null && player.getView().getParent() != null) {
                    container.removeView(player.getView());
                }
                player = null;
            }
        } catch (Throwable t) {
            android.util.Log.w("DualPlayer", "quitApp: release A failed: " + t);
        }
        playing = false;
        showCtl = false;
        // 3) 先把界面收掉：下屏任务摘掉、上屏任务也从最近任务里摘掉。
        //    注意这里**不能**先写 show_overlay=1（2026-12-14 22:29 的挂起卡片就是这么来的）：
        //    界面还看得见时写 1，Gamma 会当成「用户按了 HOME」把退出当成挂起，截标题弹
        //    「Suspended software 双览」卡片；随后进程被杀，卡片后面没有可恢复的应用 → 假死。
        BottomActivity.stop(this);
        try {
            finishAndRemoveTask();
        } catch (Throwable t) {
            finish();
        }
        // 4) 等窗口真正退场（Activity 走完 pause/stop/destroy、Gamma 侧没有前台应用了），
        //    再把 nano 覆盖层还给 Gamma —— 此时覆盖层按 launcher 模式直接画正常桌面 XMB。
        // 5) 覆盖层交还后再留一点时间让 Gamma 把桌面画出来，最后结束进程。
        //    用独立的 Handler：onDestroy 里会清空 ui 的消息，挂在 ui 上会被一起清掉。
        final Handler exitH = new Handler(Looper.getMainLooper());
        exitH.postDelayed(new Runnable() {
            @Override
            public void run() {
                android.util.Log.i("DualPlayer", "quitApp: ui gone -> release overlay");
                Nano.finishQuitRelease();
                exitH.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        android.util.Log.i("DualPlayer", "quitApp: killProcess");
                        android.os.Process.killProcess(android.os.Process.myPid());
                    }
                }, 500);
            }
        }, 400);
    }

    // ---------------- 双源模式 ----------------

    /** 从控制台进入双源：下屏先起播下一集（B 默认静音，音源仍在上屏 A），随后进选片态。 */
    public void onEnterDual() {
        if (!playing || dualMode) return;
        if (BottomActivity.instance == null) {
            Toast.makeText(dlgCtx(), L.t("下屏还没就绪，请稍候"), Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> base = null;
        int startIdx = 0;
        if (curList != null && !curList.paths.isEmpty()) {
            base = curList.paths;
        } else if (player != null) {
            base = player.playlistSnapshot();
        }
        if (base == null || base.isEmpty()) {
            // 文件夹/单文件播放：用当前目录里的视频当 B 的片单
            base = new ArrayList<String>();
            for (File e : entries) if (e.isFile() && isVideo(e)) base.add(e.getAbsolutePath());
            if (current != null && isVideo(current) && base.isEmpty()) base.add(current.getAbsolutePath());
        }
        if (base.isEmpty()) {
            Toast.makeText(dlgCtx(), L.t("没有可用于副屏的视频"), Toast.LENGTH_SHORT).show();
            return;
        }
        // B 从 A 当前片的下一集开始，尽量和上屏不同
        int aIdx = 0;
        if (curList != null && player != null) {
            int i = curList.paths.indexOf(player.currentPath());
            if (i >= 0) aIdx = i;
        }
        startIdx = (aIdx + 1) % base.size();
        String forced = debugBPath;
        debugBPath = null;
        if (forced != null) {
            pickFromCtl = false;
            enterDual(base, startIdx, forced, 0, false, false);
            return;
        }
        // 双屏只有一个入口「◫ 双屏同放」：先把下屏选片台立起来（B 不开播），
        // 用户在列表里挑一部、点下去才开始放；按返回 = 取消，回控制台。
        pickFromCtl = true;
        enterDual(base, startIdx, null, 0, true, true);
    }

    /**
     * 双源统一入口。
     * @param list    B 的片单
     * @param idx     起始项
     * @param path    非空 = 直接放这一部（续播用），空 = 从 idx 开始
     * @param startMs 续播位置（-1/0 = 从头）
     * @param pick    是否先出选片态
     * @param noAutoPlay true = 只把下屏的「选片台」立起来，B 不开播（等用户挑完再播）
     */
    private void enterDual(List<String> list, int idx, String path, int startMs, boolean pick,
                           boolean noAutoPlay) {
        dualList = new ArrayList<String>(list);
        // 指定了要放哪一部（续播/指定片）→ 把起始项对齐到它在片单里的位置，
        // 否则 surface 回调会按 idx 打开另一集（曾经因此续播/指定都放错片）。
        int useIdx = Math.max(0, idx);
        if (path != null) {
            int i = dualList.indexOf(path);
            if (i >= 0) {
                useIdx = i;
            } else {
                dualList.add(0, path);
                useIdx = 0;
            }
        }
        idx = useIdx;
        second = new SecondPlayer(BottomActivity.instance, this);
        second.setSpeed(playSpeed);   // 沿用面板里选的倍速
        second.setHold(kidBlocking());   // v1.97：正常进双源为 false；被儿童锁/休息挡住时不起播
        // 所有下屏开播路径（续播 / 换片 / 上一集下一集 / 自动连播）都过这道闸：两路 4K 一律拦下
        second.setGuard(new SecondPlayer.Guard() {
            public String reasonFor(String p) {
                return blockTwo4K(p) ? blockText() : null;
            }
        });
        second.setPlaylist(dualList, idx);
        dualMode = true;
        dualTarget = 1;              // 进双源默认用按键控制下屏 B（全屏看的就是它）
        // 进来把规则说一次就走：不常显，2.6 秒后自己淡掉
        hudFlash(L.t("◉ 按键控：下屏 B · R3 切换"), true, 2600);
        dualBlockMsg = null;
        AudioRouting.top = player;
        AudioRouting.bot = second;
        AudioRouting.set(AudioRouting.MODE_A);   // 默认仍上屏出声，B 静音

        String target = path != null ? path : (dualList.isEmpty() ? null : dualList.get(Math.max(0, idx)));
        if (target != null && blockTwo4K(target)) {
            // 实机日志：第二路 4K HEVC 解码器 configureCodec → startCodec 直接失败
            // （[hevcD_32] configureCodec: Failed to set updated param coded.size / Codec failed to start）。
            // 与其黑屏，不如说明清楚并把用户留在选片态。
            dualBlockMsg = blockText();
            second.setAutoStart(false);     // 关键：别让 surface 回调又把 4K 拉起来
            second.showHint(dualBlockMsg);
            bPickMode = true;
            pickSource = 0;
            pickListIdx = -1;
            pickDir = Environment.getExternalStorageDirectory();
            renderBottom(0);
            // 这里**不弹窗**：这只是系统替用户挑的「下一集」撞上了 4K，用户还没做任何选择。
            // 弹窗留到他真正在列表里选中某一集并确认播放时（pickChoose）再出，
            // 列表顶部会有一行「上屏在放 4K · 下屏只能选 1080p 及以下」，够他判断。
            android.util.Log.w("DualPlayer", "dual blocked: two 4K streams, B=" + new File(target).getName());
            return;
        }

        if (path != null) second.setStartPosition(startMs);
        if (noAutoPlay) {
            // 选片台阶段：贴上去但绝不解码。少了这一句，surface 回调会立刻把上一集拉起来播，
            // 用户耳朵里没声（B 默认静音）、眼睛里是选片列表，根本不知道 B 已经在后台放了。
            second.setAutoStart(false);
            second.showHint(L.t("还没给下屏选片\n从列表里挑一集 → 选好即开播\n（返回 = 取消，回控制台）"));
        }
        bPickMode = pick;
        pickSource = 0;
        pickListIdx = -1;
        pickDir = Environment.getExternalStorageDirectory();
        renderBottom(0);                 // 这里会把 B 的画面贴上 → surface 回调里按 pendingStart 起播
        if (!noAutoPlay) second.start(); // 已经起播则只挂进度 ticker
        if (dualView != null) {
            dualView.setTitle(L.t("副屏 B · ") + second.currentTitle());
            dualView.setAudio(AudioRouting.name());
            if (!pick) {
                dualView.setPanelOpen(false);   // 续播直接全屏看片
                // 进双源先把「这条规则」说一次：默认控下屏 B，要控上屏按 R3
                dualView.showBanner(L.t("按键控：下屏 B · 底部快捷条可点 · 菜单开面板"), 1800);
            }
        }
        android.util.Log.i("DualPlayer", "dual mode ON (" + (pick ? "pick" : "resume") + ") B idx="
                + idx + "/" + dualList.size() + (path != null ? " start=" + startMs + "ms" : ""));
    }

    /**
     * 两路 4K 的解码器在这台机器上起不来（实测：第二路 configureCodec 直接失败/卡死，
     * 整个画面冻住）。不管什么编码，只要上屏在放 4K、下屏目标也是 4K 就拦。
     * 上屏是不是 4K：先看正在播的真实宽高（最准），拿不到再读文件头。
     */
    private boolean blockTwo4K(String bPath) {
        if (swapping) return false;                                // 对调中：顺序自己保证单路 4K
        if (player == null || bPath == null) return false;
        boolean a4k = player.is4K();                               // 上屏实际解出来的就是 4K（最准）
        if (!a4k) {
            int[] a = probe(player.currentPath());                 // 不然读一下上屏片头
            a4k = a != null && is4KRes(a[0], a[1]);
        }
        if (!a4k) return false;                                    // 上屏不是 4K：下屏随便放，不探文件
        int[] b = probe(bPath);
        return b != null && is4KRes(b[0], b[1]);
    }

    /** 只查缓存，不碰磁盘：选片列表逐行判断用，避免 157 集一集一集读盘把界面卡住。 */
    private boolean blockTwo4Kcached(String bPath) {
        if (player == null || !player.is4K() || bPath == null) return false;
        int[] b;
        synchronized (probeCache) { b = probeCache.get(bPath); }
        return b != null && is4KRes(b[0], b[1]);
    }

    private String blockText() {
        return L.t("下屏放不了这部 4K\n")
                + L.t("上屏正在放 4K。本机同一时刻只能硬解一路 4K，\n")
                + L.t("下屏再开 4K 会让第二路解码器卡死（画面冻住）。\n")
                + L.t("· 下屏请选 1080p / 720p 的片；或\n")
                + L.t("· 上屏先换成 1080p，下屏就能放这部 4K。");
    }

    /** 读视频头拿尺寸/编码（只读索引，几毫秒），结果缓存。 */
    private int[] probe(String path) {
        if (path == null) return null;
        int[] c;
        synchronized (probeCache) { c = probeCache.get(path); }
        if (c != null) return c;
        int[] out = null;
        MediaExtractor ex = null;
        try {
            // 先走 MediaExtractor：只读容器索引里那条视频轨的宽高，比 Retriever 快也更稳
            ex = new MediaExtractor();
            ex.setDataSource(path);
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.containsKey(MediaFormat.KEY_MIME) ? f.getString(MediaFormat.KEY_MIME) : "";
                if (mime == null || !mime.startsWith("video/")) continue;
                int w = f.containsKey(MediaFormat.KEY_WIDTH) ? f.getInteger(MediaFormat.KEY_WIDTH) : 0;
                int h = f.containsKey(MediaFormat.KEY_HEIGHT) ? f.getInteger(MediaFormat.KEY_HEIGHT) : 0;
                if (w > 0 && h > 0) {
                    out = new int[]{w, h, mime.toLowerCase().contains("hevc") ? 1 : 0};
                    break;
                }
            }
        } catch (Throwable t) {
            android.util.Log.w("DualPlayer", "probe(extractor) failed " + path + " : " + t);
        } finally {
            try { if (ex != null) ex.release(); } catch (Throwable ignored) {}
        }
        if (out == null) {
            // 兜底：有些封装 Extractor 拿不到宽高，再用 Retriever 试一次
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(path);
                String w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                String mime = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE);
                if (w != null && h != null) {
                    int hevc = (mime != null && mime.toLowerCase().contains("hevc")) ? 1 : 0;
                    out = new int[]{Integer.parseInt(w), Integer.parseInt(h), hevc};
                }
            } catch (Throwable t) {
                android.util.Log.w("DualPlayer", "probe(retriever) failed " + path + " : " + t);
            } finally {
                try { r.release(); } catch (Throwable ignored) {}
            }
        }
        if (out != null) { synchronized (probeCache) { probeCache.put(path, out); } }
        return out;
    }

    /** 4K 级分辨率：看长边（覆盖 3840×2160、3840×1600 宽银幕、竖屏等所有情况）。 */
    private static boolean is4KRes(int w, int h) {
        return Math.max(w, h) >= 3400;
    }

    /**
     * 下屏选到 / 被自动安排到「放不了的 4K」时，在下屏弹一个说明框。
     *
     * 为什么不能只写在视频框里：选片时画面还没切过去，用户看不到那句提示，
     * 得退出来才知道为什么没反应。所以选择这一下就把原因摆出来，弹窗只说明不阻拦操作。
     */
    private void promptBBlocked(final String path) {
        if (path == null) return;
        if (blockDlg != null && blockDlg.isShowing()) return;
        int[] b = probe(path);
        String res = b != null ? (b[0] + "×" + b[1]) : "4K";
        String name = new File(path).getName();
        blockDlg = new AlertDialog.Builder(dlgCtx())
                .setTitle(L.t("下屏放不了这部 4K"))
                .setMessage("《" + name + L.t("》是 ") + res + L.t("，上屏正在放 4K。\n\n")
                        + L.t("这台机同一时刻只能硬解一路 4K：下屏再开 4K，第二路解码器起不来，")
                        + L.t("两块屏会一起冻住，只能强制重启。\n\n")
                        + L.t("可以这样：\n")
                        + L.t("· 下屏换 1080p / 720p 的片（列表里放不了的 4K 集已变灰并注明）\n")
                        + L.t("· 或先把上屏换成 1080p，下屏就能放这部"))
                .setPositiveButton(L.t("知道了"), null)
                .create();
        blockDlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) {
                blockDlg = null;
                modalOpen = false;
            }
        });
        // 弹窗自己拿着焦点，物理键不会进 handleKey：手柄 A / B / 确认 / 返回都在这里关掉它。
        // （实测：弹窗开着时 keyevent 根本到不了 Activity，只有弹窗窗口收到。）
        blockDlg.setOnKeyListener(new DialogInterface.OnKeyListener() {
            public boolean onKey(DialogInterface d, int keyCode, KeyEvent e) {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return true;   // 抬起事件吞掉，别重复处理
                switch (keyCode) {
                    case KeyEvent.KEYCODE_BUTTON_A:
                    case KeyEvent.KEYCODE_BUTTON_B:
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_BACK:
                        if (blockDlg != null && blockDlg.isShowing()) blockDlg.dismiss();
                        android.util.Log.i("DualPlayer", "block dialog closed by key=" + keyCode);
                        return true;
                }
                return true;   // 其它键一律吞掉：弹窗期间别让后面偷偷换片
            }
        });
        modalOpen = true;
        blockDlg.show();
        android.util.Log.i("DualPlayer", "prompt blocked B: " + name + " (" + res + ")");
    }

    /** 给单屏控制台信息卡补「第 k / N 集」和「下一集」标题（没有播放器就清空）。 */
    private void updateControlsEpisodeInfo() {
        if (controls == null) return;
        if (player == null) {
            controls.setEpisodeInfo(-1, 0, null);
            return;
        }
        try {
            java.util.List<String> pl = player.playlistSnapshot();
            int idx = player.currentIndex();
            String next = "";
            if (pl != null && idx >= 0 && idx + 1 < pl.size()) {
                String np = pl.get(idx + 1);
                if (np != null) {
                    next = ShelfView.prettyEpisodeName(new File(np).getName());
                }
            }
            controls.setEpisodeInfo(idx, pl == null ? 0 : pl.size(), next);
        } catch (Throwable t) {
            controls.setEpisodeInfo(-1, 0, null);
        }
    }

    /** 儿童控制台顶部常显那句「现在是这批儿童片单里的第几集」；普通模式返回 null（用默认标签）。 */
    private String dualStateLine() {
        // 顶部只有一个「儿童模式」胶囊：集数交给 setEpisodeInfo 的「第 k / N 集」，别重复显示两遍
        if (!playing || dualMode || !kidMode) return null;
        return L.t("儿童模式");
    }

    /**
     * 退出双屏 = 停下下屏 B、上屏 A 继续，回到「单屏播放控制台」。
     *
     *   1) 立刻把 B 的画面从下屏摘掉（clearDual），下屏不留任何视频；
     *   2) 释放 B、音源回上屏满音量；
     *   3) 回控制台页——不记「上次下屏那部」（v1.81），下次要双屏就重新「◫ 双屏同放」。
     */
    public void onExitDual() {
        if (!dualMode) return;
        dualMode = false;
        boolean wasChoosing = pickFromCtl || (second != null && !second.isPrepared());
        bPickMode = false;
        pickFromCtl = false;
        pickScreen = null;
        pendingEnterDual = false;
        dualBlockMsg = null;
        BottomActivity b = BottomActivity.instance;
        if (b != null) {
            b.hidePick();
            b.clearDual();          // 先离屏，再释放播放器
        }
        if (second != null) {
            second.release();
            second = null;
        }
        AudioRouting.bot = null;
        AudioRouting.resetTop();
        hideHudA();
        dualView = null;
        if (playing) showCtl = true;   // 固定回控制台，不落到片单页；不记任何「上次下屏」
        renderBottom(0);
        Toast.makeText(dlgCtx(), wasChoosing
                ? L.t("回到控制台 · 下屏没有开播任何片子")
                : L.t("已退出双屏 · 下屏回到播放控制台"), Toast.LENGTH_SHORT).show();
        android.util.Log.i("DualPlayer", "dual mode OFF -> bottom back to control view");
    }

    /** 双源面板的「■ 停止」：两屏都停，退回片单/首页，双屏状态一次清干净。 */
    public void onStopAll() {
        android.util.Log.i("DualPlayer", "dual stop all");
        stopPlayback();
    }

    // ---------------- DualView.Listener ----------------
    public void onAudioCycle() {
        AudioRouting.cycle();
        if (dualView != null) dualView.setAudio(AudioRouting.name());
        refreshGadget();   // 音源切换后两路独立音量值不变，只刷新面板读数
    }
    public void onPickB() { openPick(); }

    /* 面板上的 ⏮ / ▶⏸ / ±10s / 进度条不再固定打给下屏 B：
       面板顶部写着「按键作用：上屏 A / 下屏 B」，那按下按钮就该作用在那一块屏上。
       旧版这里全写死 second（下屏），所以用户在上屏看片时点面板的「下一曲」，
       动的永远是下屏的列表 —— 这就是「切来切去还是下屏幕」的根因。 */
    public void onPanelPlayPause() { if (dualTarget == 1) secondToggle(); else onPlayPauseA(); }
    public void onPanelPrev() { if (dualTarget == 1) secondPrev(); else onPrev(); }
    public void onPanelNext() { if (dualTarget == 1) secondNext(); else onNext(); }
    public void onPanelSkip(int seconds) { if (dualTarget == 1) secondSkip(seconds); else onSkip(seconds); }
    public void onPanelSeek(int ms) { if (dualTarget == 1) secondSeek(ms); else playerSeek(ms); }

    /** 面板/快捷条「↺ 从头」：作用屏是下屏 B 就重播 B，否则重播上屏 A。 */
    public void onPanelRestart() {
        if (dualTarget == 1) {
            if (second == null || !second.isPrepared()) {
                toast(L.t("下屏还没准备好"));
                return;
            }
            second.restartCurrent();
            toast(L.t("下屏已从头播放"));
        } else {
            if (player == null || !player.isPrepared()) {
                toast(L.t("上屏还没准备好"));
                return;
            }
            onRestartPlay();
        }
        syncDualExtras();
    }

    /**
     * 面板/快捷条「倍速」：按作用屏切换 0.75× / 1.0× / 1.25× / 1.5× / 2.0×。
     *
     * 上屏 A 和下屏 B 各自记自己的倍速：控 B 时只改 B 的 MediaPlayer，不动上屏的
     * playSpeed（否则切回 A 时按钮显示 1.25×、A 其实还在 1.0×，读数对不上）。
     */
    public void onPanelSpeedCycle() {
        final float[] opts = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
        if (dualTarget == 1) {
            if (second == null) return;
            float cur = second.speed();
            int next = 0;
            for (int i = 0; i < opts.length; i++) {
                if (Math.abs(opts[i] - cur) < 0.02f) {
                    next = (i + 1) % opts.length;
                    break;
                }
            }
            second.setSpeed(opts[next]);
            syncDualExtras();
            String t = Math.abs(opts[next] - Math.round(opts[next])) < 0.01f
                    ? String.valueOf((int) Math.round(opts[next]))
                    : String.valueOf(opts[next]);
            toast(L.t("下屏倍速 ") + t + "×");
        } else {
            onSpeedCycle();
            syncDualExtras();
        }
    }

    /** 面板/快捷条「字幕」：按作用屏切换那一块屏的外挂字幕开/关。 */
    public void onPanelSubtitleToggle() {
        if (dualTarget == 1) {
            if (second == null) return;
            if (!second.hasSubtitle()) {
                Toast.makeText(dlgCtx(),
                        L.t("下屏这一集旁边没找到字幕\n把 .srt / .vtt 放到视频同一个文件夹，文件名改成和视频一样：\n例如 第1集.mp4 → 第1集.srt（或 第1集.zh.srt）"),
                        Toast.LENGTH_LONG).show();
                return;
            }
            second.toggleSubtitle();
            syncDualExtras();
            toast(second.subtitleOn() ? L.t("下屏字幕：开（") + second.subtitleLabel() + "）" : L.t("下屏字幕：关"));
        } else {
            onSubtitleToggle();
        }
        syncDualExtras();
    }

    /** 点面板顶部标签 / 左上角胶囊 = 手柄 R3：切换按键作用屏。 */
    public void onTargetToggle() { dualTargetToggle(); }

    /** 面板上的「⇅ 对调」：等于按 Y（不用记组合键也能换）。 */
    public void onSwapScreens() {
        android.util.Log.i("DualPlayer", "swap by panel button");
        swapScreens();
    }

    /**
     * 控制台（单屏）那颗「⇅ 对调」。单屏时它一定不生效，所以不能装没事 ——
     * 顶部飘一句 + 控制台标签改文案 + Toast，三处都给同一个意思：先去双源播放。
     */
    public void onSwapCtl() {
        if (!dualMode || player == null || second == null) {
            long now = android.os.SystemClock.uptimeMillis();
            // 连点/长按（实测 5 秒能刷 20 次）只提示一次：刷屏反而让人以为「什么也没发生」
            if (now - swapHintAt < 1500) return;
            swapHintAt = now;
            android.util.Log.i("DualPlayer", "swap ignored: single screen");
            hudFlash(L.t("上下对调要两块屏都在放片"), true, 2600);
            Toast.makeText(dlgCtx(), L.t("对调要两块屏都在放片：先用「双屏同放」让下屏也放一部"), Toast.LENGTH_SHORT).show();
            return;
        }
        swapScreens();
    }

    /** 双源面板里的「全部键位说明」：整页说明叠在 B 画面之上，关掉后 B 一秒都没断。 */
    public void onHelp() { openHelp(); }


    // ---------------- 双源播放态：按键作用于「当前控制目标」 ----------------
    private void secondToggle() { if (second != null) second.toggle(); }
    private void secondSkip(int s) { if (second != null) second.skip(s); }
    private void secondSeek(int ms) { if (second != null) second.seekTo(ms); }
    private void secondPrev() {
        if (second == null) return;
        int before = second.index();
        second.prev();
        if (second.index() == before) toast(L.t("已经是下屏 B 的第 1 集（") + second.playlistSize() + L.t(" 集）"));
    }
    private void secondNext() {
        if (second == null) return;
        int before = second.index();
        second.next();
        if (second.index() == before) toast(L.t("已经是下屏 B 的最后一集（") + second.playlistSize() + L.t(" 集）"));
    }
    private void onPlayPauseA() {
        if (player == null || !player.isPrepared()) { toast(L.t("上屏 A 还没准备好")); return; }
        player.toggle();
    }
    private void playerSeek(int ms) { if (player != null && player.isPrepared()) player.seekTo(ms); }

    /* ---------------- 动作回执：每一次播放动作都在「被控那块屏」上写一句 ----------------
       用户的原话是「操作多感觉自己乱了」。光靠左上角那句「控 B」还不够——
       按了 ⏭ 到底动的是 A 还是 B，得当场看得见。所以 A 屏闪 hudA、B 屏闪 banner，
       内容统一成「动作 · 哪块屏 · 第几集」。 */
    private void noteAction(String what, boolean onB) {
        if (!dualMode) return;
        if (onB) {
            if (dualView != null) dualView.showBanner(what + L.t(" · 下屏 B"), 1200);
        } else {
            hudFlash("◉ " + what + L.t(" · 上屏 A"), false, 1200);
        }
    }

    private void dualPlayPause() {
        boolean onB = dualTarget == 1;
        android.util.Log.i("DualPlayer", "dual A/V " + (onB ? "B" : "A"));
        if (onB) {
            if (second != null) second.toggle();
            noteAction(second != null && second.isPlaying() ? L.t("▶ 播放") : L.t("⏸ 暂停"), true);
        } else {
            onPlayPause();
            noteAction(player != null && player.isPlaying() ? L.t("▶ 播放") : L.t("⏸ 暂停"), false);
        }
    }

    private void dualSkip(int seconds) {
        boolean onB = dualTarget == 1;
        android.util.Log.i("DualPlayer", "dual skip " + seconds + " on " + (onB ? "B" : "A"));
        String act = (seconds > 0 ? "⏩ +" : "⏪ ") + Math.abs(seconds) + "s";
        if (onB) {
            if (second != null) second.skip(seconds);
            noteAction(act, true);
        } else {
            onSkip(seconds);
            noteAction(act, false);
        }
    }

    private void dualPrev() {
        boolean onB = dualTarget == 1;
        android.util.Log.i("DualPlayer", "dual prev on " + (onB ? "B" : "A"));
        if (onB) {
            secondPrev();
            noteAction("⏮ " + shortName(second == null ? null : second.currentTitle()), true);
        } else {
            onPrev();
            noteAction("⏮ " + shortName(player == null ? null : player.currentTitle()), false);
        }
    }

    private void dualNext() {
        boolean onB = dualTarget == 1;
        android.util.Log.i("DualPlayer", "dual next on " + (onB ? "B" : "A"));
        if (onB) {
            secondNext();
            noteAction("⏭ " + shortName(second == null ? null : second.currentTitle()), true);
        } else {
            onNext();
            noteAction("⏭ " + shortName(player == null ? null : player.currentTitle()), false);
        }
    }

    /** 提示条里放不下整条片名，砍掉扩展名、超长截断。 */
    private String shortName(String title) {
        if (title == null) return "";
        String t = title;
        int dot = t.lastIndexOf('.');
        if (dot > 0) t = t.substring(0, dot);
        return t.length() > 22 ? t.substring(0, 21) + "…" : t;
    }

    /* ================= 上下屏对调（L1 + R1 同时按） ================= */

    /** 组合判定窗口：两侧在这个时间内先后按下就算「一起按」。 */
    private static final int LR_COMBO_MS = 220;
    private long l1DownAt, r1DownAt;
    private long swapHintAt;          // 单屏点「对调」的提示节流（连点只提示一次）
    /** 正在做上下对调：这段时间里 4K 闸门让路（顺序已保证不会同时占两路 4K）。 */
    private boolean swapping;
    private final Runnable skipLTask = new Runnable() {
        public void run() { dualSkip(-10); }
    };
    private final Runnable skipRTask = new Runnable() {
        public void run() { dualSkip(10); }
    };

    /**
     * L1 / R1：单按还是 ±10 秒，两边一起按就是「上下屏对调」。
     *
     * 为什么要等 220ms：单按的快退/快进必须等一下，看另一边会不会在窗口内按下来。
     * 220ms 人基本感觉不出来，但足够区分「单按」和「一起按」。
     *
     * @param dir -1 = L1，+1 = R1
     */
    private boolean lrCombo(int dir) {
        long now = android.os.SystemClock.uptimeMillis();
        if (dir < 0) {
            if (r1DownAt > 0 && now - r1DownAt <= LR_COMBO_MS) {
                r1DownAt = 0;
                l1DownAt = 0;
                ui.removeCallbacks(skipLTask);
                ui.removeCallbacks(skipRTask);
                swapScreens();
                return true;
            }
            l1DownAt = now;
            ui.removeCallbacks(skipLTask);
            ui.postDelayed(skipLTask, LR_COMBO_MS);
            return true;
        }
        if (l1DownAt > 0 && now - l1DownAt <= LR_COMBO_MS) {
            r1DownAt = 0;
            l1DownAt = 0;
            ui.removeCallbacks(skipLTask);
            ui.removeCallbacks(skipRTask);
            swapScreens();
            return true;
        }
        r1DownAt = now;
        ui.removeCallbacks(skipRTask);
        ui.postDelayed(skipRTask, LR_COMBO_MS);
        return true;
    }

    /**
     * 上下屏对调：上屏改放原来下屏那部、下屏改放原来上屏那部，两边都从原进度接着放。
     * 片单一起换，所以交换之后按「下一集」走的还是各自原来那条线。
     *
     * 两个坑，都踩过：
     * 1. 4K 闸门：下屏正放着 4K 时，上屏去开 4K 会被闸门静默拦下（不换片、不提示），
     *    结果两屏最后放的是同一部片、4K 那路凭空消失。对调期间必须关掉闸门（swapping）。
     * 2. 双 4K：本机同时只能硬解一路 4K。所以先让「当前占着 4K 解码器的那一侧」换片
     *    （openAt 一进来就 releaseMp，解码器当场释放），再让另一侧开 4K。
     */
    private void swapScreens() {
        if (!dualMode) {
            hudFlash(L.t("上下对调只在双屏同放时可用"), true, 2400);
            return;
        }
        if (player == null || second == null) return;
        String aPath = player.currentPath();
        String bPath = second.currentPath();
        if (aPath == null || bPath == null || aPath.length() == 0 || bPath.length() == 0) {
            hudFlash(L.t("有一块屏还没在放片，两边都放上再对调"), true, 2600);
            return;
        }
        java.util.List<String> aList = player.playlistSnapshot();   // 上屏现有片单
        java.util.List<String> bList = second.playlistSnapshot();   // 下屏现有片单
        int aIdx = Math.max(0, aList.indexOf(aPath));
        int bIdx = Math.max(0, bList.indexOf(bPath));
        int aPos = (int) Math.max(0, player.position());
        int bPos = (int) Math.max(0, second.position());

        boolean b4k = second.is4K();          // 4K 现在在下屏？
        swapping = true;                      // 对调期间两边的 4K 闸门都放开，顺序由下面保证
        try {
            if (b4k) {
                // 先让下屏去开放上屏那部（通常是 1080p）：这一步释放掉 4K 解码器
                second.setPlaylist(aList, aIdx);
                second.setStartPosition(aPos);
                second.reload();          // 不是 start()：下屏在播时 start() 会早退，根本换不了片
                // 4K 解码器空出来了，上屏再接这部 4K
                player.setPlaylist(bList, bIdx);
                player.setStartPosition(bPos);
                player.start();
            } else {
                // 4K 在上屏（或都没有 4K）：上屏先换，释放它自己的解码器，下屏再开
                player.setPlaylist(bList, bIdx);
                player.setStartPosition(bPos);
                player.start();
                second.setPlaylist(aList, aIdx);
                second.setStartPosition(aPos);
                second.reload();      // 同上：必须强制重开，start() 在播时是空操作
            }
        } finally {
            swapping = false;
        }

        dualBlockMsg = null;
        if (dualView != null) dualView.setGadgetValues(currentBrightPct(), volumeTopPct(), volumeBotPct());
        renderBottom(0);
        hudFlash(L.t("上下屏已对调"), true, 1800);
        if (dualView != null) dualView.showBanner(L.t("⇅ 上下屏已对调"), 1600);
        android.util.Log.i("DualPlayer", "swap screens: A<-" + new File(bPath).getName() + "@" + bPos
                + "  B<-" + new File(aPath).getName() + "@" + aPos + " b4k=" + b4k);
    }

    private void dualTargetToggle() {
        dualTarget = dualTarget == 1 ? 0 : 1;
        boolean isB = dualTarget == 1;
        applyTargetFlash();                                // 上屏：闪一句就走（2 秒淡出）
        if (dualView != null) dualView.flashTarget(isB);   // 下屏：胶囊跳一下 + 顶上闪一行小字
        pulseHudA();                                       // 上屏：左上角小条跳一下（不弹大 Toast）
        android.util.Log.i("DualPlayer", "dual target -> " + (isB ? "B" : "A"));
    }

    /**
     * 上屏小条跳一下当回执。
     *
     * 以前这里弹的是系统 Toast（还一次弹两个：上屏一个、下屏一个），字号是系统默认的大号，
     * 两块屏同时出现两个大白框，正好压住左上角的「按键控：X」——用户说的「提示框和字太大、
     * 和左上角提示重叠」就是它。现在真正要说的那句话已经常显在左上角了，只需要让它动一下。
     */
    private void pulseHudA() {
        if (hudA == null || hudA.getVisibility() != View.VISIBLE) return;
        hudA.animate().cancel();
        hudA.setScaleX(1f);
        hudA.setScaleY(1f);
        hudA.animate().scaleX(1.08f).scaleY(1.08f).setDuration(110)
                .withEndAction(new Runnable() {
                    public void run() {
                        if (hudA != null) hudA.animate().scaleX(1f).scaleY(1f).setDuration(160).start();
                    }
                }).start();
    }

    /** 只同步状态（不弹任何提示）：renderBottom 每次重建下屏都会调它，不能在这里闪文字。 */
    private void applyTarget() {
        boolean isB = dualTarget == 1;
        if (dualView != null) {
            dualView.setTarget(isB);
            pushTargetInfo();
            syncDualExtras();
        }
    }

    /**
     * 面板/快捷条上与单屏控制台对齐的 3 个状态：倍速读数 + 当前作用屏的字幕状态。
     * 切作用屏、换集、点按钮后都要刷一次，否则按钮上会显示另一块屏的旧状态。
     */
    private void syncDualExtras() {
        if (dualView == null) return;
        boolean has, on;
        float sp;
        if (dualTarget == 1 && second != null) {
            has = second.hasSubtitle();
            on = second.subtitleOn();
            sp = second.speed();                 // 下屏自己的倍速
        } else if (player != null) {
            has = player.hasSubtitle();
            on = player.subtitleOn();
            sp = player.speed();                 // 上屏自己的倍速
        } else {
            has = false;
            on = true;
            sp = playSpeed;
        }
        dualView.setSpeedLabel(sp);
        dualView.setSubtitleState(has, on);
    }

    /** 切换作用屏时才用：同步状态 + 上屏闪一句「现在控谁」，2 秒后自动淡出。 */
    private void applyTargetFlash() {
        applyTarget();
        hudFlash(dualTarget == 1 ? L.t("◉ 按键控：下屏 B") : L.t("◉ 按键控：上屏 A"),
                dualTarget == 1, 2000);
    }

    /** 面板 / 进度条显示的是「作用屏」那一块的内容——切到 A 就换成上屏的片名和进度。 */
    private void pushTargetInfo() {
        if (dualView == null) return;
        if (dualTarget == 1) {
            if (second != null && second.isPrepared() && second.currentPath() != null) {
                dualView.setTitle(L.t("下屏 B · ") + second.currentTitle());
                dualView.setBInfo(second.duration());
                dualView.setProgress(second.position());
                dualView.setPlaying(second.isPlaying());
            }
        } else {
            if (player != null && player.isPrepared()) {
                dualView.setTitle(L.t("上屏 A · ") + player.currentTitle());
                dualView.setBInfo(player.duration());
                dualView.setProgress(player.position());
                dualView.setPlaying(player.isPlaying());
            }
        }
    }

        /** 调试用：打印对话框按钮的屏幕坐标。下屏有 FLAG_SECURE 截不了图，只能靠坐标点按钮。 */
    private void logBtnPos(final AlertDialog d, final String tag) {
        android.view.Window w = d.getWindow();
        if (w == null) return;
        w.getDecorView().postDelayed(new Runnable() {
            public void run() {
                try {
                    android.widget.Button pos = d.getButton(DialogInterface.BUTTON_POSITIVE);
                    android.widget.Button neg = d.getButton(DialogInterface.BUTTON_NEGATIVE);
                    if (pos != null) {
                        int[] a = new int[2];
                        pos.getLocationOnScreen(a);
                        android.util.Log.i("DualPlayer", tag + " POS " + a[0] + "," + a[1]
                                + " " + pos.getWidth() + "x" + pos.getHeight());
                    }
                    if (neg != null) {
                        int[] b = new int[2];
                        neg.getLocationOnScreen(b);
                        android.util.Log.i("DualPlayer", tag + " NEG " + b[0] + "," + b[1]
                                + " " + neg.getWidth() + "x" + neg.getHeight());
                    }
                } catch (Throwable t) {
                    android.util.Log.w("DualPlayer", "btn pos fail " + t);
                }
            }
        }, 400);
    }

    private void toast(String s) {
        Toast.makeText(dlgCtx(), s, Toast.LENGTH_SHORT).show();
    }

    /** 菜单展开/收起：画面区尺寸变了，等布局落定后让 B 重算等比缩放，避免变形。 */
    public void onPanelToggle(boolean open) {
        if (open) refreshGadget();     // 面板一展开就把两条滑条同步成当前真实亮度/音量
        if (second == null) return;
        ui.postDelayed(new Runnable() {
            public void run() { if (second != null) second.refreshAspect(); }
        }, 90);
    }

    // ---------------- SecondPlayer.Callback ----------------
    // 面板/进度条只显示「当前作用屏」的内容：作用屏是上屏 A 时，B 的回调不再覆盖面板。
    public void onBInfo(String title, long durationMs) {
        if (dualView != null && dualTarget == 1) {
            dualView.setTitle(L.t("下屏 B · ") + title);
            dualView.setBInfo(durationMs);
        }
        syncDualExtras();
    }
    public void onBProgress(long pos, long dur) {
        if (dualView != null && dualTarget == 1) dualView.setProgress(pos);
    }
    public void onBPlaying(boolean p) {
        if (dualView != null && dualTarget == 1) dualView.setPlaying(p);
    }
    public void onBState(String text) {
        if (dualView != null) dualView.setState(text);
    }

    /** 下屏被闸门拦下（4K）：在下屏弹说明框，同时保留 B 画面上的那行提示。 */
    public void onBBlocked(String path, String reason) {
        promptBBlocked(path);
    }

    // ---------------- PlayerController.Callback ----------------

    public void onVideoInfo(String title, long durationMs) {
        if (stageView != null && playing) {
            stageView.flashInfo(title, 0, durationMs, player != null && player.isPlaying(),
                    kidMode ? L.t("儿童模式") : (dualMode ? L.t("双源") : L.t("上屏 A")));
        }
        if (controls != null) {
            String cpath = player != null ? player.currentPath() : "";
            controls.setCover(shelf != null ? shelf.coverOf(cpath) : ShelfView.cachedThumb(cpath), cpath);
            controls.setVideoInfo(title, durationMs);
            updateControlsEpisodeInfo();
            if (player != null) {
                controls.setSpeedLabel(player.speed());
                controls.setSubtitleState(player.hasSubtitle(), player.subtitleOn());
                controls.setResumeNote(player.resumedFromMs() > 0
                        ? L.t("已从 ") + WatchProgress.timeText(player.resumedFromMs()) + L.t(" 继续") : "");
            }
            // 切下一集/上一集时控制台只刷新了片名：儿童模式的「第 k / N 集」也要跟着换
            if (kidMode) controls.setNotice(dualStateLine());
        }
        if (screen != null) screen.setNowPlaying(title);
        // v1.98：儿童片单上方的「正在播放」条：自动切下一集时也同步刷新标题 / 已看标记
        if (shelf != null && (page == PAGE_KID || page == PAGE_HOME)) {
            shelf.setNowPlaying(playing ? nowTitle() : null,
                    playing && player != null ? player.currentPath() : null);
            shelf.refreshSeen();
        }
        if (dualMode && dualTarget == 0 && dualView != null) {
            dualView.setTitle(L.t("上屏 A · ") + title);   // 面板切到 A 时，显示上屏的片
            dualView.setBInfo(durationMs);
            syncDualExtras();
        }
        if (pendingEnterDual && durationMs > 1) {
            pendingEnterDual = false;
            ui.postDelayed(new Runnable() {
                public void run() { onEnterDual(); }
            }, 1500);   // 等下屏控制台起来
        }
    }

    public void onProgress(long positionMs, long durationMs) {
        if (controls != null) controls.setProgress(positionMs);
        if (stageView != null) stageView.updateInfoProgress(positionMs, durationMs);
        if (dualMode && dualTarget == 0 && dualView != null) dualView.setProgress(positionMs);
    }

    public void onPlayingChanged(boolean isPlaying) {
        if (controls != null) controls.setPlaying(isPlaying);
        if (stageView != null && player != null) {
            stageView.flashInfo(player.currentTitle(), player.position(), player.duration(), isPlaying,
                    kidMode ? L.t("儿童模式") : (dualMode ? L.t("双源") : L.t("上屏 A")));
        }
        if (dualMode && dualTarget == 0 && dualView != null) dualView.setPlaying(isPlaying);
    }

    public void onState(String text) {
        if (controls != null) controls.setStateText(text);
        if (text != null && text.startsWith(L.t("上屏放不了"))) {
            Toast.makeText(dlgCtx(), L.t("上屏放不了这部 4K：下屏正在放 4K，本机同时只能解一路"), Toast.LENGTH_LONG).show();
        }
    }

    // ---------------- 文件 ----------------

    /** 存储路径比较用：优先 canonical（/sdcard 与 /storage/emulated/0 这类别名才算同一处）。 */
    private static String canon(File f) {
        try {
            return f.getCanonicalPath();
        } catch (Throwable t) {
            return f.getAbsolutePath();
        }
    }

    /** 当前目录是不是「选存储」虚拟页（/storage 本身，仅当作卷列表的入口用）。 */
    private boolean isStorageRoot(File dir) {
        return dir != null && STORAGE_VIRTUAL_ROOT.equals(dir.getAbsolutePath());
    }

    /**
     * 所有可浏览的存储卷：内部存储固定在第一项，后面是 /storage 下的 TF 卡卷。
     * 只收「真的能列出文件」的目录（读不了的卷不列出来，免得点进去一片空）。
     */
    private List<File> storageVolumes() {
        List<File> out = new ArrayList<File>();
        File ext = Environment.getExternalStorageDirectory();
        if (ext == null) ext = new File("/storage/emulated/0");
        out.add(ext);
        String extPath = canon(ext);
        File[] vs = new File(STORAGE_VIRTUAL_ROOT).listFiles();
        if (vs != null) {
            List<File> tf = new ArrayList<File>();
            for (File f : vs) {
                String n = f.getName();
                if (n.startsWith("emulated") || "self".equals(n)) continue;
                if (!f.isDirectory()) continue;
                if (extPath.equals(canon(f))) continue;
                if (f.listFiles() == null) continue;      // 读不了（没权限/未挂载）直接跳过
                tf.add(f);
            }
            Collections.sort(tf, new Comparator<File>() {
                public int compare(File a, File b) {
                    return a.getName().compareTo(b.getName());
                }
            });
            out.addAll(tf);
        }
        return out;
    }

    private boolean isInternalVolume(File vol) {
        if (vol == null) return false;
        File ext = Environment.getExternalStorageDirectory();
        if (ext == null) ext = new File("/storage/emulated/0");
        return canon(ext).equals(canon(vol));
    }

    /** 卷根（内部存储 / TF 卡根目录）。 */
    private boolean isVolumeRoot(File dir) {
        if (dir == null) return false;
        String p = canon(dir);
        for (File v : storageVolumes()) {
            if (canon(v).equals(p)) return true;
        }
        return false;
    }

    /** 是否在某个存储卷之下（含卷根本身；含「选存储」虚拟页）。 */
    private boolean isUnderAnyVolume(File f) {
        if (f == null) return false;
        if (isStorageRoot(f)) return true;
        String p = canon(f);
        for (File v : storageVolumes()) {
            String vp = canon(v);
            if (p.equals(vp) || p.startsWith(vp + "/")) return true;
        }
        return false;
    }

    /** 卷名：内部存储 / TF 卡（多张外置卡时编号）。 */
    private String volumeLabel(File vol) {
        if (vol == null) return "";
        if (isInternalVolume(vol)) return L.t("内部存储");
        List<File> vs = storageVolumes();
        int idx = 0, total = 0;
        for (int i = 1; i < vs.size(); i++) {
            total++;
            if (canon(vs.get(i)).equals(canon(vol))) idx = total;
        }
        return total > 1 ? L.t("TF 卡 ") + Math.max(1, idx) : L.t("TF 卡");
    }

    private String volumeSub(File vol) {
        try {
            android.os.StatFs sf = new android.os.StatFs(vol.getAbsolutePath());
            long total = sf.getTotalBytes();
            if (total > 0) {
                return L.t("可用 ") + mb(sf.getAvailableBytes()) + L.t(" / 共 ") + mb(total) + " ›";
            }
        } catch (Throwable ignored) {
        }
        return L.t("存储卡 ›");
    }

    /** 「选存储」页与选儿童文件夹页共用的卷列表行。 */
    private void addVolumeRows() {
        for (File v : storageVolumes()) {
            ListScreen.Row r = new ListScreen.Row("💾", volumeLabel(v), volumeSub(v), v);
            r.dir = true;
            rows.add(r);
        }
        if (rows.isEmpty()) {
            ListScreen.Row r = new ListScreen.Row("", L.t("没有可用的存储"), L.t("检查存储卡是否插好"), null);
            r.dim = true;
            rows.add(r);
        }
    }

    /** 打开「选存储」：有 TF 卡就列内部存储 + TF 卡；只有内部存储时直接进去并提示。 */
    private void openStorageRoot() {
        List<File> vols = storageVolumes();
        if (vols.isEmpty()) {
            toast(L.t("没有可用的存储"));
            return;
        }
        if (vols.size() == 1) {
            toast(L.t("未检测到 TF 卡，已进入内部存储"));
            openDir(vols.get(0));
            return;
        }
        current = new File(STORAGE_VIRTUAL_ROOT);
        entries.clear();
        page = PAGE_DIR;
        selectedPos = 0;
        renderBottom(0);
    }

    /** 目录浏览页的返回：卷根 → 选存储页（多卷）/ 列表（单卷）；子目录 → 上级。 */
    private void dirBack() {
        if (current == null) {
            goHome();
            return;
        }
        if (isStorageRoot(current)) {
            goHome();
            return;
        }
        if (isVolumeRoot(current)) {
            if (storageVolumes().size() > 1) openStorageRoot();
            else goHome();
            return;
        }
        File p = current.getParentFile();
        if (p != null && p.canRead() && isUnderAnyVolume(p)) openDir(p);
        else goHome();
    }

    /** 目录/选文件夹的「到头」判断：卷根或选存储页都算根，背包返回不再往上（双源选片也用）。 */
    private boolean isRoot(File dir) {
        return isVolumeRoot(dir) || isStorageRoot(dir);
    }

    private int sumVideos(List<File> dirs) {
        int n = 0;
        for (File d : dirs) n += countVideos(d, 1);
        return n;
    }

    private int countVideos(File dir, int depth) {
        // v1.93：以前上限 depth>2 / 预算 400，像 动画片/<系列>/<季>/<集>.mp4 这种三层嵌套
        // 会数成 0（目录行不显示「N 个视频」、存为列表也不弹合并/拆分选择）。
        // 现在按真实目录树数（8 层封顶，仍受预算约束，不会在异常目录上跑飞）。
        return countVideos(dir, depth, new int[]{4000});
    }

    private int countVideos(File dir, int depth, int[] budget) {
        if (depth > 8 || budget[0] <= 0) return 0;
        File[] fs = dir.listFiles();
        if (fs == null) return 0;
        int n = 0;
        for (File f : fs) {
            if (budget[0]-- <= 0) break;
            if (f.isDirectory()) n += countVideos(f, depth + 1, budget);
            else if (isVideo(f)) n++;
        }
        return n;
    }

    private void ensurePermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (!Environment.isExternalStorageManager()) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.READ_MEDIA_VIDEO}, 1);
            }
        } else if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 1);
        }
    }

    private static boolean isVideo(File f) {
        String n = f.getName().toLowerCase();
        for (String e : VIDEO_EXT) if (n.endsWith(e)) return true;
        return false;
    }

    private static String mb(long bytes) {
        long m = bytes / 1024 / 1024;
        if (m >= 1024) return (m / 1024) + " GB";
        return Math.max(1, m) + " MB";
    }
}
