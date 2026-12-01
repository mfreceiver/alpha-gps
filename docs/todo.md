# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-01（基线 v0.7.0，versionCode 见 gradle.properties）

## P2

### 补测：审计修复缺专项断言的 6 项（v0.7.0 审阅 R05）
- 做什么：为 v0.7.0 修复中缺专项断言的项补 JVM 用例：UX08 未知总量进度文案（不显示 0%）；UX11 单占位播报语义；UX06 胶片条相邻触区 ≥48dp（Compose 几何断言）；Perf09 外层玻璃取样源开关（照片网格不作为取样源时不进入 backdrop）；Perf03 拖选热路径不整日重建（重组计数）；Perf04 下载计划重算受 attempted/failed 过滤。
- 验收：每条用例对未守卫的行为改动能先红后绿；全量验证与 `scripts/ui_style_guard.sh` 不回归。
- 依据：v0.7.0 发版前审阅 R05（`review-v0.7.0.md`）；对应实现位置 `WifiPhotoBrowser.kt`、`WifiPhotoViewer.kt`、`WifiRemoteScreen.kt`、`GlassBackground.kt`、`WifiRemoteController.kt`。

### 发版流程：GitHub 推送前的指纹扫描仍靠人工
- 做什么：把 AGENTS.md 要求的「推送前对待推 tag/分支全部可达对象做指纹扫描」落进发版脚本（在 `publish_github` 的推送前一步）：扫描私有主机名与端口、主发布仓库的产品名、私有邮箱、`/home/<user>/` 绝对路径，非空 fail-closed；排除 `scripts/*_test.sh` 里的 `/home/user`、`$SB/home` 等沙箱占位路径和 AGENTS.md 自身列举该规则的文字。
- 验收：沙箱用例证明含指纹的对象会被拦下、干净对象可继续；`scripts/*_test.sh` 全过；真实发布不受影响。
- 依据：AGENTS.md「构建与发版要点」；`scripts/release_build.sh` 的 `publish_github` 目前只有远端 URL 校验（`rl_gh_verify_remote`），无指纹扫描；v0.6.4 发布时是人工事后扫描（新提交 diff 无命中）。

### 25. 日志页 snackbar 遮挡日志面板底部（contentPadding 修复）
- 做什么：日志页 `GlassSnackbarHost` 作为页内叠层浮在底部，会盖住日志面板最后约 70dp：给日志列表加底部 contentPadding（或提示出现时留出空间），并加 Compose 几何用例守住（提示出现期间最后一行日志仍可见/可滚动到）。
- 验收：用例先红后绿；复制/清空提示不再永久遮住最后几行日志；运行日志页其它行为不回归。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/logs/SharedLogViewerScreen.kt:116`（`GlassSnackbarHost(snackbar)`）。

### 26. 预览页下载按钮在竖屏不是真毛玻璃
- 做什么：竖屏下载按钮位于胶片条下方的纯黑背景上，背后没有可模糊内容，所以呈现为深色着色胶囊而非毛玻璃。让按钮浮在照片区域之上（布局改动：下载区叠在照片底部，照片需为 `hazeSource`），并核对与信息条/抽屉手势区的关系。
- 验收：竖屏下载按钮取样到照片并呈现玻璃；对比度仍过 `PaletteContrastTest`；翻页/下载状态不受影响；B/C 窗口不回归。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiPhotoViewer.kt` 竖屏下载行（`ViewerDownloadArea`，约 :456、:921）；预览根背景 `:372`。

### 27. 页内弹层焦点：Compose 升级回归门禁与缺口收尾
- 做什么：组件级焦点已实现（`GlassOverlayFocus.kt`）：Popover/Menu/`CapsuleDialog`/`GlassBottomSheet` 打开时焦点移入面板容器；**多层模态叠层仅最顶层可获焦**——底页与被上层模态盖住的下层弹层共用同一层门控（焦点组拒绝进入 + 读屏隐藏，`overlayLayerGate`/`layerCovered`）；关闭**逐层恢复**（`OverlayFocusMemory` 栈）：关上层回下层的锚点/打开前**焦点路径**的末端（经叠层系统自有的各焦点层逐级保存：面板、对话框/底部面板内容、`ScrollbarLazyColumn`，即 `overlayFocusLevel`）/面板容器，关最后一层回 `glassAnchor` 或打开前底页焦点项，菜单→对话框同帧替换时对话框接管菜单的返回目标，乱序关闭（先关下层）时上层接管下层的返回目标；叠层 entry 带生命周期（`register`/`unregister`、`isLive`），已关闭 entry 的迟到面板 effect 不入栈、不请求焦点，settle 时剪掉无对应 close 的孤儿层；`GlassPopover`/`GlassMenu` 可传 `paneTitle`。JVM 上已真跑（Robolectric，`sharednew/src/androidHostTest/.../glass/OverlayFocusComposeTest.kt`）：对话框上再开无锚点对话框后回原按钮/同级按钮不混淆/对话框滚动内容内条目、下层 `GlassBottomSheet` 滚动区内叶子与下层 `GlassPopover` 内叶子（上层无锚点对话框关闭后回到该叶子）、页面列表行、菜单/Popover 回锚点、触屏关闭后不会强制聚焦 opener（Robolectric 里 always-focusable 的 page box 会获初始焦点，用例只断言 opener 未获焦；全局焦点框/IME/TalkBack 待设备验证）、注册后面板 effect 前即关闭不留栈帧不抢焦点；这些用例同时读真实 `OverlayFocusMemory.lastReturn`（只读观测，生产不读取）断言返回结果种类：下层原叶子恢复=Saved、锚点=Anchor、调用方自建焦点组降级=Container；时序模型见 `OverlayHostLifecycleTest`（用 FakeTarget，不执行真实恢复闭包）。剩余（代码侧）：①**升级回归门禁**：给 `tryFocus` 的异常文案 matcher 加守卫用例——制造焦点目标在调用前已移出组合的路径，断言仍走优雅降级而非崩溃；Compose 升级致文案变化时该用例应转红提示改 matcher（见下方门禁要求）。②已知剩余缺口（调用方自建焦点组只恢复到叠层自有焦点层）评估是否给相关容器加 `overlayFocusLevel()` 覆盖，不需要则记录保持。真机验证项（androidTest 实跑、键盘/TalkBack 逐层实测、首条目聚焦、Tab 循环、Snackbar 叠层可达性）已移出待办。
- 已知剩余缺口（接受，待评估）：焦点项位于**调用方自建的焦点组**之下（对话框内容里调用方自己的 `verticalScroll`/`LazyColumn`、页面上非 `ScrollbarLazyColumn` 的滚动容器）时，只能恢复到最近一级叠层自有焦点层（对话框则落到面板容器，返回结果如实报 Container，不冒充 Saved：落点（面板容器）与不落到错误条目由真实 Compose 用例 `OverlayFocusComposeTest.anItemBelowAFocusGroupTheOverlayDoesNotOwnFallsBackToTheLowerPanelNotAWrongItem` 覆盖，结果种类 Container 由同用例对真实节点恢复闭包返回值的断言覆盖）；如需覆盖，给那些容器加 `overlayFocusLevel()`，或等 Compose 的 `isFocusRestorationEnabled` 转正。
- **下次 Compose 升级前必须处理或加升级回归门禁**：`tryFocus` 仍按异常文案（`DETACHED_FOCUS_TARGET`："called on an unattached node"/"FocusRequester is not initialized"）识别"焦点目标已 detach"作为第二道防线；第一道是 `OverlayFocusNode` 的 `isAttached` 与 `OverlayFocusHandle` 的绑定（调用前排除已退出目标）。升级时核对这两条文案是否仍存在，或改为纯生命周期判定后删除 matcher；不得退回整体 catch `IllegalStateException`。同时复核 `saveFocusedChild`/`restoreFocusedChild` 语义（1.12.1 只存直接孩子）与 `OverlayFocusComposeTest` 全部通过。
- 现状说明：无 `GlassBackground` 时 `CapsuleDialog` 走平台 `Dialog` 回退，新焦点逻辑**不作用于回退路径**（无叠层 entry → 面板不加 focusable、不请求焦点、不经焦点记忆），保持 0.2.1 行为，焦点由窗口管理（`GlassOverlayFocusTest.dialogWithoutGlassBackgroundKeepsTheWindowFallbackFocus` 待真机跑）。
- 验收：门禁用例落地且在文案失配时可红；②有结论（覆盖或记录保持）；不引入系统窗口；`OverlayFocusMemoryTest`、`OverlayHostLifecycleTest`、`OverlayFocusComposeTest` 仍通过。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/glass/GlassOverlayFocus.kt`（焦点路径、`OverlayFocusNode`/`OverlayFocusHandle`）、`GlassOverlayHost.kt`（层门控、entry 生命周期、栈式返回）、`GlassBackground.kt`（底页门控 + settle）、`GlassPopover.kt`；基线行为为叠加的 `PopupProperties(focusable = true)` / `Dialog` 窗口。

## P3

### 31. 顶栏玻璃目前不真正“穿过内容”
- 做什么：`GlassTopBar` 的玻璃取样源是页面背景，内容按 Scaffold padding 排在栏下方，滚动内容并不从栏后穿过（`docs/glass-material-notes.md` §5.1 的结构改动未做）。让内容铺满全屏、栏悬浮其上（内容加顶部 contentPadding，栏取样到滚动内容），各页（`GlassPageScaffold`、设备页、Wi-Fi 屏）核对首屏位置与滚动。
- 验收：滚动时内容从顶栏后穿过并被模糊；首屏内容不被栏遮住；各页对话框/叠层宿主行为不回归。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/glass/GlassTopBar.kt:55`、`GlassPageScaffold`；`docs/glass-material-notes.md` §5.1。

### 21. 非自动连接路径未经 phone preflight（说明，非回归）
- 做什么：手机 Wi-Fi/定位前置检查（`WifiAutomaticConnector.phonePreconditions`）只在 `connectAutomatically` 走；`connect(identifier, host)`（`AndroidWifiRemoteScreen` 的 `connect(host)` 分支）不经它——面向已入网的相机，仍会先 claim BLE 再因无 Wi-Fi 失败（JoinCameraWifi 等）。让 `connect(host)` 与自动路径一致地走受管 preflight：前置不满足时在 claim 前失败并给出明确失败码，配测试。（`prepareManualConnection` 生产不可达——工厂未配置 `manualSetupConnector`，保持现状。）
- 验收：`connect(host)` 前置不满足时在 claim 前失败、失败码与自动路径一致，有用例守住；自动连接路径行为不回归。
- 依据：sol 对 0c9b324..ef196de 的复审 P2-02；`WifiRemoteController.kt` `connect`/`prepareManualConnection`。

### 6. 补测：队列 Closed → download 报 Protocol
- 做什么：在 `SonyImageTransferTest.kt` 增加用例：openBrowser 后 `queue.close()`，再 `download`，断言 `failureReason == Protocol`。
- 验收：用例通过；去掉 `ensureResponded` 对 Closed 的映射时该用例必须失败。
- 依据：sol 对 a4f756f 的复核（实现分支直接，仅覆盖缺口）；`PtpIpCommandQueueTest.kt:57-67` 现只验证 Closed 解挂。

### 22. 复审遗留的测试强度与展示边界（0.2.1 复审 P3，不阻断）
- 前置检查"晚返回"测试：现有测试用可取消的 `CompletableDeferred.await()`，取消后旧检查已退出，没有制造"忽略取消后仍返回"的非协作检查；建议补一个先取消、再放行旧结果、断言零 claim/open 并可重连的用例。
- 诊断取消测试只覆盖 disconnect；建议补"同一 Ready 会话内换日/刷新后，排队扫描不再执行"的断言。
- JPG-only 下"无 JPG 且 RAW/HEIF 原件全部超限"的照片：格子仍显示原件大小+无 JPG 警示（NoJpeg），预览页回退原件计划为空显示"超限"并禁用下载；不会误下载也不误报已保存，属 JPG-only 批量与手动 Original 动作的语义区别，待决定是否对齐提示。

### 54. 选择模式悬浮栏格式 chip（仅固定格式用户）
- 做什么：评估为偏好设置非“每次询问”的用户，在网格多选底部悬浮下载栏提供临时格式覆盖 chip（不改全局设置）。
- 验收：明确是否需要（鉴于默认已为“每次询问”）；若实施，需保持悬浮栏窄屏不换行/不截断。
- 依据：`WifiPhotoBrowser.kt`、`WifiFormatPolicy.kt`。
