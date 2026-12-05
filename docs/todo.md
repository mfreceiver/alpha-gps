# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-05

> 前端与动效的架构背景、逐条核查和完整转场规格表见 `docs/ui-architecture-plan-2026-12.md`（§0 为所有者决定与修订，与正文冲突时以 §0 为准）。阶段 1a、1b、2、3、4、5 与调试基建（调试包 x86_64、虚拟相机与虚拟照片库）已合入，落地状态见方案 §0.4，跨页反馈的逐组结论见方案 §0.5；剩余 #85（真机确认）。下文 `app/.../ui/` 指 `app/src/main/java/com/saschl/cameragps/ui/`，`sharednew/.../ui/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`。

## P1

### 86. B0 / F-E01：统一本机检查入口
- 做什么：新增可执行的 `scripts/check.sh`（编排自测 → `verify_ui.sh` → 六个发版离线自测 → 一次 Gradle 调用，两个测试任务各带任务选项 `--rerun`）与它的自测 `scripts/check_test.sh`；AGENTS.md 的验证命令改为引用它。
- 验收：`bash scripts/check_test.sh && scripts/check.sh` 退出 0，末行 `check: PASS`，日志含两组本次执行的测试及数量；连跑两次都真实执行。
- 依据：docs/audit-2026-12-plan.md F-E01；docs/audit-2026-12.md E1、T3、T4。

### 87. B0 / F-E02：把四类工作规则写进 AGENTS.md
- 做什么：在 AGENTS.md 增加任务前声明、修 bug、熔断、检查与决定四条可执行条文；每批结束由独立会话按提交差异复审。
- 验收：`rg -n '任务前声明|修 bug|熔断|检查与决定' AGENTS.md` 四条均可定位。
- 依据：docs/audit-2026-12-plan.md F-E02；docs/audit-2026-12.md M1、M2。

### 89. B0 / F-T07：正式应用 Kover 并保存第一份覆盖率基线
- 做什么：版本目录、根与两个子模块应用 Kover，根聚合 app 与 sharednew 的报告并排除生成的资源类；默认不设门槛。
- 验收：`./gradlew --no-daemon koverXmlReport koverHtmlReport :sharednew:testAndroidHostTest --rerun :app:testDebugUnitTest --rerun` 后报告非空且含 LocationPacketBuilder 与 LocationSenderService；基线数字记入 docs/audit-2026-12-plan.md 第 10 节。
- 依据：docs/audit-2026-12-plan.md F-T07；docs/audit-2026-12.md T3。

## P2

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

### 85. arm64 真机确认全页侧边切换、单次背景宿主与照片飞行
- 做什么：架构方案各阶段只在模拟器（软件渲染）上验证了链路，三类只能在真机确认：① 统一后的全页侧边切换（清单 ↔ 设备页、设备页 ↔ 照片传输 / 遥控、设置总览 ↔ 子页、帮助 ↔ 关于）的帧耗时、下层裁剪与观感；② 单次背景宿主之后，各脚手架页（设置、帮助、关于、日志、设备页）的卡片与顶栏岛的 Haze 取样是否正确（窗口根是唯一取样源），转场中的非模态提示是否画在之上；③ 照片网格 ↔ 预览飞行的手感（前进 280 ms、返回 200 ms）与缩略图 → 清晰预览的叠图。
- 验收：每项一段录屏加一句结论；`AlphaScene` 日志里没有预期之外的 `phase=fallback` / `phase=cancel`；发现的问题按项写入本文件；确认后删去 `docs/design/motion/README.md` §9 的对应条目。
- 依据：`docs/design/motion/README.md` §4、§6、§9、§10；`docs/ui-architecture-plan-2026-12.md` §0.1、§0.4；GlassBackground、NavigationSlide、WifiPhotoViewer。

## P3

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
