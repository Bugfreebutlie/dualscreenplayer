# 双览 · 双屏播放器（DualScreenPlayer）

专为 **双屏安卓掌机** 做的本地视频播放器：**上屏看片，下屏选片与控制**，两块屏各干各的。

- 包名：`com.gamma.dualscreenplayer`
- 当前版本：**v1.99（versionCode 102）**
- 实测设备：Retroid Pocket Duo Lite / GammaOS（小雕：上屏 1920×1080 `display 0` + 下屏 1280×960 `display 1`；中雕：副屏 `displayId=2`）

## 功能

- **双屏分工**：上屏全屏播放 / 空闲看板，下屏片单匣 + 控制台。下屏 `BottomActivity` 使用独立 `taskAffinity`，主界面退出或任务回收时不会串到上屏。
- **片单匣**：三列真封面网格、`L1 / R1` 切换片单、上屏静帧预览；新建 / 编辑片单（新建文件夹片单）、单部移除、多选批量移除、删除整个片单；记住续播进度（继续观看）。
- **播放控制**：暂停、进度拖动、±10 秒、从头、倍速、亮度 / 音量、进度续播；连播与自动下一集；`R3` 切屏。
- **全屏铺满**：上下屏均隐藏状态栏与系统导航栏（手势划出临时条），内容按整块屏排版，不再留底部黑条。
- **音量（上下屏独立 + 机身音量键 = 总音量）**：
  - 触摸滑条「上屏 A / 下屏 B」分别调两路 App 音量增益（0–100%，持久化 `vol_top` / `vol_bot`）。
  - 机身音量键作为「总音量基准」：按一下两路一起 ±（100 / 系统媒体音量最大档）%，并重新对齐到同一档；0% 提示「已静音」，其余提示「音量 NN%」。
  - Retroid 固件会拦截 VOLUME_UP/DOWN 改发广播、并不改变系统媒体音量，所以由 App 自行接管按键，上下屏窗口均可生效。
  - **退出时还原系统媒体音量（v1.99）**：「系统媒体音量顶满」只在 App 前台期间生效。退到桌面 / 别的应用（`onStop`、彻底退出、熄屏）时自动还原：前台内调过音量 → 按当前整体档位写回（上屏 A / 下屏 B / 两屏一起×0.6 / 全部静音=0）；没调过 → 还原成进 App 前的系统音量，不会把「顶满」留给桌面或其他应用。
  - 「全部静音」模式下按机身音量 + 会先退出静音再正常调档（v1.99）。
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
| L2 / R2 | 104 / 105 | 面板 / 家长设置等 |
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

- **v1.99（vc102）**：修复群友实测反馈「在 App 里调小音量，退到外面系统音量突然增大到最大」——v1.97/v1.98 进 App / 拖滑条 / 按音量键时把系统 `STREAM_MUSIC` 顶到最大档后从不还原，而 App 内滑条只乘在 `MediaPlayer.setVolume` 上，退出到桌面/别的应用时系统媒体音量仍是满格。现改为：`onStart` 记下进 App 前的系统音量基准再顶满；前台内调过音量（滑条 / 音量键）→ `onStop` / `quitApp` / `onDestroy` 时按当前整体档位写回系统（A=上屏 pct、B=下屏 pct、两屏一起=0.6×max、全部静音=0，四舍五入到系统档位）；没动过 → 还原基准值；再次进前台以写回值作为新基准，进出不漂移。顺带修复「全部静音」下按音量 + 只改数值不出声（新增 `AudioRouting.unmute()` 先退出静音）。小雕实测（`release/双览播放器-v1.99-测试记录.txt`）。
- **v1.98（vc101）**：① 儿童片单「正在播放」条 +「▶ 回播放台」胶囊（`↑` 聚焦 / `A` 或触屏回控制台）；② 音量键重新由 App 接管为「总音量」——Retroid 固件拦截 VOLUME_UP/DOWN 改发广播、不改 `STREAM_MUSIC`，App 按 ±(100/max)% 同步调整上下屏两路增益并 Toast 百分比，触摸滑条仍可单路微调、再按音量键两路对齐；③ 片单「已看」标记（`WatchProgress` 累计播放 ≥95% 或距结尾 ≤1.2s，快进/拖动不计，未看完显示底部蓝条，上屏信息条追加「已看」）。小雕 + 中雕真机实测通过，含 8 秒超短测试片边界修正，见 `release/双览播放器-v1.98-测试记录.txt`。
- **v1.97（vc100）**：上下屏沉浸式全屏隐藏系统栏（修复下屏底部 48px、上屏 55px 系统栏占位）；两路 App 音量增益与三条滑条（亮度 / 上屏 A / 下屏 B）；儿童守护休息 20 秒倒计时结束自动恢复播放、时间锁加时可选 5–60 分钟、锁屏/休息层门卫与淡入、护眼呼吸圈 30fps；新文案英译补齐。
- **v1.96（vc99）**：① Thor 分路音量适配：探测 `Settings.System.secondary_screen_volume_level` 存在或机型名含 Thor → 两路改 App 增益，滑块 / 机身音量键 / 滑块标题都跟着当前出声那一路，普通机型行为不变；② 副屏常显电量百分比（6 处界面 + 5 秒刷新）；③ 修复 v1.95 隐患：业务方法 `onRestart()` 与 Activity 生命周期同名且未调 super，切后台回前景会 `SuperNotCalledException` 闪退，已改名 `onRestartPlay()`。小雕 + 中雕真机实测通过（播放 / onRestart 不闪退 / 非分路音量旧路径 / 副屏电量各页与 5 秒刷新），记录见 `release/双览播放器-v1.96-测试记录.txt`；Thor 分路音量无实机，按固件行为预判。
- **v1.95（vc98）**：界面中 / 英自动识别——系统语言为中文时保持中文，其它语言自动切英文；`L.java` 收录 729 条界面文案英译。改动仅文案层，播放 / 双屏 / 儿童守护逻辑不变；上屏日期在英文下切 `Locale.US`（`Dec 21, Monday`）。两机（小雕 / 中雕）英文与中文界面实测通过。
- **v1.94（vc97）**：片单匣编辑态按键打通——`ShelfView.navInner` 先判断 `selMode` 走多选按键；删除确认统一走 `showChoiceDialog`（原生 `AlertDialog` 不接收物理键）；编辑态 `A` 勾选 / `X` 移除（已勾 = 批量确认，未勾 = 单删当前集）；`Y / MENU` 进出编辑。详细真机验证见 `release/双览播放器-v1.94-测试记录.txt`。
- 历史测试记录（v1.68–v1.99 及各版本说明）在工作区 `release/*-测试记录.txt`。

APK（v1.99）MD5：`cc2ffee7eba1fc30d09208045a1daa73`

> 个人自用项目，仅在两台双屏掌机上实测；不同机型副屏的 `displayId` / 分辨率差异请自行适配。APK 为 debug 签名。

## License

本项目基于 [MIT License](LICENSE) 开源，© 2026 Bugfreebutlie。
