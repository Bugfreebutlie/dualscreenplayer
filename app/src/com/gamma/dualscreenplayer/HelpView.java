package com.gamma.dualscreenplayer;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 下屏的「键位 + 操作」速查页。
 *
 * 为什么是一整页覆盖层，而不是塞在首页里常显一行小字：
 * 常驻提示的问题用户已经点过了（「一直显示就很搞笑」）——真正需要它的时刻只有
 * 「忘了按哪个键」的那几秒。所以做成「按需呼出、B 一按就回原界面」。
 *
 * 又因为它是「叠上去」而不是「换页」，双源模式下也能随时翻（不会 detach B 的
 * TextureView，下屏那一路不会断）；关掉之后列表/控制台/双源画面原封不动。
 *
 * 版面按 1280x960（697x522dp）排：一屏放不下，所以给 ScrollView，
 * 手指可以直接滑，方向键 / 肩键也能滚。
 */
public class HelpView extends LinearLayout {

    public interface Listener {
        /** 用户按了「✕ 关闭」或 A / B。 */
        void onHelpClose();
    }

    private final Listener listener;
    private ScrollView scroller;

    public HelpView(Context c, Listener l) {
        super(c);
        this.listener = l;
        setOrientation(VERTICAL);
        setBackgroundColor(Theme.BG);
        setPadding(dp(16), dp(12), dp(16), dp(10));
        build();
    }

    private void build() {
        // ---- 标题行 ----
        LinearLayout head = new LinearLayout(getContext());
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(getContext());
        title.setText(L.t("键位与操作说明"));
        title.setTextColor(Theme.TXT_SOFT);
        title.setTextSize(18);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.addView(title, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView sub = new TextView(getContext());
        sub.setText(L.t("A / B 关闭"));
        sub.setTextColor(Theme.TXT_DIM);
        sub.setTextSize(12);
        head.addView(sub);

        Button close = new Button(getContext());
        close.setText(L.t("✕ 关闭"));
        close.setTextSize(14);
        close.setTextColor(Theme.TXT);
        close.setGravity(Gravity.CENTER);
        Ui.button(close, Theme.CARD_ALT, 18f);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onHelpClose();
            }
        });
        LayoutParams clp = new LayoutParams(dp(88), dp(44));
        clp.leftMargin = dp(12);
        head.addView(close, clp);

        addView(head, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- 正文（可滚动） ----
        scroller = new ScrollView(getContext());
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setFocusable(false);
        scroller.setFocusableInTouchMode(false);
        scroller.setPadding(0, dp(10), 0, 0);

        LinearLayout body = new LinearLayout(getContext());
        body.setOrientation(VERTICAL);
        scroller.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(scroller, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ================= 1. 三步上手 =================
        LinearLayout c1 = card(L.t("第一次用 · 三步"));
        step(c1, "①", L.t("顶栏点「新建」建一个片单，进去再点「▤ 编辑」→「＋ 添加视频」把片子加进来"));
        step(c1, "②", L.t("点任意一集 → 上屏开始播；下屏自动回到片单，可以接着翻，不会打断上屏"));
        step(c1, "③", L.t("想上下屏各放一部 → 播放中按 MENU（或 START / 左摇杆按下），下屏再挑一部"));
        body.addView(c1, cardLp());

        // ================= 2. 选片 / 浏览 =================
        LinearLayout c2 = card(L.t("选片 · 浏览（下屏列表）"));
        line(c2, "↑  ↓", L.t("上下移动选中行"));
        line(c2, "←  →", L.t("在「顶栏 → 列表 → 底栏」之间换落点，再按 A 就是点那个按钮"));
        line(c2, "A", L.t("打开 / 播放 / 按下当前落点"));
        line(c2, "B", L.t("返回上一级（片单 → 首页）；到首页后按 B 不会退出应用 —— 退出请用「✕ 退出软件」按钮"));
        line(c2, "L1 / R1", L.t("一次翻 10 行"));
        line(c2, "L2", L.t("一步回到顶栏：列表滚回最顶，高亮落到顶栏第一颗按钮（「⬆ 上级 / 来源 / 完成」）；片单几百集也不用按 ↑ 按到手酸"));
        line(c2, "R2", L.t("直接跳到列表最底"));
        line(c2, L.t("长按 ↑ / ↓"), L.t("按住约半秒后自动加速滚动（先每步 5 行，再每步 15 行），松手即停"));
        line(c2, "MENU", L.t("首页：打开光标所在片单的菜单（改名 / 编辑 / 删除）；片单里：进 / 出编辑"));
        line(c2, L.t("首尾回滚"), L.t("所有菜单 / 列表 / 操作台上下到顶或到底都会首尾相接，不会再卡在最上面下不来；场景层是「卡片 ↔ 右上角退出软件」一整圈"));
        body.addView(c2, cardLp());

        // ================= 3. 单屏播放 =================
        LinearLayout c3 = card(L.t("播放中（上屏单放，下屏是控制台）"));
        line(c3, L.t("上屏四态"), L.t("浏览：下屏焦点移到哪一集，上屏即时切静帧/封面预览（零解码、不抢音频）；播放：按任意控制键，上屏底部浮出 3 秒信息条（片名 + 进度 + 时间）；空闲：场景层是大号翻页时钟（四张数字牌翻页 + 冒号闪烁）+ 日期电量，还有一只小兔子不定时从任意屏幕边冒出来，每次换一组随机路点在全屏范围里无规则地连蹦快窜（时而高蹦、时而小碎步），穿到另一侧屏幕边就消失；儿童休息/时间锁：上屏也是对应的休息/锁定画面"));
        line(c3, L.t("控制台"), L.t("圆角信息卡（封面 + 状态胶囊「第 k / N 集」+ 片名 + 「下一集 …」）→ 粗进度卡 → 五颗自绘图标键（上一集 · -10s · 暂停/播放 · +10s · 下一集）→「画面与声音」小标题 + 并排三条滑条（亮度 / 上屏音量 / 下屏音量）→ 一排 6 颗入口键（↺ 从头 · 倍速 · 字幕 · ▶ 双屏同放 · 后台播放·关/开 · ☰ 说明）→ 最底「▶ 返回播放 / ■ 停止 / ✕ 退出软件」；儿童模式隐藏危险入口、行高间距放大"));
        line(c3, L.t("进度记忆"), L.t("每集自动记住看到哪（每 3 秒存一次，看到片尾或剩不到 12 秒自动清掉）；下次再点同一集会提示「已从 m:ss 继续播放」并直接续上；控制台状态行显示「已从 m:ss 继续」，按「↺ 从头」可清掉进度重播；想接着上次那部看，回首页操作条按绿色「▶ 继续观看」"));
        line(c3, L.t("↺ 从头"), L.t("清掉这一集的进度，从 00:00 重新播放"));
        line(c3, L.t("倍速"), L.t("在 0.75× → 1.0× → 1.25× → 1.5× → 2.0× 间循环，按钮上直接显示当前倍速；选好的倍速会记住，切下一集 / 重开软件都沿用"));
        line(c3, L.t("外挂字幕"), L.t("把字幕文件放到视频同一个文件夹，文件名改成和视频一样即可：第1集.mp4 → 第1集.srt；也认语言后缀第1集.zh.srt / 第1集.chs.srt / 第1集.eng.srt（中文优先，.srt 优先于 .vtt，大小写都行），自动识别 UTF-8 / UTF-16 / GBK 编码；重新打开这一集会自动加载并显示在上屏底部。控制台第 5 排的「字幕」键可随时切 开/关：有字幕显示「字幕 · 开 / 关」，没找到文件显示「字幕 · 无文件」并弹提示怎么放。双屏时上屏 A / 下屏 B 各自加载自己那一集的字幕，面板/快捷条的「字幕」键跟着当前作用屏开关"));
        line(c3, "A", L.t("执行当前落点（落在进度卡上 = 暂停/继续）"));
        line(c3, "←  →", L.t("落在进度卡上：-10 秒 / +10 秒；落在滑条上：每档 ±1%（音量）/ ±5%（亮度）"));
        line(c3, "L2 / R2", L.t("上一集 / 下一集（L1 / R1 仍是 -10 秒 / +10 秒；列表里 L2 / R2 是一步回顶栏 / 跳到最底）"));
        line(c3, "↑  ↓", L.t("控制台里上下换行（首尾回滚）；列表里仍是上一集 / 下一集"));
        line(c3, L.t("后台播放"), L.t("控制台 / 双源面板的「后台播放·关/开」按钮（默认关，记住选择）：关 → 按 HOME 或切到别的应用自动暂停，回到 App 接着放；开 → 退到后台继续出声，不打断"));
        line(c3, "X", L.t("回列表继续翻（上屏不断片）"));
        line(c3, "B", L.t("返回上一级（控制台 → 列表继续播）；控制台里不再记「上次下屏那部」"));
        line(c3, "MENU / START", L.t("「双屏同放」：叫出下屏选片台，给下屏挑一部（选好即开播，返回 = 取消回控制台）；「▶ 双屏同放（下屏放第二部）」前面不再用特殊符号，避免乱码"));
        line(c3, "SELECT", L.t("切音源：上屏 / 下屏 / 静音（双屏时才有用）"));
        line(c3, L.t("✕ 退出软件"), L.t("控制台最右下那颗红键：按一下变「再按一次 · 确认退出」，3 秒内再按一下才真的退——停播、收起上下屏界面回桌面，软件彻底关掉，不留后台；超时没再按会自动恢复，不会误退"));
        body.addView(c3, cardLp());

        // ================= 4. 双源 =================
        LinearLayout c4 = card(L.t("上下屏各放一部（双屏同放）"));
        line(c4, L.t("进入"), L.t("单屏控制台点「▶ 双屏同放（下屏放第二部）」（或按 MENU / START）→ 下屏先出选片台，挑一部给下屏 B，选好即开播；按返回 = 取消回控制台"));
        line(c4, "R3", L.t("切换按键控哪块屏 —— 蓝 = 上屏 A，绿 = 下屏 B，上屏左上角会飘一句"));
        line(c4, L.t("快捷播放条"), L.t("双屏看片时下屏底部两排快捷条：第一排 [◉ 控 B/A ▸]（点一下切按键控哪块屏）· ⏮ · -10s · ⏸/▶ · +10s · ⏭ · ☰ 面板；第二排 ↺ 从头 · 倍速 · 字幕（无文件/开/关）；顶上一条细进度线跟着当前作用屏。进入双屏、点一下画面或收起面板后会显示 3 秒，然后自动淡出成干净全屏（画面不缩小，占的是下方黑边）；看片时点一下画面随时再唤出，按住按钮/拖动时不会中途消失"));
        line(c4, L.t("A / 方向"), L.t("只对「当前作用屏」生效，另一块屏不动；面板收起时 ←→ / L1·R1 = ±10 秒，↑↓ = 上一集 / 下一集，A = 播放/暂停，L2/R2 = 上一集 / 下一集"));
        line(c4, "MENU / START", L.t("展开 / 收起完整面板（点快捷条最右「☰ 面板」或左摇杆按下也一样）；面板自上而下 6 排：模式条（控上屏/下屏 · 片名 · ▽收起）→ 粗进度卡 → 五颗播放键 → 亮度/音量 → ↺ 从头 · 倍速 · 字幕 · 后台播放·关/开 · ☰ 说明 → 出口行「⇄ 对调 · 🔊 音源 · ≡ 换片 · 退出双屏（上屏继续）· ■ 停止」；面板展开时快捷条自动隐藏，12 秒无操作自动收起（按住/拖滑条期间不计时）"));
        line(c4, L.t("☰ 说明"), L.t("面板第 5 排最右（和单屏控制台的同名键）：整页键位说明叠在 B 画面上方，下面两路都不停；A / B 关掉就回原画面"));
        line(c4, L.t("亮度 / 音量"), L.t("面板里并排三张卡片（亮度 / 上屏音量 / 下屏音量）：手指拖 / 点；或按方向键落到滑条上，再用 ← → 调（音量 ±1%，亮度 ±5%）"));
        line(c4, "Y", L.t("上下对调：画面、进度、片单一起换过来（L1 + R1、面板模式条里的「⇄ 对调」也一样）；单屏按 Y 只提示你先开「双屏同放」"));
        line(c4, "X", L.t("给下屏换一部（进选片台，上屏继续放）"));
        line(c4, "B", L.t("面板开着：先收面板回全屏；再按 B 退出双屏（下屏 B 停下，上屏 A 继续）→ 回单屏控制台；不记「上次」，下次「双屏同放」重新挑"));
        line(c4, L.t("出口"), L.t("「退出双屏（上屏继续）」只停下屏回到控制台；「■ 停止」两屏都停，退回片单 / 首页；双屏状态一次清干净"));
        line(c4, L.t("4K 只能一路"), L.t("上屏在放 4K 时，下屏只能选 1080p 及以下——两路 4K 会卡死。列表里 4K 那几集会变灰；只有你选中某一集并按播放时才会弹窗说明原因"));
        body.addView(c4, cardLp());

        // ================= 5. 片单管理 =================
        LinearLayout c5 = card(L.t("片单管理"));
        line(c5, L.t("下屏匣子"), L.t("普通模式首页 = 左片单匣 + 右封面网格：片单分「文件夹片单」（跟着文件夹自动同步）和「手动片单」；A 播放 / X 片单菜单（可「🗑 删除列表」或「✕ 移除文件夹片单」）/ L1·R1 换片单 / ↑↓ 在顶栏 ↔ 右栏操作条 ↔ 网格 ↔ 片单匣之间循环（首尾回滚）"));
        line(c5, L.t("首页操作条"), L.t("右栏网格上方一排最多 4 颗：▶ 回播放台（正在播时）或 ▶ 继续观看（没在播但有看到一半的片子时，按 A 接着看）· ▶ 全部播放 · 随机一集（R2）· 名称↑↓（L2，切换正序/倒序）；左侧显示「预览 · 光标这一集」（和上屏预览、光标蓝框永远是同一集；搜索时显示命中数）。正在播的那一张卡左上角单独标「▶ 正在播放」，退到片单后光标也会落到正在播的这一集；顶栏右侧分上下两排（都在顶部直接点）：上排「◈ 儿童守护」「⚙ 家长设置」「✕ 退出软件」（红色、两段确认），下排「存储 · 多选 · 搜索 · 说明 · 新建」；左侧是标题和状态副标题（手柄 ←→ 排内移动、↑↓ 两排切换），副标题显示「张数 · 集数 · 存储可用 xGB / yGB」，片单匣底部显示「共 N 张片单 · M 集」，网格不足一屏时下方会补一张本片单概览卡（来源路径 · 集数 · 快捷键提示）"));
        line(c5, L.t("片单内搜索"), L.t("顶栏「搜索」（或直接按 Y）：下屏弹出 39 键屏幕键盘，支持片名原文 / 拼音全拼 / 首字母（如 aqjz 或 anquan → 安全警长）；方向键移动落点、A 输入、X 退格、Y 清空、B 取消；实时预览前 4 条和「匹配 M / 总数 N 集」；「确定」后网格只留匹配的集，操作条左侧显示「搜索「q」· 命中/总数 集 · B 清除」，「▶ 全部播放 / 随机一集」也只在这几集里挑；按 B / 操作条「✕ 清除」或再搜一次清空即恢复全部。任何片单都能搜（不再限 12 集以上）"));
        line(c5, L.t("新建"), L.t("顶栏「新建」：📂 文件夹片单（选一个文件夹当片单）/ 📁 从文件夹建列表（拍快照，可手动增删）/ ✚ 空列表（手动挑）"));
        line(c5, L.t("多选"), L.t("顶栏「多选」→ 左侧片单匣每行带勾选框：↑↓ 移动、A 勾选/取消（只勾一张再按 Y = 删这一张单片单）、X 全选/取消全选、Y（或 MENU/START）删除选中、B（或顶栏「完成」）退出多选；删除确认框用 ↑↓ 选、A 确认、B 取消；只删片单，文件夹和视频文件都不动"));
        line(c5, L.t("▤ 编辑"), L.t("片单里按 Y（或顶栏「▤ 编辑」）进入编辑 / 多选：A 勾选/取消；X 直接移除当前这一集（已勾选多集时一次移除勾选的）；底部「🗑 移除这 N 集」批量移除；顶栏「↩ 撤销」一次撤回一批；触摸行尾 ↑ ↓ 调顺序、✕ 单条移除；B 或「完成」退出"));
        line(c5, L.t("↩ 撤销"), L.t("删错了点它，一次恢复整批"));
        body.addView(c5, cardLp());

        // ================= 6. 音量 / 亮度 =================
        LinearLayout c6 = card(L.t("音量 · 亮度"));
        line(c6, L.t("三张卡片"), L.t("单屏控制台和双源面板里都是并排三张卡片：亮度 / 音量·上屏 A / 音量·下屏 B，只认相对拖动（轻点不跳值）"));
        line(c6, "←  →", L.t("落在这排时方向键每按一次：音量 ±1%，亮度 ±5%；A 不起作用（防误触）"));
        line(c6, L.t("亮度"), L.t("这台机两屏亮度是联动的，一条滑条同时管上下两屏"));
        line(c6, L.t("音量"), L.t("两套独立相乘：① 系统总音量（STREAM_MUSIC，15 档）—— 进 App 时临时顶满，RP 控制中心 / 系统音量面板调的就是它，上下两路一起变大变小；② 上屏 A / 下屏 B 各一条 App 音量（0..100%，1% 步进，平方曲线 → 低档更轻、档间更细），滑条只改对应那一路，即时生效并记住。两者互不覆盖：控制中心调小后拖 App 滑条不会把系统音量顶回去，拖过滑条/按过音量键后退后台也不会把你用控制中心调的值盖掉。机身音量键被固件拦截，App 接管成 20 档（每档 5%），按一下把上下屏两条滑条一起对齐到这一档，之后拖任一条只微调那一路。退出 App 时把系统媒体音量还原成你刚设的档位（没调过就还原进 App 前的值）"));
        line(c6, L.t("后台播放"), L.t("控制台 / 双源面板「后台播放·关/开」：关（默认）退后台自动暂停两路，回前台接着放；开则退后台继续出声，系统媒体音量保持不动（不会突然变小）"));
        line(c6, L.t("副屏电量"), L.t("下屏各页标题 / 信息卡 / 模式条 / 快捷条上常显电量百分比，每 5 秒刷新一次"));
        body.addView(c6, cardLp());

        // ================= 7. 儿童守护 =================
        LinearLayout c7 = card(L.t("儿童守护（给孩子看动画）"));
        line(c7, L.t("进入"), L.t("首页顶栏「◈ 儿童守护」→ 首次 3 步：选儿童文件夹 → 设两次 4 位家长密码 → 定时间计划（每日时长/可看时段/连续休息）→ 点「开始」进；以后点首页「◈ 儿童守护」直接进"));
        line(c7, L.t("儿童片单"), L.t("可以给多个文件夹片单（一个文件夹一张，跟在普通模式的「文件夹片单」同一套内容；家长在设置里管理）"));
        line(c7, L.t("孩子看到"), L.t("只有儿童片单（各文件夹片单里的视频，含子文件夹）组成的匣子双栏：没有编辑、换源、双源，退出卡在儿童场景层"));
        line(c7, L.t("时间计划"), L.t("儿童首页顶部常显：当前时间、今日还能看多久、三段计划条（每日时长 / 可看时段 / 连续休息），一眼看清今天的安排"));
        line(c7, L.t("加片"), L.t("普通模式把视频收进儿童文件夹：列表选中视频按 X（或行右「收」）→ A 移动 / X 复制；也可用文件管理器或电脑拷进去"));
        line(c7, L.t("家长设置"), L.t("两个入口：① 儿童首页按 R2（或点右下角「R2 家长设置」）；② 首页顶栏「⚙ 家长设置」→ 输家长密码：儿童片单管理（＋添加文件夹片单 / 改名 / 移除）、每日时长、「可看时段 · 开始」「可看时段 · 结束」、连续休息、改密码"));
        line(c7, L.t("可看时段"), L.t("开始 / 结束各一行，按 ← → 以半小时为步进自己调（如 18:00–20:00、20:00–07:00 跨零点都行），两端都支持「不限」；从「不限」调出时另一侧会自动配好（默认 2 小时窗口）"));
        line(c7, L.t("时间锁"), L.t("每日时长到点或不在可看时段 → 自动暂停上锁（上下屏都切到锁定画面），只能家长密码解：再给 5/10/15/20/30/60 分钟（默认 10，←→ 换时长）/ 今天解除限制 / 保持锁定"));
        line(c7, L.t("退出"), L.t("按 B 回儿童场景层 → 选「退出儿童模式」→ 输家长密码（或 L1+R1 组合键）"));
        line(c7, L.t("护眼"), L.t("连续看 15/20/30 分钟（可在设置里改）自动暂停 + 休息 20 秒，倒计时结束自动继续播放（同时到时间锁才需要家长密码）"));
        line(c7, L.t("正在播放条"), L.t("儿童片单顶部常显「▶ 正在播放：剧名」和「▶ 回播放台」，点整条或点右侧按钮即可回控制台；手柄在网格第一行按 ↑ 也会落到这条上，再按 A 回控制台"));
        line(c7, L.t("已看标记"), L.t("完整看完的集在封面右上角标「✓ 已看」，没看完的按累计进度在封面底边画一条蓝色细条；判定按「实际播放时长累计 ≥95%」——快进 / 拖进度条跳过的部分不计数，暂停、退出后再续播可以累计；同名文件换成不同长度的新片会重新计算"));
        body.addView(c7, cardLp());

        TextView foot = new TextView(getContext());
        foot.setText(L.t("下屏同样可以直接用手指点、上下滑。忘的时候：首页顶栏「说明」，或播放中控制台 / 双屏面板第 5 排的「☰ 说明」。"));
        foot.setTextColor(Theme.TXT_DIM);
        foot.setTextSize(12);
        foot.setLineSpacing(dp(3), 1f);
        LayoutParams flp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(6);
        body.addView(foot, flp);
    }

    private LinearLayout card(String title) {
        LinearLayout c = new LinearLayout(getContext());
        c.setOrientation(VERTICAL);
        c.setBackground(Ui.round(Theme.CARD, dp(16)));
        c.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView t = new TextView(getContext());
        t.setText(title);
        t.setTextColor(Theme.ACCENT);
        t.setTextSize(13);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(4);
        c.addView(t, tlp);
        return c;
    }

    private LayoutParams cardLp() {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(9);
        return lp;
    }

    /** 一行「键 → 作用」。键名固定宽度，右边说明可以折行。 */
    private void line(LinearLayout card, String key, String desc) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.TOP);

        TextView k = new TextView(getContext());
        k.setText(key);
        k.setTextColor(Theme.TXT_SOFT);
        k.setTextSize(12.5f);
        k.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        k.setBackground(Ui.round(Theme.KEYCAP_BG, dp(8)));
        k.setGravity(Gravity.CENTER);
        k.setPadding(dp(6), dp(3), dp(6), dp(3));
        k.setSingleLine(false);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(dp(92),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        klp.rightMargin = dp(10);
        row.addView(k, klp);

        TextView d = new TextView(getContext());
        d.setText(desc);
        d.setTextColor(Theme.TXT_SUB_LT);
        d.setTextSize(12.5f);
        d.setLineSpacing(dp(2), 1f);
        row.addView(d, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(5);
        card.addView(row, lp);
    }

    /** 三步上手：序号 + 一段话，比「键 → 作用」更长，单独排。 */
    private void step(LinearLayout card, String no, String text) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.TOP);

        TextView n = new TextView(getContext());
        n.setText(no);
        n.setTextColor(Theme.GREEN_LT2);
        n.setTextSize(14);
        n.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(dp(26),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.rightMargin = dp(6);
        row.addView(n, nlp);

        TextView d = new TextView(getContext());
        d.setText(text);
        d.setTextColor(Theme.TXT_SUB_LT);
        d.setTextSize(12.5f);
        d.setLineSpacing(dp(2), 1f);
        row.addView(d, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(5);
        card.addView(row, lp);
    }

    /** 方向键 / 肩键滚动（下屏没有触摸时也能翻完）。 */
    public void scroll(int dir, boolean big) {
        if (scroller == null) return;
        int step = dir * dp(big ? 240 : 88);
        scroller.smoothScrollBy(0, step);
        android.util.Log.i("DualPlayer", "help scroll " + (dir > 0 ? "+" : "")
                + (big ? 240 : 88) + "dp -> y=" + scroller.getScrollY() + "/" + maxScroll());
    }

    /** 内容还能滚多远（0 = 一屏放得下）。下屏截不了图，靠这个数字确认排版没溢出。 */
    private int maxScroll() {
        if (scroller == null || scroller.getChildCount() == 0) return 0;
        return Math.max(0, scroller.getChildAt(0).getHeight() - scroller.getHeight());
    }

    /** 回到顶部：每次打开都从头讲，不接着上次的位置。 */
    public void rewind() {
        if (scroller != null) scroller.scrollTo(0, 0);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (changed) {
            android.util.Log.i("DualPlayer", "help layout view=" + getWidth() + "x" + getHeight()
                    + " content=" + (scroller != null && scroller.getChildCount() > 0
                        ? scroller.getChildAt(0).getHeight() : -1)
                    + " maxScroll=" + maxScroll());
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
