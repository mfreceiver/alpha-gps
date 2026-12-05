# 动效标准、动态背景与场景交接（v0.12.0 / v0.13.0）

本文件是 AlphaGPS 全应用动效与动态背景的文字规格（v0.12.0 起；v0.13.0 新增第 10 节「场景级连贯动效」与第 11 节「顶栏岛式」），取代开发期间的设计提案。颜色、材质与背景母版见 [ui-v5](../ui-v5/README.md)；设备页结构见 [ui-v4](../ui-v4/README.md)；其余页面版面见 [ui-v3](../ui-v3/README.md)。只描述动效与背景的运行规则，不改任何页面的版面与颜色。

## 1. 原则

- **少量通用动效，各处只是组合使用。** 所有装饰动效由八个原语组合而成（§3），不再为某个页面单独发明一段动画。
- **对象连续。** 同一个东西换位置时是它自己在动（名称从你点的那一行飞到页首、按钮展开成连接卡），不是旧页淡出、新页淡入；拿不到两端时走该边声明的回退；被打断或系统移除动画时立即呈现终态（§10）。
- **只动绘制层。** 动画进度只在 `graphicsLayer {}`、`drawBehind {}` 等绘制阶段读取；不逐帧改 `width` / `height` / `padding` / `offset(Dp)`，不用 `animateContentSize` / `expandVertically` / `shrinkVertically`。布局在 t=0 即最终位置与尺寸。
- **错开一律 0 ms。** 子树随父容器出现时直接到终态，不做逐项入场。
- **保持瞬时。** 权限授予与撤回、真实进度与状态色、危险操作可用性、前后台与连接生命周期、实时取景帧、敏感值隐藏、布局断点、滚动中的列表 —— 直接呈现，不做动画。权限授予徽章也立即显示。状态句是例外，保留 120 ms / 4 dp 的上移替换。
- **系统「移除动画」时直接呈现目标状态**（`animator_duration_scale = 0`）；业务时限（Wi-Fi 就绪保持 400 ms、批量结果 5 s、tooltip、Snackbar 驻留）用原时钟，不随动效缩放。
- **动效不改变业务时序。** 离页、断开、取消、释放都在提交帧立即发生，不等动画结束；退出语义（根页 Back / 划卡 = 明确退出）不变。

## 2. 时间与曲线

| 名称 | 值 | 用途 |
| --- | --- | --- |
| 短 `Pace.Short` | 120 ms | 按下 / 释放、原位替换、小元素退场 |
| 中 `Pace.Medium` | 200 ms | 卡片 / 菜单 / 提示入场、指示器换位、页面与高面板退场 |
| 长 `Pace.Long` | 280 ms | 页面推进、照片放大、高面板入场 |
| 活动周期 | 1200 ms | 不确定进度的开口弧与脉冲 |

曲线：常规 `(0.4, 0, 0.2, 1)`（入场、按下与释放、指示器；同名标题与外壳的前进 **和返回** 也用这一条——返回是同一个对象在往回飞，不是退场）；离场 `(0.4, 0, 1, 1)`（叠层与页面的退场、面板与遮罩共用同一进度，不随关闭方式——点外部、返回键、选中一项——变化）；线性（直接输入、测量值、重复相位）。页内内容被移除没有曲线：调用方停止组合，布局同帧收拢。位移上限：文字基线 4 dp、锚点菜单 / 行 / 提示 8 dp、中央对话框与单目标入场 12 dp；按压缩放 1 ↔ 0.97。全部定义在 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/theme/MotionTokens.kt` 的 `object MotionTokens`，`MotionTokens.spec(pace, easing, remaining)` 生成 TweenSpec。

`ProvideAlphaMotion(visible, platformScale)` 从 Compose 效果上下文统一读取 `MotionDurationScale`，缺少该元素时使用 `platformScale`。场景宿主和背景时钟通过 `LocalMotionPolicy.current.scale` 读取当前倍率，倍率归零时可在重组提交前停止。

## 3. 八个原语与代码落点

| 原语 | 做法 | 助手 |
| --- | --- | --- |
| 显隐 | 页内内容出现时 200 ms 淡入 + 最多 8 / 12 dp 位移，布局当帧到位；**没有页内退场**（调用方停止组合，布局同帧收拢）。展开说明文字用绘制层淡入和位移（200 ms、4 dp），链接热区保持在最终位置。含控件的整块仍用 `MotionEnter`。叠层由宿主负责进退场（§5） | `rememberCompositionSettled()` + `MotionEnter(settled, shiftX, shiftY)`，说明文字用 `Modifier.motionTextReveal(settled)`（`ui/components/motion/AlphaPageMotion.kt`；app 侧同义封装 `HostedPageEnter` / `rememberHostedPageSettled`，同文件） |
| 原位替换 | 新内容当帧出现，120 ms 内上移 4 dp 归位；旧内容当帧移除（不留退场文字，页内没有退场）；首次组合不起动画；再次变化立即到位。「替换」只有三种被认可的视觉，同类操作不得各用一种：状态句与标题文字用这一种（上移 4 dp）；槽位内容（连接步骤、下载槽）用 120 ms 交叉淡入，旧内容同样当帧消失；提示条换消息保留文字滑入 / 退场（§5） | `Modifier.motionReplacement(key)`（`AlphaMotion.kt`） |
| 按压 | 120 ms 到 0.97、抬起 120 ms 回 1；停用态不缩放 | `Modifier.motionPress(interaction, enabled)` |
| 指示器定位 | 选中块 / 滑块 / 胶囊高亮 200 ms 移到目标，只动图层或画布 | `rememberMotionFloat(target, Pace.Medium, label)` + `graphicsLayer` / Canvas |
| 空间转场 | 页面推进：新页 280 ms 全宽滑入、旧页静止并逐帧裁剪；弹出：离开页 200 ms 滑出、下层页随之揭开；受限路由两侧瞬时（销毁旧业务树）；单目标入场：页内切换用 200 ms `Medium` / `Regular` 淡入，配合纵向 12 dp 或横向 8 dp 位移；照片飞行见 §6 | `app/.../ui/nav/AlphaNavDisplay.kt`（边表 `AppTransitions.kt`）、`MotionEnter` |
| 手势跟随 | 底部面板拖拽与进退场共用同一个进度，松手按剩余距离 × 200 ms | `ui/components/motion/AlphaOverlayMotion.kt` 的 `OverlayMotion` |
| 进度与活动 | 确定进度直接画；不确定进度为单色开口弧（1200 ms / 圈），不可见或移除动画时停止订阅帧 | `ActivityIndicator`（`AlphaMotion.kt`），共享一个 `ActivityClock` |
| 场景交接 | 同名标题或等圆角外壳跨页移动：源端点在导航回调之前采集，目标端点登记后由窗口根部的场景层绘制（前进 280 ms，返回 200 ms）；源端点采集失败或目标失配时走该边声明的回退，被打断或系统移除动画时立即呈现终态（§10） | `capture(spec)` / `captureTitle` / `captureShell`、`rememberSceneTitleEndpoint` + `sceneTitleEndpoint`、`sceneShellEndpoint` + `sceneShellContent`、`StateTransitionBox`（`ui/components/motion/SceneTransition.kt`、`TransitionSpec.kt`） |

策略入口：`LocalMotionPolicy.current.animate`，默认「不动画」。预览程序缩放用 `AlphaMotion.kt` 的 `animateZoomProgress`，缩放几何由调用处计算。需要响应「中途移除动画」的动画必须走 `animate*AsState` 路线（`rememberMotionFloat`），`Animatable.animateTo` 在开始时就固定了倍率。

**原语在「中途移除动画」下的可观测契约**（`MotionPolicyComposeTest`、`MotionOverlayInterruptionTest` 直接守住）：

- 策略变为 false（系统移除动画，或页面不可见）时，`rememberReplacementProgress` 重算为 null，旧动画的 `LaunchedEffect` 随旧组合取消，`motionReplacement` 的位移当帧为 0；同一个内容键在策略恢复后也不补播。
- 叠层的 `OverlayMotion.Run` 按（代次, 是否动画）重启效果，进度直接落到目标值：进入中的面板当帧全开，仍是同一个面板，焦点不变（开启它的按钮尚未获焦），也不会多出第二个面板。
- 这些原语底层用的是 `Animatable.animateTo` / 挂起 `animate`；固定的倍率由键控重组与效果取消兜住，所以不改写成逐帧重读倍率。页面代码因此**不得**自己调用 `Animatable.animateTo` 或挂起 `animate`：新的装饰动效只用八个原语的助手（`motionReplacement` / `motionPress` / `rememberMotionFloat` / `MotionEnter` / `motionTextReveal` / `OverlayMotion` / `PhotoFlight` / `capture(spec)` / `captureTitle` / `captureShell`）或带 `animationSpec` 的 `animate*AsState`。

## 4. 导航与返回所有权

- `AlphaNavDisplay`（app 层）替换了根栈、设置子栈、帮助子栈的 `NavDisplay`。v0.14.0 起**所有 push / pop 边都播放滑动**（推进 280 ms、弹出 200 ms，含 清单 ↔ 设置、设置 → 运行日志、清单 → 故障排查）；只有栈替换（欢迎页 → 清单、离开相机页面）、受限路由与父级正在转场是瞬时。
- **边表**：`AlphaNavDisplay(edgeSpec = …)` 接收一张 `(from, to) -> TransitionSpec` 的纯函数边表（`rootEdgeSpec` / `settingsEdgeSpec` / `helpEdgeSpec`，`app/.../ui/nav/AppTransitions.kt`；页内的设备边表在 `sharednew/.../ui/device/DeviceTransitions.kt`）。每条边声明 `Instant`、`PushSlide` / `PopSlide`、`InPlace`（页内入场）或 `Flight`（键、种类、方向与回退），导航不再自己推断哪条边飞。
- **有交接的边瞬时换页**（v0.13.0）：边表声明了飞行、且场景宿主里有与本次导航同键同向的待飞或进行中的交接时，这一边不再全宽滑动（两侧瞬时，复用瞬时 / 代次装饰器），由场景层接手标题的移动（§10）。源采集失败的飞行边照常滑动，方向跟栈的实际增减；采集成功后目标失配或超时，由目的页根部按边表声明的 `PopSlide` / `PushSlide` 补播，不再硬切。边表声明 `Instant` 的边（带主题的排障深链、欢迎页 → 清单）、栈替换、父级正在转场仍然瞬时。
- **「换画面」分三类**：
  - 导航（经 `AlphaNavDisplay` 的栈）：设置子栈只有 音效 / 电池优化 / 后台与运行条件 三条边有同名标题并飞标题；帮助子栈的 `helpEdgeSpec` 声明 FAQ ↔ 关于和 FAQ ↔ 故障排除指南（帮助独立成栈时用）；应用里帮助与指南都是根栈目的地，所以从帮助子栈起飞的只有 FAQ ↔ 关于（两个方向同一把钥匙，`HelpNavigationEdgeTest`），FAQ → 隐私、关于 → 许可证 / 隐私、许可证 → 全文都是滑动。根栈上 帮助 FAQ → 故障排除指南（无主题）飞标题，带主题的排障深链保持瞬时；清单 ↔ 设置、设置 → 运行日志等没有同名标题的边滑动。帮助与运行日志是根栈目的地：从设置进入是根栈上的一次推进（滑动，Back 回到设置），不是设置页内的切换。
  - 页内弹窗：设置里的「更新说明」是 `WhatsNewSettingsRow` 点开的 `CapsuleDialog`（页内叠层，§5），不进任何栈，返回所有权在叠层。
  - 业务状态切换：设备清单 → 设备页及其各个连接状态、工具访问（照片传输 / 遥控拍摄 → 连接卡）、相机照片的日期列表 ↔ 网格，都是同一个根目的地内的状态变化，按路径使用页内横移、场景交接（§10 的同名标题 / 外壳接管）或瞬时切换；由 `StateTransitionBox` 按设备边表换页（§10「宿主语义」）。
  - 设置「帮助与诊断」等六行入口因此只有三行飞标题：不给另外三行统一加 `captureTitle`，设备清单与设备页之间的标题交接见 §10。
- 滑动时，下层页面只绘制尚未被移动页面覆盖的区域。裁剪边缘逐帧贴合移动页面的边缘，下层页面保持原有布局，RTL 时镜像。
- 转场期间背景相位被锁住（`BackdropClock.lockPhase()`），两页只以公共 G0 为取样源；离场页由 `Modifier.navigationInputGate(false)` 拒绝触摸、焦点与读屏，并在叠层之后再挂一个吞返回的处理器，保证一次返回只到达目标页一次。
- **不支持预测性返回**：清单 `android:enableOnBackInvokedCallback="false"`，所有 `NavigationBackHandler` 仍只在返回完成时执行业务操作。
- 返回所有权顺序：顶层模态叠层 → 页内返回梯子（预览、底部面板、快门）→ 当前可弹子栈 → 根栈 → 根页明确退出（`AppExitGate`）。

## 5. 页内叠层

窗口根部的 `GlassBackground` 持有唯一 `GlassOverlayHost`，在场景层上方绘制菜单、气泡、提示、Snackbar、底部面板与对话框。只有模态叠层打断场景飞行。离场页的脚手架撤下该页的叠层，避免提示留在目的页。进退场规则如下。

- 进入：菜单 / 气泡 / Snackbar 200 ms，高面板 280 ms，遮罩与面板共用一个进度。v0.13.0 起菜单 / 气泡的枢轴在触发按钮边缘朝向面板的最近点：0.92 → 1、位移 ≤ 6 dp、alpha 在前 60% 到 1，退场沿同一枢轴缩到 0.94、4 dp（`OverlayAnchorMotionComposeTest`）；触发按钮的按压（0.97）在弹层首帧交接给新壳。普通对话框可接邻近锚点（`CapsuleDialog(anchor = …)`，触发按钮 `Modifier.glassAnchor(anchor)`）：0.96 → 1、10 dp 落位；危险确认仍中心落位；高面板不变（底部 12 dp）。
- 退场：业务内容在关闭的当帧移除，空面板与遮罩继续退场（菜单 / 对话框 120 ms，高面板 200 ms，一律 `Leaving` 曲线，不随关闭方式变化）；模态闸保持到退场末帧，再逐层归还焦点（可用锚点 → 已保存路径末端 → 下层面板）。
- 例外——提示条带着文字离场（v0.14.2 起）：`GlassSnackbarHost` 以 `exitWithContent` 挂载，关闭时保留内容直到退场结束，面板随同一个进度淡出、下移；提示条内部不读宿主状态（旧消息保持自己的文字），动作在退场中失效（按钮不可点、不可聚焦，触摸落到后面的页面）、语义清空。空壳退场只给「内容一换就变」的面板用（菜单、对话框）；显示中的文字不得被抽成空外框。
- 锚定的提示条（`above`）在放置阶段读取被避让元素的顶边（`WindowTopEdge` / `Modifier.windowTopEdge`），出现的第一帧就在目标位置，并随该元素逐帧移动；不再用「先量高度、下一帧再抬升」的状态写法。
- 退场中在另一个锚点重开：旧壳（上一锚点的尺寸、枢轴、退出帧）当帧丢弃并重新测量，焦点留给新面板（v0.14.1，`PopoverReopenMidExitTest`）；同一锚点重开仍沿用旧壳。
- 退场中重开、同一位置换内容、对话框队列推进：当帧完成，复用外壳。
- 不透明面板（遥控「更多设置」）用 `GlassBottomSheet(opaque = true, anchor)`：`viewerSheet` 实色、内部无玻璃取样，退场只下移不淡出（叠层宿主的 `shellFill`）。
- 无叠层宿主时的旧平台 `Dialog` 兼容入口已退役为一条运行日志诊断。

## 6. 照片传输

- 网格 → 预览：缩略图从格子的图像矩形飞到预览的图像矩形（280 ms `Long` / `Regular`，等比缩放 + 平移），落位换成预览本身；返回：当前这张照片从预览矩形飞回可见格子（200 ms `Medium` / `Regular`）。照片飞行与标题 / 外壳共用窗口根的场景宿主（`capturePhoto`、`scenePhotoEndpoint`、`PhotoFlightGeometry.kt`，语义见 §10「宿主语义」）：目的端点最多等待 200 ms，等待期间预览正文或目标磁贴不可见；起飞前宽高比失配或目标等待超时走淡入回退；起飞后才放弃时（目标消失满 200 ms，或全尺寸预览替换缩略图后宽高比不同）目的页保持原样，只有飞行的图像当帧落位；目标重排后从当前矩形续飞，打开途中返回从当前矩形反向起飞；模态叠层出现、移除动画、进入后台 → 直接呈现。
- 预览翻页完全由 `HorizontalPager` 驱动；程序缩放收尾 200 ms（几何仍为线性）；缩略图 → 清晰预览叠图 120 ms；详情抽屉保持 280 ms 入场（`Regular`）/ 200 ms 退场（`Leaving`），只动遮罩 alpha 与面板图层位移（`ViewerDetailsDrawerComposeTest` 用重组计数守住）。
- 连接过程：步骤指示用共享活动指示；就绪后 Cancel 立即失去点击与读屏操作（槽位 120 ms 淡出）；下载槽交叉 120 ms（槽位替换只画成交叉淡入，不滑动，见 §3）。
- 设备页的「照片传输」「遥控拍摄」入口 → 自动连接卡：外壳接管，见 §10。
- 实时取景帧不做过渡，也不再给控件做模糊取样：取景控件用 GV Solid（实色深色底）。

## 7. 动态背景

### 7.1 画面

静态母版（v5）的三条彩带与四团光按一个 **32 s 的闭环**运动（`BackdropMotion.PeriodSeconds`；v0.12.0 及之前是 48 s，之后按所有者要求提速 50 %，几何不变）：中心线行波（约 10.7 s 一圈，肩线向右、回带向左、中带向右）、带宽呼吸（16 s）、中心线弯曲 / 渐变轴漂移 / 色标轮转（32 s，青 → 蓝绿 → 紫 → 珊瑚 → 洋红 → 紫）、光心小椭圆漂移（约 10.7 s）。相位 0 与静态母版逐像素相同，相位 1 回到 0；暂停时冻结在当前相位。精确参数在 `ui/theme/BackdropMotion.kt`（`RibbonMotion` / `OrbOrbit` / `BackdropMotion`）与 `ui/components/glass/BackdropGeometry.kt`；绘制与对比度采样 `backdropColorAt(..., phase)` 共用同一套几何。任意相位每点与实底的对比 < 1.5:1、峰值 > 1.1:1（`PaletteContrastTest` 多相位校验）。

### 7.2 时钟与闸门

`ui/components/motion/BackdropClock.kt`：一个窗口一个时钟，`phase: State<Double>` 只在绘制阶段被读。背景运行的充要条件 = 前台（进程 RESUMED 且 Activity ≥ STARTED）∧ 窗口有焦点 ∧ 未被拒绝 ∧ 无常驻暂停 ∧ 未被转场锁住 ∧ 帧率上限 > 0。不运行时不申请任何帧。

| 闸门 | 键 | 来源 |
| --- | --- | --- |
| 用户开关 | `user` | 设置「通用 → 动态背景」（默认开，`dynamic_background_enabled`） |
| 省电模式 | `power_saver` | `PowerManager.isPowerSaveMode` |
| 系统移除动画 | `animator_scale` | 动画时长缩放为 0 |
| 性能降级 | 帧率上限 20 / 12 / 0 | §7.4；低内存设备上限 12 |
| 常驻暂停 | `photo_browser` / `viewer` / `live_view` / `more_settings` / `ble_shutter` / `logs` / `help` / `troubleshooting` | 页面组合时 `BackdropPause(BackdropPauseReason.…)`；「更多设置」面板暂停到空壳退场结束 |
| 转场锁 | `locked` | 导航转场、照片飞行期间 `lockPhase()` |

### 7.3 逐页：运行与暂停

- **运行**：欢迎、权限说明、设备清单、设备详情（未进入照片或遥控）、配对与连接过程、遥控模式选择、设置总览与各子页、关于。
- **进入即停**：相机照片日期列表与网格（含下载 / 多选 / 结果汇总）、遥控蓝牙快门、运行日志、帮助 FAQ 正文、故障排查正文、许可证与隐私。
- **媒体背后停钟**：单张预览与详情抽屉、遥控实时取景与 Wi-Fi 快门、更多设置抽屉。
- 页内菜单、提示、确认、重命名随发起页；带内容的面板（更多设置、提示条）从关闭开始到 `GlassOverlayHost.finishClose()` 移除空壳为止都算停钟，外壳退场期间不恢复背景。后台 / 锁屏 / 失焦 / 划走 / 根页退出停钟；旋转保留相位，冷启动从 0 开始。

### 7.4 帧率自动降级

`ui/components/motion/BackdropPerfPolicy.kt`（纯逻辑）+ `BackdropFrameMetrics.kt`（接线）+ app `BackdropWindowMetrics.kt`（`Window.OnFrameMetricsAvailableListener`，只在背景运行时注册，预热 1 s）。

- 窗口 6 s、至少 48 帧；每帧预算取 `FrameMetrics.DEADLINE`（API 31+），没有则用刷新率，再没有用 60 Hz；比例 = 帧总耗时 / 预算。
- 坏窗：p95 ≥ 1.10 或超期帧 ≥ 8%。好窗：p95 ≤ 0.80 且超期帧 ≤ 2%。
- 20 → 12（连续两坏窗）→ 0（12 档再两坏窗）；12 → 20（连续三好窗且 ≥ 30 s）；定格后累计 ≥ 120 s 有播放资格的前台时间才试播 12 fps（最多三个窗口：两好窗留在 12，否则本前台周期不再试）；低内存设备只做 12 → 0；新的前台周期从默认档重新开始。
- 档位只约束动态背景的绘制。场景交接与顶栏岛式形变继续按前景动效策略运行（§10 / §11）。

### 7.5 日志与设置

- 运行日志（标签 `AlphaBackdrop`，在应用内「设置 → 帮助与诊断 → 运行日志」查看；发布包的应用日志仅写入应用内日志，可调试构建会同时将应用内日志镜像到 logcat，例如 `AlphaScene` 和 `AlphaBackdrop`）只在状态变化时写：播放 / 暂停轨迹一行 `running=旧→新 reason=… blocked=… fpsCap=…`（`blocked` = 停住时仍在阻断的闸门，运行中为 `-`；停住状态下的页面切换不写日志；帧率档位变化只由降级 / 恢复那一行记录）；降级 / 恢复一行含 `from / to / reason / fpsCap / refreshHz / budget / n / p95Ratio / p95Ms / budgetMs / latePct / lowRam`（`budget` = `deadline` / `display` / `fallback`，说明毫秒数按哪个预算换算；`p95Ratio` 是无量纲的帧耗时 / 预算）。
- 设置文案：「动态背景」——「让背景彩带缓缓流动，浏览照片、拍摄或阅读长文时暂停。」/ Animated background — Gently animate the background ribbons. Motion pauses while you browse photos, shoot, or read long pages.

## 8. 守卫与测试

- `scripts/ui_motion_guard.sh --strict`：受管范围（`sharednew` 与 `app` 的生产源码、`app/src/debug`）内不得内联 `tween(`、`spring(`、`CubicBezierEasing(`、`keyframes(`、`snap(`、`animateContentSize`、`expandVertically`、`shrinkVertically`，不得省略 `animationSpec` 的 `animate*AsState`；页面目录（`ui/components/` 与 `ui/theme/` 之外）另不得出现 `Animatable(`、挂起 `animate(` 与省略过渡参数的 `AnimatedVisibility` / `AnimatedContent` / `Crossfade` / `fadeIn` / `fadeOut` / `slideIn*` / `slideOut*`；豁免只有显式白名单里的 `ui/theme/MotionTokens.kt`、`ui/components/motion/AlphaMotion.kt`、`AlphaOverlayMotion.kt`。动效基线已清零，`--strict` 要求基线与当前计数一致。自测 `scripts/ui_motion_guard_test.sh`；`scripts/verify_ui.sh` 一次跑完两个守卫与两个自测。
- 组合层测试一律 `mainClock.autoAdvance = false` 并用 `ProvideAlphaMotion(visible = true, platformScale = 1f)` 控制倍率；必测四点：移除动画时同帧到终态、动画中途移除动画同帧到终态、不可见时无动画、布局几何不随进度变化。「中途移除动画」用 `createComposeRule(effectContext = durationScale)` 注入的 `MotionDurationScale` 状态翻转倍率，提交后当帧断言：只改 `platformScale` 走不到这条路径，连续推进 120 / 200 ms 之后再断言「同帧」也不算；零倍率（组合前就是 0）与中途归零分别各有用例。
- 主要测试：`MotionTokensTest`、`MotionPolicyComposeTest`（含原位替换中途归零的可观测契约，§3）、`MotionEnterComposeTest`、`MotionOverlayInterruptionTest`、`DeviceMotionComposeTest`、`MiscMotionComposeTest`、`ExternalLinkComposeTest`（外链打不开时页内提示一次）、`BrowserMotionComposeTest`、`RemoteMotionComposeTest`、`ViewerMotionComposeTest`、`PhotoFlightComposeTest`、`BackdropClockTest`、`BackdropMotionComposeTest`、`BackdropPerfPolicyTest`、`BackdropPerfMonitorComposeTest`、`BackdropWindowSamplesTest`、`PaletteContrastTest`；v0.13.0 起 `SceneTransitionComposeTest`、`SceneWiringComposeTest`、`ToolHandoffComposeTest`、`OverlayAnchorMotionComposeTest`、`DeviceReflowComposeTest`、`GlassTopBarIslandComposeTest`（顶栏形变不随背景帧率档位变化、换档不换取样源）、`DeviceDetailTopBarComposeTest`；app 单元测试 `AppTransitionsTest`（根栈 / 设置 / 帮助三张边表：哪些边飞、飞行回退的方向、带主题深链两腿瞬时）、`HelpNavigationEdgeTest`（帮助子栈只有 FAQ ↔ 关于飞标题）、`LicenseTextLoadTest`（许可全文的四种读取结果）；设备端 `AlphaNavDisplayTest`（返回所有权、转场锁、离场页输入闸、有交接的边瞬时）。

## 9. 已知不足与需要真机确认的点

- 模拟器与 Robolectric 都不能代表真机 GPU：动态背景叠加 Haze 模糊的帧耗时与功耗、高刷 / 可变刷新率面板上的降级闭环，只能在 arm64 真机上确认（API 35 x86_64 模拟器已确认整条链路可运行：20 → 12 → 定格、按页面暂停、转场锁）。
- 性能统计的是整个窗口的帧：用户连续约 12 秒的重操作可能让背景降档；定格后最长约 2 分钟内不恢复，若 18 秒的试播里凑不够两个好窗，本前台周期不再试。好窗门槛 `p95 ≤ 0.80` 偏紧（稳定在预算 81% 的设备升不回 20 fps，但仍是 12 fps 在动）；这些阈值等真机实测后再调。
- 「更多设置」抽屉与实时取景的实色控件在明亮画面上的观感、照片飞行的实际手感，未经真机确认。
- 跨页标题飞行、外壳接管、顶栏岛式与设备页重排的帧耗时和观感未经真机确认（API 35 x86_64 模拟器只能证明链路可运行）；顶栏岛在极窄窗口或大字号下退回上下两行。
- 极窄窗口下的「更多」溢出菜单没有接入岛式布局；蓝牙快门 / 遥控连接页沿用共享顶栏，会继承岛态。
- 菜单枢轴在面板向上翻转时取实测最近的面板边缘。
- 设备详情正文在返回时直接落位（移动包含标题端点的整列会改变端点坐标、提前取消飞行）。设备页首帧用清单行上显示的名字（`initialName`），自定义昵称不必等设备记录读出才对齐。

## 10. 场景级连贯动效（v0.13.0）

- **宿主与绘制层**：`ui/components/motion/SceneTransition.kt`。窗口根部的 `GlassBackground` 持有唯一的 `SceneTransitionHost`（`LocalSceneTransitionHost`），在正文与叠层层之间绘制场景。Wi-Fi 等页面的背景容器复用窗口宿主，只控制内容是否参与取样。场景不注册返回处理器、不抢焦点、不进取样源；真实业务页从提交帧起承接输入，飞行中的代理只负责画。
- **采集与登记**：在导航回调**之前**调用 `captureTitle(key)` / `captureShell(key)`，返回时传 `returning = true`。两端用修饰符登记：标题 `Modifier.sceneTitleEndpoint(endpoint)`（`endpoint = rememberSceneTitleEndpoint(key, text)`，`endpoint?.onTextLayout` 接到同一个 `Text`；目标标题处于岛态时不参与）；外壳 `Modifier.sceneShellEndpoint(key, shape)` + 内容槽 `Modifier.sceneShellContent(key)`。源端点必须已放置且在安全区内，采集结果当场返回，失败原因分三类：源不可用（端点缺失、锚点越出安全区）→ 调用方走该边声明的回退；叠层阻断或动效策略关闭 → 目的画面立即落位；交接被打断 → 被替换的场景立即呈现，新边走它声明的回退。等待期间保持目标画面隐藏（目的页的标题端点、连接卡正文与挂了 `sceneBodySettle` 的正文），目标失配或超时后接上声明的回退；叠层阻断、系统移除动画或主动取消立即释放画面。目的页自己发现目标不可用时（返回设置总览 / 帮助 FAQ，目标行被顶栏盖住）调用 `host.fallback(kind, key, reason)`：等待或飞行中的场景按该边声明的回退收尾，而不是用 `cancel` 硬切。禁止为动画滚动寻找原项。
- **展开（同名标题）**：用目标样式的单份字形，从源首基线直线到目标首基线、按字号比等比缩放、全程不透明、无过冲；前进 280 ms `Long` / `Regular`，返回 200 ms `Medium` / `Regular`（两个方向同用 `Regular`，返回不用 `Leaving`）。
- **接管（外壳）**：胶囊 / 卡片的等圆角轮廓四边与圆角插值，前进 280 ms、返回 200 ms，都是 `Regular`；高比 ≤ 6、宽比 ≤ 1.6、中心跨距 ≤ 可见窗高 0.7，过限改走该边声明的回退（目的页从下方 12 dp 淡入）；卡内真实内容（步骤、就绪、取消）从提交帧起在目标位置实色可点。设备页 → 照片传输与遥控拍摄：在蓝牙就绪、路由即将打开的同一回调里采集按钮外壳（已连接时点击即采集）；缺 Wi-Fi 权限或照片传输提示尚未确认时不采集。模态声明、失败 / 重试、直接进入日期页、带主题深链、中途返回 → 直接落位；只有页内返回梯子真正关闭同一访问的连接卡、且卡与原按钮匹配时才画反向壳。
- **覆盖**：菜单 / 气泡 / 对话框承接触发按钮，见 §5。
- **重排（留在同一页）**：设备页机身 + 漫光 + 角标在同一绘制层，只在展示状态或说明类别变化时补偿绘制（200 ms `Regular`，中心位移 ≤ 64 dp、等比 0.88–1.14），恢复操作胶囊只做 ≤ 24 dp 的纵向补偿；不进入测量。FAQ 答案 4 dp 落位。
- **正文落位**：参与交接的新页正文用 `Modifier.sceneBodySettle(key, entering = true)`（+12 dp → 0，alpha 前 70% 到 1），返回 −8 dp → 0。`ToolHandoffPage` 在宿主里有匹配的等待或飞行时挂 `sceneFallbackMotion`（保持与回退），否则才做页内入场，二者不叠加。
- **背景与预算**：视差 0；场景进行中持 `BackdropClock.lockPhase()`。每窗口至多 1 次主场景、3 个语义对象、1 份移动字形；不新增全根 `LookaheadScope`；重排只移机身。背景帧率档位和动态背景开关只影响背景绘制，场景飞行和顶栏岛式按前景动效策略运行（§11）。
- **已接的路径**：点击设备清单磁贴时，标题在 280 ms 内飞到设备页顶栏。等待目标端点期间，设备页保持最终布局并隐藏绘制，起飞当帧显示正文，顶栏标题在落地时接手。未采集（如自动打开）、源采集失败、目标失配或等待超时时，设备页从结束侧以 200 ms `Medium` / `Regular` 淡入并横移 8 dp。返回在提交前独立采集标题飞行落回原磁贴（不依赖进入时是否采集），交接时清单当帧入场。源不可用（改名、磁贴被顶栏遮住），或采集成功后磁贴两行、滚出屏幕、等待超时，清单都以相同时长和曲线从起始侧淡入并横移 8 dp；等待期间清单保持最终布局并隐藏绘制，原因记在 `AlphaScene` 的 `phase=fallback`。返回飞行途中重开同一台相机时，设备页立即呈现。相机照片的日期列表 ↔ 网格也用相同的页内入场，网格从结束侧进入，日期列表从起始侧进入。横移方向随布局方向镜像。设置总览 → 音效 / 电池优化 / 后台与运行条件子页标题；帮助 FAQ → 故障排除指南（无主题）、帮助 ↔ 关于。设备页 → 照片传输 / 遥控拍摄的连接卡：连接卡与设备页用同一工具键交接外壳，目标失配或超时后目的页从下方 12 dp 淡入；打开外壳的飞行被关闭打断时，设备页立即呈现。没有同名标题的边（清单 ↔ 设置、设置 → 运行日志）按 §4 滑动；带主题的排障深链保持瞬时。照片飞行走场景宿主的照片场景（§6），外层不再飞标题。返回设置总览 / 帮助 FAQ 时列表保持原位（不接 `sceneBodySettle`，与设备页返回一致）。

### 宿主语义

- 提交前调用 `capture(spec)` 或 `captureTitle` / `captureShell` / `capturePhoto`。`CaptureResult.Captured(generation)` 表示宿主已采集源端点，`NotCaptured(failure, detail)` 供调用方在提交前选择该边的回退。失败原因分三类：`NoSource` / `OutOfBounds`（源端点缺失、锚点不可用或超出安全区）走该边声明的回退；`BlockedByOverlay` / `DisabledByPolicy`（叠层阻断、动效策略关闭）当帧呈现目的页；`Interrupted`（这次尝试替换了另一个场景）让被替换的场景立即呈现、新边走回退。`NoFlight` 表示规格里没有飞行，调用它会先退休宿主上残留的等待、飞行或回退。
- 源端采集失败时，导航按边表播放声明的滑动，页内切换播放声明的入场。源端采集成功后，目的页当帧以最终布局挂载，目标失配或超时由目的页根部播放宿主发布的回退。
- `pendingWindowMs` 按边配置，默认 200 ms，以帧时间戳量经过的毫秒数，不随动画倍率或刷新率缩放。等待期间目的页保留最终布局，匹配的标题 / 外壳与正文保持隐藏。起飞时代理接管共享元素；取消时立即显示真实内容。`cancel(key)` 只退休同键的等待、飞行或回退，省略键则清空整个宿主。
- 目标锚点不可用、已绘制、越出安全区、与源端点不能共同绘制，或等待超时，宿主即发布 `SceneFallbackEvent`。目的页根部挂 `Modifier.sceneFallbackMotion(key, returning)`（`returning` 把保持与回退限定在该边的一条腿，留在原处的另一条腿不接手），在匹配请求等待期间挂载时先隐藏根部；事件发布时接上回退，正文落位修饰符此时直接回到终态。回退只动绘制层，以 200 ms `Medium` / `Regular` 淡入并按声明横移 8 dp、纵移 12 dp 或仅淡入；横向随布局方向镜像。`PushSlide` / `PopSlide` 在此阶段分别映射为结束侧 / 起始侧入场，`None` 和移除动画时立即显示。目的页播完消费该代事件，无目的页接手时事件过一个等待窗口清除。新采集或取消可立即退休事件。飞行已经起飞后才放弃的（照片目标消失满等待窗口、全尺寸预览的宽高比不同，或目的页自己调用 `host.fallback`），事件带 `afterTakeoff`：目的页已经在屏幕上，保持原样不再次淡入，只让共享元素当帧落位。
- 页内切换用 `StateTransitionBox(state, specOf)`。在修改状态前调用 `host.capture(specOf(old, new))`，容器当帧替换内容。飞行采集成功时容器保持匹配的目的页，目标失败时接收宿主回退；源采集失败时播放声明的页内回退，动效关闭或叠层阻断导致的未采集则当帧呈现。`InPlace` 执行目的页入场，`Instant` 当帧呈现。`state` 是页面的粗粒度分支键（显示哪条路由），每次变化都会销毁重建分支，滚动位置等需要保留的状态放在容器外。
- `AlphaScene` 在每次导航栈提交时写一条 `phase=navigate`（起点、终点、声明的方案与实际切换方式），在页内状态提交时写一条 `phase=replace`（起点、终点、方案、是否采集成功与实际动效）。
- 场景日志以 `kind`、`key`、`returning`、`generation` 串联同一次交接。`phase=capture` 记录采集失败及原因，`phase=takeoff` 记录起飞和等待目标的 `waitedMs`，`phase=landed` 记录自然结束和实际飞行耗时 `durationMs`，`phase=cancel` 记录取消原因与当时的 `stage`（`pending` / `flight` / `fallback`）。`phase=fallback` 仍记录 `reason`、`motion`、整个交接里等待目标的 `waitedMs` 与起飞后放弃的 `afterTakeoff=true`。

## 11. 顶栏岛式（v0.13.0）

- 两行态（极窄窗口或大字号）时标题岛落在按钮行以下，顶缘护边随实测岛底一起延伸到第二行下方。

- 页首仍是透明大标题（Title 22/28 左对齐，副标题 Caption 13/18 只在展开态）。内容滚离页首后，标题收拢成居中的 G2 玻璃胶囊，返回 / 动作各自成为独立圆钮，不再有整宽玻璃条；顶缘有一条 `background @ 0.82 → 0` 的渐隐护边，保持到安全顶边下 12 dp，再在标题岛所在的整条带内渐隐到安全顶边下 60 dp（内容沉到顶栏下面，不在岛旁露出清晰文字）。
- 收拢判定：首项滚离 ≥ 16 dp 或首可见索引 > 0 收拢，回到首项且 ≤ 4 dp 展开（滞回，`derivedStateOf`）。有滚动源的页面传 `listState` / `scrollState`（`rememberTopBarCollapsed(listState)` / `(scrollState)`）；只传 `scrolled: Boolean` 的调用方直接按布尔收拢，同样有 200 ms 形变。
- 岛态几何：岛顶距安全顶边 8 dp、与圆钮共轴于 `safeTop + 28 dp`，标准高度仍预留 64 dp（正文 padding 不变）；岛高 `max(40 dp, Label 行高 + 16 dp)`、左右 18 dp、宽 80–320 dp，在返回组与动作组之间居中（`C = W − 24 − 2×max(L,R) − 16`）；圆钮 44 dp 视觉 / 48 dp 命中、与岛 ≥ 8 dp，多个相邻动作共用一个端部胶囊；放不下或大字号 → 上下两行。
- 形变：标题是同一个文本节点，首基线直线 + 等比缩放 200 ms `Regular`；副标题 120 ms 退出；岛底 0.94 → 1、圆钮 0.92 → 1 并横向让位 6 dp。标题在任一端放不下（会被省略）时直接画目标态，没有中间帧。
- 形变与玻璃只随前景动效策略（`LocalMotionPolicy`），**不依赖背景帧率档位**：系统移除动画或页面不可见时，下一次提交直接到位；背景降到 12 帧或定格（0 档）时顶栏照常收拢，玻璃不变色、不减配（`foregroundMorphIsIndependentOfBackdropBudget`）。取样源由 `topBarBackdrop()` 解析：`GlassScrollingScaffold` 为正文取样时给顶栏一个专用源，否则用页面根的源，两者都没有时不模糊；换档只换时钟，不换取样源（`budgetChangeKeepsEffectiveTopBarSource`）。
- 交互与语义：岛态只有真实按钮与标题胶囊参与命中（岛两侧的页面内容可点），展开态保留标题区防误触；标题仍是唯一的 `heading()` 节点。
- 取景分支（v0.15.0，`GlassTopBar(viewer = true, viewerStatus = …)`）：同一顶栏负责导航、标题、可选状态槽与动作，业务页不再自己摆第二套位置 / inset / heading / 叠层。它没有滚动源（`scrolled = false`、无 `collapsedState`、`scrollEdge = false`），不做伪滚动；不解析 `topBarBackdrop()`、不订阅背景帧率档位，也不画整宽玻璃条，只有标题和状态文字有局部 GV 背板。上层已处理 safe area 时传零 `WindowInsets`；`viewerStatus = null` 时不额外 subcompose、不订阅状态。标题与状态文字用 onPhoto / onPhotoSecondary，电量 ≤ 15% 用 onPhotoWarning；读屏把状态合成一句话，图标不带自己的描述，状态与可点的「更多」分开。宽窗状态与标题同排，窄窗先保住两个动作的宽度，状态可落到栏内第二行并按自然高度长高（横屏按图像列宽而非窗口宽判断）。默认调用方的测量、像素、4 / 16 dp 滞回与 A1 契约都不因这个分支改变。
- 接入：`GlassPageScaffold`、`SharedSettingsScreen`、`SettingsSectionScreen`、`DeviceDetailTopBar`、`SharedDevicesScreen(listState)` 都经共享 `GlassTopBar` 获得；照片 `WifiPhotoTopBar` 与预览顶栏仍按各自版面，不接入岛式；取景顶栏经上面的 `viewer` 分支复用共享顶栏。正文本身不穿过顶栏的页面（连接中、遥控选择、蓝牙快门等用 `Scaffold` + `padding` 的页）传 `scrollEdge = false`，否则滚动时会在标题岛旁压暗一条没有内容的背景（v0.14.1 起）。参数：`GlassTopBar(…, titleModifier, collapsedState, scrollEdge = true, titleOnTextLayout, subtitleModifier, viewer, viewerStatus)`。
- 动作溢出：栏上最多并排两个动作圆钮；更多动作用 `TopBarActions`（数据驱动）收进行尾的「更多」圆钮，点开是同一宿主的 `GlassMenu`，列表项用各动作的文案。`actions = { … }` 槽不能枚举，页面不要靠往里加按钮来溢出。

