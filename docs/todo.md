# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-05

> 前端与动效的架构背景、逐条核查和完整转场规格表见 `docs/ui-architecture-plan-2026-12.md`（§0 为所有者决定与修订，与正文冲突时以 §0 为准）。P1 的 #81、#82 依次对应它的阶段 1b、2；#84 对应它的 §0.3（调试与验证基建），并承担阶段 1a 的设备侧走查；#67、#79、#74 分别由阶段 3、4、5 完结。下文 `app/.../ui/` 指 `app/src/main/java/com/saschl/cameragps/ui/`，`sharednew/.../ui/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`。

## P1

### 81. 按边声明的转场规格与确定性回退（架构方案阶段 1b）
- 做什么：① 新增 `TransitionSpec.kt`（`SceneKey`、`TransitionRecipe`、`FallbackMotion`、`TransitionSpec`、`CaptureResult`、`SceneFallbackEvent`）与 `app/.../ui/nav/AppTransitions.kt`（根栈 / 设置子栈 / 帮助子栈三张边表，取代 `appTitleSceneKey`、`settingsTitleSceneKey`、`helpAboutEdge`）；`AlphaNavDisplay` 改收 `edgeSpec`，外壳交接可走导航边，栈提交时按 key 取消。② `SceneTransitionHost.capture` 同步返回失败原因，源不可用时当帧走该边声明的滑动；提交后目标失配或超时转为 `SceneFallbackEvent`，目的页用 `Modifier.sceneFallbackMotion(key)` 在绘制层补播 200 ms `Regular` 淡入 + 8 / 12 dp 定向位移，不重建 `NavDisplay`；`cancel(key)` 只取消同 key；不再读背景 `fpsCap`；待飞窗口按边配置，默认保持 200 ms。③ 不变量「交接落定前，目的页的共享元素与正文不可见」：pending 期间保持隐藏，起飞 / 回退 / 取消在同一帧释放。④ 页内边用 `StateTransitionBox` 取代 `snapListReturn` / `snapDeviceOpenFor` / `snapToolEntry` / `snapDeviceReturn` 与 `ToolHandoffPage` 的一次性 `takeOver`。⑤ 测试夹具与生产接线一致，补回退契约测试。⑥ `docs/design/motion/README.md` 写入待飞窗口、回退语义与不变量。
- 验收：设置子栈、帮助子栈、清单 ↔ 设备页、设备页 ↔ 工具连接卡的每条边，在「源不可用 / 目标失配 / 超时」三种失败下都落到该边声明的回退，录屏逐帧无硬切；回退过程中目的页不出现「先完整显示再变透明」；pending 结束后没有残留隐藏内容；快速连点与中途返回可打断；`SceneWiringComposeTest` 与生产用同一套接线，三张边表单测全覆盖；AGENTS.md 的验证命令与两个守卫通过。
- 依据：`docs/ui-architecture-plan-2026-12.md` §0.2（阶段 1b、第 1–2 条、第 8 条）、§3.1–§3.4、§4、§5、§6 Q1 / Q14；`app/.../ui/nav/AlphaNavDisplay.kt:84-110`、`sharednew/.../ui/components/motion/SceneTransition.kt:155-291`、`SceneWiringComposeTest.kt:276`。

### 82. 照片飞行并入 SceneTransitionHost（架构方案阶段 2）
- 做什么：把 `PhotoFlight.kt` 拆出纯几何 `PhotoFlightGeometry.kt`；照片作为第三类场景（`SceneKind.Photo`）由同一个 `SceneTransitionHost` 状态机驱动，画在窗口根的 `SceneTransitionLayer`；删除 `PhotoFlightState` / `PhotoFlightOverlay` / `ExpirePendingRequest` 与双重 `drawImage` + `FlightImage` 补丁；宽高比不符改走声明的回退（淡入）而不是静默丢弃；快速连点返回可反向接续；返回腿由 `Leaving` 改 `Regular`。
- 验收：网格尺寸、已保存的筛选、页面修订号、窗口尺寸变化不再丢飞行；宽高比不符落到回退且无硬切；照片与标题 / 外壳共用同一套门控、待飞窗口与日志；`PhotoFlightComposeTest`、`BrowserMotionComposeTest`、`ViewerMotionComposeTest` 更新后全绿；arm64 真机确认照片手感（`README.md:131`）。
- 依据：`sharednew/.../ui/components/motion/PhotoFlight.kt:116-129,161-242`、`sharednew/.../ui/remote/WifiRemoteScreen.kt:898`、`sharednew/.../ui/remote/WifiPhotoBrowser.kt:383-394`；`docs/ui-architecture-plan-2026-12.md` §3.3、§5、§6 Q8 / Q16、§7 阶段 2。

### 84. 调试包内的虚拟相机面板（蓝牙层，阶段 A）
- 做什么：① 已合入：传输接口 `CameraBleTransport` 与只在调试包生效的覆盖接缝（`DebugOverrides` / `DebugHooks`，运行时反射加载 `app/src/debug` 的 `RuntimeOverrides`，release 找不到即为空）。在其上补：虚拟相机的关联要进入清单的数据源（`getCompanionAssociations` / `getAssociatedDevices` 的每个读取点），移除虚拟相机时走接缝而不是 `CompanionDeviceManager.disassociate`；调试包把运行日志镜像到 logcat。② 调试源集实现虚拟相机传输：`connect` 后按可配置延时发出已连接与服务发现，参照测试替身与回放夹具应答配对 / 握手 / 校时 / 位置写入 / 电量 / Wi-Fi 报告等读写与订阅；虚拟 MAC 的关联与配对状态由接缝返回。③ 面板只在调试包里，入口放设置总览末尾的调试分组：增删虚拟相机、连接 / 断开 / 掉线、握手与配对结果、位置就绪、电量、应答延时、失败注入，并显示会话实况。UI 用现有玻璃组件并遵守 AGENTS.md 的组件与动效规则，文案只写英文与简体中文。④ 新增 `docs/debug-virtual-camera.md`（用途、入口、能力、不覆盖的范围）。真实的 orchestrator / registry / liveStatus / 界面全部照常运行，release 构建不含任何调试代码与资源。
- 验收：debug 构建在 x86_64 模拟器上，添加虚拟相机后清单出现磁贴，进入设备页，启用后经「连接中」到「已连接 / 正在发送位置」；在面板里切换断开 / 掉线 / 握手失败后，设备页状态卡随之变化；release 构建（无签名即可）不含 `app/src/debug` 的类与资源；AGENTS.md 的验证命令与两个守卫通过。并用它走查阶段 1a 的三条边、录屏留证：带主题的排障深链瞬时换页；蓝牙已连接时点遥控入口起飞外壳，未连接时在连接成功且入口可见后才起飞；设备页返回不论进入时是否采集都尝试标题飞行，失败时清单从起始侧淡入（模拟器上要等 #81 解耦 `fpsCap` 之后才看得到飞行）。
- 依据：`app/src/main/java/com/saschl/cameragps/AppServices.kt`、`app/src/main/java/com/saschl/cameragps/debug/DebugOverrides.kt`、`app/src/main/java/com/saschl/cameragps/service/transport/CameraBleTransport.kt`、`app/src/main/java/com/saschl/cameragps/service/AssociatedDeviceCompat.kt:72-146`、`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/bluetooth/transport/BlePeripheralTransport.kt:124-178`、`sharednew/.../bluetooth/session/CameraSessionOrchestrator.kt:64-84`、`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/bluetooth/transport/TestBleTransport.kt`、`app/src/test/java/com/saschl/cameragps/service/coordinator/ReplayGattTransport.kt`；`docs/ui-architecture-plan-2026-12.md` §0.2（阶段 1a）、§0.3；模拟器里没有相机，设备页与工具外壳无法观察（2026-12-05）；所有者 2026-12-05 批准。

## P2

### 67. 单次背景宿主、顶栏端点显式化与叠层收敛（架构方案阶段 3）
- 做什么：先按「用户反馈优先于装饰动效、同一动作同一顺序」定嵌套非模态提示与标题飞行的优先级、离场页残留提示的归属，再实施：`GlassPageScaffold` 不再自带 `GlassBackground`，窗口根成为唯一 G0、唯一 `SceneTransitionHost` 与唯一根 `GlassOverlayHost`；嵌套背景移除后场景门控改为只有模态叠层打断（已定规则，见方案 §0.2 第 4 条）；`BackdropPause` 改用 `BackdropPauseReason` 枚举；`GlassPageScaffold` 增加 `titleEndpoint` 与 `snackbar` 参数，删除 `LocalTopBarTitleOnTextLayout` 的隐式通道；`LocalDialogOverlayKey` 迁入 `GlassOverlayHost.kt` 后删除 `ui/dialog/DialogHost.kt`、`DialogQueue.kt` 及两个单测。
- 验收：根/嵌套/转场/无宿主四种树一次 G0、源 0/1、照片零页体源；模态抢占与逐层还焦、旧页输入退休全过；非模态提示不被飞行字形遮挡；arm64 真机验 Haze 采样；本阶段单独提交。
- 依据：GlassBackground、GlassPageScaffold、glassNavEntry、GlassOverlayHost、GlassBackdropComposeTest、SceneTransitionComposeTest；`docs/ui-review-2026-12-m4.md` S19；`docs/ui-architecture-plan-2026-12.md` §0.2 第 4 条、§7 阶段 3。

### 70. 验证连接阶段的可退出性、重试和失败卡操作
- 做什么：复现 Closing 清理挂起、卡外触摸、权限弹窗 STOP 及失败/不支持切换；记录真实状态。连接中 Back 与取消同义已列为已定约束，只做回归验证。
- 验收：用两代 visit 和占用下载覆盖取消/重试/晚回调；不得释放新 owner，STOP 保持正常退休；中英语义、卡高和触摸热区有对照；无复现项留证关闭。
- 依据：WifiConnectionOverlay、WifiRemoteScreen、WifiRemoteController.closeAndJoin、WifiEntry、docs/wifi-architecture.md；报告 §5.4-5/6/15/13b/14b。

### 71. 验证照片详情手势与遥控读屏/快门交互
- 做什么：实测跟手抽屉与正文滚动、返回和缩放；记录文件名遍历、快门长按、拨盘关闭还焦、EV 各机型的原始/格式化值。标准取景栏与电量只作现行基线。
- 验收：抽屉拖拽/取消/重开不误退 viewer，照片/胶片不重组；读屏单项可识别、按住快门不可重拍，EV 单位不误裁；仅对复现项改动。
- 依据：WifiPhotoViewer、GlassShutterButton、WifiRemoteControlScreen、WifiRemoteParametersSheet、ViewerDetailsDrawerComposeTest；报告 §5.9.1-9、§5.9.2-8/9/12、§5.9.1-2b。

### 72. 验证配对等待与交接失败的真实归属
- 做什么：跟踪已有 60 s 重读的真实结果与不可逆 handoff 步骤，明确超时可重试边界及额外失败模态来源。
- 验收：等待 deadline、late bond、离页/新关联、handoff 成功/失败/部分落盘各一次；任一失败只显示一个可操作结果，重试不重复启用、写库或观察 presence。
- 依据：PairingAttempt、PairingManager、CameraDeviceManager、AssociatedPairingHandoffTest、PairingAttemptTest；报告 §5.2-20、§5.10-8/9。

### 79. 独立增强样式和动效守卫，并入动效原语卫生与触感管线（架构方案阶段 4）
- 做什么：原范围不变——检查页面 M3 控件、分隔线和角色别名；对绕开策略的动画作有负例的限定检查，保留组件内部原语和非 UI 业务 timer。另加：新增 `scripts/verify_ui.sh` 顺序跑两个守卫及其自测，并写进 AGENTS.md 的验证命令；动效守卫豁免改为显式文件白名单，页面目录拦截 `Animatable(`、挂起 `animate(` 与无显式 spec 的 `AnimatedVisibility` / `Crossfade` 等；时长倍率由 `MotionPolicy` 携带，`SceneTransition.kt:345` 与 `components/motion/BackdropMotion.kt:20` 不再各自读取；新增 `LocalAlphaHaptics` + `HapticCue`，删除 8 个文件的 `hapticsEnabled` 透传，4 处 `LocalHapticFeedback.current` 改走统一入口；删除 `motionPress` 无调用方的重载（以编译结果为准）；`HostedPageMotion.kt` 并入 `AlphaPageMotion.kt`；`theme/BackdropMotion.kt` 改名 `BackdropGeometryTokens.kt`；`WifiPhotoViewer.kt:935` 的页面内 `animate` 抽成 `components/motion/` 的程序缩放助手。
- 验收：原验收不变——两个 guard 自测有正反 fixture，能抓真实 TextButton/无策略动画；透明 Scaffold、Role.Button、注释和受控原语不误报，两基线保持空。外加：`verify_ui.sh` 全绿；`MotionDurationScale` 只在 `ProvideAlphaMotion` 读 1 次；`hapticsEnabled` 透传为 0；AGENTS.md 与 cheatsheet 同步。
- 依据：scripts/ui_style_guard.sh、scripts/ui_motion_guard.sh、各自 _test.sh、cheatsheet §6；报告 S4b；`docs/ui-architecture-plan-2026-12.md` §3.5、§3.6、§7 阶段 4。

## P3

### 65. 核实新增振动/声音的场景与反馈强度
- 做什么：在快门、失败/完成、危险确认与开关中分项试听/试触；只涵盖 S2 中未解决的扩展，网格门控已修。统一触感入口随 #79 落地后再核实。
- 验收：同一真机、开关两态、连续点击、后台下载各验证一次；关时零触感，完成不重复通知。
- 依据：ui-v5 §7；WifiPhotoBrowser、BleShutterScreen、WifiRemoteParametersSheet、CapsuleDialog；报告 §5.3-8、§5.9.1-10、§5.9.2-7、S2b。

### 73. 核对长内容滚动、滚动条与焦点恢复
- 做什么：分开记录可聚焦列表、只读文章、带嵌套滚动的高面板；有问题处补滚动条/焦点层或改列表组件。密码遮罩与 more_settings 暂停已移出。
- 验收：2× 中英、矮窗、键盘/读屏下能到末项，弹出菜单再关闭能回到原按钮，Viewer 的滚动/拖动不争抢。
- 依据：CapsuleDialog、GlassBottomSheet、WifiPhotoViewer、WifiConnectionOverlay、SharedWelcomeScreen；cheatsheet §4；报告 §5.3-8、§5.9.1-7、S20b、§5.4-14b。

### 74. 按角色清理重复尺寸、透明度、位移与主题别名（架构方案阶段 5）
- 做什么：原范围不变——先分清值巧合与语义等价，再逐组件迁移；核实 8/4/10 dp、照片遮罩、一次性阈值、前景角色和位移动效。另加：`theme/Color.kt` 的八个角色保持唯一公开口径，`components/glass/` 内按 M3 命名读取的字段（`primary`、`onSurface`、`error`…）迁到语义角色（`accent`、`textPrimary`、`danger`…），M3 命名的基础字段改 internal；`Dimens.kt` 分出形状 / 尺寸 / 间距（`AlphaSpacing`）三层供新代码使用；对齐方案 §2 所列的跨页反馈不一致项；`app/.../ui/device/DeviceDetailScreen.kt` 改名 `AndroidDeviceDetailScreen.kt`；删除 `ui/settings/SettingsCard.kt` 别名与无调用的 `DeviceConnectionButton`（以编译结果为准）。不做裸 `.dp` 的全量机械替换。
- 验收：原验收不变——亮暗与三类窗的几何/对比保持；确认等价处只有一个定义，PaletteContrastTest 与基线不放宽；不大面积按数值替换。外加：`components/glass/` 之外读不到 M3 命名的基础字段；不再有同名的两份 `DeviceDetailScreen`。
- 依据：AlphaDimens、AlphaColors、MotionTokens、AdaptiveContent、WifiPhotoDates、WifiPhotoBrowser；报告 S11/S13、R8、§5.5-3、§5.6-3、§6.1-11；`docs/ui-architecture-plan-2026-12.md` §4、§7 阶段 5、§8。

### 75. 核对设备清单时钟、未保存设备路径与缺硬件状态
- 做什么：验证分钟跳变、跨平台 SharedDeviceList 未保存设备调用及 CDM/蓝牙不可用分支，分别记录仍可达/已退休路径。
- 验收：用固定时钟验证分钟边界，真实缺硬件与权限缺失能区分；删除前找全各平台与测试调用。
- 依据：SharedDeviceList、DeviceListViewModel、CameraDeviceManager、DeviceListLayoutTest；报告 §5.1-2/11、§5.2-18。

### 76. 实测状态卡、背景降档与拨盘帧成本
- 做什么：低内存 arm64 设备分别测 20/12/0 档顶栏采样/折叠，记录多行替换、测字及小窗长文的可见性；核对 setLowRam 的真实接线。顶栏材质已与背景档位解耦，不再以档位指定材质。
- 验收：记录机型、模式、帧统计与可复现案例；必要时逐项修，不降低对比/不延迟真实状态。
- 依据：BackdropClock、BackdropPerfPolicy、DeviceHeroContent、WifiRemoteParametersSheet、WifiPhotoViewer、motion §7.4；报告 §5.2-7/14、§5.9.2-13、§6.1-16。

### 77. 验证 2× 字号下的标题回退与关于页分组
- 做什么：标题保持两行（Q4 已定：两行 / 省略在采集阶段返回溢出并走声明的回退，随 #81 落地）；两种语言、标准 / 2× 字号及窄窗实测回退是否如声明、返回目标是否正确；核对关于页隐私入口的可发现性，分组是否调整仍按数据定。
- 验收：真实溢出时落到声明的回退且无硬切，返回目标正确，隐私与许可各能独立打开；按数据决定是否改关于页布局。
- 依据：GlassTopBar、SharedDeviceList、SettingsScreen、AboutScreen、motion §10/§11；报告 §5.3-7、§5.7-2；`docs/ui-architecture-plan-2026-12.md` §6 Q4。
