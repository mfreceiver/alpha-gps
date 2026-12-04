# AlphaGPS 首次配对、建联与握手（v0.6.5 实现规格）

基线为 main 的 `a79e9f1`，发布对照为 v0.6.4（`9c147bb`，versionCode 24）。
目标是在已有 CDM 关联上可靠地完成或退出首次配对，让用户能从设备页继续未完成的配对，
并在一次尝试结束后知道 BLE 卡在哪一步。此处的「就绪」指可以开始位置传输；
首个位置写确认、相机确认校时、照片传输就绪各有独立的完成条件。

下文「现状」以基线文件和两份现场记录为依据。「决定」及编号清单是下一阶段要实现的行为。
文件名均相对仓库，Android 类位于 `app/src/main/java/com/saschl/cameragps/`，
共享类位于 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/`。
同名设备页以 Android / 共享标明。测试文件沿用各自生产包，对应 app/src/test 或 sharednew/src/commonTest。
现场记录为 2026-11-30 同机同相机的 INFO 摘录，时间为日志原时间。

## 现状与可观察的边界

| 环节 | 已验证的入口、行为与出口 |
|---|---|
| 权限 | Android `CameraDeviceManager.kt:255` 的位置权限容器包住设备列表。列表检查精确位置、蓝牙连接及 API 33+ 通知权限，缺项显示设置入口（`DevicesScreen.kt:73–87,103–126`）。缺通知权限与 GATT 认证失败是不同事件。启动 location FGS 还有独立的位置权限检查（`LocationSenderService.kt:118`）。 |
| CDM | `DeviceAssociationUtils.kt:24–66,68–117` 以 Sony 厂商数据过滤，通过系统选择器返回设备。API 33+ 读 association，31/32 兼容 BluetoothDevice 与 ScanResult。新关联可能还没有 bond；重复扫描同地址另有清理逻辑（`ScanForDevicesMenu.kt:96–116`）。 |
| bond | 扫描结果与 `PairingManager.kt:139–151` 各自查一次配对；辅助函数在 adapter 关闭或不存在时直接返回 true（:33）。列表展示模型也可能填 true（`AssociatedDeviceCompat.kt:25–58`）。检查结果不能当成永久授权。 |
| 发起/结束配对 | `PairingManager.kt:59–112,159–251` 设置等待、调用 createBond，再由条件组合注册接收器，按地址接收 BONDED/NONE。false 或 NONE 显示失败，重试回到确认。等待中无应用时限，弹层禁止返回或取消（`PairingDialog.kt:59–77`）。 |
| 配对 → presence | `DevicesScreen.kt:150–163` 成功和取消都调 onDeviceAssociated。父组件插入启用记录，等 1 s 再开启 presence 并刷新列表（`CameraDeviceManager.kt:262–277`）。DAO 冲突忽略（`CameraDeviceDAO.kt:20`）；父组件也会根据关联列表插入记录（:139–150）。 |
| 列表生命周期 | 父组件恢复时重读系统关联（:171–184），单设备可自动进详情（:98–114）；待配对设备仅 remember 在列表（`DevicesScreen.kt:71`）。进详情、重建页面都有可能销毁列表内的配对 UI。 |
| 自动建联 | API 36+ 按 associationId 开始观察，旧版本按地址（`PairingManager.kt:258`）。CDM 回调经过总开关、位置权限及设备意图判断，出现启动带地址的服务，消失发送专门命令（`CameraDeviceCompanionService.kt:32–65,65–166`）。 |
| 其他入口 | Activity 恢复时给已启用的保存设备发连接命令（`MainActivity.kt:165–184`），无地址启动可批量连接（`ServiceShutdownCoordinator.kt:28–56`）。手点连接先持久化启用，再观察、再启动服务（共享 `DeviceDetailViewModel.kt:90–107`，Android `DeviceDetailServiceActions.kt:17–49`）。 |
| start command | `LocationSenderService.kt:333–365` 执行时重读 enabled，false 被挡；通知 presence 协调器，没句柄才发起 GATT，有已连接的 Error 句柄可重跑发现。unknown 记录按原策略放行（`DeviceDisconnectCoordinator.kt:40`）。processed start command 次数不能当物理连接次数。 |
| GATT | `AndroidBleTransport.kt:89–143` 缓存有句柄返回 Started；蓝牙关闭、未绑定、空 GATT、权限异常有失败分支。注册竞争的输家关闭新句柄。37+ 设置 LE、autoConnect、automaticMtu，mainExecutor 接回调；旧 API 指定 LE、1M、主 looper Handler。两条路径均允许长期等待相机。 |
| 连接 → 发现 | 成功回调请求 HIGH（`AndroidBleTransport.kt:372`），分配 connectionGeneration，存当前 MTU，进入 DiscoveringServices（`CameraSessionOrchestrator.kt:380–406,434–457`）。发现超时报 Timeout/DiscoverServices，其余失败报 GattFailure/DiscoverServices，撤销不生成错误。 |
| 握手 | `BleSessionCoordinator.kt:49–92,101–123,202–262` 依次发起可选 DD01 订阅、DD21 配置读、DD30 解锁、DD31 锁定、可选校时。同设备走一条队列，订阅入队后继续安排配置；缺 DD21 默认位置包不带时区/DST。无 DD30 直接去校时；仅缺 DD31 也跳过该步。 |
| 校时 | `CameraTimeSyncController.kt:135–224,266` 每会话首次读 CC0D。明确 false 或无 CC13 为 Unsupported；未知时继续。CC0E 订阅失败仍写 CC13；写结果即释放握手。之后等待相机应用结果最多 30 s，可报 Applied / Rejected / Unconfirmed；写失败报 Failed，定位仍可继续。 |
| 就绪 | 协调器发 HandshakeComplete 及 Transmitting。编排器检查连接需求、启动定位、通知校时控制器并刷新 DD32/DD33（`CameraSessionOrchestrator.kt:585–598`）。服务消费 HandshakeCompleted 后请求 BALANCED（`LocationSenderService.kt:272`）。连接间隔最终由平台与对端决定。 |
| 首包 | `LocationTransmissionManager.kt:87–105,123–157,171–237` 先尝试新鲜缓存，再等定位回调或定时发送；旧初始位置可丢弃。设备页分别呈现手机定位信号、写确认数、上次写入（共享 `DeviceDetailScreen.kt:119–128`）。入队与收到 ATT 写应答之间可能断连。 |
| 照片 | `CameraSessionOrchestrator.kt:221–231` 仅在 Transmitting 允许自动引导。Wi-Fi 控制已取得后，按缓存决定是否排队请求 MTU，再交给 `SonyWifiBootstrap.kt:29–40,64–179`。CC09 可选，视状态写 CC08，读取 CC06/CC07、可选 CC0C；45 s 是 bootstrap 自身预算，前置 MTU 排队时间另计。 |

### 现场证据及推断

| 现场事实 | 影响、置信度与待区分原因 |
|---|---|
| v0.6.3，10:17:17.618 CC0D=144，10:17:19.657 CC09=144；10:17:20 起 CC06 先 157 后 144，各次缓存 23。第二次尝试持续至 10:19:14.819 取消。 | Wi-Fi 启动已被接受，但应用始终没取到凭据（高）。取消与引导自身 45 s 到期要分别记录。 |
| v0.6.4，12:35:42.493 MTU=517，12:35:46.613 CC09 state=2，46.854 取得连接信息，49.973 会话就绪，50.089 读到目录。 | 同机上的显式请求已恢复此场景（高）。此摘录没有抓取链路包，对某次 144 是首读还是续读，只能推断。 |
| 12:35:36.479 发现完成，36.816 DD01 失败，41.158 CC0D=144，41.272 握手完成，41.316 相机确认校时。 | 精确的发现→完成差值为 4.793 s，v0.6.3 对照为 0.691 s。DD01 告警到 CC0D 回调间约 4.34 s；归因给 DD01、配对重试、调度或任一 GATT 操作的置信度低。 |
| 12:35:41.278 旧位置被丢弃，41.288 启动定位；46.292 起每 5 s 无定位。 | 当时缺可发送的位置（高）；摘录不能推出定位权限、环境或提供器的具体原因，亦不能推出首包时延。 |
| 两份日志没有系统 build 信息；第二份显式请求前缓存仍为 23。 | 小米为 API 37 是现场背景推断（高）；自动协商未执行、未回调或被 OEM 改写，日志无法区分。 |
| 代码中接收器依赖 isPairing 重组，超时前也没有主动核对 bond。 | 回调先于接收器、恢复时路由丢失或一直停在等待页均有代码路径（高）；现有两份日志没有记录首次配对，发生频率未知。 |

Android 公共 API 以整项 readCharacteristic 读取。Android 14 起首个 MTU 请求采用 517，
实际值取决于协商。Android 17 参考实现经功能开关下传 automaticMtu，
preferredMtu 的包名策略另行处理。已有协商可以返回当前值，进行中可等待；
相机固件和 OEM 行为仍须实测。[公共 API](https://developer.android.com/reference/android/bluetooth/BluetoothGatt)
、[BluetoothGatt.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-17.0.0_r1/framework/java/android/bluetooth/BluetoothGatt.java)
、[GattService.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-17.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattService.java)
、[连接与 MTU 状态处理](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-17.0.0_r1/system/bta/gatt/bta_gattc_act.cc)。

ATT MTU 为 23 时，首个 22 字节满响应可触发 Read Blob，即使值恰为 22 字节。
首次续读的 Attribute Not Long (0x0B) 有成功收尾路径，其他错误可使整读失败。
0x90 / 0x9D 落在应用错误区间，相机返回的解释为中置信度；把 0x9D 解作「热点未就绪」仅为低置信度。
实现不可据这两个值写出机型通用的协议状态或分支。[AOSP 客户端长读](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-17.0.0_r1/system/stack/gatt/gatt_cl.cc)

## 本补丁的决定

### 配对交接与恢复

一个 CDM 关联在系统中已经存在，即使用户稍后取消系统配对。取消保留关联、名称和设置。
应用确认绑定成功后才从此次配对发出后续动作。保留 Activity、启动广播和 CDM 的原有独立入口；
服务再次校验 bond 与 enabled。这里的「一次」以 UI 尝试为单位，平台照常可能投递多个 start command。

首次成功沿用「保存 → 开启观察 → CDM 出现 → 服务」；删除无协议依据的 1 s 延时。
不额外从成功回调启动 FGS，避免在系统弹窗、Activity 刚退后台或用户刚断开时竞争。
presence 没有及时报告时，前台用户可在详情手点连接，直接走已有服务入口。
去掉固定等待能否改善首连耗时属于待真机验证的预期。若旧设备注册观察确实失败，
记录出现在哪个 API 调用及关联是否已存在，再针对失败处理；不凭时间推断注册成功。

BondLost 的修复入口选在详情现有「连接」按钮；从列表进入详情、只有一台时自动进入详情均可用。
用户明确点击才允许恢复 deviceEnabled。相机的认证错误用现有故障排查与有限重试；
不自动删系统配对、不要求用户为了重新绑定先删除相机记录。

### 连接、握手与 MTU

- autoConnect 等待沿用系统策略；服务已包含等待句柄的去重。视图模型的 CONNECT_SETTLE
  是按钮交接时间，并不会取消 GATT。相机可能长时间离线，为它加硬截止会破坏原有靠近即连的行为。
  连接中用户点取消只中止本次尝试：不写 Disconnect、不提升 intentVersion、不停 presence；同一次
  设备页停留内抑制自动重连，下次进入照常自动连接。已就绪的连接不因晚到的取消被关闭。
  连接、发现、握手错误保留已有 stage/reason 与设备页提示。
- DD01 普通失败仅记录，启动时收到相机禁用通知仍继续握手。DD21 有特征但普通读失败时
  编排器重试一次，再失败进入 Error；注释虽提 133，实际分支匹配通用 Failure。
  认证错误重试计数是当前连续失败计数，成功回调可能清零，不能声称整场会话最多三次。
  Android 首次延时 0，随后 3 s，超出策略报 AuthenticationFailed/Handshake。
  依据为 `CameraSessionOrchestrator.kt:461–562`、`PairingRetryPolicy.kt:16`、`AppServices.kt:60`。
- DD30/DD31 普通写失败在 `BleSessionCoordinator.kt:105–113` 直接返回。
  DD21/DD30/DD31 采用 fire-and-forget，队列发起失败或超时可能没有 transport 回调推进握手。
  第 4 项处理已匹配的普通写失败；无回调路径单列后续，其恢复需要解决同 UUID 晚回调归属。DD01、CC0E 和 CC13 各按现有降级规则。
- 队列操作/发现/MTU 分别用 15/30/3 s（`BleOperationQueue.kt:267–273`）。
  这些时限针对开始执行后的操作。此次没有足以重新标定时限的现场分布。
- 保留 API 37+ automaticMtu。显式请求仍仅在照片准备时按缓存 unknown 或 <68 请求 517，
  请求无回调按队列 3 s 释放，普通失败也继续原引导。真实协商值只来自成功回调；
  时限不含前方排队时间（`AndroidBleTransport.kt:29–34,268,394`）。
- 选择不在发现前或 CC0D 首次失败后补请求。纯 GPS 现场已回退成功，前移请求会增加一个
  串行操作，可能等满 3 s，且未证实大 MTU 能修复这个相机的 CC0D。
  若未来确认 CC0D 误判影响时间写入，再单独比较限定条件的补请求与现有回退。
- HIGH 到 BALANCED 仍以握手完成为界。手机无新鲜 fix 时显示现有定位信号与写入状态，
  不延迟 Transmitting、不构造空位置、不弹错误、不唤醒 Wi-Fi。保留缓存新鲜度与写确认计数。

## v0.6.5 编号实现清单

### 1. 单一 bond 检查与有界配对等待

**位置与接口**　Android `ui/pairing/PairingManager.kt:33–112,124–251`、
`PairingModels.kt:5`、`PairingDialog.kt:48–77`、`ui/device/ScanForDevicesMenu.kt:96–116`。
将扫描成功的新关联统一交给配对流程；保留重复关联分支。移除双重 isDevicePaired。
新增内部 `readBondState(context, address): PairingBondState`，枚举
Bonded / Bonding / Unbonded / BluetoothOff / PermissionMissing / Unavailable。
检查权限、adapter、开关和目标设备 bondState；权限被撤回捕获 SecurityException；
地址无效或无适配器返回 Unavailable。列表展示快照不参与任何操作判断。

**状态与副作用**　成功、取消、失败有独立出口。以地址与尝试序号标识 UI owner；
Android 平台回调仅作为「重新读取当前 bond」的信号。注册后立即读取一次，再开放确认。
确认时再读取：Bonded 直接完成，Bonding 观察现有尝试，Unbonded 才调用 createBond。
接收器先注册，createBond 返回 false 时重查一次，能继续 Bonding 或确认 Bonded，
否则显示可重试失败。初始 Unbonded 只显示确认；等待中目标从 Bonding 到 NONE
（或系统明确发送目标 BOND_NONE 结束事件且重查仍为 NONE）才按失败处理。

使用组合生命周期绑定的 effect 及可测试的小型内部状态对象；终态先原子地消费再派发回调。
设备切换、取消、页面销毁时退休 owner、注销接收器、取消计时；忽略晚到的旧定时器和其他设备广播。
重复点击、重组、重复 BONDED 不得重复启动 bond 或完成交接。禁止在 LaunchedEffect 中再向独立 scope 转交这项检查。
等待上限默认 60 s（产品默认值），到期重查一次，已绑定则完成，其余显示「配对尚未完成」及重试/取消。
重试只在用户点击后重新采样，若系统仍 Bonding 则继续观察。等待中允许退出本地等待，
不调用隐藏的 cancelBondProcess。系统拒绝与用户在系统窗口取消通常都只剩 NONE，不声称能区分。

**文案**　沿用 CapsuleDialog；关闭蓝牙提示开启蓝牙，权限缺失指向现有应用权限设置，
目标不可用提示返回设备页重试。复用资源优先；新增文案仅放 sharednew 的
`composeResources/values/strings.xml` 和 `values-zh-rCN/strings.xml`。
应用主动取消写 Cancelled，广播失败写 Failed。两者均不调成功出口。

**依赖与测试**　无前置。Android JVM `ui/pairing/PairingAttemptTest.kt` 用假 bond 读取、
接收器、调度器和回调驱动生产逻辑。用例
`disabledOrDeniedNeverCompletes`、`listenerInstalledBeforeSynchronousBond`、
`existingBondingDoesNotCreateAgain`、`deadlineRereadsBeforeFailure`、
`cancelAndSwitchIgnoreLateEvents`、`retryAfterNoneCompletesExactlyOnce`。
验收为成功回调必须有该地址本次 Bonded 观测，其他终态零次，虚拟时间到期可离开。
风险是慢设备还在系统配对时本地先结束；重新进入可接管在途或已完成的 bond，60 s 可独立调整。

### 2. 首次配对只在成功时开启观察

**位置与接口**　Android `ui/device/DevicesScreen.kt:71,129–163`、
`CameraDeviceManager.kt:98–114,139–150,171–184,254–278`。把 pending 地址及请求来源提升到
CameraDeviceManager（rememberSaveable 存地址/来源，设备对象根据 CDM 重建，31/32 以地址解析）。
系统选择器刚返回、列表尚未刷新时保留返回的设备，刷新后按地址替换。配对叠层独立于列表/详情切换，
明确取消清空 pending；进程恢复只核对当前关联及 bond，不自动重发 createBond。

将取消出口改为「清 pending、刷新关联列表」。保留既有系统关联，
不从取消出口执行成功处理、重启服务或修改已有 enabled。被启用的旧记录依旧受原有自动连接策略管理；
本地取消配对与设备页的「取消连接」都不改写持久化意图；后者只中止本次尝试，二者含义不同。
成功出口 `finishAssociatedPairing(device)` 先消费该次 UI 结果，按现有 IGNORE 插入，再读取实际 enabled。
若记录仍存在且启用、关联仍匹配、总开关开，调用现有 startDevicePresenceObservation 一次并刷新；
实际值 false 或记录消失必须跳过。关联以执行时系统快照为准，API 33+ 同时核对 id，避免删除后同地址重新关联。保留手动断开/删除优先级，异步挂起后复核，
检查与观察调用在主线程串行提交，并用现有断开/停止观察流程处理随后的用户动作。
取消或重新绑定均不得隐式覆盖旧记录的名字或设置。观察因权限或关联变化失败要结束 UI 等待并提示
可在设备页点「连接」重新尝试；协程取消向上传递。仅从配对交接移除 delay(1000)。

**依赖与测试**　依赖 1。Android JVM `ui/device/AssociatedPairingHandoffTest.kt`，
使用生产交接函数、假 DAO/观察/刷新动作验证
`cancelOnlyRefreshesAssociation`、`bondedStartsObservationAfterInsert`、
`disabledOrRemovedWhileSavingSkipsObservation`、`failedObservationLeavesManualConnectAvailable`。
验收为同一结果最多一次注册，恢复/路由切换不丢正在等待的目标，
取消后能从同一关联重试。副作用风险集中在列表自动导航和系统注册时机，需真机覆盖。

**审阅后修订（2026-11-30）**　相机的记录只在两个入口创建：首次配对成功的交接（`finish` 的
IGNORE 插入，启用）与用户在设备页显式点「连接」（既有 `viewModel.connect`，先持久化启用）。
设备列表只按 CDM 关联构建，不再随关联自动插入启用记录；打开设备页（含单相机自动进入）不建记录，
有关联无记录的相机按关联名显示、保持活跃为关、读作未启用，「连接」仍可点。
重命名、保持活跃等纯设置在记录不存在时建 `deviceEnabled=false` 的记录，手动断开同样只建停用记录。
取消首次配对因此不留下启用记录，应用恢复时不自动连接；已有记录不受影响。

交接前先用「当前系统关联」核对「原请求身份」：请求创建时固定关联身份（API 33+ 存 association id，
31/32 只用地址，`PendingPairingRequest.associationId`）。关联不符（已移除、被同地址的新关联替换、
或读不到）不入库、不观察，结果为 `AssociationChanged`；入库之后、观察之前再核对一次，其间无挂起。
选择器返回的对象只作列表匹配前的后备，列表首次匹配后即撤下；待配对相机按该身份解析，对不上即请求失效。
已结束的交接（失败出口同样）尽力刷新关联列表，刷新失败只记日志并照常收起等待；取消出口先清请求再刷新。
新记录在最后一次身份核对之前先以停用状态写入，核对通过后才做条件启用（仅当该行仍是本次创建的占位状态）；核对失败则保持停用。启用不得覆盖其间用户的显式连接、重命名/保持活跃、手动断开或删除，旧交接结束后没有新增自动连接资格。

**补一次启用后的身份核对（2026-12-01）**　条件启用提交之后再读一次当前关联（`AssociatedPairingHandoff.kt`
的 `handOver`）：已不是本次确认的关联时，把这次启用退回去（`setDeviceEnabled(false)`）并按
`AssociationChanged` 结束交接，不登记观察——行以地址为键，留着启用就等于给旧关联留了自动入口
（前台恢复按地址给启用行发连接命令）。撤回用无条件停用：同一窗口里用户显式点「连接」写下的启用与
本次启用无法区分，会一并撤回，此时用户再点一次「连接」即可。
占位插入之后由用户完成「连接→断开」的极窄窗口（行回到与占位相同的 SQL 形状）在现有 schema 下无法
用 SQL 区分：交接仍可能再启用一次并登记观察，但这时的关联身份已确认，不会为被替换的关联登记。这两处
窗口都需要用户在几十毫秒内完成操作，配对弹层是模态的，实际不可达；作为真机确认点列入待办。

**等待中撤权与选择器后备的生命周期（2026-12-01）**　`PairingAttempt.resume()` 在等待中也重读 bond，
但只用于发现「读不出」的阻塞态（蓝牙关、权限缺失、目标不可用）并转到对应提示步骤；仍是
bonding / bonded / unbonded 时行为不变，结束仍由广播与期限决定。期限回调同样保留阻塞原因，不再把
`PermissionMissing` 归入 `Incomplete`：用户看到的是授权入口而不是「重试」。宿主把「关联列表是否被权限
阻塞」并入 `surroundingsChanged`（`CameraDeviceManager.kt`），列表转为阻塞时即通知当前尝试；恢复后
同一请求继续。系统选择器返回的对象只在「列表尚未就位」期间作为后备（`pickedCameraStateOf`）：列表首次
读到本次关联（`Listed`）或被同地址的另一个关联替换（`Replaced`）都立即撤下；后者让请求按「关联已替换」
结束（`LostRequest.Camera`），不再被旧对象掩盖。

### 3. 设备页「连接」可恢复未绑定设备

**位置与接口**　共享 `ui/device/DeviceDetailScreen.kt:245` 为现有连接按钮增加可选
`onConnectRequested: (() -> Unit)? = null`，为空沿用 viewModel.connect；
Android `ui/device/DeviceDetailScreen.kt:48,132` 接入按地址的前台配对请求。
点连接先用第 1 项读取真实状态。已绑定沿用手动连接；未绑定、绑定中分别提供确认或接管等待。
只在本次显式连接完成绑定、仍属当前详情 owner 时调现有 viewModel.connect(id) 一次；
取消、离开详情、目标移除不恢复启用。配对因自动路由切换的处理只适用于第 2 项的新关联来源。
蓝牙关闭/权限缺失显示对应提示，恢复后由用户重试。照片按钮、自动重连、服务回调均不弹配对窗。

更新两种共享语言中现有 ble_failure_bond_lost（英文 :674、中文 :646），提示
「在相机上开启蓝牙配对模式，然后点此页的‘连接’重新配对」。原先详情展示原因但直接连接会再次被
transport 的 BOND_BONDED 门槛拒绝；列表的已保存卡也没有独立 tap-to-pair 动作
（`AssociatedDevicesList.kt:81–85`）。认证重试耗尽仍走已有限次提示/排查页
（`CameraDeviceManager.kt:127–137,311–340`）。

**依赖与测试**　依赖 1、2；首次成功与手动成功只分派各自的出口。Android JVM
`ui/device/DeviceConnectPairingTest.kt` 用例 `bondLostRepairsSameAssociationBeforeConnect`、
`alreadyBondedConnectsDirectly`、`cancelOrLeaveKeepsDisabled`、`autoEntryDoesNotPrompt`。
验收为同一关联能重新配对、按钮无需二次点击、无后台配对弹窗。风险为详情销毁时晚回调恢复已断开设备；
owner 退休用例须制造晚到的成功。UI 接线可独立回退，服务端依然要求有效绑定。

**审阅后修订（2026-11-30）**　设备页「连接」触发的配对在重连前同样核对「当前系统关联」与
「原请求身份」：关联已移除或被同地址的新关联替换时不再连接、不恢复 `deviceEnabled`，
结果为 `ConnectManually`（日志 `Pairing handoff of a Connect request ended: association changed`），
由用户再点「连接」。先刷新关联再 `reconnect()`，刷新失败不阻塞重连。
读取关联时，关联身份（CDM 的 id 与地址）与蓝牙元数据（名称、已配对）分别对待权限：
缺少附近设备权限时读取不抛异常，关联读为空列表，名称或配对状态读不到按未知处理（不当作「未配对」）；
缺失的权限由配对请求自身的 bond 读取以 `PermissionMissing` 提示，系统选择器的结果同理。
第 2、3 项均不得绕过「保持断开」意图，只有用户在设备页显式点「连接」才恢复 `deviceEnabled`。
设备页状态卡、设备页 Ⓘ 弹窗和列表 ⓘ 弹窗的「连接」都经各自的 gate（同一相机、同一规则）；照片传输入口不弹配对，且只对已启用的相机发起直接连接：记录停用或无记录时只提示用户先点「连接」，不改 `deviceEnabled`、不注册 presence、不启动服务。
Connect 请求配对成功后弹层自动收起并直接连接，不显示「配对完成」；首次配对成功仍显示结果，需手动连接的结果仍保留。

两处连接 gate 按关联身份（id + 地址）重建：已绑定的直连分支在判定前先核对系统当前关联，同地址的新关联或已移除的旧关联既不直连也不发起配对，由刷新后的页面或列表重新发起。页面 presence 的启动/停止在调用时重新读取当前关联身份，不长期持有创建 ViewModel 时的设备对象。

关联读取返回可区分的「成功读到的列表」与「权限缺失」：权限缺失时保留原列表与原请求，配对提示仍是 `PermissionMissing` 并提供授权入口，授权后在同一关联继续，而不是把读不到当成相机已移除。交接已发布的结果（如 `ConnectManually`）独立于旧关联对象显示；交接抛异常退出时同样尽力刷新列表，协程取消仍向上传递。

**连接闸按三态判定关联（2026-12-01）**　`DeviceConnectGate.kt` 在点击时把系统当前关联分成三态：
仍匹配（`AssociationState.Current`）、已移除或被同地址替换（`Changed`）、读不出（`Blocked`，附近
设备权限缺失）。只有 `Current` 才由 bond 决定直连还是配对；`Changed` 不动作，交给刷新后的页面或列表；
`Blocked` 只进入提示路径（配对请求自身的 bond 读取给出权限提示与授权入口），**即使 bond 读到 `Bonded`
也不发连接**——此时没有任何东西确认该地址上的相机仍是本页的关联。授权返回后同一请求继续，交接时的
关联身份核对照常执行。设备页与列表 ⓘ 弹窗的两处 gate 用同一规则。

**自定义名与 `N/A` 占位（2026-12-01）**　详情读取名称时一并取 `deviceNameIsCustom`
（`DeviceDetailStateStore.kt` 的 `load` 与 `storedName`，数据源换成 `getStoredDeviceName`）：只有
「未自定义且等于 `N/A`」才回退关联名，用户把相机改名为 `N/A` 后立即显示与重新进入页面都显示 `N/A`。
Android 侧用既有的 `getAllCameraDevices` 取整行（相机行很少），不改 Room 列、不加迁移。

### 4. GPS 握手写被拒时退出等待并允许重试

**位置与接口**　共享 `bluetooth/session/CameraSessionOrchestrator.kt:317–350,461–477` 与
`bluetooth/coordinator/BleSessionCoordinator.kt:101–113`。复用 transport 路由前由
queue.onTransportEvent 返回的 completedOperation。对 DD30/DD31，只有匹配当前
BleOperation.Write、载荷为 GPS_ENABLE_COMMAND、phase 分别为 EnablingGps / LockingGps 时，
才把普通失败交给新增内部 `onGpsSetupWriteFailed(identifier: String)`，由它 emitPhase(Error)。
编排器已有 Error 映射会设置 GattFailure/Handshake。AuthError 仍先走原重试分支；
成功回调沿用原状态机。取消、未匹配、DD30 release 及别的 UUID 不走新失败出口。
定位写确认仍由现有 queue observer 统计。若阶段事件异步投递，测试应驱动真实队列和 phase 收集，
避免只用直接赋值的 phase 测试掩盖先后顺序。

用户在已有已连接的 Error 句柄上点连接，走 retryDiscoveryAndHandshake 重新发现。
此处已有失败应答，队列可以推进。缺回调导致的 Timeout 和 NotInitiated 当前不会作为
CharacteristicWritten 抵达此入口。本补丁不引入新的句柄退休方式；未结束的连接仍可从设备页取消后重连。

**依赖与测试**　独立于 1–3。共享 `bluetooth/session/CameraLocationLinkingTest.kt` fixture
驱动正常调用入口，用例 `rejectedUnlockAndLockReachHandshakeError`、
`retryAfterRejectedLockRediscoversAndReachesReady`、
`releaseOrUnmatchedFailureDoesNotAbortSetup`、`authFailureStillRetries`。
验收为普通失败不再永久显示正在连接；匹配失败不会完成握手，后续一次显式重试可成功。
风险是误把共享 DD30 的非握手写归入错误；用释放命令的反例把守。该分支可独立回退。

**审阅后修订（2026-11-30）**　重复回调不再重复匹配：队列只在回调真正完成等待时返回匹配的操作（`Matched`），
操作已有应答而 lane 尚未清掉它时到达的同 UUID 回调作为重复回调（`Duplicate`）单独返回，编排器对整条事件忽略：
既不进入拒绝判定，也不会把一次成功的解锁/释放写当成第二次应答推进握手（此前 DD30 成功后紧跟一条同 UUID 的失败回调
会被当作拒绝写入而进入 Error，紧随的同 UUID 成功回调则会再解锁一次并多写一条 DD31）。两者都与未匹配回调
（`None`）分开；释放命令的过滤仍只看匹配到的操作。旧回调遇到新发起的同 UUID 写仍是上文
单列的后续问题，未处理。回归反例改为单一变量：LockingGps 期间未匹配的 DD31 失败只改变「是否匹配」，
与解锁写同 UUID、同阶段但载荷不同的写入只改变「载荷」；释放命令的反例由更早的共享特征过滤把守，
不再充当载荷检查的证据。纯 GPS 用例让假传输在 wifiMtuRequest 返回 517，并驱动首个位置写确认后再
断言零 RequestMtu；晚 MTU 事件反例的通用读改为 CC09。

**审阅后修订（2026-12-01）**　DD30/DD31 的成功分支与失败分支一样，先要匹配到队列交回的握手写：
同特征、载荷为 `GPS_ENABLE_COMMAND`、当前阶段正是该步写出的阶段（EnablingGps / LockingGps）。
解锁或释放写已应答、lane 清掉它之后才到达的同 UUID 成功不再算一次解锁/锁定应答，不会多排一条
DD31；解锁成功本身也照此判定。新增用例在两次应答之间插入 `runCurrent()`，覆盖 lane 已清除的
路径：晚到的释放成功、晚到的解锁成功。

### 5. 每次尝试一条本地诊断摘要

**位置与接口**　共享 `CameraSessionOrchestrator.kt:434,585`、`CameraTimeSyncController.kt:158`、
`BleOperationQueue.kt:86–110`、`remote/wifi/SonyWifiBootstrap.kt:39–60,140–180`；
Android `AndroidBleTransport.kt:504` 已输出原始失败码及缓存 MTU。
在现有日志内实现两种独立作用域，各用进程内递增编号及单调时钟，
无持久记录、无上报，无每个轮询一条的新 INFO。

- BLE 从本轮发现开始到 Ready / Error / Cancelled（含断连或替换）最多一条。
  定长字段记发现、DD01、DD21、DD30、DD31、CC0D、CC0E 订阅、CC13 写的完成时间相对起点毫秒；
  跳过标 missing 或未执行，重试仅计次数并保留末次结果。字段标明是完成偏移，连续偏移差含排队时间。
  CC0D 规范化为 missing / readFailure / malformed / supported / unsupported / timeout。
  CC0E 的应用结果沿用独立的现有日志，无须延迟 Ready 摘要。
- Wi-Fi 从一次 prepare 调用到退出最多一条，保存末阶段（MTU/status/start/ssid/password/bssid）、
  结果、CC06/07 各自 readFailure 与 parseFailure 次数（饱和至 255），缓存 MTU 或 unknown。
  操作已成功但载荷解析为空或最终长度不合法记 parseFailure；发起失败、超时、取消各自有结果。
  调用方取消要重抛 CancellationException，自身 45 s 到期标 timeout；按现有返回值/异常契约退出。
  用户明确取消只在控制器有 Requested 依据时标 userCancelled，普通协程取消标 cancelled。
  本地配对成功/拒绝/取消另复用 UI 的终态日志，一次一条；系统 BOND_NONE 不冒充用户主动取消。
- 以内部 `finish(outcome)` 一次性封口；在 coroutine finally 和正常结果都可能触发时测试仅消费一次。
  owner 退休时清空；两个设备或连续两次 Wi-Fi 尝试不得串计。复用旧 probe 日志，
  不往摘要传原始 ByteArray、异常消息、设备名、地址、SSID、密码、BSSID、坐标、凭据长度或包内容。
  记录枚举而非结果对象的 toString。原始 Android status 仍从既有失败行与时间戳关联，
  不为复现 144/157 改公共 GATT 结果类型。

**依赖与测试**　BLE 部分消费 4 的终态。以 (identifier, connectionGeneration, 本轮发现序号) 保存摘要 owner；同句柄重新发现也分配新序号。共享 `bluetooth/session/BleAttemptSummaryTest.kt`
用假时钟验证 `readyAndCleanupEmitOnce`、`twoDevicesAndRetryStaySeparate`；
`remote/wifi/SonyWifiBootstrapTest.kt` 验证 `rejectedReadAndMalformedValueCountSeparately`、
`timeoutDiffersFromCallerCancellation`、`summaryExcludesPayloadEvenOnFailure`。
注入日志接收函数，断言字段白名单和行数，100 次轮询仍只有一条新增摘要。
不改 45 s 预算、轮询、异常映射或日志级别默认值。单独撤回日志接线不影响协议。

**审阅后修订（2026-11-30）**　BLE 摘要按轮次归属：队列为每个交给 transport 的操作发放令牌，发起时的
轮次持有该令牌，完成通知带回同一令牌；传输结果在匹配成功的那一刻同步记录（不再等 worker 恢复），
超时与未发起按发起时绑定的轮次归属，封口时忘掉该轮次尚未回报的操作。被替换轮次的晚到超时既不计入
新一轮的重试也不改写其结果；应答紧接连断连时该步记为已应答而非 pending。摘要 sink 与队列观察者
抛出的异常（含 CancellationException）在同步诊断调用边界吞掉，不改变协议控制流，真正的调用方取消
仍在准备协程边界重抛。Wi-Fi 早退原因在预算块退出后统一封口一次。用户取消标记的来源是照片连接
叠层的取消按钮：控制器在取消当前 job 之前告知准备层，仅该路径的 Wi-Fi prepare summary 以
`end=userCancelled` 结束（仅此一路径）。准备协程被取消——Back、返回或离开页面、退后台策略、
服务关闭、控制器关闭等——为 `cancelled`。准备期间 BLE 链路物理掉线不是取消异常：在途操作由拆掉的
lane 以 `BleOperationResult.Cancelled` 值交回，引导随后自行检测到链路已断，以 `end=linkLost`
封口（既有业务路径，等待 SSID/密码等步骤期间都走这里）。找不到在途准备的标记随即丢弃。

**审阅后修订（2026-12-01）**　排队中的发现按入队时的轮次归属，而不是发起时：发现操作在
`queue.execute` 时携带其轮次标记，队列在把它交给 transport 之前复核该轮是否仍是当前轮。轮次已被
替换的发现以 `Cancelled` 只交回原调用方并静默丢弃，既不会作为新轮的发现计一次完成，也不给新轮
加一次 retry。拆 lane 时的 `Cancelled` 同理只属于等待方：worker 不再把该值交给通用报告，观察者
收不到这条 finish，每个令牌仍至多一次报告。Wi-Fi 终态按阶段区分：SSID/密码轮询期间链路消失为
`linkLost`；`WIFI_ON` 写等待期间掉线由拆掉的 lane 交回 `Cancelled`，写未记为已接受，准备以
`startFailed` 封口；凭据已读齐、只剩 BSSID 读时掉线仍带空 BSSID 返回，并以 `ready` 封口。
已知局限（本轮不改行为，待真机确认）：同一 pending MTU 窗口先收到 `MtuChanged` 失败、再收到成功时，
第二条按 `Duplicate` 忽略；Android transport 已按成功事件更新自己的缓存，而用于展示与摘要的
registry MTU 仍可能停在旧值或失败。

### 6. 版本与回归门禁

位置为根 `gradle.properties:27`，实现通过评审的同一补丁将 alphagps.versionCode 从 24 改为 25。
发布名称由已有脚本注入 v0.6.5。依赖 1–5，无新的版本解析接口或单测；
沿用发布脚本对 code 单调性和 APK manifest 的断言。开发验证命令：

```sh
./gradlew --no-daemon :sharednew:testAndroidHostTest :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin
```

现有 WifiMtuRequestTest、GattConnectionRegistryTest、PendingHandleRetirementTest、
BleOperationQueueTest、CameraTimeSyncControllerTest、CameraLocationLinkingTest、SonyWifiBootstrapTest 均须通过。
补两个回归断言：纯 GPS 全流程没有显式 RequestMtu，CC0D 失败仍可确认校时；照片准备无 MTU 回调
3 s 后仍尝试引导，晚 MTU 事件不能完成 CC09 读。位置为 CameraLocationLinkingTest 的传输替身与
BleOperationQueueTest 的匹配测试。宿主通过只能证明调度契约；真机验收单列如下。

## 真机验收与复盘方法

| 场景 | 采集点与通过条件 |
|---|---|
| 小米与一台 API <37 手机，各做首次配对 | 记录实际系统版本、相机型号和固件。新关联→系统配对→详情→发现→握手。另测先在设置中配好，只完成一次交接。前后台返回、旋转和单设备自动进详情不吞掉进行中的请求。 |
| 蓝牙关、授权撤销、拒绝、取消、无广播 | 应能退出并在同一关联重试；无假成功。配对中关闭蓝牙再打开，模拟本地超时后系统晚报成功；用户明确再连时读取真实状态。 |
| bond 消失、相机离线 | 详情点连接→相机进入配对模式→完成后可用。已有手动断开状态在主动连接前持续有效。相机不在范围时点连接再取消，随后开机靠近，检查没有残余 GATT 或自动连接（todo #11）。 |
| 握手慢 | 两机分别保留至少三次冷连与一次重连的发现完成、各阶段完成偏移、握手结束时间。先由摘要定位相邻完成点间最大间隙，再开 DEBUG 核对该步 enqueue / initiating / 回调、auth 重试与发现耗时。采不到回调就记录未知。 |
| 纯 GPS | 两机都不进照片传输。对照 v0.6.3/0.6.4 的发现→Ready、Ready→新鲜 fix、fix→首个位置写确认。旧 fix、室内无 fix、移至有定位环境分别记录。无定位期间 BLE 可就绪，不能把等待 fix 计为握手变慢。 |
| Wi-Fi | 两机测从纯 GPS 转照片，缓存低时请求 MTU；记录实际值、CC09、CC06/07 最终结果、网络批准、PTP ready、相册可浏览。旧机即使 MTU 小于 517 也按实际结果判定。取消重进须是新的尝试。 |
| 生命周期 | Home/锁屏/切应用/划卡/根页 Back 保留有需求的 BLE/GPS/FGS。Wi-Fi 后台仅已接受下载可保留且有 30 分钟上限；划卡/根 Back 立即取消 Wi-Fi。手动断开、presence 消失/退休、AppExitGate owner/epoch 仍由原路径处理。 |

## 待真机数据后再做的增强

- 要覆盖 DD21/DD30/DD31 队列 NotInitiated / Timeout 无 transport 回调的路径，需把握手操作改为单一结果消费者，先验证晚回调隔离。平台回调没有应用请求序号，同句柄超时后重发同 UUID 可能误配；旧句柄退休、新句柄重连及旧回调过滤需成套测试。
- 若仅在个别设备确认 CC0D 的读取结果影响功能，再实验「首次 CC0D 失败且缓存低才请求一次」；
  比较成功率、握手与首包延迟。当前两段日志不能估计性能或可靠性收益。
- 若长时 Connecting 经常引发困惑，可加慢连接提示与排查入口；先采样，不设自动断开超时。
- 首包分解若反复显示定位等待占主导，再评估去重现有每 5 s 警告及「等待手机定位」文案。
- 只有固定阶段稳定复现慢响应才评估连接参数或超时。需要精确区分 Read/Read Blob 时用脱敏的本地链路抓包，
  不把原始 HCI、校时包或凭据加入常规运行日志。
- 不扩展扫描权限，不使用未核实的 Sony 广播位推断配对模式，不实现手动 offset 长读，
  不将串行 GATT 并行化，不按 OEM 名称分支，不引入另一个 BLE 服务或全局 watchdog。

## v0.9.x 之后的连接所有权：请求、意图与回执

v0.6.5 之后的复盘（v0.9.0 期间的一次架构审阅，文件按约定交付后已删除）指出
「谁可连接 / 谁可写会话 / 谁计时 / 谁记录」缺少共同契约。v0.9.0 之后这批改动把这三层收进一套入口：

| 层 | 位置 | 职责与验收 |
|---|---|---|
| 请求 | `app/src/main/java/com/saschl/cameragps/service/coordinator/DeviceConnectionRequests.kt` | 每个入口（`DeviceConnectionSource`：Connect / Disconnect / Photo / Pairing / Presence / PresenceLost / Resume / Boot / KeepActive / Legacy）携带来源、`id` 与关联 id；提交前重读关联、bond、`intentVersion` 并逐项复验；配对占位以 `pairingOwner = "<associationId>/<id>"` 标记。 |
| 意图 | `sharednew/.../database/devices/CameraDeviceDAO.kt`、`LogDatabase` v9 | `setDeviceEnabled` 只在值变化或占位未撤回时递增 `intentVersion`；`enablePlaceholder` / `withdrawPlaceholder` 按预期版本与 owner 条件更新，旧交接无法覆盖较新的用户操作。8→9 自动迁移保留旧行与设置。 |
| 服务 | `app/src/main/java/com/saschl/cameragps/service/coordinator/ServiceConnectionRequests.kt` | 按 startId 守卫每次分发；开机批量逐台提交同类请求，复用已有句柄；全部未受理且无连接或 keep-active 需求时才停服。 |
| 回执 | `sharednew/.../ui/device/DeviceConnectionReceipt.kt`、`DeviceConnectionRequests.deliver/serviceConnect` | 回执区分新建 / 加入 / 被拒（带原因）与唯一终态；页面不再用 `attemptSeen` 或 8 s/6 s 兜底猜阶段；`abandon()` 只取消本次等待。照片入口的 30 秒闸与文案不变，就绪事件按请求 id 消费一次、离页作废、旋转保留。 |
| 回放 | `app/src/test/java/com/saschl/cameragps/service/coordinator/ConnectionReplayTest.kt` | 固定种子 × 长度的跨层序列检查 ATT 串行、过期请求零副作用、每轮一次终态、资源释放、回执与导航归属；失败时输出最短事件子串与复现命令。 |

链路代次（v0.10.0，原 `docs/todo.md` #61）：`GattConnectionRegistry` 按地址累计非手动断链次数
（`linkEpoch`），句柄回收后仍保留。页面投递 Connect / Photo 时记下当时的代次；服务执行该请求、
安装观察者之前若代次已前进且链路仍未恢复，立即以 `Failed(OutOfRange)` 结算——断链事件可能早已过去。
这条检查只针对复用已有句柄的请求；执行时若打开的是新句柄，则以启动前的代次重新取样，照常等待新连接
（新句柄之后的断链都会被观察到，不会漏掉终态）。投递前就已掉线的相机照旧等待 autoConnect；检查前已重连的
交给观察者；没有页面投递的后台请求不受影响；已安装的观察者收到普通断链仍结算 `Cancelled`。
结算只结束这一次等待，不停泊句柄，也不断开蓝牙。

停放句柄回收（v0.10.0，原 `docs/todo.md` #62）：相机被判离场、`ServicePresenceCoordinator` 回收停放句柄
成功时，`DeviceConnectionRequests.linkRetired(address)` 立即把该地址当前的等待（含并入的页面回执）
结算为 `Cancelled` 并释放观察者——此时断链多已上报，不会再有 `Disconnected` 事件，否则这个等待无人结算，
之后页面点「连接」会并入它而不再向服务发命令。结算之后页面再点「连接」或「照片传输」会新建尝试、打开新句柄。
回收条件不变；另一台相机的等待不受影响；仍在排队的页面投递不动，执行时按上面的规则等待新句柄。
回归用例：`ConnectionReplayTest.retiringAParkedHandleEndsTheBackgroundWaitItLeavesBehind`
（`ALPHAGPS_REPLAY_EVENTS='PauseServiceRead:A ReplaceStart:B Appear:A ReplaceStart:B Disappear:B'`）。

## 通常需用户确认的取舍与本版默认值

| 取舍 | v0.6.5 默认、代价与调整方式 |
|---|---|
| 首次成功后谁发起连接 | 注册 presence，由 CDM 或已有恢复入口驱动；延迟出现时可手点连接。未来在有现场证据时单独评估前台主动连接。 |
| 用户放弃配对 | 保留系统关联与既有设置；允许以后从详情恢复。本地等待 60 s 可取消，慢用户可重试。 |
| 自动弹出重新配对 | 仅用户点设备页连接时显示。照片入口仍报告 BLE 前置状态，用户可能多一步，避免自动流程干扰。 |
| 纯 GPS 是否抢先协商 MTU | 保留自动协商，显式请求仅限照片准备；接受可选 CC0D 继续出现单次失败。 |
| 相机多久才算离线 | autoConnect 无硬时限，发现/单操作/MTU 维持原值。取消连接只中止本次尝试，不改变持久化意图。 |
| 最小记录粒度 | 每次握手和照片准备各至多一条摘要，保留字段级完成偏移；若无法定位才短时开 DEBUG。 |

[Wi-Fi 架构](../../wifi-architecture.md)的 Connecting to a camera 及 Android visibility, downloads, and explicit exit
继续规定网络所有权与退出清理。旧机照片、纯 GPS、DD01/CC0D 等真机验收不在[待办](../../todo.md)中跟踪
（真机任务不进待办），设计提交并未完成这些验收；真机结果和样本条件由所有者在接相机时自行确认。
