# AlphaGPS 前端与动效整体架构核查及新版开发方案（2026-12）

- **任务性质**：只读核查与架构设计（基线 `HEAD = 1996cbe8`；未改动任何已有代码或文档，未运行 Gradle 构建/测试）。
- **核查对象**：`docs/ui-architecture-review-2026-12.md`（MiniMax M4 评审，907 行，含 64 条问题、9 条接缝、E1–E23、R1–R10、Q1–Q17、七阶段路线）。
- **硬约束基线**：仓库根 `AGENTS.md` 与 `docs/design/motion/README.md`（v0.12.0 / v0.13.0）。无 adb 设备，所有运行时行为均基于源码与测试静态推断并明确标注「推断」或「无法静态确认」；直接读码/跑脚本核实的内容标注为「亲自确认」。

---

## 0. 所有者决定与修订（2026-12-05）

> 本节记录方案定稿时所有者的决定，以及主协调人复核后的修订。**与下文正文冲突时以本节为准**；正文保留原样，作为核查记录。落地状态见 0.4，跨页反馈的逐组结论见 0.5；剩余工作见 `docs/todo.md` 的 #85（真机确认）。下文 `sharednew/.../ui/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`，`app/.../ui/` 指 `app/src/main/java/com/saschl/cameragps/ui/`。

### 0.1 已通过的决定（可直接执行）

| 项 | 决定 |
|---|---|
| Q3 设备清单 → 设备页前进腿 | 恢复磁贴到设备页的标题飞行。目标就绪前隐藏设备页，未采集、失配或超时时从结束侧入场。返回独立采集；返回途中重开同一相机时立即呈现。 |
| **后续修订（v0.16.2）** | **所有完整页面之间统一采用侧边切换动画**（覆盖 Q3 / E1 / 跨页标题与外壳飞行）：真机实测清单 → 设备页前进仍常错过首帧或无明显动画，所有者决定取消所有完整页面间的跨页标题/外壳飞行，统一为 `navigationSlide` 侧边滑动 + 下层裁剪（含 `AlphaNavDisplay` 全部页面边、`CameraDeviceManager` 设备清单 ↔ 设备页、`AndroidDeviceDetailScreen` 设备页 ↔ 照片传输 / 遥控模式 / 蓝牙快门 / Wi-Fi 遥控）；仅冷启栈替换（欢迎页 → 清单）保持瞬时，照片网格 ↔ 预览仍保留 `PhotoFlight`。 |
| Q2 标题飞行字形 | 保持 1 份（守 `docs/design/motion/README.md:146` 的预算）。仅当真机确认起止跳变明显时，再开启两份字形在进度 0.20–0.80 交叉淡入。 |
| Q17 `README.md:11` 对 `:31` | 改规格：只把 `SharedPermissionContent.kt:236` 的权限授予徽章改为瞬时；其余状态句保留 120 ms / 4 dp，并在 `README.md:11` 注明例外。 |
| Q1 背景帧率档位 | `fpsCap == 0` 不再取消前景转场与场景飞行；档位只约束动态背景的绘制。`README.md:114`、`:140`、`:146` 同步修改。 |
| Q15 叠层门控 | 目标规则：只有模态叠层打断场景飞行。实现与阶段 3（单次背景宿主）同批落地，理由见 0.2 第 4 条。 |
| Q16 照片飞行返回腿 | `PhotoFlight.kt:242` 由 `Leaving` 改为 `Regular`，与标题 / 外壳一致，随阶段 2 落地。 |
| 其余 | Q4–Q14 按 §6 的推荐默认值执行；落地阶段见 0.2 第 3 条。 |

### 0.2 修订（覆盖正文对应处）

1. **待飞窗口保持 200 ms，不改为 120 ms**（覆盖 §1.2 第 3 点与 §3.4）。200 ms 是提交 `369fc1cc` 专为首帧重的设备页加的；缩短窗口只会让「源采集成功、目标晚到」更常见，也就是更多回退。窗口写进 `TransitionSpec` 按边配置，默认沿用 `SceneTransition.kt:708` 的 `PendingWindowNanos`。
2. **新增不变量：交接落定前，目的页的共享元素与正文不可见**（补 §3.2 阶段二）。正文没有规定 pending 期间目的页如何绘制；按现状 `titleProgress` 在 `active == null` 时恒为 1f，若目的页此时可见，超时转回退会出现「先完整显示 → 变透明 → 淡入」的一次闪烁。要求：pending 期间目的页的标题 / 外壳 / 正文保持隐藏（布局为终态），起飞、回退、取消都在同一帧释放并接上对应动效。代价是 pending 期间屏幕只显示背景，最长一个待飞窗口；写入阶段 1b 的验收与 Compose 测试。
3. **阶段 1 拆为 1a 与 1b**（覆盖 §7 阶段 1）。1a 不引入新抽象，可单独进入 0.15.4；1b 引入统一声明与两阶段回退。
   - **阶段 1a 的范围**：
     - `app/src/main/java/com/saschl/cameragps/MainActivity.kt:320-325`：根栈带主题的排障深链传 `instantWhen`（Q5）。
     - `app/.../ui/device/DeviceDetailScreen.kt` 与 `sharednew/.../ui/device/DeviceDetailScreen.kt:356-372`：遥控外壳改为「蓝牙就绪并打开路由的同一回调内」`captureShell`，删除点击即采集与 app 侧取消（Q13）。
     - `app/.../ui/device/CameraDeviceManager.kt:517-526`：`openedTitle` 不再依赖前进采集后的 `pending`；`:532`、`:583` 的回退方向改为从起始侧 8 dp。
     - `sharednew/.../ui/components/motion/SceneTransition.kt`：采集失败与飞行取消的原因写入运行日志（tag `AlphaScene`），只加日志不改行为。
     - `docs/design/motion/README.md`：设备页进入与清单回退、日期列表 ↔ 网格改写为「页内横移 200 ms / 8 dp」（Q6），`CameraDeviceManager.kt:519` 的注释一并更正；`:11` 注明状态句例外（Q17）。
   - **阶段 1b 的范围**：原阶段 1 的其余部分，加上 0.2 第 1、2 条——`TransitionSpec.kt`、三张导航边表与单测、`CaptureResult`、`SceneFallbackEvent` 与 `sceneFallbackMotion`、`StateTransitionBox`、解耦 `fpsCap`、`cancel(key)`、pending 期不可见、测试夹具与生产接线一致。
   - 「仅模态叠层打断」不在这两个阶段里实现（见第 4 条）。
4. **「仅模态叠层打断」推迟到阶段 3**。`SceneTransition.kt:334-338` 的 `blocksScene = host.hasOverlay || (nested && host.entries.isNotEmpty())` 是有意为之：嵌套 `GlassBackground` 里的非模态提示画在场景层之下，代理不退休就会盖住提示；`docs/todo.md` #67 也记录了所有者「用户反馈优先于装饰动效」的委托。在嵌套背景移除之前改成只看模态，等于让提示被飞行字形盖住最长 280 ms。规则现在定下，实现随阶段 3 与 #67 同批完成。
5. **§8「不机械替换 644 处 `.dp`」的理由更正**。2026-12-05 实测（正则统计 `sharednew/.../ui` 与 `app/.../ui` 下的 `*.kt`）：裸 `.dp` 722 处、66 个取值；前 12 个取值（8 / 12 / 4 / 16 / 0 / 6 / 10 / 20 / 2 / 48 / 24 / 28 dp）占 534 处（74%），只用一次的取值 24 个。「大量是一次性几何」不成立。不做的真实理由：机械替换等于改名（约 700 行 diff，没有行为或架构收益）；令牌的价值在语义命名，而语义必须逐处判断，不能批量完成。做法不变：新代码用 `AlphaSpacing`，存量按组件渐进迁移（`docs/todo.md` #74）。
6. **运行态边界**。两轮评审都是静态分析，未编译、未跑 Gradle 测试；「先滑后瞬不可行」等时序结论是推断。修订当日在本机 x86_64 模拟器（`dshdroid`，Android 15，ARM64 转译、软件渲染）上安装并启动了 debug 构建（冷启动 1.5 s），界面完整；它适合验证交接的逻辑（是否起飞、为何取消），帧耗时不代表 arm64 真机。
7. **编号口径**。本文件 §5 的 E 编号与 `docs/ui-architecture-review-2026-12.md` §3.2 不同。`docs/todo.md` 一律用「起点 → 终点」的边名。
8. **模拟器实测：背景档位降到 0 之后，所有交接静默退回滑动**（2026-12-05）。应用自己的运行日志显示背景档位在启动后 26 秒内 20 → 12 → 0（`two_bad_windows`，帧 p95 33.8 ms 对 16.67 ms 预算，`latePct=100`），两分钟后的试播同样失败（`retry_failed`）。此后在「设置总览 ↔ 后台与运行条件」上录了四条边（前进 2、返回 2），逐帧都是滑动，一次也没有起飞；期间没有任何一行日志解释回退。这与 Q1 的判断一致：`SceneTransition.kt:182` 的 `allowed()` 读到 `fpsCap == 0` 后采集同步失败，而滑动转场照常播放。模拟器上要稳定观察飞行，须等阶段 1b 解耦 `fpsCap`；真机上如果运行日志里也有 `to=0` 的 `AlphaBackdrop` 行，「飞行时有时无」就是同一个原因。 阶段 1b 合入后场景飞行不再读背景档位；同日在原生 x86_64 调试包上用虚拟相机复核（录屏逐帧）：`fpsCap == 0` 时「设置总览 ↔ 后台与运行条件」的标题飞行照常起飞；设备页返回的标题飞行成立，长名字（两行磁贴）与目标行被顶栏盖住时落到声明的回退而不是硬切；遥控外壳从按钮起飞；带主题的排障深链两腿瞬时换页。

### 0.3 调试与验证基建（2026-12-05 新增，所有者批准）

模拟器里没有相机，设备页、工具连接卡、照片飞行都进不去。为此新增两项与上面的阶段并行的工作，两项均已合入（2026-12-05）：

1. **调试包增加 x86_64 ABI**（已合入）。`app` 与 `heif` 的调试变体在 `arm64-v8a` 之外再构建 / 打包 `x86_64`，模拟器不再经过 ARM64 转译；release 仍只有 `arm64-v8a`，发版脚本的断言不变。
2. **调试包内的虚拟相机面板，阶段 A 只做蓝牙层**（已合入，用法见 `docs/debug-virtual-camera.md`）。从 `AndroidBleTransport` 抽出传输接口，调试源集提供虚拟相机实现，经仅调试包生效的覆盖接缝注入；真实的 orchestrator、会话、状态与界面全部照常运行。面板可以增删虚拟相机，并切换连接 / 配对 / 握手 / 位置就绪 / 电量 / 应答延时 / 失败注入，用来在模拟器上把「清单 ↔ 设备页 ↔ 工具连接卡」的每条边走到各种状态。release 构建不含任何调试代码与资源。
3. **阶段 B（Wi-Fi 与照片）只做了浏览用的最小切片**。阶段 2 开始前补了一个调试源集里的虚拟照片库：经 `createAndroidWifiRemoteController` 的 `virtualPhotos` 参数注入，照片的日期列表、网格与预览可以在模拟器上打开，用来验收照片飞行。真实 Wi-Fi 握手、遥控拍摄与实时取景的模拟仍不做。

### 0.4 落地状态（2026-12-05）

| 阶段 | 状态 | 说明 |
|---|---|---|
| 1a | 已合入 | 带主题的排障深链两腿瞬时；遥控外壳在打开路由的同一回调内采集；设备页返回的标题飞行与前进采集解耦；`AlphaScene` 日志。 |
| 1b | 已合入 | `TransitionSpec.kt`、三张导航边表、`CaptureResult`、`SceneFallbackEvent` 与 `sceneFallbackMotion`、`StateTransitionBox`、两阶段回退；场景飞行不再读背景帧率档位；等待期间目的页保持隐藏。 |
| 2 | 已合入 | 照片飞行并入窗口根的场景宿主（`SceneKind.Photo`、`capturePhoto`、`scenePhotoEndpoint`、`PhotoFlightGeometry.kt`），旧的独立照片飞行状态机已删除。 |
| 3 | 已合入 | 脚手架页不再自带 `GlassBackground`，窗口根是唯一的背景、场景宿主与根叠层宿主；只有模态叠层打断场景飞行，非模态提示画在飞行之上；`BackdropPauseReason` 枚举；顶栏端点与 Snackbar 改为显式参数；`ui/dialog/` 已删除。 |
| 4 | 已合入 | `scripts/verify_ui.sh`、两个守卫的显式白名单与页面级拦截（含 `app/src/debug`）、`MotionPolicy` 携带时长倍率、`LocalAlphaHaptics`、动效原语文件整理。 |
| 5 | 已合入 | 语义颜色与间距令牌；跨页反馈逐组对齐（结论见 0.5），规则记在 `docs/ui-components-cheatsheet.md` §7「跨页规则」。 |
| 调试基建 | 已合入 | 调试包的 x86_64 ABI、虚拟相机（蓝牙层）、虚拟照片库（仅浏览），见 0.3 与 `docs/debug-virtual-camera.md`。 |

实现中补充的两条语义（规格见 `docs/design/motion/README.md` §6 与 §10「宿主语义」）：

- **起飞后才放弃的交接不再让目的页闪一下**。0.2 第 2 条的「目的页不可见」只约束等待阶段；飞行已经在屏幕上时（目标中途消失满等待窗口、照片宽高比不同，或目的页自己发现目标不可用），目的页保持原样，只有共享元素当帧落位，日志带 `afterTakeoff=true`。
- **照片飞行的两条补充**：打开途中关闭时从当前矩形反向飞回；目标在飞行中重排时从当前矩形续飞，不取消。

模拟器（API 35 x86_64，软件渲染）上已逐帧确认：背景档位为 0 时标题飞行照常起飞；设置子页、帮助 ↔ 关于、设备页返回的标题飞行；长名字与被顶栏盖住的行落到声明的回退；照片网格 ↔ 预览的飞行与比例保持。**帧耗时、Haze 模糊取样和各项手感仍未经 arm64 真机确认**，汇总在 `docs/todo.md` #85。

### 0.5 跨页反馈的逐组结论（2026-12-05）

对应评审 §2.10 的 12 组与 §7 阶段 5。所有者审过逐组建议后全部同意。规则本身记在 `docs/ui-components-cheatsheet.md` §7「跨页规则」，这里每组只留一句结论。

1. **Wi-Fi 连接失败**：全屏连接卡与页内警示卡都保留（前者是流程接管整页，后者所在页面还有别的内容）。动作角色统一为「修复动作用 `Primary`，与它并列的重试用 `Secondary`」。页内卡显示修复动作期间，页面自己的「自动连接」与手动连接降为 `Secondary`；没有修复动作时自动连接仍是 `Primary`。
2. **蓝牙侧失败**：四种容器（设备页的持续状态、受阻的快门工具、配对对话框里的流程步骤、配对失败的一次性对话框）语义不等价，各自保留。`danger` 只落在图标或短标题上：设备页「链路失败」的指引句改用次要文字色，红只在结果图标上（`docs/design/ui-v4/README.md` 已同步）；清单卡的「未配对」「相机暂停了定位」两句同理，分别用次要文字色与警示文字色，与设备页一致。
3. **权限被拒后的入口**：权限页、「去设置」的 Snackbar 入口与逐项「授予」不等价，保留。规则：权限页的「打开应用设置」是出口，用 `Secondary`；受阻工具流程里的修复动作才是主操作，用 `Primary`。
4. **「成功」的词汇**：持续状态统一用 `StatusLine`（标题行，或清单卡那种单行 `compact`）；一次性确认保留对勾或 `StatusBadge`；配对对话框的居中成功句与连接步骤的 `StepRing` 保留。`compact` 不自带语义合并，可点击的卡片仍把状态句并进自己的读屏节点。
5. **「进行中」指示器**：五种都已是 `GlassProgress*`，规则定为「整页加载 = 居中大转圈加一行正文；局部 = 槽内小转圈；确定进度 = 线性条；入口胶囊用自己的 `loading` 槽」。按规则只有许可证页不符（转圈由中改大，说明由 Caption 改 Body），日期列表本就符合。
6. **危险确认**：会断开连接或丢弃内容的确认框标 `destructive`，切换到遥控拍摄的确认框已补上；录像按钮恒为 `Danger` 且不确认，按快门操作记为例外。
7. **展开一段说明**：等价，统一为 200 ms、4 dp 的绘制层位移加淡入（`Modifier.motionTextReveal`，链接热区固定在最终位置），FAQ 行与电池优化卡共用；含控件的整块内容仍用 `MotionEnter`。
8. **状态文字变化的动效**：沿用 Q17（状态句 120 ms / 4 dp 原位上移替换，只有权限授予徽章瞬时）。许可证页的四种状态原本没有任何替换动效，已按状态类型补上（正文变化不重播）。
9. **蓝牙关闭的提示**：三种提示对应三种条件——清单警示卡看手机的蓝牙开关，遥控选择器看相机的蓝牙链路是否就绪，快门入口对话框是快门遥控与位置联动的兼容性检查——保留。文案按条件各自表述，图标跟随所在容器（清单警示卡用警示图标，选择器的提示挂在模式卡上、用模式卡自己的图标）。
10. **忙碌时的 Back**：照片浏览器（下载中）、设备页（连接中）、取景页（实时流）三处的「忙碌」含义不同，保留各自的返回处理。

第 11 组（页内切换的入场）已由阶段 1b 的转场规格表统一（见 §5），第 12 组（`scrollEdge`）是方案核查判定的误报，均无需再动。

---

## 1. 结论摘要

### 1.1 核查总评

M4 评审对「控件层已统一、问题出在动效与共享元素管线分裂」的顶层定性**成立**，且成功抓住了多处高价值真缺陷（两套共享元素系统、导航边 `pending` 过期硬切、遥控外壳未在 BLE 就绪后重采、守卫无自动触发、`SceneWiringComposeTest` 与生产接线脱节、E10 规格漂移等）。

但在逐条对照源码复核后，发现 M4 报告存在多处关键误判与偏差（64 条问题中 49 确认 / 10 修正 / 5 否定；R1–R10 中 7 确认 / 2 修正 / 1 否定；E1–E23 中 16 确认 / 6 修正 / 1 否定；Q1–Q17 中 11 确认 / 4 修正 / 2 否定），且集中在其因速率限制自行补写且未经二次复核的「叠层与反馈」「组件库覆盖度」两块，以及部分跨文件调用链路：

1. **三处关键架构误判**：
   - **R7 回退分析半颠倒，且修复方案在 Compose 下不可行**：M4 正确指出导航边 `pending` 过期会硬切，但**错称**页内状态切换边靠 `snapListReturn` / `ToolHandoffPage.takeOver` 补上了回退——实测这两者在源采集成功瞬间即锁定跳过入场，目标失败/超时**同样是硬切**。且 M4 建议「`pending` 阶段先播滑动、起飞那帧再置瞬时」会导致目标页坐标落于 `safeBounds` 之外，当帧即被 `SceneTransition.kt:242` `isInside` 取消，无法起飞。
   - **R8（问题 42）扩大事实**：`AlphaNavDisplay.kt:104` 的 `SideEffect` **只检查 `SceneKind.Title`**，不会取消 `SceneKind.Shell`（E12–E14），更不触及独立的 `PhotoFlight`（E16–E17）。
   - **Q16 漏读规格三处明文**：`docs/design/motion/README.md:24,141,142` 三次明确规定标题与外壳**返回腿必须用 `Regular`**（「返回是同一个对象在往回飞，不是退场」）；真正偏离该原则的反而是 `PhotoFlight.kt:242` 用了 `Leaving`。
2. **五处死代码/违规误报**：
   - `#26 / Q12`：`titleProgress` 是 `SceneTransition.kt:601` 的 `private fun`，被同文件 `:579,593` 直接调用，**不是死 API**。
   - `#32`：`SettingsScreen.kt:116` 与 `HelpScreen.kt:194` 的 `else -> throw` 因 `rememberNavBackStack` 元素静态类型为 `NavKey`（非 sealed）而必需，删除将**编译失败**。
   - `#24`：`DialogHost` / `DialogQueue` 在生产为 **0 调用**（`AssociatedDevicesList.kt:124` 调的是 `DeviceInfoDialogHost` 而非 `DialogHost`）；生产真正依赖的只有 `LocalDialogOverlayKey`（`DeviceInfoDialogs.kt:179`、`CapsuleDialog.kt:228,343`），且焦点完全复用 `GlassOverlayHost`，并非另起一套模型。
   - `#35`：`GlassProgressCircle` / `GlassProgressLinear`（`GlassProgress.kt:55,82`）底层即封装 `internal` 的 `ActivityIndicator`，共享 `ActivityClock`。
   - `#62`：`WifiRemoteScreen.kt:1139,1171` 的手动连接页使用 `GlassScrollingScaffold` + `contentPadding`（内容滚动穿过顶栏），默认 `scrollEdge = true` 完全合规。
3. **四处统计与覆盖度失真**：
   - `#16`：按压「3/8」误把不可点的 `InfoTag`、已有按压动效的 `GlassSwitch`（thumb 24→28 dp）和 `GlassShutterButton`（内圆 `rememberPressScale(0.78f)`）列入缺失。
   - `#23`：颜色角色外「80 次（19%）」含 `ui/theme/` 内部 16 次、布尔标志 `isDark` 21 次、已登记视觉令牌 22 次；业务页面 M3 字段泄漏实为 **0 次**，仅 `components/glass/` 内 21 次。
   - `#50`：`WifiPhotoBrowser.kt:277-280` 是拖拽多选边缘自动滚动（手指输入物理），非装饰动画；仅 `WifiPhotoViewer.kt:935` 违反 `README.md:45`。
   - `E15` 表格写「瞬」，与代码 `WifiPhotoBrowser.kt:382-394` 的 200 ms + 8 dp 横移及 M4 自家 `#57` 自相矛盾；`E19` 误判 `TroubleshootingScreen` 在来自清单时仍登记了端点（实为 `sceneKey = null`，未登记）。

### 1.2 新版架构核心策略

1. **统一抽象建在「窗口过渡协调层」而非导航栈层**：`TransitionSpec` + 类型安全 `SceneKey` 同时服务 `AlphaNavDisplay`（导航边）与 `TransitionContainer`（页内状态切换边），覆盖全部 E1–E23 与页内高频边。
2. **两阶段确定性回退，彻底消灭硬切**：
   - 阶段一（提交前源采集失败）→ 同步走声明式 `fallback`（导航边滑动 / 页内边定向位移）。
   - 阶段二（提交后目标失配或超时）→ 目的页始终在终态布局，由 `SceneTransitionHost` 发出 `SceneFallbackEvent`，目的页仅在绘制层（`graphicsLayer`）补播一次平滑淡入+短位移，不触发 `NavDisplay` 重建、不破坏 `boundsInRoot()`。
3. **唯一共享元素宿主 + 统一门控**：`SceneTransitionHost` 承接 `Title` / `Shell` / `Photo` 三类飞行；统一采用 **120 ms 墙钟待飞窗口**、**仅模态叠层阻断**（`hasOverlay`）、**解耦背景 `fpsCap`**、**返回腿统一 `Regular` 曲线**、**工具外壳统一就绪打开瞬间采集**。
4. **五阶段务实落地**：阶段 1 即可独立交付并解决「神奇移动」全部核心痛点（零硬切、E2 返回解耦、E13 遥控外壳生效、E10 修正、可观测日志与生产一致性测试），不捆绑 644 处 `.dp` 机械改写或过度抽象。

---

## 2. 核查结果

> 判定口径：**确认** = 事实与定性均与源码一致；**修正** = 核心问题存在，但范围/数字/成因/行号或修复建议有误；**否定** = 结论与源码/规格直接矛盾；**无法静态确认** = 依赖真机运行态。

### 2.1 统计类数字复核

| 核查项 | M4 报告值 | 本轮复核方法 | 本轮实测结果 | 判定 |
|---|---|---|---|---|
| 裸 `.dp` 数量 | 644 处（UI 两目录排除 `ui/theme/`） | Python 扫描两 UI 目录（排除 `ui/theme/`），正则 `\b\d+(?:\.\d+)?\.dp\b` | 总计 **644 处**（代码 643 处、注释 1 处）；Top 值 `8.dp` 104、`12.dp` 60、`4.dp` 56、`16.dp` 54（M4 分值表多出值系含入 `ui/theme/` 或未加词边界） | **修正**（总数对，分值略偏） |
| 颜色角色外读取 | 80 次（约 19%） | Python 扫描两 UI 目录 `(AlphaTheme\.colors\|colors)\.[a-zA-Z]+` | 含 `ui/theme/` 为 335 角色内 / **80 角色外（19.3%）**；但排除 `ui/theme/`(16)、布尔 `isDark`(21)、合法非 8 角色令牌(22) 后，真正的 M3 字段读取仅 **21 次，且全在 `components/glass/` 内，业务页面 0 次** | **修正** |
| 跨页反馈不一致 | 12 组 | 逐组对照源码核实 | 第 12 组（`scrollEdge`）系误报；第 6 组录像按钮、第 10 组忙碌 Back 属业务交互差异；第 7 组 FAQ 刻意不移命中区。真正应收敛的纯视觉不一致约 **7–8 组** | **修正** |
| 按压动效覆盖 | 3 / 8 可点组件 | 逐文件读 `Glass*.kt`、`CapsuleButton.kt`、`InfoTag.kt` | `InfoTag` 不可点；`GlassSwitch` 与 `GlassShutterButton` 已有各自按压反馈（分别用 `rememberMotionFloat` / `rememberPressScale`）；真正无按压缩放的可点玻璃组件为 `GlassRadio`/`GlassTileAction`/`GlassSegmented`/`GlassMenuRow`（走 ripple 或指示器移动） | **修正** |
| 触感调用 | 4 文件、3 种 `HapticFeedbackType` | 全仓扫描 `LocalHapticFeedback` / `HapticFeedbackType` | 确为 **4 个文件**，但只用了 **2 种**类型（`LongPress` 与 `TextHandleMove`），非 3 种 | **修正** |
| Snackbar 手工挂载 | 12 处 | 全仓扫描 `GlassSnackbarHost(`（排除定义文件） | 确为 **12 处**；但仅 6 处（加设置子卡共 7 处）位于 `GlassPageScaffold` 页面内，其余 5 处不使用脚手架且带定制 `above` / `hasOverlay` | **修正** |
| 状态组件生产使用 | `StatusBadge` 1 / `StatusRow` 1 / `StatusLine` 2 | 全仓扫描生产目录 | `StatusBadge` **1 处**（`SharedPermissionContent.kt:240`）、`StatusRow` **1 文件 3 处**（`DeviceHeroContent.kt:509,513,514`）、`StatusLine` **2 处**（`BleShutterScreen.kt:293`、`WifiConnectFallbackContent.kt:230`） | **确认** |
| `titleProgress` 生产使用 | 0 处（死 API） | 全仓扫描 `titleProgress` | 为 `SceneTransition.kt:601` 的 **`private fun`**，在同文件 `:579` 与 `:593` 被调用 **2 次**（服务生产在用的 `sceneBodySettle` / `sceneSubtitleSettle`） | **否定** |
| 守卫现状 | 样式 142 文件 0 违规；动效 141 文件 0 违规 | 直接运行 `scripts/ui_style_guard.sh`、`scripts/ui_motion_guard.sh --strict` 及两份 `*_test.sh` | 样式 142 文件 0 违规（自测 70/70 过）；动效 141 文件 0 违规（自测 54/54 过）；无 `.github`/`.githooks`/自定义 `.git/hooks` | **确认** |

### 2.2 问题清单逐条核查（全 64 条：P1 12 条 + P2 32 条 + P3 20 条全部复核）

> 注：要求 P1/P2 全核、P3 至少抽查 1/3；本轮已将全部 64 条逐一对照源码核完。

#### P1（12 条）

| # | 判定 | 核查结论与依据（`路径:行号`） |
|---|---|---|
| 01 | **确认** | `SceneTransition.kt:135,137,155-183,254-291,337,708` 与 `PhotoFlight.kt:105-129,150-157,166-169,180,240-246`、`WifiRemoteScreen.kt:856-865` 确为两套完全独立系统（亲自确认）。 |
| 02 | **确认** | `SceneWiringComposeTest.kt:244-246,275-279`（M4 行号 `:239-241,281-285` 略偏）确无生产 `CameraDeviceManager.kt:518-525` 的 `if (captured) titleHost?.cancel()`（亲自确认）。 |
| 03 | **确认** | `AlphaNavDisplay.kt:91-92,104` 仅匹配 `SceneKind.Title`，无法承接 `Shell`（亲自确认）。 |
| 04 | **确认** | `MainActivity.kt:320-325,537-542` 未传 `instantWhen`，带 topic 的 `Troubleshooting(topic)` 实际走 280 ms 滑动，与 `docs/design/motion/README.md:52,147` 冲突（亲自确认）。 |
| 05 | **确认** | `CameraDeviceManager.kt:532,583` 调 `HostedPageEnter(shiftFromEnd = true, shiftY = 0.dp)`，即 `AlphaPageMotion.kt:37-68` 的 200 ms 淡入 + 8 dp 横移，而非 `README.md:34,147` 所称「§4 标准滑动」（280 ms 全宽）（亲自确认）。 |
| 06 | **确认** | `appTitleSceneKey`（`MainActivity.kt:537-542`）、`settingsTitleSceneKey`（`SettingsScreen.kt:216-220`）均 `private` 且无测试；采集、登记确分散多处且不匹配静默降级（亲自确认）。 |
| 07 | **确认** | `SharedDeviceList.kt:284-292` 的 `maxLines = 2, overflow = Ellipsis` 与 `SceneTransition.kt:449-452` 单行无溢出无省略要求直接冲突，与 `docs/todo.md` #77 同源（亲自确认）。 |
| 08 | **确认** | `CameraDeviceManager.kt:526` 仅在 `captured == true` 时记录 `openedTitle`，导致前进采集失败时 `:581,607-612` 返回腿同样失效（亲自确认）。 |
| 41 | **修正** | 导航边命中 `matchingPending` 置瞬时后若 `pending` 过期或目标失败确为硬切（`AlphaNavDisplay.kt:91-95,136` + `SceneTransition.kt:168-177`，亲自确认）。**修正两点**：① 页内状态切换边（`snapListReturn` / `ToolHandoffPage.takeOver`）在目标失配时**同样硬切**，并未补回退（详 §2.6）；② M4 提出的「pending 阶段先播滑动、起飞那帧再置瞬时」不可行（滑入中坐标在 `safeBounds` 外会立刻被 `isInside` 取消）。 |
| 42 | **否定** | `AlphaNavDisplay.kt:102-107` 仅判断 `SceneKind.Title`，**不会**取消 `SceneKind.Shell`（E12–E14），更不触及独立的 `PhotoFlight`（E16–E17）；对 E2 而言，在返程飞行中途真正切离 `Devices` 根目的地时取消旧标题飞行是防穿帮的正确行为（亲自确认）。 |
| 43 | **确认** | 遥控拍摄点击即采集（`sharednew/.../device/DeviceDetailScreen.kt:360`），BLE 未就绪时 `app/.../device/DeviceDetailScreen.kt:238` 取消（M4 写 `:230-232` 略偏），异步就绪回调 `:208` 调 `onRemoteControl`→`openRemoteEntry`（`:124-131`）不重新采集，与 `README.md:142` 不符（亲自确认）。 |
| 49 | **确认** | `.github/`、`.githooks/` 不存在，`.git/hooks` 仅 `.sample`，`AGENTS.md` 验证命令不含守卫，两个守卫确无任何自动触发（亲自确认）。 |

#### P2（32 条）

| # | 判定 | 核查结论与依据（`路径:行号`） |
|---|---|---|
| 09 | **确认** | `SceneTransition.kt:614-632` 确只绘制较大端字形并等比缩放（`SceneTransitionComposeTest.kt:146` 断言）；两端字重/字距跳变为静态推断（亲自确认代码，运行时推断）。 |
| 10 | **确认** | `SceneTransition.kt:156-250,663-672` 各取消路径均静默 `cancel()`，全仓仅 `CameraDeviceManager.kt:528` 输出日志（亲自确认）。 |
| 11 | **确认** | `PhotoFlight.kt:150-157` 仅 2 帧窗口（`repeat(2) { withFrameNanos {} }`），与 `SceneTransition.kt:708` 200 ms 墙钟不一致（亲自确认）。 |
| 12 | **确认** | `PhotoFlight.kt:125-128` 先 `pending = null` 再检查 `hasSamePhotoAspect`，失败静默无回退（亲自确认）。 |
| 13 | **确认** | `WifiRemoteScreen.kt:859-864` 将 `windowSize`/`gridOptions.gridSize`/`savedFilter`/`browser.pageRevision` 放入 `remember` key，任一变化即销毁在飞状态（亲自确认）。 |
| 14 | **确认** | 四条入场管线并行且 `README.md:147` 用「§4 标准滑动」指代 200 ms+8 dp `HostedPageEnter` 确有概念混淆（亲自确认）。 |
| 15 | **修正** | pace 选择实际分散在 **5 处**（另含 `WifiPhotoViewer.kt:1259-1262`），M4 在 S-4 列了 5 处但在问题 15 写 4 处；收敛必要性成立（亲自确认）。 |
| 16 | **修正** | 统计「3/8」有 3 处错误：`InfoTag.kt:59-61` 不可点；`GlassSwitch.kt:107-112` 已有 `rememberMotionFloat` 按压展宽；`GlassShutterButton.kt:78-82` 已用 `rememberPressScale(0.78f)` 专缩内圆。真正未接按压缩放的可点玻璃组件为 `GlassRadio`/`GlassTileAction`（`GlassSelectionControls.kt:101,293`）、`GlassSegmented`（`GlassSegmented.kt:114`）及 M4 漏计的 `GlassMenuRow`（`GlassPopover.kt:311,320`）（亲自确认）。 |
| 17 | **修正** | 4 个文件直调 `LocalHapticFeedback` 与 `hapticsEnabled` 逐层透传均确认；但 `HapticFeedbackType` 仅 **2 种**（`LongPress`、`TextHandleMove`），非 3 种（亲自确认）。 |
| 18 | **确认** | `app/.../service/EventSoundPlayer.kt:21` 仅被 `LocationSenderService.kt:54,163` 使用，UI 层 0 调用，对应 `docs/todo.md` #65（亲自确认）。 |
| 19 | **修正** | 12 处手工挂载确认；但仅 6 处页面 + 1 处设置子卡（`BatteryOptimizationCard.kt:45`）在 `GlassPageScaffold` 下，其余 5 处（`DeviceDetailScreen.kt:279`、`WifiPhotoViewer.kt:1654`、`WifiPhotoBrowser.kt:506`、`WifiRemoteControlScreen.kt:382`、`WifiRemoteScreen.kt:1069`）不用脚手架且有定制 `above`/`hasOverlay`，无法全部并入 `GlassPageScaffold`（亲自确认）。 |
| 20 | **确认** | `StatusBadge` 1 处、`StatusRow` 1 文件 3 处、`StatusLine` 2 处（见 §2.1 统计复核，亲自确认）。 |
| 21 | **确认** | `scripts/ui_motion_guard.sh:21-23,188-189` 整目录豁免 `components/motion/` 且不查 transition 默认 spec / 页面层 `animate(` / `Animatable`；但豁免不可粗暴改为「只豁免 `MotionTokens.spec(`」，应改逐文件白名单（亲自确认）。 |
| 22 | **确认** | `scripts/ui_style_guard.sh:38` 仅 4 类正则，未覆盖 M3 控件、角色别名与高频间距（亲自确认；但是否应拦截 `.dp` 见 §3.5）。 |
| 23 | **修正** | `AlphaColors` 暴露全部 M3 字段（`Color.kt:20-136`）确认；但「80 次（19%）生产混用」含 `ui/theme/`(16)、`isDark`(21)、合法视觉令牌(22)，实际 M3 字段读取仅 **21 次且全在 `components/glass/` 内**（`CapsuleButton` 14、`GlassBackground`/`GlassSurface`/`GlassTopBar`/`BackdropGeometry` 5、`CapsuleDialog` 2），业务页面 0 处（亲自确认）。 |
| 24 | **修正** | `AssociatedDevicesList.kt:124` 调的是 `DeviceInfoDialogHost`（用 `DeviceDialogs`），**并非 `DialogHost`**；`DialogHost`/`DialogQueue` 在生产代码为 **0 调用**；生产依赖的是 `DialogHost.kt:9` 的 `LocalDialogOverlayKey`（`DeviceInfoDialogs.kt:179`、`CapsuleDialog.kt:228,343`），且焦点完全走 `GlassOverlayHost`，并非另起焦点模型（亲自确认）。 |
| 25 | **确认** | `components/motion/BackdropMotion.kt`（49 行）与 `theme/BackdropMotion.kt`（70 行）同名异责（亲自确认）。 |
| 26 | **否定** | `titleProgress` 是 `SceneTransition.kt:601` 的 `private fun`，在同文件 `:579,593` 被 `sceneBodySettle` / `sceneSubtitleSettle` 调用，**不是死 API**，删除会破坏编译（亲自确认）。 |
| 27 | **确认** | `HelpScreen.kt:139,168,180,185,190` 重复 5 次 `BackdropPause("help")`（亲自确认）。 |
| 28 | **确认** | `SettingsScreen.kt:96,110` 走 `LocalSettingsSectionSceneKey`，`:204` 直接传 `sceneKey`（亲自确认）。 |
| 29 | **确认** | `GlassPageScaffold.kt:62` 自带 `GlassBackground` 使全部 8 个脚手架调用点变为 `nested = true`（`SceneTransition.kt:337`），连非模态叠层也阻断场景；补正：除根实例外共有 7 处嵌套 `GlassBackground` 定义（14 条调用路径），见 `docs/todo.md` #67（亲自确认）。 |
| 44 | **确认** | `DeviceDetailTopBar.kt:67` 的 `sceneSubtitleSettle(sceneKey, entering = true)` 因 E1 前进取消而生产失效；`sceneBodySettle` 全部 3 处均为 `entering = true`（亲自确认）。 |
| 45 | **确认** | `DeviceTitleKey`（data class 两侧构造）、`SettingsDestination`/`HelpDestination`（data object）、`"$cameraKey/tool/photo"`（字符串拼接）三种 key 机制混用（亲自确认）。 |
| 46 | **确认** | 根与嵌套背景对非模态叠层的阻断规则不一致（`SceneTransition.kt:334-338`、`GlassOverlayHost.kt:65`）且规格未逐类写明（亲自确认）。 |
| 47 | **确认** | `WifiConnectionOverlay.kt:160-161,307` 仅在 `Progress` / `Ready` 帧绑定 `shellKey`（亲自确认）。 |
| 50 | **修正** | `WifiPhotoViewer.kt:19,935-943` 页面直调 `animate(...)` 确违 `README.md:45`（**确认**）；但 `WifiPhotoBrowser.kt:273-287` 是拖拽多选边缘自动滚动（`scrollBy` 按 60 Hz 归一化），属手势输入物理，非装饰动画违规（**否定该半条**）（亲自确认）。 |
| 51 | **确认** | `scripts/ui_motion_guard.sh:188-189` 按目录前缀整目录豁免 `components/motion/`（亲自确认）。 |
| 53 | **确认** | 6 种进度状态、3 处 `MotionDurationScale` 读取（`AlphaMotion.kt:77`、`SceneTransition.kt:345`、`components/motion/BackdropMotion.kt:20`）与多套取消逻辑事实均成立（亲自确认；合理边界见 §3.5）。 |
| 57 | **确认** | `WifiPhotoBrowser.kt:382-394` 的日期↔网格实为 200 ms + 8 dp 横向 `MotionEnter`，与 `README.md:54` 不符；同时指出 M4 在自家 E15 错写为「瞬」（亲自确认）。 |
| 58 | **修正** | 跨页反馈确有多处视觉词汇不统一（失败、成功、加载）；但第 6 组录像按钮、第 10 组忙碌 Back 属业务交互差异，第 7 组 FAQ 刻意不移链接热区，第 12 组系误报（见 #62）。有效视觉不一致约 7–8 组（亲自确认）。 |
| 59 | **确认** | `SharedPermissionContent.kt:236`、`DeviceHeroContent.kt:256,264,367`、`DeviceInfoDialogs.kt:594`、`SharedBackgroundConditionRow.kt:42` 等均用 `motionReplacement`，与 `README.md:11` 瞬时原则存在口径张力；状态色/危险操作可用性/实时帧均保持瞬时（亲自确认）。 |
| 60 | **确认** | `README.md:49`（「离开相机页面」不在导航栈）、`:52`（FAQ → 隐私不存在，且 `HelpScreen.kt:204` KDoc 同错）、`:97`（`more_settings` 实为叠层票据 `WifiRemoteParametersSheet.kt:886`）三处规格漂移全确认（亲自确认）。 |

#### P3（20 条全部核查）

| # | 判定 | 核查结论与依据（`路径:行号`） |
|---|---|---|
| 30 | **确认** | `HelpScreen.kt:110,146-147` 与 `MainActivity.kt:374`（M4 写 `:352-357` 略偏）确为一半硬编码一半注入（亲自确认）。 |
| 31 | **确认** | `HelpScreen.kt:118-127` 单向判断 `last() == About` 与 `:207-211` `helpAboutEdge` 双向判断重复（亲自确认）。 |
| 32 | **否定** | `rememberNavBackStack` 返回 `NavBackStack<NavKey>`，`destination` 静态类型为非 sealed 的 `NavKey`（`HelpScreen.kt:129-131` 注释已明示），删除 `else -> throw` **无法编译**（亲自确认）。 |
| 33 | **确认** | `app/.../device/DeviceDetailScreen.kt` 与 `sharednew/.../device/DeviceDetailScreen.kt` 同名异责；`app/.../settings/SettingsCard.kt:1-14` 为薄别名（亲自确认）。 |
| 34 | **确认** | `GlassPageScaffold.kt:35-60` 无 `titleOnTextLayout`，`SharedSettingsScreen.kt:27`/`AboutScreen.kt:87`/`TroubleshootingScreen.kt:35` 三处手写 `CompositionLocalProvider`（亲自确认）。 |
| 35 | **否定** | `GlassProgress.kt:55,82`（`GlassProgressCircle`/`GlassProgressLinear`）内部即调用 `internal fun ActivityIndicator`，共享 `ActivityClock`，并非弃用 `ActivityIndicator`（亲自确认）。 |
| 36 | **修正** | `.dp` 644 处确认；`AlphaDimens` 在 `ui/theme/` 外实际有 **10 个**令牌 ≤2 次引用（其中 `buttonHeight`/`primaryButtonHeight`/`heroButtonHeight` 为 **0 次引用**），非 M4 所称 7 个（亲自确认）。 |
| 37 | **确认** | `WifiConnectionOverlay.kt:178-185` `retired = true` 确在访问内永久退休，但 `:163` 注释表明系有意防止媒体页返回后误飞（亲自确认）。 |
| 38 | **确认** | `WifiConnectionOverlay.kt:150-154` `takeOver` 在挂载时 `remember` 一次（亲自确认）。 |
| 39 | **确认** | `PhotoFlight.kt:110-114` 在 `active != null || pending != null` 时放弃返回采集（亲自确认）。 |
| 40 | **确认** | `AlphaOverlayMotion.kt:139-157,181` 含 7 个未入 `MotionTokens` 的位移/缩放/不透明阈值常量（亲自确认）。 |
| 48 | **确认** | `SceneTransition.kt:197-207,229-238` insets/viewport/anchor 变化均静默 `cancel()`（亲自确认）。 |
| 52 | **确认** | `app/src/debug/java/com/saschl/cameragps/ui/preview/GlassComponentsPreview.kt` 存在且不在 `SOURCE_DIRS`；`ui_style_guard.sh:38` 正则盲区确认（亲自确认）。 |
| 54 | **确认** | 重复常量及 `TransmissionDot.kt:29-30`（三角波）vs `WifiConnectionOverlay.kt:506-507`（余弦）均确认（亲自确认）。 |
| 55 | **确认** | `AlphaMotion.kt:116,126` 与 `AlphaOverlayMotion.kt:244` 三重载，三处生产调用均传 `MutableInteractionSource`，public 重载模块外 0 调用（亲自确认）。 |
| 56 | **确认** | `HostedPageMotion.kt:13-34` 为单行转调+RTL，且 `WifiConnectionOverlay.kt:155` 在 sharednew 内调用 `HostedPageEnter`（亲自确认）。 |
| 61 | **确认** | `DeviceDetailLogic.kt:24-43` `DeviceConnectionButton`/`deviceConnectionButton` 在 main 代码 0 引用（亲自确认）。 |
| 62 | **否定** | `WifiRemoteScreen.kt:1139,1171` 用 `GlassScrollingScaffold` + `contentPadding`（内容滚过顶栏），`scrollEdge = true` 符合 `README.md:160`；`WifiRemoteControlScreen.kt:787,820` 用 `Scaffold` + 外部 `Modifier.padding(padding)`（内容不滚过顶栏），故传 `scrollEdge = false`（亲自确认）。 |
| 63 | **确认** | `WifiRemoteParametersSheet.kt:537,862` 停滚后固定 `delay(120L)`，不读 `MotionPolicy`；语义上属防抖停顿而非装饰动效（亲自确认）。 |
| 64 | **确认** | `WifiPhotoViewer.kt:516-520,1270-1283,1315,1328` 抽屉退场期间 `modalActive` 保持 true，与 `README.md:65` 叠层退场保持模态闸口径一致（亲自确认）。 |

### 2.3 根因 R1–R10 核查

| 根因 | 判定 | 简要依据 |
|---|---|---|
| R1 声明分散、不匹配静默降级 | **确认** | 3 处 key 派生 + 5 处采集 + 5 处登记，无编译/测试契约（亲自确认）。 |
| R2 `AlphaNavDisplay` 只认 Title | **确认** | `AlphaNavDisplay.kt:91-92,104`（亲自确认）。 |
| R3 端点门槛多且全静默 | **确认** | `SceneTransition.kt:156-250,663-672`，仅 `CameraDeviceManager.kt:528` 记日志（亲自确认）。 |
| R4 Title 只画较大字形 | **确认** | `SceneTransition.kt:614-632`；观感跳变为推断（亲自确认代码）。 |
| R5 两套系统门控/窗口/宿主不同 | **确认** | `SceneTransition.kt` vs `PhotoFlight.kt`（亲自确认）。 |
| R6 测试与生产接线脱节 | **修正** | `SceneWiringComposeTest.kt:275-279` 与生产不符及 2/3 key 函数无测试**确认**；但「所有者不满部分来自测试错误保证」属无法证实的心理推断。 |
| R7 最坏回退是硬切 | **修正** | 导航边 `pending` 过期硬切**确认**；但 M4 错称页内边靠 `snapListReturn`/`takeOver` 补了回退（实际**同样硬切**），且 M4 的修复方案不可行（详 §2.6）。 |
| R8 任一栈提交静默取消页内飞行 | **否定** | `AlphaNavDisplay.kt:104` 仅查 `SceneKind.Title`，不影响 E12–E14（Shell）和 E16–E17（PhotoFlight）；离开当前根页时取消旧 Title 飞行是正确防穿帮（亲自确认）。 |
| R9 遥控外壳采集时机与规格不符 | **确认** | `sharednew/.../device/DeviceDetailScreen.kt:208,360` + `app/.../device/DeviceDetailScreen.kt:124-131,238` vs `README.md:142`（亲自确认）。 |
| R10 端点 key 构造不统一 | **确认** | data class / data object / 字符串拼接三种混用（亲自确认）。 |

### 2.4 逐边表 E1–E23 核查

| 边 | 判定 | 核查说明（仅列修正/否定/关键补充） |
|---|---|---|
| E1 | **确认** | 前进 `captureTitle` 后立刻 `cancel()`（`CameraDeviceManager.kt:518-525`），实际走 `HostedPageEnter` 200 ms + 8 dp 淡入横移（`:583`）。 |
| E2 | **修正** | 主路径确认；删去回退条件 ⑩（R8 仅针对切走根目的地）；**补正**：`snapListReturn` 在源采集成功后即置 true（`:607-612`），若目标磁贴 2 行/滚出/超时，同样表现为**硬切**而非回退滑动。 |
| E3–E9 | **确认** | 均与源码一致；补充：目标端失败或 200 ms 超时时均触发 R7 硬切。 |
| E10 | **确认** | `MainActivity.kt:320-325` 无 `instantWhen`，实际为 280 ms 滑动，与 `README.md:52,147` 矛盾。 |
| E11 | **确认** | 根栈滑动，与设计一致。 |
| E12 | **修正** | 异步就绪后采集确认；删去回退条件中的「任一根栈提交（R8）」；补充目标非 Progress/Ready 时 `ToolHandoffPage.takeOver` 已为 true 亦会硬切。 |
| E13 | **修正** | BLE 未就绪取消后不重采确认（行号 `:238`）；删去「任一根栈提交（R8）」。 |
| E14 | **修正** | `closeToolHandoff` 与 `retired` 确认；删去「任一根栈提交（R8）」。 |
| E15 | **否定** | 代码 `WifiPhotoBrowser.kt:382-394` 使用 `MotionEnter(shiftX = AnchorShift * direction, shiftY = 0.dp)`，实际为 **200 ms 淡入 + 8 dp 横移**，非 M4 表中所写「瞬」（M4 与自家 `#57` 矛盾）。 |
| E16–E17 | **确认** | 2 帧窗口、宽高比不匹配静默无回退、`remember` key 抖动、`requestReturn` 被在飞阻断均确认（`PhotoFlight.kt:110-129,150-157`、`WifiRemoteScreen.kt:856-865`）。 |
| E18 | **修正** | 欢迎→清单确为栈替换瞬时（`MainActivity.kt:273-283`）；但「离开相机页」不在导航栈里（M4 在 `#60` 已自证，却未修正 E18）。 |
| E19 | **修正** | 实际走滑动确认；但 M4 称「目标端点已登记但不可达」**错误**——`MainActivity.kt:386-388` 计算 `sceneKey = appTitleSceneKey(Devices, Troubleshooting()) = null`，故 `TroubleshootingScreen.kt:33-34` 的 `endpoint` 为 `null`，**根本未登记**。 |
| E20–E23 | **确认** | 与源码一致（E20 同 E10 规格漂移）。 |

### 2.5 Q1–Q17 与 §8.1 裁决、自补两块复核

**Q1–Q17 事实前提核查**（完整推荐默认值见 §6）：
- **确认（11 条）**：Q1、Q2、Q3、Q4、Q5、Q6、Q7、Q8、Q11、Q13、Q17。
- **修正（4 条）**：Q9（业务页 M3 泄漏实为 0，仅 `components/glass/` 内 21 次）、Q10（不可粗暴只豁免 `MotionTokens.spec(`，应按文件白名单）、Q14（页内边目标失败同样硬切，且修复不可用「先滑后瞬」）、Q15（嵌套 `GlassBackground` 实为 7 个定义 / 14 条调用路径，非 11 处）。
- **否定（2 条）**：**Q12**（`titleProgress` 是 `private` 在用方法，非死 API）、**Q16**（`README.md:24,141,142` 已三处明确规定标题与外壳返回必须用 `Regular`，并非遗漏；应反过来对齐 `PhotoFlight.kt:242` 改用 `Regular`）。

**M4 自补两块与 §8.1 两条裁决复核**：
- **§8.1 否定 E #1**（清单→排障无主题是否返回 key）：**M4 对，E 错**（`MainActivity.kt:539-541` 要求 `from == AppDestination.Help`，清单来访返回 `null`）。但 M4 自身在 E19 仍漏看了 `MainActivity.kt:386-388` 传 `null`，误判目标页登记了端点。
- **§8.1 否定 E #2**（`BackdropPause` 计数）：**M4 对，E 错**（实测精确为 12 处 `BackdropPause` 覆盖 7 个 reason + `WifiRemoteParametersSheet.kt:886` 叠层票据 `more_settings` = **13 个暂停点 / 8 个 reason**）。
- **自补区 C（叠层与反馈）与 D（组件库覆盖度）评价**：本轮所有重大事实误判几乎全部落在这两块未做二次复核的区域——`DialogHost` 生产调用误判（#24）、`InfoTag`/`GlassSwitch`/`GlassShutterButton` 按压误判（#16）、`HapticFeedbackType` 数量误判（#17）、`titleProgress` 死 API 误判（#26）、`ActivityIndicator` 漏看 `GlassProgress` 封装（#35）、颜色角色外 80 次夸大（#23）、以及虚构文件名 `WifiPhotoBrowserTopBar.kt`（实际文件为 `WifiPhotoTopBar.kt:82`）。

### 2.6 R7 逐帧时序深度还原（导航边 vs 页内状态切换边）

**一、导航边（`AlphaNavDisplay.kt` + `SceneTransition.kt`）**：
1. **点击事件帧（t = 0，提交前）**：`SharedSettingsCard.kt:192`（前进）或 `captureNavigationTitleOnBack`（返回）调用 `titleHost.captureTitle(key)` → 同步写入 `pendingState.value = request`，启动 `UNDISPATCHED` 协程挂起在第一个 `withFrameNanos`（`SceneTransition.kt:168-169`）。随后修改 `backStack`。
2. **Frame 0 组合阶段**：`AlphaNavDisplay.kt:79-101` 的 `remember(stack, animate)` 执行 → `Snapshot.withoutReadObservation` 读到 `matchingPending = true` → `:94` `navigationMotion` 返回 `Instant` → `:95-98` `snap = true`，`generation = history.generation + 1` → `:136` **`key(generation)` 改变，重建整个 `NavDisplay`**。旧页当帧卸载，新页以 `EnterTransition.None togetherWith ExitTransition.None` 立即组合（**不跑滑动转场**）。
3. **Frame 0 布局与绘制阶段**：
   - *成功路径*：新页标题布局完成，`onGloballyPositioned` + `onTextLayout` 在 Frame 0 绘制前触发 `host.update()` → `start()` 将 `pending → active` → Frame 0 绘制时真实标题隐藏（`hidesTitle == true`），`SceneTransitionLayer` 在源坐标绘制代理，随后沿 `flightJob` 逐帧飞行 280 / 200 ms。
   - *失败/超时路径*：若新页标题文本不符/两行/省略/在安全区外/被叠层阻断，Frame 0 布局即 `cancel()`；若新页首帧未注册端点，`pendingJob` 在 Frame 0 之后持续 `withFrameNanos` 轮询直至 **200 ms 墙钟到期**（`SceneTransition.kt:172-177`，发生在**换页之后**）清空 `pendingState`。此时 `NavDisplay` 早已在 Frame 0 完成瞬时切换且不观察 `pendingState`；`sceneBodySettle` 读 `titleProgress` 在 `active == null` 时恒返 `1f`（`:602`）。**用户看到的是纯硬切（既无飞行、也无滑动、也无正文落位）。**

**二、页内状态切换边（清单↔设备页、设备页↔工具外壳、照片网格↔预览）**：
- **E2 设备页→清单**：`CameraDeviceManager.kt:607-612` 在关闭回调里 `captureTitle(returning = true)` 后**立刻**置 `snapListReturn = true`，紧接着 `selectedDeviceAddress = null`。`HostedPageEnter(settled && !snapListReturn)`（`:532`）在 Frame 0 收到 `settled = false`，`rememberEnterProgress` 将 `target` 锁定为 `1f`（`AlphaPageMotion.kt:39`）。若清单磁贴因两行换行、滚出视口或超时而未起飞，**`snapListReturn` 不会重播入场 → 同样是硬切**。仅当**源采集阶段**就失败（如顶栏已收拢、`openedTitle == null`）时，`snapListReturn == false` 才走 `HostedPageEnter`（且方向是 `shiftFromEnd = true` 的 8 dp 淡入，并非「滑动落位」）。
- **E12–E14 设备页↔工具外壳**：`ToolHandoffPage`（`WifiConnectionOverlay.kt:150-155`）在挂载时一次性 `remember` 计算 `takeOver = (pending 匹配)`；注释 `:149` 甚至明写 `Completing or cancelling the shell must not start a second entrance`。若目标帧不是 `Progress`/`Ready`（`:307`）或 Shell 比例超限，`pending` 被取消后 **同样硬切**。
- **E16–E17 照片网格↔预览**：`WifiRemoteScreen.kt:898` `showViewer` 瞬切，无外层页面过渡；若 2 帧到期或 `hasSamePhotoAspect` 失败，**同样硬切**。

**结论**：M4 认为「只有导航边会硬切、页内边靠 `snapListReturn`/`takeOver` 补了回退」不成立。**全应用全部两类边在「源采集成功 → 目标匹配失败」这一区间内，目前全部是硬切。**

---

## 3. 对 M4 方案的评审与完善建议

### 3.1 统一模型应建在哪一层（解决「导航边 vs 页内状态切换」割裂）

M4 的 `NavEdgeSpec` 建在 `AlphaNavDisplay` 上，只覆盖 3 条低频导航边；而最常用的 3 次转场（清单↔设备、设备↔工具、网格↔预览）全是页内状态切换，强行套 `NavEdgeSpec` 只会继续产生第二套胶水。

**正确分层**：把「转场声明」下沉到 **`sharednew/.../ui/components/motion/` 的窗口过渡层**，由两个薄适配器消费同一份规格：
1. **声明层（纯数据，无 Navigation3 依赖）**：`TransitionEdge`（边标识）+ `TransitionSpec`（`recipe: TransitionRecipe`、`scene: SceneSpec?`、`fallback: FallbackMotion`、`pace`）。
2. **导航栈适配器**：`AlphaNavDisplay(edgeSpec = ...)`（`app` 层），用于根栈、设置子栈、帮助子栈。
3. **页内状态切换适配器**：`TransitionHostBox` / `rememberStateTransition`（`sharednew` 层），用于 `CameraDeviceManager`、`DeviceDetailScreen`、`WifiRemoteScreen`、`WifiPhotoBrowser`，取代散落的 `snapListReturn`、`snapDeviceOpenFor`、`snapToolEntry`、`snapDeviceReturn`、`ToolHandoffPage`。

### 3.2 前进/返回对称性与确定性零硬切回退

- **回退机制（核心纠偏）**：
  - **为什么不用 M4 的「pending 阶段先播滑动、起飞再置瞬时」**：`slideInHorizontally` 会把目的页布局/放置到视口外（`x = +width`），导致 `boundsInRoot()` 落在 `safeBounds` 之外，触发 `isInside(anchor) == false` 直接取消飞行；且中途变更 `key(generation)` 会销毁重建 `NavDisplay`，造成 1 帧闪烁。
  - **正确做法（两阶段确定性回退）**：
    - **阶段一（提交前，源端点不可用）**：`capture()` 同步返回非 `Captured` 的 `CaptureResult`。导航边直接走标准 280/200 ms `PushSlide`/`PopSlide`；页内边直接走 `FallbackMotion`（定向 `graphicsLayer` 淡入+位移）。
    - **阶段二（提交后，源已采集但目标失败/超时）**：目的页**始终在终态布局**（`x = 0, y = 0`，`boundsInRoot()` 精确无偏移）。若 Frame 0 布局期校验失败（文本不符/两行/比例超限/宽高比不符）或墙钟超时，`SceneTransitionHost` 将 `pending` 转为 `SceneFallback(key, generation, returning)`；目的页根容器挂 `Modifier.sceneFallbackMotion(key)`，仅在绘制层（`graphicsLayer`）补播一次 `Pace.Medium`（200 ms）`Regular` 淡入 + 8/12 dp 定向位移（前进自尾端/下方入，返回自首端入）。**不重建 `NavDisplay`、零硬切、零布局抖动。**
- **前进与返回对称性**：
  - 所有导航飞行边（E3/E4、E6/E7、E8/E9）与外壳边（E12–E14）、照片边（E16/E17）保持**双向对称**（同一 `TransitionEdge` 派生往返，返回腿统一 `Pace.Medium` + `Regular`）。
  - **E1/E2（清单↔设备页）**：**第一阶段务实保持 E1 前进走定向入场、E2 返回走标题飞行**（尊重 `7db76bef` 真机首帧重的现实教训），但必须立即修两件事：① 解除 `openedTitle` 对前进采集的依赖，确保 E2 不再因前进未采而静默失去返回飞行；② 修正 E2 回退方向（返回应从首端 `-AnchorShift` 入场，而非当前的 `shiftFromEnd = true`）并接入阶段二零硬切回退。待 arm64 真机用 `AlphaScene` 日志测得设备页首帧布局稳定 < 100 ms 后，再决定是否打开 E1 前进飞行开关（1 行配置即可切换）。

### 3.3 标题 / 外壳 / 照片三种飞行共用协议与跳变消除

- **共用协议**：三者完全共用 `SceneTransitionHost` 的状态机（`Idle → Pending → Active | Fallback`）、墙钟超时、叠层/策略门控、背景相位锁、取消与日志协议，绘制全部落在窗口根的唯一 `SceneTransitionLayer`（彻底移除 `PhotoFlightOverlay` 在 `GlassOverlay` 中的二次托管，同时省掉 `PhotoFlight.kt:193-202` 为补首帧组合延迟而写的双路 `drawImage` + `FlightImage` 补丁）。
- **差异化渲染（`SceneDrawing`）**：
  - `Title`：共享基线 + 字号比缩放。**消除字重/字距跳变**：仅当源端与目标端 `fontWeight`/`letterSpacing`/`fontFamily` 或颜色不同时，在同一基线位置对源/目标两份已缓存的 `TextLayoutResult` 在进度 `0.20..0.80` 间做交叉淡入（成本仅 1 次额外 `drawText`，仅持续 200–280 ms；需确认放宽 `README.md:146`「1 份移动字形」预算，否则保持单份大字形）。两行/省略标题在 `capture` 阶段即返回 `TextOverflow`，走确定性阶段一回退，绝不硬切。
  - `Shell`：等圆角四边 + 半径插值，内容槽 `sceneShellContent` 保持真实可点，进度 `0.20..1.0` 淡入；目标非 `Progress`/`Ready` 时于提交前/Frame 0 转阶段二回退。
  - `Photo`：直接复用 `PhotoFlightGeometry`（`PhotoFlightRect`、`fittedImageRect`、`photoFlightRect`、`hasSamePhotoAspect`），在 `SceneTransitionLayer` 用 `drawImage` 绘制等比缩放与平移；宽高比不符或快速连点返回时，前者转阶段二平滑淡入回退，后者允许从当前插值矩形打断并反向返回（解决 `#39`）。

### 3.4 四大运行时门控规则统一

| 维度 | 现状分裂 | 新版统一规则 | 理由 |
|---|---|---|---|
| **采集时机** | 点击即采（设置、遥控）vs 异步就绪后采（照片传输） | **提交跳转的同一回调内采集**（照片与遥控均在 BLE 就绪且真正切路由时、入口仍可见时采集） | 消除异步等待耗尽窗口与 E13 取消后不重采的缺陷，与 `README.md:142` 一致。 |
| **过期窗口** | `SceneTransition` 200 ms 墙钟 vs `PhotoFlight` 2 帧 | **统一 120 ms 墙钟**（`MotionTokens.ShortMs`，独立常量 `ScenePendingBudgetMs = 120L`） | 墙钟抗首帧卡顿（60 Hz 下约 7 帧、120 Hz 下约 14 帧），同时 120 ms 比 200 ms 更早触发阶段二回退，避免「僵住感」。 |
| **叠层门控** | 根层 `hasOverlay`（仅模态）vs 嵌套 `entries.isNotEmpty()`（含非模态）vs `PhotoFlight` `hasOverlay` | **全局统一为「仅模态叠层阻断（`hasOverlay`）」**；同时移除 `GlassPageScaffold` 自带 `GlassBackground`，非模态提示条一律挂在根叠层层之上、位于场景层之上 | Snackbar / Tooltip 不应打断页面转场；且消除脚手架页误标 `nested = true` 的副作用（衔接 todo #67）。 |
| **背景帧率档位** | `SceneTransition` 读 `fpsCap == 0` 取消；`PhotoFlight` 与 `GlassTopBar` 不读 | **所有前景转场与场景飞行一律不读背景 `fpsCap`**，仅遵循 `LocalMotionPolicy`（`animate && scale > 0f && windowFocused`） | `GlassTopBar` 已在 `README.md:114,157` 解耦背景档位；280 ms 前景飞行不应被装饰背景的 120 s 降档冷却牵连。 |

### 3.5 反馈管线、原语与顶栏/叠层收敛的取舍

- **高收益、低代价（要做）**：
  1. **触感收敛**：新增 `LocalAlphaHaptics` + `HapticCue { Tick, LongPress, Confirm }`，在 `MainActivity` 统一注入开关，删掉跨 8 个文件的 `hapticsEnabled` 参数透传。
  2. **按压收敛**：保留 `GlassSwitch` 与 `GlassShutterButton` 各自设计、绝不碰不可点的 `InfoTag`；删掉 `motionPress` 两个死重载（只留 `internal MutableInteractionSource` 版）；仅给 `GlassSegmented` 选项与 `GlassTileAction` 补轻按反馈（可选）。
  3. **叠层与脚手架收敛**：把 `LocalDialogOverlayKey` 移入 `GlassOverlayHost.kt` 后删除生产 0 引用的 `DialogHost.kt` + `DialogQueue.kt`；移除 `GlassPageScaffold` 自带 `GlassBackground`（单次 G0，落地 todo #67）；给 `GlassPageScaffold` 增加显式 `titleEndpoint: SceneTitleEndpoint?` 与可选 `snackbar: GlassSnackbarHostState?`（覆盖 6 个脚手架页、消除 `LocalTopBarTitleOnTextLayout` 隐式通道）。
  4. **单点读 `MotionDurationScale`**：让 `MotionPolicy` 携带 `scale: Float`（`ProvideAlphaMotion` 唯一读取），`SceneTransitionHost` 与 `ProvideBackdropMotion` 直接消费 `MotionPolicy`，消除三处独立读取；但**保留**内部按职责区分的进度机制（`animateFloatAsState` / `OverlayMotion` / `ActivityClock` / `SceneTransitionHost`），不强行合并为一个大状态机。
  5. **页面直调清理**：仅把 `WifiPhotoViewer.kt:935` 抽到 `components/motion/` 的程序缩放助手；保留 `WifiPhotoBrowser.kt:277` 手势边缘自动滚动（加注释说明非装饰动画）。
- **低收益 / 高风险（不做，详见 §8）**：不把 5 处非脚手架自定义锚点 Snackbar 硬塞进 `GlassPageScaffold`；不在 todo #65 真机试听前硬加 UI 音效；不给 `RemoteLiveTopBar`/`WifiPhotoTopBar` 加死标题端点；不做 644 处 `.dp` 机械全量替换。

### 3.6 守卫与测试机器化方案

1. **自动触发入口**：新增 `scripts/verify_ui.sh`（顺序运行 `ui_style_guard.sh --strict`、`ui_motion_guard.sh --strict`、`ui_style_guard_test.sh`、`ui_motion_guard_test.sh`），写入 `AGENTS.md` 必跑验证命令，并可挂载为 Gradle `verifyUiGuards` 任务供 `check` 调用。
2. **守卫精准增强（衔接 todo #79）**：
   - `ui_motion_guard.sh`：将 `components/motion/` 豁免由目录前缀改为**显式文件白名单**；页面目录新增规则拦截 `Animatable(`、挂起 `animate(`（带负例，排除业务函数同名）、隐式默认 spec 的 `AnimatedVisibility`/`AnimatedContent`/`Crossfade`/`fadeIn`/`fadeOut`/`slideIn*`/`slideOut*`；**不拦截**明确标注手势滚动的 `withFrameNanos`（或仅在非 `scrollBy` 场景检查）。
   - `ui_style_guard.sh`：新增 M3 控件禁令（`Button`/`TextButton`/`AlertDialog`/`Dialog`/`Popup`/`DropdownMenu`/`ModalBottomSheet`/`HorizontalDivider` 等，豁免 `Scaffold` 布局容器与 `Role.Button`）、`Color.Black` / `Color\(\s*0x` / `\.sp\b` / `letterSpacing` / `lineHeight`、业务页面（排除 `components/glass/` 与 `ui/theme/`）禁读 M3 颜色别名（`\.error\b`、`\.onSurface\b`、`\.primary\b`）。将 `app/src/debug/.../GlassComponentsPreview.kt` 明确决定纳入或标注豁免。
3. **让「本该飞却没飞」可被测试捕获**：
   - **纯函数边表测试**：`RootTransitionTableTest`、`SettingsTransitionTableTest`、`HelpTransitionTableTest`、`DeviceTransitionTableTest`，覆盖每条声明边的往返 `SceneKey`、`SceneKind` 与 `FallbackMotion`。
   - **生产接线一致性测试**：重写/补充 `SceneWiringComposeTest`，让设备页测试用例直接调用与 `CameraDeviceManager` 相同的 `StateTransitionController`（杜绝测试夹具与生产分叉，彻底消灭 R6）。
   - **回退契约测试**：在 `AlphaNavDisplayTest` 与 `SceneTransitionComposeTest` 新增 3 条强制断言——① 源采集失败 → 走阶段一滑动/位移；② 源成功但目标失配或 120 ms 超时 → 发出 `SceneFallbackEvent` 并播放绘制层回退（**零硬切**）；③ 目标标题省略/2 行 → 阶段一即拒绝，零闪烁。
   - **端点配对静态检查**：在 `scripts/ui_scene_guard.sh`（或并入 `ui_motion_guard.sh`）检查所有 `sceneTitleEndpoint(e)` 所在文件/组合同时传递 `e.onTextLayout`（且 `GlassPageScaffold` 改显式 `titleEndpoint` 参数后，该风险从 API 层根除）。

---

## 4. 新版整体架构

### 4.1 分层与依赖方向（保持严格单向）

```text
L0 令牌层   sharednew/.../ui/theme/
            ├─ Color.kt                   (8 角色 + 已登记视觉扩展公开；M3 基础字段 internal)
            ├─ Dimens.kt                  (AlphaShapes + AlphaDimens + AlphaSpacing 语义间距刻度)
            ├─ MotionTokens.kt            (时长 / 曲线 / 位移 / 缩放 / 叠层参数 / activityPulse / ScenePendingBudgetMs)
            ├─ BackdropGeometryTokens.kt  (原 theme/BackdropMotion.kt 改名)
            └─ Glass.kt / Type.kt / BackdropRibbons.kt / Contrast.kt / WindowClass.kt / Theme.kt

L1 动效与过渡层  sharednew/.../ui/components/motion/
            ├─ AlphaMotion.kt             (MotionPolicy 含 scale、ProvideAlphaMotion、ActivityIndicator、
            │                              rememberMotionFloat、motionReplacement、单一 internal motionPress)
            ├─ AlphaPageMotion.kt         (公开 MotionEnter 含 RTL、rememberCompositionSettled；吸收 HostedPageMotion)
            ├─ AlphaOverlayMotion.kt      (OverlayMotion、OverlayPanelMotion、OverlayPressSource)
            ├─ TransitionSpec.kt       ★  (TransitionRecipe、FallbackMotion、SceneKey 密封接口、StateTransitionController)
            ├─ SceneTransition.kt      ★  (唯一共享元素宿主：SceneKind { Title, Shell, Photo }、CaptureResult、
            │                              120ms 墙钟、SceneFallbackEvent、sceneFallbackMotion、SceneTransitionLayer)
            ├─ PhotoFlightGeometry.kt  ★  (保留原 PhotoFlight.kt 纯几何/宽高比工具；删状态机与叠层)
            └─ BackdropClock.kt / BackdropFrameMetrics.kt / BackdropPerfPolicy.kt / BackdropMotion.kt(枚举 PauseReason)

L1.5 反馈层 sharednew/.../ui/components/feedback/
            └─ AlphaHaptics.kt         ★  (HapticCue、LocalAlphaHaptics、rememberAlphaHaptics)

L2 玻璃组件层 sharednew/.../ui/components/glass/
            ├─ GlassBackground.kt         (窗口根唯一 G0 + 唯一 SceneTransitionHost + 唯一根 GlassOverlayHost)
            ├─ GlassOverlayHost.kt        (吸收 LocalDialogOverlayKey；删除 ui/dialog/DialogHost & DialogQueue)
            └─ GlassTopBar / GlassSurface / CapsuleButton / CapsuleDialog / GlassSnackbar / 其余控件

L3 脚手架层 sharednew/.../ui/components/page/
            └─ GlassPageScaffold.kt       (不再自带 GlassBackground；显式 titleEndpoint 与可选 snackbar)

L4 共享页面族 sharednew/.../ui/{device,devicelist,remote,settings,help,logs,permissions,welcome}/
            └─ 统一消费 TransitionSpec / SceneKey / LocalAlphaHaptics；删除 ui/dialog/

L5 app 壳层 app/.../ui/
            ├─ nav/AlphaNavDisplay.kt     (接收 edgeSpec: (T, T) -> TransitionSpec，支持 Title / Shell / Photo 与零硬切回退)
            ├─ nav/AppTransitions.kt   ★  (集中声明 Root / Settings / Help / Device 四张 internal 边表 + 单元测试)
            └─ AndroidDeviceDetailScreen.kt(原 DeviceDetailScreen.kt 改名) 等平台胶水；删 SettingsCard.kt
```

### 4.2 核心数据模型与 API 草图（Kotlin 签名级）

```kotlin
// sharednew/.../ui/components/motion/TransitionSpec.kt

sealed interface SceneKey {
    data class DeviceTitle(val associationKey: String) : SceneKey
    data class SettingsSection(val id: String) : SceneKey
    data object HelpAbout : SceneKey
    data object HelpTroubleshooting : SceneKey
    data class ToolShell(val cameraKey: String, val tool: ToolKind) : SceneKey
    data class Photo(val captureId: String) : SceneKey
    enum class ToolKind { Photo, Remote }
}

enum class SceneKind { Title, Shell, Photo }

enum class FallbackMotion { None, PushSlide, PopSlide, ShiftFromEnd, ShiftFromStart, ShiftFromBottom, Fade }

sealed interface TransitionRecipe {
    data object Instant : TransitionRecipe
    data object PushSlide : TransitionRecipe
    data object PopSlide : TransitionRecipe
    data class InPlace(val motion: FallbackMotion) : TransitionRecipe
    data class Flight(
        val key: SceneKey,
        val kind: SceneKind,
        val returning: Boolean,
        val fallback: FallbackMotion,
    ) : TransitionRecipe
}

@Immutable
data class TransitionSpec(
    val recipe: TransitionRecipe,
    val pace: MotionTokens.Pace = when (recipe) {
        is TransitionRecipe.Instant -> MotionTokens.Pace.Short
        is TransitionRecipe.PushSlide -> MotionTokens.Pace.Long
        is TransitionRecipe.PopSlide -> MotionTokens.Pace.Medium
        is TransitionRecipe.InPlace -> MotionTokens.Pace.Medium
        is TransitionRecipe.Flight -> if (recipe.returning) MotionTokens.Pace.Medium else MotionTokens.Pace.Long
    },
)

sealed interface CaptureResult {
    data class Captured(val generation: Long) : CaptureResult
    data object NoSource : CaptureResult
    data object OutOfBounds : CaptureResult
    data object TextOverflow : CaptureResult
    data object BlockedByOverlay : CaptureResult
    data object DisabledByPolicy : CaptureResult
    data object Interrupted : CaptureResult
}

@Immutable
data class SceneFallbackEvent(
    val key: SceneKey,
    val generation: Long,
    val returning: Boolean,
    val motion: FallbackMotion,
    val reason: String,
)

// SceneTransitionHost 关键新增/变更签名：
class SceneTransitionHost {
    val active: State<SceneActive?>
    val pending: State<ScenePending?>
    val fallback: State<SceneFallbackEvent?>

    fun capture(
        kind: SceneKind,
        key: SceneKey,
        returning: Boolean = false,
        fallback: FallbackMotion = FallbackMotion.Fade,
    ): CaptureResult

    fun consumeFallback(generation: Long)
    fun cancel(key: SceneKey? = null) // null = 取消全部；非 null = 仅取消匹配 key
}

// 目的页绘制层零硬切回退修饰符（导航边与页内边共用）：
@Composable
fun Modifier.sceneFallbackMotion(key: SceneKey?): Modifier

// 页内状态切换统一容器（取代 snapListReturn / snapDeviceOpenFor / ToolHandoffPage）：
@Composable
fun <S> StateTransitionBox(
    state: S,
    specOf: (from: S, to: S) -> TransitionSpec,
    modifier: Modifier = Modifier,
    content: @Composable (S) -> Unit,
)

// 统一触感抽象（sharednew/.../ui/components/feedback/AlphaHaptics.kt）：
enum class HapticCue { Tick, LongPress, Confirm }
fun interface AlphaHaptics { fun perform(cue: HapticCue) }
val LocalAlphaHaptics = staticCompositionLocalOf<AlphaHaptics> { AlphaHaptics {} }

// 统一背景暂停枚举（sharednew/.../ui/components/motion/BackdropMotion.kt）：
enum class BackdropPauseReason(val tag: String) {
    PhotoBrowser("photo_browser"), Viewer("viewer"), LiveView("live_view"),
    MoreSettings("more_settings"), BleShutter("ble_shutter"),
    Logs("logs"), Help("help"), Troubleshooting("troubleshooting"),
}
@Composable fun BackdropPause(reason: BackdropPauseReason)
```

### 4.3 现有类映射（保留 / 改造 / 合并 / 删除）

| 现有符号 / 文件 | 处置 | 说明 |
|---|---|---|
| `SceneTransition.kt` (`SceneTransitionHost`) | **改造** | 增 `SceneKind.Photo`、`SceneKey`、`CaptureResult`、`SceneFallbackEvent`、120 ms 墙钟、解耦 `fpsCap`、仅模态阻断、统一 `AlphaScene` 日志 |
| `PhotoFlight.kt` | **拆分为纯几何 + 删除状态机** | 保留 `PhotoFlightRect`/`fittedImageRect`/`photoFlightRect`/`hasSamePhotoAspect` 为 `PhotoFlightGeometry.kt`；删 `PhotoFlightState`/`PhotoFlightOverlay`/`ExpirePendingRequest`/`FlightImage` |
| `AlphaNavDisplay.kt` | **改造** | `titleSceneKey` → `edgeSpec`（先兼容重载），支持全部 `SceneKind`，`SideEffect` 按 key 过滤，接入 `sceneFallbackMotion` |
| `AlphaMotion.kt` | **改造** | `MotionPolicy` 增 `scale: Float`；删 `motionPress` 两个死重载 |
| `AlphaPageMotion.kt` + `HostedPageMotion.kt` | **合并** | RTL 逻辑并入 `MotionEnter` 并公开，删除 `HostedPageMotion.kt` |
| `theme/BackdropMotion.kt` | **改名** | 改名为 `theme/BackdropGeometryTokens.kt`，与 `components/motion/BackdropMotion.kt` 消歧 |
| `GlassPageScaffold.kt` | **改造** | 移除自带 `GlassBackground`（衔接 todo #67），增加显式 `titleEndpoint` 与可选 `snackbar` |
| `dialog/DialogHost.kt` + `DialogQueue.kt` | **删除（迁移 key）** | 将 `LocalDialogOverlayKey` 迁入 `GlassOverlayHost.kt`，删无生产调用的队列文件与 2 个单测 |
| `WifiConnectionOverlay.kt` (`ToolHandoffPage` 等) | **合并删除** | 由 `StateTransitionBox` + `SceneTransitionHost` 替代 |
| `app/.../device/DeviceDetailScreen.kt` | **改名** | 改为 `AndroidDeviceDetailScreen.kt` |
| `app/.../settings/SettingsCard.kt` | **删除** | 14 行薄别名，调用方直调 `SharedSettingsCard` |
| `DeviceDetailLogic.kt` (`DeviceConnectionButton`) | **删除** | main 0 引用死代码 |
| `GlassOverlayHost.kt` / `GlassOverlayFocus.kt` / `GlassTopBar.kt` / `GlassSurface.kt` / `BackdropClock.kt` / `BackdropPerfPolicy.kt` | **保留** | 仅小幅接入（`GlassOverlayHost` 接收 `LocalDialogOverlayKey`；`BackdropMotion` 消费 `MotionPolicy.scale`） |

---

## 5. 完整转场规格表（E1–E23 + 全部页内状态切换边）

> 图例：**飞行(Title/Shell/Photo)** = `SceneTransitionLayer` 飞行；**滑入/滑出** = `AlphaNavDisplay` 280/200 ms 全宽滑动；**页内横移/纵移** = `MotionEnter` 200 ms 淡入 + 8/12 dp 绘制层位移；**瞬时** = 0 ms。所有飞行边的阶段二回退均走目的页 `graphicsLayer` 平滑淡入+短位移，**永不硬切**。

| 编号 | 边 | 宿主类型 | 种类 | 时长与曲线 | 采集时机 | 源 / 目标端点 | 回退（阶段一 / 阶段二） | 往返对称 |
|---|---|---|---|---|---|---|---|---|
| E1 | 设备清单磁贴 → 设备页 | 页内切换 | 飞行(Title) | 280 ms `Long` / `Regular` | 磁贴点击提交前采集 `SceneKey.DeviceTitle` | 磁贴标题 / `DeviceDetailTopBar` | 未采集、失配或等待超时走 `ShiftFromEnd`（200 ms，8 dp） | 与 E2 独立采集；返回途中重开同一相机瞬时 |
| E2 | 设备页 → 设备清单磁贴（返回） | 页内切换 | 飞行(Title) | 200 ms `Medium` / `Regular` | `onClose` 提交前采集 | `DeviceDetailTopBar`（未收拢） / 磁贴标题（单行可见） | `ShiftFromStart`（200 ms -8 dp）/ `SceneFallback` | 与 E1 见上；不再依赖 E1 采集成功 |
| E3 | 设置总览 → 音效 / 电池优化 / 后台条件 | 设置子栈 | 飞行(Title) | 280 ms `Long` / `Regular` | 行点击提交前采集 | `SharedSettingsNavRow` / `SettingsSectionScreen` 顶栏 | `PushSlide` / `SceneFallback` | 是（配 E4） |
| E4 | 上述 3 子页 → 设置总览（返回） | 设置子栈 | 飞行(Title) | 200 ms `Medium` / `Regular` | `navigateBack` 提交前采集 | `SettingsSectionScreen` 顶栏 / 对应行标题 | `PopSlide` / `SceneFallback` | 是（配 E3） |
| E5 | 设置 → 帮助 / 运行日志 | 根栈 | 滑入 | 280 ms `Long` / `Regular` | 无 | 无（无同名标题） | 无 | 是（配 E22 滑出） |
| E6 | 帮助 FAQ → 关于 | 帮助子栈 | 飞行(Title) | 280 ms `Long` / `Regular` | 行点击提交前采集 | FAQ「关于」行 / `AboutScreen` 顶栏 | `PushSlide` / `SceneFallback` | 是（配 E7） |
| E7 | 关于 → 帮助 FAQ（返回） | 帮助子栈 | 飞行(Title) | 200 ms `Medium` / `Regular` | `navigateBack` 提交前采集 | `AboutScreen` 顶栏 / FAQ「关于」行 | `PopSlide` / `SceneFallback` | 是（配 E6） |
| E8 | 帮助 FAQ → 排障（无主题） | 根栈 | 飞行(Title) | 280 ms `Long` / `Regular` | 行点击提交前采集 | FAQ 排障行 / `TroubleshootingScreen` 顶栏 | `PushSlide` / `SceneFallback` | 是（配 E9） |
| E9 | 排障（无主题）→ 帮助 FAQ（返回） | 根栈 | 飞行(Title) | 200 ms `Medium` / `Regular` | `popBackStack` 提交前采集 | `TroubleshootingScreen` 顶栏 / FAQ 排障行 | `PopSlide` / `SceneFallback` | 是（配 E8） |
| E10 | 任意来源 → 排障（带主题深链） | 根栈 | **瞬时**（修代码对齐规格） | 0 ms | 无 | 无 | 瞬时 | 返回 E22 滑出（深链进入瞬时、离开回原页滑出） |
| E11 | 清单 ↔ 设置、清单 → 运行日志 | 根栈 | 滑入 / 滑出 | 280 ms `Regular` / 200 ms `Leaving` | 无 | 无 | 无 | 是 |
| E12 | 设备页 → 照片传输连接卡 | 页内切换 | 飞行(Shell) | 280 ms `Long` / `Regular` | **BLE 就绪并打开路由的同一回调内采集** | 照片传输胶囊（顶栏下方可见） / `ConnectionCard`（Progress/Ready） | `ShiftFromBottom`（12 dp） / `SceneFallback` | 是（配 E14） |
| E13 | 设备页 → 遥控拍摄连接卡 | 页内切换 | 飞行(Shell) | 280 ms `Long` / `Regular` | **同 E12：BLE 就绪打开路由瞬间采集**（修 R9） | 遥控拍摄胶囊（顶栏下方可见） / `ConnectionCard`（Progress/Ready） | `ShiftFromBottom`（12 dp） / `SceneFallback` | 是（配 E14） |
| E14 | 连接卡 → 设备页（返回） | 页内切换 | 飞行(Shell) | 200 ms `Medium` / `Regular` | 返回梯子决定离页瞬间采集 | `ConnectionCard`（Progress/Ready） / 原工具胶囊 | `ShiftFromBottom` / `SceneFallback` | 是（配 E12/E13） |
| E15 | 照片日期列表 ↔ 照片网格 | 页内切换 | 页内横移（修规格对齐代码） | 200 ms `Medium` / `Regular`（±8 dp 横移） | 无 | 无 | 确定性横移 | 是（进入自尾端 +8 dp，返回自首端 -8 dp） |
| E16 | 照片网格 → 单张预览 | 页内切换 | 飞行(Photo) | 280 ms `Long` / `Regular` | 点击缩略图提交前采集（非滚动、可见） | 网格缩略图 `photoFlightRect` / 预览 `photoFlightRect` | `Fade` / `SceneFallback`（宽高比不符不再硬切） | 是（配 E17） |
| E17 | 单张预览 → 照片网格（返回） | 页内切换 | 飞行(Photo) | 200 ms `Medium` / **`Regular`**（对齐规格原则） | 关闭预览前采集（支持打断在飞并反向接续） | 预览 `photoFlightRect` / 网格对应可见缩略图 | `Fade` / `SceneFallback` | 是（配 E16） |
| E18 | 欢迎页 → 设备清单 | 根栈替换 | 瞬时 | 0 ms | 无 | 无 | 瞬时 | 单向（冷启动/重置） |
| E19 | 设备清单 → 排障（无主题） | 根栈 | 滑入 | 280 ms `Long` / `Regular` | 无 | 无（源非 Help，端点不登记） | 无 | 是（配 E22 滑出） |
| E20 | 设备页/清单 → 排障（带主题） | 根栈 | **瞬时**（同 E10） | 0 ms | 无 | 无 | 瞬时 | 返回 E22 滑出 |
| E21 | 设备清单/设备页 → 后台与运行条件 | 根栈 | 滑入 | 280 ms `Long` / `Regular` | 无 | 无 | 无 | 是（配 E22 滑出） |
| E22 | 设置 / 帮助 / 运行日志 / 后台条件 / 排障 → 返回 | 根栈 | 滑出 | 200 ms `Medium` / `Leaving` | 无（非 E9） | 无 | 无 | 是 |
| E23 | 关于 → 许可证 / 隐私 / GPL 全文；许可证 → 全文 | 帮助子栈 | 滑入 / 滑出 | 280 ms `Regular` / 200 ms `Leaving` | 无 | 无 | 无 | 是 |
| S1 | 设备页 ↔ 遥控模式选择 / 蓝牙快门 | 页内切换 | 页内纵移 | 200 ms `Medium` / `Regular`（12 dp） | 无 | 无 | 确定性纵移 | 切入纵移、切回 `StateTransitionBox` 统一回落 |
| S2 | 连接卡 → 日期列表 / 实时取景 / 手动连接页 | 页内切换 | 页内纵移（进入浏览器/手动页）/ 瞬时（进入实时取景） | 200 ms `Medium` / `Regular` 或 0 ms | 无 | 无 | 瞬时 | 实时取景保持瞬时（`AGENTS.md` 硬约束） |
| S3 | 预览 ↔ 竖屏详情抽屉 | 页内抽屉 | 遮罩淡入淡出 + 面板纵移 | 280 ms `Regular` / 200 ms `Leaving` | 无 | 无 | 瞬时（移除动画） | 是（`ViewerDetailsDrawerComposeTest` 守住零重组） |

---

## 6. Q1–Q17 推荐默认值

> 以下给出可直接执行的默认方案，所有者随时可推翻；其中 **标记【需所有者最终拍板】的仅 3 项**（涉及明确的产品观感取舍或已写入规格的硬预算变更），其余 14 项均为工程最优解。

| # | 议题 | 推荐默认值 | 理由 |
|---|---|---|---|
| **Q1** | 背景 `fpsCap == 0` 是否取消场景飞行 | **解耦：前景场景飞行不读 `fpsCap`**（仅遵循 `MotionPolicy`） | 与 `GlassTopBar` 岛式形变规则（`README.md:114,157`）一致；消除 `SceneTransition` 与 `PhotoFlight` 行为分裂。 |
| **Q2** | 【需所有者最终拍板】Title 飞行是否允许 2 份字形交叉淡入 | **默认先保持 1 份（守 `README.md:146` 预算），仅在真机确认跳变明显时开启 2 份交叉淡入** | 单份字形零额外绘制成本；若所有者对字重跳变敏感，放宽到「仅 Title 边允许 2 份字形 280 ms 内交叉淡入」代价极低且观感最好。 |
| **Q3** | E1 清单→设备页前进恢复飞行 | **E1 恢复标题飞行；E2 仍独立采集** | 目标未就绪时隐藏设备页，超时走 `ShiftFromEnd`。 |
| **Q4** | 清单两行设备名与标题端点单行冲突 | **清单保持 `maxLines = 2` 保证 2× 字号可读；两行/省略在阶段一 `capture` 立即返回 `TextOverflow` 走平滑回退** | 兼顾无障碍大字号可读性（todo #77）与零硬切；不强行截断设备名。 |
| **Q5** | E10 带主题排障深链（代码滑动 vs 规格瞬时） | **改代码：根 `AlphaNavDisplay` 传 `instantWhen` 使带主题深链瞬时** | `README.md:52,147` 两次明文声明瞬时，且深链带高亮定位不应叠加全宽滑动。 |
| **Q6** | E1 规格措辞「§4 标准滑动」vs 实际 200 ms + 8 dp | **改规格措辞：明确定义为「页内横移（200 ms / 8 dp）」** | 避免与 §4 导航全宽滑动混淆；与实现一致。 |
| **Q7** | 设置 → 帮助 / 运行日志是否飞标题 | **保持不飞（继续滑动）** | `README.md:52` 已明文定为非同名跨根栈边；帮助页标题为「常见问题 / Help (FAQ)」与设置行「帮助」并非严格同名。 |
| **Q8** | 照片飞行宿主是否并入 `SceneTransitionLayer` | **并入**（Phase 2） | 彻底消灭两套共享元素系统与 `PhotoFlightOverlay` 双路绘制补丁。 |
| **Q9** | `AlphaColors` 暴露 M3 基础字段 | **将 `CapsuleButton`/`CapsuleDialog` 内 16 处 M3 别名迁到语义角色（保留 `background`/`onSurface` 仅 `internal` 给玻璃材质），M3 基础字段改 `internal`** | 业务页本就是 0 泄漏，改动仅限 `components/glass/` 内 2–4 个文件，代价极小即可把「8 角色」从约定变成编译期约束。 |
| **Q10** | `ui_motion_guard.sh` 豁免策略 | **改为显式文件白名单（仅豁免 `MotionTokens.kt` 与列明的原语文件），而非整目录前缀** | 防止日后往 `components/motion/` 放入页面助手自动绕过守卫；不破坏现有原语实现。 |
| **Q11** | 低使用率状态组件（`StatusBadge`/`StatusRow`/`StatusLine`） | **保留组件库定义（均已有独立语义与单测），不强行重写设备页/连接卡的专用状态布局** | 专用状态区承载多行/恢复按钮/步骤环，强套通用行反而降低可读性；新页面优先选用三者即可。 |
| **Q12** | `titleProgress` | **保留（系 `private` 在用方法，M4 误判）** | `SceneTransition.kt:579,593` 直接调用，删除将编译失败。 |
| **Q13** | 遥控拍摄外壳采集时机 | **统一为「BLE 就绪、打开路由的同一回调内采集」** | 与照片传输、以及 `README.md:142` 完全一致，彻底修复 BLE 未预连时遥控无外壳飞行。 |
| **Q14** | 导航边与页内边失败回退语义 | **改实现：采用两阶段确定性回退（阶段一原位滑动/横移，阶段二绘制层平滑回退），消灭所有硬切** | 兑现 `README.md:147` 承诺，同时避开 M4「先滑后瞬」的 Compose 坐标陷阱。 |
| **Q15** | 嵌套 `GlassBackground` 阻断范围 | **移除 `GlassPageScaffold` 自带 `GlassBackground` + 统一为仅模态叠层（`hasOverlay`）阻断** | 解决脚手架页 Snackbar 误杀飞行，并与 `PhotoFlight` 门控对齐（衔接 todo #67）。 |
| **Q16** | 返回腿曲线（`Regular` vs `Leaving`） | **保持 `Title`/`Shell` 返回用 `Regular`（`README.md:24,141,142` 已三处明定），并将 `PhotoFlight` 返回一并对齐为 `Regular`** | 对象往回飞是连续归位而非退场，三类共享元素手感统一。 |
| **Q17** | 【需所有者最终拍板】`README.md:11`「保持瞬时」与 `:31`「状态句 120 ms 原位替换」口径冲突 | **推荐改规格对齐现状（仅把 `SharedPermissionContent.kt:236` 权限授予徽章改瞬时，其余状态句保留 120 ms 4 dp 位移并在 `README.md:11` 注明「状态色与可用性瞬时，纯文案句替换允许 120 ms 4 dp 归位」）** | 权限授予是硬原则首条，改 1 行即合规；设备页 10+ 处状态句的 4 dp 微归位已打磨成型且颜色全瞬时，全删反降质感。 |

---

## 7. 分阶段开发路线（可直接转为 `docs/todo.md` 条目）

> 各阶段文件边界尽量互不重叠，严格保持业务时序、退出语义、零系统窗口、无预测性返回。

### 阶段 1：神奇移动核心修复、统一声明与零硬切回退（独立可交付）

- **目标**：在不碰背景宿主与反馈管线的前提下，直接改善「神奇移动」核心体验——消灭全部硬切、修复 E2 返回依赖与 E13 遥控外壳失效、补齐可观测日志与边表测试。
- **文件范围**：
  - 新增：`sharednew/.../ui/components/motion/TransitionSpec.kt`、`app/.../ui/nav/AppTransitions.kt`、`app/src/test/.../ui/nav/AppTransitionsTest.kt`
  - 修改：`SceneTransition.kt`、`AlphaNavDisplay.kt`、`MainActivity.kt`、`CameraDeviceManager.kt`、`app/.../ui/device/DeviceDetailScreen.kt`、`sharednew/.../ui/device/DeviceDetailScreen.kt`、`SettingsScreen.kt`、`HelpScreen.kt`、`SharedSettingsCard.kt`、`WifiConnectionOverlay.kt`、`DeviceDetailTopBar.kt`、`SceneWiringComposeTest.kt`、`SceneTransitionComposeTest.kt`、`AlphaNavDisplayTest.kt`、`docs/design/motion/README.md`
- **新增 / 修改 / 删除符号**：
  - 新增：`SceneKey`、`TransitionRecipe`、`TransitionSpec`、`CaptureResult`、`SceneFallbackEvent`、`Modifier.sceneFallbackMotion`、`StateTransitionBox`、`rootEdgeSpec`/`settingsEdgeSpec`/`helpEdgeSpec`。
  - 修改：`SceneTransitionHost`（120 ms 墙钟、`CaptureResult`、`SceneFallbackEvent`、解耦 `fpsCap`、按 key `cancel(key)`、`AlphaScene` 日志）；`AlphaNavDisplay`（支持 `edgeSpec` 与 `SceneKind.Shell`，加 `instantWhen` 修 E10）；`CameraDeviceManager`（`openedTitle` 解耦前进采集、E2 回退方向改 `ShiftFromStart`）；`DeviceDetailScreen`（遥控拍摄改为就绪后打开时采集）。
  - 删除：`CameraDeviceManager` 4 处手工 `snap*` 布尔、`DeviceDetailScreen` 2 处 `snap*` 布尔、失效的 `DeviceDetailTopBar` `sceneSubtitleSettle(entering = true)`（或改接返回腿）、`WifiConnectionOverlay` `ToolHandoffPage` 一次性 `takeOver`。
- **验收标准**：
  1. E3/E4/E6/E7/E8/E9、E2、E12–E14 在源失败或目标失配/超时均无硬切（测试断言 `SceneFallbackEvent` 与非跳变渲染）。
  2. E13 在 BLE 未预连接时点击遥控→连接成功→外壳正常起飞。
  3. E10（带主题排障深链）瞬时打开；E1/E15/E18/`HelpScreen.kt:204` 规格与代码完全一致。
  4. `SceneWiringComposeTest` 使用与生产一致的控制器接线；三张导航边表全覆盖单元测试。
- **测试与守卫**：`AppTransitionsTest`、`SceneTransitionComposeTest`、`SceneWiringComposeTest`、`ToolHandoffComposeTest`、`AlphaNavDisplayTest`、两守卫脚本。
- **风险与工期**：中（涉及 `AlphaNavDisplay` 与 `SceneTransitionHost` 核心状态机，无不可逆点，可先保留 `titleSceneKey` 重载平滑迁移）；粗估 **3–4 天**。
- **与 `docs/todo.md` 关系**：**合并/推进 #77**（两行标题在阶段一确定性回退 + 补长英文单测，真机 2× 复核仍留验）。

### 阶段 2：照片飞行并入 `SceneTransitionHost`（`SceneKind.Photo`）

- **目标**：消灭第二套共享元素系统，统一照片、标题、外壳的待飞窗口（120 ms 墙钟）、门控（仅模态、不读 `fpsCap`）、返回曲线（`Regular`）、绘制层（`SceneTransitionLayer`）与零硬切回退。
- **文件范围**：
  - 新增/拆分：`sharednew/.../ui/components/motion/PhotoFlightGeometry.kt`
  - 修改：`SceneTransition.kt`、`WifiRemoteScreen.kt`、`WifiPhotoBrowser.kt`、`WifiPhotoViewer.kt`、`PhotoFlightComposeTest.kt`、`BrowserMotionComposeTest.kt`、`ViewerMotionComposeTest.kt`
  - 删除（确认测试全绿后同阶段末提交）：原 `PhotoFlight.kt` 中的 `PhotoFlightState`、`PhotoFlightOverlay`、`ExpirePendingRequest`、`FlightImage`
- **验收标准**：
  1. 网格↔预览不再因 `gridSize`/`savedFilter`/`pageRevision`/窗口尺寸变更而丢失飞行。
  2. 宽高比不匹配走 `SceneFallback` 淡入而非静默硬切；快速连点返回可打断在飞并反向接续。
  3. 照片飞行画在根 `SceneTransitionLayer`，不再占用 `GlassOverlay` 槽位。
- **风险与工期**：中（`README.md:131` 记照片手感未经真机确认，建议真机验后再删旧状态机备份）；粗估 **2–3 天**。
- **与 `docs/todo.md` 关系**：无直接取代，改善照片浏览整体体验。

### 阶段 3：单次背景宿主、顶栏端点显式化与叠层收敛

- **目标**：落地单次 G0 绘制与唯一根叠层/场景宿主，消除脚手架页 `nested = true` 副作用，删死队列模型，统一背景暂停枚举。
- **文件范围**：
  - 修改：`GlassPageScaffold.kt`、`GlassBackground.kt`、`GlassOverlayHost.kt`、`CapsuleDialog.kt`、`DeviceInfoDialogs.kt`、`SharedSettingsScreen.kt`、`AboutScreen.kt`、`TroubleshootingScreen.kt`、`HelpScreen.kt`、`PrivacyScreen.kt`、`SharedLogViewerScreen.kt`、`SettingsScreen.kt`、`components/motion/BackdropMotion.kt` 及全部 12 处 `BackdropPause` 调用点
  - 删除：`sharednew/.../ui/dialog/DialogHost.kt`、`DialogQueue.kt`、`DialogHostTest.kt`、`DialogQueueTest.kt`（保留 `MotionOverlayInterruptionTest` 改测 `LocalDialogOverlayKey` 复用外壳）
- **新增 / 修改 / 删除符号**：
  - 新增：`BackdropPauseReason` 枚举；`GlassPageScaffold(titleEndpoint, snackbar)` 参数。
  - 迁移：`LocalDialogOverlayKey` 移入 `GlassOverlayHost.kt`；删除 `LocalTopBarTitleOnTextLayout` 隐式通道。
  - 修改：`SceneOverlay.blocksScene` 全局简化为 `host.hasOverlay`；`HelpScreen` 集中一次判定 `BackdropPause(BackdropPauseReason.Help)`；`SettingsScreen` 统一 3 个子页接线。
- **验收标准**：
  1. 根 / 嵌套 / 转场 / 无宿主四种树一次 G0、取样源 0/1、照片零页体源；arm64 真机验证 Haze 采样。
  2. 6 个脚手架页的 Snackbar 统一走 `GlassPageScaffold(snackbar = ...)`；非模态叠层不取消任何场景飞行。
  3. 3 处 `LocalTopBarTitleOnTextLayout` 手写 Provider 归零。
- **风险与工期**：中高（移除 `GlassPageScaffold` 的 `GlassBackground` 影响 8 个页面取样源，须独立提交可单点回退，且需 arm64 真机验 Haze）；粗估 **2–3 天**。
- **与 `docs/todo.md` 关系**：**直接覆盖并完成 #67**。

### 阶段 4：动效原语卫生、触感管线与守卫自动化

- **目标**：消除动效策略重复读取、合并模块边界壳文件、建立统一触感抽象、让两个守卫成为强制自动校验。
- **文件范围**：
  - 新增：`sharednew/.../ui/components/feedback/AlphaHaptics.kt`、`scripts/verify_ui.sh`
  - 修改：`AlphaMotion.kt`、`AlphaPageMotion.kt`、`AlphaOverlayMotion.kt`、`MotionTokens.kt`、`TransmissionDot.kt`、`WifiConnectionOverlay.kt`、`WifiPhotoViewer.kt`（抽程序缩放至 `components/motion/`）、`SharedPermissionContent.kt`（权限徽章改瞬时，依 Q17）、`MainActivity.kt`（注入 `LocalAlphaHaptics`）、触感 4 页 + 3 个 `Android*` 胶水页、`scripts/ui_style_guard.sh`、`scripts/ui_motion_guard.sh`、两份 `*_test.sh`、`AGENTS.md`（验证命令加入 `scripts/verify_ui.sh`）
  - 改名/删除：`theme/BackdropMotion.kt` → `theme/BackdropGeometryTokens.kt`；删除 `HostedPageMotion.kt`
- **验收标准**：
  1. `MotionDurationScale` 全仓仅在 `ProvideAlphaMotion` 读 1 次；`motionPress` 仅剩 1 个 `internal` 重载；`activityPulse` 仅 1 处实现。
  2. `hapticsEnabled` 透传参数清零；关开关时零触感。
  3. `scripts/verify_ui.sh` 纳入 `AGENTS.md`；两个守卫新增正反例自测全过，白名单精准覆盖原语文件，零基线保持为空。
- **风险与工期**：低中；粗估 **2–3 天**。
- **与 `docs/todo.md` 关系**：**完成 #79**；**为 #65 铺设统一触感抽象**（#65 的真机试听/音效扩展待真机确认后增量接入）。

### 阶段 5：令牌语义收敛、跨页反馈对齐与低噪音清理

- **目标**：把「8 个颜色角色」落实为编译期可见性约束，补齐语义间距刻度，收拢 7–8 组纯视觉反馈差异并清理死代码与文件名冲突。
- **文件范围**：
  - 修改：`theme/Color.kt`、`theme/Dimens.kt`、`CapsuleButton.kt`、`CapsuleDialog.kt`、`DeviceDetailLogic.kt`（删 `DeviceConnectionButton`）、`DeviceDetailLogicTest.kt`、`WifiRemoteParametersSheet.kt`（澄清 `DialSettleCommitMillis` 为输入防抖）、7–8 组跨页视觉反馈对齐文件、`docs/design/motion/README.md`（补充 `modalActive` 退场说明）
  - 改名/删除：`app/.../ui/device/DeviceDetailScreen.kt` → `AndroidDeviceDetailScreen.kt`；删除 `app/.../ui/settings/SettingsCard.kt`
- **验收标准**：
  1. `AlphaColors` 的 M3 基础字段改为 `internal`，`PaletteContrastTest` 不放宽且全绿。
  2. `AlphaDimens` 清理 3 个 0 引用按钮高度令牌，新增 `AlphaSpacing` 供新代码与待整理页面逐步采用。
  3. 死代码与 `SettingsCard` 别名清零；`DeviceDetailScreen` 跨模块不再同名。
- **风险与工期**：低（改动分散但机械）；粗估 **2 天**。
- **与 `docs/todo.md` 关系**：**合并/完成 #74**；与 **#70 / #71 / #72 / #73 / #75 / #76** 保持独立不干扰（那些均属真机实测/业务验证项）。

---

## 8. 明确不做的事及理由

| 不做的事 | 理由 |
|---|---|
| **不做 644 处裸 `.dp` 的全量机械替换与 `.dp` 守卫拦截** | 644 处中大量是一次性几何/边框/图标/最大宽（如 `1.dp`、`1.5.dp`、`560.dp`、`318.dp`），机械改写制造巨大 diff 噪音却无架构收益；改为引入 `AlphaSpacing` 供语义间距按需渐进迁移（遵循 `docs/todo.md` #74「不大面积按数值替换」）。 |
| **不把 6 种内部动效进度实现强行压成单一状态机** | `animateFloatAsState`（响应中途移除动画）、`OverlayMotion`（手势拖拽耦合）、`ActivityClock`（全局共享单周期）与 `SceneTransitionHost`（逐帧绘制层飞行）各有正当职责；只需统一 `MotionPolicy` 策略输入与取消日志，避免过度抽象。 |
| **不给 `InfoTag`、`GlassSwitch`、`GlassShutterButton` 加 `motionPress`** | `InfoTag` 明确不可点；`GlassSwitch` 与 `GlassShutterButton` 已有各自专属按压反馈，强套 `motionPress` 反而破坏设计。 |
| **不给 `RemoteLiveTopBar` / `WifiPhotoTopBar` 登记标题飞行端点** | 实时取景与照片浏览无任何标题飞行边（`README.md:147` 明确排除），强行登记只会制造新的死接线。 |
| **不强把 5 处非脚手架自定义锚点 Snackbar 塞进 `GlassPageScaffold`** | `DeviceDetailScreen`、`WifiPhotoViewer`、`WifiPhotoBrowser`、`WifiRemoteScreen`、`WifiRemoteControlScreen` 均有定制 `above` 避让或 `hasOverlay` 逻辑，硬塞脚手架会增加无谓耦合。 |
| **不在 todo #65 真机试听前向 UI 层硬加点击/快门/下载音效** | 哪些操作该发声、音量与打扰边界必须由真机试听定夺；当前先只统一触感抽象，保留声音扩展口。 |
| **不删除 `SettingsScreen` / `HelpScreen` 的 `else -> throw` 分支** | `NavBackStack<NavKey>` 元素类型非 sealed，删除将导致编译失败。 |
| **不改动 `WifiPhotoBrowser.kt:277` 的边缘自动滚动 `withFrameNanos`** | 属于手势拖拽滚动物理（60 Hz 步长归一化），非装饰动画。 |
| **不改变任何 `AGENTS.md` 硬约束** | 不启用预测性返回、不开任何系统窗口、不延迟离页/断开/取消业务时序、仅 `arm64-v8a`、仅 en + zh-rCN 语言资源。 |

---

## 9. 附录

### 9.1 核查方法

1. **全文精读 + 跨文件调用链追踪**：逐一核对 M4 报告中全部 64 条问题、R1–R10、E1–E23、Q1–Q17 的代码路径、行号、类型与控制流。
2. **只读脚本统计复核**：使用 Python 正则脚本复核 `.dp`、颜色角色读取分布、`AlphaDimens`、`motionPress`、`LocalHapticFeedback`、`GlassSnackbarHost`、`StatusBadge`/`StatusRow`/`StatusLine`、`ActivityIndicator`、`titleProgress`、`BackdropPause`、`GlassBackground`/`GlassPageScaffold`、`DialogHost`/`DialogQueue`、`DeviceConnectionButton`、`EventSoundPlayer` 及钩子目录。
3. **运行守卫与自测**：直接运行 `scripts/ui_style_guard.sh`（0 违规）、`scripts/ui_motion_guard.sh --strict`（0 违规）、`scripts/ui_style_guard_test.sh`（70/70 通过）、`scripts/ui_motion_guard_test.sh`（54/54 通过）；未运行 Gradle 构建或测试。
4. **Git 提交上下文核对**：查看 `git show --stat 7db76bef 369fc1cc` 核实近期飞行改动背景。

### 9.2 本轮亲自读过的文件清单

- **文档与规范**：`AGENTS.md`、`docs/todo.md`、`docs/design/motion/README.md`、`docs/ui-architecture-review-2026-12.md`（全文）。
- **核心动效与主题**：`sharednew/.../ui/components/motion/SceneTransition.kt`（全文）、`PhotoFlight.kt`（全文）、`AlphaMotion.kt`（全文）、`AlphaPageMotion.kt`（全文）、`HostedPageMotion.kt`（全文）、`AlphaOverlayMotion.kt`（全文）、`BackdropMotion.kt`（全文）、`sharednew/.../ui/theme/MotionTokens.kt`（全文）、`Dimens.kt`（全文）、`BackdropMotion.kt`（全文）、`Color.kt`（1–145）。
- **玻璃组件与脚手架**：`GlassBackground.kt`（全文）、`GlassPageScaffold.kt`（全文）、`GlassOverlayHost.kt`（全文）、`InfoTag.kt`（全文）、`GlassShutterButton.kt`（全文）、`CapsuleDialog.kt`（190–260）、`GlassSwitch.kt`（80–159）、`GlassSegmented.kt`（80–139）、`GlassSelectionControls.kt`（85–140,265–315）、`GlassPopover.kt`（295–370）、`GlassTopBar.kt`（195–250）、`dialog/DialogHost.kt`（全文）、`dialog/DialogQueue.kt`（全文）。
- **导航与页面**：`app/.../MainActivity.kt`（全文）、`app/.../ui/nav/AlphaNavDisplay.kt`（全文）、`app/.../ui/AssociatedDevicesList.kt`（全文）、`app/.../ui/device/CameraDeviceManager.kt`（140–215,495–747）、`app/.../ui/device/DeviceDetailScreen.kt`（全文）、`app/.../ui/settings/SettingsScreen.kt`（全文）、`app/.../ui/settings/SettingsSectionScreen.kt`（全文）、`app/.../ui/settings/SettingsCard.kt`（全文）、`app/.../ui/HelpScreen.kt`（全文）、`app/.../ui/about/AboutScreen.kt`（全文）、`app/.../ui/TroubleshootingScreen.kt`（全文）、`app/.../ui/pairing/PairingDialog.kt`（170–240）、`sharednew/.../ui/device/DeviceDetailScreen.kt`（全文）、`DeviceDetailTopBar.kt`（全文）、`DeviceHeroContent.kt`（245–395）、`DeviceHeroLayout.kt`（275–290）、`DeviceInfoDialogs.kt`（585–605）、`sharednew/.../ui/devicelist/SharedDeviceList.kt`（240–315）、`sharednew/.../ui/settings/SharedSettingsCard.kt`（全文）、`SharedSettingsScreen.kt`（全文）、`SharedBackgroundConditionRow.kt`（35–50）、`sharednew/.../ui/help/SharedFaqRow.kt`（全文）、`sharednew/.../ui/permissions/SharedPermissionContent.kt`（225–260）、`sharednew/.../ui/TransmissionDot.kt`（全文）、`sharednew/.../ui/remote/WifiConnectionOverlay.kt`（135–410）、`WifiRemoteScreen.kt`（840–1185）、`WifiPhotoBrowser.kt`（240–410,680–735）、`WifiPhotoViewer.kt`（510–550,915–965,1245–1355）、`WifiRemoteParametersSheet.kt`（515–555,855–900）、`WifiRemoteControlScreen.kt`（285–330,705–755,775–829）、`WifiConnectFallbackContent.kt`（1–130）、`RemoteLiveTopBar.kt`（全文）、`WifiPhotoTopBar.kt`（1–150）、`BleShutterScreen.kt`（165–255）。
- **测试与脚本**：`scripts/ui_style_guard.sh`（全文）、`scripts/ui_motion_guard.sh`（全文）、`SceneWiringComposeTest.kt`（230–310）、`SceneTransitionComposeTest.kt`（135–180）、`AlphaNavDisplayTest.kt`（330–395）。

### 9.3 未覆盖范围

1. **真机 / 模拟器运行态**：无 adb 设备，所有帧耗时、首帧是否错过 120 ms 预算、单份 vs 双份字形观感跳变、阶段三移除 `GlassPageScaffold` 自带 `GlassBackground` 后的 Haze 采样、照片飞行手感，均为静态推断，须在 arm64 真机验证。
2. **未执行 Gradle 构建与 Compose 测试**：遵循只读不跑 Gradle 规则，所有测试行为由源码推断。
3. **未逐行通读的非核心大文件**：`WifiPhotoViewer.kt` 其余段落、`WifiRemoteParametersSheet.kt` 其余段落、`GlassTopBar.kt` 其余段落、`GlassOverlayFocus.kt`、`BackdropClock.kt`、`BackdropFrameMetrics.kt`、`docs/ui-review-2026-12-m4.md`、以及非 UI 业务层（ViewModel / BLE / Wi-Fi 协议 / `heif`）。
