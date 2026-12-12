# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-12

> 前端与动效的架构背景、逐条核查和完整转场规格表见 `docs/ui-architecture-plan-2026-12.md`（§0 为所有者决定与修订，与正文冲突时以 §0 为准）。阶段 1a、1b、2、3、4、5 与调试基建（调试包 x86_64、虚拟相机与虚拟照片库）已合入，落地状态见方案 §0.4，跨页反馈的逐组结论见方案 §0.5；剩余 #85（真机确认）。下文 `app/.../ui/` 指 `app/src/main/java/com/saschl/cameragps/ui/`，`sharednew/.../ui/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`。

## P1

### 99. B3 / F-A07：依赖方向守卫按已批准的 D-025 收口
- 做什么：D-025 已于 2026-12-12 获所有者批准（见 `DECISIONS.md` D-025、D-030），旧解析器路线终止、`b3-b57-inflight`（`45605936`）只存档不续修。按冻结清单三步收口：① 把主代码的 `DebugOverrides.kt`（含 `DebugHooks`、`VirtualAssociation`）迁到应用根包（14 个 Kotlin 文件改导入，调试实现与反射目标不变）；② 增加「调试与生产声明包互斥」检查，并将 `:app:compileReleaseKotlin` 显式写进 `scripts/check.sh`（同时保留两组测试各自的 `--rerun`）；③ 逐项归类旧的 1,761 项自测后退役手写绑定解析，保留词法规则、单键基线与整文件改名校验，汇总 B3 已有分项证据并补齐 B3 整批签收。
- 验收：生产与调试声明包交集为零；调试加载、缺类回退、虚拟关联与照片库接缝正常；迁移后工作树与 `--git-ref HEAD` 的严格扫描通过，对**同一份含冲突包的快照**工作树与 `--git-ref` 入口都失败；回看迁移前两棵历史树（`2322d598`、`781b4d8d`）时，依赖诊断保持 58 处 / 57 键，旧布局的混包冲突单列（历史严格模式的旧绿灯由固定旧实现复现）；1,761 项旧断言按「同一语义继续 / 由布局或编译器接手 / 归档」清点且总数一致；指定反向埋错逐项变红；`scripts/check.sh` 任务图显式出现 `:app:compileReleaseKotlin` 且末行 `check: PASS`。
- 依据：`DECISIONS.md` D-025、D-030、D-031；`docs/audit-2026-12-plan.md` F-A07、第 8 节 B3（Wave 2）；`docs/audit-2026-12.md` S6；本机归档 `archive-20261209/dev/FA07-decision.md`、`review/B3-F-A07-astra.md`；分支 `b3-b57-inflight`（仅存档）。

### 101. 配对选择器结果里未受保护的蓝牙名称与地址读取（Android 12 / 12L）
- 做什么：`getAssociationResult` 在 API 33 以下分支直接读取 `BluetoothDevice.address` / `.name`（两类返回分支均只包了 `ClassCastException`），调用方在 `RESULT_OK` 回调的主线程也没有兜底。缺 `BLUETOOTH_CONNECT` 时读取会抛 `SecurityException`。参考 `AssociatedDeviceCompat.kt:198–226` 补齐权限与异常保护：名称不可读而身份有效时保留身份并给显示回退；身份也不可读时不以占位地址执行配对、删除或连接。
- 验收：覆盖 `BluetoothDevice`、`ScanResult`、空 extra 与 API 33+ 四类结果；注入「名称读取被拒」不抛异常、身份保留且有可显示回退；注入「身份不可读」不进入占位地址的配对/删除/连接；后续 bond 检查缺权限时仍明确呈现「缺权限」；去掉保护时用例变红。
- 依据：`app/src/main/java/com/saschl/cameragps/utils/DeviceAssociationUtils.kt:64–87`；`app/src/main/java/com/saschl/cameragps/ui/device/ScanForDevicesMenu.kt:106–125`；`app/src/main/java/com/saschl/cameragps/service/AssociatedDeviceCompat.kt:198–226`；#100 独立复审（2026-12-08）与 2026-12-12 整体审阅。

### 102. 移除与重复关联清理流程里系统关联管理器的拒绝没有保护
- 做什么：`CameraDeviceManager.disassociateDevice` 与 `ScanForDevicesMenu` 处理重复关联的分支均直接调用 `DeviceAssociationUtils.disassociate(...)`（内部先停 presence 观察，再 `manager.disassociate`），缺少平台拒绝保护。保护两处调用并核对拒绝后的状态一致性，避免出现「Wi-Fi 已关、presence 已停、关联仍在，却继续误删数据库或退休新关联」以及「恢复 presence 时未核对权限、关联身份和当前启用意图就无条件重开」的问题。
- 验收：覆盖 5 类场景——停止观察被拒、解除关联被拒、同地址关联已被替换、重复关联清理被拒、正常成功；平台拒绝时不崩溃、不误删库或不退休新关联、界面给一个可操作结果、再次移除可完成；成功路径不变；去掉保护时用例变红。
- 依据：`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:429–470`；`app/src/main/java/com/saschl/cameragps/utils/DeviceAssociationUtils.kt:26–46`；`app/src/main/java/com/saschl/cameragps/ui/device/ScanForDevicesMenu.kt:114`；#100 独立复审（2026-12-08）与 2026-12-12 整体审阅。

## P2

### 103. 照片传输拷贝/`prepare()` 阶段的取消与 `IOException` 重叠时的归类
- 做什么：`SonyImageTransfer` 的拷贝循环与 `output.prepare()` 在取消与 `IOException` 重叠时可能把结果归为存储失败（普通路径 `Failed/Storage`，转换路径 `ConversionFailed`）而非取消。先用确定性可控写入复现并补保护，同时检查 `WifiRemoteController` 最终状态不会提前发布错误态，且已提交文件后才收到取消时仍保留已保存结果。
- 验收：4 组对照全部通过——① 写入中取消后抛 I/O 异常 → 归取消且清理待提交行、控制器不发错误态；② `prepare()` 中取消后抛 I/O 异常 → 同上；③ 纯 I/O 故障保留对应格式原有的 `Failed/Storage` 或 `ConversionFailed` 分类与重试入口；④ 已提交文件后收到取消仍保留已保存结果；反向：去掉保护时重叠用例变红。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:358–425`；`sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/AndroidCameraJpegDestination.kt:23–59`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/WifiRemoteController.kt:1493–1529`；#96 独立复审第 1 轮建议项与 2026-12-12 整体审阅。

### 105. 照片存储设备测试改为行为验收并收紧清理所有权边界
- 做什么：`AndroidCameraImageStoreDeviceTest` 当前只断言 `extras` 含 `EXTRA_HONORED_ARGS` 键（API 35 实测该键对应列表为空，见 `GalleryRowsOfThisTest.kt:121–128`，不可硬要求列表中列出参数名）；且测试把查询返回的 URI 直接纳入清理范围，若筛选失效存在扩大删除范围的风险。改为验证可观察行为与清理所有权（复用 `GalleryRowsOfThisTest` 的既有所有权保护，兼容系统自动重命名），只改这套存储测试、不重开 HEIF 取消测试框架。
- 验收：验证查询确实发出名称条件与 `MATCH_INCLUDE`；本次创建的待提交正对照可见；注入「返回无关名称/目录或非本例行」的替身/反例时拒收结果且不把无关行纳入清理；清理只删除已证明属于本例的行并保留独立对照；同一文件其余同类查询一并修正。
- 依据：`sharednew/src/androidDeviceTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/AndroidCameraImageStoreDeviceTest.kt:53–59`、`:196–224`；`GalleryRowsOfThisTest.kt:121–128`；#96 第 2 轮范围外发现与 2026-12-12 整体审阅纠偏。

### 70. 真机验证连接阶段的可退出性、重试和失败卡操作
- 做什么：主机与模拟器测试及复审已于 2026-12-10 闭合（`f3d1c3c0`、`cb28163e`、`03d8dd22`；astra 复审 PASS、0 发现；`scripts/check.sh` 在 `03d8dd22` 上 PASS）。不再重做主机测试，仅剩真机层③：真实相机连接中的权限弹窗 `ON_STOP` 行为、卡外触摸穿透与失败/不支持卡切换操作，并入 `SMOKE_TESTS.md` 五场景剧本的场景 ② / ④（顺带覆盖 B4 自动入网复核）。
- 验收：真机按场景 ② / ④ 记录权限弹窗、取消/Back、卡外触摸、失败重试与卡高/热区现象；无复现项留证关闭，发现真实缺陷另开小项修复。
- 依据：`WifiConnectionOverlay`、`WifiRemoteScreen`、`WifiRemoteController.closeAndJoin`、`WifiEntry`、`docs/wifi-architecture.md`；`docs/ui-review-2026-12-m4.md` §5.4 第 5、6、13、14、15 行（第 341–351 行，含失败/不支持视觉与布局细节）。

### 72. 真机验证配对等待与交接失败的真实归属
- 做什么：R2/R3 主机测试与复审已闭合（`PairingAttemptTest`、`PairingHandoffEndToEndTest`，含 `bbb06c23` 旧 handoff 撤不回新配对行）。不再重做主机测试，仅剩真机层③：真实 60 s 重读、late bond、离页/新关联与真实 handoff，并入 `SMOKE_TESTS.md` 五场景剧本的场景 ①（真机 3），同时作为后续 F-A09 配对迁移的回归基线。
- 验收：真机记录首次正常建联及受控等待/重读/重试结果；任一失败只显示一个可操作结果，重试不重复启用、写库或观察 presence。
- 依据：`PairingAttempt`、`PairingManager`、`CameraDeviceManager`、`PairingAttemptTest`、`PairingHandoffEndToEndTest`；`docs/ui-review-2026-12-m4.md` §5.2 第 20 行（第 317 行）、§5.10 第 8、9 行（第 453–454 行）。

### 71. 真机验证遥控读屏/快门/EV 与照片详情手势回归
- 做什么：照片详情抽屉重组、还焦与重开已由 `ViewerDetailsDrawerComposeTest` 覆盖；当前抽屉为阈值触发关闭（`WifiPhotoViewer.kt:1361`），未做连续跟手位移。本项聚焦 P2 真机回归（并入 `SMOKE_TESTS.md` 场景 ② / ③）：抽屉拖拽/取消/重开不误退 viewer、缩放不冲突、读屏文件名重复与单项识别、快门长按不可重拍、拨盘关闭还焦、各机型 EV 原始/格式化值；抽屉是否改为连续跟手位移属体验选择（P3 评估，不作本次必改）。标准取景栏与电量只作现行基线。
- 验收：真机记录场景 ② / ③ 实测现象与 EV 原始/显示值；读屏单项可识别、按住快门不重拍、EV 单位不误裁；仅对复现缺陷改动。
- 依据：`WifiPhotoViewer`、`GlassShutterButton`、`WifiRemoteControlScreen`、`WifiRemoteParametersSheet`、`ViewerDetailsDrawerComposeTest`；`docs/ui-review-2026-12-m4.md` §5.9.1 第 2 行（抽屉手势）、第 9 行（文件名与胶片条朗读，第 411、418 行），§5.9.2 第 8、9、12 行（第 433–437 行）。

### 85. arm64 真机确认全页侧边切换、单次背景宿主与照片飞行
- 做什么：架构方案各阶段只在模拟器（软件渲染）上验证了链路，在 arm64 真机合并场景 ② / ③（连同 #76 帧成本、#77 大字号与关于页）一次确认三类表现：① 统一后的全页侧边切换（清单 ↔ 设备页、设备页 ↔ 照片传输 / 遥控、设置总览 ↔ 子页、帮助 ↔ 关于）的帧耗时、下层裁剪与观感；② 窗口根单次背景宿主后各脚手架页卡片与顶栏岛的 Haze 取样，以及转场中的非模态提示层级；③ 照片网格 ↔ 预览飞行的手感（前进 280 ms、返回 200 ms）与缩略图 → 清晰预览叠图。
- 验收：每项一段短录屏加一句结论；`AlphaScene` 日志无预期之外的 `phase=fallback` / `phase=cancel`；发现的问题按项记录；确认后删去 `docs/design/motion/README.md` §9 对应条目。
- 依据：`docs/design/motion/README.md` §4、§6、§9、§10；`docs/ui-architecture-plan-2026-12.md` §0.1、§0.4；`MainActivity.kt:101–110`、`GlassBackground`、`NavigationSlide`、`WifiPhotoViewer`。

### 104. arm64 真机确认蓝牙权限运行时撤回后的进程内保护
- 做什么：#100 的三处保护（连接优先级、握手完成、连接回调）已在主机测试验证（`707c7291`），模拟器走虚拟相机且撤权常直接杀进程。在真机场景 ⑤ 连接真实相机（或已配对设备）并传输，去系统设置关闭再开启「附近的设备」权限，核对进程内断开、退休与手动重连（不重开 #100）。
- 验收：撤权当刻无 `FATAL EXCEPTION`（若系统直接结束进程，照实记为系统行为并附 logcat，进程内保护另记待验）；重新授权后从设备页能重连并恢复传输；运行日志记录一次断开原因，无重复退休或残留前台服务。
- 依据：`AndroidBleTransport.kt`（`relaxConnection`、`onConnectionStateChange`）、`LocationSenderService.kt:308–317`、`AndroidBleTransportPermissionRevokedTest`；#100 独立复审（2026-12-08）。

### 108. B2 / F-T08：真实相机最小协议片段采集与本机 ARW 样本
- 做什么：授权已由 `DECISIONS.md` D-011 明确（脱敏最小协议片段可入库，ARW 原始照片仅存本机、不入库）。拆成两项交付、互不阻塞且不阻塞 B3–B5：① 在后续真机联机时择机录制并脱敏最小蓝牙/Wi-Fi 协议片段，补可独立重放的主机测试；② 所有者提供一张真实相机 ARW 样本存本机后，补本机 ARW 预览回归验证。
- 验收：入库的协议片段逐个带来源与脱敏说明且主机测试可独立重放；ARW 样本不入库、仅本机验证；未到位前在 B2 签收记录里保持「待验」。
- 依据：`DECISIONS.md` D-011、D-030；`docs/audit-2026-12-plan.md` 5.1 第 4–5 项、5.4、F-T08、第 8 节 B2；`docs/audit-2026-12.md` T6、T11。

## P3

### 97. 为 HEIF 方向用例准备四角可辨的样本
- 做什么：`generateHeifTestFixtures` 生成的样本目前只是包装纯红图，旋转样本只能证明转正尺寸，分不清正反 90° 转向。准备一张四角颜色互不相同的确定性样本，覆盖 90° / 180° / 270° 三种方向并核对转正后的像素位置（在原生解码库升级 #112 前可提高优先级）。
- 验收：设备测试对 90° / 180° / 270° 三种方向各核对至少两个角的像素颜色；把样本的方向标记改错时用例变红。
- 依据：`sharednew/build.gradle.kts`（第 206–224 行）的 `generateHeifTestFixtures`；`AndroidHeifConverterDeviceTest.kt:100–119`；第 2 批第一对独立复审。

### 110. 限范围修正 #96 第 4 轮复审点名的两处诊断测试构造问题
- 做什么：按 `DECISIONS.md` D-028 与 D-030，#96 保持关闭、不重开第 11 轮、不动解码器与无计数取消观测；仅一次性修正 `AndroidHeifConverterDeviceTest` 分层诊断用例里的两处构造缺陷：① `toldUnder()` 按 `"; "` 拆行会截断真实异常中的 `"; job=..."` 后缀；② 带请求时差的 3 组构造尝试配了 `Policy.NEVER` 空观察记录，同时输出了请求时差与 `the watcher did not call cancel()` 的矛盾文本。
- 验收：带 `"; job=..."` 分号的完整输出用例通过，截去任一层 job 或交换两层结局时变红；正、零、负三种时差用同一条有决断的观察记录核对首尾，注入「未调用」须变红，无请求对照保持通过；仅改该诊断用例，最多一次针对性复核。
- 依据：`sharednew/src/androidDeviceTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/AndroidHeifConverterDeviceTest.kt:488–629`；`DECISIONS.md` D-028、D-030；`docs/audit-2026-12-plan.md` 第 8 节 #96 第 4 轮复审第 1、2 项。

### 111. 补 `ae28a781` 提交说明去署名钩子提交的限范围独立复审
- 做什么：`ae28a781`（入库 `scripts/git-hooks/commit-msg`、自测 `scripts/git_hooks_test.sh`、`scripts/check.sh` 登记与 D-029）在发版当日由集成者落地，尚未经过独立复审。按 D-031 交由 `gpt-6.2-sol` 做一次限定范围的独立复审（`README.md` 新检出启用说明已于 Wave 0 补齐），并把结果记入 `docs/audit-2026-12-plan.md` 第 8 节。
- 验收：复审覆盖提交差异、钩子权限与启用校验、真实提交说明与剪刀线处理、自测与统一入口登记；不扩大为通用提交内容分析器；复审结论记入方案第 8 节。
- 依据：提交 `ae28a781`；`scripts/git-hooks/commit-msg`、`scripts/git_hooks_test.sh`；`DECISIONS.md` D-029、D-030、D-031；`docs/audit-2026-12-plan.md` 第 8 节发版收尾记录。

### 112. 原生照片解码库（`libheif` / `libde265`）升级独立项
- 做什么：按 `docs/dependency-review.md` §5 与 §7 先复核最新候选版本与公告（此前盘点建议 `libheif` 升至 v1.23.7 消除 5 条可达的资源耗尽类公告，`libde265` 等含 GHSA-gcwv-rhgp-4mpm 修复的新 tag），待 arm64 手机与实拍照片样本就绪后再实施 gitlink 升级并完成真机签收，不与 B3–B5 清理/收拢混做。
- 验收：`./gradlew :app:assembleDebug`、`scripts/check.sh`、`scripts/release_assert_apk.sh` 通过；公告复核确认目标公告变为已含且无新可达漏洞；#97 方向测试通过；arm64 真机完成 HEIF 浏览/下载/转码对比、ARW 回归与异常样本不崩溃验证。
- 依据：`docs/dependency-review.md` §5、§7；`DECISIONS.md` D-030。

### 75. 核对设备清单时钟、未保存设备路径与缺硬件状态
- 做什么：拆成两部分：① 纯代码核查（可并入 Wave 1 / B4）：`SharedDeviceList.kt:367` 的 30 s 分钟时钟边界与精确唤醒，`AssociatedDevicesList.kt:75–97` 恒传 `isSaved = true` 后 `SharedDeviceList` 未保存分支是否仍有其他平台或测试调用；② 缺硬件分支（`CameraDeviceManager.kt:291` 的 CDM/蓝牙不可用）优先用可控系统替身在主机/模拟器验证，真机场景 ① 顺带观察。
- 验收：用固定时钟验证分钟跳变边界；删改任何未保存路径前找全各平台与测试调用；缺硬件与权限缺失可清晰区分。
- 依据：`SharedDeviceList.kt:367`、`AssociatedDevicesList.kt:75–97`、`DeviceListViewModel`、`CameraDeviceManager.kt:291`、`DeviceListLayoutTest`；`docs/ui-review-2026-12-m4.md` §5.1 第 2、11 行（第 278、287 行）、§5.2 第 18 行（第 315 行）。

### 65. 核实触感门控与新增振动/声音场景
- 做什么：统一触感入口 `LocalAlphaHaptics` 已合入（`059060b9`，`MainActivity.kt:461` 映射，`AlphaHapticsTest` 覆盖门控）。先在真机场景 ③ / ④ 核实既有门控（关时零触感、连续点击与后台下载完成不重复通知）；快门按下、失败/完成、危险确认与设置开关是否新增振动/声音只作试触/试听观察记录，按个人体感决定是否改动。
- 验收：同一真机核对开关两态、连续点击与后台下载完成；关时零触感，完成不重复通知。
- 依据：`docs/design/ui-v5/README.md` §11（第 247 行）；`MainActivity.kt:461`、`AlphaHapticsTest`、`WifiPhotoBrowser`、`BleShutterScreen`、`WifiRemoteParametersSheet`、`CapsuleDialog`；`docs/ui-review-2026-12-m4.md` S2（触感扩展部分，第 73 行）、§5.3 第 8 行（第 331 行）、§5.9.1 第 10 行（第 419 行）、§5.9.2 第 7 行（第 432 行）。

### 73. 核对长内容滚动、滚动条与焦点恢复
- 做什么：先在模拟器/自动 2 跑 2× 中英文、矮窗与焦点恢复矩阵，再在真机场景 ② / ③ 抽查。分开核对可聚焦列表、只读文章与带嵌套滚动的高面板（`CapsuleDialog.kt:321` 已有焦点层，不盲目批量替换 `verticalScroll` 以免引入滚动争抢回归），仅对复现问题处补滚动条/焦点层。
- 验收：2× 中英、矮窗、键盘/读屏下能到末项，弹出菜单关闭回到原按钮，Viewer 滚动与拖动不争抢。
- 依据：`CapsuleDialog.kt:321`、`GlassBottomSheet`、`WifiPhotoViewer`、`WifiConnectionOverlay`、`SharedWelcomeScreen`；`docs/ui-components-cheatsheet.md` §4；`docs/ui-review-2026-12-m4.md` S20（无滚动条 `verticalScroll` 部分，第 257 行）、§5.3 第 8 行（第 331 行）、§5.4 第 14 行（卡内滚动，第 350 行）、§5.9.1 第 7 行（第 416 行）。

### 76. 实测状态卡、背景降档与拨盘帧成本
- 做什么：低内存标志已在 `AppServices.kt:74–78` 读取并传入 `BackdropFrameMetrics.kt:59`（原 `setLowRam` 接线要求已过期，不再重复接线）。并入 #85 真机场景 ③，按设备档位实测背景降档（普通设备 20 → 12 → 0，低内存设备 12 → 0）下的顶栏采样/折叠、状态卡多行替换、拨盘测字与小窗长文可见性。
- 验收：记录机型、档位、帧统计与可复现案例；必要时逐项修，不降低对比度、不延迟真实状态。
- 依据：`AppServices.kt:74–78`、`BackdropFrameMetrics.kt:59`、`BackdropClock`、`BackdropPerfPolicy`、`DeviceHeroContent`、`WifiRemoteParametersSheet`、`WifiPhotoViewer`、`docs/design/motion/README.md` §7.4；`docs/ui-review-2026-12-m4.md` §5.2 第 7、14 行（第 304、311 行）、§5.9.2 第 13 行（第 438 行）、§6.1 第 16 项（第 484 行）。

### 77. 验证 2× 字号下的两行标题、侧滑返回与关于页分组
- 做什么：整页标题飞行已于 `034a2c78` 改为全页侧滑（`AppTransitions.kt:11–29`），两行省略已由 `AdaptiveLayoutTest.kt:145` 覆盖，不再验证已退休的标题飞行回退。并入 #85 真机场景 ③：核对双语、标准 / 2× 字号及窄窗下的两行标题可读性与侧滑返回目标，以及关于页隐私与许可入口的可发现性（是否合并分组按实际观感决定）。
- 验收：双语 2× 字号与窄窗标题可读无硬切、返回目标正确，隐私与许可均可独立打开。
- 依据：`GlassTopBar`、`SharedDeviceList`、`SettingsScreen`、`AboutScreen`、`AppTransitions.kt:11–29`、`AdaptiveLayoutTest.kt:145`；`docs/ui-review-2026-12-m4.md` §5.3 第 7 行（第 330 行）、§5.7 第 2 行（第 381 行）；`docs/ui-architecture-plan-2026-12.md` §6 Q4。
