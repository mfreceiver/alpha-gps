# Wi-Fi 入口与用途会话实现决定

适用基线为 v0.8.0（`ae0b4d6`）及 2026-12-01 工作区补丁。行号以该工作区为准。Android 页面位于 app 的 `ui/device`，共享状态机位于 sharednew 的 `remote/wifi`，共享页面位于 `ui/device`、`ui/remote`。本决定补充[设备页入口架构](../../wifi-architecture.md#entering-wi-fi-from-the-device-page)及[遥控拍摄设计](../remote-control/README.md)。第 6 节逐项标出尚需实现的部分。

## 1. 两个现场问题及成功判据

| 现场证据 | 通过条件 |
|---|---|
| BLE 已连，20:04:19–20:04:54 点「传输照片」无画面变化，也无入口日志。工作区测试已重现 Navigation 3 保留同一条目时需要观察路由的问题。 | 每个新点击可沿本地日志从决定追到路由或具体阻断原因。BLE 就绪时一次点击进入目标相机的浏览流程，初次使用先确认实验提示。双击或重组只打开一次。即使目标关联暂时消失也有可退出的说明。见 `DeviceDetailViewModel.kt:159`、`MainActivity.kt:321`、`PhotoTransferRouteTest.kt:17`、`CameraDeviceManager.kt:560`。 |
| 遥控报告 serverVersion=4.00、vendorCodeVersion=310、mediaServerSupported=true、RemoteShooting，首帧 640×424 却显示机身回看，约 13 秒截断，观察到再次连接，再约 3 秒手动断开。 | 分开验「看到镜头实时运动」和「流能持续传输」。拍摄态须直接看到运动；回看态至少能按页内指引退出机身回看并恢复运动画面，必要时显式重试一次。记录第二次打开由谁触发，确认未重发快门。仅收到首帧不能销项。见 `SonyWifiSession.kt:329`、`SonyLiveViewStream.kt:75`、`WifiRemoteController.kt:1697`。 |

## 2. 从点击到归还所有权

每个入口传 `(identifier, WifiSessionPurpose, host?)`，相机标识统一大写。Browse 管目录和下载，RemoteControl 管取景和快门。控制器在主线程串行拥有一个 owner、一个 attempt 和一个 session job。导航打开、Android 权限批准、控制器受理、PTP Ready、收到首帧是五个不同的确认点。界面用自己用途的状态绘制；另一用途的快照只用于判断占用、是否需要切换确认。参见 `WifiEntry.kt:46`、`WifiRemoteController.kt:216`、`RemoteControlModels.kt:72`、`WifiRemoteScreen.kt:699`。

| 阶段与转换 | 接口契约、页面反馈 |
|---|---|
| Idle → 设备准备 → 权限 | 照片先执行第 3 节的 BLE 闸，进入照片页并确认首次提示；遥控直达 Wi-Fi 页，检查旧用途。两页由 `rememberWifiEntry` 在真正要连接时查权限。自动准备在 API ≥33 申请附近 Wi-Fi，旧版同时请求粗略和精确位置；API ≥37 增加本地网络权限，手动 host 只需适用的网络权限。一次待授权期间再次点击提示忙。同一请求结果必须完整、匹配且页面 STARTED。权限与设备页准备都是入口状态，不往 PTP 枚举加阶段。见 `WifiEntry.kt:33,79,102`、`WifiRemoteScreen.kt:769`。 |
| 权限齐备 → Preflight | `switchPurpose` 受理或复用后才启动。自动或指定 host 且有 phonePreconditions 时，先预留 owner/job，检查手机 Wi-Fi、系统位置；此时不发布 PreparingCamera，不接管 BLE 遥控。取消预检回 Idle，迟到结果丢弃。缺少预检提供者按实际 connector 路径进入准备或打开。见 `WifiRemoteController.kt:327,364,379,503`。 |
| PreparingCamera → 加网 → OpeningSession | 自动路径准备相机、AwaitingNetworkApproval 等系统批准、JoiningNetwork 加网、OpeningSession 打开 PTP。手动引导经 AwaitingManualNetwork，用户加入相机网络后点继续；指定 host 经预检直接 OpeningSession。系统加网确认与运行时权限弹窗分开。见 `AutomaticWifiRemoteConnector.kt:62`、`WifiRemoteController.kt:379,407,466`。 |
| Ready → Closing → Idle 或 Failed | 已取得控制连接；Browse 还需确认可传图并完成读目录，遥控独立等待首帧。显式关闭立即请求取消，子任务退出后清帧、目录、句柄，关闭连接、释放 BLE 遥控权并归还 owner。连接错误/失联清理后发布本用途 Failed；尚未取得资源的入口错误可直接 Failed。见 `WifiRemoteController.kt:1481,1534,1557,1613`、`WifiRemoteScreen.kt:587`。 |
| 同机换用途 | 同用途且仍有效的请求复用，含正在预检；Closing 等旧 job，跨用途须 closeAndJoin，再核对 owner，有并发胜者时只能复用匹配的新请求。进入遥控遇 Browse 先确认，取消保留原会话。浏览只从设备页进入；不增加遥控页直达相册。旧帧/目录句柄不跨会话。见 `WifiRemoteController.kt:427`、`WifiRemoteControlScreen.kt:199,247`、`remote-control/README.md:11`。 |

**失败与下一步**。用户修复前置条件后，照片失败可关闭回设备页再点「传输照片」，遥控可在连接页再次自动连接或输入 host；两者都重新走同一权限与所有权入口。手动网络已准备好时才用「继续」。取景单独失败走第 4 节。参见 `WifiRemoteScreen.kt:784,824`、`WifiRemoteControlScreen.kt:260,294`。

| 拒绝 / 中断 | 提示、原会话与重试条件 |
|---|---|
| 他机持有 / 已接受下载 | 提示先断开另一台相机 / 等下载完成或主动取消。保留原 owner 和整项下载。解除后可显式重试；遥控不因下载结束自行切换。基线在页面能预判时显示具体原因，但竞争发生在点击后时会退化为「Wi-Fi 当前被占用」。见 `RemoteControlModels.kt:72`、`WifiEntry.kt:71`、`WifiRemoteController.kt:434`。 |
| 手机 Wi-Fi 关 / 系统位置关 / 预检抛错 | 分别提示打开 Wi-Fi（有设置入口）、开启系统位置、连接检查失败。已知异常保留类型，未知映射 ProtocolError。恢复后显式重试，预检失败前后 BLE 遥控接管次数均为零。见 `WifiRemoteController.kt:364,531`、`WifiConnectionOverlay.kt:121`。 |
| 权限拒绝 / 结果缺项 | NetworkPermissionDenied，说明所需权限，提供应用设置；返回后再试。有同机运行会话时用本页提示，禁止用入口失败覆盖原状态。见 `WifiEntry.kt:63,86`、`WifiRemoteController.kt:1517`、`WifiBrowserModel.kt:104`。 |
| 授权中真正退后台 / 后台请求开始 | Failed(EntryInterrupted) 是本次入口已结束的原因；提示「连接已中断。请回到此页后重试」。应用无连接副作用，迟到授权只消费结果。普通已连接会话随后台策略结束，经正常 Closing/Idle。见 `WifiEntry.kt:79,91`、`WifiRemoteController.kt:250,462,513`。 |
| 加网拒绝、相机不可达或 PTP 拒绝 | 按具体 failure 提示检查机身 Wi-Fi、批准请求或关闭其他控制端；浏览失败留在原页直到用户离开；遥控普通失败可定时退到连接控件，有设置动作或无障碍需要时保留操作机会，也可退回 BLE 快门。见 `WifiConnectionOverlay.kt:121,174`、`WifiRemoteControlScreen.kt:260`。 |

**旋转、进程重建与销毁**。路由和「本次进入已尝试」属于可保存 UI；host、pending、interrupted 可描述授权请求，回调闭包、网络句柄、控制权和 BLE 等待协程仅在内存。配置变更跳过停页清理，同进程重绑 Activity Result，只消费同一次结果。进程死亡后可恢复页面，但旧操作应显示已中断，用户再点后才开新网络。目前 saveable 字段不能证明进程连续性；切换确认也可能在旋转后消失。具体补齐见第 6 节。参见 `AndroidWifiRemoteScreen.kt:34`、`WifiEntry.kt:59,91,97`、`WifiRemoteControlScreen.kt:185`。

退出的副作用以「本次页面实际持有的会话」为界。`DisposableEffect` 管页面离开，浏览 ViewModel 的 `onCleared` 是兜底；两者可能都到，也可能后者晚到。同一轮重复处置只清一次，异机/异用途忽略，同机同用途重进也要隔离旧页。后台销毁调用下载保留策略，显式离开走 disconnect。当前 owner+purpose 能区分前两种，不能区分同机同用途两次访问。见 `WifiEntry.kt:97`、`WifiRemoteScreen.kt:639`、`WifiRemoteController.kt:256,270,1481`。

## 3. 导航与返回顺序

1. **最多一次打开**。`requestPhotoTransfer(device, onOpen)` 在 BLE 就绪时先写 Opening 再同步调 onOpen；正在连接则共享一次最长 30 秒的等待，已启用的设备可发一次连接，停用或无记录显示「先连接」，断开中显示 Disconnecting。刚发手动连接时旧 Error/Disconnected 不终止新等待；看见本轮进展后掉线或超时才失败。成功先置 Opening 再回调，重复点击被 Opening/ConnectingBluetooth 挡住。离开详情或取消执行 abandon，取消等待并清闩，保留 BLE 意图。ViewModel 不持久化或重放导航事件。见 `DeviceDetailViewModel.kt:159,183,199,221`、共享 `DeviceDetailScreen.kt:228`、`DevicePageTest.kt:159,250,375`。
2. **栈与关联**。Devices 是 NavEntry。其内容中读取 saveable 的 `MutableState<String?>.value`，打开/清空地址都不压新栈项。优先使用照片地址，其次手选地址，再按单相机自动进入详情；详情返回列表记 autoOpenDismissed，避免立即弹回。关联暂时不可读或目标缺失时，保留原路由和已尝试标记，显示「暂时无法连接 Wi-Fi」，可等设备恢复或关闭；不会改连另一台。遥控在设备详情内保存 RemoteRoute，入口直达 Wifi，失败可转 Ble，返回到详情。见 `MainActivity.kt:70,267,321`、`CameraDeviceManager.kt:143,176,531,560`、Android `DeviceDetailScreen.kt:68,103,147`。
3. **页内 Back 与关闭**。照片先收预览，再处理日网格中的加载、选择确认，回日期列表；日期列表下载中提示先取消，空闲则离开。遥控先处理顶部页内叠层，离开 Wi-Fi 页时同一出口负责：针对当前用途请求 disconnect，再 onClose 改路由；仅「取消连接」按钮按策略通知用户取消。UI 无须等待 I/O；控制器在下一次切换时等待清理。若先改路由，处置顺序和旧页面缓存状态可能误关新用途。尚未取得会话的切换确认点取消，只关闭页面。见 `WifiRemoteScreen.kt:603,790`、`AndroidWifiRemoteScreen.kt:42`、`WifiRemoteControlScreen.kt:226,248`、`WifiRemoteController.kt:1502`。
4. **应用退出**。Home、锁屏、切应用结束无已接受下载的 Wi-Fi；已接受的单张/批量保留到成功、失败、取消或 30 分钟，回前台撤销计时。缩略图、预览与结果汇总不延长。划卡及根 Back 即使下载中也立即取消 Wi-Fi；BLE/GPS 和有需求的 FGS 继续按原策略运行。保留 AppExitGate 的 owner/epoch 与退休快照，避免旧退出回调结束新会话。见 `WifiRemoteController.kt:250,270`、`docs/wifi-architecture.md:456,503,508`。

## 4. 机身回看与取景中断

**协议能证实什么**。先解析 DD 中指向相机 peer 的取景 URL，否则在相机声明支持的条件下读属性 0xd278。v4 合并会话以 SDIO_OpenSession [1,2] 同时支持拍摄与传输；产品用途仍隔离，Browse 不启动 HTTP。v3 独立模式按能力切换；传统路径跳过现代使能。现代取景需机身宣告 SDIO_ControlDevice 和 0xd313，发送值 2 启用、1 释放，vendorCodeVersion ≥310 附第二参数 1。响应 0x2001 表示命令被接受。见 `SonyLiveViewEndpointResolver.kt:11,39`、`SonyPtpInitializer.kt:190,205`、`SonyWifiSession.kt:327`、`SonyLiveViewStream.kt:60,137`。

旧版在宣告支持时先订阅 0xc222，发送 0xd312 请求拍后预览，等待最多 1 秒，之后启用实时取景，收尾逆序释放。事件参数 0 匹配 (0x9207 << 16) | 控制码，参数 1 是该控制的结果。没有字段证明「机身已退出回看」；0xd313 的现有成功条件也没有要求再收到 0xc222。当前消费链只解码实时 HTTP 帧，无拍后预览消费方，保留移除 0xd312 的补丁。相机可能持续送出清晰、尺寸正确、内容静止的 JPEG；静态被摄物也会如此，不能依赖像素比较或 stale 标志识别回看。见 `ae0b4d6:SonyLiveViewStream.kt:76,117`、`PtpIpEventMonitor.kt:76`、`SonyWifiSession.kt:329`、`SonyLiveViewStreamTest.kt:123`。

**现场操作**。连续收到画面但疑似回看时，进入「更多设置」查看「若取景画面显示已拍的照片，请在相机上退出回看，返回拍摄状态」，随后移动镜头核实。停帧或流失败时在取景中央同显指引和「重新连接取景」；恢复后撤掉中央提示。稳定画面上保留取景空间。未来若有已验证、能读取机身显示模式的能力，在现有能力解析和属性快照处增加可选字段，缺失/读取失败为 Unknown；若另有官方或实测验证的切换能力，再单独设计用户确认、执行结果和回退。禁止编造操作码或按机型猜写属性。见 `WifiRemoteControlScreen.kt:592,608,626`、`WifiRemoteParametersSheet.kt:764`、`WifiRemoteController.kt:568,608`。

| 取景子状态 | 转换及并发规则 |
|---|---|
| Ready/Unavailable 或 Waiting | 浏览不收图。遥控开始解析 endpoint、启用、开 HTTP，Waiting 到首个完整可解码帧才变 Streaming。打开阶段仅 HTTP 503 自动再试，间隔 500 ms，共至多 3 次、总预算 15 秒；读数据和组下一帧另有 10 秒限制。见 `SonyLiveViewStream.kt:81,86,114`、`CameraHttpTransport.kt:72`、`WifiRemoteController.kt:1674`。 |
| Streaming → paused → Streaming | 每个解码帧重置 2 秒 watchdog。停更保留末帧，置 liveViewPaused，仍为 Ready/Streaming；新帧解除。首帧前没有 stale 计时。持续送相同内容不会触发 stale。见 `WifiRemoteController.kt:197,1695`。 |
| 读超时、EOF、解码失败、HTTP 截断 | Content-Length 缺 body、chunk 缺字节、分帧行中途 EOF 分开记录。流结束或异常置 preview=Failed，清末帧和 watchdog，控制连接健康时仍 Ready。真正取消传播；控制/网络失联独立走会话 Failed(NetworkLost) 和完整清理。不能仅凭 13 秒间隔推断超时原因或自动重建了 PTP。见 `CameraHttpTransport.kt:72,107`、`WifiRemoteController.kt:1557,1723`。 |
| 显式重试 | 仅 owner、Ready、有取景能力、无相册或 photoJob 且 Failed/paused 时受理。先设 Waiting，取消并 join 旧采集：关 HTTP → 尽力释放 0xd313 → 放开 collecting → 再检查当前协程存活 → 在同一控制连接重新开流。重复点击不排队。中途返回、切用途均不得迟到重开。见 `WifiRemoteController.kt:482,1687`、`SonyLiveViewStream.kt:97`、`WifiRemotePurposeAndLiveViewTest.kt:249`。 |
| 快门、浏览和 BLE | 停帧不禁用一个仍能拍摄的控制通道。快门按 canCaptureStill、拍摄/动作忙等门槛执行；未确认显示 Uncertain，不自动补拍。Wi-Fi 接管 BLE 遥控后由 finally 释放；GPS 独立。进入相册前停取景，切用途要等旧会话退出；下载占用期间拒绝切用途。见 `WifiRemoteControlScreen.kt:156,650`、`WifiRemoteController.kt:440,768,802,1534,1583,1664`、`SonyWifiSession.kt:346`。 |

**0xd312 的实机裁决**。同手机、相机、固件、起始机身状态及网络条件，对比仅差历史 0xd312 启用/释放序列的两个本地构建。拍摄态、回看态、结束照片传输后各独立重复；每次移动镜头、持续至少 60 秒、拍一张，检查先后帧、机身回看开关、PTP 是否保持及退出后机身是否可正常操作。若去掉后正常，保留；若两组都显示回看但机身退出回看后恢复，保留提示并记录机身限制。仅当无 0xd312 的版本在原可用机型上可重复丢失取景或控制，恢复序列能在同条件消除且排除 HTTP/加网差异时，回退该项并保留其它入口修复。无法归因则保留未决，不能以“首帧通过”签核。参见 `SonyLiveViewStream.kt:73,97`、`SonyLiveViewStreamTest.kt:123,137,148`。

## 5. 验证矩阵

| 层与基线 | 对应增量及判定 |
|---|---|
| 共享单测 `DevicePageTest.kt:159,250,375` | 保留就绪与慢 BLE 的一次回调、断开中和放弃等待；在 abandon 后交付旧 Ready、立即开始新请求，分别断言旧回调零次、新回调一次。 |
| 控制器单测 `WifiRemoteControllerTest.kt:463,498,738` | 两用途表驱动验证后台、他机、已接受下载、预检取消，覆盖 closeAndJoin 挂起期间并发 start。确认原 owner/下载未受影响，失败原因可区分，预检失败前 BLE claim/release 均为零。交错投递旧页面 dispose、onCleared 和新同用途 Ready，验证只清旧轮。 |
| 流与协议单测 `WifiRemotePurposeAndLiveViewTest.kt:165,217,249`、`SonyLiveViewStreamTest.kt:123`、`CameraHttpTransportTest.kt:39` | 保留换用途、重开仅 HTTP、阻塞释放和 0xd313 顺序；分别截断定长 body、chunk 和 CRLF，检查分类，断言流失败时 PTP open 次数不变。用假时钟区分首帧前超时、2 秒停帧后恢复、手动重试期间 Back；快门事件不重放。 |
| Compose `WifiConnectionOverlayComposeTest.kt:61,78`、`RemoteLiveViewComposeTest.kt:127,143` | 保留浏览失败常驻和暂停时可拍；补其它用途 Failed 不显示、占用解除后显式重试、切换弹层恢复且取消不抢占、流正常时更多设置仍可找到回看指引。 |
| Android `PhotoTransferRouteTest.kt:17`、`WifiEntry.kt:79` | 已有固定栈开/关测试只验证 NavEntry。补 Activity 重建、缺失关联再出现、权限请求中旋转后重复结果、真实 STOP 后迟到批准、以新进程身份恢复 pending。断言路由开一次、launcher 与网络 start 各自准确计数；恢复失效请求可再次点击，不能卡在 busy。 |
| 实机 P1 | 见第 7 节。模拟器的授权/导航测试无法判定机身输出的内容、固件兼容性或真实 Wi-Fi 切网行为。 |

## 6. 与工作区的差异及实施顺序

以下为下一轮实现验收，每行均从当前工作区出发。保留 NavEntry 内部读 state、一次性 onOpen、关联缺失对话框和 saveable 自动进入闩（第 3 节）；保留两入口共用权限管线、预检先于 BLE claim、浏览失败常驻、0xd312 移除、分型截断和先 join 再重试（第 2、4 节）。无需重写导航、协议或组件库。

| 优先级与文件:行 | 现状 | 目标 | 验收 |
|---|---|---|---|
| P1 · `WifiRemoteControlScreen.kt:226,240,272,306`、`WifiRemoteScreen.kt:422,626,915` | 若干回退、断开、手动继续读旧状态或只传 id；遥控连接叠层可能映射 Browse 的 Failed。 | 原始跨用途快照只用于入场裁决。渲染、继续和所有退出动作在控制器执行时核对用途，明确退出先 disconnect 再退路由，取消切换不触碰原会话。 | 旧 Browse/RemoteControl 回调晚于同机换用途，无法终止或推进新会话；另一用途失败不闪现。 |
| P1 · `WifiRemoteController.kt:256,1481`、`WifiRemoteScreen.kt:639` | owner+purpose 对同一用途的不同访问相同，VM 清理可能晚于下一次访问。 | 受理/复用时绑定当前页面访问与会话轮次，显式退出退休该访问；dispose/兜底只对仍有效的绑定执行，复用同一轮也以最新页面绑定为准。保留后台下载策略。 | 对同机同用途制造「退出 A→进入 B→旧 onCleared」，B 持续工作；交换两种处置的顺序，连接与 BLE claim 仍各释放一次。 |
| P1 · `WifiEntry.kt:59,79,91`、`WifiRemoteControlScreen.kt:185,207` | pending 与参数可恢复，但无进程身份；interrupted 仍 pending 直到结果返回。handled 可保存而确认框不可保存。 | 权限结果按请求身份消费，仅同进程、当前页面、同一未中断请求可继续。STOP 后退休旧请求，晚结果不得清掉新请求；重建可丢弃孤立 pending 并提示重试。同进程旋转恢复待确认切换。 | 模拟无系统回调、重复回调、进程重建、旋转确认框；每个入口都能显式恢复，后台零 start，取消后下载继续。 |
| P1 · `WifiRemoteController.kt:427,453,462`、`WifiEntry.kt:71`、`WifiRemoteControlScreen.kt:215,768` | Boolean 拒绝退化为通用忙；前台检查在部分复用/关闭路径之后，notice 可在解除后仍锁住按钮。 | 用带原因的受理结果区分新建、复用、他机、下载、中断、无自动/手动引导；在复用/关闭之前及挂起恢复后检查前台和占用。提示下一步，无引导时可输入 host；解锁后只允许显式重试。 | 在权限返回前抢占、下载结束和后台切换三种时序下，保留原会话，页面有原因且可恢复，无自动重连。 |
| P1 · `WifiRemoteController.kt:491,1697,1723`、`CameraHttpTransport.kt:85,110` | 可见首帧、控制应答和截断文本，难串联同一会话中两次开流。 | 仅本地，沿用 session attempt，增加进程内流序号、触发原因（首次、按钮、503 打开重试）、单调耗时、末帧距今、结束类别；关联端点来源、使能响应、首帧尺寸、PTP 是否仍 Ready。机身回看状态由测试人标注。 | 复测时可判定第二次打开的发起层，区分释放与新使能；每次开/停有界记录，无逐帧日志、地址、URL、凭据、图像或新上报。 |
| P2 · `WifiConnectionOverlayComposeTest.kt:78`、`RemoteLiveViewComposeTest.kt:127`、`CameraHttpTransportTest.kt:39` | 已有失败常驻、暂停可拍和截断拒绝，组合场景未覆盖。 | 按第 5 节补齐状态和提示的反例，P1 行涉及的回归测试随对应修复交付。 | 假时钟下可重复，断言失败分类、设置提示位置、可执行动作和打开次数。 |

新增文案限 `values/` 与 `values-zh-rCN/`。沿用 AlphaType 六档与八个颜色角色，取景使用 onPhoto 系列；页根 GlassBackground，页内 GlassOverlayHost，弹窗 CapsuleDialog，文字与图标操作分别用 CapsuleButton、GlassIconButton。有意保留系统权限 launcher。沿用 arm64，不引入依赖。见 `AGENTS.md` 的 UI、语言、ABI 约定及 `WifiRemoteControlScreen.kt:246,592,628`。

## 7. 发布门槛与对外口径

**实机 P1 是发布前应完成的验证，但用户已明确按“astra 设计 → sol 开发 → neon 审阅通过后发版”执行**；neon 复审通过后以 v0.8.2 作为候选修复版发布（v0.8.1 只在主仓库发布，GitHub 因指纹扫描未发布，故统一改为 0.8.2），P1 结果决定是否需要后续修复版。在报告问题的相机登记手机系统、构建、机型、固件、初始模式与本地时间，记录以下结果。无法取得相机或无法区分回看画面时，保留 P1。参见 `docs/todo.md:13`、`docs/wifi-architecture.md:576`。

- BLE 已就绪从详情点照片、快速双击、返回再进、暂失关联后恢复，各次可追到唯一目标页或操作提示；授权时旋转、切后台后批准、回前台再点，确认无后台 start。
- 拍摄态、回看态、照片传输刚结束三种起点分别遥控至少 60 秒。移动镜头并拍一张，记录退出机身回看前后是否有运动、首帧尺寸与时间、是否再现约 13 秒截断；出现时记录 HTTP 分型、PTP 状态及第二次打开来源。显式重试后验证运动与快门可用，断开后机身恢复。需要判断 0xd312 回归时执行第 4 节单变量对照。
- 下载中尝试切遥控；Home 与回前台、划卡和根 Back 分别验证下载保留与取消、BLE/GPS 连续。清理过程中立即再进同机，两用途均不可误关新会话。依据 `WifiRemoteController.kt:270,440`、`AppExitGate.kt:121`。

候选构建须执行以下命令并全绿。编译 androidTest 后，另在支持的设备上实际运行入口/重建用例；四项 Gradle 任务本身不执行仪器测试。任务提供的基线结果为共享/应用 1083+158、样式违规 0，Android 15 模拟器原导航用例 1/1。这些是基线记录，不能替代候选验证。见 `AGENTS.md` 的构建与发版约定、`PhotoTransferRouteTest.kt:17`。

```sh
./gradlew --no-daemon :sharednew:testAndroidHostTest :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin
scripts/ui_style_guard.sh
git diff --check
```

**已定为 v0.8.2**。用户可感知的是已连接时照片入口立即响应、失败原因可操作、回看有机身操作指引、取景重试不与旧流争抢控制。验证完成后按实测机型描述恢复情况，不承诺所有机型可自动退出回看。若以后加入经过能力验证的机身模式切换或新的遥控操作，再作为 v0.9.0 的独立功能评审。当前 code=29，实际发版须按上一 tag 递增并单独确认。见 `gradle.properties:27`、`SonyLiveViewStream.kt:73`、`WifiRemoteController.kt:1687`。
