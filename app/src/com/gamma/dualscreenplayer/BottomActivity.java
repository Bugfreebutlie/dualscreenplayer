package com.gamma.dualscreenplayer;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 下屏 Activity：跑在第二块屏（1280x960）上，整块屏就是操作面板。
 *
 * 经验证：在这台机器上，用 Presentation/Dialog 往第二块屏画东西会阻塞主线程约 10 秒
 * （SurfaceFlinger 不消费该窗口的 buffer），而第二块屏上的 Activity 渲染正常（~600ms）。
 * 所以这里跟「双屏TV」一样，用 Activity 而不是 Presentation。
 */
public class BottomActivity extends Activity {

    private static final String TAG = "DSP";

    /** 自我说明「我是被挪回下屏的那一份」，避免无限搬家。 */
    private static final String EXTRA_MOVED = "moved";

    /** 同进程内的实例引用，主界面直接用它切换内容（毫秒级）。 */
    public static BottomActivity instance;

    private static long lastLaunchAt;

    private FrameLayout container;
    private SceneView scene;
    private ListScreen screen;
    private ControlView controls;
    private DualView dualView;
    private ListScreen pickScreen;   // 双源选片态：叠加在 dualView 之上的覆盖层
    private HelpView helpView;       // 键位说明：叠在最上层的整页覆盖层
    private KidPinView kidPinView;   // 儿童守护：家长密码键盘
    private KidRestView kidRestView; // 儿童守护：护眼休息层
    private KidHomeView kidHome;              // 儿童守护：动画卡片墙（旧版，保留未用）
    private ShelfView shelfView;              // 下屏匣子双栏操作台（普通模式我的列表 / 儿童模式首页共用）
    private KidSettingsView kidSettingsView;  // 儿童守护：家长设置（覆盖层）
    private KidLockView kidLockView;          // 儿童守护：时间锁 / 解锁选择（覆盖层）
    private ChoicePadView choicePadView;      // 通用选择菜单（覆盖层，手柄 ↑↓ A B 可操作）
    private SearchPadView searchPadView;      // 片单搜索屏幕键盘（覆盖层，v1.88）
    /** 正在把自己从错误的屏幕上搬走。 */
    private boolean moving;

    public static Display pick(Activity a) {
        DisplayManager dm = (DisplayManager) a.getSystemService(Context.DISPLAY_SERVICE);
        Display best = null;
        long bestScore = -1;
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
            long area = (long) d.getMode().getPhysicalWidth() * d.getMode().getPhysicalHeight();
            long score = area + (((d.getFlags() & Display.FLAG_PRESENTATION) != 0) ? (1L << 40) : 0L);
            if (score > bestScore) {
                bestScore = score;
                best = d;
            }
        }
        return best;
    }

    /** 把下屏 Activity 拉起来（已经起来就直接复用）。 */
    public static void ensureRunning(Activity host) {
        ensureRunning(host, false);
    }

    public static void ensureRunning(Activity host, boolean force) {
        // 兜底闸门：正在「彻底退出」或宿主界面已经在关门时，任何调用方都不许再把下屏拉起来。
        // （12-14 21:34：quitApp 里 stop() 掉下屏后，onStart 起就在排队的 placementCheck 恰好在
        //  release 播放器阻塞完之后执行，看到 instance==null 又补拉了一个 BottomActivity，
        //  Gamma 把这次「退出瞬间又起来」判成异常退出，强制停止并弹出 Suspended software 双览。）
        if (host == null || host.isFinishing() || host.isDestroyed() || MainActivity.isQuitting()) {
            Log.w(TAG, "ensureRunning blocked (host finishing=" + (host != null && host.isFinishing())
                    + " quit=" + MainActivity.isQuitting() + ")");
            return;
        }
        if (instance != null) {
            // 指向的活已经死了（正在关/已销毁/落错屏），当作没有
            if (instance.isFinishing() || instance.isDestroyed() || instance.isOnPrimary()) {
                Log.w(TAG, "stale instance dropped (fin=" + instance.isFinishing()
                        + " dead=" + instance.isDestroyed()
                        + " disp=" + instance.displayId() + ")");
                instance = null;
            } else {
                return;
            }
        }
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastLaunchAt < 2000) return;   // 防止 onStart/onResume 连着叫两次
        lastLaunchAt = now;

        Display d = pick(host);
        if (d == null) {
            Log.w(TAG, "no secondary display");
            return;
        }
        // v2.01：主界面自己就落在副屏（例如从下屏桌面启动、正在搬回上屏）时，绝不能把下屏面板
        // 也起到同一块屏上——否则面板抢焦点 → 主界面 onStop 又 stop 掉面板 → 每 2 秒无限重起。
        android.view.Display hd = host.getDisplay();
        if (hd != null && hd.getDisplayId() == d.getDisplayId()) {
            Log.w(TAG, "skip bottom launch: host is on secondary display " + hd.getDisplayId());
            return;
        }
        Intent i = new Intent(host, BottomActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        android.app.ActivityOptions opts = android.app.ActivityOptions.makeBasic();
        opts.setLaunchDisplayId(d.getDisplayId());
        try {
            host.startActivity(i, opts.toBundle());
            Log.i(TAG, "bottom activity launched on display " + d.getDisplayId());
        } catch (Throwable t) {
            Log.e(TAG, "launch bottom activity failed", t);
        }
    }

    /**
     * 把下屏面板从 Gamma 桌面（secondaryhome）手里抢回前台。
     *
     * 这台机器「长按返回」= 下屏 HOME：Gamma 会把自己的下屏桌面顶上来，我们的面板被压下去。
     * 用户多数是误触（只是想返回上一层），所以被顶掉后先抢回来，而不是把整个应用退掉。
     */
    public void reclaim() {
        if (isFinishing() || isDestroyed()) return;
        try {
            Intent i = new Intent(this, BottomActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            i.putExtra(EXTRA_MOVED, true);
            startActivity(i);
            Log.i(TAG, "reclaim bottom to front");
        } catch (Throwable t) {
            Log.e(TAG, "reclaim failed", t);
        }
    }

    public static void stop(Activity host) {
        BottomActivity b = instance;
        instance = null;
        if (b == null) return;
        // 用 finishAndRemoveTask 而不是 finish：把整个任务摘掉，
        // 否则空任务可能被系统搬回默认屏，留下一片残影。
        try {
            b.finishAndRemoveTask();
        } catch (Throwable t) {
            try {
                b.finish();
            } catch (Exception ignored) {
            }
        }
    }

    private int displayId() {
        Display d = getWindowManager().getDefaultDisplay();
        return d == null ? -1 : d.getDisplayId();
    }

    /** 面板是不是跑到上屏去了。 */
    public boolean isOnPrimary() {
        return displayId() == Display.DEFAULT_DISPLAY;
    }

    /**
     * 面板被丢到上屏时，立刻在下屏重开一份并关掉自己。
     * 触发场景：从 Gamma 应用列表启动、任务被回收、主界面退出时窗口被搬屏。
     */
    private boolean moveToSecondaryIfNeeded() {
        if (getIntent().getBooleanExtra(EXTRA_MOVED, false)) return false;
        if (displayId() != Display.DEFAULT_DISPLAY) return false;
        Display target = pick(this);
        if (target == null) return false;
        Intent i = new Intent(this, BottomActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        i.putExtra(EXTRA_MOVED, true);
        try {
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            o.setLaunchDisplayId(target.getDisplayId());
            startActivity(i, o.toBundle());
        } catch (Throwable t) {
            Log.e(TAG, "move bottom back failed", t);
            return false;
        }
        moving = true;
        Log.w(TAG, "bottom activity landed on primary display -> moved to " + target.getDisplayId());
        new android.os.Handler(getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                finish();
            }
        }, 500);
        return true;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b == null && moveToSecondaryIfNeeded()) return;
        // 别让下屏因为「无触摸」自己暗掉（暗掉后一碰就会弹 Gamma 的控制中心盖住界面）
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // v1.97：隐藏底部 48px 系统导航栏，操作台铺满 1280x960，底部不再留黑条
        Ui.hideSystemBars(this);
        container = new FrameLayout(this);
        container.setBackgroundColor(Ui.BG);
        setContentView(container, new android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        Ui.hideSystemBars(this);
        instance = this;
        Nano.dismiss();
        Log.i(TAG, "bottom activity created on display " + displayId());
    }

    @Override
    protected void onResume() {
        super.onResume();
        Nano.uiVisible(this);
        Ui.hideSystemBars(this);
        // 兜底：窗口在我们不知情的时候被搬屏了，自己也搬回来
        if (!moving && isOnPrimary()) moveToSecondaryIfNeeded();
    }

    @Override
    protected void onPause() {
        super.onPause();
        Nano.uiHidden(this);
    }

    @Override
    protected void onStart() {
        super.onStart();
        // 下屏这块归我们用时，别让 Gamma 的覆盖层爬上来
        Nano.watch(this);
        if (MainActivity.inst != null) MainActivity.inst.onBottomBack();
    }

    @Override
    protected void onStop() {
        super.onStop();
        Nano.watchStop(this);
        // 下屏面板被别的东西顶掉了（长按返回在这台机器上等于「下屏 HOME」，
        // Gamma 的 secondary_home 会插到我们前面）。自己不处理的话下屏就一片黑，
        // 用户只能断电。这里交给主界面判断：1.5 秒内没回来就当作「用户要走」，正常退出。
        if (!isFinishing() && !moving && MainActivity.inst != null) {
            MainActivity.inst.onBottomGone();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        // v1.98：音量键由 App 接管调总音量（下屏窗口收到也转给主界面，按下/抬起都吞掉）
        int vk = e.getKeyCode();
        if (vk == KeyEvent.KEYCODE_VOLUME_UP || vk == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                MainActivity m = MainActivity.inst;
                if (m != null) m.onHardwareVolumeKey(vk == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1);
            }
            return true;
        }
        // 有些手柄固件把 A 键报成 BUTTON_A，而 View / 我们的导航只认 DPAD_CENTER，
        // 不归一化的话「按 A 点按钮」永远没反应。这里统一换成 DPAD_CENTER。
        int code = e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A
                ? KeyEvent.KEYCODE_DPAD_CENTER : e.getKeyCode();
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            MainActivity m = MainActivity.inst;
            if (m != null && m.handleKey(code, e.getRepeatCount())) return true;
        }
        if (code != e.getKeyCode()) {
            return super.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(),
                    e.getAction(), code, e.getRepeatCount()));
        }
        return super.dispatchKeyEvent(e);
    }

    /** 扳机轴（L2/R2 若被报成模拟量）也转给主界面统一处理。 */
    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent ev) {
        MainActivity m = MainActivity.inst;
        if (m != null && m.handleMotion(ev)) return true;
        return super.dispatchGenericMotionEvent(ev);
    }

    @Override
    public void onBackPressed() {
        MainActivity m = MainActivity.inst;
        if (m != null) {
            m.handleBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        boolean wasCurrent = instance == this;
        if (wasCurrent) instance = null;
        // 主界面已经没了（用户退出应用）而我们才被销毁：补一次「把桌面还回去」，
        // 免得两边的收尾都没跑到，覆盖层就停在 0（全黑）。
        if (MainActivity.inst == null) Nano.releaseAsync();
        Log.i(TAG, "bottom activity destroyed (wasCurrent=" + wasCurrent
                + ", instance=" + (instance == null ? "null" : "other") + ")");
    }

    /** 下屏显示首页场景层（普通观看 / 儿童守护）。 */
    public SceneView showScene(SceneView.Listener l) {
        if (container == null) return null;
        if (scene != null && scene.getParent() == container) return scene;
        container.removeAllViews();
        screen = null;
        controls = null;
        dualView = null;
        pickScreen = null;
        shelfView = null;
        choicePadView = null;
        scene = new SceneView(this, l);
        container.addView(scene, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return scene;
    }

    /** 下屏显示列表页（复用同一个窗口，不新建 Activity）。 */
    public ListScreen showList(ListScreen.Listener l) {
        if (container == null) return null;
        if (screen != null && screen.getParent() == container) {
            controls = null;
            return screen;
        }
        container.removeAllViews();
        controls = null;
        dualView = null;
        pickScreen = null;
        shelfView = null;
        choicePadView = null;
        screen = new ListScreen(this, l);
        container.addView(screen, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return screen;
    }

    /** 儿童模式首页：动画卡片墙（整页自绘）。 */
    public KidHomeView showKidHome(KidHomeView.Listener l) {
        if (container == null) return null;
        if (kidHome != null && kidHome.getParent() == container) return kidHome;
        container.removeAllViews();
        screen = null;
        controls = null;
        dualView = null;
        pickScreen = null;
        scene = null;
        shelfView = null;
        choicePadView = null;
        kidHome = new KidHomeView(this, l);
        container.addView(kidHome, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return kidHome;
    }

    /** 下屏显示「匣子双栏」操作台（普通模式我的列表 / 儿童模式首页共用一张自绘视图）。 */
    public ShelfView showShelf(ShelfView.Listener l) {
        if (container == null) return null;
        if (shelfView != null && shelfView.getParent() == container) return shelfView;
        container.removeAllViews();
        screen = null;
        controls = null;
        dualView = null;
        pickScreen = null;
        scene = null;
        kidHome = null;
        choicePadView = null;
        shelfView = new ShelfView(this, l);
        container.addView(shelfView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return shelfView;
    }

    /** 下屏显示播放控制台。 */
    public ControlView showControls(ControlView.Listener l) {
        if (container == null) return null;
        if (controls != null && controls.getParent() == container) return controls;
        container.removeAllViews();
        screen = null;
        dualView = null;
        pickScreen = null;
        shelfView = null;
        choicePadView = null;
        controls = new ControlView(this, l);
        container.addView(controls, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return controls;
    }

    /** 下屏显示双源面板（B 画面 + 音源/播放控制）。videoAlreadyAttached 由 attachVideo 内部保证只贴一次。 */
    public DualView showDual(DualView.Listener l, android.view.View video) {
        if (container == null) return null;
        if (dualView == null || dualView.getParent() != container) {
            container.removeAllViews();
            screen = null;
            controls = null;
            shelfView = null;
            choicePadView = null;
            dualView = new DualView(this, l);
            container.addView(dualView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        if (video != null && !dualView.isVideoAttached(video)) {
            dualView.attachVideo(video);
        }
        return dualView;
    }

    /**
     * 双源选片态：把选片列表作为覆盖层叠在 dualView 之上。
     * 关键：不能移除 dualView——B 的 TextureView 挂在它里面，一旦 detach，
     * surface 销毁、B 播放会中断。覆盖层只盖住画面，B 在底层继续播。
     */
    public ListScreen showPick(ListScreen.Listener l) {
        if (container == null) return null;
        if (dualView == null || dualView.getParent() != container) return null;
        if (pickScreen == null) {
            pickScreen = new ListScreen(this, l);
        }
        if (pickScreen.getParent() != container) {
            container.addView(pickScreen, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        // 后加的子 View 在上层，选片列表盖住 B 画面
        pickScreen.bringToFront();
        return pickScreen;
    }

    public void hidePick() {
        if (pickScreen != null) {
            if (pickScreen.getParent() == container) container.removeView(pickScreen);
            pickScreen = null;
        }
    }

    /**
     * 键位说明：叠在最上层，不清空容器。
     *
     * 这点很关键：双源时下屏底层挂着 B 的 TextureView，一旦 removeAllViews() 就会
     * detach surface，B 那一路直接断掉。所以帮助页和选片覆盖层一样，只往容器上叠一层，
     * 关掉时只摘自己，下面的列表 / 控制台 / B 画面原封不动。
     */
    public HelpView showHelp(HelpView.Listener l) {
        if (container == null) return null;
        if (helpView == null) helpView = new HelpView(this, l);
        if (helpView.getParent() != container) {
            container.addView(helpView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        helpView.bringToFront();
        helpView.rewind();
        return helpView;
    }

    public void hideHelp() {
        if (helpView != null) {
            if (helpView.getParent() == container) container.removeView(helpView);
            helpView = null;
        }
    }

    /** 帮助页当前是否挂在屏上（按键分发要用）。 */
    public boolean helpShown() {
        return helpView != null && helpView.getParent() == container;
    }

    /* ================= 儿童守护覆盖层 ================= */

    /** 家长密码键盘：叠在最上层，不清下面的播放画面。 */
    public KidPinView showKidPin(KidPinView.Listener l) {
        if (container == null) return null;
        if (kidPinView == null) kidPinView = new KidPinView(this, l);
        if (kidPinView.getParent() != container) {
            container.addView(kidPinView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        kidPinView.bringToFront();
        kidPinView.rewind();
        return kidPinView;
    }

    public void hideKidPin() {
        if (kidPinView != null) {
            if (kidPinView.getParent() == container) container.removeView(kidPinView);
            kidPinView = null;
        }
    }

    public boolean kidPinShown() {
        return kidPinView != null && kidPinView.getParent() == container;
    }

    public KidPinView kidPin() {
        return kidPinView;
    }

    /** 护眼休息层：叠在最上层，暂停的播放画面留在下面。 */
    public KidRestView showKidRest(KidRestView.Listener l) {
        if (container == null) return null;
        boolean fresh = kidRestView == null;
        if (kidRestView == null) kidRestView = new KidRestView(this, l);
        if (kidRestView.getParent() != container) {
            container.addView(kidRestView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        kidRestView.bringToFront();
        kidRestView.start();
        if (fresh) {
            // v1.97：淡入，避免休息层突然糊在画面上
            kidRestView.setAlpha(0f);
            kidRestView.animate().alpha(1f).setDuration(200).start();
        }
        return kidRestView;
    }

    public void hideKidRest() {
        if (kidRestView != null) {
            kidRestView.stop();
            if (kidRestView.getParent() == container) container.removeView(kidRestView);
            kidRestView = null;
        }
    }

    public boolean kidRestShown() {
        return kidRestView != null && kidRestView.getParent() == container;
    }

    /** 底层页面重建（removeAllViews）后把休息层原样补回最上面，不重开倒计时。 */
    public boolean restoreKidRest() {
        if (container == null || kidRestView == null) return false;
        if (kidRestView.getParent() != container) {
            container.addView(kidRestView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        kidRestView.bringToFront();
        return true;
    }

    /** 底层重建后把密码键盘原样补回（保留已输入位数与标题），不重置输入。 */
    public boolean restoreKidPin() {
        if (container == null || kidPinView == null) return false;
        if (kidPinView.getParent() != container) {
            container.addView(kidPinView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        kidPinView.bringToFront();
        return true;
    }

    /** 底层重建后把时间锁/选择层补回最上面（保留当前模式）。 */
    public boolean restoreKidLock() {
        if (container == null || kidLockView == null) return false;
        if (kidLockView.getParent() != container) {
            container.addView(kidLockView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        kidLockView.bringToFront();
        return true;
    }

    /** 底层重建后把家长设置层补回最上面。 */
    public boolean restoreKidSettings() {
        if (container == null || kidSettingsView == null) return false;
        if (kidSettingsView.getParent() != container) {
            container.addView(kidSettingsView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        kidSettingsView.bringToFront();
        return true;
    }

    public KidRestView kidRest() {
        return kidRestView;
    }

    /* ================= 儿童守护：设置 / 时间锁覆盖层 ================= */

    /** 家长设置（覆盖层，叠在当前页面之上）。 */
    public KidSettingsView showKidSettings(KidSettingsView.Listener l) {
        if (container == null) return null;
        if (kidSettingsView == null) kidSettingsView = new KidSettingsView(this, l);
        if (kidSettingsView.getParent() != container) {
            container.addView(kidSettingsView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        kidSettingsView.bringToFront();
        return kidSettingsView;
    }

    public void hideKidSettings() {
        if (kidSettingsView != null) {
            if (kidSettingsView.getParent() == container) container.removeView(kidSettingsView);
            kidSettingsView = null;
        }
    }

    /* ================= 通用选择菜单（覆盖层） ================= */

    public ChoicePadView showChoicePad(ChoicePadView.Listener l) {
        if (container == null) return null;
        if (choicePadView != null && choicePadView.getParent() != container) choicePadView = null;
        if (choicePadView == null) choicePadView = new ChoicePadView(this, l);
        if (choicePadView.getParent() != container) {
            container.addView(choicePadView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        choicePadView.bringToFront();
        return choicePadView;
    }

    public void hideChoicePad() {
        if (choicePadView != null) {
            if (choicePadView.getParent() == container) container.removeView(choicePadView);
            choicePadView = null;
        }
    }

    public boolean choicePadShown() {
        return choicePadView != null && choicePadView.getParent() == container;
    }

    public ChoicePadView choicePad() {
        return choicePadView;
    }

    /* ================= 片单搜索屏幕键盘（覆盖层，v1.88） ================= */

    /** 搜索键盘：叠在当前列表页之上，不重建底层列表（关掉只摘自己）。 */
    public SearchPadView showSearchPad(SearchPadView.Listener l) {
        if (container == null) return null;
        if (searchPadView != null && searchPadView.getParent() != container) searchPadView = null;
        if (searchPadView == null) searchPadView = new SearchPadView(this, l);
        if (searchPadView.getParent() != container) {
            container.addView(searchPadView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        searchPadView.bringToFront();
        return searchPadView;
    }

    public void hideSearchPad() {
        if (searchPadView != null) {
            if (searchPadView.getParent() == container) container.removeView(searchPadView);
            searchPadView = null;
        }
    }

    public boolean searchShown() {
        return searchPadView != null && searchPadView.getParent() == container;
    }

    public SearchPadView searchPad() {
        return searchPadView;
    }

    public boolean kidSettingsShown() {
        return kidSettingsView != null && kidSettingsView.getParent() == container;
    }

    public KidSettingsView kidSettings() {
        return kidSettingsView;
    }

    /** 时间锁 / 解锁选择（覆盖层，叠在最上面）。 */
    public KidLockView showKidLock(KidLockView.Listener l) {
        if (container == null) return null;
        boolean fresh = kidLockView == null;
        if (kidLockView == null) kidLockView = new KidLockView(this, l);
        if (kidLockView.getParent() != container) {
            container.addView(kidLockView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        kidLockView.bringToFront();
        if (fresh) {
            // v1.97：淡入 180ms，锁屏盖上来更顺滑
            kidLockView.animate().cancel();
            kidLockView.setAlpha(0f);
            kidLockView.animate().alpha(1f).setDuration(180).start();
        }
        return kidLockView;
    }

    public void hideKidLock() {
        if (kidLockView != null) {
            if (kidLockView.getParent() == container) container.removeView(kidLockView);
            kidLockView = null;
        }
    }

    public boolean kidLockShown() {
        return kidLockView != null && kidLockView.getParent() == container;
    }

    public KidLockView kidLock() {
        return kidLockView;
    }

    /**
     * 彻底清掉双源画面：先把 B 的 TextureView 从画面区摘下来（否则 surface 会在下屏
     * 留一帧变形的画面），再把 DualView 从容器移除。
     * 退出双源时立刻调用，保证下屏下一秒就是干净的控制台，没有任何视频残留。
     */
    public void clearDual() {
        if (pickScreen != null) {
            if (pickScreen.getParent() == container) container.removeView(pickScreen);
            pickScreen = null;
        }
        if (dualView != null) {
            dualView.detachVideo();
            if (dualView.getParent() == container) container.removeView(dualView);
            dualView = null;
        }
    }

    /** 调试用：把下屏当前看到的层级打到日志里（FLAG_SECURE 无法截图，只能这样核对）。 */
    public void dumpTree(final String when) {
        if (container == null) return;
        container.post(new Runnable() {
            public void run() { dumpTreeNow(when); }
        });
    }

    private void dumpTreeNow(String when) {
        if (container == null) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < container.getChildCount(); i++) {
            View v = container.getChildAt(i);
            sb.append(v.getClass().getSimpleName())
              .append('[').append(v.getWidth()).append('x').append(v.getHeight()).append(']');
            if (v instanceof android.view.ViewGroup) {
                sb.append('{');
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int j = 0; j < g.getChildCount(); j++) {
                    View c = g.getChildAt(j);
                    sb.append(c.getClass().getSimpleName()).append(' ')
                      .append(c.getWidth()).append('x').append(c.getHeight()).append(' ');
                }
                sb.append('}');
            }
            sb.append(' ');
        }
        Log.i(TAG, "bottom tree@" + when + " screen=" + (screen == null ? "-" : "list")
                + " ctl=" + (controls == null ? "-" : "yes")
                + " dual=" + (dualView == null ? "-" : "yes")
                + " pick=" + (pickScreen == null ? "-" : "yes")
                + " help=" + (helpShown() ? "yes" : "-")
                + " -> " + sb);
    }

    public ListScreen screen() {
        return screen;
    }

    public ControlView controls() {
        return controls;
    }
}
