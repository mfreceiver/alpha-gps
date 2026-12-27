# 架构说明（ARCHITECTURE）

> 本文只记不随实现细节变化的部分：系统由什么组成、依赖朝哪个方向、资源归谁管、关键接缝在哪里。
> 行数、超时数值、界面组件、函数签名不写在这里。与代码不一致时以代码为准，并在同一次改动里修正本文。

## 1. 组成

| 部分 | 位置 | 职责 |
|---|---|---|
| 装配与 Android 服务 | `app/src/main/java/com/saschl/cameragps/` | `AppServices` 把各部件接起来，`MainActivity` 是入口。`service/` 承载前台定位服务 `LocationSenderService`、系统的伴随设备服务 `CameraDeviceCompanionService`、连接 / 断开 / 退出的裁决（`service/coordinator/`）和真正打开蓝牙的传输实现（`service/transport/`）。`ui/` 是设备页、配对、设置、关于与导航。 |
| 调试注入（仅调试包） | `app/src/debug/` | 虚拟相机与虚拟照片库，经主代码的两个接缝接入：根包 `DebugOverrides.kt` 里的 `DebugOverrides`（声明在应用根包 `com.saschl.cameragps`，与调试源集的声明包不相交，见 D-025）与 `service/transport/CameraBleTransport.kt` 里的 `CameraBleTransport`。release 包不编译这个源集，接缝加载不到实现。见 `docs/debug-virtual-camera.md`。 |
| 业务与共享界面 | `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/`（Android 专有部分在 `sharednew/src/androidMain/`） | `bluetooth/`：会话编排（连接 → 握手 → 认证 → 对时 → 写位置）、蓝牙遥控、定位包编码、状态汇集。`remote/wifi/`：索尼 Wi-Fi 协议（HTTP、PTP/IP）、连接与页面状态机、浏览、下载、取景。`database/`：Room 相机表与内存运行日志。`ui/`：共享的页面与组件（设备详情、照片浏览与遥控、设置、帮助、玻璃控件库、动效库）；应用自己的页面（设备总览、配对、关于、导航）在 `app/…/ui/`。 |
| 照片解码 | `heif/` | `HeifDecoder.java` 加自写 C++（`heif_jni.cpp`、`heif_decoder.cpp`），调用 git 子模块 libheif / libde265，把索尼 HEIF 照片解码成位图（入口是 `sharednew/src/androidMain/` 里的 `convertAndroidHeifToJpeg`）。ARW 不走这里：`sharednew/…/remote/wifi/SonyArwPreview.kt` 直接取出 ARW 文件里内嵌的 JPEG 预览。 |

## 2. 依赖方向

```
app ──► sharednew ──► heif
```

- 最后一条（sharednew → heif）只是 Android 上的解码接线，在 `sharednew/src/androidMain/`。
- 界面读状态、发用户意图；服务里的协调器裁决（谁要连接、何时断开、何时退出）；接口把业务和平台隔开：sharednew 声明接口，app 实现（见第 4 节）。
- sharednew 不引用 app；`sharednew/bluetooth/` 与 `sharednew/database/` 不引用界面。
- 当前三处已知的偏离。这是现状，不是目标；结构整改排在 `docs/audit-2026-12-plan.md` 的第 6 批（F-A08、F-A09）：
  1. `remote/wifi` 与 `bluetooth` 互相依赖：会话登记表 `CameraSessionRegistry` 保存每台设备的 Wi-Fi 状态，而 `WifiRemoteController`、`SonyWifiBootstrap` 反过来引用会话类型。
  2. `app/service` 引用界面里的数据类型：`DeviceConnectionRequests`、`ServiceConnectionRequests`、`LocationSenderService` 从 `app/ui/` 与 `sharednew/ui/` 取连接回执、配对结果等类型。
  3. `remote/wifi` 引用界面的 `ImageBitmap`（取景帧）：commonMain 里有 8 个文件，`sharednew/src/androidMain/` 里还有 `AndroidCameraThumbnailDecoder.kt`。
- 审计时点的完整现状图与模块职责表见 `docs/audit-2026-12.md` 第 4 节；目标分层与依赖规则表见 `docs/audit-2026-12-plan.md` 第 3 节。
- 上述偏离由架构守卫守住（`scripts/architecture_guard.sh`，实现 `scripts/architecture_guard.py`，自测 `scripts/architecture_guard_test.sh`）。它先查包互斥，再对源码文本做词法检查，不解析类型、不解析绑定；下面的边界要与规则一起读。旧自测断言按场景 / 夹具 / 变异的去向见 `docs/architecture-guard-test-mapping.md`（该表自 2026-12-20 起仅作历史归档，`DECISIONS.md` D-058）。

### 2.1 架构守卫

**典型失败。** 后台服务借用了页面里的连接结果类型：在 `LocationSenderService.kt` 的 import 区加一行 `import com.saschl.cameragps.ui.device.AssociatedPairingResult`，从仓库根运行 `scripts/architecture_guard.sh --strict` 会以退出码 1 失败，并指出文件、行号和目标：

```text
R1 app/src/main/java/com/saschl/cameragps/service/LocationSenderService.kt:44 → com.saschl.cameragps.ui.device.AssociatedPairingResult
FAIL architecture_guard: 基线外新增键：R1 | app/src/main | java/com/saschl/cameragps/service/LocationSenderService.kt | com.saschl.cameragps.ui.device.AssociatedPairingResult | 当前 1，基线 0
architecture-guard: FAIL (基线外 1 处，过期键 0 条)
```

也就是 `LocationSenderService.kt` 第 44 行引用了应用 `ui` 包的类型，触犯 R1，而基线里没有这一行。

**怎么跑。** 在仓库根运行 `scripts/architecture_guard.sh --strict`；`scripts/check.sh` 自动运行同一条命令，所以交付前不必单独跑。`--git-ref <提交>` 改读该版本的源码复算（可与审计时点的实现对照）。退出码：0 通过；1 有违规（含调试源集与生产源集撞包）或拒绝更新；2 用法、配置或扫描错误（基线不在固定位置、HEAD 里没有基线、受管源集里有 Java 源码、符号链接或子模块、源码不是 UTF-8、源码路径写不进基线、源码词法读不下去）。

**查什么。** 四个生产源集（`app/src/main`、`app/src/debug`、`sharednew/src/commonMain`、`sharednew/src/androidMain`）里被 git 跟踪或新建且未被忽略的 Kotlin 源码：package、import（含 `as` 别名、`*` 星号导入、合法的换行与注释、反引号包住的名字）和代码里的全限定名（含字符串模板里的代码；多美元字符串按 Kotlin 的规则判断是否插值）。声明按轻量结构解析，仅用于辨认同次扫描里的嵌套具名类型（供 R1–R6 按最长匹配登记嵌套类型）。注释、KDoc、字符串字面文本不读。工作区与 `--git-ref` 走同一个读取入口：严格 UTF-8（允许开头的 BOM），CR、CRLF 规范成 LF，行号与编辑器一致。一条命中记第一条符合的规则：

| 规则 | 发起方 | 禁止引用 |
|---|---|---|
| R1 | 应用的 `service` 包 | 应用的 `ui` 包、公共库的 `ui` 包 |
| R2 | 公共库的 `remote/wifi` 包 | 公共库的 `bluetooth`、公共库的 `ui`、`androidx.compose`、应用 |
| R3 | 公共库的 `bluetooth` 包 | 公共库的 `remote/wifi` |
| R4 | 公共库（全部） | 应用 |
| R5 | 公共库 | `android.`、`java.`、`javax.`（`sharednew/src/androidMain/` 源集与 `*.android.kt` 文件豁免，只计数） |
| R6 | 应用的 `ui` 包 | `android.bluetooth`、`android.companion` |
| R7 | 应用的 main 源集、公共库 | 写出的路径命中调试保留根（`com.saschl.cameragps.debug`、`com.saschl.cameragps.ui.preview`）或其子包 |

**包互斥与调试保留根布局（D-025、D-041）。** 两条布局约束先于规则检查执行，违反即输出 `LAYOUT` 行并退出 1，不进基线，`--update-baseline` 与 `--init-baseline` 同样拒绝；没有冲突时不输出任何额外的行。工作区与 `--git-ref` 用同一判定：

- **包互斥（`LAYOUT app:`）**：设 D 为 `app/src/debug` 里 Kotlin 文件声明的包，P 为 `app/src/main`、`sharednew/src/commonMain`、`sharednew/src/androidMain` 里声明的包：D ∩ P 非空即违规，每个冲突包输出一行并列出两侧见证文件（各取排序最前的那个），例如 `LAYOUT app: com.saschl.cameragps.debug.ui app/src/main/java/com/saschl/cameragps/ui/panel/Panel.kt ↔ app/src/debug/java/com/saschl/cameragps/debug/RuntimeOverrides.kt`。`commonMain` 与 `androidMain` 同包合法（expect / actual），测试源集不受管。
- **调试保留根（`LAYOUT root:`）**：调试保留根固定为 `com.saschl.cameragps.debug` 与 `com.saschl.cameragps.ui.preview`（新增调试根须另行决定，不在守卫里默许）。`app/src/debug` 里每个 Kotlin 文件的声明包必须落在某个保留根内；生产源集（`app/src/main`、`sharednew/src/commonMain`、`sharednew/src/androidMain`）的 Kotlin 文件不得声明落在任何保留根内的包。生产祖先包与兄弟包（含与根同拼写起头的兄弟，如 `com.saschl.cameragps.debugger`）合法；生产子包落在保留根内为布局违规。

接缝的写法：生产代码只经 `app/src/main` 里声明的接口（`DebugOverrides`、`CameraBleTransport`）引用调试实现，调试文件都在保留根内；生产文件引用保留根会被 R7 拦下。

- **R7 判据（D-041）**：只对**写出的路径**做完整词段比对——显式导入目标、别名目标、星号导入的包、正文里的全限定点链（含全小写链与多段成员链）。路径等于保留根或落在保留根之下即命中，按写出的路径登记一行（星号导入登记包路径，不带 `.*`，确保可写进基线）；`app/src/debug` 源集自身的引用不查 R7。不再收集调试顶层声明、不再推断包归属或生产声明前缀；同形的生产声明、局部接收者、外部与生成命名空间不参与判定。
- **R7 已知边界**：反射字符串、接收者类型未写明的扩展成员调用、星号导入作用域里的裸名不在 R7 范围内；两变体均可编译的局部改绑写法若未写出保留根路径不会由 R7 拦截。`scripts/check.sh` 的 release 变体编译门禁（`:app:compileReleaseKotlin --rerun`）继续独立承担「调试源码不进 release 变体」的实证。
- Java 不在范围内：四个源集里出现 `.java` 时守卫直接报错退出（它不认识 Java 的引用写法，不静默跳过）；`heif/` 模块不在四个源集里，由 Gradle 依赖与编译核对。四个源集及其上级目录、目录下的任何一级里出现符号链接或子模块（gitlink）时同样直接报错退出——守卫既不跟随也不跳过，因为 kotlinc 会编译它们；请换成源集里的普通文件，或把它们移出四个受管源集。`build/` 目录下的内容照旧不扫描。

**基线。** 现有命中逐条登记在 `docs/architecture-guard-baseline.txt`，每行「规则 ID | 源集 | 文件路径（相对源集） | 目标完整限定符 | 次数」。基线只按 `\n` 拆行，每一行都必须能原样读回同一组键：写不进基线的源码路径（含 `|`、反斜杠、控制字符、Unicode 行分隔符、首尾空白）在扫描入口就拒绝并退出 2，不留坏基线；写基线之前再断言新内容能原样读回同一组键，否则不写。基线只允许下降：

- 修掉一处依赖时，在同一次提交里删掉或下调对应行，或运行 `scripts/architecture_guard.sh --update-baseline`（只做差集和减计数，注释行原样保留；当前树比基线多任何一处、有疑似挪用，或工作区基线按单键超过 HEAD 额度时拒绝更新并且不写文件）。`--strict` 要求扫描结果与基线完全一致，已消失的行留着同样失败。
- 基线相对 HEAD 里已提交的版本**按单键锁定额度**：手改基线放行新越界、删减旧文件把额度拆给新文件，或删掉一个键把次数加到另一个已有键，在提交前就会被拒绝（仅下文可核对的整文件改名允许转移额度）；提交之后才出现的增量靠提交差异检查发现。
- 初始登记用 `scripts/architecture_guard.sh --init-baseline`，只在 HEAD 从未登记过基线（或仓库还没有提交）、工作区也没有这个文件时可用；登记之后要先提交，基线才参与 `--strict` 与 `--update-baseline`。HEAD 里没有基线或工作区缺基线文件时，`--strict`（含 `--git-ref ... --strict`）与 `--update-baseline` 一律报扫描错误退出 2。
- 基线固定只认仓库根下的 `docs/architecture-guard-baseline.txt`：按真实路径解析后跑出仓库、路径上任一级是符号链接（含用 `.`、`..` 穿过符号链接的拼写；`docs/./…`、`docs/../docs/…` 这类拼写等价的写法照常接受），或用 `ARCHITECTURE_GUARD_BASELINE` 换到仓库内其他路径（含已提交的替代文件），全部直接报错退出 2；HEAD 里的基线也按这条固定路径查找并核对条目模式——`docs` 必须是普通目录、基线必须是普通文件，符号链接、子模块等直接退出 2，且不改写工作区，不信工作区或替代文件。
- 工作区删掉了已提交的基线：拒绝，请用 git 还原。提交删除之后再运行 `--strict`（含 `--git-ref ... --strict`）、`--update-baseline` 或 `--init-baseline` 同样拒绝（删除后重建等于全量重置）；只看不比对的默认模式与不带 `--strict` 的 `--git-ref` 照常扫描。
- 文件原样改名走可核对的窄路径：旧路径在工作区已不存在、新路径在 HEAD 里没有、旧文件在 HEAD 的（规则, 目标, 次数）集合与新文件在工作区基线的集合完全相同。此时手改基线里的路径，单键额度随整文件迁移，`--strict` 通过并逐条打印「已核对的文件改名」。其余一律算疑似挪用或单键超额（旧文件还在、只挪走部分次数、删旧键给已有键加次数、新路径在 HEAD 里已有、跨源集），`--strict` 与 `--update-baseline` 都拒绝且不改写基线：新文件的越界不能拿旧文件的例外抵账。改名之后新文件里再多出一处，同样因次数增长保持红灯。核对的是基线行与路径，不比对源码内容，评审时要确认提交差异里确实是改名。
- 图片 API 与嵌套具名类型：`ImageBitmap`、`Offset`、`Canvas`、`Paint` 是类型，`asImageBitmap` 是扩展函数，各按目标完整限定符登记一行，不开放整个 `androidx.compose`。对于同次扫描里已声明的嵌套具名类型（如 `Outer.\`Nested Name\``），代码全限定引用按最长匹配的具名类型登记（enum 常量如 `WifiRemotePhase.Idle` 仍记到枚举类型本身；R7 仍记到顶层调试声明）。嵌套类型按类头结构解析：构造器默认值里的 lambda、`by` 委托表达式（含 `by run { … } { … }`、`by object : I { … }`）和无体类之后的代码都不是类体，里面的类型不挂到外层名字下；换名之后的嵌套类型按新键登记，`--strict` 报新增键与过期键。包含无法写进 `|` 分隔基线字符（如反引号含 `|`）的命中会直接报扫描错误退出 2 并拒绝写基线。

**查不到什么。** 检查只针对显式写出来的源码引用；下面这些由别的手段（单元测试、设备自动测试、差异审阅）验证：

- 反射（含 `Class.forName("…")` 这类字符串）、依赖注入与 `ServiceLoader` 之类的运行时装配；经别的对象转发的依赖（页面经协调器拿到的东西，守卫看不到协调器背后是谁）。
- 星号导入作用域里，接收者类型没有写出来的扩展成员调用（`obj.canDisconnect()`）：守卫不解析类型，只有显式 `import` 才命中。
- 裸名与重载选择：生产源集与调试源集不得同包（包互斥），同包裸名、作用域遮蔽与同名重载的选择只发生在一个源集内部，由编译器验证。守卫不做绑定解析与类型推断，只认显式 `import`、`as` 别名、星号导入与全限定名；经中间属性或别名对象转写的引用看不到。
- 回调时序、线程与生命周期：守卫只看引用方向，不看调用顺序。
- 已知的词法误报：定义一个局部对象 `com` 并逐层提供属性时，`fun read() = com.saschl.cameragps.ui.Receipt` 是属性访问，守卫仍会报 R1；处置方式是避免构造与受管包名同形的局部属性链（改名或拆开即可消除命中），确实无法避免时先在 `DECISIONS.md` 追加说明再调整守卫规则——**不能通过手加基线行或行尾注释绕过**（相对 HEAD 新增的键会被严格模式拒绝，且基线行只允许整行 `#` 注释，次数后加 `#` 会解析失败）。
- `docs/audit-2026-12-plan.md` 第 3 节规则表里这些边现在不查：页面里执行删除事务、解析协议字段（R6 只查 `android.bluetooth`、`android.companion`）；`sharednew/bluetooth` 调用页面（`sharednew/bluetooth` → `sharednew/ui`）；`sharednew/database`、`sharednew/camera` 引用界面与两个传输实现（→ 应用由 R4 覆盖）；`remote/wifi` 的 Android API 与「跨传输装配仅限工厂」（R5 豁免整个 `androidMain`）；`heif` 对 app、sharednew 的方向。R7 的已知限制如上：反射字符串、接收者类型未写明的扩展成员调用、星号导入作用域里的裸名；受管源集里有符号链接或子模块时守卫拒绝运行（见上），不跳过它们。

## 3. 资源归谁管

**位置 → 相机（蓝牙）。** 前台服务 `LocationSenderService` 承载这条路径，`AppServices` 装配各部件。`PlatformLocationSource` 选择平台提供程序，失效时轮换并退避重试，正常弱信号不会触发切换。`LocationTransmissionManager` 筛选定位并周期重发，`LocationPacketBuilder` 编码，`CameraSessionOrchestrator` 经传输层写入相机。有连接需求时，Home、锁屏、切换应用和划走任务卡都不主动断开蓝牙或停止定位。

**定位权限与精度。** Android 按注册时使用的精确或粗略级别检查权限，监听定位 AppOps 变化并在回前台时复查。收到本应用的定位 AppOps 变更时立即阻断旧包，回查后只接收晚于该次变更的定位，系统缓存也遵循这一限制。撤权后停止发送、清除缓存并取消重试。可选的「仅发送精确位置」默认关闭，开启后需要精确授权和有效的水平精度（不超过 30 米）。停止追踪或进入受限状态会使此前排队的位置失效，即使授权或精度在蓝牙忙重试期间恢复，也不能补发旧包。时间同步独立于该开关。

**位置状态。** 传输管理器提供可用定位的新鲜度，`CameraLiveStatusHub` 将它与每台相机的联动报告、当前连接的写入回执合并，供清单、详情与前台通知展示。定位过期后保留历史回执，恢复时需等待新的写入确认。相机报告联动关闭只改变提示，不阻止应用尝试发送。常驻通知依据当前连接集合展示建联数及每机回执汇总。编排器在已连接设备断开时单独发出一次事件，触发可清除的断连提醒。即使同一相机立即重连、连接集合的中间状态被合并，也能收到提醒。订阅时不重放历史事件。握手出错、定位过期或写入失败均不能单独触发断连提醒。见 D-062。

**位置写入与重连。** Android 的写入回调不能区分同一特征的两次写入。DD11 已发出且尚未收到回执时，超时或物理断开均淘汰原 GATT，旧回调不再参与匹配。传输层只为原连接需求尝试一次 autoConnect 替换，按原注册项身份核对所有权。替换连接必须先收到自身位置写入的成功回执，才可在下一次失联时再次自动替换。手动断开、设备移除或服务关闭后不安装替换句柄。创建失败时清除占位，后续可由用户或设备出现事件重新连接。

**相机 Wi-Fi → 手机存储。** `WifiRemoteController` 是 Wi-Fi 会话的所有者：会话归属与代纪（owner / epoch）、前后台计时、后台下载最多保留多久，都在这里裁决。Android 专有的网络访问在 `sharednew/src/androidMain/`（`AndroidPtpIpConnection`、HTTP 传输，以及 `AndroidWifiRemote.kt` 里的工厂 `createAndroidWifiRemoteController`）；浏览与下载由 `SonyContentCatalog`、`SonyImageTransfer` 完成；落盘经 `CameraImageStore`（实现是 `AndroidCameraImageStore`），需要转码时走 heif。Wi-Fi 默认只在应用可见时保留；例外是已接受的单张或批量下载，它们在后台保留到任务结束。划走任务卡或在根页按返回是明确退出，下载也立即取消。完整规则与时限见 `AGENTS.md`「Android 后台与退出语义」。

**通信与预览资源。** PTP/IP 会话拥有命令与事件连接；失去帧边界或网络失联时先结束命令等待，不自动重放动作。两条连接独立关闭，失流或握手失败、超时后物理关闭最多等待一秒，超时后旧连接由独立清理任务持有直至返回，不阻止新会话；正常关闭及在线握手取消仍等待两条连接，包含正在建连的原始 socket 清理，等待中失联则移交有界清理；所选网络失联由连接所有者独立观察，覆盖打开、退出和会话替换，自动请求在打开中失联时取消并限时等待旧清理，失败的原始 TCP socket 转交独立 IO 清理。取景读取块交给解码器处理，完整帧与读取缓冲的所有权彼此隔离。照片预览解码由共享协调器限并发；取消立即释放页面等待和缩略图暂停，已开始的原生解码返回前仍占用许可。原件下载和本地历史不归预览解码所有。

**下载历史。** `AppServices` 持有可选的本地 `DownloadHistory`，设置页控制启用与清除，Android 实现用私有 SQLite 保存身份摘要和已提交的媒体行。相机目录提供卡、数据库及文件信息；证据不足不恢复标记。控制器按目录代次在后台匹配稳定快照，将跨会话记录与本会话保存区分；清除历史时保留本会话标记。查看器允许用户明确重新下载，格式仍遵循设置。落盘成功后才登记历史；历史查询及存储失败不应中止照片传输。详见 `docs/wifi-architecture.md`。

**退出。** `AppExitGate` 给每次退出清理盖上有归属（owner）与代纪（epoch）的戳：旧 Activity 的迟到回调、已退休的退出流的迟到回调都被拒绝，新的连接请求可以取消尚未执行的退出。完整规则见 `AGENTS.md`「Android 后台与退出语义」。

**移除设备与系统驻留。** `DeviceDisassociationCoordinator` 协调设备解绑：无论是平台直接拒绝解绑且此前已停掉驻留（`presenceStopped`），还是解绑调用返回 `Success` 但随后复查仍发现原关联存在（`stopPresenceRequested`）并尝试恢复驻留，两种情况下 `DeviceRemovalOutcome.Rejected.presenceRestored` 均仅代表向系统恢复驻留观察的启动入口（`startPresenceObservation`）正常返回，不承诺系统之后持续有效，也不改变任何用户提示；不引入长期轮询或恢复登记表，也不按地址盲目补停，以避免误伤同址重新配对的新关联。

## 4. 关键接缝与文档指针

下表路径里的省略号各代表一段固定的目录：`app/…/` 指 `app/src/main/java/com/saschl/cameragps/`，`app/src/debug/…/` 指 `app/src/debug/java/com/sasch/cameragps/`，`sharednew/…/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/`，`sharednew/src/androidMain/…/` 指 `sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/`。

| 接缝 | 声明 | 实现 | 说明 |
|---|---|---|---|
| `LocationSource` | `sharednew/…/bluetooth/location/LocationSource.kt` | `app/…/service/location/PlatformLocationSource.kt` | 平台无关的定位来源，新鲜度按单调时钟判断 |
| `BlePeripheralTransport`、`CameraBleTransport` | `sharednew/…/bluetooth/transport/BlePeripheralTransport.kt`；`app/…/service/transport/CameraBleTransport.kt` | `AndroidBleTransport`；调试包可换成 `VirtualCameraTransport` | 真正收发蓝牙字节。`DebugOverrides.createTransport` 决定用哪一个 |
| `CameraImageStore` | `sharednew/…/remote/wifi/SonyImageTransfer.kt` | `sharednew/src/androidMain/…/remote/wifi/AndroidCameraImageStore.kt` | 照片落盘与格式转换 |
| `DebugOverrides` | `app/…/DebugOverrides.kt` | `app/src/debug/…/debug/RuntimeOverrides.kt` | 调试包的替换入口（声明在应用根包 `com.saschl.cameragps`，与调试源集的声明包不相交，D-025）；release 里为空 |
| `AppExitGate` | `app/…/service/coordinator/AppExitGate.kt` | — | 退出清理的 owner / epoch 守卫；反例测试 `AppExitGateTest` |

其它文档（都在仓库里，点开即可）：

- Wi-Fi 架构与生命周期：[docs/wifi-architecture.md](docs/wifi-architecture.md)
- 蓝牙首次配对、建联与握手规格：[docs/design/ble-connection/README.md](docs/design/ble-connection/README.md)
- 调试虚拟相机：[docs/debug-virtual-camera.md](docs/debug-virtual-camera.md)
- 索尼相机的时间、时区与夏令时（上游调查原文，各文开头有收录说明）：[docs/sony-time-sync-investigation.md](docs/sony-time-sync-investigation.md)、[docs/sony-dst-issue-314.md](docs/sony-dst-issue-314.md)、[docs/sony-firmware-dst-comparison.md](docs/sony-firmware-dst-comparison.md)
- 动效与动态背景：[docs/design/motion/README.md](docs/design/motion/README.md)
- 界面架构的所有者决定：[docs/ui-architecture-plan-2026-12.md](docs/ui-architecture-plan-2026-12.md) §0
- 规约（构建发版、后台与退出语义、组件库用法）：[AGENTS.md](AGENTS.md)
- 已决定的重大事项（只追加）：[DECISIONS.md](DECISIONS.md)；核心路径冒烟清单：[SMOKE_TESTS.md](SMOKE_TESTS.md)
