# 动效标准与动态背景（v0.12.0）

本文件是 AlphaGPS 全应用动效与动态背景的文字规格（v0.12.0 起），取代开发期间的设计提案。颜色、材质与背景母版见 [ui-v5](../ui-v5/README.md)；设备页结构见 [ui-v4](../ui-v4/README.md)；其余页面版面见 [ui-v3](../ui-v3/README.md)。只描述动效与背景的运行规则，不改任何页面的版面与颜色。

## 1. 原则

- **少量通用动效，各处只是组合使用。** 所有装饰动效由七个原语组合而成（§3），不再为某个页面单独发明一段动画。
- **只动绘制层。** 动画进度只在 `graphicsLayer {}`、`drawBehind {}` 等绘制阶段读取；不逐帧改 `width` / `height` / `padding` / `offset(Dp)`，不用 `animateContentSize` / `expandVertically` / `shrinkVertically`。布局在 t=0 即最终位置与尺寸。
- **错开一律 0 ms。** 子树随父容器出现时直接到终态，不做逐项入场。
- **保持瞬时。** 权限授予与撤回、真实进度与状态色、危险操作可用性、前后台与连接生命周期、实时取景帧、敏感值隐藏、布局断点、滚动中的列表 —— 直接呈现，不做动画。
- **系统「移除动画」时直接呈现目标状态**（`animator_duration_scale = 0`）；业务时限（Wi-Fi 就绪保持 400 ms、批量结果 5 s、tooltip、Snackbar 驻留）用原时钟，不随动效缩放。
- **动效不改变业务时序。** 离页、断开、取消、释放都在提交帧立即发生，不等动画结束；退出语义（根页 Back / 划卡 = 明确退出）不变。

## 2. 时间与曲线

| 名称 | 值 | 用途 |
| --- | --- | --- |
| 短 `Pace.Short` | 120 ms | 按下 / 释放、原位替换、小元素退场 |
| 中 `Pace.Medium` | 200 ms | 卡片 / 菜单 / 提示入场、指示器换位、页面与高面板退场 |
| 长 `Pace.Long` | 280 ms | 页面推进、照片放大、高面板入场 |
| 活动周期 | 1200 ms | 不确定进度的开口弧与脉冲 |

曲线：常规 `(0.4, 0, 0.2, 1)`（入场、按下与释放、指示器）；离场 `(0.4, 0, 1, 1)`（退场、面板与遮罩共用同一进度）；线性（直接输入、测量值、重复相位）。位移上限：文字基线 4 dp、锚点菜单 / 行 / 提示 8 dp、中央对话框与单目标入场 12 dp；按压缩放 1 ↔ 0.97。全部定义在 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/theme/MotionTokens.kt` 的 `object MotionTokens`，`MotionTokens.spec(pace, easing, remaining)` 生成 TweenSpec。

## 3. 七个原语与代码落点

| 原语 | 做法 | 助手 |
| --- | --- | --- |
| 显隐 | 页内内容出现时 200 ms 淡入 + 最多 8 / 12 dp 位移，布局当帧到位；**没有页内退场**（调用方停止组合，布局同帧收拢）。叠层由宿主负责进退场（§5） | `rememberCompositionSettled()` + `MotionEnter(settled, shiftX, shiftY)`（`ui/components/motion/AlphaPageMotion.kt`；app 侧同义封装 `HostedPageEnter` / `rememberHostedPageSettled`，`HostedPageMotion.kt`） |
| 原位替换 | 新内容当帧出现，120 ms 内上移 4 dp 归位；旧内容立即移除（不留退场文字）；首次组合不起动画；再次变化立即到位 | `Modifier.motionReplacement(key)`（`AlphaMotion.kt`） |
| 按压 | 120 ms 到 0.97、抬起 120 ms 回 1；停用态不缩放 | `Modifier.motionPress(pressed, enabled)` |
| 指示器定位 | 选中块 / 滑块 / 胶囊高亮 200 ms 移到目标，只动图层或画布 | `rememberMotionFloat(target, Pace.Medium, label)` + `graphicsLayer` / Canvas |
| 空间转场 | 页面推进：新页 280 ms 全宽滑入、旧页静止；弹出：离开页 200 ms 滑出；受限路由两侧瞬时（销毁旧业务树）；单目标入场：页面内切换 200 ms、12 dp 或横向 8 dp；照片飞行见 §6 | `app/.../ui/nav/AlphaNavDisplay.kt`、`MotionEnter` |
| 手势跟随 | 底部面板拖拽与进退场共用同一个进度，松手按剩余距离 × 200 ms | `ui/components/motion/AlphaOverlayMotion.kt` 的 `OverlayMotion` |
| 进度与活动 | 确定进度直接画；不确定进度为单色开口弧（1200 ms / 圈），不可见或移除动画时停止订阅帧 | `ActivityIndicator`（`AlphaMotion.kt`），共享一个 `ActivityClock` |

策略入口：`MotionPolicy(reduced, visible)`，`LocalMotionPolicy` 默认「不动画」；`ProvideAlphaMotion(visible, platformScale)` 在 Activity 根部提供，动画倍率取 Compose 的 `MotionDurationScale`（系统动画时长缩放）。需要响应「中途移除动画」的动画必须走 `animate*AsState` 路线（`rememberMotionFloat`），`Animatable.animateTo` 在开始时就固定了倍率。

## 4. 导航与返回所有权

- `AlphaNavDisplay`（app 层）替换了根栈、设置子栈、帮助子栈的 `NavDisplay`。根栈只在设置 / 帮助 / 故障排查之间播放转场，涉及设备页、运行日志、后台条件、欢迎页的切换都是瞬时。
- 转场期间背景相位被锁住（`BackdropClock.lockPhase()`），两页只以公共 G0 为取样源；离场页由 `Modifier.navigationInputGate(false)` 拒绝触摸、焦点与读屏，并在叠层之后再挂一个吞返回的处理器，保证一次返回只到达目标页一次。
- **不支持预测性返回**：清单 `android:enableOnBackInvokedCallback="false"`，所有 `NavigationBackHandler` 仍只在返回完成时执行业务操作。
- 返回所有权顺序：顶层模态叠层 → 页内返回梯子（预览、底部面板、快门）→ 当前可弹子栈 → 根栈 → 根页明确退出（`AppExitGate`）。

## 5. 页内叠层

所有菜单、气泡、提示、Snackbar、底部面板、对话框都在同一窗口的 `GlassOverlayHost` 里（规则见 AGENTS.md「页内叠层规则」）。v0.12.0 起：

- 进入：菜单 / 气泡 / Snackbar 200 ms，高面板 280 ms，遮罩与面板共用一个进度；面板从锚点侧 8 dp 或底部 12 dp 进入。
- 退场：业务内容在关闭的当帧移除，空面板与遮罩继续退场（菜单 / 对话框 120 ms，高面板 200 ms）；模态闸保持到退场末帧，再逐层归还焦点（可用锚点 → 已保存路径末端 → 下层面板）。
- 退场中重开、同一位置换内容、对话框队列推进：当帧完成，复用外壳。
- 不透明面板（遥控「更多设置」）用 `GlassBottomSheet(opaque = true, anchor)`：`viewerSheet` 实色、内部无玻璃取样，退场只下移不淡出（叠层宿主的 `shellFill`）。
- 无叠层宿主时的旧平台 `Dialog` 兼容入口已退役为一条运行日志诊断。

## 6. 照片传输

- 网格 → 预览：缩略图从格子的图像矩形飞到预览的图像矩形（280 ms，等比缩放 + 平移），落位换成预览本身；返回：当前这张照片从预览矩形飞回可见格子（200 ms）。端点拿不到、移除动画、飞行被打断、进入后台 → 直接呈现（`ui/components/motion/PhotoFlight.kt`）。
- 预览翻页完全由 `HorizontalPager` 驱动；程序缩放收尾 200 ms（几何仍为线性）；缩略图 → 清晰预览叠图 120 ms；详情抽屉保持 280 ms 入场（`Regular`）/ 200 ms 退场（`Leaving`），只动遮罩 alpha 与面板图层位移（`ViewerDetailsDrawerComposeTest` 用重组计数守住）。
- 连接过程：步骤指示用共享活动指示；就绪后 Cancel 立即失去点击与读屏操作（槽位 120 ms 淡出）；下载槽交叉 120 ms。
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
| 常驻暂停 | `photo_browser` / `viewer` / `live_view` / `more_settings` / `ble_shutter` / `logs` / `help` / `troubleshooting` | 页面组合时 `BackdropPause(reason)` |
| 转场锁 | `locked` | 导航转场、照片飞行期间 `lockPhase()` |

### 7.3 逐页：运行与暂停

- **运行**：欢迎、权限说明、设备清单、设备详情（未进入照片或遥控）、配对与连接过程、遥控模式选择、设置总览与各子页、关于。
- **进入即停**：相机照片日期列表与网格（含下载 / 多选 / 结果汇总）、遥控蓝牙快门、运行日志、帮助 FAQ 正文、故障排查正文、许可证与隐私。
- **媒体背后停钟**：单张预览与详情抽屉、遥控实时取景与 Wi-Fi 快门、更多设置抽屉。
- 页内菜单、提示、确认、重命名随发起页；后台 / 锁屏 / 失焦 / 划走 / 根页退出停钟；旋转保留相位，冷启动从 0 开始。

### 7.4 帧率自动降级

`ui/components/motion/BackdropPerfPolicy.kt`（纯逻辑）+ `BackdropFrameMetrics.kt`（接线）+ app `BackdropWindowMetrics.kt`（`Window.OnFrameMetricsAvailableListener`，只在背景运行时注册，预热 1 s）。

- 窗口 6 s、至少 48 帧；每帧预算取 `FrameMetrics.DEADLINE`（API 31+），没有则用刷新率，再没有用 60 Hz；比例 = 帧总耗时 / 预算。
- 坏窗：p95 ≥ 1.10 或超期帧 ≥ 8%。好窗：p95 ≤ 0.80 且超期帧 ≤ 2%。
- 20 → 12（连续两坏窗）→ 0（12 档再两坏窗）；12 → 20（连续三好窗且 ≥ 30 s）；定格后累计 ≥ 120 s 有播放资格的前台时间才试播 12 fps（最多三个窗口：两好窗留在 12，否则本前台周期不再试）；低内存设备只做 12 → 0；新的前台周期从默认档重新开始。

### 7.5 日志与设置

- 运行日志（`Timber.tag("AlphaBackdrop")`，在应用内「设置 → 帮助与诊断 → 运行日志」查看；logcat 里没有应用日志）只在状态变化时写：播放 / 暂停轨迹一行 `running=旧→新 reason=… blocked=… fpsCap=…`（`blocked` = 停住时仍在阻断的闸门，运行中为 `-`；停住状态下的页面切换不写日志；帧率档位变化只由降级 / 恢复那一行记录）；降级 / 恢复一行含 `from / to / reason / fpsCap / refreshHz / budget / n / p95Ratio / p95Ms / budgetMs / latePct / lowRam`（`budget` = `deadline` / `display` / `fallback`，说明毫秒数按哪个预算换算；`p95Ratio` 是无量纲的帧耗时 / 预算）。
- 设置文案：「动态背景」——「让背景彩带缓缓流动，浏览照片、拍摄或阅读长文时暂停。」/ Animated background — Gently animate the background ribbons. Motion pauses while you browse photos, shoot, or read long pages.

## 8. 守卫与测试

- `scripts/ui_motion_guard.sh --strict`：受管范围内不得内联 `tween(`、`spring(`、`CubicBezierEasing(`、`keyframes(`、`snap(`、`animateContentSize`、`expandVertically`、`shrinkVertically`，也不得省略 `animationSpec` 的 `animate*AsState`；豁免 `ui/theme/MotionTokens.kt` 与 `ui/components/motion/`。自测 `scripts/ui_motion_guard_test.sh`。
- 组合层测试一律 `mainClock.autoAdvance = false` 并用 `ProvideAlphaMotion(visible = true, platformScale = 1f)` 控制倍率；必测四点：移除动画时同帧到终态、动画中途移除动画同帧到终态、不可见时无动画、布局几何不随进度变化。
- 主要测试：`MotionTokensTest`、`MotionPolicyComposeTest`、`MotionEnterComposeTest`、`MotionOverlayInterruptionTest`、`DeviceMotionComposeTest`、`MiscMotionComposeTest`、`BrowserMotionComposeTest`、`RemoteMotionComposeTest`、`ViewerMotionComposeTest`、`PhotoFlightComposeTest`、`BackdropClockTest`、`BackdropMotionComposeTest`、`BackdropPerfPolicyTest`、`BackdropPerfMonitorComposeTest`、`BackdropWindowSamplesTest`、`PaletteContrastTest`；设备端 `AlphaNavDisplayTest`（返回所有权、转场锁、离场页输入闸）。

## 9. 已知不足与需要真机确认的点

- 模拟器与 Robolectric 都不能代表真机 GPU：动态背景叠加 Haze 模糊的帧耗时与功耗、高刷 / 可变刷新率面板上的降级闭环，只能在 arm64 真机上确认（API 35 x86_64 模拟器已确认整条链路可运行：20 → 12 → 定格、按页面暂停、转场锁）。
- 性能统计的是整个窗口的帧：用户连续约 12 秒的重操作可能让背景降档；定格后最长约 2 分钟内不恢复，若 18 秒的试播里凑不够两个好窗，本前台周期不再试。好窗门槛 `p95 ≤ 0.80` 偏紧（稳定在预算 81% 的设备升不回 20 fps，但仍是 12 fps 在动）；这些阈值等真机实测后再调。
- 「更多设置」抽屉与实时取景的实色控件在明亮画面上的观感、照片飞行的实际手感，未经真机确认。
- 单个 `GlassPopover` 跨多个锚点复用时，退场中重开不刷新锚点。
