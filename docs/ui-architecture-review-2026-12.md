# UI 架构评审（2026-12，M4）

- 评审对象：`sharednew`（共享 UI 与动效体系）+ `app`（壳、导航、平台胶水）的**架构一致性**，不是页面级缺陷。
- 基线：HEAD `1996cbe8`，工作区干净。上一轮评审 `docs/ui-review-2026-12-m4.md`（S1–S20）已在 `8da538c4` / `d1e9c05b` 落地，其后 `369fc1cc`（场景交接墙钟预算）、`7db76bef`（相机页改滑入）。
- 所有者本轮原话：「我认为本项目的前端、动画体系还是十分割裂，神奇移动的效果也不符合预期。」
- **本轮无 adb 设备**。所有关于运行时行为的陈述都是由代码与测试**推断**，已在文中标注「推断」。未标注者为本人在代码中直接读到的事实。
- 证据一律 `仓库相对路径:行号`。本机 `rg` 不可用，取证用 GNU grep。
- 子代理：B（场景飞行与导航图）已完成，结论经本人逐条复核后采纳（未复核的不确定点未写入正文）；C（叠层与反馈）、D（组件库覆盖度）因 `您的账户已达到速率限制` 失败；A、E、F 未返回结果。**A / C / D / E / F 的覆盖范围全部由本人读码与运行守卫脚本补齐**，未转述任何未复核的子代理结论。分区与覆盖情况见 §8。
- **核查与修订（2026-12-05，见 `docs/ui-architecture-plan-2026-12.md`）**：第二轮逐条对照源码核查，64 条问题 49 确认 / 10 修正 / 5 否定（R1–R10 7 / 2 / 1，E1–E23 16 / 6 / 1，Q1–Q17 11 / 4 / 2），逐条结论见该文件 §2。本文件已被推翻或更正的要点：R7 中「页内状态切换边有回退」不成立（`snapListReturn` / `ToolHandoffPage.takeOver` 在采集成功瞬间即跳过入场，目标失败同样是硬切）；R8 与问题 42 的范围过大（`AlphaNavDisplay.kt:102-107` 只取消 `SceneKind.Title`）；问题 26 的 `titleProgress` 不是死 API（被同文件的 `sceneBodySettle` / `sceneSubtitleSettle` 调用，`SceneTransition.kt:573-606`）；问题 32、35、62 为误报；问题 49 与 §2.7 所写的「`.github/` 为空」实为该目录不存在。**正文未改动**；所有者决定与对方案的修订以该文件 §0 为准，落地拆分见 `docs/todo.md`。

---

## 1. 摘要与三维评分

### 1.1 一句话结论

控件层已经统一（组件库被真实采用，生产代码 0 处 M3 控件绕过、0 处裸字号、0 处裸色值），但「内容如何出现」这件事存在**四条并行管线**与**两套互不相干的共享元素系统**；「神奇移动」只在 3 条低频导航边上真正接线，而 App 里最常用的三次转场（清单→设备页、设备页→照片/遥控、照片网格→预览）**都不是导航边**，各用一套专用机制，其中两条的前进方向已被显式关闭或只有 2 帧窗口 —— 所有者看到的「不达预期」是架构的必然结果，不是参数没调好。

**并且回退语义本身是坏的**：导航边一旦命中 pending 就已被置为瞬时换页（`AlphaNavDisplay.kt:91-95,136`），此后 pending 在 200 ms 墙钟到期（`SceneTransition.kt:168-177`）被清掉 → 两侧已换页，**既无飞行也无滑动，是一次硬切**（见 §3.3 R7、问题 41）。规格 `docs/design/motion/README.md:147` 承诺的「飞不起来就滑动落位」在导航边上不成立。

### 1.2 三维评分

| 维度 | 分 | 依据（压缩） |
|---|---|---|
| **一致性** | **2 / 5** | 控件与排版高度一致（0 处 M3 控件、0 处 `.sp` / `TextStyle(`、0 处 `Color(0x`，见 §2.4；另有 7 处 M3 `Scaffold` 布局容器，非控件）；但入场有 4 条并行管线（§2.3 S-2）、pace 选择在 5 处各自实现且 `SceneTransition` 是唯一返回腿用 `Regular` 的（§2.3 S-4、Q16）、按压动效只覆盖 8 个可点组件中的 3 个（§2.5）、触感由 4 个文件各自选型且走参数透传（§2.5）、同一 `BackdropPause("help")` 在 5 个目的地各写一次、暂停点共 13 处 / 8 个散落字符串（§2.5）、**回退语义不一致**（导航边最坏是硬切，页内状态切换边靠 `snapListReturn` / `takeOver` 补回退，§3.3 R7）。 |
| **覆盖度** | **3 / 5** | 组件库本身覆盖完整且被真实采用（`CapsuleDialog` 39 处 / 17 文件，`InfoTag` 17 / 5，`GlassCheckbox` 13 / 3）；但状态组件几乎无人用（`StatusBadge` 生产仅 1 处、`StatusRow` 仅 1 个文件、`StatusLine` 仅 2 处）、声音反馈在 UI 层为 0（声音全在 `EventSoundPlayer` + 服务层）、`titleProgress` 是死 API（生产 0 处）、public `motionPress` 是死 API、`.dp` 裸值 644 处且样式守卫完全不检查、动效守卫对整个 `ui/components/motion/` 目录豁免（按目录前缀，以后新增文件自动豁免）。 |
| **可维护性** | **2 / 5** | 两套共享元素系统（`SceneTransition` 718 行 / `PhotoFlight` 247 行）门控、过期窗口、渲染宿主、回退行为全部不同；动效原语内部本身有**六种进度状态实现、三条「移除动画」判定、五套取消逻辑**（`MotionDurationScale` 读三次、缺省值三种，§2.3 S-9）；两份同名 `BackdropMotion.kt`（`components/motion/` 49 行 vs `theme/` 70 行，职责完全不同）；key 声明分散在 3 处、采集在 2 处；两套对话框模型（`GlassOverlayHost` vs `DialogHost`/`DialogQueue`）；12 处手工 Snackbar 挂载；`app` 与 `sharednew` 存在同名不同职责的 `DeviceDetailScreen`；**两个守卫都没有任何自动触发**（无 CI、无钩子、`AGENTS.md` 验证命令不含守卫，问题 49），且**动效守卫在豁免区外已有 2 处活跃命中**（问题 50）；**测试与生产接线不一致**（`SceneWiringComposeTest` 断言了生产已关闭的前进标题飞行）；3 个 key 函数中 2 个无测试。 |

### 1.3 与上一轮的关系

本轮**不重复**上一轮已修且已确认修好的条目。上一轮遗留且本轮仍可见的：`docs/todo.md` 67 / 70 / 71 / 72 / 79（P2）、65 / 73–77（P3）。本轮新发现的问题集中在**架构层**（并行体系、声明分散、测试与实现脱节），与上一轮的页面级缺陷不重叠。

---

## 2. 现状架构与接缝

### 2.1 分层与依赖方向

| 层 | 目录 | 内容 | 行数 |
|---|---|---|---|
| L0 令牌 | `sharednew/.../ui/theme/` | `Color` 344、`Glass` 219、`BackdropRibbons` 74、`BackdropMotion` 70、`Type` 66、`MotionTokens` 63、`Dimens` 57、`Theme` 55、`Contrast` 43、`WindowClass` 36 | 1027 |
| L1 动效原语 | `sharednew/.../ui/components/motion/` | `SceneTransition` 718、`AlphaOverlayMotion` 280、`PhotoFlight` 247、`BackdropFrameMetrics` 209、`BackdropClock` 200、`AlphaMotion` 189、`BackdropPerfPolicy` 117、`AlphaPageMotion` 68、`BackdropMotion` 49、`HostedPageMotion` 34 | 2111 |
| L2 玻璃组件 | `sharednew/.../ui/components/glass/` | 20 个文件（`GlassBackground` 222、`GlassTopBar` 632、`GlassOverlayHost` 541、`GlassOverlayFocus` 378、`GlassPopover` 374、`GlassSnackbar` 392、`CapsuleDialog` 362、`GlassSurface` 309、`CapsuleButton` 322、`GlassSelectionControls` 315、`BackdropGeometry` 273、`GlassStatus` 245、`StatusRow` 184、`GlassTextField` 169、`GlassSwitch` 159、`GlassBottomSheet` 151、`GlassSegmented` 139、`GlassIconButton` 120、`GlassProgress` 108、`GlassShutterButton` 104、`TopBarActions` 91、`InfoTag` 89、`GlassBackdrop` 42） | ≈5900 |
| L3 页面脚手架 | `sharednew/.../ui/components/page/` | `GlassPageScaffold` 86、`ScrollbarLazyColumn` 103、`AdaptiveContent` 40 | 229 |
| L4 共享页面族 | `sharednew/.../ui/{device,devicelist,remote,settings,help,logs,permissions,welcome,dialog}` | 页面与页内内容 | ≈1.6 万 |
| L5 app 胶水 | `app/src/main/java/com/saschl/cameragps/ui/` | `nav/AlphaNavDisplay` 250、`device/*`、`pairing/*`、`settings/*`、`about/*`、`HelpScreen` 369、`TroubleshootingScreen` 47、`PermissionBox` 250、`WelcomeScreen` 9 | 7371 |

**依赖方向单向、无反向依赖**（已核实：`sharednew` 生产代码 0 处 import `app`）。封装方向也正确：`GlassOverlayHost.kt:329` 的 `GlassOverlay` 与 `:369` 的 `OverlayPanel` 是 `internal`，`AlphaPageMotion.kt:52` 的 `MotionEnter` 是 `internal` —— `app` 模块只能走公开包装（`GlassMenu` / `GlassPopover` / `GlassBottomSheet` / `CapsuleDialog` / `GlassSnackbarHost`）。**分层本身不是割裂的来源；割裂来自同一层内部的平行实现。**

### 2.2 主题与上下文（无问题，记录事实）

- `theme/Theme.kt:29-46` `CameraGpsTheme` 只提供 `LocalAlphaColors`（:11）+ `LocalGlassRenderMode`（:17）+ `MaterialTheme(colorScheme, typography = AlphaMaterialTypography)`。
- `CameraGpsTheme` **不重置** `LocalMotionPolicy` / `LocalGlassBackdrop` / `LocalGlassOverlayHost` / `LocalSceneTransitionHost` → `WifiPhotoViewer.kt:336` 与 `WifiRemoteControlScreen.kt:420` 的嵌套 `CameraGpsTheme(darkTheme = true, glassRenderMode = LocalGlassRenderMode.current)` 不会切断动效/玻璃/场景上下文。**这一点是正确的。**
- 唯一的动效策略入口：`MainActivity.kt:94` `ProvideAlphaMotion(visible = activityState.isAtLeast(Lifecycle.State.STARTED), platformScale = 1f)`；唯一的背景时钟入口：`MainActivity.kt:97` `ProvideBackdropMotion(services.backdropClock)`；唯一的根背景：`MainActivity.kt:102` `GlassBackground(contentIsBackdropSource = false)`。
- `AlphaMotion.kt:40` `LocalMotionPolicy` 的默认值是 `MotionPolicy(reduced = true, visible = false)` —— **默认不动画**，只有 `ProvideAlphaMotion` 打开。这是好的失败模式。

### 2.3 九条接缝

#### S-1 两套互不相干的共享元素系统（本轮最重要的发现）

| | `SceneTransition`（标题 / 外壳） | `PhotoFlight`（照片） |
|---|---|---|
| 文件 | `components/motion/SceneTransition.kt`（718 行） | `components/motion/PhotoFlight.kt`（247 行） |
| 状态宿主 | `SceneTransitionHost`（`LocalSceneTransitionHost`，根 `GlassBackground` 持有） | `PhotoFlightState`（`WifiRemoteScreen.kt:856-865` 局部 `remember`） |
| 绘制宿主 | 根 `GlassBackground.kt:97` `SceneTransitionLayer(sceneHost)`（**只在 `parentScene == null` 时存在**） | `PhotoFlight.kt:180` `GlassOverlay(host, modal = false, scrim = Color.Transparent, replacementKey = state)`（**画在叠层里**） |
| 采集 API | `captureTitle(key, returning)` :135 / `captureShell(key, returning)` :137 | `requestOpen(source)` :105 / `requestReturn(captureId)` :110 |
| 待飞窗口 | **200 ms 墙钟**（`PendingWindowNanos` :708，`capture()` :155-179） | **2 帧**（`ExpirePendingRequest` :150-157，`repeat(2) { withFrameNanos {} }`） |
| 门控 | `allowed()` :181-183 = `animate() && scale() > 0f && clock?.playback?.value?.fpsCap != 0 && overlays.none { it.blocksScene }` | `PhotoFlightOverlay` :166-169 = `LocalMotionPolicy.current.animate && !host.hasOverlay` |
| 叠层判定范围 | `blocksScene`（`SceneTransition.kt:337`）= `host.hasOverlay \|\| (nested && host.entries.isNotEmpty())` —— 嵌套时**非模态叠层也算** | `host.hasOverlay`（`GlassOverlayHost.kt:65` = `entries.any { it.modal }`）—— **只算模态** |
| 回退 | 静默 `cancel()` → 由调用方的 `snap*` 标志决定是否跳过 `HostedPageEnter` | `pending = null` 在宽高比检查**之前**执行（`PhotoFlight.kt:116-129`）→ 宽高比不同则静默丢弃，**无回退动画** |
| pace 选择 | `start()` :254-291 `pace = if (returning) Pace.Medium else Pace.Long` | `FlightImage` :240-246 `if (flight.returning) spec(Pace.Medium, Leaving) else spec(Pace.Long)` —— **重复实现** |
| 背景相位锁 | `phaseLock = clock?.lockPhase()` | `clock?.lockPhase()`（:173-177） |
| 生命周期稳定性 | host 由 `rememberSceneTransitionHost()` :342-365 持有，`remember(scope, clock, window, size, density, direction, locale)`（locale 变会重建 host） | `remember(viewModel.visit, browser.browserGeneration, browser.dateKey, browser.pageRevision, windowSize, gridOptions.gridSize, savedFilter)` —— **网格尺寸 / 已存筛选 / 页修订 / 窗口尺寸任一变化都新建 state，正在飞的照片飞行被丢弃** |

**两套系统没有任何共享代码**：捕获协议、过期窗口、门控条件、渲染宿主、回退行为、pace 选择全部各自实现。这是「体系割裂」与「神奇移动不达预期」的最直接证据。

#### S-2 四条并行的「内容出现」管线

| 管线 | 实现 | 时长 / 曲线 | 生产使用 |
|---|---|---|---|
| ① 导航推进 / 弹出 | `AlphaNavDisplay.kt:145-162` `slideInHorizontally(spec(Pace.Long))` / `slideOutHorizontally(spec(Pace.Medium, Leaving))` | 280 / 200 ms 全宽滑动 | 根栈 + 设置子栈 + 帮助子栈的所有 push/pop |
| ② 页内入场 | `AlphaPageMotion.kt:52-68` `MotionEnter`（`internal`）+ `HostedPageMotion.kt:17-30` `HostedPageEnter` | **200 ms Medium 淡入 + 8 dp（或 12 dp）位移** | `HostedPageEnter` 8 处、`MotionEnter` ≈30 处 |
| ③ 场景交接 | `SceneTransition` 瞬时换页 + 标题/外壳飞行 | 前进 280 / 返回 200 ms | 3 条导航边 + 3 处外壳交接 |
| ④ 瞬时 | `AlphaNavDisplay.kt:52-58` `navigationMotion` 返回 `Instant`（栈替换 / 受限路由 / 父级转场中） | 0 | 欢迎→清单、离开相机页 |

**规格与实现的偏差（可证明）**：`docs/design/motion/README.md:147` 写「设备清单磁贴 → 设备页：进入按 **§4 标准滑动**」，而 §4（`README.md:34`）把「标准滑动」定义为「页面推进：新页 **280 ms 全宽滑入**、旧页静止」。实现是 `CameraDeviceManager.kt:532` / `:583` 的 `HostedPageEnter(settled && !snap*, shiftFromEnd = true, shiftY = 0.dp)` = **200 ms Medium 淡入 + 8 dp 横移**（`AlphaPageMotion.kt:52-68` + `MotionTokens.AnchorShift = 8.dp`），既不是 280 ms 也不是全宽。**规格用「§4 标准滑动」这个词掩盖了实际是另一条管线。**

#### S-3 key 声明分散在 3 处、采集在 2 处

| 职责 | 位置 | 数量 |
|---|---|---|
| key 派生（哪条边飞） | `MainActivity.kt:537-543` `appTitleSceneKey`（**private**）、`SettingsScreen.kt:216-220` `settingsTitleSceneKey`（**private**）、`HelpScreen.kt:207-211` `helpAboutEdge`（internal） | 3 处，2 处无测试 |
| 前进采集 | `SharedSettingsCard.kt:184-195`（**写在行组件的 `onClick` 里**）、`CameraDeviceManager.kt:516`、`DeviceDetailScreen.kt:194` / `:360`、`WifiConnectionOverlay.kt:203` | 5 处 |
| 返回采集 | `AlphaNavDisplay.kt:168-174` `captureNavigationTitleOnBack`（由 `MainActivity.kt:261`、`SettingsScreen.kt:62`、`HelpScreen.kt:120` 调用）、`CameraDeviceManager.kt:610`、`WifiConnectionOverlay.kt:203` | 5 处 |
| 目标端点登记 | 目的页的 `sceneKey` 参数 / `CompositionLocal`（`DeviceDetailTopBar.kt:52`、`SharedDeviceList.kt:152`、`SettingsSectionScreen.kt:31`、`AboutScreen.kt:92`、`TroubleshootingScreen.kt:33`） | 5 处 |
| 前进采集后是否保留 | `CameraDeviceManager.kt:518-525`（**采集后立刻 `cancel()`**） | 1 处特例 |

三处 key 派生互不知情；不匹配时**静默降级**为滑动（`AlphaNavDisplay.kt:86` 拿不到 key → `:94` `restricted` 为 false → `Push`/`Pop`；或 pending 200 ms 过期；或 `AlphaNavDisplay.kt:102-110` 的 `SideEffect` 主动 `cancel()`）。没有任何编译期或测试期检查能发现「这条边本该飞却没飞」。

#### S-4 pace 选择在 4 处各自实现

| 位置 | 前进 | 返回 |
|---|---|---|
| `SceneTransition.kt:269,286` | `Pace.Long` + `Regular` | `Pace.Medium` + **`Regular`** |
| `PhotoFlight.kt:240-246` | `Pace.Long` + `Regular` | `Pace.Medium` + `Leaving` |
| `AlphaNavDisplay.kt:145-162` | Push `spec(Pace.Long)` | Pop `spec(Pace.Medium, Leaving)` |
| `WifiPhotoViewer.kt:1255-1267`（详情抽屉，`animateFloatAsState`） | `Pace.Long` + `Regular` | `Pace.Medium` + `Leaving` |
| `AlphaOverlayMotion.kt:90-95` | Enter `if (tall) Pace.Long else Pace.Medium` | Exit `if (tall) Pace.Medium else Pace.Short`；Drag/Settle `Pace.Medium` |

**`SceneTransition` 是唯一在返回腿上用 `Regular` 而非 `Leaving` 的**（`:286` `scene.fraction.floatValue = MotionTokens.Regular.transform(time)`，pace 只决定时长），而 `SceneTransitionComposeTest.kt:146` `returnUsesRegularCurveAndTheSameLargeGlyphAtBothEnds` 把这个行为断言为期望。规格 `docs/design/motion/README.md:34` 的离场曲线是 `(0.4,0,1,1)`（`Leaving`）。**代码里没有任何注释说明返回腿为何不用 `Leaving`** —— 见 §6 Q16。

`MotionTokens.kt`（63 行）只有时长 / 曲线 / 三个位移量（`TextShift = 4.dp`、`AnchorShift = 8.dp`、`PanelShift = 12.dp`），**没有「转场规格」这一层** —— 哪条边用哪个 pace、是否飞行、是否瞬时全部硬编码在调用点。

#### S-5 两份同名 `BackdropMotion.kt`

- `components/motion/BackdropMotion.kt`（49 行）：`LocalBackdropClock` / `LocalBackdropPhase` / `ProvideBackdropMotion`（含 `clock.allow(BackdropClock.AnimatorScalePermission, allowed)`、`clock.runLoop(readScale)`）。
- `theme/BackdropMotion.kt`（70 行）：纯几何 / 相位数据 —— `RibbonMotion`、`OrbOrbit`、`internal object BackdropMotion { PeriodSeconds = 32, WaveTurns = 3, OrbTurns = 3, BreathTurns = 2, BendTurns = 1, GradientAxisTurns = 1 }`、`shoulderMotion` / `returnMotion` / `middleMotion`、`lightBackdropInkRing` / `darkBackdropInkRing`、`backdropOrbOrbits`。

同名、不同包、职责完全不同（一个是 CompositionLocal 与时钟驱动，一个是背景几何常量）。改名即可消除，但目前 grep `BackdropMotion` 会同时命中两者。

#### S-6 两套对话框模型

- **即时叠层**：`GlassOverlayHost.kt:61` `class GlassOverlayHost internal constructor()`，`entries` :62、`hasOverlay` :65、`pageFocus` :68、`modalEntries()` :74、`isCovered(entry)` :77；`GlassOverlay(...)` :329 带 `replacementKey: Any? = null`（:335）→ `overlayKey = replacementKey ?: OverlayKey(currentCompositeKeyHashCode, modal, tall)`（:342）。
- **队列模型**：`dialog/DialogHost.kt:34-47` `@Composable fun <T : Any> DialogHost(queue: DialogQueue<T>, canShow: Boolean = true, content: @Composable (dialog: T, dismiss: () -> Unit) -> Unit)` —— `if (!canShow) return; val request = queue.activeRequest ?: return; val overlayKey = DialogOverlayKey(queue, currentCompositeKeyHashCode); key(queue, request) { CompositionLocalProvider(LocalDialogOverlayKey provides overlayKey) { content(request.dialog) { queue.dismiss(request) } } }`；`dialog/DialogQueue.kt`（43 行）。生产唯一使用点：`app/.../ui/AssociatedDevicesList.kt:124` `DeviceInfoDialogHost`（:137 定义）。测试：`sharednew/src/commonTest/.../ui/dialog/DialogQueueTest.kt`、`DialogHostTest.kt`、`androidHostTest/.../MotionOverlayInterruptionTest.kt:229-231`。

`DialogHost` 的语义是「宿主隐藏时请求留队」（`canShow = false` 时不渲染但队列保留），与 `GlassOverlayHost` 的即时叠层是两套模型。`DialogHost` 的注释（:18-31）要求内容用 `CapsuleDialog`，即它在视觉上复用同一组件，但在**生命周期与焦点**上另起一套。

#### S-7 顶栏标题端点的隐式通道

`GlassPageScaffold`（86 行，两个重载 :35 / :50）**没有** `titleOnTextLayout` 参数，靠 `GlassTopBar.kt:212` 的默认值 `LocalTopBarTitleOnTextLayout.current` 传递。于是：

- `SharedSettingsScreen.kt:19-39` 签名带 `titleOnTextLayout`，内部 `CompositionLocalProvider(LocalTopBarTitleOnTextLayout provides titleOnTextLayout) { GlassPageScaffold(...) }`（:27）；
- `AboutScreen.kt:87` 与 `TroubleshootingScreen.kt:35` 各自再包一层 `CompositionLocalProvider(LocalTopBarTitleOnTextLayout provides endpoint?.onTextLayout)`。

三处各写一遍同一个 `CompositionLocalProvider`。`SceneTitleEndpoint.report()`（`SceneTransition.kt:442-461`）第一行是 `val result = layout ?: return`，而 `layout` 只由 `onTextLayout` 设置 —— **挂了 `sceneTitleEndpoint` 却忘了传 `onTextLayout` 的页面会静默永远拿不到锚点，且没有任何守卫或测试能发现**。本人核实 5 个登记点全部成对接线正确（`DeviceDetailTopBar.kt:65-66`、`SharedDeviceList.kt:286-287`、`SharedSettingsCard.kt:208-209`、`SettingsSectionScreen.kt:31-32` 经 `SharedSettingsScreen.kt:24,27`、`AboutScreen.kt:87,92`、`TroubleshootingScreen.kt:35,40`），所以这是**潜在**风险而非当前缺陷。

#### S-8 反馈管线各自为政

见 §2.5。

#### S-9 动效原语内部本身有六套进度实现、三条「移除动画」管线、五套取消

（本条由子代理 A 报告，本人已逐条复核。）

**六种进度状态实现，全在 `components/motion/` 内（守卫整体豁免）**

| # | 机制 | 证据 |
|---|---|---|
| 1 | `animateFloatAsState`（`rememberMotionFloat`） | `AlphaMotion.kt:151-154` |
| 2 | `Animatable` + `ReplacementHistory` | `AlphaMotion.kt:157-182` |
| 3 | `Animatable` + `infiniteRepeatable`（`ActivityClock.phase`） | `AlphaMotion.kt:42-65` |
| 4 | 手写 `mutableFloatStateOf` + `Target` 枚举 + `revision` 代计数 + `animate()` | `AlphaOverlayMotion.kt:40-49,82-105` |
| 5 | `withFrameNanos` 手写帧循环，手动算 elapsed / durationScale / easing | `SceneTransition.kt:108,270-290` |
| 6 | `remember(flight) { Animatable(0f) }` + `animateTo`，直接写在叠层里 | `PhotoFlight.kt:216,240-246` |

**「移除动画」判定有三条独立管线，`MotionDurationScale` 被读三次、缺省值三种**

- `ProvideAlphaMotion`（`AlphaMotion.kt:77`）→ `scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: platformScale`（`MainActivity.kt:94` 写死 `platformScale = 1f`）→ `reduced = scale <= 0f`。消费点：`AlphaMotion.kt:91,105,162`、`AlphaPageMotion.kt:38`、`PhotoFlight.kt:166`、`GlassOverlayHost.kt:344,448,455`。
- `SceneTransitionHost`（`SceneTransition.kt:345`）**再读一次** `MotionDurationScale`（缺省回退 `1f`），`:356` 叠加窗口焦点，`:181-182` 叠加 `fpsCap != 0` 与叠层闸门。
- `ProvideBackdropMotion`（`components/motion/BackdropMotion.kt:20`）**第三次读**，`:26-27` 转成 `clock.allow("animator_scale", …)`；循环内再判 `BackdropClock.kt:133-136,158-161`。

**取消逻辑五套**：`ReplacementHistory`（`AlphaMotion.kt:165`）、`OverlayMotion` 的 `revision++`（`AlphaOverlayMotion.kt:76-79,96,100-103`）、`SceneTransitionHost.cancel()`（文件内 13 处调用：`:157,186,200,205,219,231,236,243,248,279,287,360,362`，且 **app 层能直接调**：`SharedSettingsCard.kt:176`）、`PhotoFlightState.cancel()`（`PhotoFlight.kt:141-144` + 外部 `WifiRemoteScreen.kt:940,1023`）、`BackdropClock.updatePlayback`（`loopJob?.cancel(); stopCount++`，`BackdropClock.kt:120-123`）。

**重复常量**（同一语义写多遍，且都不在 `MotionTokens`）

- 边界容差 `0.5f`：`SceneTransition.kt:709`、`PhotoFlight.kt:74-75`。
- 纳秒换算：`SceneTransition.kt:705`、`BackdropClock.kt:190`、`BackdropFrameMetrics.kt:13`。
- fps 默认 20：`BackdropClock.kt:43,50`、`BackdropPerfPolicy.kt:6`、`DeviceHeroLayout.kt:282`（`?: 20`）。
- `PendingWindowNanos = 200_000_000L`（`SceneTransition.kt:708`）数值等于 `MotionTokens.MediumMs`。
- `PopoverExitShift = 4.dp` 与 `TextShift = 4.dp` 同值；`DialogAnchorDistance = 12.dp` 与 `PanelShift = 12.dp` 同值；`DialogShift = 10.dp` 与 `PanelShift = 12.dp` 同义（`AlphaOverlayMotion.kt:139-142`）。

**`motionPress` 三个重载服务三个调用点，且 public 版本是死 API**

`AlphaMotion.kt:116`（public，`pressed: Boolean`）、`AlphaMotion.kt:126`（internal，`InteractionSource`）、`AlphaOverlayMotion.kt:244`（internal，`MutableInteractionSource`）。三个调用点（`GlassSurface.kt:227`、`CapsuleButton.kt:277`、`GlassIconButton.kt:108`）传的都是 `MutableInteractionSource` → 按最具体重载规则解析到 `AlphaOverlayMotion.kt:244`（**推断**，未编译验证）。后果：`AlphaMotion.kt:126` 无调用者；**public 的 `motionPress(pressed: Boolean, enabled: Boolean)` 模块外 0 调用**，唯一调用者是同文件 `:129`。

**同一个令牌两种脉冲算法**：`MotionTokens.ActivityPeakScale` 在 `TransmissionDot.kt:29-30` 用三角波（`1f - abs(cycle * 2f - 1f)`），在 `WifiConnectionOverlay.kt:506-507` 用余弦（`(1 - cos(2π · cycle)) / 2f`）。

**`HostedPageMotion` 与 `AlphaPageMotion` 并存的原因只是 Kotlin `internal` 模块边界**

三个 `Hosted*` 都是单行转调（`HostedPageMotion.kt:13,29,34`）；`HostedPageEnter` 比 `MotionEnter` 多做的只有 RTL（`:24-27` 按 `LocalLayoutDirection` 取 ±`AnchorShift`）。app 模块对 `MotionEnter(` / `rememberCompositionSettled(` / `motionReplacement(` 的直接调用为 0，全部走 `Hosted*`。但 **sharednew 内部自己也有 1 处用 `HostedPageEnter`**（`WifiConnectionOverlay.kt:155`）→ 同模块两种入口并存。git：`AlphaPageMotion.kt` 首次提交 `2639eaa0`（2026-12-03），`HostedPageMotion.kt` 唯一提交 `88adedac`（同日）。

### 2.4 组件库覆盖度（控件层干净）

对 `sharednew/.../ui/` 与 `app/.../ui/` 全量 grep M3 / foundation 控件（`Button|OutlinedButton|TextButton|ElevatedButton|FilledTonalButton|IconButton|FloatingActionButton|Card|ElevatedCard|OutlinedCard|Surface|Switch|RadioButton|Checkbox|Slider|TextField|OutlinedTextField|LinearProgressIndicator|CircularProgressIndicator|AlertDialog|DropdownMenu|Menu|Popup|Dialog|ModalBottomSheet|TooltipBox|Snackbar|SnackbarHost|ListItem|TopAppBar|NavigationBar|TabRow|ScrollableTabRow|Badge|Chip|FilterChip|SuggestionChip|AssistChip|Divider|HorizontalDivider|VerticalDivider`）：

- **生产代码 0 处命中**。唯一命中是注释（`GlassSelectionControls.kt:185`、`GlassPopover.kt:203,280`、`GlassOverlayFocus.kt:26`）。
- `MaterialTheme.colorScheme` 全仓 0 处。
- `Color.White` / `Color(0x` 在 UI 目录 0 处。
- `ui/theme/` 之外 **0 处 `.sp`、0 处 `TextStyle(`、0 处 `AlphaTextStyles`**；`AlphaType.*` 247 次（Body 68、Caption 62、Label 56、Heading 26、Title 20、Tag 12、Mono 3）。
- `SharedTransitionLayout` / `sharedElement` / `sharedBounds` / `animateBounds` / `LookaheadScope` / `movableContent` 全仓 0 处（**没有第三套共享元素机制**）。

**结论：控件层没有割裂，组件库被真实采用。** 使用矩阵（生产引用数 / 引用文件数，已排除组件自身文件与 `components/motion/`）：

| 组件 | 引用 / 文件 | 组件 | 引用 / 文件 |
|---|---|---|---|
| `CapsuleDialog` | 39 / 17 | `StatusBadge` | 4 / 2（**生产仅 `permissions/SharedPermissionContent.kt:240`**） |
| `InfoTag` | 17 / 5 | `StatusRow` | 4 / 1（**仅 `device/DeviceHeroContent.kt:509,513,514`**） |
| `GlassCheckbox` | 13 / 3 | `StatusLine` | 5 / 3（生产 2 处：`remote/WifiConnectFallbackContent.kt:230`、`remote/BleShutterScreen.kt:293`） |
| `GlassSwitch` | 8 / 3 | `GlassShutterButton` | 4 / 2 |
| `GlassMenu` | 8 / 4 | `GlassPopover` | 4 / 2 |
| `ActivityIndicator` | 7 / 3（生产仅 `TransmissionDot.kt:23`、`remote/WifiConnectionOverlay.kt:487`） | `GlassBottomSheet` | 3 / 2 |
| `GlassTextField` | 6 / 3 | `GlassSegmented` | 3 / 1 |
| `GlassRadio` | 5 / 2 | `GlassProgress*` | 见下 |

`GlassProgressCircle` / `GlassProgressLinear` 实际使用广泛：`device/DeviceHeroContent.kt:377,379,629`、`remote/WifiRemoteParametersSheet.kt:433,438,1043`、`remote/WifiPhotoViewer.kt:1057,1926`、`remote/WifiConnectFallbackContent.kt:221`、`remote/WifiConnectionOverlay.kt:434,449,450`、`remote/WifiPhotoBrowser.kt:504,922,962,969`、`remote/WifiPhotoDates.kt:152`、`remote/WifiPhotoTopBar.kt:159`、`remote/WifiRemoteControlScreen.kt:627`、`components/glass/CapsuleButton.kt:296`、`app/.../ui/about/LicensesScreen.kt:154`、`app/.../ui/pairing/PairingDialog.kt:189,192`。

**顶栏（对「五个顶栏落点」假设的事实修正）**：`GlassTopBar`（`GlassTopBar.kt:201`，另有 `rememberTopBarCollapsed` :84 / :88）是**唯一实现**；`DeviceDetailTopBar.kt:41`、`RemoteLiveTopBar.kt:40`、`WifiPhotoBrowserTopBar.kt:82` 是三个薄包装（都调 `GlassTopBar`）；`TopBarActions.kt:42` 是 actions 助手。`GlassTopBar` 调用点：`SharedDevicesScreen.kt:31`、`DeviceDetailTopBar.kt:56`、`RemoteLiveTopBar.kt:56`、`BleShutterScreen.kt:185`、`RemoteControlChooserScreen.kt:75`、`WifiPhotoTopBar.kt:118`、`WifiRemoteScreen.kt:1141`、`WifiRemoteControlScreen.kt:433,504,790`、`GlassPageScaffold.kt:66`。**三个包装里只有 `DeviceDetailTopBar` 登记场景端点**（:65-67）。

### 2.5 动效反馈覆盖

**按压（`motionPress`）—— 8 个可点组件只覆盖 3 个**

`motionPress` 有三个定义：`AlphaMotion.kt:115-123`（`fun Modifier.motionPress(pressed: Boolean, enabled: Boolean)`）、`AlphaMotion.kt:125-130`（`internal fun Modifier.motionPress(interaction: InteractionSource, enabled: Boolean)`）、`AlphaOverlayMotion.kt:243-248`（`internal fun Modifier.motionPress(interaction: MutableInteractionSource, enabled: Boolean)`，带 `OverlayPressLayerNode` 的 `traverseAncestors(OverlayPressAnchorKey)` 交接逻辑 :256-277）。

| 已接 | 未接 |
|---|---|
| `GlassSurface.kt:227`（`.motionPress(interaction, enabled && onClick != null)`） | `GlassSwitch`（3 处 clickable/toggleable） |
| `CapsuleButton.kt:277`（`.motionPress(interaction, clickable)`） | `GlassSelectionControls`（16 处，radio / checkbox） |
| `GlassIconButton.kt:108`（`.motionPress(interaction, enabled)`） | `GlassSegmented`（6 处） |
| | `GlassShutterButton`（8 处 clickable；自带 `collectIsPressedAsState` :77 与 `shutterButtonClickable(enabled, pressing)` :58，**但未走 `motionPress`**） |
| | `InfoTag`（1 处） |

**触感 —— 无共享抽象**

4 个文件各自调 `LocalHapticFeedback`，3 种 `HapticFeedbackType` 由各屏自选：

| 文件 | 类型 | 门控参数 |
|---|---|---|
| `remote/WifiRemoteParametersSheet.kt:478,522,777` | `TextHandleMove`（拨盘 / 参数刻度） | `hapticsEnabled` :471,521,776 |
| `remote/BleShutterScreen.kt:129,223` | `LongPress`（快门） | `hapticsEnabled` :112 |
| `remote/WifiPhotoBrowser.kt:252,357` | `LongPress`（长按） | `hapticsEnabled: Boolean = true` :186，`:250` 用 `rememberUpdatedState` |
| `remote/WifiRemoteControlScreen.kt:661,719,733,746` | `LongPress` | `hapticsEnabled` :166,348,390,479,488,549,558,654 |

`hapticsEnabled` 被当作**普通参数逐层透传**（`WifiRemoteScreen.kt:789,1045`、`WifiRemoteControlScreen.kt` 上述多处、`BleShutterScreen.kt:112`、`WifiPhotoBrowser.kt:186`、`WifiRemoteParametersSheet.kt:471`），app 胶水层读取 `PreferencesManager.isHapticsEnabled(context)` 于 `app/.../ui/device/AndroidWifiRemoteScreen.kt:73`、`AndroidBleShutterScreen.kt:58`、`AndroidWifiRemoteControlScreen.kt:54`；设置开关 `HapticsRow()` 在 `app/.../ui/settings/AppControlsRows.kt:55`（键 `KEY_HAPTICS_ENABLED` :20）。**没有 `LocalHaptics` 或统一 `Feedback` 入口。**

**声音 —— 完全在 UI 之外**

只有 `app/src/main/java/com/saschl/cameragps/service/EventSoundPlayer.kt`（`internal class EventSoundPlayer`，:33 读 `PreferencesManager.isTransmissionEventSoundsEnabled(context)`），由 `app/src/main/java/com/saschl/cameragps/service/LocationSenderService.kt:163,209,295,299,319,323` 调 `eventSoundPlayer.play(TransmissionSoundEvent.CAMERA_CONNECTED / CAMERA_DISCONNECTED / LOCATION_ACQUIRED / LOCATION_INVALID)`。偏好键 `app/.../utils/PreferencesManager.kt:175,179`，设置 UI `app/.../ui/settings/EventSoundsSettingsCard.kt:39,50,76` + `EventSoundsScreen.kt:9,14`。**UI 层没有任何声音反馈**（快门、下载完成、错误都没有）。与 `docs/todo.md` 65 同源。

**Snackbar —— 组件统一，挂载手工**

`GlassSnackbarHost(...)` 生产调用点 12 处：`help/TroubleshootingGuideScreen.kt:248`、`device/DeviceDetailScreen.kt:279`（`above = entriesTop, gap = TOOL_NOTICE_GAP`）、`remote/WifiPhotoViewer.kt:1654`（`above = rowTop, gap = 8.dp`）、`remote/WifiPhotoBrowser.kt:506`、`remote/WifiRemoteScreen.kt:1069`（`if (LocalGlassOverlayHost.current?.hasOverlay != true)`）、`remote/WifiRemoteControlScreen.kt:382`（同）、`logs/SharedLogViewerScreen.kt:150`、`app/.../ui/HelpScreen.kt:245`、`app/.../ui/about/PrivacyScreen.kt:53`、`app/.../ui/about/AboutScreen.kt:95`、`app/.../ui/settings/BatteryOptimizationCard.kt:45`、`app/.../ui/settings/SettingsScreen.kt:139`。`rememberGlassSnackbarHostState` 在同样 12 个文件各出现 2 次。**每页都要自己 `remember` state + 自己放 host + 自己算 `above` / `gap`；`GlassPageScaffold` 不提供统一挂载点。**

**背景暂停 —— reason 字符串重复，且有两条互不相干的暂停路径**

路径 ① `BackdropPause(reason)` 生产 12 处：`WifiPhotoViewer.kt:310`("viewer")、`BleShutterScreen.kt:119`("ble_shutter")、`WifiRemoteScreen.kt:960`("photo_browser"，条件式)、`WifiRemoteControlScreen.kt:402`("live_view")、`SharedLogViewerScreen.kt:112`("logs")、`app/.../ui/TroubleshootingScreen.kt:29`("troubleshooting")、`app/.../ui/HelpScreen.kt:139,168,180,185,190`("help"，**5 个子目的地各写一次**）。`HelpScreen.kt:151-165` 的 About 目的地刻意不暂停（:112 注释「the short About page keeps it moving」）。

路径 ② `GlassOverlayHost.kt:289` `internal data class OverlayPauseTicket(val clock: BackdropClock, val reason: String)`，`:345-349` 读 `LocalOverlayBackdropPauseReason.current` 生成 ticket，`:262-266` `syncPause`；唯一 provider 是 `WifiRemoteParametersSheet.kt:886` `CompositionLocalProvider(LocalOverlayBackdropPauseReason provides "more_settings")`（import 在 `:168`）。

→ **暂停点共 13 处 / 8 个 reason**，全部是散落的字符串字面量，**没有枚举、没有编译期校验**；改一个 reason 名字不会有任何提示。`clock.lockPhase()` 只有 3 个调用点（`SceneTransition.kt:267`、`PhotoFlight.kt:175`、`AlphaNavDisplay.kt:242`）。

**场景层 settle —— 只有 4 处**

`sceneBodySettle` 仅 `app/.../ui/about/AboutScreen.kt:94`、`app/.../ui/TroubleshootingScreen.kt:42`、`app/.../ui/settings/SettingsSectionScreen.kt:35`；`sceneSubtitleSettle` 仅 `device/DeviceDetailTopBar.kt:67`；**`titleProgress`（`SceneTransition.kt:601-606`）生产 0 处（死 API）**。

### 2.6 令牌分层与裸值泄漏

**颜色（`theme/Color.kt` 344 行）**

`data class AlphaColors`（:20-136）有**约 60 个构造字段**：完整 M3 角色 + 状态（`success` / `successContainer` / `onSuccessContainer` / `warning` / `warningText` / `warningIcon` / `warningContainer` / `onWarningContainer` / `accentTeal` / `bluetoothBlue`）+ 文字（`textMuted` / `onPhoto` / `onPhotoSecondary` / `onPhotoMuted` / `onPhotoWarning` / `onPhotoDanger`）+ 背景/照片（`scrim` / `viewerSheet` / `viewerBackground` / `orbs` / `thumbnailFrame` / `thumbnailBadgeScrim` / `thumbnailBadgeStroke` / `ribbons` / `inkRing` / `orbOrbits`）。`Color.kt:339-341` 另有 `HistogramRed/Green/Blue`（数据编码用）。

**AGENTS.md 的「8 个颜色角色」只是派生 getter**（:126-135）：`textPrimary get() = onSurface`、`textSecondary get() = onSurfaceVariant`、`accent get() = primary`、`danger get() = error`；`success` / `warningText` / `warningIcon` / `textMuted` / `onPhoto` 是构造字段。**令牌层本身暴露整套 M3，8 角色靠约定而非机制守住。**

实测读取分布（`grep -rhoE '(AlphaTheme\.colors|colors)\.[a-zA-Z]+'`，UI 两目录）：角色内 332 次（`textSecondary` 86、`textPrimary` 60、`onPhoto` 40、`accent` 31、`textMuted` 27、`onPhotoMuted` 22、`danger` 20、`onPhotoSecondary` 18、`success` 10、`warningText` 9、`onPhotoWarning` 6、`warningIcon` 3、`onPhotoDanger` 3）；**角色外 80 次（约 19%）**：`isDark` 25、`error` 6、`onSurface` 5、`background` 5、`scrim` 4、`primaryContainer` 4、`primary` 4、`thumbnailFrame` 3、`onPrimaryContainer` 3、`viewerSheet` 2、`thumbnailBadgeStroke` 2、`ribbons` 2、`orbs` 2、`orbOrbits` 2、`onPrimary` 2、`onErrorContainer` 2、`inkRing` 2、`viewerBackground` 1、`onError` 1、`errorContainer` 1、`bluetoothBlue` 1、`accentTeal` 1。

**同一颜色有两种拼写并在生产代码里混用**：`danger`(20) vs `error`(6)、`accent`(31) vs `primary`(4)、`textPrimary`(60) vs `onSurface`(5) —— 基于 grep 的「8 角色」审计无法区分角色用法与 M3 泄漏。

**尺寸（`theme/Dimens.kt` 57 行）**

`AlphaShapes`（card 28dp、row 24dp、inset 18dp、dialog 28dp、popover 24dp、sheet 顶角 28dp、tag 4dp、capsule = `CircleShape`）与 `AlphaDimens`（`screenMargin` 16、`cardPadding` 20、`cardGap` 12、`rowMinHeight` 72、`minTouchTarget` 48、`minDenseTouchTarget` 40、`dialogWidth` 318、`dialogPadding` 24、`dialogButtonGap` 10、`buttonHeight` 48、`primaryButtonHeight` 56、`heroButtonHeight` 68、`iconSize` 24、`deviceStatusPaddingHorizontal` 12、`deviceStatusPaddingVertical` 10、`deviceMetricPadding` 10、`deviceMetricsInlineWithActionMinWidth` 340、`deviceMetricsInlineMinWidth` 304）。

使用分布：`screenMargin` 33、`minTouchTarget` 22、`cardGap` 11、`minDenseTouchTarget` 6、`dialogButtonGap` 3、`cardPadding` 3、`rowMinHeight` 2、`iconSize` 2、`dialogWidth` 2、`buttonHeight` 2、`primaryButtonHeight` 1、`heroButtonHeight` 1、`dialogPadding` 1、`device*` 各 1。**18 个令牌里 7 个 ≤2 次引用；没有间距刻度令牌。**

**裸 `.dp` 共 644 处**（UI 两目录，排除 `ui/theme/`）。值分布：`8.dp` 111、`12.dp` 63、`4.dp` 61、`16.dp` 57、`0.dp` 44、`6.dp` 38、`10.dp` 35、`20.dp` 32、`2.dp` 27、`48.dp` 25、`24.dp` 24、`28.dp` 17、`1.dp` 15、`3.dp` 12、`32.dp` 12、`40.dp` 11、`560.dp` 10、`14.dp` 10、`22.dp` 9、`1.5.dp` 8、`7.dp` 7、`18.dp` 7、`64.dp` 6、`320.dp` 6、`480.dp` 5、`56.dp` 4、`360.dp` 4。文件 Top：`WifiPhotoViewer.kt` 95、`WifiRemoteParametersSheet.kt` 39、`WifiPhotoBrowser.kt` 34、`WifiRemoteControlScreen.kt` 24、`CapsuleButton.kt` 24、`SharedDeviceList.kt` 23、`GlassTopBar.kt` 23、`DeviceHeroContent.kt` 22、`GlassStatus.kt` 20、`SharedWelcomeScreen.kt` 19、`GlassSelectionControls.kt` 19、`WifiConnectionOverlay.kt` 18。**样式守卫完全不管 `.dp`，这是最大的未受守令牌泄漏**（与 `docs/todo.md` 74 同源）。

**玻璃（`theme/Glass.kt` 219 行）**：`enum class GlassLevel { Card, Float, Modal, Viewer }`（:19）；`GlassTokens`（:67）四档 × 明暗，`blurRadius` 依次 20 / 28 / 32（明暗各一组）与 Viewer 24（:73,84,95,106,117,128,139）；按 `dark` 解析（:150-155）；`object GlassTints`（:169）、`object GlassControlColors`（:191）。这一层是干净的。

### 2.7 守卫：守住什么、漏掉什么

**硬数据（本人运行）**

- `bash scripts/ui_style_guard.sh` → `ok ui-style: 扫描了 142 个文件；0 个基线文件共 0 处待迁移，无新增违规`（退出 0）。
- `bash scripts/ui_motion_guard.sh --strict` → `ok ui-motion: 扫描了 141 个文件；0 个基线文件共 0 处待迁移，无新增违规；隐式 spring 0 处`（退出 0）。
- 基线 `docs/ui-style-guard-baseline.txt` 现为空（0 行条目）。

**`scripts/ui_style_guard.sh:28-38`**：扫 `sharednew/.../ui/` 与 `app/.../ui/` 全量 + 其它生产目录中含 `@Composable` 的文件；豁免 `ui/theme/`；`PATTERN='fontSize[[:space:]]*=|MaterialTheme\.typography|Color\.White|Color\(0x'` —— **只有 4 类**。

**`scripts/ui_motion_guard.sh:21-23,188`**：违规集合 = `SPEC_CALLS = {tween, spring, CubicBezierEasing, keyframes, snap}`（须是调用）、`LAYOUT_MOTION = {animateContentSize, expandVertically, shrinkVertically}`（裸名）、`ANIMATE_AS_STATE = animate\w+AsState` 且省略 `animationSpec`；**豁免 `ui/theme/MotionTokens.kt` 与整个 `ui/components/motion/` 目录**（:188）。

**漏掉的（本人核实）**

1. `ui_motion_guard` 不检查 `fadeIn()` / `fadeOut()` / `slideIn*` / `scaleIn*` / `expandIn*` 的默认 spring、`AnimatedVisibility` / `AnimatedContent` / `Crossfade` 的默认 `transitionSpec`、`rememberInfiniteTransition().animateFloat` / `animateValue`、`Animatable.animateTo`、挂起 `animate(...)`、`withFrameNanos` 手写帧循环。
2. `ui_style_guard` 不检查 `.dp`、不检查 `AlphaDimens` 以外的一切尺寸、不检查颜色角色别名（`error` vs `danger`）、不检查 M3 控件；正则 `Color\(0x` 在 `(` 与 `0x` 之间**不允许空白**，且不认 `Color.Black` / `Color(r,g,b,a)` / `parseColor` / `colorResource(` / `letterSpacing` / `lineHeight` / `.sp`。
3. **动效原语目录整体豁免**（`scripts/ui_motion_guard.sh:188-189`）→ 守卫无法发现原语自身的回归（例如 `AlphaOverlayMotion.kt:96` 直接调 `androidx.compose.animation.core.animate`、`PhotoFlight.kt:244` 直接调 `Animatable.animateTo`、`SceneTransition.kt:270` 手写 `withFrameNanos` 帧循环 —— 三者都在豁免区内）。豁免按**目录前缀**匹配，以后放进该目录的任何新文件自动豁免。
4. **`app/src/debug/java/com/saschl/cameragps/ui/preview/GlassComponentsPreview.kt` 含 `@Composable` 但不在任何 `SOURCE_DIRS`**（`ui_motion_guard.sh:12-16`；`ui_style_guard.sh:32-36`）→ 两个守卫都不扫。
5. **两个守卫都没有自动触发**：`.github/` 为空（无 workflow）、`.git/hooks` 无非 sample 钩子、`core.hooksPath` 未设置、`scripts/` 内其它脚本不调用它们；只在文档里被提到（`AGENTS.md:46,53`、`docs/design/motion/README.md:123`、`docs/design/ui-v4/README.md:124`、`ui-v5/README.md:238`、`wifi-entry/README.md:99`），而 `AGENTS.md` 的验证命令（4 个 gradle 任务）**不含守卫**。→ **守卫是「文档级」约束，靠人记得跑。**

**当前命中情况（本人核实，已修正上一版判断）**：豁免区**之外**的生产代码确有 2 处命中守卫盲区：

- `sharednew/.../ui/remote/WifiPhotoBrowser.kt:277,279` 用 `withFrameNanos` 手写帧循环，`:280` 内联硬编码帧长 `16_666_667f`（范围选择自动滚动），另 `:275` `56.dp` / `:276` `8.dp` 内联几何。
- `sharednew/.../ui/remote/WifiPhotoViewer.kt:19` 导入 `androidx.compose.animation.core.animate`，`:935-939` 页面代码直接调 `animate(0f, 1f, animationSpec = MotionTokens.spec(Pace.Medium))` 并自管中途归零（`:941-943`）—— 与 `docs/design/motion/README.md:45`「页面代码不得自己调用」相悖，守卫无规则。

另有 `GlassSnackbar.kt:281` `AnimatedContent(`（`:283-288` 现状用 token，但删掉 `transitionSpec` 就回落默认曲线而守卫看不到）、`AlphaNavDisplay.kt:145-162` 的 `slideInHorizontally` / `slideOutHorizontally`（同样不受守卫）。→ **动效守卫的漏洞不只是潜在的：已有 2 处活跃命中，且都在豁免区之外。**（`docs/todo.md` 79 已列「独立增强样式和动效守卫并补误报反例」。）

**M3 `Scaffold(` 生产 7 处**（我的「0 处 M3 控件」需加此脚注：`Scaffold` 是布局容器而非控件）：`SharedWelcomeScreen.kt:121`、`SharedDevicesScreen.kt:26`、`BleShutterScreen.kt:182`、`RemoteControlChooserScreen.kt:72`、`WifiRemoteScreen.kt:1032`、`WifiRemoteControlScreen.kt:787`、`GlassTopBar.kt:147`。

### 2.8 测试与规格文档的一致性

| 项 | 状态 |
|---|---|
| `SceneWiringComposeTest.kt:75` `cameraTilePaintHandsOffToTheRealTopBarAndBack` | **断言了生产已关闭的前进标题飞行**。测试 harness 的 `onOpenDetails`（:281-285）是 `host.captureTitle(CameraKey); detail = true`，**没有**生产 `CameraDeviceManager.kt:518-525` 的 `if (captured) titleHost?.cancel()`。测试自己的注释（:239-241）承认：「Production enters the device page with the standard slide (CameraDeviceManager primes the return leg only); these tests keep covering the flight itself.」 |
| `SceneTransitionComposeTest.kt:251` `zeroFrameCapSkipsTheSceneAndTwelveAllowsOneObject` | 把「背景 0 档 → 场景飞行消失」断言为**期望行为**（与 `README.md:114,146` 一致）。是所有者已定决定，见 §6。 |
| `app/src/test/.../ui/HelpNavigationEdgeTest.kt` | 覆盖 `helpAboutEdge`（11 个断言，双向 + 只匹配 FAQ）。**唯一有测试的 key 函数。** |
| `appTitleSceneKey`（`MainActivity.kt:537-543`，private） | **无测试。** |
| `settingsTitleSceneKey`（`SettingsScreen.kt:216-220`，private） | **无测试。** |
| 「带主题的排障深链保持瞬时」（`README.md:52`、`:147`） | **无测试，且与代码不符**（见 §3.2 E10）。 |
| `app/src/test/.../ui/nav/NavigationMotionTest.kt` | 只测纯函数 `navigationMotion`（4 个用例）。`AlphaNavDisplay.kt:86-99` 的 `matchingPending` / `matchingActive` / `keepPendingTitle` 逻辑无单元测试。 |
| `app/src/androidTest/.../ui/nav/AlphaNavDisplayTest.kt:331` `matchedTitleSnapsTheStackAndOwnsTheLockUntilItLands` | 用合成路由对覆盖 Title 交接（:356-364）。**没有 Shell 交接的导航级测试**（`AlphaNavDisplay.kt:91-92` 只认 `SceneKind.Title`）。 |
| `README.md:132` | 规格自述：「跨页标题飞行、外壳接管、顶栏岛式与设备页重排的帧耗时和观感**未经真机确认**（API 35 x86_64 模拟器只能证明链路可运行）」。 |

### 2.9 app 与 sharednew 的近名文件

| app | sharednew | 关系 |
|---|---|---|
| `app/.../ui/settings/SettingsCard.kt`（14 行） | `settings/SharedSettingsCard.kt` | **薄别名**：`internal fun SettingsCard(title, modifier, content) = SharedSettingsCard(...)`，注释自述「Thin Android alias – delegates directly to the shared KMP implementation.」→ 无害但属噪音 |
| `app/.../ui/device/DeviceDetailScreen.kt`（363 行） | `device/DeviceDetailScreen.kt`（459 行） | **同名不同职责**：app 侧直接 import `android.Manifest` / `BluetoothAdapter` / `CompanionDeviceManager` / `BroadcastReceiver` / `ContextCompat` / `Lifecycle` 等平台 API，并 import sharednew 的 `DeviceDetailContent` / `DeviceDetailTopBar` / `DeviceDialogs` / `RemoteControlChooserScreen` / `ToolHandoffPage` / `HostedPageEnter` / `LocalSceneTransitionHost` —— 是平台胶水 + 编排层；sharednew 侧是纯 UI。**容易误读。** |
| `app/.../ui/device/DevicesScreen.kt`（237） | `device/SharedDevicesScreen.kt` | 胶水 vs 纯 UI |
| `app/.../ui/WelcomeScreen.kt`（9） | `welcome/SharedWelcomeScreen.kt` | 胶水 vs 纯 UI |
| `app/.../ui/settings/SettingsScreen.kt`（235） | `settings/SharedSettingsScreen.kt` | 胶水（含 `settingsTitleSceneKey`）vs 纯 UI |
| `app/.../ui/TroubleshootingScreen.kt`（47） | `help/TroubleshootingGuideScreen.kt` | app 侧内含 `TroubleshootingGuideContent` |
| `app/.../ui/PermissionBox.kt`（250） | `permissions/SharedPermissionContent.kt` | 胶水 vs 纯 UI |
| `app/.../ui/HelpScreen.kt`（369） | —— | 无 sharednew 对应 |

app UI 共 7371 行；最大：`CameraDeviceManager.kt` 747、`PairingAttempt.kt` 379、`PairingManager.kt` 377、`HelpScreen.kt` 369、`device/DeviceDetailScreen.kt` 363、`ScanForDevicesMenu.kt` 359、`PairingDialog.kt` 306、`DevicePairingRequests.kt` 254、`PermissionBox.kt` 250、`nav/AlphaNavDisplay.kt` 250。

**前缀语义**：`Alpha*` = 品牌级抽象（`AlphaColors` / `AlphaType` / `AlphaShapes` / `AlphaDimens` / `AlphaMotion` / `AlphaPageMotion` / `AlphaOverlayMotion` / `AlphaNavDisplay` / `AlphaBackdrop`）；`Glass*` = 玻璃材质组件；`Shared*` = 跨平台共享页面/内容（仅 sharednew）；`Wifi*` = 遥控与照片传输业务。**`Alpha*` 与 `Glass*` 的边界模糊**：`AlphaMotion` / `AlphaPageMotion` / `AlphaOverlayMotion` 在 `components/motion/` 而 `MotionTokens` 在 `theme/`；`AlphaOverlayMotion` 与 `GlassOverlayHost` 耦合（`OverlayPressAnchorNode` traverse 到 `GlassOverlay` 的锚点）。**`Shared*` 前缀在 app 侧被 `SettingsCard` 这类别名打破。**

### 2.10 页面族一致性（子代理 E 报告，本人复核）

**先记做得对的（这几条守住了 AGENTS.md 的既有决定，不算缺陷）**

1. **业务时序没有被动画拖延**：所有离页 / 断开 / 取消 / 释放都在回调内同步提交 —— 根页 Back `disconnectAllOnExit` 后立即 `finishAndRemoveTask()`（`MainActivity.kt:256-271`）；设备页关闭 `endVisit(); abandonPhotoTransfer(); onClose()`（`app/.../ui/device/DeviceDetailScreen.kt:109-113`）；连接 / 断开 / 取消在点击回调里同步写入（`DeviceDetailViewModel.kt:162-164,205-207,272-276,316-326`，其中 `:205-207` 先同步清状态、`:210-214` 再异步发取消，顺序正确）；工具返回三条路径都同步 `onClose`（`WifiConnectionOverlay.kt:192-206`）；蓝牙快门离页同步释放 + `onDispose` 兜底（`BleShutterScreen.kt:143-158`）。**唯二「等动画」的点只影响焦点与缩放**：预览抽屉还焦等退场走完（`WifiPhotoViewer.kt:1270-1282`）、程序缩放收尾（`:926-940`）。业务层的 Wi-Fi 关闭 3 s 超时是关闭 Wi-Fi 的上限，不阻塞 UI 退出（`AppExitCoordinator.kt:16-26`、`DeviceDisconnectCoordinator.kt:19-37`）。
2. **`BackdropPause` 与规格 §7.3 的三张清单逐条一致**：未发现「规格说停而代码不停」或反向。运行清单（欢迎 / 权限说明 / 设备清单 / 配对与连接过程 / 遥控模式选择 / 关于 / 设备详情）均无 `BackdropPause`；进入即停清单（日期列表与网格 / 蓝牙快门 / 运行日志 / FAQ / 排障 / 许可证与隐私）均有；媒体背后停钟（单张预览 `:310` / 实时取景 `:402` / 更多设置抽屉走叠层票据）均有。
3. **照片族符合规格 §6**：飞行 280 / 200 ms（`PhotoFlight.kt:240-246`）；缩略图→清晰预览叠图 120 ms 且**只动 alpha**（`WifiPhotoViewer.kt:1101-1145` + `AlphaMotion.kt:174-180`，飞行落位前不开始叠图、翻页中与未停稳时不叠）；详情抽屉 280 / 200 ms **只动遮罩 alpha 与面板图层位移**（`WifiPhotoViewer.kt:1256-1267,1324-1347`，面板内容不淡入且把 `LocalGlassBackdrop` 置 null）；实时取景帧每帧直接 `Image(bitmap)` 无过渡（`WifiRemoteControlScreen.kt:584-596`）；**照片网格永不作取样源**（`WifiRemoteScreen.kt:959` + `GlassBackdrop.kt:11-20`），设备页机身图也被显式排除（`app/.../ui/device/DeviceDetailScreen.kt:199`）。
4. **状态色全部瞬时**（未见任何颜色动画）；危险操作可用性无违规（`enabled` 直接取状态）；实时取景帧 / 布局断点 / 滚动中的列表均无违规（`DeviceHeroLayout.kt:126-186,277-349` 布局即时提交仅绘制层补偿且滚动中禁用；`WifiPhotoBrowser.kt:888-906,224-230` 滚动中不淡入、滚动即取消飞行）。
5. **设备页族五层职责切分清楚**：`DevicePagePresentation.kt`（319 行，纯状态→展示映射，无 Compose）/ `DeviceHeroLayout.kt`（349 行，纯布局 + 绘制层重排补偿，无业务）/ `DeviceHeroContent.kt`（662 行，无状态展示件）/ `sharednew/.../device/DeviceDetailScreen.kt`（459 行，共享内容）/ `app/.../device/DeviceDetailScreen.kt`（363 行，Android 宿主）。弱点是两个同名 `DeviceDetailScreen.kt`（见 §2.9）与一份死代码（问题 61）。

**同一交互在不同页面反馈不同 —— 12 组（每组两侧都有证据，问题 58）**

| # | 交互 | 呈现 A | 呈现 B（及更多） |
|---|---|---|---|
| 1 | Wi-Fi 连接失败 | 全屏连接卡：danger 图标 + 标题 danger 色 + 动作胶囊（`WifiConnectionOverlay.kt:392-470,516-611`） | 页内 `GlassWarningCard(Error)` + Tonal 动作（`WifiConnectFallbackContent.kt:122-145`） |
| 2 | 蓝牙侧失败 | 设备页结果卡内 Caption + 修复说明（`DeviceHeroContent.kt:268-303`） | `GlassWarningCard(Error)` + 重试 + 指南（`BleShutterScreen.kt:230-250`）／纯 danger 文字（`PairingDialog.kt:222-234`）／`CapsuleDialog` + danger 图标（`CameraDeviceManager.kt:681-727`） |
| 3 | 权限被拒后的入口 | 权限页两个 Secondary 胶囊（`SharedPermissionContent.kt:122-142`） | Snackbar +「授予」（`WifiEntry.kt:181-190`）／默认 Primary 胶囊（`WifiConnectionOverlay.kt:516-611`）／警示卡内 Tonal（`WifiConnectFallbackContent.kt:122-145`） |
| 4 | 「成功」的词汇（7 种） | `StatusBadge(Success)` + 对勾（`SharedPermissionContent.kt:233-250`） | `StatusLine(Success)`（`BleShutterScreen.kt:272-300`、`WifiConnectFallbackContent.kt:209-239`）／StepRing 全完成 + 对勾（`WifiConnectionOverlay.kt:431-470`）／标题文字 + 信号环（`DeviceHeroContent.kt:236-259,355-390`）／`StatusDot` + success 文字（`SharedDeviceList.kt:314-334`）／success 色文字（`PairingDialog.kt:204-212`） |
| 5 | 「进行中」指示器（5 种） | 设备页图标槽转圈 + 入口胶囊 loading（`DeviceHeroContent.kt:383-386`、`DeviceDetailScreen.kt:376-397`） | 日期列表居中大转圈（`WifiPhotoDates.kt:151-157`）／网格顶部线性进度条 + 格子转圈（`WifiPhotoBrowser.kt:502-505,916`）／许可证转圈 + Caption（`LicensesScreen.kt:153-160`）／取景等待首帧小转圈 + `InfoTag`（`WifiRemoteControlScreen.kt:598-649`） |
| 6 | 危险确认的 `destructive` | 清除多选 `destructive = true`（`WifiRemoteScreen.kt:962-974`）；移除 / 断开 `destructive = true`（`DeviceInfoDialogs.kt:232-261`） | **切换相机未标**（`WifiRemoteControlScreen.kt:302-313`）；**开始录像无确认且按钮恒为 Danger 角色**（`:715-729`） |
| 7 | 展开一段说明 | FAQ 自绘 `drawWithContent` 位移 + alpha（`SharedFaqRow.kt:58-68`） | 电池优化卡 `MotionEnter(settled)` 8 dp（`SharedBatteryOptimizationCard.kt:75-84`） |
| 8 | 状态文字变化的动效 | 设备页标题 120 ms 上滑（`DeviceHeroContent.kt:256`） | 许可证四态无动效（`LicensesScreen.kt:129-182`）／扫描结果整块 120 ms（`ScanForDevicesMenu.kt:201-210`）／配对对话框整块 120 ms（`PairingDialog.kt:177`） |
| 9 | 蓝牙关闭的提示 | 清单 Error 警示卡（`SystemStateWarnings.kt:26-58`） | 遥控选择页一行 Caption + 按钮禁用（`RemoteControlChooserScreen.kt:96,143-151`）／蓝牙快门页兼容性对话框（`BleShutterScreen.kt:168-181`） |
| 10 | Back 在忙碌时 | 照片浏览器 Snackbar、页面不动（`WifiPhotoBrowser.kt:333-340`） | 设备页无限期 Snackbar、✕ 只收条不取消（`DeviceDetailScreen.kt:295-322`）／遥控取景页 Back 取消连接并离开（`WifiRemoteControlScreen.kt:286-298`） |
| 11 | 页内切换的入场 | 清单→设备页、日期↔网格：200 ms + 8 dp **横向** | 遥控选择 / 蓝牙快门：200 ms + 12 dp **纵向**（`app/.../ui/device/DeviceDetailScreen.kt:146-175`）／根栈：280 ms 全宽滑动 |
| 12 | `scrollEdge = false` | 遥控连接页传了（`WifiRemoteControlScreen.kt:793`） | **手动连接页未传**（`WifiRemoteScreen.kt:1139-1152`，问题 62） |

**一致的地方（供对照）**：打开系统设置失败一律 Snackbar（`BatteryOptimizationCard.kt:141,158`；`sharednew/.../device/DeviceDetailScreen.kt:235-248`；`AndroidWifiRemoteScreen.kt:141-147`）；Snackbar 全部为页内 `GlassSnackbarHost`（12 处，见 §2.5）。

**方向不对称（4 处）**：连接页 → 连接卡有入场、连接卡 → 连接页瞬时；浏览器 → 预览可飞、预览 → 浏览器骨架不再入场；清单 → 设备页前进永不飞、返回才飞（§3.3 R1）；带主题排障深链滑动而规格写瞬时（§3.3）。

---

## 3. 「神奇移动」专项

### 3.1 链路总览

```
采集（导航回调之前 / 点击当场 / 异步就绪之后）
  ├─ 前进：SharedSettingsCard.kt:192 / CameraDeviceManager.kt:516 / DeviceDetailScreen.kt:194,360 / WifiConnectionOverlay.kt:203
  └─ 返回：AlphaNavDisplay.kt:168-174 captureNavigationTitleOnBack
           （MainActivity.kt:261 / SettingsScreen.kt:62 / HelpScreen.kt:120）
           / CameraDeviceManager.kt:610 / WifiConnectionOverlay.kt:203
        ↓
SceneTransitionHost.capture()  SceneTransition.kt:155-179
  ├─ interrupted = active != null || pending?.returning != returning   → 静默 return
  ├─ !allowed()                                                      → 静默 return
  └─ source = endpoints.singleOrNull { kind/key 匹配 && isInside(anchor) } ?: return
        ↓  pending = ScenePending(...)，pendingJob 用 withFrameNanos 轮询到 200 ms 墙钟
AlphaNavDisplay.kt:79-101
  ├─ restricted = !animate || replacesEntries || instantWhen(...)              :84
  ├─ singleStep = countChange == 1 || countChange == -1                        :85
  ├─ key = if (!restricted && singleStep) titleSceneKey(prev.last, last) else null  :86
  ├─ matchingPending = key != null && pending?.kind == SceneKind.Title && pending.key == key  :91  ← 只认 Title
  └─ motion = navigationMotion(isPop, restricted || matchingPending || matchingActive, countChange)  :94
        ↓
目标页端点登记 → SceneTransitionHost.update()  :224-252
  ├─ active 的 source/target 几何变化 → cancel
  ├─ pending 的 source 几何变化 → cancel
  ├─ kind/key 不匹配 → return
  ├─ 目标 anchor == null || endpoint.presented || !allowed() || !isInside(anchor) || !isInside(request.anchor) → cancel
  └─ sceneDrawing() == null → cancel        （:663-672：Title 要求两端文本相同；Shell 要求宽比 ≤1.6、高比 ≤6、中心跨距 ≤ 0.7×视口高）
        ↓
start()  :254-291   pace = if (returning) Pace.Medium else Pace.Long；phaseLock = clock?.lockPhase()
        ↓
SceneTransitionLayer（GlassBackground.kt:97，仅根）绘制 SceneDrawing.Title / .Shell（:614-660）
```

**关键结构事实**：App 里最常用的三次「神奇移动」**都不是导航边**：

- 设备清单 ↔ 设备页：`CameraDeviceManager.kt:505-631` 的 `selectedDeviceAddress` 状态切换（两条分支各包一层 `HostedPageEnter` :532 / :583）；
- 设备页 ↔ 照片传输 / 遥控拍摄：`sharednew/.../ui/device/DeviceDetailScreen.kt:137` / `:179` / `:197` 的 `ToolHandoffPage` 三态切换；
- 照片网格 ↔ 预览：`WifiRemoteScreen.kt:898` `showViewer` 状态切换 + `PhotoFlight`。

而 `AlphaNavDisplay` + `titleSceneKey`（「官方」机制）只覆盖 3 组低频边：帮助 FAQ ↔ 排障（无主题）、设置总览 ↔ 3 个子页、帮助 FAQ ↔ 关于。

### 3.2 逐边现状表

图例：**飞** = 场景飞行；**滑** = 280 ms 全宽滑入 / 200 ms 滑出；**淡** = `HostedPageEnter` 200 ms 淡入 + 位移；**瞬** = 瞬时。

| # | 边 | 类型 | 源端点 | 目标端点 | key 一致 | 实际分支 | 触发回退的条件 |
|---|---|---|---|---|---|---|---|
| E1 | 设备清单磁贴 → 设备页 | 状态切换 | `SharedDeviceList.kt:257-259`（`enabled = !name.equals(identifier, true)`）、`:286-287` | `DeviceDetailTopBar.kt:52,55,65-66` | `titleKey(camera)` vs `opened.key`（`CameraDeviceManager.kt:580-587`） | **淡**（`CameraDeviceManager.kt:532` `HostedPageEnter(shiftFromEnd = true, shiftY = 0.dp)`）。**前进永不飞**：`captureTitle` 后立刻 `cancel()`（`:518-525`） | 前进方向无条件不飞（`7db76bef`，`README.md:147` 已记为 v0.15.3 决定） |
| E2 | 设备页 → 清单磁贴（返回） | 状态切换 | `DeviceDetailTopBar.kt:55`（`enabled = !collapse.value`） | `SharedDeviceList.kt:257` | `opened.key` | **飞**（`CameraDeviceManager.kt:607-612` `captureTitle(returning = true)` → `snapListReturn` → 跳过 `HostedPageEnter`）→ 200 ms | ① `openedTitle == null`（前进时 `captured` 为 false，`:526`）② 顶栏已收拢成岛 ③ 名称等于地址 ④ 清单行标题折成两行（见下）⑤ 源端点不在安全区（`SceneTransition.kt:160`）⑥ 任何 `blocksScene` 叠层（`:186`）⑦ `fpsCap == 0`（`:182`）⑧ 200 ms 墙钟超时（`:708`）⑨ `interrupted`（`:156-158`）⑩ **任一根栈提交**（`AlphaNavDisplay.kt:102-107` 的 `SideEffect` 取消全部 Title 场景，见 R8 / 问题 42） |
| E3 | 设置总览 → 音效 / 电池优化 / 后台与运行条件 | 导航边（子栈） | `SharedSettingsCard.kt:161,192,208` | `SettingsSectionScreen.kt:31-32`（经 `SharedSettingsScreen.kt:24,27`） | `SettingsDestination.*`（`SettingsScreen.kt:216-220`） | **瞬 + 飞** 280 ms | ① 标题被顶栏盖住（`SharedSettingsCard.kt:168-179` `sceneTitleMinTop`）② 目标端点收拢 ③ 文本不同 / 换行 / 省略（`SceneTransition.kt:449-452,663-672`）④ 叠层 ⑤ `fpsCap == 0` ⑥ 200 ms 超时 |
| E4 | 上述三边返回 | 导航边 | 目标页端点 | 行端点 | 同上 | **瞬 + 飞** 200 ms（`SettingsScreen.kt:61-63`） | 同 E3 + `endpoint.presented`（`SceneTransition.kt:242`） |
| E5 | 设置 → 帮助 / 运行日志 | 根栈导航边 | **无**（`SettingsScreen.kt:183-192` 两行不传 `sceneKey` / `sceneTitleMinTop`） | 无 | `appTitleSceneKey` 返回 null | **滑** | 永不飞（`README.md:52` 已记为设计） |
| E6 | 帮助 FAQ → 关于 | 子栈导航边 | `HelpScreen.kt:261-267`（`SharedSettingsNavRow`，`sceneKey = aboutSceneKey`） | `AboutScreen.kt:87,92` | `HelpDestination.About`（`HelpScreen.kt:207-211`） | **瞬 + 飞** 280 ms | 同 E3 |
| E7 | 关于 → FAQ（返回） | 子栈导航边 | `AboutScreen.kt:92` | `HelpScreen.kt:265` | 同上 | **瞬 + 飞** 200 ms | `HelpScreen.kt:119` 只在 `backStack.last() == HelpDestination.About` 时采集；其余同 E3 |
| E8 | 帮助 FAQ → 排障（无主题） | 根栈导航边 | `HelpScreen.kt:270-277`（`sceneKey = troubleshootingSceneKey`） | `TroubleshootingScreen.kt:33,35,40` | `AppDestination.Troubleshooting()`（`MainActivity.kt:537-543`） | **瞬 + 飞** 280 ms | 同 E3 |
| E9 | 排障（无主题）→ 帮助 FAQ（返回） | 根栈导航边 | 同上 | 同上 | 同上 | **瞬 + 飞** 200 ms（`MainActivity.kt:260-262`） | 同 E3 |
| E10 | **排障（带主题）深链** | 根栈导航边 | —— | `TroubleshootingScreen.kt:33` `val key = sceneKey.takeIf { topic == null }` → **null** | `appTitleSceneKey` 只匹配 `Troubleshooting()`（无 topic），返回 null | **滑**（`MainActivity.kt:320-325` 未传 `instantWhen`） | **规格与代码不一致**：`README.md:52` 与 `:147` 都说「带主题的排障深链保持瞬时」，实际是 280 ms 滑动 |
| E11 | 清单 ↔ 设置、清单 → 运行日志 | 根栈导航边 | 无 | 无 | null | **滑** | 永不飞（设计）。清单 → 排障见 E19 / E20 |
| E12 | 设备页 → 照片传输连接卡 | 状态切换（`ToolHandoffPage`） | `DeviceDetailScreen.kt:399-415` `deviceToolShell` | `WifiConnectionOverlay.kt:203,377` | `photoHandoffKey` | **飞**（外壳）280 ms；`ToolHandoffPage(openingKey = photoHandoffKey)` :137 | 采集时机**晚于点击**：`photoTapped` :191 → `openPhotos` :192-198 → `LaunchedEffect` 收 `viewModel.photoReady` :203-212 才 `open()`。200 ms 预算从 `open()` 起算（`SceneTransition.kt:155-179`），所以异步等待本身不致命，但 `photoTapped` 标志只在本组合内有效。**其它回退条件**：外壳端点要求连接帧是 Progress / Ready（`WifiConnectionOverlay.kt:307`）；`belowToolbar == false`（`DeviceDetailScreen.kt:399-415`）；Shell 比例 / 跨距上限；叠层；`fpsCap == 0`；任一根栈提交（R8） |
| E13 | 设备页 → 遥控拍摄连接卡 | 状态切换 | `DeviceDetailScreen.kt:356-372`（点击当场 `captureShell`） | 同上 | `remoteHandoffKey` | **飞**（外壳）280 ms；`ToolHandoffPage(openingKey = remoteHandoffKey)` :179 | ① `belowToolbar == false`（`:399-415`，端点被顶栏盖住 → `enabled = false`）② `host.pending.value?.key == key` 时 `host.cancel()` ③ 叠层 ④ `fpsCap == 0` ⑤ Shell 比例 / 跨距上限（`SceneTransition.kt:663-672`：宽比 ≤1.6、高比 ≤6、中心跨距 ≤0.7×视口高）⑥ **点击时 BLE 未就绪**（app 侧 `DeviceDetailScreen.kt:230-232` 取消，就绪路径 `:124-131` 不重新采集 —— 与 `README.md:142` 的「连接成功后才采集」不符，见 R9 / 问题 43）⑦ 任一根栈提交（R8） |
| E14 | 连接卡 → 设备页（返回） | 状态切换 | `WifiConnectionOverlay.kt:203` | `DeviceDetailScreen.kt:197` `ToolHandoffPage(enterDevice, returnKeys = setOf(photoHandoffKey, remoteHandoffKey))` | 同上 | **飞**（外壳）200 ms（`closeToolHandoff` :193-206） | ① `ownedVisit == false` → `cancelToolHandoff` ② `interrupted` → 先 `onClose()` 再 cancel ③ **一旦失效本次访问内永久退休**（`rememberToolConnectionHandoff` :179-184 `retired = true`）④ **外壳端点要求连接帧是 Progress / Ready**，否则 `shellKey` 为 null、改走 `MotionEnter`（`WifiConnectionOverlay.kt:307,308-312`，问题 47）⑤ 任一根栈提交（R8） |
| E15 | 照片日期列表 ↔ 网格 | 状态切换 | 无 | 无 | —— | **瞬**（`README.md:54`） | —— |
| E16 | 照片网格 → 预览 | 状态切换（`PhotoFlight`） | `WifiPhotoBrowser.kt:691-695,713,815` `requestOpen()` | `WifiPhotoViewer.kt:1085-1086` `flight.viewerSource` | `captureId` | **飞**（照片）280 ms，画在 `GlassOverlay` 里（`PhotoFlight.kt:180`） | ① **只有 2 帧窗口**（`PhotoFlight.kt:150-157`）② 宽高比不同 → `pending = null` 先于检查，**静默丢弃且无回退**（:116-129）③ `LocalMotionPolicy.animate == false` → `flight == null`，连 `PhotoFlightOverlay` 都不组合（`WifiRemoteScreen.kt:856-865,1070`）④ 任何模态叠层（`PhotoFlight.kt:166-169`）⑤ 缩略图超出可见区 0.5px（`:66-78`）⑥ 网格尺寸 / 已存筛选 / 页修订 / 窗口尺寸任一变化 → 新建 `PhotoFlightState`，在飞的飞行被丢弃 |
| E17 | 预览 → 网格（返回） | 状态切换 | `viewerSource` | 网格格子 | `captureId` | **飞** 200 ms Leaving | ① **任何在飞的 `active` / `pending` 都让返回采集直接放弃**（`PhotoFlight.kt:110-114` `if (active == null && pending == null)`）② 其余同 E16 |
| E18 | 欢迎页 → 清单、离开相机页 | 栈替换 | —— | —— | —— | **瞬**（`AlphaNavDisplay.kt:84` `replacesEntries`） | —— |
| E19 | 设备清单 → 排障（无主题） | 根栈导航边 | 无（清单的「需要帮助？」入口不登记端点） | `TroubleshootingScreen.kt:33,35,40`（`topic == null` 时**有** key 与端点） | `appTitleSceneKey` 要求 `from == AppDestination.Help`（`MainActivity.kt:537-543`）→ **null** | **滑** | **目标端点已登记但不可达**：`from` 不是 Help，key 恒为 null。这是「端点登记了却永远不飞」的最干净例子 |
| E20 | 设备清单 → 排障（带主题） | 根栈导航边 | 无 | `TroubleshootingScreen.kt:33` `takeIf { topic == null }` → null | null | **滑** | 同 E10（规格说瞬时）。来源：设备页恢复操作 `sharednew/.../device/DeviceDetailScreen.kt:246` → `app/.../device/DeviceDetailScreen.kt:249-252`（`MainActivity.kt:410-413`）；配对失败对话框 `CameraDeviceManager.kt:681-727`（topic = null） |
| E21 | 设备清单 / 设备页 → 后台与运行条件 | 根栈导航边 | 无（`DeviceInfoDialogs.kt:189` 触发） | 无 | null（`MainActivity.kt:313-315`） | **滑** | 永不飞 |
| E22 | 设置 / 帮助 / 运行日志 / 后台条件 → 返回 | 根栈导航边 | 无 | 无 | null | **滑** 200 ms | 永不飞 |
| E23 | 关于 → 许可证 / 隐私 / GPL 全文、许可证 → 全文 | 帮助子栈导航边 | 无（`AboutScreen.kt:122-143` 不传 `sceneKey`） | 无 | null（`helpAboutEdge` 只匹配 `Faq ↔ About`） | **滑** | 永不飞（`README.md:52` 已记为设计） |

### 3.3 根因

**R1 声明位置分散，不匹配时静默降级。** 一条边的飞行需要 4 个独立位置同时正确：key 派生函数（3 处之一）、前进采集（5 处之一）、返回采集（5 处之一）、目标端点登记（5 处之一）。任一不匹配 → `AlphaNavDisplay.kt:86` 拿不到 key，或 pending 200 ms 过期，或 `:102-110` 的 `SideEffect` 主动 `cancel()` → 静默变成滑动。**没有任何编译期或测试期检查能发现「这条边本该飞却没飞」。**

**R2 `AlphaNavDisplay` 只认 Title 场景。** `AlphaNavDisplay.kt:91-92` 的 `matchingPending` / `matchingActive` 只比较 `pending?.kind == SceneKind.Title` / `active.kind == SceneKind.Title`。后果：(a) Shell 交接永远无法让导航边瞬时；(b) 导航层无法表达「这条边是外壳交接」；(c) 外壳交接只能发生在状态切换里（E12–E14），这正是为什么它们必须各写一套 `ToolHandoffPage` / `rememberToolConnectionHandoff` / `closeToolHandoff`。

**R3 端点门槛多且全部静默。** `SceneTransition` 有 9 个独立取消条件：`interrupted`（:156-158）、`!allowed()`（:181-183，含 `fpsCap == 0`）、源端点 `!isInside`（:160）、`addOverlay(blocksScene)`（:186）、`setInsets` 变化（:197）、`updateViewport` 变化（:203）、`unregister` 命中 active 的 source/target（:214）、目标 `anchor == null || presented || !isInside`（:242）、`sceneDrawing() == null`（:663-672 的文本相同 / 宽比 ≤1.6 / 高比 ≤6 / 跨距 ≤0.7）。每个都是 `cancel()`，无返回值、无日志、无回退动画。`CameraDeviceManager.kt:528` 是**全仓唯一**的诊断日志（`Timber.i("Device title capture key=$key captured=$captured reversing=$reversing")`）—— 其它边失败完全不可观测。

**R4 `SceneDrawing.Title` 只画较大那份字形。** `SceneTransition.kt:614-632`：`large = if (from.textSize > to.textSize) from else to`，然后只画 `large` 的字形并等比缩放。后果：两端字重 / 字距 / 字体不同时，飞行中只有一份字形在变，另一端的字形特征在开始与结束各跳变一次。`SceneTransitionComposeTest.kt:146` `returnUsesRegularCurveAndTheSameLargeGlyphAtBothEnds` 把这个行为断言为期望。

**R5 两套系统门控 / 窗口 / 宿主不同（§2.3 S-1）。** 同一「有叠层就不飞」的规则：`SceneTransition` 用 `blocksScene`（嵌套时含非模态），`PhotoFlight` 用 `hasOverlay`（只含模态）。同一「等目标端点」的需求：`SceneTransition` 给 200 ms 墙钟，`PhotoFlight` 只给 2 帧。同一「背景 0 档」的条件：`SceneTransition` 取消飞行，`PhotoFlight` 不检查。**这三处不一致足以让同一次操作在不同边表现完全不同。**

**R6 测试与生产接线不一致 → 「测试全绿但真机不飞」。** `SceneWiringComposeTest.kt:281-285` 的 harness 没有生产 `CameraDeviceManager.kt:518-525` 的 `if (captured) cancel()`，所以它断言的 E1 前进飞行在生产中不存在（:239-241 注释已承认）。同时 3 个 key 函数中 2 个无测试、`AlphaNavDisplay` 的 `matchingPending` 逻辑无单元测试、「带主题排障深链瞬时」既无测试也与代码不符。**推断：所有者看到的「神奇移动不符合预期」，部分来自测试给出的错误保证。**

**R7 最坏回退是「硬切」而非「滑动」：pending 过期时两侧已经瞬时换页。** `AlphaNavDisplay.kt:91-95` 一旦命中 `matchingPending` / `matchingActive` 就把 `restricted` 置真 → `navigationMotion` 返回 `Instant` → `:95` `snap` bump 代次 → `:136` `key(generation)` 重建 `NavDisplay`，**不跑转场**。此后 `SceneTransition.kt:168-177` 的 200 ms 墙钟到期清掉 pending（取消路径 C4）→ 两侧都已瞬时换页，**既没有飞行也没有滑动，是一次硬切**。`README.md:147` 写「返回仍尝试标题飞行落回原磁贴，**飞不起来就滑动落位**」—— 在导航边上这个承诺不成立（只有页内状态切换边靠 `snapListReturn` / `ToolHandoffPage` 的 `takeOver` 才补上回退）。同理，起飞后的取消（`SceneTransition.kt:278-281` 每帧 `!allowed()`、`:197-201` insets 变化、`:203-207` viewport 变化、`:229-238` anchor 变化）都发生在瞬时换页之后，表现为硬切。

**R8 任一栈提交都会静默取消页内状态切换边的飞行。** `AlphaNavDisplay.kt:102-107` 的 `SideEffect` 在 `history.stack != stack && !keepPendingTitle` 且 pending / active 为 Title 时调 `titleHost.cancel()`。清单 ↔ 设备页、设备页 ↔ 工具外壳、照片网格 ↔ 预览都**不改栈**，所以它们的 pending（≤200 ms）与飞行（200–280 ms）期间，只要用户点了设置、排障等任一根栈入口，飞行就被静默取消（取消路径 C16）。这是「页内边借用导航宿主」的直接代价。

**R9 遥控拍摄的外壳采集时机与规格不符。** `README.md:142` 写「先连蓝牙，连接成功、入口可见时才采集」；代码是**点击即采集**（`sharednew/.../ui/device/DeviceDetailScreen.kt:356-372`），BLE 未就绪时 app 侧取消（`app/.../ui/device/DeviceDetailScreen.kt:230-232`），而就绪路径 `openRemoteEntry`（`:124-131`）**不重新采集**。推断：点击时 BLE 未就绪的遥控路径没有外壳飞行。（照片传输相反：`photoTapped` :191 → `openPhotos` :192-198 → `LaunchedEffect` 收 `photoReady` :203-212，采集发生在异步就绪之后。）两条工具边的采集时机完全不同。

**R10 端点 key 的构造方式不统一。** 标题 key 用 data class（`AssociatedDevicesList.kt:32` `DeviceTitleKey`），清单侧与详情侧**各自构造**（`CameraDeviceManager.kt:152-153`），靠 `==` 相等（同值不同对象）；设置 / 帮助的 key 是 `data object`（同一对象）；外壳 key 是字符串拼接（`app/.../ui/device/DeviceDetailScreen.kt:100` `"$cameraKey/tool/photo"`、`:101` `"$cameraKey/tool/remote"`）。三种相等语义混用，`SceneTransition.kt:159` 与 `AlphaNavDisplay.kt:91-92` 的比较对三者都成立，但没有任何类型约束保证「两侧构造出同一个 key」。

### 3.4 重设计方案

#### 3.4.1 目标：按导航边声明的转场规格

把「哪条边怎么转」收敛到**一处声明**，导航层、场景层、页内入场层都从这一份声明派生：

```kotlin
// 新文件：sharednew/.../ui/components/motion/NavEdgeSpec.kt
enum class EdgeTransition { Instant, Slide, Flight(SceneKind), StateSwitch }

data class NavEdgeSpec(
    val key: Any?,                 // 场景 key；null = 无交接
    val kind: SceneKind,           // Title / Shell
    val transition: EdgeTransition,
    val onFallback: EdgeTransition = EdgeTransition.Slide,  // 飞行失败时的确定性回退
)

// 唯一声明点：每个栈一个 edge 表，不再有散落的 private fun
fun rootEdges(from: NavKey, to: NavKey): NavEdgeSpec = when { ... }
```

要点：

1. **单一 key 声明点**。`appTitleSceneKey`（`MainActivity.kt:537-543`）、`settingsTitleSceneKey`（`SettingsScreen.kt:216-220`）、`helpAboutEdge`（`HelpScreen.kt:207-211`）合并为各栈一张 `edges` 表；`private` → `internal` 并全部加单元测试（照 `HelpNavigationEdgeTest` 的形式）。`AlphaNavDisplay` 的 `titleSceneKey: (NavKey, NavKey) -> Any?` 改为 `edgeSpec: (NavKey, NavKey) -> NavEdgeSpec`。
2. **`AlphaNavDisplay` 认 Shell**。`AlphaNavDisplay.kt:91-92` 的 kind 比较改为 `pending.kind == spec.kind`。外壳交接因此可以发生在真正的导航边上，E12–E14 就不必各写一套 `ToolHandoffPage` / `rememberToolConnectionHandoff` / `closeToolHandoff`。
3. **端点登记时机改为显式 ready，而不是靠 `onTextLayout` 隐式**。现状 `SceneTitleEndpoint.report()`（`SceneTransition.kt:442-461`）依赖 `onTextLayout` 回调，且 `GlassPageScaffold` 通过 `LocalTopBarTitleOnTextLayout`（`GlassTopBar.kt:212`）隐式传递（S-7）。改为：`GlassPageScaffold(title, titleEndpoint: SceneTitleEndpoint?)` 显式参数 + `endpoint.report(result)` 在 `onTextLayout` 与 `place()` 两处调用（现状已如此），并加一条守卫/测试：**任何 `Modifier.sceneTitleEndpoint(e)` 的调用点必须同时传 `e.onTextLayout`**（可用一个 `require` 或 lint 检查）。
4. **捕获协议统一为 `capture(kind, key, direction): CaptureResult`**。现状 `captureTitle` / `captureShell` 返回 `Unit`，失败原因不可见。改为返回 `CaptureResult { Captured, NoSource, NotAllowed, Interrupted, KeyMismatch }`，调用方据此选 `spec.onFallback`；`SceneTransitionHost` 内部在 `CaptureResult != Captured` 时写一条 `Timber.i`（现在只有 `CameraDeviceManager.kt:528` 一处）。
5. **回退语义三级且由 spec 决定，不由运行时静默决定**：`Flight` → `spec.onFallback`（默认 `Slide`）→ `Instant`。现状是「飞行失败 → 什么都不做 → 由调用方的 `snap*` 标志碰运气」（`CameraDeviceManager.kt:532,583` 的 `settled && !snap*`、`DeviceDetailScreen.kt:137,179,197` 的 `ToolHandoffPage` 一次性 `takeOver`）。改为 `SceneTransitionHost` 暴露 `fallbackRequired: State<Boolean>`，页内入场层统一读它，不再各写 `snap*` 布尔。
6. **与 280 / 200 ms 的关系**：飞行前进用 `Pace.Long`（280）、返回用 `Pace.Medium`（200），回退滑动用同一对 —— 与 `SceneTransition.kt:254-291`、`AlphaNavDisplay.kt:145-162`、`PhotoFlight.kt:240-246` 现状一致。**把 pace 选择从 4 处收敛到 `NavEdgeSpec` 一处**（`MotionTokens` 增加 `fun edge(pace: Pace): TweenSpec<Float>` 或在 spec 里直接带 pace）。
7. **返回方向对称性**：一条边一个 `NavEdgeSpec`，两个方向由同一份声明派生。现状 E3/E4 靠 `settingsTitleSceneKey` 的双向 `when`、E6/E7 靠 `helpAboutEdge` 的双向 `when` + `HelpScreen.kt:119` 的 `last == About` 单向采集（两处真相）、E1/E2 靠前进采集时记下的 `openedTitle`（前进失败则返回也没有）。**前进采集失败不应导致返回也没有** —— `openedTitle` 应改为「只要 key 匹配就记下」，返回时再判定端点可用性。
8. **照片飞行并入同一宿主**。`PhotoFlight` 的 `PhotoFlightState` / `PhotoFlightOverlay` / `ExpirePendingRequest`（2 帧）改为复用 `SceneTransitionHost` 的 pending 机制（200 ms 墙钟）与 `allowed()` 门控（含 `fpsCap` / `scale()` / 焦点 / `blocksScene`），绘制层从 `GlassOverlay`（`PhotoFlight.kt:180`）移到 `SceneTransitionLayer`。`SceneKind` 增加 `Photo`。这样 E16/E17 与 E1–E14 走同一套捕获 / 过期 / 门控 / 回退。
9. **状态切换边升级为导航边，或反过来把导航边降级为状态切换 —— 二选一，不要两套。** 现状 E1/E2、E12–E14、E15–E17 都是状态切换，E3–E11 是导航边。**建议**：保留状态切换（业务上确实是同一目的地内的状态变化，`README.md:54` 已如此定义），但让它们**通过同一份 `NavEdgeSpec` 声明**（`EdgeTransition.StateSwitch`），由一个共用的 `SceneEdgeController` 驱动，而不是每个页面族自己写 `ToolHandoffPage` / `snapListReturn` / `PhotoFlightState`。

#### 3.4.2 端点可用性门槛的取舍

现状 9 个取消条件中，有 3 个值得重新讨论（详见 §6 需所有者确认）：

- `fpsCap == 0`（`SceneTransition.kt:182`）：把装饰性背景的性能档位接到主角转场。`README.md:114,146` 已把它写成决定，但 `PhotoFlight` 不遵守 → 两套系统行为不一致。
- 源端点必须 `isInside(anchor)`（:160）+ 目标 `presented` 为 true 即取消（:242）：这两个条件叠加导致「返回时磁贴已滚出可见区」与「目标已画过一帧」都静默不飞。
- Title 要求单行 / 无溢出 / 无省略（:449-452）：与 `SharedDeviceList.kt:284-292` 的 `maxLines = 2, overflow = Ellipsis` **结构冲突** → 两行设备名在清单侧永远没有锚点，E1 与 E2 都飞不起来（与 `docs/todo.md` 77 同源）。

---

## 4. 问题清单

级别：P1 = 所有者本轮诉求直接相关 / 破坏核心体验；P2 = 明确缺陷或显著维护成本；P3 = 噪音、潜在风险、可延后。
工作量：S ≤ 0.5 天、M 1–2 天、L 3–5 天、XL > 1 周。
状态：**新** = 本轮新发现；**旧** = 上轮已知未修（引 S / todo 编号）；**伪修** = 上轮声称已修但仍存在；**待定** = 需所有者确认的既有决定（另见 §6）。

| # | 级别 | 类别 | 问题 | 证据 | 影响范围 | 修复方向 | 工作量 | 状态 |
|---|---|---|---|---|---|---|---|---|
| 01 | P1 | 神奇移动 | **两套互不相干的共享元素系统**：捕获 API、过期窗口（200 ms vs 2 帧）、门控（`blocksScene` vs `hasOverlay`、`fpsCap` 有无）、渲染宿主（`SceneTransitionLayer` vs `GlassOverlay`）、回退行为、pace 选择全部各自实现 | `SceneTransition.kt:135,137,155-179,181-183,254-291,708`；`PhotoFlight.kt:105,110,116-129,150-157,166-169,180,240-246`；`GlassOverlayHost.kt:65`；`SceneTransition.kt:337` | 全部 6 条场景边 + 2 条照片边 | 按 §3.4.1 第 8 条把 `PhotoFlight` 并入 `SceneTransitionHost`（`SceneKind.Photo`） | L | 新 |
| 02 | P1 | 神奇移动 | **测试断言了生产已关闭的前进飞行**：`SceneWiringComposeTest` 的 harness 缺 `if (captured) cancel()`，断言 E1 前进飞行存在，而生产 `CameraDeviceManager.kt:518-525` 刻意取消它 | `SceneWiringComposeTest.kt:75-108,239-241,281-285`；`CameraDeviceManager.kt:516-526` | E1/E2；「测试全绿但真机不飞」 | 加一个与生产接线一致的 harness（或把 `cancel()` 后的行为也断言），并在测试名/注释里写明生产前进不飞 | S | 新 |
| 03 | P1 | 神奇移动 | **`AlphaNavDisplay` 只认 `SceneKind.Title`**：Shell 交接无法让导航边瞬时，导航层无法表达外壳边 | `AlphaNavDisplay.kt:91-92` | E12–E14 及未来所有外壳边 | `edgeSpec` 带 `kind`，比较改为 `pending.kind == spec.kind` | M | 新 |
| 04 | P1 | 一致性 | **规格与代码不符（E10）**：`README.md:52` 与 `:147` 都说「带主题的排障深链保持瞬时」，实际是 280 ms 滑动（`appTitleSceneKey` 只匹配无 topic 的 `Troubleshooting()`，且根 `AlphaNavDisplay` 未传 `instantWhen`） | `MainActivity.kt:320-325,537-543`；`TroubleshootingScreen.kt:33`；`docs/design/motion/README.md:52,147` | 带主题排障深链 | 二选一：给根 `AlphaNavDisplay` 传 `instantWhen`，或改规格。**建议改代码**（规格已两次声明） | S | 新 |
| 05 | P1 | 一致性 | **规格与代码不符（E1）**：`README.md:147` 说设备清单 → 设备页「按 §4 标准滑动」，而 §4（`README.md:34`）定义为「280 ms 全宽滑入」；实现是 `HostedPageEnter` 200 ms Medium 淡入 + 8 dp 横移 | `CameraDeviceManager.kt:532,583`；`AlphaPageMotion.kt:52-68`；`MotionTokens.kt`（`AnchorShift = 8.dp`、`MediumMs = 200`）；`docs/design/motion/README.md:34,147` | E1/E2 | 要么把 `README.md:147` 改成「200 ms 淡入 + 8 dp」，要么实现改成 §4 滑动。**建议改规格**（实机首帧重，7db76bef 的理由成立） | S | 新 |
| 06 | P1 | 神奇移动 | **key 声明分散在 3 处、采集在 5 处、登记在 5 处，不匹配时静默降级为滑动**；3 个 key 函数中 2 个（`appTitleSceneKey`、`settingsTitleSceneKey`）是 `private` 且无测试 | `MainActivity.kt:537-543`；`SettingsScreen.kt:216-220`；`HelpScreen.kt:207-211`；`SharedSettingsCard.kt:184-195`；`CameraDeviceManager.kt:516,610`；`DeviceDetailScreen.kt:194,360`；`WifiConnectionOverlay.kt:203`；`AlphaNavDisplay.kt:86,91-99,102-110` | 全部场景边 | 按 §3.4.1 第 1 条合并为各栈一张 `edges` 表，`internal` + 单元测试 | M | 新 |
| 07 | P1 | 神奇移动 | **清单行标题 `maxLines = 2` 与端点要求 `lineCount == 1 && !hasVisualOverflow && !isLineEllipsized(0)` 结构冲突** → 两行设备名在清单侧永远没有锚点，E1 与 E2 都飞不起来 | `SharedDeviceList.kt:284-292`；`SceneTransition.kt:449-452` | E1/E2（最常用的一条边） | 要么清单行标题改单行（+ 省略时改用别的锚点策略），要么端点接受多行（记录 `lineCount` 并按首行锚点飞行） | M | 旧（todo 77） |
| 08 | P1 | 神奇移动 | **返回腿依赖前进时的采集成功**：`openedTitle` 只在前进 `captured == true` 时记录；前进那一刻端点无效（名称等于地址 / 磁贴滚出可见区 / 两行名）则返回也没有飞行 | `CameraDeviceManager.kt:517-526,581,607-612`；`SharedDeviceList.kt:257-259`；`SceneTransition.kt:160` | E2 | `openedTitle` 改为「key 匹配即记录」，返回时再判定端点可用性（§3.4.1 第 7 条） | S | 新 |
| 09 | P2 | 神奇移动 | **`SceneDrawing.Title` 只画较大那份字形并等比缩放** → 两端字重 / 字距 / 字体不同时，两端各跳变一次 | `SceneTransition.kt:614-632`；`SceneTransitionComposeTest.kt:146` | 全部 Title 边 | 飞行中同时画两份字形并交叉淡入（成本：2 份移动字形，`README.md:146` 的预算是 1 份 —— 需所有者确认） | M | 待定 |
| 10 | P2 | 神奇移动 | **端点失败完全不可观测**：9 个取消条件全是静默 `cancel()`；全仓唯一的诊断日志是 `CameraDeviceManager.kt:528` | `SceneTransition.kt:156-158,160,181-183,186,197,203,214,242,663-672` | 全部场景边 | `capture` 返回 `CaptureResult` + 统一 `Timber.i`（§3.4.1 第 4 条） | S | 新 |
| 11 | P2 | 神奇移动 | **照片飞行只有 2 帧待飞窗口**，而标题 / 外壳是 200 ms 墙钟；预览器首帧重时照片飞行静默消失 | `PhotoFlight.kt:150-157`；对比 `SceneTransition.kt:155-179,708` | E16/E17 | 并入 `SceneTransitionHost` 后统一为 200 ms 墙钟 | S（随 01） | 新 |
| 12 | P2 | 神奇移动 | **照片飞行宽高比不同时静默丢弃且无回退**：`pending = null` 在宽高比检查之前执行 | `PhotoFlight.kt:116-129` | E16/E17 | 检查失败时返回 `CaptureResult` 并走 `spec.onFallback`（默认 `Slide` / 交叉淡入） | S（随 01） | 新 |
| 13 | P2 | 神奇移动 | **`PhotoFlightState` 的 `remember` key 含 `windowSize` / `gridOptions.gridSize` / `savedFilter` / `browser.pageRevision`** → 旋转、换网格尺寸、改筛选、翻页都会新建 state，在飞的照片飞行被丢弃 | `WifiRemoteScreen.kt:855-865` | E16/E17 | 把 `PhotoFlightState` 提升到 `SceneTransitionHost`（生命周期与窗口一致） | M（随 01） | 新 |
| 14 | P2 | 一致性 | **四条并行的「内容出现」管线**（导航 280 ms 滑动 / `MotionEnter` 200 ms 淡入 + 8–12 dp / 场景瞬时 + 飞行 / `Instant`），规格用「§4 标准滑动」一词掩盖了 E1 实际走的是第二条 | `AlphaNavDisplay.kt:145-162`；`AlphaPageMotion.kt:52-68`；`HostedPageMotion.kt:17-30`；`SceneTransition.kt:254-291`；`docs/design/motion/README.md:34,147` | 全部页面入场 | 规格里为每条管线给出独立名字与精确参数（不再用「§4 标准滑动」指代非 §4 的行为） | S | 新 |
| 15 | P2 | 一致性 | **pace 选择在 4 处各自实现**（`SceneTransition` / `PhotoFlight` / `AlphaNavDisplay` / `AlphaOverlayMotion`），`MotionTokens` 没有「转场规格」层 | `SceneTransition.kt:254-291`；`PhotoFlight.kt:240-246`；`AlphaNavDisplay.kt:145-162`；`AlphaOverlayMotion.kt:90-95`；`MotionTokens.kt`（63 行） | 全部动效 | `NavEdgeSpec` 带 pace；`MotionTokens` 暴露 `edge(pace)` | M | 新 |
| 16 | P2 | 覆盖度 | **按压动效只覆盖 8 个可点组件中的 3 个**：`GlassSwitch` / `GlassSelectionControls` / `GlassSegmented` / `GlassShutterButton` / `InfoTag` 都没有 | `GlassSurface.kt:227`；`CapsuleButton.kt:277`；`GlassIconButton.kt:108`；`AlphaMotion.kt:115-130`；`AlphaOverlayMotion.kt:243-248` | 全部开关 / 单选 / 复选 / 分段 / 快门 | 逐个接 `motionPress(interaction, enabled)`；`GlassShutterButton` 的 `shutterButtonClickable`（:58）与 `collectIsPressedAsState`（:77）改为走 `motionPress` | M | 新 |
| 17 | P2 | 覆盖度 | **触感无共享抽象**：4 个文件各自调 `LocalHapticFeedback`，3 种 `HapticFeedbackType` 由各屏自选，`hapticsEnabled` 走参数逐层透传 | `WifiRemoteParametersSheet.kt:471,478,521,522,776,777`；`BleShutterScreen.kt:112,129,223`；`WifiPhotoBrowser.kt:186,250,252,357`；`WifiRemoteControlScreen.kt:166,348,390,479,488,549,558,654,661,719,733,746`；`WifiRemoteScreen.kt:789,1045`；`AndroidWifiRemoteScreen.kt:73`；`AndroidBleShutterScreen.kt:58`；`AndroidWifiRemoteControlScreen.kt:54` | 全部触感 | 新增 `LocalHaptics` + `rememberHaptics()`（读 `LocalHapticsEnabled`），按语义分档（`Tick` / `Confirm` / `Reject`），删掉 6 处 `hapticsEnabled` 参数 | M | 旧（todo 65） |
| 18 | P2 | 覆盖度 | **UI 层 0 处声音反馈**：声音全在 `EventSoundPlayer` + 服务层，快门 / 下载完成 / 错误都没有 | `app/.../service/EventSoundPlayer.kt:33`；`app/.../service/LocationSenderService.kt:163,209,295,299,319,323`；`app/.../utils/PreferencesManager.kt:175,179` | 全部交互反馈 | 与 17 一起做统一 `Feedback` 入口（触感 + 声音），UI 层只调语义档位 | M | 旧（todo 65） |
| 19 | P2 | 覆盖度 | **Snackbar 逐页手工挂载**：12 个页面各自 `rememberGlassSnackbarHostState` + 放 `GlassSnackbarHost` + 算 `above` / `gap`；`GlassPageScaffold` 不提供挂载点 | `TroubleshootingGuideScreen.kt:248`；`DeviceDetailScreen.kt:279`；`WifiPhotoViewer.kt:1654`；`WifiPhotoBrowser.kt:506`；`WifiRemoteScreen.kt:1069`；`WifiRemoteControlScreen.kt:382`；`SharedLogViewerScreen.kt:150`；`HelpScreen.kt:245`；`PrivacyScreen.kt:53`；`AboutScreen.kt:95`；`BatteryOptimizationCard.kt:45`；`SettingsScreen.kt:139`；`GlassPageScaffold.kt`（86 行，无 snackbar 参数） | 12 个页面 | `GlassPageScaffold(snackbar: GlassSnackbarHostState? = null)` 统一挂载；页面只 `remember` state | M | 新 |
| 20 | P2 | 可维护性 | **状态组件几乎无人用**：`StatusBadge` 生产 1 处、`StatusRow` 1 个文件、`StatusLine` 2 处；同类「状态展示」在各页自绘 | `SharedPermissionContent.kt:240`；`DeviceHeroContent.kt:509,513,514`；`WifiConnectFallbackContent.kt:230`；`BleShutterScreen.kt:293`；`GlassStatus.kt:52,87,99,155,186,208`；`StatusRow.kt:42,55,61,67,74,89,142` | 全部状态展示 | 逐页盘点自绘状态展示并迁到 `StatusBadge` / `StatusLine` / `StatusRow`；或反过来删掉没人用的变体 | M | 新 |
| 21 | P2 | 可维护性 | **动效原语目录整体豁免动效守卫**，且守卫不检查 `fadeIn` / `AnimatedVisibility` / `AnimatedContent` / `Crossfade` 的默认 spec、`rememberInfiniteTransition`、`Animatable.animateTo`、`withFrameNanos` 手写帧循环 | `scripts/ui_motion_guard.sh:21-23,188`；`AlphaOverlayMotion.kt:96`；`PhotoFlight.kt:244`；`SceneTransition.kt:270` | 全部动效原语 | 守卫增加 `TRANSITION_CALLS`（`fadeIn\|fadeOut\|slideIn\|slideOut\|scaleIn\|scaleOut\|expandIn\|shrinkIn\|AnimatedVisibility\|AnimatedContent\|Crossfade`）与 `FRAME_LOOP`（`withFrameNanos` / `Animatable`）；`ui/components/motion/` 改为「只豁免 `MotionTokens.spec(` 的直接调用」而非整目录 | M | 旧（todo 79） |
| 22 | P2 | 可维护性 | **样式守卫只有 4 类模式，不检查 `.dp`（644 处裸值）、不检查颜色角色别名、不检查 M3 控件** | `scripts/ui_style_guard.sh:28-38`；`docs/ui-style-guard-baseline.txt`（空）；`theme/Dimens.kt`（18 个令牌，7 个 ≤2 次引用，无间距刻度） | 全部尺寸 | 先加「间距刻度令牌 + 守卫只拦 `8/12/16/20/24/28/32/48.dp` 这类高频值」（带负例 fixture）；M3 控件与角色别名各加一条模式 | M | 旧（todo 74、79） |
| 23 | P2 | 可维护性 | **颜色令牌暴露整套 M3（≈60 字段），「8 个角色」只是派生 getter**；生产代码混用 `danger`(20) vs `error`(6)、`accent`(31) vs `primary`(4)、`textPrimary`(60) vs `onSurface`(5)，角色外读取 80 次（约 19%） | `theme/Color.kt:20-136,126-135` | 全部颜色 | 把 M3 字段改为 `internal`（或移到 `AlphaColors` 之外），只暴露 8 角色 + 已登记的扩展（`onPhoto*` / `viewerSheet` / `thumbnail*` / `orbs` / `ribbons` / `inkRing` / `orbOrbits` / `bluetoothBlue` / `accentTeal`）；守卫加「角色外字段」模式 | L | 旧（todo 74） |
| 24 | P2 | 一致性 | **两套对话框模型**：`GlassOverlayHost`（即时叠层）vs `DialogHost` + `DialogQueue`（队列，宿主隐藏时请求留队）；生产唯一使用点 `AssociatedDevicesList.kt:124` | `GlassOverlayHost.kt:61-77,329,335,342`；`dialog/DialogHost.kt:9,18-31,34-47`；`dialog/DialogQueue.kt`（43 行）；`AssociatedDevicesList.kt:124,137`；`DialogQueueTest.kt`；`DialogHostTest.kt`；`MotionOverlayInterruptionTest.kt:229-231` | 设备信息对话框 | 把队列语义并入 `GlassOverlayHost`（`GlassOverlay(queued = true)`），删除 `DialogHost` / `DialogQueue` 及其测试；或明确记录两者的分工并在 cheatsheet 里写清 | M | 新 |
| 25 | P2 | 可维护性 | **两份同名 `BackdropMotion.kt`，职责完全不同**（CompositionLocal + 时钟驱动 vs 背景几何常量） | `components/motion/BackdropMotion.kt`（49 行）；`theme/BackdropMotion.kt`（70 行） | 可读性 / grep 噪音 | `theme/BackdropMotion.kt` → `theme/BackdropGeometryTokens.kt`（或并入 `BackdropRibbons.kt`） | S | 新 |
| 26 | P2 | 可维护性 | **`titleProgress` 是死 API**（生产 0 处）；`sceneBodySettle` 只有 3 处、`sceneSubtitleSettle` 只有 1 处 | `SceneTransition.kt:601-606`；`AboutScreen.kt:94`；`TroubleshootingScreen.kt:42`；`SettingsSectionScreen.kt:35`；`DeviceDetailTopBar.kt:67` | 场景层 settle | 删 `titleProgress`；或把它接给「设置总览 / 帮助 FAQ 返回」用（`README.md:147` 说这些列表刻意不接 —— 那就删） | S | 新 |
| 27 | P2 | 一致性 | **同一 `BackdropPause("help")` 在 5 个子目的地各写一次**；About 刻意不暂停（例外靠注释） | `HelpScreen.kt:112,139,168,180,185,190` | 帮助子栈 | `HelpScreen` 里按目的地类型集中判定一次（`val pause = destination != HelpDestination.About`），或给 `BackdropPause` 一个 `HelpDestination` 重载 | S | 新 |
| 28 | P2 | 一致性 | **设置子栈 3 条同类边有 2 套接线机制**：`EventSounds` / `BackgroundConditions` 走 `LocalSettingsSectionSceneKey`（`SettingsScreen.kt:96,110`），`BatteryOptimization` 走 `SettingsSectionScreen(sceneKey = ...)` 直接传参（`:204`） | `SettingsScreen.kt:94-114,199-208` | 设置子栈 | 统一走 `LocalSettingsSectionSceneKey`（或统一走显式参数） | S | 新 |
| 29 | P2 | 一致性 | **`GlassPageScaffold` 每次调用都自带一层 `GlassBackground`**（各自新建 `GlassOverlayHost`，且 `nested = true`）→ 任何脚手架页上的**非模态**叠层都会让 `blocksScene` 为真、取消所有场景飞行；规格只说「嵌套的 `GlassBackground`（Wi-Fi 远程页）」 | `GlassPageScaffold.kt:62`；`GlassBackground.kt:63-66`；`SceneTransition.kt:337`；`docs/design/motion/README.md:139` | 全部脚手架页（8 个调用点）+ 全部场景边 | 要么 `GlassPageScaffold` 不再自带 `GlassBackground`（由调用方决定），要么 `nested` 只对真正的嵌套背景为真 | M | 新 |
| 30 | P3 | 一致性 | **`HelpScreen` 的 key 一半硬编码一半注入**：`aboutSceneKey = HelpDestination.About` 硬编码（`:147`），`troubleshootingSceneKey` 由 `MainActivity.kt:352-357` 注入（`:110,146`） | `HelpScreen.kt:110,146,147,261-277`；`MainActivity.kt:352-357` | 帮助子栈 | 两者都由 `edges` 表提供 | S（随 06） | 新 |
| 31 | P3 | 一致性 | **返回采集的真相有两处且会漂移**：`helpAboutEdge` 按 (from,to) 双向 `when`，`navigateBack` 按 `backStack.last() == HelpDestination.About` 单向判定；两者目前一致，但模式重复 | `HelpScreen.kt:118-127,207-211` | 帮助子栈 | 单一 `edges` 表派生两个方向（§3.4.1 第 7 条） | S（随 06） | 新 |
| 32 | P3 | 可维护性 | **两处 `else -> throw IllegalStateException(...)` 死分支 + 相同注释重复**（`when` 已穷尽 sealed 层级） | `SettingsScreen.kt:70-71,116-118`；`HelpScreen.kt:129-131,194-196` | 设置 / 帮助子栈 | 删除死分支与重复注释 | S | 新 |
| 33 | P3 | 可维护性 | **`app` 与 `sharednew` 存在同名不同职责的 `DeviceDetailScreen`**（app 363 行平台胶水 + 编排 vs sharednew 459 行纯 UI）；`app/.../ui/settings/SettingsCard.kt`（14 行）是无害薄别名 | `app/.../ui/device/DeviceDetailScreen.kt`；`sharednew/.../ui/device/DeviceDetailScreen.kt`；`app/.../ui/settings/SettingsCard.kt` | 可读性 | app 侧改名 `AndroidDeviceDetailScreen`（对齐 `AndroidWifiRemoteScreen` / `AndroidBleShutterScreen` / `AndroidWifiRemoteControlScreen` 的既有命名）；删 `SettingsCard` 别名 | S | 新 |
| 34 | P3 | 可维护性 | **两处手写 `CompositionLocalProvider(LocalTopBarTitleOnTextLayout provides ...)`**（`SharedSettingsScreen` / `AboutScreen` / `TroubleshootingScreen` 三处各写一遍），且 `GlassPageScaffold` 无 `titleOnTextLayout` 参数；忘传 `onTextLayout` 会静默永远拿不到锚点（`report()` 第一行 `val result = layout ?: return`） | `SharedSettingsScreen.kt:19-39`（:27）；`AboutScreen.kt:87`；`TroubleshootingScreen.kt:35`；`GlassTopBar.kt:212`；`SceneTransition.kt:442-461` | 全部 Title 端点 | `GlassPageScaffold(titleEndpoint: SceneTitleEndpoint? = null)` 显式参数；加测试「登记端点必须同时传 `onTextLayout`」 | S | 新 |
| 35 | P3 | 覆盖度 | **`ActivityIndicator` 生产仅 2 处**（`TransmissionDot.kt:23`、`WifiConnectionOverlay.kt:487`）；「进行中」反馈在多数页面用 `GlassProgressCircle` / `GlassProgressLinear` 或自绘 | `AlphaMotion.kt:99-112`；`TransmissionDot.kt:23`；`WifiConnectionOverlay.kt:487`；`GlassProgress.kt:29,32,44,76,55,82` | 全部进行中状态 | 明确 `ActivityIndicator`（无限循环）与 `GlassProgress*`（真实进度）的分工并写进 cheatsheet；补齐缺失的「进行中」反馈 | S | 新 |
| 36 | P3 | 可维护性 | **`AlphaDimens` 18 个令牌中 7 个 ≤2 次引用**（`primaryButtonHeight` / `heroButtonHeight` / `dialogPadding` / `device*` 各 1 次），同时 `.dp` 裸值 644 处 —— 令牌集与实际用法脱节 | `theme/Dimens.kt`（57 行）；644 处 `.dp`（分布见 §2.6） | 全部尺寸 | 补间距刻度（`space1..space8`），把高频裸值（`8` 111 次、`12` 63 次、`4` 61 次、`16` 57 次）迁到刻度；删或保留低引用令牌由所有者定 | L | 旧（todo 74） |
| 37 | P3 | 神奇移动 | **外壳交接在本次访问内永久退休**：`rememberToolConnectionHandoff` 一旦 `key == null || !visible` 就 `retired = true`，之后即使条件恢复也不再交接 | `WifiConnectionOverlay.kt:164-186`（:179-184） | E14 | 改为「每次 `open()` 重新判定」，或把退休原因暴露给调用方 | S | 新 |
| 38 | P3 | 神奇移动 | **`ToolHandoffPage` 的 `takeOver` 每挂载只判定一次**（`remember(host, openingKey, returnKeys)`），挂载后 pending 变化不再影响 | `WifiConnectionOverlay.kt:141-158`（:150-154） | E12–E14 | 改为读 `host.pending` 的派生状态 | S（随 03） | 新 |
| 39 | P3 | 神奇移动 | **照片返回采集被任何在飞状态阻断**：`requestReturn` 的 `if (active == null && pending == null)` 让「快速连点返回」直接放弃飞行 | `PhotoFlight.kt:110-114` | E17 | 改为「打断当前飞行并从当前几何继续返回」 | M（随 01） | 新 |
| 40 | P3 | 一致性 | **`MotionTokens` 只有 3 个位移量**（`TextShift = 4.dp`、`AnchorShift = 8.dp`、`PanelShift = 12.dp`），而 `AlphaOverlayMotion.kt:139-142` 另有 `PopoverEnterShift = 6.dp` / `PopoverExitShift = 4.dp` / `DialogShift = 10.dp` / `DialogAnchorDistance = 12.dp` 四个私有位移量 + 三个缩放（0.92 / 0.94 / 0.96）+ `opaqueAt = 0.60f` | `MotionTokens.kt`；`AlphaOverlayMotion.kt:139-157,159-182` | 叠层动效 | 把这 7 个值移入 `MotionTokens`（或新增 `OverlayTokens`） | S | 新 |
| 41 | **P1** | 神奇移动 | **最坏回退是「硬切」而非「滑动」**：`AlphaNavDisplay` 命中 pending 后已把两侧置为瞬时（`:91-95` + `:136` `key(generation)`），此后 200 ms 墙钟到期清掉 pending（`SceneTransition.kt:168-177`）→ 两侧已换页，**既无飞行也无滑动**。`README.md:147` 承诺的「飞不起来就滑动落位」在导航边上不成立 | `AlphaNavDisplay.kt:91-95,136`；`SceneTransition.kt:168-177,278-281,197-201,203-207,229-238`；`docs/design/motion/README.md:147` | 全部导航边（E3–E10） | pending 阶段**不**置 `restricted`（先按 `spec.onFallback` 播放回退），只有 `start()` 真正起飞的那一帧才置瞬时；或由 `SceneTransitionHost` 暴露「pending 已过期」信号让 `AlphaNavDisplay` 补一次回退 | M | 新 |
| 42 | **P1** | 神奇移动 | **任一栈提交都会静默取消页内状态切换边的飞行**：`AlphaNavDisplay.kt:102-107` 的 `SideEffect` 取消所有未被 `keepPendingTitle` 保留的 Title 场景；清单↔设备页、设备页↔工具外壳、照片网格↔预览都不改栈，飞行期间点任何根栈入口就被取消 | `AlphaNavDisplay.kt:96-107`；`CameraDeviceManager.kt:605-619`；`DeviceDetailScreen.kt:137,179,197`；`WifiRemoteScreen.kt:855-865` | E2、E12–E14、E16–E17 | `SideEffect` 只取消「本次提交涉及的 key」的场景（按 `edgeSpec` 过滤），而不是全部 Title 场景 | S | 新 |
| 43 | **P1** | 神奇移动 | **遥控拍摄的外壳采集时机与规格不符**：`README.md:142` 写「连接成功、入口可见时才采集」，代码是点击即采集，BLE 未就绪即取消，就绪路径不重新采集（照片传输则相反，是异步就绪后才采集） | `sharednew/.../ui/device/DeviceDetailScreen.kt:356-372`；`app/.../ui/device/DeviceDetailScreen.kt:124-131,230-232`；`sharednew/.../ui/device/DeviceDetailScreen.kt:191-212`；`docs/design/motion/README.md:142` | E13（及 E12 的对照） | 两条工具边统一为「入口真正打开的那一刻采集」（由 `SceneEdgeController` 在 `open()` 内采集），或统一为点击即采集并放宽 pending 窗口 | M | 新 |
| 44 | P2 | 神奇移动 | **`sceneSubtitleSettle` 生产中已失效、`sceneBodySettle(entering = false)` 生产 0 处**：前者只在同 key 的前进向 Title 飞行期间生效（`SceneTransition.kt:601-606`），而 E1 前进已不飞（`7db76bef`）；后者 `README.md:145` 写的「返回 −8 dp → 0」只有测试覆盖 | `DeviceDetailTopBar.kt:67`；`SceneTransition.kt:574-585,588-599,601-606`；`SettingsSectionScreen.kt:35`；`TroubleshootingScreen.kt:42`；`AboutScreen.kt:94`；`SceneTransitionComposeTest.kt:683`；`docs/design/motion/README.md:145` | E1/E2、全部返回腿 | 要么把 `sceneSubtitleSettle` 接到返回腿（`entering = false`），要么删掉；`sceneBodySettle(entering = false)` 同理 | S | 新 |
| 45 | P2 | 神奇移动 | **端点 key 的相等语义三种混用**：标题 key 是 data class 且两侧各自构造（`DeviceTitleKey`，`AssociatedDevicesList.kt:32`；`CameraDeviceManager.kt:152-153`），设置 / 帮助的 key 是 `data object`（同一对象），外壳 key 是字符串拼接（`"$cameraKey/tool/photo"`） | `AssociatedDevicesList.kt:32,110`；`CameraDeviceManager.kt:152-153`；`app/.../ui/device/DeviceDetailScreen.kt:100,101`；`SceneTransition.kt:159`；`AlphaNavDisplay.kt:91-92` | 全部场景边 | `NavEdgeSpec` 统一用「由 `edgeSpec` 一处构造并同时交给源 / 目标两侧」的 key，不再由两侧各自构造或拼接 | M（随 06） | 新 |
| 46 | P2 | 一致性 | **非模态叠层清单与嵌套阻断范围未在规格中写明**：根层只有模态叠层阻断（`GlassPopover.kt:359`、`GlassSnackbar.kt:263`、`PhotoFlight.kt:180` 都是非模态，不阻断）；嵌套背景（Wi-Fi 远程页、脚手架页）下**任何**叠层条目都阻断，包括 Snackbar | `GlassOverlayHost.kt:65,329-331`；`SceneTransition.kt:334-338`；`GlassPopover.kt:359`；`GlassSnackbar.kt:263`；`PhotoFlight.kt:180`；`CapsuleDialog.kt:224`；`GlassBottomSheet.kt:74`；`WifiRemoteScreen.kt:1069`；`WifiRemoteControlScreen.kt:382`；`docs/design/motion/README.md:139` | 全部场景边 + 全部叠层 | 规格补一张「叠层类型 × 是否阻断场景」的表；或统一为「只有模态叠层阻断」（含嵌套） | S | 新 |
| 47 | P2 | 神奇移动 | **外壳端点要求连接帧是 Progress / Ready，否则 `shellKey` 为 null 并改走 `MotionEnter`** —— 外壳交接的可用范围比规格描述窄 | `WifiConnectionOverlay.kt:160-161,307,308-312,317` | E12–E14 | 把 `shellKey` 的可用帧集合写进规格；或在帧不是 Progress / Ready 时仍登记外壳（用同一几何） | S | 新 |
| 48 | P3 | 神奇移动 | **insets 变化（系统栏 / 键盘）与 viewport 变化（旋转 / 分屏）静默取消飞行**；active / pending 的 anchor 变化也静默取消 | `SceneTransition.kt:197-201,203-207,229-238`；`docs/design/motion/README.md:135` | 全部场景边 | 键盘弹出 / 旋转时改为「从当前几何继续」而非取消；至少写日志 | M | 新 |
| 49 | **P1** | 可维护性 | **两个守卫都没有任何自动触发**：`.github/` 为空（无 workflow）、`.git/hooks` 无非 sample 钩子、`core.hooksPath` 未设置、`scripts/` 内其它脚本不调用它们；`AGENTS.md` 的验证命令（4 个 gradle 任务）**不含守卫**。它们只在文档里被提到（`AGENTS.md:46,53`、`docs/design/motion/README.md:123`、`docs/design/ui-v4/README.md:124`、`ui-v5/README.md:238`、`wifi-entry/README.md:99`）→ **「基线只允许下降」「空基线只允许保持为空」全靠人记得手动跑** | `scripts/ui_style_guard.sh`；`scripts/ui_motion_guard.sh`；`.github/`（空）；`AGENTS.md:46,53` | 全部 UI 约束 | 加一个 `scripts/verify_ui.sh`（跑两个守卫 + 两个 `*_test.sh`）并写进 `AGENTS.md` 的验证命令；或加 git pre-commit 钩子 / CI workflow | S | 新 |
| 50 | P2 | 可维护性 | **动效守卫在豁免区之外已有 2 处活跃命中**：① `WifiPhotoBrowser.kt:277,279` 用 `withFrameNanos` 手写帧循环，`:280` 内联硬编码帧长 `16_666_667f`（`56.dp` / `8.dp` 也在 `:275-276` 内联）；② `WifiPhotoViewer.kt:19` 导入 `androidx.compose.animation.core.animate`，`:935-939` 页面代码直接调 `animate(0f, 1f, animationSpec = MotionTokens.spec(Pace.Medium))` 并在 `:941-943` 自管中途归零 —— 与 `docs/design/motion/README.md:45`「页面代码不得自己调用」相悖，而守卫无对应规则 | `sharednew/.../ui/remote/WifiPhotoBrowser.kt:19,273-287`；`sharednew/.../ui/remote/WifiPhotoViewer.kt:19,935-943`；`scripts/ui_motion_guard.sh:21-23,188-189`；`docs/design/motion/README.md:45` | 照片浏览 / 预览 | 守卫新增规则：页面目录（`ui/` 下除 `components/motion/` 与 `theme/MotionTokens.kt`）出现 `withFrameNanos`、挂起 `animate(`、`Animatable`、裸帧长常量即违规；两处按规则改造（① 改用 `MotionTokens` 的帧预算助手；② 抽到 `components/motion/` 的原语里） | S（规则）+ M（改造） | 新 |
| 51 | P2 | 可维护性 | **动效原语目录整体豁免是按目录前缀匹配**（`scripts/ui_motion_guard.sh:188-189`），以后放进 `components/motion/` 的任何新文件自动豁免，包括未来新增的页面级助手；而原语自身恰恰是最需要守卫的地方（`AlphaOverlayMotion.kt:96` 直接调 `animate`、`PhotoFlight.kt:244` 直接调 `Animatable.animateTo`、`SceneTransition.kt:270` 手写帧循环） | `scripts/ui_motion_guard.sh:188-189`；`AlphaOverlayMotion.kt:96`；`PhotoFlight.kt:244`；`SceneTransition.kt:270` | 动效原语 | 改为**逐文件白名单**（只豁免 `MotionTokens.kt` + 明确列出的原语文件），并给原语补一组「不得使用裸 Compose 动画 API」的元测试或 lint 规则 | S | 新（与 todo #79 同源） |
| 52 | P3 | 可维护性 | **守卫扫描范围漏掉 `app/src/debug/java/com/saschl/cameragps/ui/preview/GlassComponentsPreview.kt`**（含 `@Composable`，但不在任何 `SOURCE_DIRS`）；样式守卫正则 `Color\(0x` 在 `(` 与 `0x` 之间不允许空白，且不认 `Color.Black` / `Color(r,g,b,a)` / `parseColor` / `colorResource(` / `letterSpacing` / `lineHeight` / `.sp` | `scripts/ui_style_guard.sh:32-36`；`scripts/ui_motion_guard.sh:12-16`；`app/src/debug/java/com/saschl/cameragps/ui/preview/GlassComponentsPreview.kt` | 预览页 + 颜色 / 排版守卫 | 把 debug 预览目录纳入 `SOURCE_DIRS`（或明确豁免并写注释）；正则放宽 `Color\(\s*0x` 并补 `Color.Black` / `letterSpacing` / `lineHeight` / `.sp` | S | 新（与 todo #79 同源） |
| 53 | P2 | 一致性 | **动效原语内部有六种进度状态实现、三条「移除动画」判定、五套取消逻辑**，且 `MotionDurationScale` 被读三次、缺省值三种（`?: platformScale` 写死 `1f` / `?: 1f` / `BackdropClock.scaleFactor`） | 见 §2.3 S-9（`AlphaMotion.kt:42-65,77,151-182`；`AlphaOverlayMotion.kt:40-105`；`SceneTransition.kt:108,270-290,345`；`PhotoFlight.kt:216,240-246`；`components/motion/BackdropMotion.kt:20`；`BackdropClock.kt:120-123`） | 全部动效 | 收敛为一套 `Progress` 原语 + 一处 `MotionDurationScale` 读取 + 一套取消协议（见 §5.1） | L | 新 |
| 54 | P3 | 可维护性 | **同一令牌 / 同一语义的常量写多遍且都不在 `MotionTokens`**：容差 `0.5f`（2 处）、纳秒换算（3 处）、fps 默认 20（3 处）、`PendingWindowNanos = 200_000_000L` 等于 `MediumMs`、`PopoverExitShift` 与 `TextShift` 同值 4.dp、`DialogAnchorDistance` 与 `PanelShift` 同值 12.dp、`DialogShift = 10.dp` 与 `PanelShift = 12.dp` 同义；`ActivityPeakScale` 两种脉冲算法（三角波 `TransmissionDot.kt:29-30` vs 余弦 `WifiConnectionOverlay.kt:506-507`） | `SceneTransition.kt:705,708,709`；`PhotoFlight.kt:74-75`；`BackdropClock.kt:43,50,190`；`BackdropFrameMetrics.kt:13`；`BackdropPerfPolicy.kt:6`；`DeviceHeroLayout.kt:282`；`AlphaOverlayMotion.kt:139-142`；`TransmissionDot.kt:29-30`；`WifiConnectionOverlay.kt:506-507` | 动效原语 | 常量归入 `MotionTokens`；脉冲算法抽成 `MotionTokens.activityPulse(cycle)` 单一实现 | S | 新（与 todo #74「按角色清理重复尺寸/透明度/位移/主题别名」同源） |
| 55 | P3 | 可维护性 | **`motionPress` 三个重载服务三个调用点，public 版本是死 API**：`AlphaMotion.kt:116`（public，`pressed: Boolean`）、`AlphaMotion.kt:126`（internal，`InteractionSource`）、`AlphaOverlayMotion.kt:244`（internal，`MutableInteractionSource`）；三调用点全传 `MutableInteractionSource` → 解析到最后一个（推断）；`AlphaMotion.kt:126` 无调用者；public 版模块外 0 调用 | `AlphaMotion.kt:116,126,129`；`AlphaOverlayMotion.kt:244`；`GlassSurface.kt:227`；`CapsuleButton.kt:277`；`GlassIconButton.kt:108` | 按压动效 | 删掉 public 与 `InteractionSource` 两个重载，只留 `MutableInteractionSource` 版本并提升为 `internal` | S | 新 |
| 56 | P3 | 可维护性 | **`HostedPageMotion` 与 `AlphaPageMotion` 并存的原因只是 Kotlin `internal` 模块边界**：三个 `Hosted*` 都是单行转调，`HostedPageEnter` 只多做 RTL（`:24-27`）；app 对 `MotionEnter(` / `rememberCompositionSettled(` / `motionReplacement(` 直接调用为 0，但 sharednew 内部自己也有 1 处用 `HostedPageEnter`（`WifiConnectionOverlay.kt:155`） | `HostedPageMotion.kt:13,17-30,34`；`AlphaPageMotion.kt:25-29,52-68`；`WifiConnectionOverlay.kt:155` | 页面入场 | 把 RTL 逻辑并入 `MotionEnter`，`MotionEnter` 改 `public` 并删除 `HostedPageMotion.kt`；或保留单转调但内部也统一走同一入口 | S | 新 |
| 57 | P2 | 一致性 | **同一根目的地内的状态切换实际有 4 种配方，位移轴还不统一**：瞬时 / 200 ms + 8 dp **横向**（清单↔设备页、日期↔网格）/ 200 ms + 12 dp **纵向**（遥控选择、蓝牙快门、连接卡、浏览器骨架、控件面板）/ 标题或外壳飞行。规格 `README.md:54` 只承认「由场景交接或瞬时承担」→ **日期列表 ↔ 网格的 200 ms + 8 dp 违反规格** | `WifiPhotoBrowser.kt:382-394`（`key(datesScreen) { MotionEnter(settled, shiftX = AnchorShift * direction, shiftY = 0.dp) }`）；`CameraDeviceManager.kt:532,583`；`app/.../ui/device/DeviceDetailScreen.kt:146-175`；`WifiConnectionOverlay.kt:140-158`；`docs/design/motion/README.md:54` | 全部页内切换 | 规格补一张「页内切换 × 配方」表；统一位移轴（横向 8 dp 用于「同级切换」，纵向 12 dp 用于「面板出现」）；或把日期↔网格改瞬时 | M | 新 |
| 58 | P2 | 一致性 | **跨页反馈不一致至少 12 组**（每组两侧都有证据，见 §2.10）：Wi-Fi 连接失败有「全屏连接卡 danger 图标」与「页内 `GlassWarningCard(Error)` + Tonal 动作」两种呈现；蓝牙侧失败 4 种（结果卡 Caption / `GlassWarningCard` / 纯 danger 文字 / `CapsuleDialog` + danger 图标）；「成功」有 7 种词汇（`StatusBadge` / `StatusLine` / StepRing 对勾 / 标题+信号环 / `StatusDot` / success 文字 / 对勾图标）；「进行中」指示器 5 种；**危险确认的 `destructive` 标记不一致**（清除多选与移除/断开标了，**切换相机未标**、**开始录像无确认且按钮恒为 Danger 角色**） | `WifiConnectionOverlay.kt:392-470,516-611`；`WifiConnectFallbackContent.kt:111-145,209-239`；`DeviceHeroContent.kt:236-390`；`DeviceInfoDialogs.kt:232-261`；`BleShutterScreen.kt:230-250,272-300`；`PairingDialog.kt:204-234`；`CameraDeviceManager.kt:681-727`；`SharedPermissionContent.kt:233-250`；`SharedDeviceList.kt:314-334`；`WifiPhotoDates.kt:151-157`；`WifiPhotoBrowser.kt:502-505,916`；`LicensesScreen.kt:153-160`；`WifiRemoteControlScreen.kt:302-313,598-649,715-729`；`WifiRemoteScreen.kt:962-974` | 全部页面族 | 建立「反馈语义 → 唯一呈现」的映射表（成功 / 进行中 / 失败 / 危险确认各一种），逐页对齐；危险确认统一走 `CapsuleDialog(destructive = true)`，录像按钮补确认或明确例外 | L | 新（与 todo #65「振动/声音场景与强度」相邻） |
| 59 | P2 | 一致性 | **「保持瞬时」清单（`README.md:11`）与「原位替换」（`:31`）口径冲突，代码选了后者**：权限授予徽章切换 120 ms 上滑（`SharedPermissionContent.kt:236`）；设备页结果标题 / 回执 / 图标槽 / 徽章 / Ⓘ 内状态值均 120 ms 上滑（`DeviceHeroContent.kt:256,264,367,616`；`DeviceInfoDialogs.kt:594`）；进行中指示器的「出现」带装饰动效。**状态色本身全部瞬时、危险操作可用性无违规、实时取景帧 / 布局断点 / 滚动中的列表均无违规** | `SharedPermissionContent.kt:236`；`DeviceHeroContent.kt:256,264,367,616`；`DeviceInfoDialogs.kt:594`；`BleShutterScreen.kt:298`；`WifiConnectFallbackContent.kt:226`；`SharedBackgroundConditionRow.kt:42`；`docs/design/motion/README.md:11,31` | 权限 / 设备页 / 蓝牙快门 / 连接页 / 后台条件 | 见 Q17：要么改规格（把「状态句替换」从「保持瞬时」清单里单列为例外），要么改代码（连接生命周期与权限授予改为瞬时） | M | 新 |
| 60 | P2 | 可维护性 | **规格漂移 3 处（代码与文档互不对应）**：① `README.md:49` 把「离开相机页面」列为**栈替换瞬时**，而它根本不在导航栈里（是同一目的地内 `selectedDeviceAddress` 的计算状态，`CameraDeviceManager.kt:193-199,505-630`）；② `README.md:52` 写「FAQ → 隐私」这条边，**代码里不存在** —— 隐私只从关于页打开（`HelpScreen.kt:161-162`），FAQ 只有 2 行（`:261,270`），且 `HelpScreen.kt:204` 的 KDoc 也重复了这条不存在的边；③ `README.md:97` 把 `more_settings` 描述成页面级 `BackdropPause`，实际是叠层票据（`GlassOverlayHost.kt:345-349` + `WifiRemoteParametersSheet.kt:886`） | `docs/design/motion/README.md:49,52,97`；`CameraDeviceManager.kt:193-199,505-630`；`HelpScreen.kt:161-162,204,261,270`；`GlassOverlayHost.kt:345-349`；`WifiRemoteParametersSheet.kt:886` | 规格可信度 | 三处按代码改规格；`HelpScreen.kt:204` 的 KDoc 同步修正 | S | 新 |
| 61 | P3 | 可维护性 | **死代码**：`DeviceConnectionButton` 枚举与 `deviceConnectionButton()` 函数在 main 代码 0 引用，只有 `DeviceDetailLogicTest.kt:141-149` 引用（同文件的 `deviceConnectionStatus` 仍在 6 处 main 使用） | `sharednew/.../ui/device/DeviceDetailLogic.kt:24-43`；`sharednew/src/commonTest/.../ui/device/DeviceDetailLogicTest.kt:141-149` | 设备页 | 删除枚举 + 函数 + 对应测试；或补回生产调用 | S | 新 |
| 62 | P3 | 一致性 | **Wi-Fi 手动连接页未传 `scrollEdge = false`**，违反 `README.md:160`（「正文本身不穿过顶栏的页面传 `scrollEdge = false`，否则滚动时会在标题岛旁压暗一条没有内容的背景」）；其余同类页都传了（`BleShutterScreen.kt:188`、`RemoteControlChooserScreen.kt:78`、`WifiRemoteControlScreen.kt:793`、`SharedDevicesScreen.kt:19-45`） | `sharednew/.../ui/remote/WifiRemoteScreen.kt:1139-1152`；`docs/design/motion/README.md:160` | Wi-Fi 手动连接页 | 补 `scrollEdge = false` | S | 新 |
| 63 | P3 | 一致性 | **拨盘拖动结束后固定延时才提交业务写**：`snapshotFlow { listState.isScrollInProgress }` 停止后 `delay(DialSettleCommitMillis)`（`:862` = 120 ms）才 `onSetProperty(...)`；该延时不读动效策略，「移除动画」时仍会延时提交 | `sharednew/.../ui/remote/WifiRemoteParametersSheet.kt:529-541`（常量 `:862`） | 遥控参数面板 | 明确这是防抖还是「等动画」；若是防抖，命名与注释写清并与 `MotionTokens` 解耦；若是等动画，改为读 `LocalMotionPolicy` | S | 新 |
| 64 | P3 | 一致性 | **预览详情抽屉退场的 200 ms 内 `modalActive` 仍为 true**：背景继续对读屏隐藏、拒绝焦点，透明度趋零的遮罩仍拦截点按（属设计选择，非业务时序违规） | `sharednew/.../ui/remote/WifiPhotoViewer.kt:510-541,617-627,1324-1329` | 照片预览 | 确认是否有意；若是，在规格 §5 写明「退场期间仍持有模态」；若否，退场开始即释放模态 | S | 需所有者确认 |

---

## 5. 架构性完善方案

### 5.1 目标架构

```
L0 令牌   ui/theme/
          Color（只暴露 8 角色 + 已登记扩展，M3 字段 internal）
          Dimens（+ 间距刻度 space1..space8）
          MotionTokens（时长 / 曲线 / 位移 / 缩放 / 透明度常量，全部动效参数的唯一来源）
          Glass / Type / BackdropRibbons / BackdropGeometryTokens / Contrast / WindowClass / Theme

L1 动效 API 面（唯一）  ui/components/motion/
          MotionTokens.spec / edge(pace)            ← 唯一 spec 入口
          AlphaMotion       MotionPolicy / ProvideAlphaMotion / motionPress / motionReplacement / ActivityIndicator
          AlphaPageMotion   MotionEnter（internal）/ rememberCompositionSettled
          HostedPageMotion  HostedPageEnter / hostedContentReplacement
          AlphaOverlayMotion OverlayMotion / OverlayPanelMotion / overlayPressAnchor
          SceneTransition   ★ 唯一的共享元素宿主：SceneKind { Title, Shell, Photo }
                            capture(kind, key, direction): CaptureResult
                            rememberScene*Endpoint / scene*Endpoint / scene*Content / scene*Settle
                            fallbackRequired: State<Boolean>
          NavEdgeSpec       ★ 按边声明的转场规格（EdgeTransition / kind / key / pace / onFallback）
          BackdropClock / BackdropFrameMetrics / BackdropPerfPolicy / BackdropMotion（CompositionLocal）

L2 玻璃组件  ui/components/glass/（20 个文件，不变）
L3 页面脚手架 ui/components/page/
          GlassPageScaffold（+ titleEndpoint / snackbar / backdropPause 显式参数，不再自带 GlassBackground）
L4 共享页面族 ui/{device,devicelist,remote,settings,help,logs,permissions,welcome}（dialog/ 删除）
L5 app 胶水  app/.../ui/
          nav/AlphaNavDisplay（edgeSpec 而非 titleSceneKey；认 Shell 与 Photo）
          每栈一张 edges 表（internal + 单元测试）
          Android* 前缀的平台胶水
```

**唯一的动效 API 面**：`ui/components/motion/`。任何页面的动效都必须经由它；`MotionTokens` 是唯一参数来源（问题 40 的 7 个私有值迁入）；守卫对整个目录改为「只豁免 `MotionTokens.spec(` 的直接调用」。

**按导航边的转场规格**：`NavEdgeSpec`（§3.4.1）。所有边（含状态切换边）都从各栈的一张 `edges` 表声明，不再有散落的 `private fun *SceneKey` / `snap*` 布尔 / `ToolHandoffPage` 变体。

**统一反馈管线**：

```kotlin
// ui/components/feedback/Feedback.kt（新）
enum class FeedbackCue { Tick, Confirm, Reject, LongPress }   // 语义档位，不是 HapticFeedbackType
val LocalFeedbackEnabled = compositionLocalOf { true }
@Composable fun rememberFeedback(): Feedback                 // 触感 + 声音，UI 层只调语义档位
```

删除 6 处 `hapticsEnabled` 参数（问题 17）、把 `EventSoundPlayer` 的能力暴露给 UI 层（问题 18）、`GlassPageScaffold` 统一挂 Snackbar（问题 19）、8 个可点组件全部接 `motionPress`（问题 16）。

**单一顶栏 / 叠层入口 + 变体**：顶栏已经单一（`GlassTopBar` + 3 个薄包装，§2.4），只需让 3 个包装都登记场景端点（`RemoteLiveTopBar.kt:40`、`WifiPhotoBrowserTopBar.kt:82` 目前不登记）。叠层入口收敛为 `GlassOverlayHost` 一个（删除 `dialog/DialogHost.kt` + `DialogQueue.kt`，问题 24），`GlassPageScaffold` 不再自带 `GlassBackground`（问题 29）。

**令牌分层**：`MotionTokens`（全部动效参数） / `AlphaDimens`（+ 间距刻度） / `AlphaColors`（8 角色 + 已登记扩展） / `GlassTokens`（不变） / `AlphaType`（不变） / `AlphaShapes`（不变）。守卫覆盖：`.dp` 高频值、角色外颜色字段、M3 控件、动效 transition 默认 spec、帧循环。

### 5.2 与现状的差距

| 目标 | 现状 | 差距 |
|---|---|---|
| 唯一共享元素宿主 | `SceneTransition` + `PhotoFlight` 两套 | 删 `PhotoFlight` 的独立状态 / 叠层 / 过期 / 门控（≈150 行） |
| 按边声明的转场规格 | 3 处 key 函数 + 5 处采集 + 5 处登记 | 新增 `NavEdgeSpec`；`AlphaNavDisplay` 签名变更 |
| 唯一动效 API 面 | `MotionTokens` 只管时长曲线，pace 选择 4 处 | `MotionTokens.edge(pace)`；`NavEdgeSpec` 带 pace |
| 统一反馈管线 | 触感 4 文件 / 声音在 UI 外 / Snackbar 12 处手工 / 按压 3/8 | 新增 `Feedback`；`GlassPageScaffold` 加参数；8 个组件接 `motionPress` |
| 单一叠层入口 | `GlassOverlayHost` + `DialogHost`/`DialogQueue` | 删 90 行 + 2 个测试文件 |
| 单一顶栏入口 | 已达成 | 3 个包装补端点登记 |
| 令牌分层 | `.dp` 644 处裸值；颜色暴露整套 M3 | 间距刻度 + 迁移；M3 字段 internal |
| 守卫覆盖 | 样式 4 类模式；动效 3 类 + 整目录豁免 | 各加 2–3 类模式 + 负例 fixture |
| 测试与实现一致 | `SceneWiringComposeTest` 断言生产已关闭的行为；2/3 key 函数无测试 | 修 harness；3 张 edges 表全部加单元测试 |

### 5.3 分阶段迁移路线

每阶段文件范围互不重叠、可独立提交与验证。**不改业务时序与退出语义**（AGENTS.md 已定）。

#### 阶段 0：修正「说谎的测试与规格」（纯文档 + 测试，无生产代码改动）

- 文件：`SceneWiringComposeTest.kt`（补一个与生产接线一致的 harness，或把 `cancel()` 后的行为也断言）、`docs/design/motion/README.md:34,52,147`（E1 的「§4 标准滑动」措辞、E10 的「保持瞬时」）、`app/src/test/.../ui/nav/` 新增 `RootEdgesTest.kt` / `SettingsEdgesTest.kt`（照 `HelpNavigationEdgeTest` 形式；为此需把两个 `private fun` 改 `internal` —— 这属于本阶段的唯一生产改动，2 行）。
- 验证：`:app:testDebugUnitTest`；两个守卫脚本。
- 风险：无。**不可逆点：无。** 但这是唯一会改 `README.md` 的阶段 —— 规格措辞属所有者决定，见 §6。

#### 阶段 1：可观测性与回退语义（`SceneTransition` + `AlphaNavDisplay` 内部）

- 文件：`SceneTransition.kt`（`capture` 返回 `CaptureResult`；新增 `fallbackRequired: State<Boolean>`；统一 `Timber.i`）、`AlphaNavDisplay.kt`（**pending 阶段不再置 `restricted`** —— 只有 `SceneTransitionHost` 真正 `start()` 起飞的那一帧才把两侧置为瞬时；pending 到期 / 取消时按 `onFallback` 补一次 200/280 ms 回退，消灭问题 41 的硬切；`SideEffect` 只取消「本次提交涉及的 key」的场景，消灭问题 42）、`CameraDeviceManager.kt`（消费 `CaptureResult`，删 `snapListReturn` / `snapDeviceOpenFor` 的手工布尔）、`DeviceDetailScreen.kt`（sharednew 侧，`ToolHandoffPage` 改读 `fallbackRequired`）、`WifiConnectionOverlay.kt`（`ToolHandoffPage` / `rememberToolConnectionHandoff` / `closeToolHandoff` 改读 `fallbackRequired`，去掉 `retired` 永久退休）、`WifiRemoteScreen.kt`（`PhotoFlightOverlay` 改读 `fallbackRequired`）。
- 验证：`SceneTransitionComposeTest`、`SceneWiringComposeTest`、`ToolHandoffComposeTest`、`PhotoFlightComposeTest`、`AlphaNavDisplayTest`（需新增「pending 到期 → 播回退而非硬切」与「无关栈提交不取消页内飞行」两个用例）。
- 风险：中等偏高。`fallbackRequired` 取代 4 处手工 `snap*` 布尔，需逐个核对语义等价；`AlphaNavDisplay` 的 pending/active 判定顺序是问题 41 的核心，改动会让「飞行成功」与「回退」两条路径的时序都变。**不可逆点：无（可回退）。**

#### 阶段 2：统一反馈管线

- 文件：新增 `ui/components/feedback/Feedback.kt`；`GlassPageScaffold.kt`（+ `snackbar` / `backdropPause` 参数，**移除自带的 `GlassBackground`**）；`GlassSwitch.kt`、`GlassSelectionControls.kt`、`GlassSegmented.kt`、`GlassShutterButton.kt`、`InfoTag.kt`（接 `motionPress`）；`WifiRemoteParametersSheet.kt`、`BleShutterScreen.kt`、`WifiPhotoBrowser.kt`、`WifiRemoteControlScreen.kt`、`WifiRemoteScreen.kt`、`AndroidWifiRemoteScreen.kt`、`AndroidBleShutterScreen.kt`、`AndroidWifiRemoteControlScreen.kt`（删 `hapticsEnabled` 参数，改 `rememberFeedback()`）；`EventSoundPlayer.kt`（暴露 UI 可调用的入口）；12 个 Snackbar 挂载点（改为 `GlassPageScaffold(snackbar = ...)`）；`HelpScreen.kt`（集中 `BackdropPause` 判定）。
- 验证：两个守卫；`GlassFeedbackComposeTest`、`MotionControlComposeTest`、`MotionPolicyComposeTest`、`OverlayAnchorMotionComposeTest`、`GlassTopBarIslandComposeTest`；`docs/todo.md` 65 的验收。
- 风险：中等。移除 `GlassPageScaffold` 的 `GlassBackground` 会改变 8 个页面的取样源与叠层宿主 —— **这是本路线最大的单点风险**，建议单独一个提交并配 `GlassBackdropComposeTest` + `docs/todo.md` 67 的验收（单次 G0、源 0/1、照片零页体源）。
- **不可逆点**：移除 `GlassPageScaffold` 的 `GlassBackground` 后，若真机 Haze 采样不达标，回退成本较高（需重新调整 8 个页面的取样区）。**建议放在阶段 2 的最后一个提交，且单独可回退。**

#### 阶段 3：令牌收敛与守卫增强

- 文件：`theme/Color.kt`（M3 字段 `internal`）、`theme/Dimens.kt`（+ 间距刻度）、`theme/MotionTokens.kt`（+ 7 个叠层值）、`theme/BackdropMotion.kt` → `theme/BackdropGeometryTokens.kt`、`components/motion/BackdropMotion.kt`（不改）、`scripts/ui_style_guard.sh`（+ `.dp` 高频值 / 角色外字段 / M3 控件）、`scripts/ui_motion_guard.sh`（+ transition 默认 spec / 帧循环；`ui/components/motion/` 改为只豁免 `MotionTokens.spec(`）、`docs/ui-style-guard-baseline.txt`、`docs/ui-motion-guard-baseline.txt`、`scripts/ui_style_guard_test.sh`、`scripts/ui_motion_guard_test.sh`。
- 迁移：644 处 `.dp` 按「先高频（`8` 111、`12` 63、`4` 61、`16` 57）后低频」分批；每批之后 `--update-baseline`。
- 验证：两个守卫 + 各自 `_test.sh`；`PaletteContrastTest`、`MotionTokensTest`。
- 风险：低（纯机械），但**改动面最大**（644 + 80 处）。**不可逆点：无。** 建议拆成 4–6 个提交。

#### 阶段 4：按边声明的转场规格（`NavEdgeSpec`）

- 文件：新增 `components/motion/NavEdgeSpec.kt`；`AlphaNavDisplay.kt`（`titleSceneKey` → `edgeSpec`，认 Shell）；`MainActivity.kt`、`SettingsScreen.kt`、`HelpScreen.kt`（三张 `edges` 表，`internal`）；`SharedSettingsCard.kt`、`CameraDeviceManager.kt`、`DeviceDetailScreen.kt`（sharednew 与 app 两侧）、`WifiConnectionOverlay.kt`、`WifiRemoteScreen.kt`、`SharedDeviceList.kt`、`DeviceDetailTopBar.kt`、`SettingsSectionScreen.kt`、`AboutScreen.kt`、`TroubleshootingScreen.kt`、`RemoteLiveTopBar.kt`、`WifiPhotoBrowserTopBar.kt`（端点登记统一走 `NavEdgeSpec`）。
- 验证：3 个 edges 单元测试；`AlphaNavDisplayTest`（含 Shell 边）；`SceneWiringComposeTest`、`ToolHandoffComposeTest`、`SceneTransitionComposeTest`。
- 风险：高。`AlphaNavDisplay` 签名变更影响 3 个栈。**不可逆点：`AlphaNavDisplay` 的 API 变更 —— 但可在阶段 4 内先加 `edgeSpec` 重载、保留 `titleSceneKey` 兼容，下一阶段再删。**
- **同阶段需一并解决**：问题 43（遥控外壳采集时机统一到「入口真正打开的那一刻」，与照片传输对齐）、问题 45（key 由 `edgeSpec` 一处构造后同时交给源 / 目标两侧，不再由两侧各自构造或字符串拼接）、问题 47（`shellKey` 的可用帧集合写进 `edgeSpec` 的 `targetReady` 判定）。

#### 阶段 5：照片飞行并入 `SceneTransitionHost`

- 文件：`PhotoFlight.kt`（`PhotoFlightState` / `PhotoFlightOverlay` / `ExpirePendingRequest` 删除；`SceneKind.Photo`；`PhotoFlightRect` / `fittedImageRect` / `photoFlightRect` / `hasSamePhotoAspect` / `PhotoFlightAnchor` 保留为几何工具）、`SceneTransition.kt`（+ Photo 绘制）、`WifiRemoteScreen.kt`（删局部 `PhotoFlightState`）、`WifiPhotoBrowser.kt`、`WifiPhotoViewer.kt`。
- 验证：`PhotoFlightComposeTest`、`BrowserMotionComposeTest`、`ViewerMotionComposeTest`、`RemoteMotionComposeTest`。
- 风险：高（照片飞行有真实手感风险，`README.md:131` 已记「照片飞行的实际手感未经真机确认」）。**不可逆点：`PhotoFlight` 的独立状态机删除后，若真机手感不达标需重新实现 —— 建议保留 `PhotoFlight.kt` 的几何工具并在阶段 5 之后单独一个提交删除状态机。**

#### 阶段 6：清理死代码与噪音

- 文件：删 `SceneTransition.kt:601-606` `titleProgress`；删 `dialog/DialogHost.kt` + `dialog/DialogQueue.kt` + `DialogQueueTest.kt` + `DialogHostTest.kt`（`AssociatedDevicesList.kt:124,137` 改用 `GlassOverlay(queued = true)`）；删 `app/.../ui/settings/SettingsCard.kt`；`app/.../ui/device/DeviceDetailScreen.kt` → `AndroidDeviceDetailScreen.kt`；删 `SettingsScreen.kt:70-71,116-118` 与 `HelpScreen.kt:129-131,194-196` 的死分支；`GlassPageScaffold.kt` 加 `titleEndpoint` 显式参数（去掉 `LocalTopBarTitleOnTextLayout` 隐式通道）。
- 验证：全量单元测试 + 两个守卫。
- 风险：低。**不可逆点：删除 `DialogHost` / `DialogQueue` —— 队列语义若在别处需要，需先确认（已核实生产唯一使用点）。**

### 5.4 要新增或调整的守卫与测试

| 项 | 类型 | 内容 |
|---|---|---|
| `scripts/ui_style_guard.sh` | 增强 | + `.dp` 高频值（`8/12/16/20/24/28/32/48`）、+ 角色外颜色字段（`error` / `onSurface` / `primary` / `primaryContainer` / `background` 等）、+ M3 控件名 |
| `scripts/ui_motion_guard.sh` | 增强 | + `TRANSITION_CALLS`（`fadeIn\|fadeOut\|slideIn\|slideOut\|scaleIn\|scaleOut\|expandIn\|shrinkIn\|AnimatedVisibility\|AnimatedContent\|Crossfade` 缺 `MotionTokens.spec`）、+ `FRAME_LOOP`（`withFrameNanos` / `Animatable(` / `rememberInfiniteTransition`）、`ui/components/motion/` 改为只豁免 `MotionTokens.spec(` |
| 两个 `*_test.sh` | 增强 | 每个新模式配正反 fixture（todo 79 的验收） |
| 新守卫 `scripts/ui_scene_guard.sh` | 新增 | 「`Modifier.sceneTitleEndpoint(e)` 的调用点必须同时传 `e.onTextLayout`」；「每个 `edges` 表必须有对应单元测试」 |
| `RootEdgesTest` / `SettingsEdgesTest` | 新增 | 照 `HelpNavigationEdgeTest` 形式，覆盖双向 + 只匹配声明的边 |
| `SceneWiringComposeTest` | 修正 | 增加与生产接线一致的 harness（问题 02） |
| `AlphaNavDisplayTest` | 增强 | Shell 边瞬时 + 飞行；`edgeSpec` 的 `onFallback` 路径 |
| `GlassPageScaffoldComposeTest` | 新增 | `snackbar` / `titleEndpoint` / `backdropPause` 参数；不再自带 `GlassBackground` 后取样源为 0/1 |
| `FeedbackComposeTest` | 新增 | `LocalFeedbackEnabled = false` 时零触感零声音；各语义档位映射正确 |

### 5.5 要删除的代码

| 代码 | 行数 | 阶段 |
|---|---|---|
| `PhotoFlightState` / `PhotoFlightOverlay` / `ExpirePendingRequest` / `FlightImage` | ≈150 | 5 |
| `dialog/DialogHost.kt` + `dialog/DialogQueue.kt` + 2 个测试 | ≈90 + 测试 | 6 |
| `SceneTransition.titleProgress` | 6 | 6 |
| `ToolHandoffPage` / `rememberToolConnectionHandoff` / `closeToolHandoff` / `cancelToolHandoff`（被 `NavEdgeSpec` + `fallbackRequired` 取代） | ≈60 | 4 |
| 4 处 `snap*` 手工布尔（`CameraDeviceManager.kt:513,527,582,607-612`） | ≈20 | 1 |
| 6 处 `hapticsEnabled` 参数 + 3 处 app 胶水读取 | ≈30 | 2 |
| `app/.../ui/settings/SettingsCard.kt` | 14 | 6 |
| 2 处 `else -> throw IllegalStateException` 死分支 + 重复注释 | ≈10 | 6 |
| `theme/BackdropMotion.kt`（改名为 `BackdropGeometryTokens.kt`） | 0（改名） | 3 |
| 644 处 `.dp` 裸值中的高频部分 | 逐步 | 3 |
| 80 处角色外颜色读取 | 逐步 | 3 |

### 5.6 风险与不可逆点

1. **阶段 2 的 `GlassPageScaffold` 移除自带 `GlassBackground`** 是最大单点风险：影响 8 个页面的取样源与叠层宿主，且 `docs/todo.md` 67 明确要求「arm64 真机验 Haze 采样」。**建议单独提交、单独可回退，并等 67 完成后再做。**
2. **阶段 5 删除 `PhotoFlight` 独立状态机**：`README.md:131` 已记「照片飞行的实际手感未经真机确认」。**建议先并入宿主、保留旧文件一个版本，确认手感后再删。**
3. **阶段 4 的 `AlphaNavDisplay` 签名变更**：影响 3 个栈。建议先加 `edgeSpec` 重载并保留 `titleSceneKey` 兼容。
4. **阶段 3 的 644 处 `.dp` 迁移**：改动面最大但最机械。**建议不与其它阶段混在同一提交。**
5. **规格措辞（阶段 0）属所有者决定**：E1 的「§4 标准滑动」与 E10 的「保持瞬时」两处，改代码还是改规格需所有者定（§6）。
6. **本轮无 adb 设备**：阶段 1–5 的所有运行时行为改动都**无法在本轮验证**，只能由测试推断。`README.md:132` 已记「跨页标题飞行、外壳接管、顶栏岛式与设备页重排的帧耗时和观感未经真机确认」—— 这个缺口在阶段 1 之后会更关键。

---

## 6. 需所有者确认

以下都是 AGENTS.md 或 `docs/design/motion/README.md` 里**已定的决定**，本轮不把它们算作缺陷，但认为值得重新确认。

| # | 既有决定 | 出处 | 本轮的挑战 | 建议 |
|---|---|---|---|---|
| Q1 | 背景帧率档位约束场景交接：`fpsCap == 0` 时所有场景飞行取消 | `README.md:114,146`；`SceneTransition.kt:182`；`SceneTransitionComposeTest.kt:251` | 把**装饰性**背景的性能档位接到**主角转场**上：背景被 `BackdropPerfPolicy` 降到 `Tier.Frozen`（`BackdropPerfPolicy.kt:8`，120 s 冷却后才试播）时，用户会看到「刚才那次标题飞行不见了」，而照片飞行（`PhotoFlight.kt:166-169` 不检查 `fpsCap`）照常。**同一操作在不同边表现不同。** | 要么 `PhotoFlight` 也遵守（一致），要么场景交接不读 `fpsCap`（背景定格时仍允许 280 ms 飞行 —— 只是此时背景不动，视觉上更突兀）。**倾向：让场景交接独立于背景档位**，因为它只持续 280 ms。 |
| Q2 | 场景飞行只画一份（较大）字形 | `README.md:146`（「每窗口至多 1 次主场景、3 个语义对象、1 份移动字形」）；`SceneTransition.kt:614-632` | 两端字重 / 字距 / 字体不同时，两端各跳变一次 —— 正是「神奇移动不符合预期」的观感来源之一 | 放宽到 2 份移动字形（仅 Title 边，280 ms 内），或确认「1 份」是硬预算 |
| Q3 | 设备清单 → 设备页前进方向不飞（`7db76bef`） | `README.md:147`；`CameraDeviceManager.kt:518-525` | 前进永不飞 + 返回可能飞 = **不对称**。所有者看到的「神奇移动不符合预期」很可能就是这条最常用的边前进不飞 | 保持现状（实机首帧重的理由成立），或改为「前进飞、失败则确定性滑动」（需先解决 Q4 与问题 07） |
| Q4 | 标题端点必须单行 / 无溢出 / 无省略 | `SceneTransition.kt:449-452`；`README.md:140` | 与 `SharedDeviceList.kt:284-292` 的 `maxLines = 2` 结构冲突 → 两行设备名在清单侧永远没有锚点 | 清单行标题改单行，或端点接受多行（按首行锚点飞行） |
| Q5 | 带主题的排障深链「保持瞬时」 | `README.md:52,147` | 代码是 280 ms 滑动（`MainActivity.kt:320-325` 未传 `instantWhen`） | 改代码（加 `instantWhen`）还是改规格？**倾向改代码** |
| Q6 | 设备清单 → 设备页「按 §4 标准滑动」 | `README.md:147` | §4（`README.md:34`）是 280 ms 全宽滑入；实现是 200 ms 淡入 + 8 dp | 改规格措辞（**倾向**）还是改实现？ |
| Q7 | 设置 → 帮助 / 运行日志不飞 | `README.md:52` | 与设置 → 音效 / 电池优化 / 后台条件（都飞）形状完全相同，用户会预期一致 | 保持（无同名标题）还是接上（需要 `SharedSettingsNavRow` 传 `sceneKey` + 目的页登记端点）？ |
| Q8 | 照片飞行画在 `GlassOverlay` 里，标题 / 外壳画在 `SceneTransitionLayer` 里 | `PhotoFlight.kt:180`；`GlassBackground.kt:97` | 同一类效果两个渲染宿主，导致门控 / 层级 / 取样源都不同 | 并入 `SceneTransitionLayer`（阶段 5） |
| Q9 | 「8 个颜色角色」靠约定而非机制 | `AGENTS.md`；`theme/Color.kt:126-135` | 令牌层暴露整套 M3（≈60 字段），生产代码混用 `danger`/`error`、`accent`/`primary`、`textPrimary`/`onSurface`，角色外读取 80 次（19%） | 把 M3 字段改 `internal`（需确认哪些扩展角色要保留在公开面） |
| Q10 | 动效守卫豁免整个 `ui/components/motion/` 目录 | `scripts/ui_motion_guard.sh:188` | 守卫无法发现原语自身的回归（`AlphaOverlayMotion.kt:96`、`PhotoFlight.kt:244`、`SceneTransition.kt:270` 都在豁免区） | 改为只豁免 `MotionTokens.spec(` 的直接调用 |
| Q11 | 状态组件（`StatusBadge` / `StatusRow` / `StatusLine`）存在但几乎无人用 | `GlassStatus.kt`；`StatusRow.kt` | 生产分别只有 1 / 1 / 2 处；同类状态展示在各页自绘 | 逐页迁到组件，还是删掉没人用的变体？ |
| Q12 | `titleProgress` 死 API | `SceneTransition.kt:601-606`（生产 0 处） | —— | 直接删（**倾向**），还是接给「设置总览 / 帮助 FAQ 返回」用（`README.md:147` 说这些列表刻意不接 `sceneBodySettle`）？ |
| Q13 | 遥控拍摄「先连蓝牙，连接成功、入口可见时才采集」 | `docs/design/motion/README.md:142` | 代码是点击即采集（`sharednew/.../ui/device/DeviceDetailScreen.kt:356-372`），BLE 未就绪即取消（`app/.../ui/device/DeviceDetailScreen.kt:230-232`），就绪路径不重新采集；照片传输则是异步就绪后才采集。**两条工具边时机相反。** | 统一为「入口真正打开时采集」（**倾向**），还是统一为点击即采集并放宽 pending 窗口？ |
| Q14 | 「返回仍尝试标题飞行落回原磁贴，**飞不起来就滑动落位**」 | `docs/design/motion/README.md:147` | 在导航边上不成立：`AlphaNavDisplay` 命中 pending 后已把两侧置为瞬时，pending 200 ms 到期后是**硬切**（既无飞行也无滑动）。只有页内状态切换边靠 `snapListReturn` / `ToolHandoffPage` 才补上回退 | 改实现（pending 阶段先播回退、起飞那帧才置瞬时 —— **倾向**），还是改规格措辞？ |
| Q15 | 嵌套 `GlassBackground`（Wi-Fi 远程页）下任何叠层条目都阻断场景 | `SceneTransition.kt:334-338`；`docs/design/motion/README.md:139` | 嵌套背景其实有 11 处（8 个 `GlassPageScaffold` + 3 个业务页），不只是「Wi-Fi 远程页」；且脚手架页上的 Snackbar 也会阻断场景飞行 | 统一为「只有模态叠层阻断」（含嵌套），还是保留现行为并在规格里写清？ |
| Q16 | 「弹出：离开页 200 ms 滑出」用离场曲线 `(0.4,0,1,1)`（`Leaving`） | `docs/design/motion/README.md:34` | `SceneTransition.kt:269,286` 是唯一在**返回腿**上用 `Regular (0.4,0,0.2,1)` 而非 `Leaving` 的：`:269` 只用 pace 决定时长，`:286` 固定 `MotionTokens.Regular.transform(time)`；其余四处（`PhotoFlight.kt:240-246`、`AlphaNavDisplay.kt:145-162`、`WifiPhotoViewer.kt:1255-1267`、`AlphaOverlayMotion.kt:90-95`）返回都用 `Medium + Leaving`。`SceneTransitionComposeTest.kt:146` `returnUsesRegularCurveAndTheSameLargeGlyphAtBothEnds` 把这个行为断言为期望，**代码里没有任何注释说明原因** | 是有意（返回是「归位」不是「离场」，视觉上更柔和）→ 改规格措辞；还是遗漏 → 改实现并同步改测试？（**倾向后者**：规格与四分之四的同类实现一致，只有一处例外） |
| Q17 | 「保持瞬时：权限授予与撤回、真实进度与状态色、危险操作可用性、**前后后台与连接生命周期**…直接呈现，不做动画」（`README.md:11`）vs「状态句与标题文字用**原位替换 120 ms 上移 4 dp**」（`README.md:31`） | `docs/design/motion/README.md:11,31` | **两条规格互相抵触**，代码选了 `:31`：权限授予徽章（`SharedPermissionContent.kt:236`）、设备页结果标题 / 回执 / 图标槽 / 徽章 / Ⓘ 内状态值（`DeviceHeroContent.kt:256,264,367,616`；`DeviceInfoDialogs.kt:594`）、蓝牙快门状态行（`BleShutterScreen.kt:298`）、连接页状态行（`WifiConnectFallbackContent.kt:226`）、后台条件阶段文字（`SharedBackgroundConditionRow.kt:42`）都带 120 ms 上滑。**状态色本身全部瞬时、危险操作可用性无违规** | 哪条是本意？若 `:31` 优先 → 把「连接生命周期 / 权限授予」从 `:11` 的瞬时清单里单列为例外并写清边界；若 `:11` 优先 → 上述 6 处改为瞬时（**倾向后者**：`:11` 是原则条目，`:31` 是原语说明） |

---

## 7. 待办候选

**不写入 `docs/todo.md`**（本轮只读）。按 P1 > P2 > P3 排序，每条含「做什么 / 验收标准 / 依据位置」。

### P1

1. **统一两套共享元素系统**
   - 做什么：把 `PhotoFlight` 的状态机 / 叠层绘制 / 2 帧过期 / 门控并入 `SceneTransitionHost`（`SceneKind.Photo`），几何工具保留。
   - 验收：`PhotoFlightComposeTest` / `BrowserMotionComposeTest` / `ViewerMotionComposeTest` / `RemoteMotionComposeTest` 全过；照片与标题的待飞窗口同为 200 ms 墙钟；`fpsCap == 0` 与叠层判定在两边一致；宽高比不同时走声明式回退而非静默丢弃。
   - 依据：`SceneTransition.kt:135,137,155-179,181-183,254-291,708`；`PhotoFlight.kt:105,110,116-129,150-157,166-169,180,240-246`；`GlassOverlayHost.kt:65`；`SceneTransition.kt:337`；`WifiRemoteScreen.kt:855-865`。
2. **修正说谎的测试与规格**
   - 做什么：`SceneWiringComposeTest` 补一个与生产接线一致的 harness；`README.md:34,52,147` 修正 E1 与 E10 两处措辞（或改代码，见 §6 Q5/Q6）。
   - 验收：测试名与注释明确「生产前进不飞」；E10 的行为与规格一致（择一）；`appTitleSceneKey` / `settingsTitleSceneKey` 改 `internal` 并有单元测试。
   - 依据：`SceneWiringComposeTest.kt:75-108,239-241,281-285`；`CameraDeviceManager.kt:516-526`；`MainActivity.kt:320-325,537-543`；`SettingsScreen.kt:216-220`；`docs/design/motion/README.md:34,52,147`。
3. **`AlphaNavDisplay` 认 Shell 与 Photo**
   - 做什么：`titleSceneKey: (NavKey, NavKey) -> Any?` → `edgeSpec: (NavKey, NavKey) -> NavEdgeSpec`（先加重载保留兼容）；`:91-92` 的 kind 比较改为 `pending.kind == spec.kind`。
   - 验收：外壳交接可以发生在真正的导航边上；`AlphaNavDisplayTest` 覆盖 Shell 边瞬时 + 飞行。
   - 依据：`AlphaNavDisplay.kt:60-68,86,91-99,102-110`。
4. **key 声明收敛为各栈一张 `edges` 表**
   - 做什么：合并 3 处 key 派生、5 处前进采集、5 处返回采集、5 处端点登记到 `NavEdgeSpec`；返回方向由同一份声明派生；`openedTitle` 改为 key 匹配即记录。
   - 验收：3 张表全部 `internal` + 单元测试（照 `HelpNavigationEdgeTest`）；前进采集失败不再导致返回也没有飞行。
   - 依据：`MainActivity.kt:537-543`；`SettingsScreen.kt:216-220`；`HelpScreen.kt:207-211`；`SharedSettingsCard.kt:184-195`；`CameraDeviceManager.kt:516,517-526,610`；`DeviceDetailScreen.kt:194,360`；`WifiConnectionOverlay.kt:203`。
5. **清单行标题与端点要求的结构冲突**
   - 做什么：清单行标题改单行，或端点接受多行（按首行锚点）。
   - 验收：两行设备名在清单侧有锚点；E1 / E2 在长设备名下可飞；2× 字号与窄窗下仍可读。
   - 依据：`SharedDeviceList.kt:284-292`；`SceneTransition.kt:449-452`；`docs/todo.md` 77。
6. **消灭「硬切」回退（问题 41）**
   - 做什么：`AlphaNavDisplay` 的 pending 阶段不再置 `restricted`；只有 `SceneTransitionHost` 真正 `start()` 起飞的那一帧才把两侧置为瞬时；pending 到期 / 取消时按 `onFallback` 补一次 200 / 280 ms 回退。
   - 验收：`AlphaNavDisplayTest` 新增「pending 到期 → 播回退而非硬切」用例；飞行成功路径的时序与现在一致；`README.md:147` 的「飞不起来就滑动落位」在导航边上成立（或按 Q14 改措辞）。
   - 依据：`AlphaNavDisplay.kt:91-95,136`；`SceneTransition.kt:168-177,278-281,197-201,203-207,229-238`；`docs/design/motion/README.md:147`。
7. **栈提交不再静默取消页内飞行（问题 42）**
   - 做什么：`AlphaNavDisplay.kt:102-107` 的 `SideEffect` 只取消「本次提交涉及的 key」的场景，不再取消全部 Title 场景。
   - 验收：`AlphaNavDisplayTest` 新增「无关栈提交不取消页内飞行」用例；清单↔设备页 / 工具外壳 / 照片飞行期间点根栈入口，飞行不被取消。
   - 依据：`AlphaNavDisplay.kt:96-107`；`CameraDeviceManager.kt:605-619`；`DeviceDetailScreen.kt:137,179,197`；`WifiRemoteScreen.kt:855-865`。
8. **遥控外壳采集时机与规格对齐（问题 43）**
   - 做什么：两条工具边统一为「入口真正打开的那一刻采集」（与照片传输的 `photoReady` 路径对齐），或统一为点击即采集并放宽 pending 窗口（见 Q13）。
   - 验收：点击时 BLE 未就绪的遥控路径也有外壳飞行；`README.md:142` 与代码一致。
   - 依据：`sharednew/.../ui/device/DeviceDetailScreen.kt:356-372`；`app/.../ui/device/DeviceDetailScreen.kt:124-131,230-232`；`sharednew/.../ui/device/DeviceDetailScreen.kt:191-212`；`docs/design/motion/README.md:142`。
9. **给两个守卫一个自动触发点（问题 49）**
   - 做什么：新增 `scripts/verify_ui.sh`（跑 `ui_style_guard.sh` + `ui_motion_guard.sh --strict` + 两个 `*_test.sh`），并把它写进 `AGENTS.md` 的验证命令；或加 git `pre-commit` 钩子 / CI workflow。
   - 验收：`AGENTS.md` 的验证命令包含守卫；故意引入一处 `fontSize =` 与一处裸 `tween(` 时验证命令失败。
   - 依据：`scripts/ui_style_guard.sh`；`scripts/ui_motion_guard.sh`；`.github/`（空）；`.git/hooks`（无自定义钩子）；`AGENTS.md:46,53`。
10. **动效守卫补规则并改造 2 处活跃命中（问题 50）**
    - 做什么：守卫新增「页面目录（`ui/` 下除 `components/motion/` 与 `theme/MotionTokens.kt`）不得出现 `withFrameNanos`、挂起 `animate(`、`Animatable`、裸帧长常量」；改造 `WifiPhotoBrowser.kt:273-287`（改用 `MotionTokens` 的帧预算助手）与 `WifiPhotoViewer.kt:935-943`（抽到 `components/motion/` 的原语）。
    - 验收：守卫对这两处报违规、改造后清零；`README.md:45`「页面代码不得自己调用」由机制守住。
    - 依据：`sharednew/.../ui/remote/WifiPhotoBrowser.kt:19,273-287`；`sharednew/.../ui/remote/WifiPhotoViewer.kt:19,935-943`；`scripts/ui_motion_guard.sh:21-23,188-189`；`docs/design/motion/README.md:45`。

### P2

6. **端点失败可观测 + 声明式回退**
   - 做什么：`capture` 返回 `CaptureResult`；`SceneTransitionHost` 暴露 `fallbackRequired`；统一 `Timber.i`；删除 4 处 `snap*` 手工布尔。
   - 验收：每个取消原因有日志；`fallbackRequired` 取代 `snapListReturn` / `snapDeviceOpenFor` / `ToolHandoffPage` 的 `takeOver`；`SceneWiringComposeTest` / `ToolHandoffComposeTest` 全过。
   - 依据：`SceneTransition.kt:156-158,160,181-183,186,197,203,214,242,663-672`；`CameraDeviceManager.kt:513,527,582,607-612`；`DeviceDetailScreen.kt:137,179,197`；`WifiConnectionOverlay.kt:141-206`。
7. **统一反馈管线（触感 + 声音 + 按压 + Snackbar）**
   - 做什么：新增 `Feedback`（`LocalFeedbackEnabled` + 语义档位）；删 6 处 `hapticsEnabled` 参数；8 个可点组件全接 `motionPress`；`GlassPageScaffold` 统一挂 Snackbar；UI 层可触发声音。
   - 验收：关时零触感零声音；同一语义档位在各页一致；`GlassPageScaffold` 提供的挂载点覆盖 12 个页面。
   - 依据：`WifiRemoteParametersSheet.kt:471,478,521,522,776,777`；`BleShutterScreen.kt:112,129,223`；`WifiPhotoBrowser.kt:186,250,252,357`；`WifiRemoteControlScreen.kt:166,348,390,479,488,549,558,654,661,719,733,746`；`GlassSwitch.kt` / `GlassSelectionControls.kt` / `GlassSegmented.kt` / `GlassShutterButton.kt:58,77` / `InfoTag.kt`；12 处 `GlassSnackbarHost`；`EventSoundPlayer.kt:33`；`docs/todo.md` 65。
8. **守卫增强**
   - 做什么：样式守卫加 `.dp` 高频值 / 角色外颜色字段 / M3 控件；动效守卫加 transition 默认 spec / 帧循环，并把 `ui/components/motion/` 的豁免收窄到 `MotionTokens.spec(`；新增 `ui_scene_guard.sh`（端点必须配 `onTextLayout`）。
   - 验收：两个 `*_test.sh` 有正反 fixture；两基线保持空；能抓真实 `TextButton` / 无策略动画；注释与受控原语不误报。
   - 依据：`scripts/ui_style_guard.sh:28-38`；`scripts/ui_motion_guard.sh:21-23,188`；`docs/todo.md` 79。
9. **颜色令牌收敛**
   - 做什么：M3 字段改 `internal`，只暴露 8 角色 + 已登记扩展；迁移 80 处角色外读取（`error` → `danger`、`onSurface` → `textPrimary`、`primary` → `accent` 等）。
   - 验收：`PaletteContrastTest` 不放宽；角色外读取为 0 或全部在已登记白名单内。
   - 依据：`theme/Color.kt:20-136,126-135`；`docs/todo.md` 74。
10. **间距刻度与 `.dp` 迁移**
    - 做什么：`AlphaDimens` 加 `space1..space8`；按高频优先（`8` 111 次、`12` 63、`4` 61、`16` 57）分批迁移 644 处裸值。
    - 验收：高频值只通过令牌出现；守卫能抓新增裸值；亮暗与三类窗的几何不变。
    - 依据：`theme/Dimens.kt`（18 个令牌，7 个 ≤2 次引用）；644 处 `.dp`；`docs/todo.md` 74。
11. **`GlassPageScaffold` 不再自带 `GlassBackground`**
    - 做什么：移除 `GlassPageScaffold.kt:62` 的 `GlassBackground`（或让 `nested` 只对真正的嵌套背景为真）。
    - 验收：根 / 嵌套 / 转场 / 无宿主四种树一次 G0、源 0/1、照片零页体源；任何脚手架页的非模态叠层不再取消场景飞行。
    - 依据：`GlassPageScaffold.kt:62`；`GlassBackground.kt:63-66`；`SceneTransition.kt:337`；`docs/design/motion/README.md:139`；`docs/todo.md` 67。
12. **叠层入口收敛**
    - 做什么：删 `dialog/DialogHost.kt` + `dialog/DialogQueue.kt` + 2 个测试，`AssociatedDevicesList.kt:124,137` 改用 `GlassOverlay(queued = true)`。
    - 验收：设备信息对话框行为不变；焦点逐层还焦仍过 `GlassOverlayFocus` 测试。
    - 依据：`GlassOverlayHost.kt:61-77,329,335,342`；`dialog/DialogHost.kt:9,18-31,34-47`；`dialog/DialogQueue.kt`；`AssociatedDevicesList.kt:124,137`。
13. **状态组件落地**
    - 做什么：逐页盘点自绘状态展示并迁到 `StatusBadge` / `StatusLine` / `StatusRow`；或删掉没人用的变体。
    - 验收：同类状态展示只有一种实现；或组件库不再保留生产 0–2 处引用的变体。
    - 依据：`SharedPermissionContent.kt:240`；`DeviceHeroContent.kt:509,513,514`；`WifiConnectFallbackContent.kt:230`；`BleShutterScreen.kt:293`；`GlassStatus.kt:52,87,99,155,186,208`；`StatusRow.kt:42,55,61,67,74,89,142`。
14. **`pace` 选择收敛**
    - 做什么：`MotionTokens` 暴露 `edge(pace)`；`NavEdgeSpec` 带 pace；4 处各自实现改为读同一处。
    - 验收：前进 280 / 返回 200 / 叠层 enter tall 280 short 200 / exit tall 200 short 120 只有一处定义。
    - 依据：`SceneTransition.kt:254-291`；`PhotoFlight.kt:240-246`；`AlphaNavDisplay.kt:145-162`；`AlphaOverlayMotion.kt:90-95`。
15. **两张同名 `BackdropMotion.kt` 改名**
    - 做什么：`theme/BackdropMotion.kt` → `theme/BackdropGeometryTokens.kt`。
    - 验收：grep `BackdropMotion` 只命中 `components/motion/` 一处。
    - 依据：`components/motion/BackdropMotion.kt`（49 行）；`theme/BackdropMotion.kt`（70 行）。

### P3

16. **删死代码**：`SceneTransition.titleProgress`（`:601-606`）；`SettingsScreen.kt:70-71,116-118` 与 `HelpScreen.kt:129-131,194-196` 的 `else -> throw` 死分支 + 重复注释；`app/.../ui/settings/SettingsCard.kt`（14 行薄别名）。
17. **app 侧同名文件改名**：`app/.../ui/device/DeviceDetailScreen.kt` → `AndroidDeviceDetailScreen.kt`（对齐 `AndroidWifiRemoteScreen` / `AndroidBleShutterScreen` / `AndroidWifiRemoteControlScreen`）。
18. **`GlassPageScaffold` 显式 `titleEndpoint` 参数**：去掉 `LocalTopBarTitleOnTextLayout` 隐式通道（`GlassTopBar.kt:212`；`SharedSettingsScreen.kt:27`；`AboutScreen.kt:87`；`TroubleshootingScreen.kt:35`）。
19. **集中 `BackdropPause` 判定**：`HelpScreen.kt:139,168,180,185,190` 的 5 次 `BackdropPause("help")` 改为按目的地类型判定一次。
20. **设置子栈接线统一**：`SettingsScreen.kt:94-114,199-208` 的 2 套机制（`LocalSettingsSectionSceneKey` vs 直接 `sceneKey` 参数）统一。
21. **`MotionTokens` 收编叠层私有值**：`AlphaOverlayMotion.kt:139-157,159-182` 的 `PopoverEnterShift` / `PopoverExitShift` / `DialogShift` / `DialogAnchorDistance` / 0.92 / 0.94 / 0.96 / `opaqueAt = 0.60f`。
22. **外壳交接的永久退休改为可恢复**：`WifiConnectionOverlay.kt:164-186`（`:179-184` `retired = true`）。
23. **`ToolHandoffPage` 的 `takeOver` 改为响应式**：`WifiConnectionOverlay.kt:141-158`（`:150-154` 每挂载只判定一次）。
24. **照片返回采集不再被在飞状态阻断**：`PhotoFlight.kt:110-114`（改为打断当前飞行并从当前几何继续）。
25. **`ActivityIndicator` 与 `GlassProgress*` 的分工写进 cheatsheet**：`AlphaMotion.kt:99-112`（生产 2 处）vs `GlassProgress.kt:29,32,44,76`（生产 20+ 处）。

---

## 8. 附录

### 8.1 子任务清单

| 分区 | 状态 | taskId 后缀 | 备注 |
|---|---|---|---|
| A 动效核心与令牌 | **已完成** | `9f49f3bd-64b5-4e18-9bdb-68ed73e47026` | 自述全程只读、未跑构建/测试/scripts。本人**逐条复核后采纳**的：六种进度状态实现、三条「移除动画」判定（`MotionDurationScale` 读三次、缺省值三种）、五套取消逻辑、`SceneTransition` 是唯一返回腿用 `Regular` 而非 `Leaving`（**本人读码确认** `SceneTransition.kt:269,286`，并新增 Q16）、重复常量清单、`motionPress` 三重载与 public 死 API（**本人 grep 确认**）、`ActivityPeakScale` 两种脉冲算法（**本人读码确认**）、`HostedPageMotion` 并存原因只是 `internal` 模块边界、动态背景闸门与 `OverlayPauseTicket` 第二条暂停路径（**本人 grep 确认** → 暂停点 13 处 / 8 reason）。已写入 §2.3 S-4 / S-9、§2.5、§4（问题 53–56）、§6 Q16。A 列出而本人**未复核、未写入报告**的不确定点：`motionPress` 重载解析未编译验证；AGENTS.md 的「非常驻页」「隐私进入即停」在代码里找不到对应闸门（`BackdropPlayback` 无 resident 字段 `BackdropClock.kt:19-26`，唯一线索是 `BackdropFrameMetrics.kt:101` 注释）；`WifiPhotoViewer.kt:1255-1267` / `WifiConnectionOverlay.kt:308-312` / `SharedFaqRow.kt:61-67` 的 token 只给范围；glass 的 196 处裸 dp 未逐行区分「动效几何」与「布局尺寸」；`platformScale = 1f` 写死后移除动画识别完全依赖 `MotionDurationScale` 在协程上下文（推断在 Android 成立）；未确认是否有测试断言 `HostedPageEnter(shiftFromEnd = false)` 与 `MotionEnter` 等价；`SceneTransitionHost.active` / `pending` 的 getter 声明行未定位。A 的调用点计数与本人略有出入（`MotionEnter` 29+`HostedPageEnter` 10、`motionReplacement` 57+3、`captureTitle` 4），报告沿用本人数字。 |
| B 场景飞行与导航图 | **已完成** | `987cba6f-f2b5-4e1d-b3c6-4a9def179a7d` | 自述全程只读、未跑构建/测试/scripts。结论与本人独立读码**互相印证**的有：带主题排障深链是滑动而非瞬时、`7db76bef` 未改 `AlphaNavDisplay.kt`、`PhotoFlight` pending 仍是 2 帧、生产 0 处传 `instantWhen`、三个 `AlphaNavDisplay` 实例、Wi-Fi 远程页不是嵌套 NavDisplay。B 独有、本人**复核后采纳**的：R7 / R8 / R9 / R10 四条根因、问题 41–48、Q13–Q15、E19–E23 五条根栈边、取消路径清单 C1–C19（见 §3.3、§4、§6）。B 列出而本人**未复核、未写入报告**的不确定点：带主题深链是文档过期还是漏传 `instantWhen`；遥控采集时机未实机验证；`SharedSettingsCard.kt:167-179` 在滚动恢复首帧是否读到偏低 `titleTop`；`DeviceTitleKey` 两侧相等依赖 `titleKey` 得到同一 association；`MainActivity.kt:470-506` 的 Welcome 重显栈操作未读；`EnhancedLocationPermissionBox` 是否产生模态叠层未确认。 |
| C 叠层与反馈管线 | **失败** | `57b34c46-5ba6-4f85-9edb-b6db7369fbd7` | `您的账户已达到速率限制，请您控制请求频率`；**由本人自查替代**（§2.3 S-6、§2.5） |
| D 组件库覆盖度 | **失败** | `2a4546b5-39ec-412b-9d16-fbf70e0501a8` | 同上；**由本人自查替代**（§2.4、§2.6） |
| E 页面族一致性 | **已完成** | `beca0423-3588-47f3-ac32-b60bc2b12612` | 自述只读、未跑构建/测试/scripts。本人**逐条复核后采纳**的：4 种页内切换配方与位移轴不统一（**本人读码确认** `WifiPhotoBrowser.kt:382-394` 的 `MotionEnter(shiftX = AnchorShift * direction)`）、12 组跨页反馈不一致（**本人抽验**第 1/2/4/6/12 组）、「保持瞬时」与「原位替换」口径冲突（**本人读码确认** `DeviceHeroContent.kt:256,264` 与 `SharedPermissionContent.kt:236` 的 `motionReplacement`，并新增 Q17）、规格漂移 3 处（**本人读码确认** `README.md:49,52,97` 与 `HelpScreen.kt:161-162,204,261,270`）、死代码 `DeviceConnectionButton` / `deviceConnectionButton`（**本人 grep 确认** main 0 引用，仅 `DeviceDetailLogicTest.kt:141-149`）、`scrollEdge = false` 漏传（**本人读码确认** `WifiRemoteScreen.kt:1139-1152`）、拨盘固定 120 ms 延时提交（**本人读码确认** `WifiRemoteParametersSheet.kt:529-541`）、预览抽屉退场期间仍持模态、**以及 5 条正面结论**（业务时序未被动画拖延、`BackdropPause` 与规格 §7.3 逐条一致、照片族符合规格 §6、状态色全部瞬时、设备页五层切分清楚）—— 已写入 §2.10、§4（问题 57–64）、§6 Q17。**本人裁决否定的 2 条**：① E §9.2 称「清单 → 排障（无主题）`MainActivity.kt:537-542` 返回了键」——**错**，`appTitleSceneKey` 要求 `from == Help` 或 `from == guide`，清单（Devices）→ `Troubleshooting()` 返回 **null** → 280 ms 滑动（本人读 `MainActivity.kt:537-542` 确认，报告 E19/E20 行以本人结论为准）；② E §2.1 称「13 处、7 个 reason」但其自身清单只有 12 处 `BackdropPause` 调用 —— 准确表述是 **12 处 `BackdropPause`（7 个 reason）+ 1 处叠层票据（`more_settings`）= 13 个暂停点 / 8 个 reason 字符串**（见 §2.5）。E 列出而本人**未复核、未写入报告**的不确定点见 §8.3。 |
| F 守卫、测试与规格 | **已完成** | `b4f0dd45-f7e3-404e-99b7-de7fb6ad35a2` | 自述只读、未跑 gradle/scripts（只 `cat` 守卫脚本）。本人**复核后采纳**的：两个守卫都没有自动触发（**本人核实** `.github/` 为空、`.git/hooks` 无非 sample 钩子、`core.hooksPath` 未设置、`scripts/` 不调用 → 问题 49）、`GlassComponentsPreview.kt` 不在任何 `SOURCE_DIRS`（→ 问题 52）、样式守卫正则盲区（`Color\(0x` 不允许空白、不认 `Color.Black` / `Color(r,g,b,a)` / `parseColor` / `colorResource(` / `letterSpacing` / `lineHeight` / `.sp` → 问题 52）、M3 `Scaffold(` 生产 7 处（**本人 grep 确认** → §2.7 脚注）、上轮 `docs/ui-review-2026-12-m4.md:111` 所指 `DeviceListLayout.kt` 的 M3 `TextButton` 在 HEAD 已是 `CapsuleButton`（`DeviceListLayout.kt:47-48,62`，提交 `8da538c4`）。F 指出而本人**独立发现并确认**的：动效守卫在豁免区外已有 2 处活跃命中（`WifiPhotoBrowser.kt:277,279,280` 手写帧循环 + 内联 `16_666_667f`；`WifiPhotoViewer.kt:19,935-943` 页面直接调 `animate`）→ 问题 50。F 未执行守卫脚本（本人已执行，硬数据见 §2.7）。 |

**本报告的结论来源**：A / B / E / F 四个分区已完成，其结论经本人逐条复核后采纳（与本人独立结论一致的部分互相印证，独有的部分标注为「复核后采纳」并给出证据行号；**E 有 2 条经本人裁决否定**，见 §8.1 E 行）；C / D 两个分区因速率限制失败，其覆盖范围全部由本人读码、grep 与运行守卫脚本补齐，**未转述任何未复核的子代理结论**。各子代理自述的不确定点一律未写入报告正文，只列在 §8.3。

### 8.2 本人读过的文件

**全文读**：`sharednew/.../ui/theme/Theme.kt`（55）、`theme/Color.kt`（344）、`theme/MotionTokens.kt`（63）、`theme/Dimens.kt`（57）、`components/motion/SceneTransition.kt`（718）、`AlphaMotion.kt`（189）、`AlphaPageMotion.kt`（68）、`HostedPageMotion.kt`（34）、`AlphaOverlayMotion.kt`（280）、`PhotoFlight.kt`（247）、`BackdropPerfPolicy.kt`（117）、`components/glass/GlassBackground.kt`（222）、`components/page/GlassPageScaffold.kt`（86）、`app/.../ui/nav/AlphaNavDisplay.kt`（250）、`app/.../ui/HelpScreen.kt`（1–289）、`app/.../ui/settings/SettingsScreen.kt`（50–229）、`sharednew/.../ui/remote/WifiConnectionOverlay.kt`（140–269）、`scripts/ui_style_guard.sh`、`scripts/ui_motion_guard.sh`、`docs/todo.md`、`docs/design/motion/README.md`（grep 关键行）。

**段落读**：`sharednew/.../ui/device/DeviceDetailScreen.kt`（137–415）、`device/DeviceDetailTopBar.kt`（38–67）、`devicelist/SharedDeviceList.kt`（104–292）、`settings/SharedSettingsCard.kt`（150–227）、`settings/SharedSettingsScreen.kt`（19–39）、`dialog/DialogHost.kt`（1–47）、`components/glass/GlassOverlayHost.kt`（61–77,329–342）、`theme/Glass.kt`（19–191）、`components/motion/BackdropMotion.kt`（两份）、`app/.../ui/device/CameraDeviceManager.kt`（505–631）、`app/.../ui/AssociatedDevicesList.kt`（110–137）、`app/.../ui/TroubleshootingScreen.kt`（29–42）、`app/.../ui/about/AboutScreen.kt`（87–95）、`sharednew/.../ui/remote/WifiRemoteScreen.kt`（763–1070，grep + 段落）、`sharednew/src/androidHostTest/.../SceneWiringComposeTest.kt`（74–330）、`app/src/androidTest/.../AlphaNavDisplayTest.kt`（331–400）。

**运行**：`bash scripts/ui_style_guard.sh`（退出 0，142 文件，0 违规）、`bash scripts/ui_motion_guard.sh --strict`（退出 0，141 文件，0 违规，隐式 spring 0 处）。**未运行 gradle 构建或测试。**

**grep 全量统计**：M3 / foundation 控件（0 处生产命中）、`AlphaTheme.colors` 读取分布（332 角色内 / 80 角色外）、`.dp` 分布（644 处）、`AlphaType.*`（247 次）、`AlphaDimens` 引用（18 个令牌）、组件库使用矩阵、`GlassBackground` / `GlassTopBar` / `GlassSnackbarHost` / `BackdropPause` / `HostedPageEnter` / `MotionEnter` / `motionReplacement` / `sceneBodySettle` / `sceneSubtitleSettle` / `titleProgress` / `motionPress` / `LocalHapticFeedback` / `captureTitle` / `captureShell` 调用点、`SharedTransitionLayout` / `sharedElement` / `sharedBounds` / `animateBounds` / `LookaheadScope` / `movableContent`（0 处）。

### 8.3 未覆盖范围

1. **真机 / 模拟器行为**：本轮无 adb 设备。所有运行时陈述（帧耗时、飞行是否真的发生、端点是否及时就绪、Haze 采样）都是**推断**。`README.md:131-132` 已自述多处未经真机确认。
2. **未读全文的大文件**：`WifiPhotoViewer.kt`（2130）、`WifiRemoteParametersSheet.kt`（1101）、`WifiPhotoBrowser.kt`（1030）、`WifiRemoteControlScreen.kt`（829）、`DeviceHeroContent.kt`（662）、`DeviceInfoDialogs.kt`（720）、`GlassTopBar.kt`（632）、`GlassOverlayHost.kt`（541）、`GlassOverlayFocus.kt`（378）、`PairingDialog.kt`（306）、`PermissionBox.kt`（250）、`BackdropClock.kt`（200）、`BackdropFrameMetrics.kt`（209）、`GlassBackdrop.kt`（42）、`BackdropGeometry.kt`（273）。这些文件只做了 grep 定位与段落读，**未做逐行评审** —— 上轮评审（`docs/ui-review-2026-12-m4.md`）已覆盖其页面级问题，本轮不重复。
3. **未运行的测试**：全部 `androidHostTest` / `commonTest` / `app` 单元测试未运行（按要求不跑 gradle）。测试断言的内容由读测试源码推断。
4. **未评审的文档**：`docs/ui-audit-2026-11.md`、`docs/glass-material-notes.md`、`docs/design/ui-v3` / `ui-v4` / `ui-v5`、`docs/ui-components-cheatsheet.md`（只 grep 了守卫章节与顶栏段）、`docs/wifi-architecture.md`、`docs/privacy.md`。`docs/ui-review-2026-12-m4.md`（上轮）未逐条复核，仅按任务说明假定其 S1–S20 已在 `8da538c4` / `d1e9c05b` 落地。
5. **未覆盖的模块**：`sharednew` 的非 UI 部分（ViewModel、仓储、平台 expect/actual）、`app` 的 service / utils / pairing 业务逻辑、`heif` 模块。`CameraDeviceManager.kt`（747）、`PairingAttempt.kt`（379）、`PairingManager.kt`（377）只做了行数与 grep 定位。
6. **未验证的推断**：问题 02 的「所有者看到的『不达预期』部分来自测试给出的错误保证」是推断（无法确认所有者实际观察到的是哪条边）；问题 29 / 46 的「任何脚手架页的非模态叠层都会取消场景飞行」是代码推断（`blocksScene` 在 `nested = true` 时含非模态），未在真机复现；问题 41 的「pending 到期后是硬切」由 `AlphaNavDisplay.kt:91-95,136` 与 `SceneTransition.kt:168-177` 的时序推断，未在真机复现；问题 43 的「点击时 BLE 未就绪的遥控路径没有外壳飞行」是推断（未实机验证）；问题 55 的「三调用点解析到 `AlphaOverlayMotion.kt:244`」按 Kotlin 最具体重载规则推断，未编译验证。
7. **子代理 B 未复核的不确定点**（未写入报告正文）：带主题排障深链是文档过期还是漏传 `instantWhen`；`SharedSettingsCard.kt:167-179` 在滚动恢复首帧是否读到偏低 `titleTop`；`DeviceTitleKey` 两侧相等依赖 `titleKey` 得到同一 association；`MainActivity.kt:470-506` 的 Welcome 重显栈操作未读；`EnhancedLocationPermissionBox` 是否产生模态叠层未确认。
8. **子代理 A 未复核的不确定点**（未写入报告正文）：`AGENTS.md` 的「非常驻页」与「隐私进入即停」在代码里找不到对应闸门 —— `BackdropPlayback` 无 resident 字段（`BackdropClock.kt:19-26`）、全仓无 privacy 相关 `BackdropPause` / `allow` / `pause`，唯一线索是 `BackdropFrameMetrics.kt:101` 的注释 "an entering resident page can pause first"。**若所有者认为这两条规则已实现，需要指出实现位置**；否则它们目前只是文档承诺。另有：`WifiPhotoViewer.kt:1255-1267` / `WifiConnectionOverlay.kt:308-312` / `SharedFaqRow.kt:61-67` 的 token 行号只给范围；glass 的 196 处裸 dp 未逐行区分「动效几何」与「布局尺寸」；`platformScale = 1f` 写死后「移除动画」识别完全依赖 `MotionDurationScale` 存在于协程上下文（推断在 Android 成立）；未确认是否有测试断言 `HostedPageEnter(shiftFromEnd = false)` 与 `MotionEnter` 等价；`SceneTransitionHost.active` / `pending` 的 getter 声明行未定位。
9. **子代理 A 的调用点计数与本人略有出入**（报告沿用本人 grep 数字）：`MotionEnter` 29 + `HostedPageEnter` 10 = 39（本人 ≈30 + 8）；`motionReplacement` 57 + 3 = 60（本人 ≈70）；`captureTitle` 4（本人 3 + `captureNavigationTitleOnBack`）；`sceneTitleEndpoint` 6 / `rememberSceneTitleEndpoint` 7 / `sceneBodySettle` 3 / `sceneShellEndpoint` 2 / `sceneSubtitleSettle` 1 / `sceneShellContent` 1；`rememberCompositionSettled` 19 + `rememberHostedPageSettled` 5；`rememberEnterProgress` 直接用 3 处（`SharedFaqRow.kt:59`、`WifiPhotoViewer.kt:1487`、`WifiRemoteControlScreen.kt:414`）；`rememberReplacementProgress` 直接用 5 处；`ActivityIndicator` 4 处。差异来自是否计入测试与定义文件，不影响结论。
10. **子代理 E 未复核的不确定点**（未写入报告正文）：`7db76bef` 标题写 slide 而代码是 200 ms 淡入 + 8 dp，未在真机确认是否有别处补了滑动；嵌套两层 `HostedPageEnter` 同时为 true 时入场是否叠加（`CameraDeviceManager.kt:583` + `app/.../ui/device/DeviceDetailScreen.kt:197`）未实测；跨 `GlassOverlayHost` 的模态焦点 gating 未验证（嵌套 `GlassBackground` 各建宿主，设备页路径上有 2–3 层）；属性写入失败的呈现未找到（`WifiRemoteParametersSheet.kt:1010-1101` 只有写入中转圈与禁用）；关联请求进行中的指示未找到（`ScanForDevicesMenu.kt` 只有结果回调）；`DownloadProgressCapsule` 的取消控件形态未逐行读；`WithWifiLabelMotion`（`WifiPhotoTopBar.kt:180-190`）的效果为推断（同标签刷新时临时置 `reduced = true`，疑为让计数刷新不重放标题动效）；照片返回用 `Leaving` 曲线而规格只对标题规定「返回不用 Leaving」，属规格含糊。
