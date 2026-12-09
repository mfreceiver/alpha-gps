# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-09

> 前端与动效的架构背景、逐条核查和完整转场规格表见 `docs/ui-architecture-plan-2026-12.md`（§0 为所有者决定与修订，与正文冲突时以 §0 为准）。阶段 1a、1b、2、3、4、5 与调试基建（调试包 x86_64、虚拟相机与虚拟照片库）已合入，落地状态见方案 §0.4，跨页反馈的逐组结论见方案 §0.5；剩余 #85（真机确认）。下文 `app/.../ui/` 指 `app/src/main/java/com/saschl/cameragps/ui/`，`sharednew/.../ui/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`。

## P1

### 106. 恢复工作前在最新提交上重跑统一检查入口
- 做什么：`365c3e0f` 与 `67528d88` 两次提交只单独跑过主机测试、Lint 闸门和指纹扫描，统一入口的全量没有重跑（归档暂停时另一个项目的构建正占着 Gradle，不宜并发）。恢复工作时先在 `main` 的最新提交上跑一遍 `scripts/check.sh`，通过之后再接 `wip/*` 分支上的在途工作。
- 验收：末行 `check: PASS (…)`；主机测试不少于 sharednew 1,641、app 315（上一次全量通过在 `5cb705e0`，合计 1,956）；Lint 零错误、架构守卫 `--strict` 通过、各脚本自测全过。任一段失败先修复，再继续后面的任务。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节 G；`scripts/check.sh`。

### 99. B3 / F-A07：依赖方向守卫按 D-025（候选）收口，先等所有者结论
- 做什么：原验收四条在 `781b4d8d` 已满足；没有签收的是复审中扩张出来的「任意 Kotlin 调用绑定到哪个声明」契约。旧路线停止，在途补丁存档。所有者对 D-025 下结论后按三步做：把主代码的 `DebugOverrides.kt`（含 `DebugHooks`、`VirtualAssociation`）迁到应用根包；加「调试与生产声明包互斥」检查，并把正式变体编译显式写进统一入口；守卫缩回词法规则加逐键基线，旧自测逐项归类。
- 验收：冻结清单逐行相符；迁移后 `scripts/architecture_guard.sh --strict` 对工作树与 `--git-ref HEAD` 都通过，临时把一个冲突包复制进调试源集后两个入口都失败；`scripts/check.sh` 的任务图里有 `:app:compileReleaseKotlin` 的实际执行行；两棵历史树（`2322d598`、`781b4d8d`）的逐键诊断与现有的 58 处 / 57 键一致；规定的反向埋错逐项变红；旧的 1,761 项自测按「同一语义继续 / 由布局或编译器接手 / 归档待所有者」三类清点，合计等于 1,761；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`DECISIONS.md` D-024、D-025（候选）；`docs/audit-2026-12-plan.md` F-A07、第 8 节 B3；`docs/audit-2026-12.md` S6。所有者的取舍备查与 astra 的原因分析在 `~/.local/share/alphagps-evidence/archive-20261209/`（`dev/FA07-decision.md`、`review/B3-F-A07-astra.md`），未合入的守卫修复在分支 `b3-b57-inflight`（`45605936`，未验证）。收口后在方案第 8 节 B3 下补签收记录（F-E04 至 F-E07 已合入）。

## P2

### 96. 验证真实 HEIF 解码进行到一半时的取消（第 6 轮在途，B2 / F-T04 留下的观察点）
- 做什么：已合入——解码进度的内部测试入口、解码中途取消以取消结束、相册夹具按「本用例登记的行」清理（`5b1a428a`、`5ced5d82`、`365c3e0f`、`67528d88`）。未合入的工作在分支 `wip/t96-r6-inflight`（`a8403e81`，基于 `67528d88`，产品改动未验证）：相册夹具改成 JUnit 规则加参数化矩阵（合并前的产品代码上三个设备类全绿，38 个变异里 37 个在预期的类变红），并把解码时问「是否已取消」的两个分支合成一个。恢复步骤、证据位置与已请 astra 做过的原因分析见 `~/.local/share/alphagps-evidence/archive-20261209/`的 `README.md`。剩下：合并后的产品代码重跑三个设备类；中途例单独断言转换函数自己的结局；新增不设计数钩子的用例；补三个合并后才成立的变异证明（没人计数时不看 Job、共用谓词恒为 false、吞掉取消）并各自让指定用例变红；主机测试与统一入口；独立复审第 6 轮。
- 验收：两条分别留证，共同关闭本条。① 产品行为：完整解码恰好 6 次询问并得到整张 JPEG；第 3 次询问后取消的用例为 3–5 次，转换调用与外层 `prepare()` 的结局都是取消，目标文件与临时文件不存在；原生取消回调改成永不取消时用例变红。② 相册证据：同一查询能读到本次精确产物名下的待提交行；每个测试取得的 URI 都进入收尾，每个 URI 至多发一次带整名的删除；最后可信回答仍列行时报残留，拒答或无游标时报无法确认；主体失败也执行收尾，两者失败能在同一记录里区分；隐藏待提交行、把删除改成空操作、把读不到当成功时各有具名用例变红。
- 依据：`docs/audit-2026-12-plan.md` F-T04；`AndroidHeifConverter.kt`、`heif/src/main/cpp/heif_decoder.cpp`；`AndroidHeifConverterDeviceTest.kt`、`GalleryCleanupDeviceTest.kt`、`GalleryCleanupMatrixDeviceTest.kt`、`GalleryRowsRule.kt`、`GalleryRowsOfThisTest.kt`；第 6 轮的原因分析（`~/.local/share/alphagps-evidence/archive-20261209/`的 `review/T96-astra.md`）。

### 70. 验证连接阶段的可退出性、重试和失败卡操作
- 做什么：复现 Closing 清理挂起、卡外触摸、权限弹窗 STOP 及失败/不支持切换；记录真实状态。连接中 Back 与取消同义已列为已定约束，只做回归验证。任务书在 `~/.local/share/alphagps-evidence/archive-20261209/`的 `dev/T70.md`，要求相同：先用测试钉住现状，只有会失败的测试证明是产品缺陷才改生产代码。上一次派发在动手前被暂停，没有在途改动。
- 验收：用两代 visit 和占用下载覆盖取消/重试/晚回调；不得释放新 owner，STOP 保持正常退休；中英语义、卡高和触摸热区有对照；无复现项留证关闭。
- 依据：WifiConnectionOverlay、WifiRemoteScreen、WifiRemoteController.closeAndJoin、WifiEntry、docs/wifi-architecture.md；报告 §5.4-5/6/15/13b/14b。

### 71. 验证照片详情手势与遥控读屏/快门交互
- 做什么：实测跟手抽屉与正文滚动、返回和缩放；记录文件名遍历、快门长按、拨盘关闭还焦、EV 各机型的原始/格式化值。标准取景栏与电量只作现行基线。
- 验收：抽屉拖拽/取消/重开不误退 viewer，照片/胶片不重组；读屏单项可识别、按住快门不可重拍，EV 单位不误裁；仅对复现项改动。
- 依据：WifiPhotoViewer、GlassShutterButton、WifiRemoteControlScreen、WifiRemoteParametersSheet、ViewerDetailsDrawerComposeTest；报告 §5.9.1-9、§5.9.2-8/9/12、§5.9.1-2b。

### 72. 验证配对等待与交接失败的真实归属
- 做什么：跟踪已有 60 s 重读的真实结果与不可逆 handoff 步骤，明确超时可重试边界及额外失败模态来源。在途工作在分支 `wip/t72-inflight`（`18ca8641`，未编译验证）：`PairingAttemptTest`、`PairingManagerTest` 的改动和新文件 `PairingHandoffEndToEndTest.kt`。恢复时从这个分支接着做，任务书在 `~/.local/share/alphagps-evidence/archive-20261209/`的 `dev/T72.md`（先用测试钉住现状，只有会失败的测试证明是产品缺陷才改生产代码）。
- 验收：等待 deadline、late bond、离页/新关联、handoff 成功/失败/部分落盘各一次；任一失败只显示一个可操作结果，重试不重复启用、写库或观察 presence。
- 依据：PairingAttempt、PairingManager、CameraDeviceManager、AssociatedPairingHandoffTest、PairingAttemptTest；报告 §5.2-20、§5.10-8/9。

### 101. 配对选择器结果里未受保护的蓝牙名称与地址读取（Android 12 / 12L）
- 做什么：`getAssociationResult` 在 API 33 以下的分支里直接读 `BluetoothDevice.address` / `.name`，只包了 `ClassCastException`；调用方在 `RESULT_OK` 分支的主线程上没有兜底。名称读取在 `BLUETOOTH_CONNECT` 缺失时会抛 `SecurityException`。把读取包起来，名称读不到时保留可用的关联标识，不让异常逸出。
- 验收：用 `BluetoothDevice` 与 `ScanResult` 两种结果分别注入「名称读取被拒」，不抛异常，名称缺失时有可显示的回退；之后的 bond 检查在缺权限时呈现「缺权限」；去掉保护时用例变红。
- 依据：`app/src/main/java/com/saschl/cameragps/utils/DeviceAssociationUtils.kt` 第 62–80 行；`app/src/main/java/com/saschl/cameragps/ui/device/ScanForDevicesMenu.kt` 第 101–108 行；#100 的独立复审（2026-12-08）的相邻发现。

### 102. 移除流程里系统关联管理器的拒绝没有保护
- 做什么：`disassociateDevice` 的协程直接调用 `DeviceAssociationUtils.disassociate(...)`（内部先停 presence 观察，再 `manager.disassociate`），没有平台拒绝保护。核对 `SecurityException` 或系统返回失败时的表现，避免出现「Wi-Fi 已关、presence 已停，但关联还在」而界面只报内部错误的半完成状态。
- 验收：注入平台拒绝后不崩溃、界面给出一个可操作的结果、再次移除可以完成；成功路径行为不变；去掉保护时用例变红。
- 依据：`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt` 第 428–445 行；`app/src/main/java/com/saschl/cameragps/utils/DeviceAssociationUtils.kt` 第 26–46 行；#100 的独立复审（2026-12-08）。

### 103. 照片传输拷贝阶段的取消与 `IOException` 重叠时的归类
- 做什么：`SonyImageTransfer` 的拷贝循环与 `output.prepare()` 把非取消异常一律记为 `Storage` 并抛出。任务已取消、同一次写入又抛 `IOException` 时，结果会被归为存储失败而不是取消。用可控写入验证（先暂停，再取消，再让写入抛 `IOException`），需要时在存储异常分支里先确认协程状态。
- 验收：重叠时结果为取消、待提交行被移除；单纯的 `IOException` 仍归为存储失败且给出重试入口；反向：去掉确认时用例变红。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt` 第 340–385 行；`AndroidCameraJpegDestination.kt`；#96 独立复审第 1 轮的建议项。

### 85. arm64 真机确认全页侧边切换、单次背景宿主与照片飞行
- 做什么：架构方案各阶段只在模拟器（软件渲染）上验证了链路，三类只能在真机确认：① 统一后的全页侧边切换（清单 ↔ 设备页、设备页 ↔ 照片传输 / 遥控、设置总览 ↔ 子页、帮助 ↔ 关于）的帧耗时、下层裁剪与观感；② 单次背景宿主之后，各脚手架页（设置、帮助、关于、日志、设备页）的卡片与顶栏岛的 Haze 取样是否正确（窗口根是唯一取样源），转场中的非模态提示是否画在之上；③ 照片网格 ↔ 预览飞行的手感（前进 280 ms、返回 200 ms）与缩略图 → 清晰预览的叠图。
- 验收：每项一段录屏加一句结论；`AlphaScene` 日志里没有预期之外的 `phase=fallback` / `phase=cancel`；发现的问题按项写入本文件；确认后删去 `docs/design/motion/README.md` §9 的对应条目。
- 依据：`docs/design/motion/README.md` §4、§6、§9、§10；`docs/ui-architecture-plan-2026-12.md` §0.1、§0.4；GlassBackground、NavigationSlide、WifiPhotoViewer。

### 104. arm64 真机确认蓝牙权限运行时撤回后的进程内保护
- 做什么：#100 的三处保护（连接优先级、握手完成、连接回调）只在主机测试里验证过；模拟器上连接走虚拟相机，不经过真实 GATT 回调，系统撤权时又会直接结束进程。在真机上连接真实相机（或另一台已配对设备）并传输，进入系统设置关闭「附近的设备」权限再打开，核对进程内的断开、退休与重连。
- 验收：撤权当刻没有 `FATAL EXCEPTION`（进程若被系统结束，记为系统行为并附 logcat）；重新授权后从设备页能重连并恢复传输；运行日志里有一次断开原因，没有重复的退休或残留的前台服务。
- 依据：`AndroidBleTransport.kt`（`relaxConnection`、`onConnectionStateChange`）、`LocationSenderService.kt` 第 308–317 行、`AndroidBleTransportPermissionRevokedTest`；#100 的独立复审（2026-12-08）。

### 108. 真实相机的协议片段与原始样本（B2 留下的两项，等所有者授权和提供）
- 做什么：B2 签收记录里还开着两项：在真机上录制相机返回的字节要等所有者授权（《改进方案》5.1 第 4 项，F-T08），真实相机的原始样本（ARW 等）只能由所有者提供（B2 的「相机样本按授权处理」）。所有者给出结论或样本后，按 F-T08 补可独立重放的主机测试与样本。
- 验收：按 `docs/audit-2026-12-plan.md` F-T08 与 5.2 的授权规则逐项核对；入库的样本逐个有来源与授权说明；不授权时不采集，对应项在 B2 签收记录里保持「待验」。
- 依据：`docs/audit-2026-12-plan.md` 5.1 第 4 项、5.2、F-T08、第 8 节 B2 与 B2 签收记录；`docs/audit-2026-12.md` T6、T11。

### 109. 本机的指纹名单还没配置
- 做什么：公开前的指纹扫描分通用模式和本机名单两部分；本机的 `scripts/release.fingerprints`（不入库）还没有创建，这台机器上的扫描只跑了通用模式，私有标识的精确匹配没有覆盖。所有者按 `scripts/release.fingerprints.example` 的说明创建并填写名单（文件只对本人可读）。
- 验收：`python3 scripts/release_fingerprint_scan.py "$(git rev-parse HEAD)"` 的第一行是「>>> GitHub 指纹扫描：通用模式 + 本机配置指纹」；在一个临时提交里放入名单中的一项后扫描出现「FAIL … 命中」行，还原后通过。
- 依据：`scripts/release.fingerprints.example`、`scripts/release_fingerprint_scan.py`；`AGENTS.md`「每次向 GitHub 推送前必须对待推 tag/分支的全部可达对象做指纹扫描」。

## P3

### 105. 照片存储设备测试对「查询条件被采纳」的检查只看了键是否存在
- 做什么：`AndroidCameraImageStoreDeviceTest` 的查询在遍历结果前只断言 `extras` 里有 `EXTRA_HONORED_ARGS` 这个键；MediaProvider 的应答里这个键恒在，列表里缺少某个参数名（未被采纳）时也照样通过，所以这条检查证明不了「名字条件与 `MATCH_INCLUDE` 被采用」。改成读取被采纳的参数名列表（`EXTRA_HONORED_ARGS` 的值），在它不含选择条件与匹配待提交两项时失败。
- 验收：查询返回里这两项被列为已采纳，否则用例以可读的信息失败；把检查改回只看键是否存在后，一条「系统应答里参数未采纳」的夹具能让用例变红；同一文件里其它用到这个断言的查询一并修改。
- 依据：`sharednew/src/androidDeviceTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/AndroidCameraImageStoreDeviceTest.kt` 第 215–218 行；#96 第 2 轮开发任务的范围外发现（2026-12-08）。

### 97. 为 HEIF 方向用例准备四角可辨的样本
- 做什么：`generateHeifTestFixtures` 生成的样本是纯红图，旋转样本只能证明「转正了」，分不清两个相反的 90° 转向；方向断言已改为核对 EXIF 方向为「正常」，但还需要一张四角颜色互不相同的样本来核对转正后的像素位置，并覆盖 90 / 180 / 270 三种方向。
- 验收：设备测试对三种方向各核对两个角的像素颜色；把样本的方向标记改错时用例变红。
- 依据：`sharednew/build.gradle.kts` 的 `generateHeifTestFixtures`；`AndroidHeifConverterDeviceTest.kt`；第 2 批第一对的独立复审。

### 65. 核实新增振动/声音的场景与反馈强度
- 做什么：在快门、失败/完成、危险确认与开关中分项试听/试触；只涵盖 S2 中未解决的扩展，网格门控已修。统一触感入口 `LocalAlphaHaptics` 已合入，按它的 `RemoteAction` / `Tick` 逐项核实。
- 验收：同一真机、开关两态、连续点击、后台下载各验证一次；关时零触感，完成不重复通知。
- 依据：ui-v5 §7；WifiPhotoBrowser、BleShutterScreen、WifiRemoteParametersSheet、CapsuleDialog；报告 §5.3-8、§5.9.1-10、§5.9.2-7、S2b。

### 73. 核对长内容滚动、滚动条与焦点恢复
- 做什么：分开记录可聚焦列表、只读文章、带嵌套滚动的高面板；有问题处补滚动条/焦点层或改列表组件。密码遮罩与 more_settings 暂停已移出。
- 验收：2× 中英、矮窗、键盘/读屏下能到末项，弹出菜单再关闭能回到原按钮，Viewer 的滚动/拖动不争抢。
- 依据：CapsuleDialog、GlassBottomSheet、WifiPhotoViewer、WifiConnectionOverlay、SharedWelcomeScreen；cheatsheet §4；报告 §5.3-8、§5.9.1-7、S20b、§5.4-14b。

### 75. 核对设备清单时钟、未保存设备路径与缺硬件状态
- 做什么：验证分钟跳变、跨平台 SharedDeviceList 未保存设备调用及 CDM/蓝牙不可用分支，分别记录仍可达/已退休路径。
- 验收：用固定时钟验证分钟边界，真实缺硬件与权限缺失能区分；删除前找全各平台与测试调用。
- 依据：SharedDeviceList、DeviceListViewModel、CameraDeviceManager、DeviceListLayoutTest；报告 §5.1-2/11、§5.2-18。

### 76. 实测状态卡、背景降档与拨盘帧成本
- 做什么：低内存 arm64 设备分别测 20/12/0 档顶栏采样/折叠，记录多行替换、测字及小窗长文的可见性；核对 setLowRam 的真实接线。顶栏材质已与背景档位解耦，不再以档位指定材质。
- 验收：记录机型、模式、帧统计与可复现案例；必要时逐项修，不降低对比/不延迟真实状态。
- 依据：BackdropClock、BackdropPerfPolicy、DeviceHeroContent、WifiRemoteParametersSheet、WifiPhotoViewer、motion §7.4；报告 §5.2-7/14、§5.9.2-13、§6.1-16。

### 77. 验证 2× 字号下的标题回退与关于页分组
- 做什么：标题保持两行（Q4 已定：两行 / 省略在采集阶段返回溢出并走声明的回退，已随阶段 1b 落地）；两种语言、标准 / 2× 字号及窄窗实测回退是否如声明、返回目标是否正确；核对关于页隐私入口的可发现性，分组是否调整仍按数据定。
- 验收：真实溢出时落到声明的回退且无硬切，返回目标正确，隐私与许可各能独立打开；按数据决定是否改关于页布局。
- 依据：GlassTopBar、SharedDeviceList、SettingsScreen、AboutScreen、motion §10/§11；报告 §5.3-7、§5.7-2；`docs/ui-architecture-plan-2026-12.md` §6 Q4。

### 107. 待办依据里的「报告 §x.y-z」在审计报告里找不到对应条目
- 做什么：#65、#70、#71、#72、#73、#75、#76、#77 的依据里写着「报告 §5.x-y」这类小节号，`docs/audit-2026-12.md` 的问题编号是 S/T/E/A，按这些小节号在仓库里查不到。逐条对到审计报告的实际条目；确实对不上的，写明出处或删去这段引用。
- 验收：`docs/todo.md` 里每一处「报告 §」都能在 `docs/audit-2026-12.md` 里找到对应的标题或条目；`grep -n '报告 §' docs/todo.md` 逐条有结论。
- 依据：`docs/audit-2026-12.md`；`docs/todo.md` 的 #65、#70、#71、#72、#73、#75、#76、#77。
