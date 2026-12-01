# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-01（基线 v0.7.0，versionCode 见 gradle.properties）

## P1

### 真机冒烟：v0.7.0（36 项审计修复 + 审阅 R01–R06）
- 做什么：装 v0.7.0（versionCode 26），小米与一台旧机各过一遍：①纯 GPS 连接回归（R01 按步骤 auth 重试、R04 定位器逐个回退）：设备页点「连接」到就绪、位置写入照常，每次握手仍恰一条 `Handshake summary`；反复连断几次制造 AuthError（如 DD01+DD21 相机），握手应继续推进、不永久停在「连接中」（复现不了记「未复现」）。②照片传输回归（R03 会话退休、R06 mkdirs）：相册→日期→网格→预览→单张/批量下载各一次；HEIF 机型转换下载后重进不重复转换，`adb shell ls files/camera-jpeg-conversion` 无孤儿临时文件。③UX 批观感：日期网格滚动后返回位置保持；忙时格子反馈一致；预览页 Snackbar 时长跟随系统无障碍时长；胶片条相邻项不再贴边；危险按钮 200% 字体不省略；双击放大/复位动画连续。④R04 的 FUSED 不可用机型多数无法制造，复现不了记「未复现」。
- 验收：逐项无异常；摘要行数与字段照旧（每尝试至多一条）；观感不满意项回到对应审计条目处理。
- 依据：v0.7.0 已发（ee8021c..8b69895，双源资产 sha256 对账一致）；修复为 549e8cc 等审阅修复与三批 36 项（逻辑与回归已由 `CameraLocationLinkingTest.pendingConfigReadRetrySurvivesLaterSubscriptionAuthError`、`PlatformLocationSourceTest`、各批 JVM 用例覆盖，观感与真实链路需真机）。

### 真机核对：v0.6.5 首次配对交接与设备页恢复配对
- 做什么：装含 v0.6.5 第 1–3 项的版本，在小米与一台 API <37 手机上各做四组，记录实际系统版本、相机型号和固件。① **首次配对**：系统选择器返回新关联 → 应用内确认 → 系统配对 → 详情 → 发现 → 握手，连接由 presence 驱动（成功出口不直接启动前台服务，出现慢时手点「连接」应可连）；另测先在系统设置中配好再添加，应不弹确认、只交接一次，已有记录的名字与设置不被覆盖；在列表取消配对后再从同一相机的页面点「连接」完成配对。运行日志（INFO 默认可见）每个请求有 `Pairing attempt #N …` 终态行：成功 `ended: bonded (…)`、系统拒绝 `wait ended: failed (bond-none)`、60 秒到期 `wait ended: incomplete (deadline)`、用户取消 `ended: cancelled (user)`；新关联交接另有一行 `Pairing handoff of a new association ended: …`：`Observing` 为正常，`Skipped` / `AssociationChanged` / `ObservationFailed` 时对话框提示「已配对但未自动连接，请在相机页点连接」，`AppDisabled` 按完成处理；设备页「连接」触发的配对成功后是 `Pairing handoff of a Connect request ended: reconnected`。② **蓝牙关、授权撤销、拒绝、取消、无广播**：配对中关闭蓝牙再打开（从设置页返回、下拉快捷开关两种方式各一次）、撤销附近设备权限、系统窗口拒绝或取消、相机不广播——都应能退出并在同一关联重试，无假成功；制造本地 60 秒先到期、系统随后才完成的情况，点「重试」应读到真实状态并只完成一次。③ **bond 消失、相机离线**：在系统蓝牙设置里忘记相机 → 页面出现 `ble_failure_bond_lost` 提示 → 相机进入配对模式 → 点「连接」→ 确认 → 完成后自动连接、无需二次点击；取消配对、返回列表、移除相机后均不恢复 `deviceEnabled`，已有手动断开状态在主动点「连接」前持续有效；相机不在范围时点「连接」再「取消」，随后开机靠近，确认没有残余 GATT 或自动连接（#11）。④ **生命周期**：确认或等待中按 Home、锁屏、切应用再返回，旋转屏幕，单相机自动进详情——进行中的请求不被吞掉（旋转后等待继续，已确认的连接意图仍生效）；划卡/根页 Back 不触发任何新的 BLE/GATT/FGS 关闭回调，Wi-Fi 后台语义不变；照片传输按钮、自动重连、服务回调都不弹配对窗。⑤ **记录与关联身份（审阅修订后）**：首次配对中取消后，相机仍在列表里（取关联名、显示「未连接」并标「尚未配对」）；退后台再返回、划卡后重开、单相机自动进详情，均不自动连接、不出现 `ble_failure_bond_lost`（原行为是会建启用记录并在恢复时报 BondLost）；在该相机页重命名、打开「保持活跃」后仍不自动连接，只有点「连接」才建启用记录并连接。同地址关联被替换（相机被移除后又经「添加相机」重新关联，而旧请求仍在等待）后旧请求失效：日志为 `Pairing handoff of a new association ended: AssociationChanged` 或 `Pairing handoff of a Connect request ended: association changed`，不建记录、不连接，提示点「连接」。撤销附近设备权限后返回：列表与设备页不崩溃，配对提示为权限缺失（`wait ended: blocked (PermissionMissing)`），重新授权后可在同一关联继续。配对接收器注册失败（通常无法真机制造，复现不了就记「未复现」）时，请求进入可重试的「配对失败」（日志 `Pairing attempt #N wait ended: failed (no-listener)`），期间不读 bond、不发起配对，点「重试」先重新注册监听。设备页（状态卡与 Ⓘ 弹窗）和列表 ⓘ 弹窗点「连接」触发的配对成功后，配对弹层自动收起并直接开始连接（不再出现「配对完成」+「完成」）；从 ⓘ 弹窗发起时配对弹层叠在弹窗之上，收起后回到弹窗显示「取消」（连接中），旋转后仍在。断开连接后从 ⓘ 弹窗点「连接」同样走该闸。照片传输入口对无记录或已手动静默（`deviceEnabled=false`）的相机只显示「请先点『连接』开启这台相机」，不建启用记录、不注册 presence、不启动服务；点「连接」后才连接。首次配对写入占位记录期间同地址关联被替换时，占位记录保持停用，旧交接结束后该相机没有新增自动连接资格（恢复、presence 与自动重连都不连它），只有用户点「连接」才建启用记录。撤销附近设备权限后打开列表/返回：原配对请求不被清掉，提示仍为权限缺失并可去授权，授权后在同一关联继续；已发布为「请手动连接」的结果即使旧关联已不在列表也仍显示。先在某相机页打开「保持活跃」再打开该相机详情：名称为关联名而不是 `N/A`。⑥ **无记录相机的 presence（G6）**：在系统蓝牙设置里已配好相机、但应用里没有任何记录时，让相机出现，服务应实际尝试连接（日志出现连接尝试；缺少记录不等于「已关闭」）。旧版遗留观察或延迟回调是否真的会在无记录时投递也要记录；复现不了就记「未复现」。
- ⑦ **第二轮复核（H1–H5）**：（a）H1 残余窗口：交接期间让同地址关联被替换（移除相机后重新添加），交接应在启用之后再核对、以 `AssociationChanged` 结束并把刚启用的记录退回停用（日志 `enable:…=false`、无 `observe:`），随后恢复、presence 与自动重连都不连它；「占位写入后立刻点连接再断开」和「启用后复核窗口内关联被替换」要求用户在几十毫秒内完成操作、且配对弹层是模态的，UI 实际不可达，复现不了就记「未复现·不可达」；若被撤回的启用需要用户重按一次「连接」。（b）H2 三态闸：撤销附近设备权限让列表读取被阻塞、而蓝牙 bond 仍为已配对时，从设备页或列表 ⓘ 点「连接」只应出现权限提示（`app_settings` 入口），不得发起连接、不得写 `deviceEnabled`；授权返回后同一请求继续并完成连接。（c）H3 等待中撤权：系统配对等待中撤销附近设备权限（无广播）后弹层应变为权限提示（日志 `wait ended: blocked (PermissionMissing)`），60 秒到期同样保留权限提示而不是「配对尚未完成」+重试；恢复授权后同一请求完成，日志各只有一条。（d）H4 选择器后备：系统选择器返回后、列表尚未刷新时，若该地址换成了另一个关联，请求应立即按关联已替换结束、不显示旧相机的配对等待、不为旧关联建记录；列表仍为空时不撤下后备，请求继续等待列表。⑤ 的「先开保持活跃再进详情」同轮复测。（e）H5 自定义 N/A：把相机改名为 `N/A`，立即显示与返回列表再进详情都显示 `N/A`（不再回退关联名，同轮复测）。
- 验收：四组逐项无异常，日志终态行与操作一一对应；成功出口只在本次读到 Bonded 之后触发、每个请求至多一次；取消/拒绝/蓝牙关不开启观察、不启动服务；同一关联能重新配对。照片入口不对停用或无记录的相机发起连接（只提示先点「连接」）；首次配对写入期间同地址关联被替换后没有新增自动连接资格；权限缺失时保留原请求且授权后可在同一关联继续；先开「保持活跃」后详情名称为关联名。本版默认值（规格「通常需用户确认的取舍与本版默认值」）：首次成功只注册 presence、由 CDM 或既有恢复入口驱动，延迟时可手点连接；用户放弃配对保留系统关联与设置，本地等待 60 秒可取消、可重试；重新配对只在用户点设备页「连接」时出现；纯 GPS 保留自动 MTU 协商、显式请求仅限照片准备；autoConnect 无硬时限；每次握手与照片准备各至多一条摘要。第二轮：H1 关联被替换后交接结束、记录退回停用且无观察；H2 关联读不出时零连接并给出授权入口，「请求保留」；H3 等待中撤权的提示为权限缺失而非超时，恢复后同一请求完成；H4 选择器后备在列表首次读到同地址另一关联时立即撤下并结束请求；H5 自定义 `N/A` 立即与重开后都显示 `N/A`。
- 依据：`docs/design/ble-connection/README.md`（第 1–3 项含两段审阅后修订与 2026-12-01 各修订段、「真机验收与复盘方法」前四行）；`PairingAttempt.kt:4,126,167,192,221,244,272,298,309`（60 秒上限、状态对象、确认、等待中重读、广播、监听注册失败可重试、拒绝重查、到期重查与保留阻塞原因）、`PairingManager.kt:46,99,222,279,290,296`（`readBondState`、接收器注册失败返回空、组合内的 owner effect、返回或环境变化时重读、Connect 请求成功后自动收起）、`PairingDialog.kt:104,117`（自动收起的视图、对话框）；`CameraDeviceManager.kt:154,160,168,194,215,306,317,335,351,369,383,412,553,575`（ⓘ 弹窗地址、saved state 的 pending、选择器返回设备的后备与撤下、按关联身份解析待配对相机、交接与请求、按关联身份重建的两处三态连接闸、权限阻塞时的请求归属判定、终态结果渲染、把列表阻塞并入 `surroundingsChanged`）、`AssociatedPairingHandoff.kt:131,147,158,162,175,201`（占位记录、启用前的核对、条件启用、启用后的复核与撤回、异常退出刷新）、`DevicePairingRequests.kt:17,50,86,199`（待配对相机解析、选择器后备的三态、终态或权限阻塞不结束请求、取消出口）、`DeviceConnectGate.kt:8,43,62,70,88`（三态判定、只对当前关联直连、阻塞只进提示路径、`pairingBonded`）、`AssociationIdentity.kt:45`（关联身份核对）、`DeviceDetailStateStore.kt:26,74,91,147` 与 `DeviceDetailViewModelFactory.kt:76`（名称带自定义标志、占位名回退）、`AssociatedDeviceCompat.kt:55,63,111`（sealed 读取与保留旧列表）；`DeviceDetailScreen.kt:60,149,163`（app）与共享 `DeviceDetailScreen.kt:154,248`、`DeviceInfoDialogs.kt:148,182`（ⓘ 弹窗的「连接」接管）；记录创建策略 `DeviceDetailViewModel.kt:92,99,125,150,169`（手动连接、照片入口只连已启用相机）、`AndroidBleTransport.kt:103-105`（BOND_BONDED 门槛）、`MainActivity.kt:165-184`（恢复时给已启用记录发连接命令）；`DeviceDisconnectCoordinator.kt:43,56`、`LocationSenderService.kt:339`（无记录 presence 策略）；文案 `values/strings.xml:173,223,273-280,520,683`、`values-zh-rCN/strings.xml:133-137,195,234,488,651`。宿主测试 `PairingAttemptTest`（含 `aWaitThatLosesThePermissionKeepsThatReasonInsteadOfTimingOut`）、`PendingPairingRequestTest`、`AssociatedPairingHandoffTest`（含 `anEnableThatOutlivesTheAssociationIsTakenBack`）、`DeviceConnectPairingTest`（含 `aBlockedAssociationIsNeverConnectedEvenWhenTheBondReadsAsPaired`、`aRequestForAReplacedAssociationLosesItsCamera`）、`CameraRecordCreationTest`、`AssociatedDeviceReadTest` 与共享 `DeviceDetailRenameTest`（含 `aCameraRenamedToNaKeepsThatNameWhenThePageIsLoadedAgain`）只用假 bond 存储、可控挂起的 DAO 与调度器验证决策、交接与记录；ⓘ 弹窗与设备页到连接闸的 Compose 接线、撤下选择器后备的 Compose 效果没有用例；Compose 叠层、CDM 注册时机、`RECEIVER_NOT_EXPORTED` 接收器能否收到系统 bond 广播与真实系统配对窗口需真机。

### 真机核对：v0.6.5 握手写被拒进入错误态与尝试摘要
- 做什么：装含 v0.6.5 第 4、5 项的版本，在小米与旧手机上各做五组。① **DD30/DD31 被拒后的界面与重试**：相机拒绝 GPS 解锁/锁定写时，设备页不再停在「连接中」，状态卡改为 GATT 失败提示（`ble_failure_gatt`）；保持连接点「连接」应重新发现并握手到就绪、恢复位置写入。记录拒绝→出错的耗时与重试次数；相机何时会拒绝写入只能实测，复现不了就记「未复现」。② **握手慢**：两机各保留至少三次冷连与一次重连的日志；每次握手在运行日志（INFO 默认可见）应恰有一条 `Handshake summary attempt=N end=… gen=… seq=… discovery=… dd01=… dd21=… dd30=… dd31=… cc0d=… cc0e=… cc13=… retries=… total=…`，记下各步完成偏移（偏移是完成时刻，相邻差值含排队时间）。先由摘要定位相邻完成点间的最大间隙，定位不到再开 DEBUG 核对该步 enqueue / initiating / 回调、auth 重试与发现耗时；某步为 `pending`/`timeout` 或整条摘要缺失（握手未结束）就记录未知。对照 v0.6.4 那次约 4.5 s 的握手，看最大间隙落在哪一步。③ **纯 GPS**：两机都不进照片传输，确认每次连接恰有一条握手摘要、全程无 `RequestMtu`、无 `Wi-Fi prepare summary` 行；对照 v0.6.3/0.6.4 的发现→Ready、Ready→新鲜 fix、fix→首个位置写确认；旧 fix、室内无 fix、移至有定位环境分别记录；无定位期间 BLE 可就绪，不能把等待 fix 计为握手变慢。CC0D 仍可能读失败（摘要 `cc0d=readFailure`，既有 `BLE read failed` 行带原始 status），校时应仍由相机确认。④ **Wi-Fi**：两机测从纯 GPS 转照片，缓存低时请求 MTU；每次准备恰有一条 `Wi-Fi prepare summary attempt=N end=… stage=… mtuRequest=… mtuResult=… cc06ReadFailures=… cc06ParseFailures=… cc07ReadFailures=… cc07ParseFailures=… cachedMtu=… total=…`，与日志里的 MTU 实际值、CC09 状态、既有 `BLE read failed` 行（原始 144/157 与缓存 MTU）按时间戳对照；记录实际 MTU、CC09、CC06/07 最终结果（readFailure / parseFailure 次数）、网络批准、PTP ready、相册可浏览，旧机即使 MTU 小于 517 也按实际结果判定。同一连接内另记 MTU 事件顺序：若同一 pending 窗口先出现失败、再出现成功，核对 `MtuChanged` 的先后与设备页/摘要显示的 registry MTU 是否停在旧值或失败（已知局限，真机是否出现未知，不在本轮改行为）。取消重进须是新的尝试（新的 attempt 编号）；照片连接叠层「取消」按钮结束的准备，摘要行是 `end=userCancelled`（仅此一路径）；返回/离开页面、退后台、服务关闭仍是 `end=cancelled`，准备期间 BLE 链路物理掉线按阶段封口：SSID/密码轮询期间为 `end=linkLost`（引导自己检测到链路已断，不经协程取消），`WIFI_ON` 写等待期间为 `end=startFailed`（`stage=start`，lane 交回 `Cancelled`），凭据已读齐、只剩 BSSID 读时仍带空 BSSID 返回并 `end=ready`；可与相邻的 `Wi-Fi remote attempt=N disconnect requested` / `cancelled` 行对照。100 次以上轮询也只允许一条摘要行。⑤ **取消来源**：在连接叠层点「取消」得到一条 `userCancelled`；随后重进、再返回退出，新一条仍是 `cancelled`（上一条的标记不残留）。
- 验收：①被拒后不再永久显示连接中，一次显式重试可成功；②③④⑤每次握手、每次照片准备各至多一条摘要，字段齐全、编号递增，两台设备与连续两次尝试不串计（同句柄重新发现有新的 seq），行内无地址、设备名、SSID/密码/BSSID、长度或载荷；⑤连接叠层取消恰得到一条 `userCancelled`，其后一次仍是 `cancelled`；不满足的项记录日志与采样条件。
- 依据：`CameraSessionOrchestrator.kt:542-590`（匹配与拒绝判定）、`BleSessionCoordinator.kt:137`（进入 Error）、`DevicePagePresentation.kt:284`（GattFailure 提示）、`LocationSenderService.kt:359-364`（已连接 Error 句柄上点连接的重试）；`BleOperationQueue.kt:210`（重复回调不重复匹配）、`HandshakeAttempts.kt:52-63,124-144`（按令牌归属轮次、封口与 retire）、`AttemptSummary.kt:55`、`BleOperationQueue.kt:67-86`（观察者契约与异常隔离）；`CameraSessionOrchestrator.kt:255`（MTU 阶段）、`WifiRemoteController.kt:1450` 与 `WifiRemoteScreen.kt:771`（用户取消标记的唯一来源）、`SonyWifiBootstrap.kt:41-92`、`WifiPreparationSummary.kt:43-48`、`AndroidBleTransport.kt` 的 `BLE read failed` 行（原始失败码）。宿主测试 `BleAttemptSummaryTest`、`AttemptSummaryTest`、`BleOperationQueueTest`、`CameraLocationLinkingTest`、`SonyWifiBootstrapTest` 只用假传输验证字段与时序。

### 真机核对：显式 MTU 请求（v0.6.4）的旧手机与纯 GPS 回归
- 做什么：v0.6.4 在原先出问题的小米（Android 17）机上已确认修复（显式请求后 MTU=517，CC09/CC06 读取成功，相册打开）。剩余两项回归：①旧手机（Android 17 以下）复测照片传输；②新旧手机各做一次纯 GPS 场景（不进照片传输，不触发 MTU 请求），对比 v0.6.3 的连接、握手、校时与 GPS 首包耗时。另有两点观察，再现时优先看每次握手的 `Handshake summary` 行（INFO 默认可见，含各步完成偏移）：握手阶段 DD01 订阅失败一次（仅告警，不阻断），同一次握手耗时约 4.5 秒（早先约 0.7 秒）；握手阶段 CC0D 读取发生在 MTU 请求之前，仍报 144（不阻断校时，相机已应用时间；摘要中为 `cc0d=readFailure`）。摘要定位不到相邻完成点间的间隙时，再开 DEBUG 抓该步 enqueue / initiating / 回调。
- 验收：旧手机能读到连接信息并打开相册；纯 GPS 场景无新增延迟或失败；上述两点若再现，有握手摘要行（必要时再加 DEBUG 日志）说明原因，且不阻断握手与校时。
- 依据：`AndroidBleTransport.kt:268`（缓存 MTU 决策）、`CameraSessionOrchestrator.kt:246`（Wi-Fi 准备流程）、`BleOperationQueue.kt:224`（独立超时）、`CameraSessionOrchestrator.kt:602`（DD01 订阅失败仅告警）、`CameraTimeSyncController.kt:158`（CC0D 读取）。

### 真机核对：预览动画、选区顶栏与 Wi-Fi 重进诊断
- 做什么：安装含本轮改动的版本，在 A/B/C 窗口双击放大/复位、捏合松手复位并检查动画与平移边界；切换选区观察顶栏标签、窄屏及大字体下位置和照片不跳动；安装 v0.3.4 后复测 Wi-Fi 退出重进并采集新的运行日志，若用含诊断改动的后续构建则记录 CC09 状态变化。
- 验收：动画手感自然且边界正确，标签不遮挡位置计数且照片区域不移动；Wi-Fi 重进结果和状态序列有记录，若仍卡住据日志继续排查。
- 依据：`WifiPhotoViewer.kt` 缩放和顶栏布局、`SonyWifiBootstrap.kt` CC09 INFO 日志；宿主测试不能替代真实相机和触控观感。

### 1. 真机冒烟：11 项 UI/UX 改造（0673adf..451c31f）
- 做什么：装新版后验证：单机直达、设备页简化/底部照片传输入口/删除二次确认、直达连接、图标顶栏与方形角标、预览页直接下载与时间副标题、退出应用（划走任务/根页返回）只结束 Wi-Fi，BLE/GPS 与有连接需求的前台服务保持、缩略图分批渐进显示（`adb logcat -s AlphaThumb` 看 batch 行）。
- 验收：逐项无异常；退出/后台不得主动断 BLE，设备页用户主动断开才断 BLE；无下载退后台即结束 Wi-Fi，有用户单张/批量下载则保留至结束。重开应用不自动重建已结束的 Wi-Fi，需用户再次启动照片传输。
- 依据：sonnet 五提交（ad8626b/8f542f6/acea142/b7226b2/451c31f）自报需真机验证清单。

### 9. 真机冒烟：第三轮 UI/UX（ac52215..E 提交）
- 做什么：装新版后验证：①打开相册先显示"正在读取照片目录"，随后日期列表（按日倒序、未知日期最后，张数按 capture 计），进入某日显示该日整日网格（0.2.0 起日期内不分页），Back：网格→日期→退出；带选区从日期网格返回时先确认，取消保留、确认清除选区，无选区直接返回；不清已完成汇总；②缩略图只加载可见+前后余量（`adb logcat -s AlphaThumb` 看 batch 行，快速滑动不应整页扫描，换日/刷新/断开立即停）；③网格长按拖动范围选取（长按格子变选中/取消、拖过范围批量、反向拖回恢复、边缘低速自动滚动、checkbox/放大镜仍独立）；④角标 JPG/RAW/J&R/HEIF/H&R 只按文件格式；⑤下载格式 JPG：RAW-only/HEIF-only 跳过并汇总"无 JPEG"，全跳过显示"下载 0/跳过 N"且不发起下载；JPG + RAW：单张 JPG+RAW 一次下两个无格式选择器（0.3.1 起默认为"每次询问"，该项须先在设置里选 JPG / JPG + RAW；"每次询问"与 RAW 的核对见 #37）；⑥设备页仅 Ⓘ：对话框含重命名/删除二次确认/保持活跃/自动校时与区域调整（合并一行）只读/名称行右侧 连接·取消·断开（断开已并入 Ⓘ 弹窗，设备页状态卡只有 连接/取消；设备列表每行的 ⓘ 打开同一弹窗）；断开后相机真实 BLE 断开（相机屏幕连接图标熄灭）、再开设备页仍保持断开、CDM 重新出现/重启不自动重连，点连接才恢复；多相机只断目标；Wi-Fi 会话中断开先关 Wi-Fi；⑦"保持活跃"开关：关（默认）时相机离开范围且无连接后服务应自行停止，开则保活；退出应用（划走/根页返回）不再断 BLE/GPS，仅立即取消下载并结束 Wi-Fi；Home/锁屏/切应用有用户下载时保留 Wi-Fi 至下载结束，无下载立即结束。
- 验收：逐项无异常；特别核对 ⑥ 用户主动断开后 CDM 重新出现不重连、多设备只断目标；⑦ 退出/后台仍继续 GPS 写入且前台服务不被 UI 退出停止，离开范围后的 presence 退休规则不变。
- 依据：本轮 5 提交自报需真机验证（日期/视口/拖选/planner/Info 连接状态机均含无法在 JVM 验证的 Android 传输与手势部分）。
- 子项（权限请求改造，fix(permissions)）：Android 12（API 31/32）全新安装，首次授权定位应一次弹出 FINE+COARSE 同请求（系统显示"精确/大致位置"二选一）；选"精确位置"后走后台定位分步授权（先前台全部通过再弹 ACCESS_BACKGROUND_LOCATION），选"仅大致位置"不放行、仍提示需要精确位置。API 33+ 同步确认 FINE+COARSE+通知一次请求。依据：sol 审阅 03dc59ae（Android 12 要求 FINE 与 COARSE 同请求，`PermissionBox.kt` `foregroundRuntimePermissions`）。

- 子项（M1 后台/退出常驻）：真机分别在单张、跨文件批量下载中按 Home、锁屏、切换应用：确认 Wi-Fi 网络请求与下载不断，最后一项成功/失败/用户取消后仍在后台则释放 Wi-Fi（不留半文件，已提交文件保留），期间回前台则完成后继续保留会话。无下载、只有缩略图/大图预览时退后台立即释放；返回/旋转/活动重建不自动重连。下载中划卡、根页 Back 均立即取消并释放 Wi-Fi，但多台相机 BLE/GPS 与 FGS 保持；设备页主动断开仍仅断目标且保留既有持久化意图。验收还需覆盖后台超过 30 分钟的超时日志/清理、相机或网络丢失、OEM 电池策略。依据：`BackgroundWifiPolicy`、`WifiRemoteController` 的后台保留与 `AppExitCoordinator` 的 Wi-Fi-only 退出；宿主测试不能验证 Android 锁屏调度/系统网络许可窗口。

### 16. 真机冒烟：0.2.0 Wi-Fi 屏（连接叠层 / 日期列表 / 整日网格 / 选择与悬浮下载）
- 做什么：装新版后验证：①设备页点“照片传输”→ 全屏叠层 4 段环依次走 启动相机 Wi-Fi / 允许连接 / 连接相机 / 读取照片目录，卡片尺寸与按钮位置全程不跳变，取消即结束会话回设备页；成功短暂绿环后自动进日期列表；失败红色图标无底色、无帮助/重试，轻触/返回/5 秒自动回设备页；拒绝附近设备权限时出现“去授权”且不自动关闭；②日期列表：倒序、未知日期最后、副标题只有星期（无今天/昨天）、未知日期无副标题、张数；刷新图标读取中转圈；返回=结束 Wi-Fi 回设备页（蓝牙不断）；横屏两列、近方形限宽；③整日网格：无分页栏，长日（>60 张）一次连续滚动，每格为固定正方形深色近黑框（主题 token，亮暗主题一致），照片按原比例完整缩放居中（**不裁剪**：相机 160×120 缩略图可能自带黑边——此为推断、未经真机确认；黑边与近黑框融为一体，无需核对无黑边；前 3 张缩略图的 AlphaThumb 日志含解码后宽高与近黑边缘行列数，供真机确认黑边是否在相机缩略图像素里），四角：左上放大镜、右上文件大小（无单位 MB：<10 一位小数、≥10 取整，均从原始字节只做一次 half-up 舍入，<0.1 显示“<0.1”；JPG-only 为 JPG 大小、Original 为各文件之和，RAW-only 在 JPG-only 下显示 RAW 大小并带警示图标，但该 RAW 已被手动保存时显示“已保存”；候选文件全部已保存才显示“已保存”，存在超限且无可下载文件时显示“超过大小上限，将跳过”（超限优先，与文件顺序无关），均不显示大小）、左下格式、右下复选框，放大镜/复选框不触发点格子，`adb logcat -s AlphaThumb` 只见可见+两行余量的 batch，快速滑动不扫整日、静置不全量下载；视图选项（grid_view 图标）小/中/大=4/3/2 列，菜单为玻璃弹层+玻璃开关，仅 大小/文件格式/文件大小 三项，默认关、重启后保持；从 0.2.0 升级（存过保护开关）不崩溃；④长按进选择，长按拖动连续范围、反向拖回恢复；顶栏“已选 N 张”+✕；悬浮“下载 N 张 JPG（x MB）”为玻璃主按钮（无深色粗外圈），按钮金额与各格标签按同一 saved-aware 计划计算（JVM 测试只保证字节口径一致；可见数字各自舍入，不保证逐项相加等于已舍入的总数；真机上仍需目视复核），按设置格式直接下载（JPG 跳过无 JPG 并汇总、JPG + RAW 全部原始文件；0.3.1 默认"每次询问"先弹格式选择，见 #37）；带选区返回日期列表时确认清空，取消留在当前日；无选区直接返回；下载中底部玻璃进度条可取消，完成显示“已下载 N、跳过 M”；下载中按 Home 不断 Wi-Fi（M1 例外）；⑤预览（放大镜）不改选择，返回保留选择；整日内左右翻到首/末张为止。
- 验收：逐项无异常；叠层不跳变；长日滚动不卡顿、内存稳定（缩略图缓存上限 300）；退后台/划卡语义与 M1 一致。
- 依据：wave2/wifi 包（M4/M5/M6）自报需真机验证（Compose 手势/弹层/窗口适配与真实相机目录无法在 JVM 验证）。

### 19. 真机冒烟：0.2.0 照片预览页（M7 全屏查看器）
- 做什么：装新版后验证：①顶栏有返回/文件名/拍摄时间（第二行）/“k / N”（该日内），有选区且空间允许时在“k / N”左侧显示选中数量；②底部单层玻璃信息条“格式 · 大小”（无叠加深色标签），大小只出现一次且与网格标签同口径（JPG-only 为 JPG 大小，Original 为全部文件之和），格式只写将被下载的文件（JPG-only 下 J+R 显示“JPG · JPG 大小”，Original 下“JPG + RAW · 总和”），RAW-only 在 JPG-only 下显示“仅 RAW”；③详情抽屉：竖屏从照片下部约 35% 区域（含信息条）上滑或点按信息条呼出不透明深色底部抽屉，在标题行下拉/点遮罩/✕/返回键关闭（返回键先关抽屉），左右翻页不误触发；抽屉依次含拍摄时间、分辨率、相机、镜头、焦距（等效焦距与其不同时在同一行括号注明）、光圈/快门/ISO/曝光补偿（两列）、各格式大小与右侧并排的 RGB 直方图，无文件名与“格式”行，读不到的项不出现；扩展 EXIF 与抽屉无关：在某张照片停留约 250ms 后 `adb logcat` 见一次原片头部读取，快速横滑不堆积请求、滑走即取消，下载中不读，开关抽屉不再发起读取；B/C 宽屏右侧面板内容与抽屉一致；设置页已无直方图/拍摄参数/镜头三开关；④单张“下载”为玻璃主按钮（非不透明浅蓝），按设置的下载格式直接下载（"每次询问"见 #37），下载中按钮原位换成同高的玻璃进度胶囊（环 + “正在下载 N%” + 有空间时字节数 + ✕ 取消）、横滑与胶片条锁定，完成后按钮变灰“已保存”；下载区在所有状态下高度恒定，开始/完成/失败/取消时照片与胶片条不跳动（JVM `ViewerDownloadSlotComposeTest` 已守住几何，真机核对观感与 200% 字体）；失败/取消/无存储权限/转换失败以页内玻璃 Snackbar 浮在下载行上方提示（不占布局）；JPG-only 下 RAW-only 照片标“仅 RAW”并可手动“下载 RAW”（“此照片没有 JPG”改为按钮的 TalkBack 状态）；批量下载进行中进入预览按钮禁用为“下载占用中”、超限为“超出大小上限”；下载中按 Home 不断 Wi-Fi（M1 例外）；⑤右下方形复选框与网格选择共享；胶片条缩略图完整显示不裁剪，返回网格保留选择；⑥胶片条当前项高亮、点击跳转，长日（>100 张）快速拖动 `adb logcat -s AlphaThumb` 只见可见±4 的 batch；⑦窗口三档：竖屏（A）、折叠屏展开/平板近方形（B，右侧 360dp 详情面板）、横屏（C，顶栏叠在图上、底部单行），信息条不拉伸；旋转后停留在同一张；⑧TalkBack：详情抽屉打开时焦点进入抽屉并朗读标题、背后照片/胶片条不可达，关闭（✕/遮罩/返回键）后焦点回到信息条（`ViewerDetailsDrawerComposeTest` 已覆盖抽屉退场中维持焦点闸、退场后恢复信息条焦点、退场中重开保持抽屉焦点；仍需用真机核对上述 TalkBack 操作与朗读）。
- 子项（预览缩放）：在 A/B/C 窗口分别双击放大至约 2.5 倍、再双击复位；双指缩放在 1–4 倍之间且缩回 1 倍居中，松手回弹与双击复位平滑归中，放大时单指和双指可平移且边界合理；未放大时横滑翻页和下部上滑开抽屉，放大时横滑不翻页、从照片及底部信息条起手上滑均不误开抽屉，复位至 1 倍后信息条上滑仍可打开；保持放大和平移时等待不同比例预览替换缩略图、旋转或改变窗口尺寸，偏移应重新受限、不露出多余空白；胶片条切换后缩放复位，下载区高度不变。
- 验收：逐项无异常；预览不重复旋转（EXIF 方向正确）；读取/下载/直方图不阻塞主线程；退后台/划卡语义与 M1 一致。
- 依据：wave3/m7 实现与 sol 对 0c9b324..ef196de 的复审（Compose 手势/窗口适配/真实相机部分读取无法在 JVM 验证）；`docs/wifi-architecture.md` “Live status and photo metadata” 的 Viewer use 段。

### 33. 真机核对：预览页详情抽屉观感与卡顿（批 P）
- 做什么：装含批 P 的版本，竖屏预览页点信息条/上滑打开详情抽屉：①面板不透明深色（#1B1F24），下层信息条/下载按钮/胶片条完全看不到；无顶部拖动横条；“照片详情”在左、✕ 在右且收在面板内；②遮罩淡入 + 面板自下滑入/滑出，无整层闪烁；③内容顺序与两列排版（拍摄参数两列、各格式大小与右侧并排的 RGB 直方图）在 360dp 宽与字体 200% 下不截断、不重叠，尽量不滚动；④读取中占位行与真值等高，数据到达时无明显跳动；⑤首次打开与第二次打开的顺滑度对比（配合 #34 的帧日志）。
- 验收：观感可接受；不满意项在 `WifiPhotoViewer.kt` 的抽屉参数（`VIEWER_DETAILS_ENTER_MILLIS`、行高、直方图尺寸）或 `viewerSheet` token 调整，`PaletteContrastTest` 仍全过。
- 依据：批 P 只能在 JVM 验证重组范围与读取时机（`ViewerDetailsDrawerComposeTest`），渲染与帧耗时需真机。

### 34. 真机读取预览页抽屉帧耗时日志（AlphaViewer）
- 做什么：用法——打开预览页，点信息条打开详情抽屉，等约 1 秒或关闭；在 设置 → 运行日志（INFO 默认可见）或 `adb logcat -s AlphaViewer` 看到一行 `details open first=<是否本进程首次> end=<timer|closed|reopened|left> frames=… janky=…(>刷新周期ms) worst=…ms p90=…ms worst[input anim layout draw sync command swap gpu]`。采集只在抽屉打开到入场动画结束后 600ms（或提前关闭）之间启用（`app/.../ui/device/ViewerFrameMetrics.kt`）。冷启动后首次打开、再次打开、杀进程重开各记一次，与 #35 安装 profile 前后对比。
- 验收：记录各场景的 frames/janky/worst/p90；若首次打开最差帧仍明显（例如 >50ms），按 worst[] 中占比最大的阶段（layout/draw/command/gpu）决定下一步。
- 依据：批 P 新增诊断；JVM 无法测帧耗时。

### 35. 真机核对 Baseline Profile 效果
- 做什么：release APK 已含 `assets/dexopt/baseline.prof(m)`（手写通配规则 `app/src/main/baseline-prof.txt`，AGP 展开 + R8 改写后编译；androidx.profileinstaller 1.4.0 已随 Compose 依赖进入 release）。侧载安装后 profile 由 profileinstaller 在首次启动后写入，真正生效要等系统后台 dexopt（空闲+充电）；要立即生效可 `adb shell cmd package compile -m speed-profile -f cn.vectory.alphagps`。核对：`adb shell dumpsys package dexopt | grep -A3 cn.vectory.alphagps` 显示 speed-profile；对比生效前后 #34 日志中“首次打开”的 worst/p90。
- 验收：有生效前后的对比数据；若无改善，记录数据后再评估规则范围（不盲目扩大）。
- 依据：本机无法验证首次打开的实际改善（只验证了规则进入合并/编译产物与 APK）。

### 23. 真机核对：0.3.0 B0 玻璃材质与新组件
- 做什么：装含 B0 的版本（亮/暗各一遍，Android 12 与 14+ 各一台）打开调试预览或已迁移页面，核对：①背景彩色光斑可见但不抢眼；卡片/浮条/对话框能明显看出毛玻璃（双向边缘光、顶部高光带、双层阴影、细噪点），文字清晰；②API 31/32 低端机长列表滚动不掉帧（噪点 + 每卡片模糊）；③对话框/菜单/面板/Snackbar 背后的页面模糊随滚动刷新；④动态字体 200% 下 GlassSegmented/StatusBadge/GlassTopBar 标题不截断；⑤TalkBack：Snackbar 播报、RevealValueRow 状态、图标长按 tooltip 不被朗读；⑥暗色开关/复选框选中态（浅蓝底 + 深蓝滑块/勾）观感可接受。⑦（页面迁移收尾并入）设备详情标题改左对齐后观感；⑧Welcome 页：`WelcomeScreenTest` 几何断言（375×627 slide 不滚动；412×860 标题与 slide 顶部 >80dp；该 androidTest 目前仅编译、未运行，需在设备/模拟器上跑一遍）；⑨设置页单选行与开关行观感：`GlassRadio` 视觉圈 20dp，设置页由整行 `SharedRadioOption`（≥48dp、整行 selectable，`GlassRadio(onClick = null)`）承担点击，独立使用的 `GlassRadio(onClick ≠ null)` 点击区为 48dp——核对整行点按、选中圈外观与 `GlassSwitch` 行高一致；⑩弹出菜单内 `GlassSegmented` 宽度；⑪网格复选框在很亮缩略图上的可见性；⑫预览页下载按钮对比度（见 #26）；⑬排障页返回按钮无障碍标签由 Close 变为 Back（TalkBack 朗读）；⑭信息值字号 14→15 后各行/弹窗折行；⑮`LocationPermissionBoxTest` 使用已弃用的 `createComposeRule`（既有编译警告，换成新 API 或保留并记录）；⑯TalkBack 聚焦 `GlassTextField`（重命名相机、手动加入 Wi-Fi 的 SSID/密码、IP）读出标签名称、空值时 placeholder 提示、错误时错误文本，且标签/说明不重复朗读；在设备/模拟器上跑 `GlassTextFieldSemanticsTest`（目前仅编译）；⑰弹层焦点：外接键盘/方向键打开网格"视图选项"弹层与各对话框/底部面板，焦点进入弹层、Tab/方向键到不了背后页面、关闭后回到打开它的按钮（触屏关闭后不会强制聚焦 opener；全局焦点框/IME/TalkBack 待设备验证）；在设备/模拟器上跑 `GlassOverlayFocusTest`（目前仅编译）；⑱字体 200% 下网格"视图选项"弹层（固定 248dp 宽）内的 `GlassSegmented`（小/中/大）不截断。
- 验收：不满意的项按 `docs/glass-material-notes.md` 的参数说明调 token，调后 `PaletteContrastTest` 仍全部通过（不放宽阈值）。
- 依据：B0 只能在 JVM 做对比度矩阵与纯逻辑测试，渲染观感/性能/无障碍需真机（`docs/glass-material-notes.md` §7）；⑦–⑮ 来自 P1–P3 页面迁移批次的自报（`docs/ui-audit-2026-11.md`）；⑯–⑱ 来自 0.3.0 样式统一复审（sharednew androidHostTest 已有 Robolectric + compose ui-test（`sharednew/build.gradle.kts`），弹层焦点已有 JVM 真实 Compose 用例（`OverlayFocusComposeTest`）；其余语义/TalkBack、以及设备上的 Compose 层测试在 `app/src/androidTest/.../ui/components/`，仅编译、待真机跑）。

### 36. 真机核对：设备列表 ⓘ、相机信息弹窗与设备页状态卡（批 Q）
- 做什么：装含批 Q 的版本（亮/暗各一遍）核对：①设备列表：卡片无垃圾桶/箭头（左滑删除已移除），点卡片任意处进入设备页，右端 ⓘ（48dp）只打开“相机信息”弹窗、不进入设备页；对**未连接/不在范围**的相机，弹窗内重命名、保持活跃、连接/取消、移除（二次确认）都可用，移除后列表立即刷新、弹窗关闭；从列表断开（二次确认）后再进设备页仍保持断开；旋转屏幕弹窗保持；②弹窗：名称 + ✎ 在左，连接控制胶囊在右（已连接=断开、连接中=取消、未连接=连接），超长名称省略号不挤压按钮；无蓝牙地址行；蓝牙已连接、位置写入中、自动校时已启用三种状态只显示确认图标，TalkBack 读出对应的本地化状态；“自动校时与区域调整”一行，相机关掉其一时显示哪项未启用；③设备页状态卡：标题下正常无副标题，相机关闭位置联动/位置写入失败/时间校正失败或被拒时出现一行琥珀色说明；右侧蓝牙图标为品牌蓝（亮 #0082FC / 暗 #4DA6FF，目视可辨）、外环弧长随信号档 100/75/50/25%（每 10 秒更新，切换不闪烁），未连接灰色图标无环；电量块（横向电池 + 百分比）在用过照片传输后出现，>30 分钟灰显并带“x 分钟前获取”，从未读到或 >24 小时整块隐藏；④位置传输三格：定位信号显示 `±N m`（强 ≤10 绿、≤30 琥珀、>30 红），室内/关定位/超过 2 分钟无新定位显示“—”；定位写入计数；最近写入；⑤TalkBack：列表卡片读名称+状态并带“打开相机页”操作，ⓘ 读“相机信息：<名称>”；状态卡读标题与异常说明、蓝牙信号档、电量。
- 验收：逐项无异常；设备页可见时 RSSI 仍按 10 秒更新（`acquireSignalMonitoring` 租约），定位精度暴露不改变 GPS 发送节奏（对照 `adb logcat` 写入间隔与改动前一致）。
- 依据：批 Q 提交（`SharedDeviceList.kt`、`AssociatedDevicesList.kt` 的 `DeviceInfoDialogHost`、`DeviceInfoDialogs.kt`、`DeviceStatusVisuals.kt`、`LocationTransmissionManager.latestFix` → `CameraLiveStatusHub.phoneLocation`）；JVM 已覆盖：`DeviceListInfoComposeTest`（Robolectric：整卡点击/ⓘ 互不触发、弹窗按状态切换按钮）、`DeviceStatusCardLogicTest`、`DeviceIndicatorsTest`、`PaletteContrastTest.bluetoothBlueIconReadableOnCardGlass`；渲染观感、Canvas 圆环/电池、TalkBack 朗读与真实 CDM/BLE 行为需真机。

### 37. 真机核对：设置页分组与下载格式“每次询问”弹层（批 R）
- 做什么：装新版后验证：①设置页四组（通用：应用启用/语言/触感反馈/重新显示欢迎页；照片传输：下载格式；通知与后台：事件音效/电池与后台/开机自启；帮助与诊断：帮助/运行日志/更新日志），组标题为小号次要色文字、一组一张玻璃卡、无分隔线，亮暗主题与大字体下不截断；设置页已无日志级别；②运行日志页顶栏下“日志级别”行点开页内玻璃菜单（非系统弹窗），选中项有勾，切换后立即生效（VERBOSE/DEBUG 时新日志立刻出现）且重进应用保持，复制/清空不受影响；③下载格式四选一：从 0.3.0 升级的用户保持原选择（原片→JPG + RAW、仅 JPG→JPG），新装默认“每次询问”；④“每次询问”：预览页 JPG+RAW 照片点“下载”弹出页内选择（仅列该张实有格式与大小，默认选中 JPG，取消不下载），只有一种格式时直接下载；信息条显示“JPG x MB / RAW y MB”，网格格子不显示大小；选择模式悬浮按钮“下载所选 N 张”弹出 JPG / RAW / JPG + RAW 三项，各显示文件数、大小与将跳过数量，选区里没有 RAW 时 RAW 置灰，确认后进度/汇总/失败即停/重试剩余与固定格式一致；⑤RAW：只下 ARW，无 RAW 的照片在批量里跳过并汇总“N 个无 RAW”、格子带警示图标、预览页信息条“仅 JPG”并提示“此照片没有 RAW”，可手动“下载 JPG”；⑥TalkBack：弹层打开时焦点进入弹层、背后不可达，关闭后回到“下载”按钮；日志级别行朗读“日志级别，INFO”。
- 验收：逐项无异常；弹层与菜单均为页内叠层，没有系统窗口。
- 依据：批 R 提交（`WifiFormatPolicy.kt` 的 `WifiDownloadFormatSetting`/`RawOnly`/`NoRaw`/`batchFormatChoices`/`singleFormatChoices`，`WifiFormatChooser.kt`，`WifiPhotoViewer.kt` 的 `ViewerDownloadArea`，`WifiPhotoBrowser.kt`，`SharedLogViewerScreen.kt` 的 `LogLevelSelector`，`SettingsScreen.kt`，`PreferencesManager.wifiDownloadFormat`）；JVM 已覆盖：`WifiFormatPolicyTest`、`WifiPhotoViewerModelTest`、`WifiRemoteControllerTest`（RAW/询问批量）、`WifiFormatChooserTest`、`LogLevelOptionsTest`、`WifiDownloadFormatPreferencesTest`（app，含旧值迁移），`WifiFormatChooserComposeTest`（Robolectric：预览页询问弹层的选择/取消/单格式直下与批量行文案/置灰）；批量悬浮按钮→弹层的接线、日志级别菜单、设置页布局与焦点回位没有 Compose 用例，需真机。另：`ViewerDetailsDrawerComposeTest.kt` 的固定 `Thread.sleep` 已在 v0.7.0 移除，负向断言改用 `compose.waitUntil(5_000)` 轮询（:183,:185,:189,:208,:209）；若再显脆弱可改统一测试调度器（可控虚拟时间）。`WifiFormatChooserComposeTest` 未覆盖网格“下载所选 N 张”→chooser 的接线（上文已承认）。



## P2

### 补测：审计修复缺专项断言的 6 项（v0.7.0 审阅 R05）
- 做什么：为 v0.7.0 修复中缺专项断言的项补 JVM 用例：UX08 未知总量进度文案（不显示 0%）；UX11 单占位播报语义；UX06 胶片条相邻触区 ≥48dp（Compose 几何断言）；Perf09 外层玻璃取样源开关（照片网格不作为取样源时不进入 backdrop）；Perf03 拖选热路径不整日重建（重组计数）；Perf04 下载计划重算受 attempted/failed 过滤。
- 验收：每条用例对未守卫的行为改动能先红后绿；全量验证与 `scripts/ui_style_guard.sh` 不回归。
- 依据：v0.7.0 发版前审阅 R05（`review-v0.7.0.md`）；对应实现位置 `WifiPhotoBrowser.kt`、`WifiPhotoViewer.kt`、`WifiRemoteScreen.kt`、`GlassBackground.kt`、`WifiRemoteController.kt`。

### 发版流程：GitHub 推送前的指纹扫描仍靠人工
- 做什么：把 AGENTS.md 要求的「推送前对待推 tag/分支全部可达对象做指纹扫描」落进发版脚本（在 `publish_github` 的推送前一步）：扫描私有主机名与端口、主发布仓库的产品名、私有邮箱、`/home/<user>/` 绝对路径，非空 fail-closed；排除 `scripts/*_test.sh` 里的 `/home/user`、`$SB/home` 等沙箱占位路径和 AGENTS.md 自身列举该规则的文字。
- 验收：沙箱用例证明含指纹的对象会被拦下、干净对象可继续；`scripts/*_test.sh` 全过；真实发布不受影响。
- 依据：AGENTS.md「构建与发版要点」；`scripts/release_build.sh` 的 `publish_github` 目前只有远端 URL 校验（`rl_gh_verify_remote`），无指纹扫描；v0.6.4 发布时是人工事后扫描（新提交 diff 无命中）。

### 13. 遥控拍摄恢复：R1/R2 实机核对与后续 R3/R4 评估
- 做什么：R1（BLE 极简快门）与 R2（Wi-Fi 取景 + 单拍）已按 `docs/design/remote-control/research.md` 实现并接入 UI；剩余待真机核对（α6400/ILCE-7M4 互斥表现、GPS 恢复检测、v4 取景首帧与停帧重连、后台立即释放 Wi-Fi），以及后续是否推进 R3（参数面板，需单机型单属性白名单与 `GlassSlider`）与 R4（独立对焦）。R3 写入前先做**只读参数/状态展示评估**：验证 RemoteShooting 会话能否经 DeviceInfo / 0x9209 取得拍摄模式、快门、光圈、ISO、曝光补偿、白平衡、对焦/测光/驱动模式、文件格式/质量/宽高比、存储余量的类型、访问权、合法值与当前值；记录各属性读取时延及对快门/取景/传输队列的影响，电池仍按 best-effort，不把 EXIF 当实时参数。
- 0.5.1 采样：Wi-Fi 取景页点列表图标读取一次，在机身切换模式后可再次点按，再拍一张并退出。从设置 → 帮助与诊断 → 运行日志复制最近遥控会话摘要；开始下一条 BLE/Wi-Fi 会话前先保存本次摘要。核对两次描述符差异、读取耗时、快门释放与首帧。
- 验收：实机矩阵（型号/固件/协议版本/GPS 并用/单拍释放/取景首帧/浏览切换）通过；不回归 GPS 写入/时间校正/照片下载；R3/R4 经评审后另行排期。只读评估须有目标机型实测的属性清单、刷新频率与失败/未知表现，未知或不支持不伪造，读取不阻塞快门、取景和传输。
- 依据：`docs/design/remote-control/research.md`、`BleRemoteModels.kt`、`RemoteControlCoordinator.kt`、`WifiRemoteControlScreen.kt`、`SonyCameraProperties.kt`、`PtpDeviceInfo.kt`、`SonyBatteryReader.kt`、`SonyWifiSession.kt`。

### 25. 日志页 snackbar 是否遮挡日志面板底部（真机确认）
- 做什么：日志页 `GlassSnackbarHost` 作为页内叠层浮在底部，估计会盖住日志面板最后约 70dp。真机（竖屏/横屏、大字体）触发复制/清空等提示，看是否遮住最后几行日志且无法滚出；若遮挡，给日志列表加底部 contentPadding（或提示出现时留出空间）。
- 验收：提示出现期间最后一行日志仍可见/可滚动到；无遮挡则删除本条。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/logs/SharedLogViewerScreen.kt:116`（`GlassSnackbarHost(snackbar)`）。

### 26. 预览页下载按钮在竖屏不是真毛玻璃
- 做什么：竖屏下载按钮位于胶片条下方的纯黑背景上，背后没有可模糊内容，所以呈现为深色着色胶囊而非毛玻璃。要真毛玻璃需让按钮浮在照片区域之上（布局改动：下载区叠在照片底部，照片需为 `hazeSource`），并核对与信息条/抽屉手势区的关系；不改则在设计里确认现状可接受。
- 验收：竖屏下载按钮取样到照片并呈现玻璃（或文档确认接受现状）；对比度仍过 `PaletteContrastTest`；翻页/下载状态不受影响；B/C 窗口不回归。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiPhotoViewer.kt` 竖屏下载行（`ViewerDownloadArea`，约 :456、:921）；预览根背景 `:372`。

### 27. 页内弹层焦点：真机验证与剩余缺口
- 做什么：组件级焦点已实现（`GlassOverlayFocus.kt`）：Popover/Menu/`CapsuleDialog`/`GlassBottomSheet` 打开时焦点移入面板容器；**多层模态叠层仅最顶层可获焦**——底页与被上层模态盖住的下层弹层共用同一层门控（焦点组拒绝进入 + 读屏隐藏，`overlayLayerGate`/`layerCovered`）；关闭**逐层恢复**（`OverlayFocusMemory` 栈）：关上层回下层的锚点/打开前**焦点路径**的末端（经叠层系统自有的各焦点层逐级保存：面板、对话框/底部面板内容、`ScrollbarLazyColumn`，即 `overlayFocusLevel`）/面板容器，关最后一层回 `glassAnchor` 或打开前底页焦点项，菜单→对话框同帧替换时对话框接管菜单的返回目标，乱序关闭（先关下层）时上层接管下层的返回目标；叠层 entry 带生命周期（`register`/`unregister`、`isLive`），已关闭 entry 的迟到面板 effect 不入栈、不请求焦点，settle 时剪掉无对应 close 的孤儿层；`GlassPopover`/`GlassMenu` 可传 `paneTitle`。JVM 上已真跑（Robolectric，`sharednew/src/androidHostTest/.../glass/OverlayFocusComposeTest.kt`）：对话框上再开无锚点对话框后回原按钮/同级按钮不混淆/对话框滚动内容内条目、下层 `GlassBottomSheet` 滚动区内叶子与下层 `GlassPopover` 内叶子（上层无锚点对话框关闭后回到该叶子）、页面列表行、菜单/Popover 回锚点、触屏关闭后不会强制聚焦 opener（Robolectric 里 always-focusable 的 page box 会获初始焦点，用例只断言 opener 未获焦；全局焦点框/IME/TalkBack 待设备验证）、注册后面板 effect 前即关闭不留栈帧不抢焦点；这些用例同时读真实 `OverlayFocusMemory.lastReturn`（只读观测，生产不读取）断言返回结果种类：下层原叶子恢复=Saved、锚点=Anchor、调用方自建焦点组降级=Container；时序模型见 `OverlayHostLifecycleTest`（用 FakeTarget，不执行真实恢复闭包）。剩余：①在设备/模拟器上跑 `app/src/androidTest/.../ui/components/GlassOverlayFocusTest.kt`（单菜单、对话框内菜单两层叠加、菜单→对话框替换、先关下层、无 `GlassBackground` 回退；目前仅编译）；②外接键盘 Tab/方向键与 TalkBack 逐层实测：对话框内再开菜单/确认框时，Tab/方向键与读屏滑动都到不了下层对话框和底页，关上层回到下层打开它的按钮、再关回到页面上的原按钮；**对话框内按钮/输入框有焦点时再开无锚点对话框，关闭后回到该按钮/输入框**（不是下层面板，含输入框的 IME 行为）；触屏关闭后不会强制聚焦 opener；全局焦点框/IME/TalkBack 待设备验证（同 #23 ⑰）；**打开后立即关闭（注册后面板首帧前即关闭，如快速双击或打开即被状态关闭）不闪焦点、关闭后焦点仍在原处**；③焦点落在面板容器而非首个条目，键盘用户需多按一次——真机评估是否改为直接聚焦首个可聚焦条目（Compose 对 focusGroup 的 requestFocus 行为需真机确认）；④面板内 Tab 到末项后不循环（下层拒绝进入，焦点停住），评估是否需要循环；⑤非模态叠层（Snackbar、tooltip）在最顶层模态之上时仍可获焦，在其下方则与下层一样被隔离——真机确认 Snackbar 动作按钮在对话框打开时的可达性可接受。
- 已知剩余缺口（接受，待评估）：焦点项位于**调用方自建的焦点组**之下（对话框内容里调用方自己的 `verticalScroll`/`LazyColumn`、页面上非 `ScrollbarLazyColumn` 的滚动容器）时，只能恢复到最近一级叠层自有焦点层（对话框则落到面板容器，返回结果如实报 Container，不冒充 Saved：落点（面板容器）与不落到错误条目由真实 Compose 用例 `OverlayFocusComposeTest.anItemBelowAFocusGroupTheOverlayDoesNotOwnFallsBackToTheLowerPanelNotAWrongItem` 覆盖，结果种类 Container 由同用例对真实节点恢复闭包返回值的断言覆盖）；如需覆盖，给那些容器加 `overlayFocusLevel()`，或等 Compose 的 `isFocusRestorationEnabled` 转正。
- **下次 Compose 升级前必须处理或加升级回归门禁**：`tryFocus` 仍按异常文案（`DETACHED_FOCUS_TARGET`："called on an unattached node"/"FocusRequester is not initialized"）识别"焦点目标已 detach"作为第二道防线；第一道是 `OverlayFocusNode` 的 `isAttached` 与 `OverlayFocusHandle` 的绑定（调用前排除已退出目标）。升级时核对这两条文案是否仍存在，或改为纯生命周期判定后删除 matcher；不得退回整体 catch `IllegalStateException`。同时复核 `saveFocusedChild`/`restoreFocusedChild` 语义（1.12.1 只存直接孩子）与 `OverlayFocusComposeTest` 全部通过。
- 现状说明：无 `GlassBackground` 时 `CapsuleDialog` 走平台 `Dialog` 回退，新焦点逻辑**不作用于回退路径**（无叠层 entry → 面板不加 focusable、不请求焦点、不经焦点记忆），保持 0.2.1 行为，焦点由窗口管理（`GlassOverlayFocusTest.dialogWithoutGlassBackgroundKeepsTheWindowFallbackFocus` 待真机跑）。
- 验收：①②通过；③④⑤与已知剩余缺口有结论（改或记录为接受）；不引入系统窗口；`OverlayFocusMemoryTest`、`OverlayHostLifecycleTest`、`OverlayFocusComposeTest` 仍通过。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/glass/GlassOverlayFocus.kt`（焦点路径、`OverlayFocusNode`/`OverlayFocusHandle`）、`GlassOverlayHost.kt`（层门控、entry 生命周期、栈式返回）、`GlassBackground.kt`（底页门控 + settle）、`GlassPopover.kt`；基线行为为叠加的 `PopupProperties(focusable = true)` / `Dialog` 窗口。



## P3



### 31. 顶栏玻璃目前不真正“穿过内容”
- 做什么：`GlassTopBar` 的玻璃取样源是页面背景，内容按 Scaffold padding 排在栏下方，滚动内容并不从栏后穿过（`docs/glass-material-notes.md` §5.1 的结构改动未做）。让内容铺满全屏、栏悬浮其上（内容加顶部 contentPadding，栏取样到滚动内容），各页（`GlassPageScaffold`、设备页、Wi-Fi 屏）核对首屏位置与滚动。
- 验收：滚动时内容从顶栏后穿过并被模糊；首屏内容不被栏遮住；各页对话框/叠层宿主行为不回归。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/glass/GlassTopBar.kt:55`、`GlassPageScaffold`；`docs/glass-material-notes.md` §5.1。

### 20. 缩略图黑边成因：待真机日志
- 做什么：网格“相机缩略图自带黑边”仍只是推断（暗景/夜景也可能命中近黑边缘检测，因此日志里的 `nearBlackBars` 非零不等于相机像素里有黑边）。真机用 `adb logcat -s AlphaThumb` 取前 3 张缩略图的 `decoded=WxH nearBlackBars=top/bottom/left/right`，对照同一张照片在相机上的实际画面（明亮场景与暗景各取几张）后下结论；确认前不要据此改网格呈现。
- 验收：明确“黑边在相机缩略图像素里 / 只是暗景”之一，并在 `ThumbnailLetterboxDiagnostics.kt` 的注释或删除诊断中落实。
- 依据：`WifiRemoteController.kt` `logLetterboxDiagnostics`；本表 #16 ③。

### 21. 非自动连接路径未经 phone preflight（说明，非回归）
- 做什么：手机 Wi-Fi/定位前置检查（`WifiAutomaticConnector.phonePreconditions`）只在 `connectAutomatically` 走；`connect(identifier, host)`（`AndroidWifiRemoteScreen` 的 `connect(host)` 分支）和 `prepareManualConnection` 不经它。Android 工厂 `createAndroidWifiRemoteController` 没有配置 `manualSetupConnector`，所以后者在生产上不可达；`connect(host)` 面向已入网的相机，仍会先 claim BLE 再因无 Wi-Fi 失败（JoinCameraWifi 等）。评估是否让 `connect(host)` 也走同一受管 preflight（需先确认其用户场景与期望失败码）。
- 验收：要么 `connect(host)` 与自动路径一致地在 claim 前失败并有测试，要么在设计文档中确认其保持现状的理由后删除本条。
- 依据：sol 对 0c9b324..ef196de 的复审 P2-02；`WifiRemoteController.kt` `connect`/`prepareManualConnection`。

### 6. 补测：队列 Closed → download 报 Protocol
- 做什么：在 `SonyImageTransferTest.kt` 增加用例：openBrowser 后 `queue.close()`，再 `download`，断言 `failureReason == Protocol`。
- 验收：用例通过；去掉 `ensureResponded` 对 Closed 的映射时该用例必须失败。
- 依据：sol 对 a4f756f 的复核（实现分支直接，仅覆盖缺口）；`PtpIpCommandQueueTest.kt:57-67` 现只验证 Closed 解挂。

### 10. 电池电量：实机核实
- 做什么：数据层已实现（best-effort）：Wi-Fi/PTP 会话就绪后读 1 次，标准 `0x5001`（DeviceInfo 的 DevicePropertiesSupported 列出时走 GetDevicePropValue 0x1015）否则 Sony 扩展 `0xD218`（ExtDeviceInfo 列出时走 0x9209），结果经 `CameraLiveStatus.battery`（{percent, obtainedAtMillis, cameraId}，`freshness`：≤30min 新鲜 / ≤24h 灰显带时间 / 更久显示"—"）暴露。依据仅来自 libgphoto2 的 USB Sony PTP 属性表（0x5001 UINT8 0..100；0xD218 INT8 −1=未知），**Wi-Fi 传输模式下相机是否列出/允许读取尚未验证**。待办：①实机（至少 ILCE-7M4）抓 `Wi-Fi PTP` 日志确认 DeviceInfo 的 DevicePropertiesSupported 与 ExtDeviceInfo 是否含 0x5001/0xD218、读数是否与相机屏幕一致；②若两者都不可读，删除 `SonyBatteryReader` 并在本条记录结论（设备页状态卡按缓存显示：无缓存或 >24 小时整块隐藏，>30 分钟灰显并带获取时间，不建 Wi-Fi 会话）。
- 验收：实机读数与相机一致或确认不可得。
- 依据：`sharednew/.../remote/wifi/SonyBatteryReader.kt`；libgphoto2 `camlibs/ptp2/ptp.h`（`PTP_DPC_BatteryLevel`、`PTP_DPC_SONY_BatteryLevel`）；ui-v3 设计"待实机核实"。

### 15. 实机核实：M3 状态数据层与 M8 照片元数据（M8 已由预览页接入）
- 做什么：①RSSI：`readRemoteRssi` 每 10s 一次在 Transmitting 时是否影响 GPS 写入/耗电，Android 回调 status 是否恒为 0；②EXIF：`GetPartialObject(0x101b)`/`0x9211`/catalog `0x923d` 读原片前 64KB 在 ILCE-7M4/其它机型是否稳定，EXIF 是否在首个 APP1 且 ≤64KB（否则退化为 Unavailable，需评估读 preview 字节）；③v4 目录记录 `take(8)`（评分/保护标志，保护/评分显示功能已移除，仅跳过）后的布局未知，v4 路径目前不暴露分辨率（`PhotoMetadata.width/height` 为 null），待抓包确定字节布局后再解析；v3 路径取自 PTP ObjectInfo（ImagePixWidth@26、ImagePixHeight@30）；④GPS 统计：设备页「定位写入」（原「已写入」）= GATT 写确认（相机 ATT 应答）次数，「入队」= 已入队发送次数，两者在断连/超时时可能不等。
- 验收：逐项在 ≥1 台实机上确认或记录例外；不稳定项在数据层降级而非报错。
- 依据：本批 M3/M8 实现自报风险；`docs/wifi-architecture.md` 新增"Live status and photo metadata"一节。

### 11. 实机核实：连接中"取消"不留残余 GATT
- 做什么：设备页连接中已提供"取消"（`DeviceDetailViewModel.cancelConnecting` = 持久化的手动断开：deviceEnabled=false、停 presence 观察、`ACTION_DISCONNECT_DEVICE` → `AndroidBleTransport.disconnectDevice` 关闭含 autoConnect 等待中的 GATT）。需实机确认：相机不在范围/未开机时点"连接"再"取消"，之后相机开机靠近不会自动连上；日志无残余 GATT 回调。
- 验收：≥1 台实机确认取消后无自动重连、无残余 GATT；与 retiredGatts 机制兼容。
- 依据：M2 设备页实现；AndroidBleTransport.connect 使用 autoConnect。



### 22. 复审遗留的测试强度与展示边界（0.2.1 复审 P3，不阻断）
- 前置检查"晚返回"测试：现有测试用可取消的 `CompletableDeferred.await()`，取消后旧检查已退出，没有制造"忽略取消后仍返回"的非协作检查；建议补一个先取消、再放行旧结果、断言零 claim/open 并可重连的用例。
- 诊断取消测试只覆盖 disconnect；建议补"同一 Ready 会话内换日/刷新后，排队扫描不再执行"的断言。
- JPG-only 下"无 JPG 且 RAW/HEIF 原件全部超限"的照片：格子仍显示原件大小+无 JPG 警示（NoJpeg），预览页回退原件计划为空显示"超限"并禁用下载；不会误下载也不误报已保存，属 JPG-only 批量与手动 Original 动作的语义区别，待决定是否对齐提示。

### 53. BLE 广播状态位（0x21/0x22/0x23）实机抓包验证与处境化引导评估
- 做什么：在调试构建中实机抓取 Sony `0x012D` 厂商广播负载（至少 α7 IV、α6700 等机型），核验配对位/位置联动位/Wi-Fi Handover 位的真实字节布局与 Android API 31/32 vs 33+ CDM 回调差异，评估是否值得接入“连接前处境化引导”。
- 验收：有实机抓包记录与可行性结论（做或放弃）；暂不直接修改生产扫描权限或 UI。
- 依据：whc2001 `PROTOCOL_EN.md`（未核实）、`DeviceAssociationUtils.kt`。

### 54. 选择模式悬浮栏格式 chip（仅固定格式用户）
- 做什么：评估为偏好设置非“每次询问”的用户，在网格多选底部悬浮下载栏提供临时格式覆盖 chip（不改全局设置）。
- 验收：明确是否需要（鉴于默认已为“每次询问”）；若实施，需保持悬浮栏窄屏不换行/不截断。
- 依据：`WifiPhotoBrowser.kt`、`WifiFormatPolicy.kt`。
