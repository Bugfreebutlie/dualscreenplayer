# 双览 · 双屏播放器（DualScreenPlayer）

专为 **双屏安卓掌机** 做的本地视频播放器：**上屏看片，下屏选片与控制**，两块屏各干各的。

- 包名：`com.gamma.dualscreenplayer`
- 当前版本：**v2.01（versionCode 104）**
- 实测设备：Retroid Pocket Duo Lite / GammaOS（小雕：上屏 1920×1080 `display 0` + 下屏 1280×960 `display 1`；中雕：副屏 `displayId=2`）

## 功能

- **双屏分工**：上屏全屏播放 / 空闲看板，下屏片单匣 + 控制台。下屏 `BottomActivity` 使用独立 `taskAffinity`，主界面退出或任务回收时不会串到上屏。
- **片单匣**：三列真封面网格、`L1 / R1` 切换片单、「▶ 正在播放」徽标（画在正在播那集左上角）与光标蓝框分离、回片单自动定位到正在播集、操作条「预览 · 光标这一集」；上屏静帧预览；新建 / 编辑片单（新建文件夹片单）、单部移除、多选批量移除、删除整个片单；记住续播进度（继续观看）。
- **播放控制**：暂停、进度拖动、±10 秒（L1/R1）、**上一集 / 下一集（L2/R2）**、从头、倍速、亮度 / 音量、进度续播；连播与自动下一集；`R3` 切屏。
- **后台播放开关**：控制台与双源面板各有一颗「后台播放·关 / 开」按钮（默认关，记忆选择 `bg_play`）。关：按 HOME / 切到别的应用 / 熄屏自动暂停（两路一起），回 App 从暂停处继续；开：退后台继续出声，不写回系统音量。
- **全屏铺满**：上下屏均隐藏状态栏与系统导航栏（手势划出临时条），内容按整块屏排版，不再留底部黑条。
- **音量（两套独立相乘：系统总音量 × App 增益，v2.00）**：
  - ① **系统总音量 `STREAM_MUSIC`（15 档）**：进 App 临时顶满一次；退后台 / 退出按当前 App 档位写回；RP 控制中心 / 系统音量面板调的就是它（上下两路一起变），App 通过 `volSetByUs` 识别外部改动并保留用户设定，不覆盖。
  - ② **App 增益**：上屏 A / 下屏 B 两条独立滑条（0–100%，**1% 步进**，持久化 `vol_top` / `vol_bot`），只改对应那一路的 MediaPlayer 增益，不碰系统总音量。响度走平方曲线 `loudnessGain = (pct/100)²`（50% ≈ 0.25、20% ≈ 0.04），低档不再「一格格都太响」。
  - 机身音量键：Retroid 固件拦截 VOLUME_UP/DOWN 发广播、不改 `STREAM_MUSIC`，由 App 接管（上下屏窗口均可生效），**20 档每档 5%**，按一下两路对齐；全部静音下按「音量 +」先 `unmute()` 再调档。
  - 两套相乘（如系统 8/15 × App 60%）即更细的音量档位，互不干扰；退出 App 时只把系统总音量还原成你设的档位。
  - Thor 等带 `secondary_screen_volume_level` 的分路音量机型保留探测与按出声路调整逻辑。
- **副屏电量**：下屏各页（控制台信息卡、双屏面板模式条、快捷条、列表页、片单匣、儿童模式、场景页）常显电量百分比，每 5 秒刷新。
- **双屏同放**：`MENU` 选片台，两屏各自独立进度 / 倍速，可对调、换片、切音源；**同一时刻只硬解一路 4K**（另一个源标灰 + 拦截弹窗）。
- **空闲时钟 · 上屏四态**：翻页时钟 / 静帧预览 / 3 秒信息条 + 小兔子彩蛋（不定时从屏幕边缘蹦出、全屏随机路点）。
- **搜索与外挂字幕**：39 键屏幕键盘，全拼 / 首字母实时过滤预览；同名 `.zh.srt`（如 `movie.mp4` 旁的 `movie.zh.srt`）自动加载。
- **片单已看标记**：封面右上角显示绿色「✓ 已看」；未看完但已播过的封面底边显示蓝色进度细条；上屏信息条追加「已看」。判定为「正常连续播放累计 ≥95% 或距结尾 ≤1.2 秒」，快进 / 拖动 / 跳转的片段不计入。
- **儿童守护（KidMode）**：选片文件夹、两次 4 位 PIN、时间计划、儿童卡片墙与按键锁；家长设置（密码进入：管理片单 / 添加第二季 / 改名 / 移除）；连续观看 20 分钟护眼休息 20 秒（倒计时结束自动恢复播放，时间锁才需 PIN）；时长 / 时段时间锁（加时可选择 5/10/15/20/30/60 分钟）；`L1+R1` 组合键退出。
- **儿童片单「正在播放」条**：回到片单时顶部显示绿色「▶ 正在播放：剧名」条与「▶ 回播放台」胶囊——网格第一行按 `↑` 聚焦该条、`A` 回控制台，触屏点胶囊也回控制台；有在播时副标题与底栏提示同步变化。
- **存储浏览**：顶栏存储入口，内部存储 / TF 卡，目录 / 视频数 / 剩余空间，`＋ 存为列表`。
- **帮助页**：完整键位说明按场景分组、上下滚动。
- **防截屏**：两屏窗口均设 `FLAG_SECURE`。

## 语言（中 / 英自动）

- 界面语言按系统地区语言自动识别：系统语言为中文（`zh-*`）时显示中文；其它语言自动显示英文。
- 全部界面文案通过 `L.t("中文原文")` 取词，词表集中在 `app/src/com/gamma/dualscreenplayer/L.java`；无需 Android `res` 多语言资源。
- 字幕语言评分、排序等内部判断保留语言无关逻辑，不随界面语言变化。

## 按键

| 按键 | Android KeyCode | 说明（不同页面略有差异，以屏内提示 / 帮助页为准） |
|---|---|---|
| A / B / X / Y | 23 / 4 / 99 / 100 | 确认、返回、勾选 / 切换等 |
| L1 / R1 | 102 / 103 | 切换片单 / 页签、快进快退辅助 |
| L2 / R2 | 104 / 105 | 播放态：上一集 / 下一集（L1/R1 仍 ±10 秒）；列表态：回顶 / 跳底；双源面板：切作用屏 |
| L3 / R3 | 106 / 107 | 功能键 / 切屏 |
| START / SELECT / MENU | 108 / 109 / 110 | 开始 / 选择 / 菜单（帮助、选片台） |

## 构建

不依赖 Gradle，直接用 `aapt2 + javac + d8 + apksigner`：

```bash
./build_player.sh        # 输出 ./DualScreenPlayer.apk
```

依赖（体积较大，未提交到仓库）：

- `tools/android-sdk/platforms/android-34/android.jar`
- `tools/android-sdk/build-tools/<ver>/`（`aapt2`、`d8`、`zipalign`、`apksigner`）
- `tools/jdk`（`javac`、`keytool`）
- `python3`（用于把 `classes.dex` 打进 APK）

两者默认按 `build_player.sh` 顶部的 `SDK` / `JDK` 路径读取，可按本机环境修改。首次构建会自动生成 `tools/debug.keystore`（口令 `android`，仅供调试，勿用于正式发布）。

## 目录结构

```
app/
  AndroidManifest.xml
  res/                    图标与字符串资源
  src/com/gamma/dualscreenplayer/
    MainActivity.java     上屏主界面
    BottomActivity.java   下屏控制台（独立 taskAffinity）
    ShelfView.java        片单匣（三列网格 / 多选 / 编辑）
    ListScreen.java       片单列表
    ControlView.java      下屏控制台控件
    PlayerController.java 播放控制
    SecondPlayer.java     双屏同放（第二路解码）
    DualView.java         双屏同放画面
    StageView.java        上屏四态舞台
    SceneView.java        场景层（普通观看 / 儿童守护入口）
    Kid*.java             儿童守护（KidMode / KidHomeView / KidLockView / KidPinView / KidSettingsView / KidRestView）
    SearchPadView.java    39 键屏幕键盘
    SearchText.java       搜索
    SubtitleTrack.java    外挂字幕
    FolderPlaylists.java  文件夹片单
    WatchProgress.java    续播进度 + 已看标记（正常连续播放累计 ≥95%）
    HelpView.java         按键说明
    L.java                界面语言（中 / 英自动识别 + 词表）
    Theme.java / Ui.java  配色与通用 UI
    Nano.java / AudioRouting.java / SeekCard.java / QuitConfirm.java / DiscView.java / GadgetSlider.java / ChoicePadView.java / Sort.java / Library.java
    Batt.java             副屏电量百分比读数
build_player.sh           构建脚本
release/
  双览播放器-v2.01.apk
  双览播放器-v2.01-测试记录.txt（含 v2.00 改动）
  双览播放器-v2.00.apk
  双览播放器-v1.99.apk
  双览播放器-v1.99-测试记录.txt
  双览播放器-v1.98.apk
  双览播放器-v1.98-测试记录.txt
  双览播放器-v1.97.apk
  双览播放器-v1.96.apk
  双览播放器-v1.96-测试记录.txt
  双览播放器-v1.95.apk
  双览播放器-v1.95-测试记录.txt
```

## 版本与测试

- **v2.01（vc104）**：修复「从带独立桌面的副屏（下屏）点图标启动时，主界面卡在下屏并每 ~2.2 秒无限重起 BottomActivity、SurfaceFlinger 连续 Out of order buffers」——`relocateToTop()` 改为只认 `getDisplay()` 实际屏，先 `finishAndRemoveTask()` 摘掉错误屏任务、250ms 后从 app context 用干净 Intent 显式 `launchDisplayId=0` 重建（带 4 秒 3 次静态防抖）；`BottomActivity.ensureRunning` 在主界面自己就在副屏时直接跳过。小雕 + 中雕实测通过。
- **v2.00（vc103）**：响应群友 6 条反馈——① 后台播放开关（默认关；`bg_play`）；② 音量模型改为「系统总音量 × App 增益」两套独立相乘：App 滑条 1% 步进 + 平方响度曲线、音量键 20 档每档 5%、进前台顶满/退后台按档写回、`volSetByUs` 识别并保留控制中心外部改动；③ 片单「▶ 正在播放」独立徽标 + 回片单光标落到正在播集 + 操作条「预览 · 光标这集」（修复光标与预览错位）；④ 播放态 L2/R2 改上一集 / 下一集（L1/R1 仍 ±10 秒）；⑤ 单屏 R3=播放/暂停仅评估未改；⑥ RP 控制中心调总音量与 App 增益互不覆盖。i18n 781 条；小雕 + 中雕实测通过，见 `release/双览播放器-v2.01-测试记录.txt`。
- **v1.98（vc101）**：① 儿童片单「正在播放」条 +「▶ 回播放台」胶囊（`↑` 聚焦 / `A` 或触屏回控制台）；② 音量键重新由 App 接管为「总音量」——Retroid 固件拦截 VOLUME_UP/DOWN 改发广播、不改 `STREAM_MUSIC`，App 按 ±(100/max)% 同步调整上下屏两路增益并 Toast 百分比，触摸滑条仍可单路微调、再按音量键两路对齐；③ 片单「已看」标记（`WatchProgress` 累计播放 ≥95% 或距结尾 ≤1.2s，快进/拖动不计，未看完显示底部蓝条，上屏信息条追加「已看」）。小雕 + 中雕真机实测通过，含 8 秒超短测试片边界修正，见 `release/双览播放器-v1.98-测试记录.txt`。
- **v1.97（vc100）**：上下屏沉浸式全屏隐藏系统栏（修复下屏底部 48px、上屏 55px 系统栏占位）；两路 App 音量增益与三条滑条（亮度 / 上屏 A / 下屏 B）；儿童守护休息 20 秒倒计时结束自动恢复播放、时间锁加时可选 5–60 分钟、锁屏/休息层门卫与淡入、护眼呼吸圈 30fps；新文案英译补齐。
- **v1.96（vc99）**：① Thor 分路音量适配：探测 `Settings.System.secondary_screen_volume_level` 存在或机型名含 Thor → 两路改 App 增益，滑块 / 机身音量键 / 滑块标题都跟着当前出声那一路，普通机型行为不变；② 副屏常显电量百分比（6 处界面 + 5 秒刷新）；③ 修复 v1.95 隐患：业务方法 `onRestart()` 与 Activity 生命周期同名且未调 super，切后台回前景会 `SuperNotCalledException` 闪退，已改名 `onRestartPlay()`。小雕 + 中雕真机实测通过（播放 / onRestart 不闪退 / 非分路音量旧路径 / 副屏电量各页与 5 秒刷新），记录见 `release/双览播放器-v1.96-测试记录.txt`；Thor 分路音量无实机，按固件行为预判。
- **v1.95（vc98）**：界面中 / 英自动识别——系统语言为中文时保持中文，其它语言自动切英文；`L.java` 收录 729 条界面文案英译。改动仅文案层，播放 / 双屏 / 儿童守护逻辑不变；上屏日期在英文下切 `Locale.US`（`Dec 21, Monday`）。两机（小雕 / 中雕）英文与中文界面实测通过。
- **v1.94（vc97）**：片单匣编辑态按键打通——`ShelfView.navInner` 先判断 `selMode` 走多选按键；删除确认统一走 `showChoiceDialog`（原生 `AlertDialog` 不接收物理键）；编辑态 `A` 勾选 / `X` 移除（已勾 = 批量确认，未勾 = 单删当前集）；`Y / MENU` 进出编辑。详细真机验证见 `release/双览播放器-v1.94-测试记录.txt`。
- 历史测试记录（v1.68–v1.99 及各版本说明）在工作区 `release/*-测试记录.txt`。

APK（v2.01）MD5：`27871d8f1b73cb79568188b29f9f1411`
APK（v2.00）MD5：`85dea89da8b7bdd3ebc3d0cfbb0fceb7`

> 个人自用项目，仅在两台双屏掌机上实测；不同机型副屏的 `displayId` / 分辨率差异请自行适配。APK 为 debug 签名。

## License

本项目基于 [MIT License](LICENSE) 开源，© 2026 Bugfreebutlie。
