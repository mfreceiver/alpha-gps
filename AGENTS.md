# AGENTS.md（alpha-gps 定制版）

## 项目定位与名称规范
- 产品名一律 **AlphaGPS**（无连字符，A/G/P/S 大写，显示时区分大小写）。保持小写不动的只有：包名 `cn.vectory.alphagps`、仓库名 `alphagps`、文件名 `alpha-gps-*`。
- 定位：向索尼 Alpha 相机经蓝牙写入 GPS 位置与时间 + 经相机 Wi-Fi 浏览/下载照片的个人定制版；**不涉及任何应用市场分发**（无 Google Play / F-Droid / App Store / Obtainium，商店徽章与 fastlane/website 素材已删除）。
- 崩溃上报（Sentry）不用：W2 移除后应用完全不收集、不上传任何数据（见 privacy.md）。
- `docs/brand/` 项目品牌图标（彩带相机：位图母版 + SVG 源，含导出方法）；`docs/design/` 界面设计方案（索引 `docs/design/README.md`，视觉体系（颜色 / 材质 / 背景 / 图标）当前生效版本 v5，设备页结构 v4，其余页面版面 v3）。

## 待办纪律
- 待办唯一入口：`docs/todo.md`，**只放当前待完成**的事项。
- 完成一项，在**同一次提交**中把对应条目从文件里删除；不打勾保留，不建“已完成”区。完成历史靠 git 记录。
- 新发现的事项当天写入（要做什么 / 验收标准 / 依据位置），按 P1>P2>P3 排序。
- 开始一次工作前先读 `docs/todo.md`；结束时核对其中是否有已完成或已过期的条目。

## 文档目录
- `docs/todo.md` 待办；`docs/wifi-architecture.md` Wi-Fi 架构；`docs/design/` 界面设计方案（索引 `docs/design/README.md`，视觉体系（颜色 / 材质 / 背景 / 图标）当前生效版本 v5，设备页结构 v4，其余页面版面 v3）。设计里的待开发拆分不复制进 todo，开发时再按上面的纪律入 todo。
- `docs/design/motion/README.md` 动效标准与动态背景（v0.12.0）：动效原语与时长、导航与返回所有权、页内叠层、照片飞行、背景时钟 / 驻留 / 帧率降级。
- `docs/history-rewrites.md` 历史改写对应表（旧提交号 → 新提交号；提交说明、复审证据与日志里引用旧号的记录按它换算）。
- 根目录三份短文档：`ARCHITECTURE.md` 架构（组成、依赖方向、资源归谁管、关键接缝）；`DECISIONS.md` 已决定的重大事项（只追加，改变决定另起编号）；`SMOKE_TESTS.md` 核心路径冒烟清单（自动项与真机项、什么时候跑、结果怎么记）。边界或数据流变了同步第一份，核心路径变了同步第三份，重大决定追加到第二份。

## 工作规则（单人版）
- 动手前一句话写清改什么、怎么验证；不擅自扩范围，发版与不可逆动作须所有者确认（`DECISIONS.md` D-006、D-055、D-058）。
- 高风险路径（BLE、GPS、Wi-Fi 生命周期、并发取消、照片保存、权限、删除设备、发版）先写复现再修、一次只改一个因果点。
- 开发中跑定向测试，完整 `scripts/check.sh` 只在批次交付前跑一次，发版前跑 `scripts/check.sh --full`（不做真机验证，`DECISIONS.md` D-032）。
- 不得用删断言、跳过测试、放宽守卫、改所有者的期望样例来换取通过；改约束先在 `DECISIONS.md` 追加一条（冻结守卫与 UI 矩阵规则扩张，D-054）。
- 卡住就停：同一问题两轮没有实质进展，就停下来问所有者，不再强制请第三方模型分析。
- 独立复审默认不做，所有者要求时才派、由所有者指定模型（本文件不写具体模型名）；复审发现进待办由所有者决定，不自动连环派发。
- 子会话失败或额度用尽就暂停派发，保留现场等所有者确认（`DECISIONS.md` D-023）。
- 完成的事项在同一次提交里移出 `docs/todo.md`；边界或核心路径变化同步 `ARCHITECTURE.md` / `SMOKE_TESTS.md`。

## 构建与发版要点
- 开发分支即 `main`；发布仓库只有 GitHub（https://github.com/mfreceiver/alpha-gps，`DECISIONS.md` D-055）。GitHub 远端的本机名不入库（默认 `github`，可在不入库的 `scripts/release.local.env` 用 `ALPHAGPS_GITHUB_REMOTE` 改名，示例见 `.example`，环境变量优先），入库内容一律写「GitHub 远端」；不得出现已停用主仓库的主机名/端口/路径/产品名或本机远端名。上游 Saschl/alpha-gps 仅临时 fetch 挑选改动，不做整体 merge/rebase。
- 包名 `cn.vectory.alphagps`（与上游共存）；统一签名证书 SHA256 `a29cedb9...b0498`，脚本从 `pass android/release-shared/{store-file,store-password,key-alias,key-password}` 读取，可用 `ALPHAGPS_SIGNING_KEYSTORE` / `ALPHAGPS_SIGNING_ALIAS` 覆盖路径与 alias（非法值 fail-closed，口令仅来自 pass）。
- `versionCode` 只在仓库根 `gradle.properties` 的 `alphagps.versionCode` 一处递增（严格解析并断言相对上一 tag 递增）。发版命令：`scripts/release_build.sh <X.Y.Z>` 构建归档打 tag，`--publish` 发布、`--publish-only` 幂等重试、`--tag-only` 只推 tag 不推分支；发版须所有者确认。
- GitHub 目的地规则：fetch 与 push 侧都必须解析到唯一公开 URL，拒绝说明不回显非网络地址原值；流程为验证远端 → `git credential fill` 预取凭据 → 版本唯一性 → 全可达对象指纹扫描 → 推 tag 与分支 → 建/复用 release → 上传 → 下载重算 sha256 对账。`--publish-only` 对已到目标提交的 tag/分支及同 sha256 资产幂等跳过（同名不同 sha 或 tag 移位则拒绝）；HEAD 领先 tag 的提交只能改 `scripts/`。发版会公开可达历史。
- 退出码：`0` 成功，`1` 失败（中途不回滚，排查后用 `--publish-only` 重跑）；失败诊断只写阶段、HTTP 状态、curl 退出码与响应体字节数，不打印服务端响应体。
- 凭据与日志纪律：凭据经 `git credential fill` / `pass` 与 `curl -K -` 传递，不进 argv/文件/日志；远端 URL 严禁 userinfo，打印前须脱敏。stderr 经 `rl_log_filter` 打码，curl、git 网络命令、凭据助手与构建程序的原始输出落一次性文件；失败日志的已知残余限制见 `DECISIONS.md` D-057。
- 指纹扫描与钩子：提交说明不带署名尾注（`DECISIONS.md` D-029）。入库钩子 `scripts/git-hooks/commit-msg`（拒收尾注）与 `scripts/git-hooks/pre-push`（对新增对象跑指纹扫描，D-035）在新检出执行一次 `git config core.hooksPath scripts/git-hooks` 启用；本机指纹名单 `scripts/release.fingerprints`（不入库，`ALPHAGPS_FINGERPRINTS_FILE` 可覆盖）拦远端引用写法，裸词提交前用 `git grep` 与 `git log -S` 核对；Python 字节码（`__pycache__/`、`*.pyc`）不入库，扫描器按路径整类拦下（D-059）；日常推送与发版不用 `--no-verify`。
- 历史改写对应表见 `docs/history-rewrites.md`（历次净化、定点改写与迁移 tag 原因见 `DECISIONS.md` D-043、D-046），引用旧提交号的记录按该表换算。
- 发版脚本自测：自测合并为一个 `scripts/release_test.sh`（无网络、沙箱 + 假 git 与假 curl），覆盖全链路成功与会真出事的失败路径；带 git 沙箱的测试用 `scripts/release_test_pass_stub.sh` 的 `sb_git_init` / `sb_git_hermetic` 隔离宿主 git 配置。
- 验证命令：默认 `scripts/check.sh` 依次跑编排自测、`scripts/verify_ui.sh`、`scripts/architecture_guard.sh --strict`、登记的离线自测、一次 Gradle 调用（`:sharednew:testAndroidHostTest :app:testDebugUnitTest :app:compileReleaseKotlin`）与 `scripts/lint_gate.sh`；`scripts/check.sh --full` 另加 `assembleDebug`、仪器测试编译与 Kover 报告，发版前跑一次。末行 `check: PASS (...)` 或 `check: FAIL (<段> exit=<码>)`（3 配置误、4 测试未真跑/结果不可读、5 日志写入失败）；改动 `scripts/check.sh` 后跑 `bash scripts/check_test.sh`；设备测试不在入口内，真机冒烟不做（D-032）。
- 产物与环境约束：release 变体仅含 `arm64-v8a`（debug 另含 `x86_64`），`scripts/release_assert_apk.sh` 断言之；`release_build.sh` 构建前清理 compose 资源残留并断言 APK 仅含 `en` + `zh-rCN`；本机 `local.properties`（`sdk.dir`）不入库。
- Baseline Profile 与调试虚拟相机：`app/src/main/baseline-prof.txt`（新增热点 UI 包时同步规则）；调试虚拟相机仅在 `debug` 包提供（`app/src/debug` + `DebugOverrides` / `CameraBleTransport` 接缝，不得开 `buildConfig`），见 `docs/debug-virtual-camera.md`。

## Android 后台与退出语义
- Home/锁屏/切换应用/划走任务卡/根页 Back 均不主动断开 BLE/GPS，不停止仍有连接需求的前台服务；设备页用户主动“断开”的持久化意图、二次确认与 presence 退休逻辑保持独立。
- Wi-Fi 照片传输只在应用可见时保留；退后台无用户下载即结束。有已接受的单张/批量下载则保留整个下载任务与网络请求，成功/失败/取消后若仍在后台自动结束；缩略图、预览、结果汇总不算下载。回前台取消待结束，不能自动重开已结束会话。
- 划卡/根页 Back 为明确退出，即使下载中也立即取消并结束 Wi-Fi；不加任何 BLE/GATT 或 FGS 关闭回调。`AppExitGate` 的 owner/epoch 与退休快照反例必须保留。后台下载保留最多 30 分钟（超时记日志并走正常取消清理）；生命周期与真机限制见 `docs/wifi-architecture.md`。
- **不支持预测性返回**（所有者决定）：清单 `android:enableOnBackInvokedCallback="false"`，不定义 `predictivePopTransitionSpec`；所有 `NavigationBackHandler` 只在返回完成时执行业务操作，手势取消不触发任何离页回调。
- 应用内通用帮助与运行日志的入口在设置页“帮助与诊断”组（设置总览按 通用 / 照片传输 / 通知与后台 / 帮助与诊断 分组，用 `SharedSettingsGroup`；日志级别在运行日志页顶部，不在设置页）（设备清单顶栏只留设置图标；清单底部“需要帮助？”进入连接故障排查），赞助链接仅保留在关于页（标明受益人为上游作者）；连接故障排查不等同于通用帮助入口。

## UI 组件库用法（版面 v3 / v4，视觉 v5）
- 速查（组件签名、示例、旧控件→新组件对照）：`docs/ui-components-cheatsheet.md`；玻璃材质参数与取值依据、Haze 行为验证：`docs/glass-material-notes.md`；规范来源 `docs/ui-audit-2026-11.md`；动效与动态背景规格 `docs/design/motion/README.md`。组件在 `sharednew/.../ui/components/glass/`，token 在 `sharednew/.../ui/theme/`。主题唯一入口 `CameraGpsTheme`（固定彩带色系，不用动态色；强调色亮 `#5533AB` / 暗 `#C8B9FF`，底色亮 `#F6F5FB` / 暗 `#101320`）。
- **文字只用 `AlphaType` 6 档**：Title 22/28 SB、Heading 18/24 SB、Body 15/22、Label 15/20 SB、Caption 13/18、Tag 11/14 SB，日志/许可证用 Mono 12；letterSpacing 0。`MaterialTheme.typography` 槽已映射到同 6 档，但新代码不直接用；过渡别名 `AlphaTextStyles` 已删除（0.3.0）。
- **颜色只用 8 个角色**（`AlphaTheme.colors`）：textPrimary / textSecondary / textMuted / accent / success / warning（文字 `warningText`、图标 `warningIcon`）/ danger / onPhoto（及 onPhotoSecondary、onPhotoMuted）。Viewer 与照片上（GV 在亮暗主题都是深色）的警示/错误用照片专用的 `onPhotoWarning`（浅琥珀 #FFE08A）/ `onPhotoDanger`（浅红 #FFDAD6），**不得**用 `warningText`/`warningIcon`/`danger`/`success`（亮色主题值在深色 Viewer 上仅 ≈1.0–3.3:1）；`GlassIconButton(container = GlassLevel.Viewer)` 的 Danger 自动取 onPhotoDanger。品牌识别色 token `bluetoothBlue`（亮 #006BC6 / 暗 #73C5FF）只用于设备页蓝牙图标，不作状态色。正文 ≥4.5:1，大字/图标/textMuted ≥3:1，由 `PaletteContrastTest` 矩阵守住——不达标调 token，不放宽阈值。
- 预览页竖屏详情抽屉是**不透明**面板（`AlphaTheme.colors.viewerSheet`，非玻璃、不模糊），动画只用遮罩 alpha + 面板 `graphicsLayer` 位移；抽屉开关状态只在抽屉层与语义闸读取（`ViewerDrawerState`/`ViewerBody`），不得在 `WifiPhotoViewer` 页面作用域读取（`ViewerDetailsDrawerComposeTest` 用重组计数守住）。
- **守卫**：UI 目录（`sharednew/.../ui/`、`app/.../cameragps/ui/` 与 `app/src/debug` 的 UI，`ui/theme/` 除外）不得出现 `fontSize =`、`MaterialTheme.typography`、`Color.White` / `Color.Black`、`Color(0x`（含 `Color(color = 0x`）、`.sp`、`letterSpacing`、`lineHeight`；不得使用 M3 原生控件（`Button` / `TextButton` / `AlertDialog` / `Dialog` / `Popup` / `DropdownMenu` / `ModalBottomSheet` / `HorizontalDivider`，`Scaffold` 与 `Role.Button` 除外）；业务 UI 不得读取 M3 颜色别名（`primary` / `onSurface` / `error` / `background` 等，`ui/components/glass/` 除外）。`scripts/ui_style_guard.sh` 以 `docs/ui-style-guard-baseline.txt` 为基线只允许下降；迁移完页面后 `--update-baseline` 下调并一起提交；`--strict` 要求基线与当前计数一致（修掉的条目同步下调或移除）。改守卫后跑 `scripts/ui_style_guard_test.sh`。`scripts/verify_ui.sh` 顺序运行两个严格守卫与两个自测。动效守卫见下「动效与动态背景规则」。
- 每个页面根部用 `GlassBackground { … }`（背景光斑与彩带 + 模糊取样源 + 页内叠层宿主；彩带配方在 `ui/theme/BackdropRibbons.kt`，改配方须同步替换 `BackdropMasterComposeTest` 的参考图并保持每点 < 1.5:1、峰值 > 1.1:1）；卡片 / 行用 `GlassCard`/`GlassSurface(level = …)`，按角色选 G1 Card / G2 Float / G3 Modal / GV Viewer；卡片内的玻璃自动降为不模糊的半透明片。`GlassSurface`/`GlassCard` 的外框按**父级**深度解析玻璃（顶层卡片真实模糊并带阴影），只向内容提供 depth + 1；`.glass()` 不得移回 `LocalGlassDepth` 提供者内部，由 `GlassSurfaceComposeTest` 守住。照片网格不作模糊取样源（`GlassBackground(contentIsBackdropSource = false)` 或不包进取样区）。
- **页内叠层规则**：菜单、气泡、提示、Snackbar、底部面板、对话框一律走 `GlassOverlayHost`（`GlassMenu`/`GlassPopover`/`GlassSnackbarHost`/`GlassBottomSheet`/`CapsuleDialog`/`GlassIconButton` 自带 tooltip），**不得新开系统窗口**（`Popup`/`Dialog`/`DropdownMenu`/`ModalBottomSheet`/`AlertDialog`/M3 `TooltipBox`）——Haze 跨窗口取样未验证。modal 叠层仅最顶层可获焦（底页与被盖住的下层弹层拒绝焦点且对读屏隐藏），关闭时逐层恢复焦点到下层原按钮/输入框（焦点路径经叠层自有焦点层保存，弹层/页面内列表用 `ScrollbarLazyColumn`；见 `GlassOverlayFocus.kt`、todo #27）。
- 按钮：文字操作一律 `CapsuleButton`（role Primary/Secondary/Tonal/Danger/DangerOutlined/GlassPrimary，`glass = true` 为玻璃变体，文字永远 Label，size 只管高度/圆角/内边距，≥48dp）；纯图标用 `GlassIconButton`（必须给 contentDescription）；信息标签用 `InfoTag`（不可点），状态用 `StatusBadge`/`StatusLine`/`StatusRow`。开关/单选/复选/输入/分段/进度/顶栏用 `GlassSwitch`/`GlassRadio`/`GlassCheckbox`/`GlassTextField`/`GlassSegmented`/`GlassProgress*`/`GlassTopBar`，不用 M3 原生控件。对话框一律 `CapsuleDialog`（取消左、确认右，危险操作 `destructive = true`）。不用分隔线。警示卡里的修复动作用 `Primary`，与它并列的重试用 `Secondary`；`danger` 只落在图标或短标题上，说明文字用文字色（同一反馈在各页的呈现规则见 `docs/ui-components-cheatsheet.md` §7「跨页规则」）。
- 窗口适配用 `windowClassOf(widthDp, heightDp)` / `currentWindowClass()`（A 竖长 / B 近方形 / C 横屏）。

### 动效与动态背景规则（v0.12.0 / v0.13.0，规格 `docs/design/motion/README.md`）
- 装饰动效只用 `MotionTokens`（120 / 200 / 280 ms 与三条曲线）和八个原语的助手（`ui/components/motion/`：`MotionEnter`（纯文字的展开用 `motionTextReveal`）、`motionReplacement`、`motionPress`、`rememberMotionFloat`、`ActivityIndicator`、`OverlayMotion`、`PhotoFlight` 的 `capturePhoto` / `scenePhotoEndpoint`（`PhotoFlightGeometry.kt`）、`SceneTransition` 的 `capture(spec)` / `captureTitle` / `captureShell` / `fallback`、`StateTransitionBox`）；生产 UI 不得内联动画时长、专用 easing 或 spring，帧值只在 `graphicsLayer` / draw 里读，不用 `animateContentSize` / `expandVertically` / `shrinkVertically`，`animate*AsState` 不得省略 `animationSpec`。由 `scripts/ui_motion_guard.sh --strict` 守住：受管范围含 `app/src/debug`，豁免只有显式白名单里的 `ui/theme/MotionTokens.kt`、`AlphaMotion.kt`、`AlphaOverlayMotion.kt`；页面目录另拦 `Animatable(`、挂起 `animate(` 与省略过渡参数的过渡调用（`import … as` 改名与同名局部函数都不算豁免）；基线只允许下降，`--strict` 要求基线与当前计数一致且没有省略 `animationSpec` 的 `animate*AsState`。改守卫后跑 `scripts/ui_motion_guard_test.sh`。
- 权限、真实进度、状态色、危险操作可用性、生命周期、实时帧、敏感值、布局断点、滚动中的列表**保持瞬时**；系统「移除动画」时直接呈现目标状态；动效不得改变业务时序与退出语义（离页、断开、取消立即生效）。需要响应「中途移除动画」的动画走 `animate*AsState` 路线（`Animatable.animateTo` 在开始时就固定了倍率）。
- 导航统一走 app 层 `AlphaNavDisplay(edgeSpec = …)`，边由纯函数边表声明（根栈 / 设置子栈 / 帮助子栈三张表在 `app/.../ui/nav/AppTransitions.kt`，页内设备边表在 `sharednew/.../ui/device/DeviceTransitions.kt`）：未声明的边推进 280 ms、弹出 200 ms，`Instant` 边与栈替换瞬时；边表声明飞行且宿主里有同键同向的交接时该边瞬时换页，由标题 / 外壳飞行承担过渡（转场期间锁背景相位，离场页拒绝触摸 / 焦点 / 读屏）。页面不得自行判断哪条边飞。返回所有权：模态叠层 → 页内处理器 → 子栈 → 根栈 → 根页明确退出。
- **跨页 / 外壳移动只走场景层**：同名标题或等圆角外壳要「飞」时用 `SceneTransition`（导航回调前 `host.capture(spec)` 或 `captureTitle` / `captureShell`，返回 `returning = true`；两端 `sceneTitleEndpoint` / `sceneShellEndpoint`；页内状态切换用 `StateTransitionBox`），页面里不得直接用 `SharedTransitionLayout` / `sharedElement` / `animateBounds` / `LookaheadScope`。采集失败、目标失配或等待超时都走该边声明的回退（源采集失败：导航滑动 / 页内入场；提交后失配：目的页根部 `sceneFallbackMotion` 补播），不得硬切；等待期间目的页的共享元素与正文保持不可见；不为动画滚动寻找原项。场景飞行与顶栏岛式不读背景帧率档位，只遵循前景动效策略。
- **顶栏**：页面用 `GlassTopBar`（经 `GlassPageScaffold` / `SharedSettingsScreen` / `DeviceDetailTopBar` / `SharedDevicesScreen`），滚动后是居中的标题岛 + 独立的圆形返回 / 动作按钮；有滚动源的页面传 `listState` / `scrollState` 或 `collapsedState`，不得自绘整宽玻璃条。
- 页内叠层的进退场、延迟卸载与逐层还焦由 `GlassOverlayHost` 负责（`beginClose` / `finishClose`）：关闭时业务内容当帧移除，空壳与遮罩退场；不透明高面板用 `GlassBottomSheet(opaque = true, anchor)`。带文字的面板（提示条）用 `exitWithContent` 随内容一起退场，不得把显示中的文字抽成空外框。
- 动态背景：一个窗口一个 `BackdropClock`；运行 = 前台 ∧ 有焦点 ∧ 用户开关 ∧ 非省电 ∧ 未移除动画 ∧ 非常驻页 ∧ 未锁 ∧ 帧率上限 > 0，默认最高 20 fps（低内存 12）；照片、取景、快门、日志、帮助正文、排障正文、隐私进入即停（`BackdropPause(reason)`）；性能不足 20 → 12 → 0，120 s 冷却后试播，降级与恢复写运行日志（`AlphaBackdrop`）；绘制与 `backdropColorAt(..., phase)` 共用相位几何，任意相位每点 < 1.5:1、峰值 > 1.1:1（`PaletteContrastTest`）。

## 语言资源纪律
- 仅支持英文基线（`values/`）+ 简体中文（`values-zh-rCN/`）；其余语言已移除，`app/build.gradle.kts` 用 `androidResources.localeFilters`（en、zh-rCN）屏蔽依赖库语言。
- 新增文案只需写 `values/` 与 `values-zh-rCN/` 两处（app 的 `app/src/main/res` 与 sharednew 的 `commonMain/composeResources` 同理），不要新增其它语言目录。
- 删减语言后必须清理 sharednew/build 的 compose 资源生成目录再验证 APK，增量构建会残留旧语言。

## 提交信息

提交信息规范属于发版流程，见 [docs/RELEASING.md](docs/RELEASING.md)。
