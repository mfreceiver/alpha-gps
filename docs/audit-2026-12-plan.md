# AlphaGPS 改进方案

给所有者和实施改动的 AI。依据：审计报告 `docs/audit-2026-12.md`、项目规约 `AGENTS.md`、《AI-DEV-GUIDE.md》、三份专项设计，以及主审在临时副本里的实测（第 10 节）。**状态：所有者已于 2026-12-05 确认本方案，并逐项作出选择（记录见 5.4）；实施按批次进行，每批的签收记录见第 8 节。** 写成本方案时没有改动仓库里的任何代码。

方案怎么来的：主审先在临时副本里把关键做法实测了一遍（第 10 节）；再由三个专项设计（架构、测试、工程与协作）整合成一稿；然后做了一次独立评审，提出 7 条必须修改、4 条建议，全部已处理；最后由主审修订成现在这一版。

- **您（所有者）**：读第一部分（第 1–6 节），在 5.1 做选择、在 5.3 给出验收样例。第二部分可以不看。
- **执行者（AI）**：按批次查 F 编号（第 7 节），用第 8 节逐批签收；拿不准的数字先查第 10 节。

先解释几个后文反复出现的词：

| 词 | 大白话 |
|---|---|
| 提交 | 一次独立保存的改动，有编号，可以单独撤销。 |
| 回退 | 用一次新的提交把之前的改动原样撤掉，像「撤销」，但不丢历史。 |
| 守卫 | 一段自动检查程序：违反了写明的规则就报错。 |
| 埋错 | 故意把一条业务规则改坏，看自动检查会不会报警。报警说明这条规则有人守；没报警就是漏洞。 |
| 用例 / 测试 | 让程序自动做一遍某个场景并核对结果。 |
| 主机测试 | 在电脑上跑的自动检查，不需要手机。 |
| 仪器测试 | 把测试包装到手机或模拟器上跑的检查。 |
| 真机冒烟 | 人拿着真实手机和相机把关键流程走一遍，核对结果。「冒烟清单」就是这些流程的列表。 |
| 覆盖率 | 自动检查「跑到过」的代码占多少。跑到过不等于核对过。 |
| 批次 / F 项 | 批次是一段可以整体验收的工作；F 项是其中一件具体的事，有固定编号（F-A 架构、F-T 测试、F-E 工程与协作）。 |

[1. 一页纸](#s1) · [2. 现状与预期要求](#s2) · [3. 目标架构总览](#s3) · [4. 批次计划总表](#s4) · [5. 需要所有者决定](#s5) · [6. 不建议现在做](#s6) · [7. F项明细](#s7) · [8. 各批次验收门](#s8) · [9. 追溯矩阵](#s9) · [10. 数字基线与实测](#s10)

# 第一部分　给所有者

<a id="s1"></a>

## 1. 一页纸

**现在的情况。** 自动检查看上去很健康：1,841 项日常测试全部通过，界面规约有两道守卫，发版脚本有一整套自测。但审计把代码故意改错 30 次（每处都是一个明显的业务错误，例如发给相机的日期多算一天、数据库允许过期操作生效），有 8 次所有检查依然全绿——测试「跑过了」这些代码，却没有「核对」结果。另有 13 处规则只有 1 个测试在守。直接连着 Android 系统的那部分代码（后台服务、通知、数据库查询）几乎没被电脑上的检查碰到（行覆盖率分别为 10%、0%、32%），而「连不上、存不下」恰恰最容易出在那里。

**要达到的状态。**

1. 已知的业务规则被改坏时，自动检查必定报警：先补上这 8 个漏洞，再给 13 处「单点保护」各加一道独立的把关。
2. 改完代码只跑一条命令。它保证测试真的重新执行过，并给出明确的「通过 / 失败」。
3. 架构有写在纸上的分工：谁可以调用谁，违反时自动检查直接指出是哪个文件；界面只管显示，业务流程搬到能脱离界面测试的地方。
4. 换一批新会话继续干活时，能从文件里查到铁律、模块入口和「为什么这样定」，不靠口头记忆。

**分九批做，每批单独验收、可单独回退。**

| 批次 | 做什么 | 做完您能得到什么 | 需要您或设备吗 |
|---|---|---|---|
| B0 护栏先行 | 建一条命令的检查入口；写好架构说明、决定记录、八条冒烟清单；开始记录覆盖率 | 以后说「检查通过」有据可查，测试确实跑了 | 做两个选择（5.1 第 1、2 项） |
| B1 堵最要紧的洞 | 只加检查、不改功能：补上 8 个漏网错误和数据库规则 | 日期写错、包头改坏、过期操作生效都会被自动发现 | 不需要 |
| B2 系统接缝安全网 | 让直接连着 Android 系统的代码也能在电脑上被检查；第一次把测试装到设备上跑；按授权采集相机样本 | 「连不上、存不下」有了第一道自动防线 | 需要设备；相机可以晚一点 |
| B3 检查闭环 | 修掉官方检查器报的 25 个错误并纳入日常；加依赖漏洞检查；加强公开发布前的防泄露扫描；加架构方向守卫 | 官方检查不再被搁置；越界的引用当场被指出 | 做两个选择（第 6、7 项）；可能联网 |
| B4 低风险清理 | 删掉确认没用的旧代码和对应测试；修正版本显示、隐私说明和 README | 不再被死代码误导；对用户的说明符合实情 | 做四个选择；复核一次自动入网 |
| B5 一致性收拢 | 相机兼容规则、超时数字、失败原因各自只写一处 | 改一处生效，不会漏改 | 用相机复核 |
| B6 结构整改 | 风险最高的一批：把界面里的业务流程搬出去，分步拆开 1,660 行的「大管家」类，解开蓝牙和 Wi-Fi 的互相引用 | 以后改功能不必先读懂无关的九件事 | 必须有真机证据 |
| B7 说明书收口 | 把 AGENTS.md 整理成「铁律 / 流程 / 指针」三层 | 新会话一读就懂规矩 | 不需要 |
| B8 仓库卫生 | 让本机签名文件不会被误提交 | 少一个隐患 | 不需要 |

**什么时候需要真机。** B0、B1、B7、B8 完全不需要设备。B2 起需要一台能装测试包的设备（模拟器或手机）；对时定位、拍照、下载、遥控只有真实相机能验。真机走完冒烟清单里需要相机的部分，一轮预计 10–20 分钟，首次配对另计。**没有真机时大部分工作照常推进**，对照表见第 8 节开头；只有 B6 必须等真机证据。

**真机冒烟多久做一次，需要您定。** 指引要求每次改动后把冒烟清单完整跑一遍（含真机）。本方案建议一个例外：电脑上能跑的自动项每次都跑，需要相机的真机项在「改到相关功能」和「准备发版」时跑。**这是待您批准的缩减，不是已定的事**（5.1 第 1 项）。您没决定之前只跑自动项；没经过真机验证的改动以「待真机验证」交付——不销待办、不发版。

**需要您做的三件事。**

1. **选择**（5.1，共 14 项）。最晚时间：第 1、2 项在 B0 开始前；第 8–10 项在 B4 开始前；第 13 项在 B6 开始前；其余在对应批次开始前。不决定时按各项「您不决定时」处理，不会卡住无关的工作。
2. **指定设备和相机**（5.1 第 3–5 项），B2 之前。另一项目正在使用的模拟器不会被使用。
3. **验收样例**（5.3）：尽早写出 5–10 条您自己的「我做什么、看到什么才算对」。这是指引要求的「由使用者给出的期望」；执行者不能替您写，也不能为了让检查通过去改它。

**不建议现在做的事**见第 6 节。审计的全部 35 条发现与这里的对应关系见第 9 节。

<a id="s2"></a>

## 2. 现状与预期要求

|指引要求|现状（审计编号）|差距|处理|
|---|---|---|---|
|架构说明与链接|S10、M3：指南有断链，缺全局入口|大|F-E03、F-E13|
|模块各有职责；拆分过大类|S1、S8：控制器承担十类工作|大|F-A09、F-A10、F-A11|
|依赖方向与 UI 边界|S2、S6：服务借用界面类型且传输层互引|大|F-A07、F-A08、F-A09|
|变更机型、超时能集中修改|S3、S7：版本门槛跨九个文件，预算分散|中|F-A04、F-A06|
|合并重复实现与清理特例|S4、S5、S9：解析差异与未接线路径并存|中|F-A01、F-A02、F-A03、F-A05|
|断言验证业务结果|T1、T9、T11：位置和时间未逐字段独立核对|大|F-T01、F-T10|
|替身保留原件，覆盖真实数据库及系统边界|T2、T7、T8：数据库规则被手抄，系统入口少有执行|大|F-T02、F-T04、F-T09|
|端到端及故障边界|T2：设备测试可编译，实跑未知|大|F-T05、F-T06、F-T13|
|真实样例|T6：缺可重放的机身记录|大|F-T08|
|人为埋错与变异得分|T10：30 次手挑中发现 22 次，全量得分未知|中|F-T03|
|覆盖率与量化地图|T3：审计时缺持续报告，主审已取得临时基线|中|F-T07|
|Git、小提交、回退|E9：已有历史，曾有成对提交；每步骤需能独立验证|小|F-E02、F-E14|
|统一入口与类型检查|E1：分散执行，测试可被缓存跳过；已有 Kotlin 编译|中|F-E01|
|格式化、重复与复杂度检查|E1、S1、S4：仅 IDE 格式约定与人工扫描；本轮按实际职责和重复点验收，暂缓引入额外硬门|中|F-E01、F-A05、F-A10|
|静态分析|T4：Lint 有 25 个错误|大|F-E04、F-T12|
|依赖质量、漏洞及泄密扫描|E2、E6、E8：缺依赖检查，发版指纹有盲区|大|F-E05、F-E06、F-E09|
|干净构建与版本来源|E3、E4：前置环境缺说明，开发版显示占位值|中|F-E07、F-E08|
|日志和错误诊断|E5：部分异常丢失原因|中|F-E11、F-T13|
|文档和代码同步、不变量与独立对账|S10、M4、M5：入口、待办依据和功能说明失配|中|F-E10、F-E12、F-E13|
|任务前声明、范围变化说明|M1：规约缺模块边界声明|中|F-E02|
|修 bug 先复现，连续两轮失败熔断|M1：缺固定流程|中|F-E02|
|独立评审、决定日志与新会话交接|M1、M2、M3：部分决定分散在 UI 说明|中|F-E02、F-E03、F-E12|
|每次完整冒烟|T2、T6：日常没有真实机身证据；按改动面签收的建议见第 5 节|大|F-T05、F-T06|
|修复方案可验证、逐步回退|E1、M1：尚缺整批签收和反例记录|中|F-E01、F-E02、F-T03|

<a id="s3"></a>

## 3. 目标架构总览



所有者可用三个问题验收：换机型时要改几个地方？离开照片页后谁能结束网络？即使相机断开蓝牙，照片下载还能不能完成？本设计将第一项交给协议能力规则，将后两项留给同一个会话所有者。包名用于找代码，无需为此增加 Gradle 模块。

以审计 §4 为起点，箭头表示源码引用。回调结果可以逆箭头返回。

```text
app 入口 MainActivity / AppServices                 创建对象、注入真实端口、绑定进程和窗口
 ├─ 新 AP/pairing、AP/settings、AP/bluetooth → 系统配对、设置与蓝牙端口
 ├─ 新 CM/connection ← DeviceConnectionReceipt（由 UI 迁入）
 ├─ 新 CM/camera ← 两种传输共用的机型规则
 ├─ app/ui → sharednew/ui                         导航、展示状态、采集用户操作
 ├─ app/service/coordinator → sharednew 连接契约    接受连接需求、解除关联、判定是否停服务
 ├─ app/service/transport → sharednew/bluetooth    Android GATT 与系统回调
 └─ sharednew/androidMain 的工厂                    组装 Wi-Fi 网络请求、相机连接和存储
      ├─ sharednew/bluetooth/session               单线程裁决 BLE 会话、登记设备、保留断线反馈
      └─ sharednew/remote/wifi                    Wi-Fi 会话、PTP/IP、相册与遥控
           ↑ BLE 准备和状态读写经窄端口接入；系统回调不直接发给页面
 sharednew/bluetooth、remote/wifi → camera          共用机型规则与小型值类型
 sharednew/.../database/devices                    Room 设备、用户意图；库文件名沿用
 sharednew/.../logging                             进程内诊断；由 app 汇到已有日志出口
 Android 图片实现 → heif Java → JNI → 原生解码库    保持唯一解码链
 app/src/debug → 主代码的 DebugOverrides 接缝       调试虚拟相机和照片库
```

下文 AP、CM、AM 分别为 app 的主 Kotlin 包、sharednew 的 commonMain、androidMain 根 Kotlin 包，路径全称见审计 §5。两个基础包的拼写原样保留。建议的包均指源码包，与安装包名无关。

|发起方（含子包）|允许|禁止或有限例外|
|---|---|---|
|AP/AppServices、AM 的 Android 装配入口|按需看见两种传输并注入实现|生产源集静态依赖 debug 类|
|AP/ui、CM/ui|读取业务状态、调用协调器、使用现有主题与动效|在页面中直接打开 GATT、执行删除事务或解析协议字段；CM 不得引用 AP|
|AP/service|CM/bluetooth、CM/connection、AP/pairing、平台端口|AP/ui、CM/ui，含仅借用枚举|
|CM/bluetooth/session|BLE 核心、CM/camera、小范围 Wi-Fi 状态与失败契约（F-A08）|调用 Wi-Fi 控制器、HTTP、PTP、解码器或页面|
|CM/remote/wifi|协议/存储端口、CM/camera、诊断|CM/bluetooth、CM/ui、AP、Android API；已有 8 个文件的图片依赖冻结|
|CM/database、CM/camera|存储自身所需类型、纯 Kotlin 类型|UI、两个传输实现或 AP|
|CM/bluetooth 的底层 transport/coordinator|自身端口、设备和诊断数据、机型能力|CM/remote/wifi；依赖会话编排器实施某条 BLE 操作|
|AM/remote/wifi|CM 端口、Android 网络与解码|把 Android Context 引入 CM；跨传输装配仅限工厂|
|heif|现有 JNI、libheif、libde265|app、sharednew 业务与界面|

目标有意允许 BLE 登记表保存 Wi-Fi 状态：界面目前观察的是同一设备快照，断线时可能仍要显示下载或关机结果。消除反向引用即可打破环，无需创建第二本设备账。登记表为保存、裁决 Wi-Fi 状态而保留的那几处引用，在架构守卫里单列为「契约键」——逐键列明，只能减少（F-A07、F-A08）。已有定位包编码、PTP 命令队列、HTTP 客户端、平台实现公共接口、主/调试接缝、现有 UI 守卫均保留。视觉库内部的包级互引不在本轮硬禁范围。


上述硬依赖由 F-A07 的 architecture_guard 严格模式和正反自测检查；系统调用的行为由 F-T04 验证，heif 模块方向由 Gradle 依赖与编译核对。源码包即可约束引用，无需新增 Gradle 模块。八处 ImageBitmap 引用先冻结，替换可能增加实时帧解码开销。协调器能直接接收系统端口并测试顺序；再套一层 ViewModel 会让业务继续依赖页面生命周期。

<a id="s4"></a>

## 4. 批次计划总表

- **顺序**：B0 → B1 → B2 → B3 → B4 → B5 → B6 → B7 → B8。只有 B8 可以随时单独做。B2 分两次签收（2a 主机部分、2b 设备与样本部分），B3 只等 2a。
- **规模**：排程【推测】，按「独立提交数 / 涉及文件数」估算，合计约 120–180 个提交；风险 S 低、M 中、L 高。
- **回退边界**：源码、测试、脚本、文档都能按提交逐个 `git revert`。三样东西撤不回来——已推送到公开 GitHub 的提交和样本文件（所以样本入库前必须先由您决定，见 5.1 第 4、5 项）；已经装到手机上的测试包（重装即可，无实质影响）；已经发布出去的安装包（本方案不涉及发版，发版仍走您现有的确认流程）。

| 批次 | 做完的标志（可核对） | F 项（从左到右） | 规模 / 风险 | 设备与您的参与 |
|---|---|---|---|---|
| B0 护栏先行 | `scripts/check.sh` 连跑两次都真实执行两组测试；三份说明文档非空；覆盖率报告从无到有 | F-E01 → F-E02 → F-E03 → F-T06 → F-T07 | 7–12 提交 / 约 15–25 文件，M | 无设备；5.1 第 1、2 项 |
| B1 堵最要紧的洞 | 故意写错相机日期或包头、让过期操作生效等 8 种错误，自动检查必须报警；生产代码零改动 | F-T01 → F-T02 → F-T03 | 8–16 提交 / 约 15–30 文件，M | 无设备 |
| B2 系统接缝安全网 | 2a：后台服务、配对等系统入口在电脑上有自动检查；2b：三组仪器测试各有一份本轮报告；相机样本按授权处理 | F-T01 → F-T04 → F-T05 → F-T08 → F-T09 → F-T10 | 16–26 提交 / 约 30–60 文件，L | 授权设备；真实相机；5.1 第 3–5 项 |
| B3 检查闭环 | 官方检查器零错误；架构守卫已接入；依赖漏洞有本机报告；防泄露扫描有自测 | F-E04 → F-T12 → F-E05 → F-E06 → F-E07 → F-A07 | 15–22 提交 / 约 30–60 文件，M | 权限撤回复核；原生库升级才需相机；5.1 第 6、7 项 |
| B4 低风险清理 | 删掉的每一组代码有引用核对记录；版本显示、隐私说明、README 与实情一致 | F-A01 → F-A02 → F-T11 → F-A03 → F-E08 → F-E09 → F-E10 | 16–24 提交 / 约 40–80 文件，M | 自动入网复核；5.1 第 8–11 项 |
| B5 一致性收拢 | 相机版本规则、超时数字各只写一处；310 两侧的参数、取消与旧回调反例通过 | F-A04 → F-A05 → F-A06 → F-E11 → F-T13 | 19–31 提交 / 约 30–60 文件，M | 浏览、遥控、下载后按 Home；5.1 第 12 项 |
| B6 结构整改 | 上一轮连接的迟到通知不能断掉新连接；下载时按 Home 与划卡的结果分别验证；服务不再引用界面；Wi-Fi 一侧不再引用蓝牙，蓝牙一侧只保留登记表的几处契约引用 | F-A08 → F-A09 → F-A10 → F-A11 | 32–42 提交 / 约 40–70 文件，L | 必须真机（第 8 节硬门槛）；5.1 第 13 项 |
| B7 说明书收口 | 原 AGENTS.md 的每条规约在新结构里有去处；文档里不再有代码中不存在的名字 | F-E12 → F-E13 | 4–6 提交 / 约 15–30 文件，S | 无设备 |
| B8 仓库卫生 | 本机签名文件路径被忽略规则命中且未被跟踪 | F-E14 | 1 提交 / 1 文件，S | 无设备；5.1 第 14 项 |
| 持续进行 | 每次核心改动后抽查埋错、记录覆盖率；按 5.1 第 1 项做冒烟；依赖按变动复查 | F-E02、F-T03、F-T06、F-T07、F-E05 | 随改动 | 视决定而定 |

<a id="s5"></a>

## 5. 需要所有者决定

这一节的三件事只有您能做：5.1 是业务边界上的选择（执行者只能在技术上比较优劣）；5.2 是授权——哪些事允许碰您的设备、样本和网络；5.3 是您自己的验收样例。每项都写了「您不决定时」的默认做法，所以不决定不会卡住无关的工作。

### 5.1 十四个选择

| 编号 | 在决定什么 | 建议 | 最晚 |
|---|---|---|---|
| 1 | 真机冒烟多久做一次 | 改到相关功能和发版候选时跑（待您批准的缩减） | B0 前 |
| 2 | 覆盖率下降要不要拦 | 只记录、不拦 | B0 前 |
| 3 | 用哪台设备、谁提供手机和相机 | 新建本项目专用模拟器；另指定持机人与相机 | B2 前 |
| 4 | 相机协议片段能不能录、留在哪 | 只存本机，或脱敏后入库；不决定则不采集 | B2 前 |
| 5 | ARW 照片样本怎么用 | 只存本机；不决定则只用已有样本 | B2 前 |
| 6 | 查依赖漏洞时允许联网到什么程度 | 允许下载公开漏洞库；其余逐项另批 | B3 前 |
| 7 | 发版脚本里的三字母前缀算不算敏感 | 请您先看一眼再定 | B3 前 |
| 8 | 「手动入网」旧路径要不要留 | 删除 | B4 前 |
| 9 | 今后会不会做苹果版 | 安卓专用则删苹果专用代码 | B4 前 |
| 10 | 还用不用源码开关做截图 | 退役，改用调试虚拟相机 | B4 前 |
| 11 | 开发测试包显示什么版本号 | 显示真实版本 | B4 前 |
| 12 | 后台发起的连接失败时要不要弹提示 | 保持现状，补上可查的原因 | B5 前 |
| 13 | 打开应用总开关时应该怎样 | 保持现状，只搬代码 | B6 前 |
| 14 | 版本标签要不要加说明 | 保持轻量标签 | B8 前（可独立） |

**1. 真机冒烟多久做一次**（最晚：B0 开始前）

- 指引的要求：每次改动后把八条冒烟清单完整跑一遍，包括真机。一轮预计 10–20 分钟，首次配对另计。
- 选项 A（按指引）：每个改动都全量跑。最稳，但每个小提交都要有人守着相机。
- 选项 B（建议）：电脑上能跑的自动项每次改动都跑；需要相机的真机项在「改到相关功能和准备发版」时跑。省时间；代价是两次真机之间，某个看似不相干的改动若意外影响了相机功能，会晚一点才发现。
- 您不决定时：只跑自动项，真机项记「待真机验证」；改动照此交付，不销待办、不发版。

**2. 覆盖率下降要不要拦**（最晚：B0 开始前）

- 现在的行覆盖率是 72.33%（sharednew 87.45%，app 25.17%）。覆盖率只说明代码「被跑到过」——sharednew 有 87%，30 个埋错里仍有 8 个漏网。
- 选项 A（建议）：只记录、不拦。每次检查出一份报告，用它找「哪里还没被测到」。
- 选项 B：设「不许下降」的门槛，数字掉了检查就失败。会拦住「删掉没用的代码」「新增还没来得及测的设备代码」这类合理改动，每次要人工放行。
- 您不决定时：A。

**3. 用哪台设备、谁提供手机和相机**（最晚：B2 开始前）

- 电脑上有一台正在运行的模拟器，但它属于另一个项目。本方案没有、也不会在上面安装任何东西。
- 选项 A（建议先做）：新建一个本项目专用的模拟器。不需要手机就能跑 74 项仪器测试里不依赖真实相机的部分；验不了蓝牙射频和厂商的后台限制。
- 选项 B（建议也做）：提供一台测试手机和一台支持的索尼相机，并指定持机人（可以就是您）。只有这样才能做真机冒烟。
- 您不决定时：不使用别的项目的模拟器；设备相关项全部记「待验」，B6 不启动。

**4. 相机协议片段能不能录、留在哪**（可选；最晚：B2 开始前）

- 现在的测试证明的是「代码符合我们的理解」，不是「符合相机」。要让测试对着相机真实返回的字节（相册列表、设备信息等）做核对，需要先在真机上录下来，去掉个人内容后只留最小片段。
- 选项 A：不采集。这部分测试继续用执行者手算的期望值；审计 T6（没有相机原始记录）保持未解决。
- 选项 B（建议的最低档）：只存本机。片段和原始记录放在您电脑上一个不进仓库的目录，测试只在本机跑；换一台电脑就没有这些测试。
- 选项 C（建议）：脱敏后入库。最小片段随仓库保存，测试对任何人都有效。**这份仓库将来推送到公开 GitHub 后，任何人都能下载，无法收回**；推不推、何时推仍由您现有的发版流程决定。
- 您不决定时：A。

**5. ARW（索尼原始格式）照片样本怎么用**（可选；最晚：B2 开始前）

- 仓库里已有一张真实相机拍的 HIF 照片（已在公开历史里）。验证 ARW 解码需要 ARW 样本。
- 选项 A：只用已有的 HIF 样本，ARW 解码记「未验」。
- 选项 B（建议）：您提供一张不含个人内容的 ARW，只存本机。
- 选项 C：您提供一张 ARW，脱敏后入库（同样会随仓库公开）。
- 您不决定时：A。

**6. 查依赖漏洞时允许联网到什么程度**（最晚：B3 开始前）

- 「查依赖有没有已知漏洞」其实是四件互不包含的事，授权是一件一件给的：
  - (a) 下载公开漏洞库到本机——只下载，不发送本项目的任何信息。
  - (b) 查两个公开子模块（libheif、libde265）的公告——查看它们公开仓库的发布说明，或把提交号（本身就是公开信息）发给公开查询服务。
  - (c) 在线逐个查询依赖——会把本项目「用了哪些库、哪个版本」发给查询服务。**本方案不走这条。**
  - (d) 让远端镜像推送告警——要把依赖图交给第三方。**本方案不建议。**
- 选项 A：全部离线。没有漏洞库可查，「依赖漏洞」记「未扫描」（等于现状），审计 E2 保持未解决。
- 选项 B（建议）：允许 (a)。之后断网扫描，不上传任何东西。
- 选项 C：允许 (a) + (b)。多覆盖两个解析照片的底层库。
- 「允许联网」不包含 (c)、(d)；它们任何时候都需要您单独点头。
- 您不决定时：A。

**7. 发版脚本里的三字母前缀算不算敏感**（最晚：B3 开始前）

- `AGENTS.md` 规定入库内容不得出现「另一内部项目」的名称。发版脚本的变量名统一带同一个三字母前缀，脚本开头注释写着「精简移植自另一个内部项目」。它是不是那个项目的名字，只有您知道（位置见审计 E7，报告里不重复这个前缀）。
- 选项 A：不敏感。不改名；新写的脚本不再使用这个前缀。
- 选项 B：敏感。需要盘点脚本、本机配置和已公开的历史；改写已公开历史代价大，要另立方案。
- 建议：先看一眼，再定 A 或 B。
- 您不决定时：按 A 的做法处理（不改名、不扩散），并在决定记录里登记为待定。

**8. 「手动入网」这条旧路径要不要留**（最晚：B4 开始前）

- 相机 Wi-Fi 入网现在只有「自动入网」一条路是通的。代码里还留着一条「手动等用户确认」的旧路径和它的界面分支，但没有任何入口能走到它。
- 选项 A（建议）：删除。少几百行要维护的代码和两套语言文案；将来需要可从 Git 历史找回。
- 选项 B：保留备将来开发。它是一条没被测过的路径。
- 您不决定时：B。

**9. 今后会不会做苹果版**（最晚：B4 开始前）

- 公共库里留着 6 组只为苹果系统写的策略代码（约 440 行）和 59 个专属测试。在安卓上它们永远不会运行，测试数量因此虚高。
- 选项 A（建议）：本项目安卓专用，删除。Git 历史可找回。
- 选项 B：保留，将来做苹果版时直接用。
- 您不决定时：B。

**10. 还用不用源码开关做宣传截图**（最晚：B4 开始前）

- 代码里有一个「打开就显示假相机」的开关，目前恒为关闭。
- 选项 A（建议）：退役，截图改用调试包里的「虚拟相机」。先比对一次两者画面一致再删。
- 选项 B：保留。
- 您不决定时：B。

**11. 开发测试包显示什么版本号**（最晚：B4 开始前）

- 仓库里写的版本号是占位值 0.3.2，正式发版时由脚本临时改写成真实版本（现为 0.16.2）。所以您自己编出来的测试包，关于页显示 0.3.2。
- 选项 A（建议）：开发包也显示真实版本。版本号只维护一处，测试包与正式包一致。
- 选项 B：加一个「调试」后缀便于区分。要多改一处发版脚本。
- 您不决定时：保持现状，这一项搁置。

**12. 后台发起的连接失败时要不要弹提示**（最晚：B5 开始前）

- 有些连接请求是从后台发起的（例如系统上报相机出现）。失败时现在只写日志、更新设备状态卡，不弹提示。
- 选项 A（建议）：保持现状，并补上脱敏后的失败原因，让状态卡和运行日志能查到为什么。
- 选项 B：弹一次界面提示。更及时，但在您没有操作时弹提示可能打扰。
- 您不决定时：A。

**13. 打开应用总开关时应该怎样**（最晚：B6 开始前）

- 现状有个小怪处：无论把总开关切到「开」还是「关」，应用都会先记下设置，然后要求后台定位服务停止。
- 选项 A（建议）：保持现状，只把这段代码搬到它该在的位置。行为零变化，风险最低。
- 选项 B：改成「切到开时不要求停服务」。这是新需求，要先定服务重启时机和已有连接的表现，单独做一个提交。
- 您不决定时：A。

**14. 版本标签要不要加说明**（最晚：B8 开始前；可提前单独做）

- 已有的 35 个版本标签是「轻量标签」：只指向一个提交，不带附加文字。
- 选项 A（建议）：保持轻量标签。与现有发版脚本兼容，历史不动。
- 选项 B：从下一版起改用「附注标签」（带发布者和说明）。发版脚本要相应改造并测试。
- 您不决定时：A。

### 5.2 授权是一件一件事给的

「同意方案」不等于「同意下面所有动作」。每件事单独授权，未授权的事不做，并留下对应的待验项。

| 动作 | 涉及什么 | 默认 | 不授权时留下什么 |
|---|---|---|---|
| 在您的手机或新模拟器上安装测试包（F-T05） | 设备上的存储与权限弹窗 | 等您指定设备 | 设备自动测试记「待验」；B6 不启动 |
| 在真机上录制相机返回的字节（F-T08） | 读取相机返回的相册信息、设备信息 | 等您授权（5.1 第 4 项） | 协议样本测试不做；T6 保持未解决 |
| 把脱敏后的片段存进仓库 | 随仓库公开，无法收回 | 等您授权（5.1 第 4 项 C） | 片段只留本机或不存在 |
| 提供 ARW 样本并存进仓库 | 随仓库公开 | 等您授权（5.1 第 5 项 C） | ARW 解码记「未验」 |
| 下载公开漏洞库（F-E05） | 只下载，不上传 | 等您授权（5.1 第 6 项 B） | 依赖漏洞记「未扫描」 |
| 查两个公开子模块的公告（F-E05） | 提交号是公开信息 | 等您授权（5.1 第 6 项 C） | 两个原生库记「未核对公告」 |
| 升级两个原生库的版本（F-E05） | 影响照片解码，必须真机验收 | 等您看过首轮核对结果 | 原生库保持当前版本 |
| 删除代码（F-A01、F-A02、F-T11） | 5.1 第 8–10 项，逐组授权 | 未授权的组保留 | 该组保持现状，不阻塞其它删除 |
| 联网做任何其它事（在线查依赖、远端告警） | 会对外发送本项目信息 | 不做 | 无 |

### 5.3 您的一次性输入：验收样例

指引要求「5–10 组真实使用场景的输入与期望」由使用者给出。它和技术测试是两回事：

- **您给定的期望**（本节）：您作为使用者认为「怎样才算对」。执行者不能替您写，**不能为了让检查通过而修改它**；要改只能由您改，并留下修改记录。
- **执行者拟定的用例**（第 7 节各 F 项）：把您的期望拆成可以自动核对的技术断言。拟定时如果发现与您的期望有出入，停下来问您。
- **从机身获取的字节**（F-T08）：相机实际返回的数据。它用来核对「代码的理解是否符合相机」。

**怎么写。** 不用懂代码，一行一条：「我做什么 → 我看到什么才算对」。可以加「我担心什么」。下面是格式示例（内容来自审计和现有冒烟清单，**仅供参照格式，请按您的真实习惯改写或另写**）：

| 编号 | 我做什么 | 我看到什么才算对 |
|---|---|---|
| 例 1 | 相机已配对，在室外等一分钟，拍一张照片 | 相机显示已连接；照片的拍摄时间是当时的时间，位置是拍照地点（南纬 / 北纬、东经 / 西经不错位） |
| 例 2 | 打开相机 Wi-Fi，进相册选一天，勾 3 张下载；下载第 2 张时按 Home 键回桌面 | 3 张都出现在系统相册；下载完成后通知栏的传输提示消失；回到应用不从头再来 |
| 例 3 | 下载中从最近任务里划掉应用 | 下载立刻停止；系统相册里没有残缺文件；蓝牙定位不受影响 |
| 例 4 | 设备页点「断开」并确认，然后把相机开关一次 | 应用不会自己重新连上 |
| 例 5 | 进遥控页按一次快门再退出 | 相机里多一张、只多一张 |
| 例 6 | 删除已配对的两台相机中的一台 | 另一台照常工作；被删的那台不再自动连接 |

**它们会被怎么用。** B0 时登记进 `SMOKE_TESTS.md` 的「所有者样例」区，逐条标注对应的冒烟项；B2 起由执行者写成自动检查或纳入真机步骤；每条样例记录确认日期和修改记录。只给出一部分时，缺的部分写明缺口，由执行者拟定的技术用例一律标「非所有者给定」。

### 5.4 所有者决定记录（2026-12-05）

所有者已阅读方案并逐项作答。下表登记原话与结果；以后改变某项决定时在 本节追加一行，不删旧行。

| 项 | 所有者的选择 | 登记结果与影响 |
|---|---|---|
| 1 真机冒烟频率 | 改到相关功能时跑 | 批准缩减：电脑自动项每次改动都跑；需要相机的真机项在「改到相关功能」和「准备发版」时跑。 |
| 2 覆盖率门槛 | 只记录不拦 | 不设门槛；每次检查照常出报告。 |
| 3 设备与相机 | 原话：「复用模拟器，那是共用的。」 | 允许在电脑上那台共用的模拟器上安装并运行测试包。手机与相机尚未提供：真机冒烟（第 8 节层③）记「待真机验证」，B6 不启动，直到有真机证据。 |
| 4 相机协议片段 | 脱敏后入库 | 授权采集并入库；采集需要真机，时间随第 3 项。 |
| 5 ARW 样本 | 提供一张只存本机 | 等所有者提供文件；提供前 ARW 解码记「未验」。 |
| 6 依赖漏洞检查联网 | 原话：「能否直接联网检索？我认为不需要这么注重安全风险」 | 可以。允许：(a) 下载公开漏洞库；(b) 查两个公开子模块的公告；(c) 在线逐个查询依赖。对外发送的只有公开库的名称与版本号。远端镜像告警 (d) 仍不做。 |
| 7 三字母前缀 | 不敏感，不改名 | 现有脚本不改名；新写的脚本不再使用该前缀。 |
| 8 手动入网旧路径 | 删除 | B4 执行。 |
| 9 苹果专用代码 | 安卓专用，删除 | B4 执行：删除 6 组策略与 59 个专属测试。 |
| 10 截图源码开关 | 退役，改用虚拟相机 | B4 执行：删除前先比对画面。 |
| 11 开发包版本号 | 显示真实版本 | B4 执行。 |
| 12 后台连接失败提示 | 保持现状并补原因 | B5 执行。 |
| 13 应用总开关 | 保持现状只搬代码 | B6 执行，行为不变。 |
| 14 版本标签 | 保持轻量标签 | 不变。 |
| 批次顺序 | 按方案顺序 | 不变。 |
| 文档入库 | 提交入库 | 审计报告与本方案已提交到 main（只在所有者电脑上，未推送）。 |
| 推进方式 | 连续推进到需要所有者时再停 | 每批照常过验收门并留记录；需要真机、需要所有者决定或触发熔断时停下汇报。 |

**验收样例（所有者原话，2026-12-05）**

> 1 无法正常建联，尤其是新设备。2 通过蓝牙拉起WiFi连接传输照片，随后返回设备页面，再次进入传输或遥控界面，担心WiFi连接未能成功再次拉起。

执行者对这两条的理解如下。**在所有者确认之前，它们按「非所有者给定」对待，但同样不得削弱**；确认后改标「所有者给定」。

| 编号 | 我做什么 | 我看到什么才算对 | 对应的冒烟项 |
|---|---|---|---|
| 样例 1 | 拿一台没配对过的新相机，第一次建联 | 一次就能连上并进入可定位状态，不出现「无法建联」 | 真机 3（需要相机才能验证） |
| 样例 2 | 通过蓝牙拉起 Wi-Fi 连接传照片；返回设备页；再进入传输或遥控界面 | 第二次进入时 Wi-Fi 连接能重新拉起，传输与遥控都能用 | 真机 4、5（需要相机才能验证）；「返回设备页后再次进入」已写进这两步 |

待所有者确认的一点：样例 1 是在说「现在的版本就会出现」，还是「担心改动之后出现」？两种理解下要补的自动检查相同，区别只在是否需要先在当前版本上复现。

<a id="s6"></a>

## 6. 不建议现在做

下面这些事看起来也「应该做」，但现在做要么风险大于收益，要么会把力气花在数字上而不是可靠性上。每条写了为什么，以及什么时候再考虑。

| 不做 | 为什么 | 什么时候再考虑 |
|---|---|---|
| 把公共库拆成几个独立的工程；改数据库名、照片解码链（heif / JNI） | 审计没有发现这些地方造成缺陷；拆分要动构建、Room 迁移和原生库，收益要很久以后才看得到 | 当出现「两个模块必须分开编译 / 分开发布」的实际需要时 |
| 为了让最大的文件变短而按行数拆文件、批量搬包、把图片类型抽象掉 | 文件长本身不是缺陷，改坏行为才是。搬动会制造大量「看起来改了、其实没变」的提交，冲淡真正的改动记录 | F-A09、F-A10 把业务流程搬出去之后，再看还剩什么 |
| 用相机商品名去推断它支持哪些功能；把两种日期解析强行合并成一种 | 相机最可靠的回答是它实际返回的命令结果；两种日期解析一种严格（分组用）、一种宽松（显示用），各有用途 | 相机新增了无法从命令结果判断的能力时 |
| 给覆盖率设硬门槛；接入全量变异测试工具并要求得分 | 覆盖率 87% 的模块仍有漏网，数字高不等于安全。全量变异工具在本项目这种 Android + KMP + 协程 + Robolectric 的组合上噪声大、耗时长，得分难以解释 | 手挑埋错反复在同一类规则上漏网时，先在一个纯逻辑包试点 |
| 在电脑上完整模拟 Android 的蓝牙射频、厂商后台限制、原生解码 | 模拟不了的部分硬去模拟，得到的是「测试过了」的假安心。这些必须靠设备验证 | 不考虑 |
| 为了让测试总数不下降而保留没用的测试，或加空测试 | 测试多不等于守得住。删掉死代码时，它专属的测试应当一起删并登记数量 | 不考虑 |
| 引入外部 CI、提交钩子、强制联网的检查 | 这是个人项目，规矩由 `AGENTS.md` 和本地一条命令保证即可；外部服务会带来新的联网与凭据问题 | 有多人协作时 |
| 把 Lint 的告警全部升级为错误；整批压制告警；全库统一格式化 | 一次性大改格式会污染历史，让人看不出真正的修改；告警里有不少是「有新版本」这类不需要动的提示 | 新增的告警类别确有风险时，逐类处理 |
| 所有异常都统一打印、把日志自动上传 | 日志里可能有位置、相机会话等敏感内容，本应用的承诺是不上传任何数据 | 不考虑 |
| 改写 Git 历史、替换旧版本标签、删除设计 PDF 和现有样本 | 历史可追溯比整洁重要；改写已公开的历史代价很大 | 不考虑 |
| 改变预测性返回、系统窗口、后台服务退出时序、支持语言、界面材质、分发方式 | 这些是所有者已经定下的产品决定，不属于本方案要修的问题 | 另立需求 |

# 第二部分　给执行者

<a id="s7"></a>

## 7. F项明细

【事实】审计全新执行的 1,841 项日常测试均通过，用时约 87 秒；两个界面守卫连自测约 4 秒。30 个刻意改错的规则中发现 22 个。仪器测试另计，74 项是源文件盘点数，不能当成设备上通过的数量。审计当时未取得覆盖率，主审随后在副本取得第 10 节基线（见 `docs/audit-2026-12.md` 第 263、459 行）。下列命令均为实施时在仓库根目录执行的验收设计，本方案只读，未在生产代码上执行。下表耗时除了上述总时间外均为【推测】预算，第一次实跑时记录设备、冷启动和热运行耗时。

| 层级 | 要回答的问题 | 源集与工具 | 时机和耗时 |
|---|---|---|---|
| 协议黄金样本 | 给定明确输入，写入哪个特征、多少字节、每个字段是什么；面对相机的固定响应，解析出什么 | sharednew/commonTest 的 kotlin.test 比较字面数组。来源标为手算或实机，分开报告 | 每次改动跑；单个字段类秒级 |
| 假相机集成 | 握手、定位源、串行操作、结果通知能否走通；错误回调是否落到用户看到的状态 | sharednew/commonTest 的生产控制器 + 脚本化传输，app/testDebug 的 VirtualCamera + 生产 orchestrator；runTest 虚拟时间 | 每次改动跑；秒至十余秒，不依赖硬件 |
| 系统接缝主机测试 | 原件有没有把 Android 事件交给正确对象；SQL、套接字、生命周期回调是否真正生效 | app/test 的 JUnit、少量 Robolectric；sharednew/androidHostTest 的 Robolectric、Room 和 bundled SQLite、本地 HTTP 服务 | 每次改动跑；首次拉取 SDK 另计，纳入日常实测总时长 |
| 仪器测试 | Android 系统真正安装 APK 后，资源、权限、媒体库、原生解码能否工作 | app/androidTest、sharednew/androidDeviceTest、heif/androidTest；AndroidJUnitRunner、Compose 测试、adb | 相关接缝、权限、ABI、SDK、依赖或测试配置变动后及发版候选；已启动模拟器预计数分钟 |
| 手工真机冒烟 | 手机系统和目标机身能否共同完成对时、照片定位、取图、遥控、后台恢复 | debug 或待验正式 APK + 已配对实体相机；读相机状态、照片 EXIF、系统相册及本机日志 | 相关功能变动和发版候选（频率见 5.1 第 1 项）；预计 10–20 分钟，首次配对另计 |

路径缩写沿用审计的 CM/AM/CT/HT、AP/AT/AI/AD，分别代表 sharednew 共用生产/Android 生产/共用测试/Android 主机测试与 app 主生产/主机测试/仪器测试/调试生产。新增 app 测试放与生产包相同的包层级。以下函数在同一 Bash 会话定义一次，后文直接引用；不设设备、覆盖率等环境变量即可跑日常。

```bash
# 日常检查：B0 的 F-E01 落地前使用；落地后由 scripts/check.sh 取代。
daily() { ./gradlew --no-daemon --console=plain :sharednew:testAndroidHostTest --rerun :app:testDebugUnitTest --rerun :app:compileDebugAndroidTestKotlin :app:assembleDebug && scripts/verify_ui.sh; }
# 只重跑一个测试类（或通配模式）：s ThumbnailBatchingTest、s 'WifiRemote*Test'、a AppExitGateTest
s() { ./gradlew --no-daemon --console=plain :sharednew:testAndroidHostTest --rerun --tests "*.$1"; }
a() { ./gradlew --no-daemon --console=plain :app:testDebugUnitTest --rerun --tests "*.$1"; }
```

关于这两组函数，主审实测过三点（第 10 节）：

- `--rerun` 是**任务选项**，只作用于紧挨在它前面的那一个任务。只在整条命令末尾写一个 `--rerun`，两个测试任务会显示 `UP-TO-DATE`——检查「通过」了，但测试没有重新执行。所以每个测试任务后面各跟一个。
- 过滤模式一个类都没匹配到时，Gradle 直接失败（`No tests found for given includes`），不会静默通过。类名拼写错误因此会被发现。
- 在 2322d598 上，`s 'WifiRemote*Test'` 命中 sharednew 的 5 个类、165 个测试（含 `WifiRemoteControllerTest` 的 137 个）。F-T09 把这个大类拆成 `WifiRemoteDownloadTest`、`WifiRemoteLifecycleTest`、`WifiRemoteCaptureTest` 后，这个写法仍然全部命中；所以凡是写 `s 'WifiRemote*Test'` 的地方，拆分前后都有效。后文一律用这个写法。

**G（日常检查通过）**指：两个测试任务都真实执行（任务清单里没有 `UP-TO-DATE`、`FROM-CACHE`、`SKIPPED`、`NO-SOURCE`）、零失败，构建成功，界面守卫末行 `verify_ui: PASS`。F-E01 落地前由上面的 `daily` 提供，落地后由 `scripts/check.sh` 提供（末行 `check: PASS`）。G 不运行设备测试；涉及 Android 系统接缝的提交另在连接测试设备后执行 F-T05。专项检查先用 `s` / `a` 快速迭代，**每个提交最终签收时必须跑 G**。

**各 F 项的不变项**：恢复正常代码后执行 G，测试 XML 确有用例、零失败。快速编辑可以用缓存，留证时确认两个测试任务都实际执行。记录总数与增删的类名，不能要求永久等于 1,841。项目本机运行，不引入指引中面向团队的 CI 或外部报告服务。

**保留资产。** `docs/audit-2026-12.md` 第 382–393 行核查了以下机制：生产对象直接参与测试、无 mock 框架、无恒真或禁用测试；保留 runTest、Compose 手动时钟及没有 Thread.sleep 的纪律。保留跨 DST 的字面对时包、Lord Howe 半小时变化、PTP/IP 请求字面包、真 SQLite 旧 schema 迁移、随机端口的真实 HTTP/套接字和超时。保留旧 owner/epoch、取消和退休快照反例，后台下载 30 分钟用虚拟时间推进；保留 ConnectionReplayTest 的可重放种子与缩短反例，留证注明实际参数。已有空、截断、畸形、重复、超时测试继续执行；大文件吞吐和系统杀进程另行实测，不能用虚拟时间推断。

下列编号的每一步独立提交。任一步含生产切换时，该步同时改调用者、测试装配、需要同步的文档及下降的基线；还原埋错后才提交。各步按依赖逆序用 `git revert <提交号>` 回退。删除测试需登记原因和实际数量，不能以维持审计时的 1,841 为通过条件。所有真机条目由所有者或指定持机人操作，执行 AI 记录设备、操作、现象与缺口。

#### F-A01 删除零调用声明与旧实现【S5、T5、S9】优先级：中

- **大白话**：一个看似还能用的入口会让维护者选错实现；删之前要查系统和调试入口，测试有时是唯一留下的调用者。
- **现状与证据**：【事实】孤立声明清单在审计 §2.3 S5；AP/database/devices/CameraDeviceRepository.kt:5 为空类，另有同名设备详情文件，只有 app 侧为空。CM/bluetooth/session/CameraSessionOrchestrator.kt:67 的 DAO 仅为构造负担。旧 HTTP 实现的主机测试真实覆盖 chunked、redirect、取消，不能只因生产未接线便丢失这些场景。
- **目标**：删除能用全仓引用和实际工厂同时证实无用的部分，让有效测试落在真实实现上。
- **做法**：
  1. 每组先执行 `git grep -nw '<符号名>'`（替换符号名）并查声明文件内其它顶层类型、同目录同名扩展、XML、Manifest、反射字符串、debug、测试与文档。判据为声明以外没有生产入口，不以文本计数代替审查。先删 app 的空设备详情文件、空 repository 及其注释和 CM/database/LogDatabase.kt:36 的旧注释，不碰 Room 当前 schema、迁移与数据库名。
  2. 同样核查并删 BluetoothController、仅供它用的 BluetoothCapability、BleSessionState；保留 BluetoothModels 中其它声明。另一个提交分别剪掉 TransmissionDot、deviceRemovedTransition、日志页孤立 toDisplayString 和 SharedBluetoothPermissionContent；保留仍被位置权限页调用的共享面板。
  3. 单独删 AP/utils/PreferencesManager.kt:17 未读的 KEY_BATTERY_OPTIMIZATION_DIALOG_DISMISSED 和 AP/service/FileTree.kt:13 的 getLogs；不清手机已有偏好、不改日志读取路径。
  4. 单独删编排器未用 deviceDao 形参，改 AP/AppServices.kt:170 及全部测试构造调用；检查位置与具名传参。DAO 的真实注入（例如 DeviceRemovalCoordinator）仍需保留。
  5. 对照 AndroidSonyLiveViewHttpTransportTest 三个用例，把仍缺的“分块响应读到照片”“拒绝跳转”“取消时连接只关一次”移到 CameraHttpTransport / AndroidCameraHttpTransport 的真实接缝，改错验证后再单独删旧实现及仅针对 URLConnection 的假对象。不能把针对旧 API 的断言硬套在新传输上。
- **涉及文件**：上述源码、AM/remote/wifi/AndroidSonyLiveViewHttpTransport.kt、同名 androidHostTest、实际 HTTP 传输测试与装配处。
- **验收标准**：
  - 命令：`git grep -nw AndroidSonyLiveViewHttpTransport -- '*.kt'` → 最后一组完成后退出 1；G 全绿。其余组逐一用其符号复查，重名时限制包。
  - 反向验收：让实际 HTTP 客户端接收重定向响应为成功 → 移植后的拒绝跳转用例必须红；恢复通过。
  - 不变项：G；清理后连接、照片读取和权限流程仍有生产入口。
- **回退**：单独撤回误判的一组；测试迁移可独立保留。
- **对用户可见功能的影响**：无。
- **规模与风险**：M；重点复核反射、扩展函数接收者、同名 sharednew 详情 ViewModel。
- **前置**：B2 实际系统接缝用例就位，按组操作。

#### F-A02 退役未接线功能【S5、T5】优先级：低

- **大白话**：测试里演示成功的功能可能在手机上根本没有入口，容易误以为对应的手机行为已受保护。
- **现状与证据**：【事实】AM/remote/wifi/AndroidWifiRemote.kt:17 创建自动连接器，未传手动连接器；CM/remote/wifi/WifiRemoteController.kt:200 默认 null。AP/ui/device/ScreenshotMockData.kt:10 开关恒假。审计 §2.4 T5 列出苹果策略与测试。
- **目标**：每个经批准退役的功能连同只为它存在的状态、文案和测试一起退出；继续覆盖 Android 实际入网和重连。
- **做法**：
  1. 每组执行 F-A01 的全仓引用核查，特别查 AM 工厂、虚拟照片装配、测试数据构造者；先把与手动用例共用的“取消后归还控制权、关闭后清理、重试不串代”固化为自动连接器用例。
  2. 手动组一个提交删除 WifiManualSetupConnector、supportsManualSetup、prepare/continueManualConnection、仅此分支使用的 deferred、AwaitingManualNetwork 及关联 UI（WifiManualJoin、WifiConnectFallbackContent、浏览/遥控页的条件分支）；逐键核对 en/zh-rCN 和测试，保留已被其它入口使用的凭据、IPv4 校验、WifiRemoteConnector 和系统网络批准状态。删除文档旧说明。自动入网仍由 BLE 取凭据。
  3. 苹果组一个提交：从 restore 移除 RestorePolicy（11 例），从 accessory 移除 AutoReconnectPolicy（12）、AccessoryCameraName（8）、AccessoryMigrationPlanner（12）、AccessoryPickerCompletion（13）、AccessoryPickerRunner（3）及独占声明，先检查这些文件间交叉依赖。各自的专属测试一并删除，保留共享 BLE 握手、重连与定位验证。不要按注释含 iOS 批量删文件。
  4. 截图组另一个提交：将 CameraDeviceManager 与 AssociatedDevicesList 的每个分支替换成开关为 false 时原来的表达式，删 ScreenshotMockData 与假数据专属 import；若虚拟相机与截图所需状态有差距先回报所有者。
- **涉及文件**：CM/bluetooth/{restore,accessory}、CM/remote/wifi、CM/ui/remote、AP/ui/device、AP/ui/AssociatedDevicesList.kt:60、相关测试和两套语言资源。
- **验收标准**：
  - 命令：`git grep -nE 'WifiManualSetupConnector|AwaitingManualNetwork|SCREENSHOT_MODE|AccessoryPickerRunner|RestorePolicy' -- '*.kt'` → 全部批准后退出 1；部分批准只查对应符号。G 通过。
  - 反向验收：在自动入网的取消处理漏掉释放 BLE 控制权 → `s 'WifiRemote*Test'` 的取消用例必须红。
  - 不变项：G；记录实际删除数量，59 只指苹果组，不含手动与旧 HTTP 测试。
  - 真机验收：设备页进入照片传输、拒绝再批准入网、浏览一日照片、返回设备页；debug 虚拟相机的小图库仍可进入。
- **回退**：按手动、苹果、截图独立 revert。
- **对用户可见功能的影响**：按现有接线无；截图制作方式可能受影响。
- **规模与风险**：M/组；误删自动路径共享的参数与失败指引。
- **前置**：对应所有者决定；B2 覆盖实际 Android 重连。

#### F-A03 修正架构说明与两处 Android 注释【S9、S10】优先级：中

- **大白话**：按旧说明排查会找错函数，按过时的“300 张”估计会误诊内存问题。
- **现状与证据**：【事实】CM/remote/wifi/ThumbnailBatching.kt:24、CM/remote/wifi/VirtualPhotoLibrary.kt:71、AP/utils/DeviceAssociationUtils.kt:62、AP/service/coordinator/ServicePresenceCoordinator.kt:57。以下行号是修改前的位置。
- **目标**：维护者沿文档能走到真实代码；已有兼容行为有证据，不用含糊注释当新需求。
- **做法**：
  1. 一次提交改 docs/wifi-architecture.md。第 247–248 行改成“browseDates 等待预览清理后调用 openCatalog；选择日期由 browseDate 调 dayPhotos”；第 251 行改为“组合会话的 openCatalog 使用现有 SonyImageTransfer”；第 266 行图中消息换成 openCatalog()，列出日期后请求 dayPhotos(dateKey)；第 612 行索引换为 runSession、browseDates、browseDate、leavePhotoBrowser。第 333–334 行改述为“两份缓存共用 32 MiB 估算解码预算，依次清非当前缓存、屏外、预取、必要时可见项，超大单图不加入”。第 628 行改述调试虚拟图库可浏览下载，不能拍摄或取景。第 73–74 行补“平台接线已去掉，共用源集还有仅由测试调用的苹果策略”，若 F-A02 已删则据实改为已移除。第 11 行删除不存在的证据页链接，改指实际协议源码与同名测试；第 631 行改指现存 debug-virtual-camera.md，并标明模拟器/真机边界。
  2. 独立提交修订 DeviceAssociationUtils 注释并用 Android 仪器样例验证 API 33 前分别返回 BluetoothDevice、蓝牙 ScanResult、空 extra 的结果（id、地址与对象）；API 33+ 沿用 AssociationInfo。先验证旧实现，两类均应可用；可在独立提交改成读取一次后按实际类型分支。未证实其它类型现行结果前，不扩大支持，不一概吞异常。
  3. Presence 的 TODO 改为当前合同“由 GATT 判定是否仍连，presence 提供消失提示，清理前重查关联/活动”；若要分别追踪 Android 16 两类事件，应先以日志/真机样本确认差别，发现确有工作才按项目规则进 todo。GlassOverlayFocus.kt:193 的 TODO 是上游问题的引用，保留复核条件。
  4. B7 文档负责人收口：AGENTS 的逐页背景与 UI 方案 §0.4 的窗口唯一背景对账，区分根采样与嵌套调用，逐页核实权限、欢迎、相册、遥控、快门、选择器；边表三张在 app、一张在 sharednew。历史正文中 4 个旧符号标历史即可。此处不改变页面与动效。
- **涉及文件**：上列文档与类、CM/remote/wifi/WifiRemoteController.kt:865、:910、CameraSessionRegistry.kt 的断开语义、#85 真机待办。
- **验收标准**：
  - 命令：`rg -n 'browsePhotos|openPhotoBrowser|beyond 300|wifi-remote-(protocol-evidence|android-testing)\.md' docs/wifi-architecture.md` → 退出 1；G 通过。
  - 反向验收：把文档示例恢复为 openPhotoBrowser → 上述检查出现命中；将下线清理跳过关联有效性复核 → presence 协调器竞态测试必须红。
  - 不变项：G；不因 TODO 变更改变 Android 16 服务退出条件。
- **回退**：说明、注释、兼容代码各自 revert。
- **对用户可见功能的影响**：无，系统兼容分支改动以实测为前提。
- **规模与风险**：S（说明）/ M（平台验证）；旧系统结果类型无法由主机假对象证明。
- **前置**：B4 可先修 Wi-Fi 文档，B7 用最终包路径再核一遍。

#### F-A04 集中索尼协议能力和机型判定【S3】优先级：中

- **大白话**：同一个版本切换点漏改一次，可能造成“能列照片，却不能关闭相机 Wi-Fi”。
- **现状与证据**：【事实】SonyPtpInitializer.kt:218 读的是相机操作返回的 vendorCodeVersion（Long?），与 PtpDeviceInfo.kt:104 提取的固件显示字符串是两个字段。按审计列出的行号实际有 **11 个比较点、9 个文件**，SonyWifiSession.kt 占 3 个。不同命令保留各自的首参数。直接把所有分支写成“返回 [1]”会破坏相机协议。
- **目标**：协议版本门槛一个定义，原始参数头、失败后的回退、日志、型号匹配行为可用独立例子验证。
- **做法**：
  1. 在 CM/camera/SonyCameraRules.kt 放 `usesExtendedParameters(vendorCodeVersion: Long?): Boolean` 与 `parameters(version: Long?, base: List<Long>): List<Long>`。旧版及未知返回原参数，310 起只在末尾追加 1L。固定期望用 null、309、310、311 与空、[0]、[300]、[控制码] 正交取样；测试不要调用生产规则生成期望。
  2. 逐行按下表替换，每一行可单独提交；每次先在对应假命令通道核对操作码、完整参数数组和返回处理，再跑 `s SonyCameraRulesTest` 与 G。只替换门槛，不把不同操作的权限、支持性与重试合进规则。

|源码（CM/remote/wifi）|输入 base|不可丢的条件|
|---|---|---|
|SonyWifiShutdown.kt:22|空|维持关机步骤与超时|
|SonyWifiSession.kt:212|[0]|读属性所属会话|
|SonyWifiSession.kt:243|[key.code]|只有扩展形式返回 INVALID_PARAMETER 才按旧形状重试|
|SonyWifiSession.kt:301|[0]|刷新动作所属会话|
|SonyContentCatalog.kt:208|空|不改变目录失败处理|
|SonyPtpShutter.kt:42|[code]|按下与抬起的 payload、超时不同|
|SonyBatteryReader.kt:62|空|缺失电量仍可继续|
|SonyPtpInitializer.kt:222|[300]|初始版本未知按旧形状探测|
|SonyImageTransfer.kt:165|空|模式切换结果仍须确认|
|SonyLiveViewEndpointResolver.kt:16|[0]|优先使用设备描述里的端点|
|SonyLiveViewStream.kt:160|[code]|取景控制不能触发拍摄|

  3. 将 CM/bluetooth/coordinator/BleRemoteModels.kt:48 的 ILCE-6400、A6400、希腊大写 Α6400 搬到同一能力规则文件，提供 `knownBleLocationConflict(name, isCustomName): Boolean`，旧 assessBleLocationCompatibility 委托并保留 Unverified。测试大小写、前后空格、后接空格的名称、仅前缀相似的 A64000、自定义名、空值。Wi-Fi 解析的型号格式正则只负责判定可展示的 PTP 字段，不当作支持机型白名单；可在该文件建 `reportedModelOrNull`，ASCII/长度边界检查仍属于 PTP 解析器。
  4. SonyDidVersion 的 DID 主版本 ≥4 允许组合、≥3 且非组合、支持媒体服务且声明 SDIO_OPEN_SESSION 才可分会话。抽纯布尔输入的能力规则，探测到的操作集仍由协议解析器提供；已记录的能力优先，不根据商品名推断是否可下载。
- **涉及文件**：表内 9 个文件、BleRemoteModels.kt、PtpDeviceInfo.kt、SonyCameraRules.kt 与对应 commonTest。
- **验收标准**：
  - 命令：`rg -n '>=\s*310' sharednew/src/commonMain -g '*.kt'` → 只在规则文件命中；`s SonyCameraRulesTest`、`s SonyPtpInitializerTest`、G 全绿。
  - 反向验收：将门槛改成 >310，或把 [300,1] 写成 [1,300] → 边界/命令记录用例失败；把未知型号判为已知互斥 → 机型用例失败。
  - 不变项：G；出现“未知”不凭猜测禁用相机功能。
  - 真机验收：记录可用机型的浏览、遥控读属性和关机结果。只有一台相机时另一侧版本只能标为样例覆盖。
- **回退**：按调用点 revert；保留先行特征测试。
- **对用户可见功能的影响**：无。
- **规模与风险**：M；区分 DID、固件文本和厂商操作版本。
- **前置**：B1/B2 协议与会话行为测试。

#### F-A05 合并重复的解析与命令构造【S4、S2】优先级：中

- **大白话**：同一条命令或同一种数据由两处分别解释，改对其中一处后照片和遥控仍可能表现不同。
- **现状与证据**：【事实】审计 S4 的七组均有生产调用；其中多组存在用途差异。SonyPtpInitializer.kt:69 宽松解码，另外两处严格；WifiPhotoViewerModel.kt:482 会显示无法解析的原文。
- **目标**：一份字段语义或字节布局有一个实现，调用方可明确表达不同策略。
- **做法**（每行先补固定输入/期望，再单独提交生产替换）：

|组|保留与目标位置|调用方与必须验证的差异|
|---|---|---|
|XML 三处|以 SonyLiveViewEndpoint.kt:37 的大小检查、严格 UTF-8、去注释、拒绝余下声明为公共 CM/remote/wifi/SonyDescriptionXml.kt，提供 uniqueText(bytes, tag, required)|SonyDidVersion.parse 要求恰一份有效版本；SonyDidMediaServer.supported 允许缺项且仅 Enable 为真；端点允许缺项、只解一次容许的实体、校验相机 peer。保留命名空间前缀和成对标签规则。先用原样例搬共用部分，DID 由宽松改严格独立提交，记录损坏 UTF-8 从可能接受改为失败。例：在注释内放非法字节仍须先拒绝；重复标签不得任选一个。|
|控制设备|CM/remote/wifi/SonyPtpShutter.kt:41 的控制包构造移入 SonyDeviceControl.kt 的 suspend send(code, down, timeoutMs)|快门按下 15000 ms、抬起 3000 ms；取景均 3000 ms，payload 分别 [2,0] 和 [1,0]，使用 F-A04 参数尾。快门保留 observe 日志；调用方各自解释响应与保证清理。|
|小端整数|从 PtpIpOperations.kt:107 取 get16/get32/put16/put32 到 CM/remote/wifi/PtpLittleEndian.kt|PtpIpHandshake.kt:53 与 operation 均改调。检查非零 offset、有最高位的数据、32 位无符号值；固定字节常量分别验证读、写，别只做自编码往返。|
|ISO|SonyRemoteProperties.kt:162 的位运算集中为 CM/remote/wifi/SonyIsoValue.kt 的 decode(raw: Long)，返回 Auto、Extended(value)、MultiFrame(value)、Numeric(value)|协议层保留 AUTO / ISO … (L) / MFNR … 的 fallback；WifiRemoteParametersSheet.kt:199 仅按语义选资源，compact 普通值只显示数字，扩展与自动仍走本地化，MFNR 沿用 fallback；raw 缺失返回原文。覆盖两种语言与未知高位。|
|时间戳|CM/remote/wifi/WifiCatalogSnapshot.kt:42 的 cameraDateKey 保留严格日历、时间与偏移检查；将 viewer 的“宽松展示”移为同包 CameraCaptureTime.kt 的 displayLocalTimeOrOriginal，再委托给 UI|能共用的字形与拆字段放一起，两种入口分别测试。按日归档必须拒绝非法闰日、坏偏移；显示保留可辨前缀、去掉小数与区域后缀、无格式原样、空白返回 null；不做时区换算。不要强迫两条正则等价。|
|URL|SonyLiveViewEndpoint.fromUrl 作为唯一检查点，结果内保存 host、port、authority、requestTarget；保留 redacted toString|CameraHttpTransport.kt:17 使用已解析结果。要求相机的 IPv4 字面地址、端口范围、可见 ASCII、禁止片段与反斜线；无端口用 80，Host 保留显式端口，只有查询时 GET 路径前补 /。不增加 DNS、重定向或跨主机访问。|
|前置检查/入网超时|沿用 WifiPreconditions；CM/remote/wifi 提取共用判定 wifiOff 优先、locationOff 次之；AM 的 AndroidWifiPreconditions 提供可同步读取的系统快照或短路查询，AndroidCameraNetworkRequest.kt:38 共用。统一等待预算见 F-A06|控制器认领 BLE 之前、独立调用 automatic.open 时、以及平台注册网络前仍分别复查；权限异常沿原边界映射，SDK >32 不因定位关闭拒绝。测首次开启后、注册前才关闭的竞态。系统 requestNetwork 超时需 Int，协程等待需 Long，单位同为 ms。|

- **涉及文件**：表内文件、SonyPtpInitializer.kt:85、SonyLiveViewStream.kt:159、AutomaticWifiRemoteConnector.kt:35、AndroidWifiRemote.kt:17 和对应单元测试。
- **验收标准**：
  - 命令：`s SonyPtpInitializerTest && s SonyPtpShutterTest && s PtpIpHandshakeTest && s SonyRemotePropertiesTest && s WifiCatalogSnapshotTest` → 均有用例且通过；各组均跑 G。
  - 反向验收：把 get32 最高字节读成有符号、把 Auto 特例放到掩码之后、或把 URL 默认路径直接写成空字符串，各组新增固定样例分别失败。把宽松显示移给按日分组 → 无效日期样例失败。
  - 不变项：G；严格化 DID 之外，序列化字节、重试、报错、权限映射和显示不变。
  - 真机验收：自动入网、读电量、快门仅触发一次、退出取景、打开含日期与 ISO 的照片，两种语言对照。损坏报文的结果以测试验证。
- **回退**：按组 revert；严格 UTF-8 改动单独可回退。
- **对用户可见功能的影响**：损坏的 DID 可能更早失败；无法确认所有旧相机是否发送非 UTF-8，若真实样本出现应先复核字节。
- **规模与风险**：每组 S～M；错误统一宽严、丢签名或提前取消网络请求。
- **前置**：控制包依赖 F-A04；ISO 的 UI 改动由本项实施一次。

#### F-A06 将 Wi-Fi 时间与容量预算按用途命名【S7】优先级：低

- **大白话**：把“等相机响应”和“允许后台下载”误当同一种超时，改一个数字会改变完全不同的操作。
- **现状与证据**：【事实】WifiRemoteController.kt:201 默认 30 分钟，PtpIpSessionOpener.kt:83 默认 20 秒；SonyImageTransfer.kt 有 128 KiB 元数据头、512 MiB 文件上限和 512 KiB 分块。ThumbnailBatching.kt:24 已有独立的 32 MiB 图片预算。
- **目标**：两个层共用的预算只定义一次；专属协议常量仍靠近协议；默认值、可注入参数与执行时点不改。
- **做法**：
  1. CM/remote/wifi/WifiTimeouts.kt 命名 NetworkJoinMs（60000）、BackgroundDownloadMs（1800000）、SessionOpenMs（20000）；用常量作原构造器默认参数，平台侧只在调用 Android API 时转 Int。用虚拟时钟同时覆盖到点、到点前返回前台、上一代迟到超时。
  2. 顺着 SonyWifiShutdown.kt:20、SonyPtpShutter.kt:37、SonyImageTransfer.kt:163、WifiRemoteController.kt:797 等调用点做单位表；只给跨调用者的同一政策命名，区分命令按下/释放、关 Wi-Fi、确认消息驻留、帧过期。BLE 唤醒轮询属于 bootstrap，HTTP 行长属于传输，图片分块属于下载；保留其专用名及默认值，已有常量不另造别名。
  3. 容量复用 ThumbnailBatching 的预算。元数据头/文件长度先查 long 到 int 换算，再让需共同验证上限的调用方使用 SonyImageTransfer 的具名上限。无调用重叠的限制留在拥有者；单独提交，不改真实进度或任何下载授权。
- **涉及文件**：上述文件、AutomaticWifiRemoteConnector.kt:35、AndroidCameraNetworkRequest.kt:58、SonyWifiBootstrap.kt:32、CameraHttpTransport.kt:44。
- **验收标准**：
  - 命令：`s 'WifiRemote*Test' && s ThumbnailBatchingTest` 和 G 通过。
  - 反向验收：将后台默认改成 30 秒，用不覆写默认值的后台下载虚拟时钟用例在第 31 秒仍应下载、30 分钟应取消；第一项断言应红。将超大缩略图挤入缓存 → 字节预算用例红。
  - 不变项：G；锁屏无用户下载即清理，划卡与根页 Back 即使下载中也立即取消，BLE/GPS 仍按自身需求运行。
- **回退**：按网络等待、会话、容量分组 revert。
- **对用户可见功能的影响**：无。
- **规模与风险**：S～M；防毫秒、秒、KiB 与字节混淆。
- **前置**：B1/B2；网络等待与 F-A05 共用同一提交或先定义再接线。

#### F-A07 在本机检查依赖方向【S6】优先级：高

- **大白话**：今后有人在后台服务里引用页面，检查应直接告诉他哪一个文件借错了东西。
- **现状与证据**：【事实】CameraSessionOrchestrator.kt:135 使用了完整包名，单查 import 会漏；QueuedBleGattPort.kt:8 的跨包 import 看起来只是接口，也属于应登记的边。
- **目标**：规则表里的硬边可复验；轻度互引暂记事实，新增同类越界不能拿旧问题抵账。
- **做法**：
  1. 新建 scripts/architecture_guard.py 和与项目命令习惯一致的 scripts/architecture_guard.sh；按 source set、Kotlin package 和引用目标分类。扫描 app 主/debug、sharednew commonMain/androidMain 的受管源码；只读被跟踪及新建生产源码，排除 build、测试、第三方；调试源可依赖主，反向静态引用拒绝。逐词读取 package、import、别名、星号、代码中的全限定名；跳过注释、字符串，注意模板表达式。守卫是源码约束，无法证明反射、回调时序或禁止同包内任意业务行为。
  2. 先在 2322d598 上复算六项规则，并与第 10 节的原型数字对照（服务→界面 8 处 / 3 文件、Wi-Fi→蓝牙等 8 / 4、蓝牙→Wi-Fi 11 / 3、公共库→应用 0、界面→系统蓝牙栈 13 / 7、Android API 35 / 12 且豁免后 0）；差异逐条解释，全限定名、别名、平台工厂、图片例外另列。随后在 B3 结束前的独立提交从当前树生成 docs/architecture-guard-baseline.txt，逐条复核“规则 ID、源集/文件、目标完整限定符、出现次数”。以多重集合逐键比对，禁止任何新增键或次数增长；strict 也拒绝已消失的遗留行；更新只可做差集和减计数。文件改名时清理旧例外，确需原样迁移的例外单列评审，不能运行全量重置吸收新违规。初始冻结 8 个图片文件，仅允许现有图片 API，不能开放整个 Compose。
  3. scripts/architecture_guard_test.sh 在临时目录制造旧 import、别名、星号、全限定名、同数量换文件、注释/字符串、次数减少未同步的样例，断言具体规则和退出码。将严格运行及自测纳入 B0 的统一检查入口，沿用其名称；UI 两项守卫及其基线保持独立。本项目本机验收即可，指引的 CI 建议不构成本项前置。
- **涉及文件**：三个新脚本、独立基线、B0 统一检查入口、ARCHITECTURE.md 中的依赖表。
- **验收标准**：
  - 命令：新脚本落地后 `scripts/architecture_guard.sh --strict && scripts/architecture_guard_test.sh` → 均退出 0；G 通过。
  - 反向验收：在 AP/service 临时添加 CM.ui.device 的星号 import（即使未使用）→ strict 失败并指出文件、规则、目标；删掉后恢复。用代码全限定名重试也须失败。另两个反例：把这一行越界 import 写进基线文件（等于用全量重置吸收新违规）→ 严格模式必须拒绝；只保留旧违规、不改任何代码时严格模式为绿——这**不算**守卫有效的证据。
  - 不变项：G；不得通过替换已有基线条目放行新违规。
- **回退**：守卫可单独撤回；业务修正仍可保留。
- **对用户可见功能的影响**：无。
- **规模与风险**：M；明确包扫描比编译器弱，以正反样例记录边界。
- **前置**：B0 有统一检查入口；全程本地，无网络。

#### F-A08 解除传输层循环依赖，迁出连接结果类型【S6】优先级：高

- **大白话**：蓝牙能唤醒相机 Wi-Fi，Wi-Fi 能报告下载进度；两者无需知道对方整台机器的内部结构。服务也无需打开“页面文件夹”才能读懂连接结果。
- **现状与证据**：【事实】CM/bluetooth/session/CameraSessionOrchestrator.kt:30 引用 CameraWifiCredentials、SonyWifiBootstrap、WifiPrepareEnd、WifiPrepareStage、WifiPreparationSummary、WifiRemoteConnectException、WifiRemoteFailure，另有全限定 WifiRemotePhase。CameraSessionRegistry.kt:6 引用 WifiRemotePhase、WifiRemoteState、WifiShutdownStatus；QueuedBleGattPort.kt:8 实现 WifiBootstrapBlePort。反向，WifiRemoteController.kt:5 使用 BleSessionPhase 与 CameraSessionRegistry；SonyWifiBootstrap.kt:4 依赖 SonyBluetoothConstants、BleOperation、BleOperationResult；WifiPreparationSummary.kt:3 依赖 BleOperationResult、summaryLabel。AM 工厂已注入 prepare/claim/release/cancel 回调。
- **目标**：公共 Wi-Fi 无一处引用 BLE；BLE 保有实际 GATT 准备流程；会话登记只向 Wi-Fi 暴露读写所需信息。服务到两个 UI 源包的边清零。
- **做法**：
  1. 先补 registry 合同测试：同地址大小写等价；离线开始可建展示行；普通晚更新不能复活已删设备；BLE 丢失时保留活跃 Wi-Fi；两者皆结束且无关机反馈才删除；有反馈仍可读。取消等待者不得取消真实连接。同期将 API 测试转换为通过真实登记表读写，避免假表抄一遍裁决。
  2. 在 CM/remote/wifi/WifiSessionStore.kt 定义窄接口：同步 `current(id): WifiRemoteState?`、`ensureDisconnectedEntry(id)`、`publishIfPresent(id, state)` 和只读可收集的状态视图（Map 的值只含 WifiRemoteState）。由 CameraSessionRegistry 实现，仍是唯一写者，保留连接代次和 shutdown 状态的退休判据。只读视图从现有 sessions 派生；若使用 Flow.map，页面初值显式从 current 取，命令和跨 visit 的同步判定始终直接读 current，不用异步 stateIn 缓存做所有权判断。一提交引入接口、实现与合同测试，控制器暂仍收旧构造参数。
  3. 先将 UI、ViewModel 与测试中 controller.sessions 对聚合对象的依赖改成新的 Wi-Fi 视图或 current。读取 BLE 明细的调用者仍直接用原 registry.sessions；逐项 grep 主、debug、Compose 测试和仪器测试。保留旧访问器直至仓库所有调用者转完。再独立提交将控制器构造器参数改成 WifiSessionStore，原 :630、:1601 的“若无则建 Disconnected”交给接口实现；:1848 updateReady 的门控仍在控制器。删除旧访问器。每步 `s 'WifiRemote*Test'` 和 G 均通过后再走下一步。
  4. 把 CameraWifiCredentials 从 SonyWifiBootstrap.kt:22 独立到 CM/camera/CameraWifiCredentials.kt，不改属性与 redacted toString，平台入网、调试与手动路径若仍在均复用。将 SonyWifiBootstrap、WifiBootstrapBlePort、WifiPreparationSummary 与两个准备期枚举迁到 CM/bluetooth/session（可逐文件提交）。QueuedBleGattPort 继续实现原来的 isConnected / hasCharacteristic / suspend execute，编排器仍在原队列、原锁内执行 MTU 与准备流程。若先搬 bootstrap 与端口，连带迁移 summary 或为过渡 import 保留明确初始基线，不新增反向边；最简单为一次原子包迁移。保留诊断限次、取消重抛与日志脱敏。
  5. 在 BLE 准备边界创建 `CameraWifiPreparationException(reason)`，只表达本层能产生的原因，如 BluetoothRequired、CredentialsUnavailable；Android 工厂注入的 suspend prepare 在边界将其映射回原 WifiRemoteFailure，对 null 仍按 CameraSetupFailed，对 CancellationException 原样传播。生产 automatic 与 virtual 分支必须引用同一适配函数。控制器先记 userCancelled 再取消任务的顺序保留；claim/release 仍由原会话所有者调用。把编排器 :135 的 Idle/Failed 判定提为 registry 方法 `blocksBleRemote(id)`，按现有相位逐值验证。此后保留的 BLE→Wi-Fi 直接类型依赖仅 registry 实现窄端口和保存/裁决状态所需的值；新增协议传输调用由守卫拒绝。AM 的工厂作为装配点单独登记。这些保留的引用在守卫基线里单列为「契约键」（逐键列明，只能减少、不能新增）：B6 验的是「契约键与登记在册的工厂装配键之外，三个方向归零」，不是整个方向归零——`WifiRemoteState` 等状态类型本身定义在 CM/remote/wifi，登记表要保存它就必须引用它；把这些类型搬到别的包牵涉几十个文件，不属于本项。
  6. 服务结果：CM/ui/device/DeviceConnectionReceipt.kt:8 整文件原名迁 CM/connection（含 DeviceConnectionAction、Acceptance、Rejection、Outcome、Terminal、Receipt）；其中 Accepted 有 Deferred 订阅/abandon 行为，不能改成只含布尔值的数据类。改 CM 详情页状态存储、AP/service/coordinator/DeviceConnectionRequests、ServiceConnectionRequests 和 AP/service/LocationSenderService、所有测试 import。另一个提交把 AP/ui/device/AssociatedPairingHandoff.kt:18 的 AssociatedPairingResult、AP/ui/pairing/PairingAttempt.kt:7 的 PairingBondState 迁 AP/pairing 下同名文件；交接结果转 UI 表示的扩展仍随 UI。两步均保留原类型名/可见性。sharednew 不能反向引 app，四个共用类型绝不能简单移进 AP/service。
  7. 位图边单独冻结：CM/remote/wifi 的 SonyJpeg、SonyArwPreview、SonyImageTransfer、SonyLiveViewStream、SonyWifiSession、WifiRemoteState、WifiRemoteController、VirtualPhotoLibrary 用 ImageBitmap。当前建议保留。未来若出现第二个渲染端，可试 `CameraFrame(width,height)`，Android actual 持有已解码位图，UI adapter 做零复制视图；仍需为诊断读取像素、字节预算及帧回收定义责任。改传 ByteArray 会让网格、取景与缓存重新决定解码时机，可能重复分配；typealias 仅换名字，并未得到隔离。以同一批照片在低内存机测峰值、帧耗时、缓存淘汰后再决定。现阶段只阻止依赖扩散；若 F-A10 移动已有图片处理，按职责等量转移例外并审查，避免每个新协作者都导入图片 UI 类型。
- **涉及文件**：上述两侧文件、AM/remote/wifi/AndroidWifiRemote.kt:17、CM/ui/remote/WifiRemoteScreen.kt:796、WifiRemoteControlScreen.kt:178、相应测试夹具与架构守卫。
- **验收标准**：
  - 命令：`rg -n 'com\.sasch\.cameragps\.sharednew\.bluetooth' sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi` 与 `rg -n 'import .*\.ui\.' app/src/main/java/com/saschl/cameragps/service` 均退出 1；严格守卫和 G 通过。重跑 B2 连接返回/取消、BLE 准备诊断测试，审查发布 APK 与 debug 的既有隔离。
  - 反向验收：将 publishIfPresent 改为不存在也建行，故意在旧连接取消后发一次迟到更新 → 合同测试红；让 abandon 取消共享 Deferred → 同一 attempt 的第二个等待者用例红。
  - 不变项：G；后台下载、明确退出、owner/epoch、关闭后反馈和日志脱敏维持原行为。
  - 真机验收：连接相机，进入图库，受控中断 BLE 后观察 Wi-Fi 会话，取消入网再进，确认不显示旧进度、不误断新会话。分别验证其它相机仍可正常定位。
- **回退**：按接口、接线、包迁移、错误映射、服务类型分开回退，遵守逆依赖顺序。
- **对用户可见功能的影响**：无。
- **规模与风险**：L；异步镜像状态、延后取消归因和吞掉取消异常风险最高。
- **前置**：F-A07，B2；F-A02 可跳过，保留分支同样迁移。

#### F-A09 将设备、配对与设置操作移出界面【S2、S8】优先级：高

- **大白话**：只要相机删除顺序换错，列表里虽然没了相机，后台可能还在等它；这类步骤应能关掉界面以后单独测试。
- **现状与证据**：【事实】CameraDeviceManager.kt:430 先匹配关联，:441 关闭 Wi-Fi 后再次确认身份，:454 调用 DeviceRemovalCoordinator 先删库后请求服务判断；选中项与自动打开标记在协程之外更新。AppControlsRows.kt:46 写入后无条件 stopService。PairingManager.kt:71 和 BatteryOptimizationCard.kt:51 直接处理 Android 系统 API。
- **目标**：每一条业务命令只有一个入口；页面仍持有呈现、焦点、导航与其订阅的生命周期。按下列每行先补特征测试，再以一提交搬实现并接线，不同时调整行为。

|功能|先补的验收样例|目标位置与页面职责|
|---|---|---|
|删设备|第一台与第二台地址相同、关联 ID 不同；关闭 Wi-Fi 挂起时替换关联；DAO 删除挂起/失败时没有 shutdown；正常时退休旧等待者和 GATT、删库、仅随后通知；多相机移除一台不自动打开另一台|AP/service/coordinator/RemoveAssociatedCamera.kt，suspend remove(target): RemovalResult；接收已匹配身份与 isStill 回调，调用 closeWifiIfStarted → 再验身份 → stopPresence=true 的 disassociate → retireAssociation(address,id) → disconnectDevice → 原 DeviceRemovalCoordinator.remove。AP/AppServices 提供真实依赖。页面仍先 cameraRemoved、清 pickedCamera；当帧清选中、禁止自动开剩余相机；只有实际成功才关对应照片路由并刷新。失败途径先按特征测试搬，不新增自动重试不可逆步骤。|
|蓝牙广播|进入页注册一次、离开卸一次、退休回调不更新新页|AP 下平台包 bluetooth/AndroidBluetoothStateObserver.kt，以 observe(callback) 返回解除函数；DisposableEffect 负责调用与 onDispose，不把监听扩大到应用进程。|
|ISO|0xffffff、两种高位 flag、普通、null，compact 与全称，保留两个语言资源对应显示|直接使用 F-A05 的 SonyIsoValue；UI 不再移位或掩码，协议层不消费 Compose 资源。|
|配对|读 bond 权限不足、createBond 失败、其它地址广播、晚到 Bonded、超时重读、页面退出与监听注销，验证只交接当前 association 一次|AP/pairing/AndroidPairingPlatform.kt，移 readBondState、createBond、registerSignalListener 与 Intent 解包；继用 PairingPlatform 接口。先迁移无 Compose 的 PairingAttempt、PairingScheduler 等定义到 AP/pairing，避免平台反向 import 页面；CompositionPairingScheduler、PairingDialogState 与阶段文案仍属 UI。检查 60 秒重读及 partial handoff（todo #72）。|
|应用总开关|开/关各一次，记录偏好写入和 stopService 的先后；写失败不得误报完成|AP/service/coordinator/AppEnabledControl.kt，setEnabled(enabled) 调已有 PreferencesManager，再经注入回调停 LocationSenderService；行负责读取/呈现和点击。Home、锁屏、离开设置没有调用此入口。若所有者另选开关行为，分开做需求提交。|
|电池优化与自启动|无可解析组件时隐藏自启动；有组件时启动成功；首次抛错回退、两次失败仅提示一次；切回页面/包更新可用性实时刷新，退出只注销一次|AP/settings/AndroidPowerSettings.kt 提供 canOpenAutostart、observePackages、openAutostart、openOptimization、openAppDetails。复用 BatteryOptimizationUtil。自启动失败回退应用详情，无组件直接返回；专属电池豁免页失败才回退通用豁免清单；详情页失败直接报告。保留 action、package URI、flags 和本地日志。UI 用 ON_RESUME 刷新、DisposableEffect 获取/释放订阅、原 snackbar 呈现最终错误。|

- **做法**：
  1. 将表中首列场景分别写成 B2 测试；系统行为用 Android 仪器，顺序/回退用可记录操作的小端口，避免 mock 整个页面。无独立入口时先通过原 UI 事件驱动，留存对外结果作为迁移前对照。
  2. 按 ISO → 开关 → 广播 → 电池卡 → 配对 → 删除分别迁；每提交流程只改一列。不要把相机删除、presence 自退与用户主动断开合并成一个 disconnect。
  3. 每次删除 UI 里的旧分支并接入新入口后，在 G 以外运行对应的系统或页面用例，保证旧路径已消失。UI 不引入新的 view model 层来转发单行命令。
- **涉及文件**：表内文件、AP/ui/device/AssociatedPairingHandoff.kt、AP/service/coordinator/DeviceRemovalCoordinator.kt、CM/ui/remote/WifiRemoteParametersSheet.kt:199、平台及 Compose 测试。
- **验收标准**：
  - 命令：`a RemoveAssociatedCameraTest && a AppEnabledControlTest`（本项新增），G 及 `./gradlew :app:connectedDebugAndroidTest` 各自通过。
  - 反向验收：删掉关闭 Wi-Fi 后的 isStill 检查 → 关联被替换的样例必须记录零次解除却收到解除而失败；将服务判断移到 DAO 返回之前 → 挂起删除样例失败。
  - 不变项：G；配对 owner、超时、后台语义和模态焦点顺序不变。
  - 真机验收：两台设备中删除一台；重新配对、取消再重试；切换应用开关，打开电池页并返回。厂商自启动页要在有该组件的手机验收，无组件手机应隐藏入口。
- **回退**：按功能 revert；若删除/配对身份样例红，停止搬动并复核时序。
- **对用户可见功能的影响**：无，厂商页面无法启动时沿用原反馈。
- **规模与风险**：每组 M，删除与配对各可达 L；保持 coroutine scope 的所有权，不能因代码移到 AppServices 就自动延长任务生命。
- **前置**：F-A05、F-A08 的相应类型先稳定；B2 的平台测试与 #70、#72 验证互补。

#### F-A10 分阶段抽取 Wi-Fi 控制器的工作单元【S1】优先级：中

- **大白话**：浏览、下载、遥控可以各自负责做事，但只能有一个地方决定某次连接何时真正结束，否则上一张照片的迟到回调可能关掉下一次连接。
- **现状与证据**：【事实】WifiRemoteController.kt:193 起类中有 sessionScope、activeConnection、attempt、binding、backgroundEpoch、photoJob、多个属性与取景任务；:379 已经委托给 PhotoMetadataLoader。CT/remote/wifi/WifiRemoteControllerTest.kt:542、:747、:866、:886、:924、:4349 分别覆盖页面离开、下载保活、截止时间、旧定时器、请求注册及封面晚写入。审计时该类有 137 个测试；F-A02 可能删手动用例，应保留有效用例清单，不机械恢复数量。
- **目标**：外部既有操作与状态持续可用；每个抽出的对象能明确回答谁启动任务、谁取消、哪些条件必须满足才能写回。禁止把控制器作为万能参数传回每个新类。
- **做法**（以下表每行一个独立生产提交；缺少的特征测试先单独提交。新文件均在 CM/remote/wifi，类名与文件同名）：

|顺序与对象|对外方法/由谁调用|留在控制器的责任与本步关卡|
|---|---|---|
|1. WifiRemoteConnection.kt|把 :39 的连接接口、connector 及就近的小契约原样独立成文件；实现方签名与可见性不动|零行为搬迁，G 与全类测试为基线；此步不声称已拆掉任何业务职责。|
|2. WifiDownloadBatch.kt|先抽纯函数 plan(downloads, catalog, saved, canConvert)，后独立抽 suspend run(plan, connection, onProgress, onSaved)，顺序执行、失败即停，成功文件立即记账|:1332 的“已接受用户下载”、每代目录校验、photoWork 与取消仍由控制器判定；回调走原 updateReady。取消发生在已保存一张、下一张未开始时，不重下也不漏记；只在最后一张回报完成。|
|3. WifiThumbnailLoader.kt|承接 :997、:1103、:1169 的抓取循环，公开 suspend loadDay/loadCovers；传入已绑定连接、当代 demand/holds 与可否发布的判断；内部复用 demandedThumbnailBatch / cacheThumbnail|控制器拥有 job 并负责在换日、离开、关闭时 cancel/join；两个缓存共用预算。保留可见优先、边缘预取、单个失败局部化及诊断异步取消。先抽选择/调度，再搬循环各一提交。避免在缓存管理类外再建一份位图副本。|
|4. WifiBrowseCatalog.kt|从 :865、:910 抽出 openDates(connection)、openDay(connection,key) 和从页面结果生成 catalog 快照的函数；showDates/切页使用同一份 handle 索引|原入口持有 generation、pageRevision 与 published state 的提交权，先等 previewJob.cancelAndJoin 再开目录；完成前核对 generation。测试 A→B→A 后旧页请求无效、旧封面不能回写；维持按日分组/空目录分支。|
|5. WifiRemoteActions.kt|从 :643 起抽 suspend probe、refresh、writeProperty、focus、toggleMovie 的执行与结果映射；同一时刻是否允许行动由入口判断|保留 propertyProbe/propertyJob/actionJob 的并发互斥、activeConnection 身份复核，取消仍抛出；写属性失败不覆盖新会话值。capture 的 Channel、确认定时器不随属性读取一起搬。|
|6. WifiLiveViewCollector.kt|从 :1767 抽 suspend collect(connection,diagnostics,onFrame,onStatus)，维护“第一帧/陈旧/结束原因”与子 watchdog；复用原诊断|控制器提供 sessionScope、UNDISPATCHED 启动、previous.cancelAndJoin 与 retry，确保旧 HTTP teardown 和 LIVE_VIEW_ENABLE 释放后才重开。预览失败不得结束仍可用的 PTP；无取景能力进入 Unavailable。对比失败、无帧超时、离页后旧帧晚到。|

  7. 每步后检查对外方法 connectAutomatically、switchPurpose、exitVisit、requestThumbnails、downloadPhotos、cancelPhotoOperation、closeAndJoin、相应 StateFlow 及其页面调用。能由纯函数返回结果就不额外建 scope；不要把每次状态更新都包一层总线。多个协作者争同一状态时停止下一个抽取，用独立测试先确定唯一写者。
  
  8. **暂留** start/runSession/disconnect、claim/release、visit 绑定、前后台 timer、owner/epoch、photoWork 与触发 capture 的队列。它们共同决定“在途任务属于谁”；分散 finally、NonCancellable 和 release 顺序的风险高于缩行收益。PhotoMetadataLoader 已管理 debounce、缓存与 interrupt，沿用原 request/cancel/interrupt/clear。保留两种不同日志标签及其隐私边界；不为了行数把大型页面也纳入这一批。

- **涉及文件**：WifiRemoteController.kt:286、:333、:569、:1474、:1556、:1605、:1767、PhotoMetadataLoader.kt:31、ThumbnailBatching.kt:31、上述新文件、WifiRemoteControllerTest.kt。
- **验收标准**：
  - 命令：每个提交 `s 'WifiRemote*Test'` → 全类有效用例通过，G 全绿。新抽取类的单测不能代替通过控制器入口的测试。保留原 AppExitGate 的 owner/epoch 及退休快照反例。
  - 反向验收：取消 activeConnection 身份复核 → 新增“前一会话迟到的属性读取不能覆盖下一会话”用例必须红；令旧后台定时器无条件 disconnect → retiredBackgroundTimerCannotKillNewSameCameraSession 红；移除批量取消检查 → cancellationAfterSavingAFileDoesNotStartTheNextDownload 红。每次抽取至少挑本步的一例埋错验证。
  - 不变项：G；权限、真实进度和明确退出保持瞬时；下载中的 Home/锁屏可保活，后台完成/失败/取消即结束，30 分钟截止，同代回前台取消定时器；退后台预览/缩略图/结果显示均不算下载，回前台不重开。
  - 真机验收：试转相册、进入单日、连续滚动后选片；批量下载第一张完成后切后台、回前台、再划卡。另测无下载切后台、根页 Back、遥控重试取景。核对保留已完成文件、Wi-Fi 正常清理、BLE/GPS 有需求时继续，不能为释放 Wi-Fi 新增停 FGS 回调。
- **回退**：每次撤回最后一个工作单元即可回原实现；若发生所有权/竞态回归，仅保留已证实安全的先行步骤。
- **对用户可见功能的影响**：无。
- **规模与风险**：每个协作者 M～L；跨会话晚回调与关闭顺序优先于缩短文件。
- **前置**：F-A04～09 的相关契约稳定，B1/B2 完成；连接阶段的真机限制以 docs/wifi-architecture.md 为准。

#### F-A11 小范围纠正包归属【S8】优先级：低

- **大白话**：先搬最容易让人找错的几项；单纯把所有文件换个目录只会让查旧问题变慢。
- **现状与证据**：【事实】CM/database/logging/RemoteDiagnostics.kt 与 AttemptSummary.kt 是内存诊断，数据库仍使用 AM/database/Database.android.kt:9 的既有文件名；AP/ui/device 下混有遥控页面，见审计 S8。设置和配对的系统代码已由 F-A09 管理。
- **目标**：从功能根包找到诊断与遥控宿主，存量设备升级后保持原数据库。
- **做法**：
  1. 独立搬 CM/database/logging 的内存诊断声明至 CM/logging，先列全部文件和调用者；检查同名、可见性、全限定名及日志标签，保持格式与上限；仅改 package/import。Room 实体、迁移 SQL、导出 schema、log_database 与现有实际存储原封使用。
  2. AP/ui/device 的 AndroidWifiRemoteScreen、AndroidWifiRemoteControlScreen 和 AndroidBleShutterScreen 可同移 AP/ui/remote；后者是蓝牙快门，并非 Wi-Fi 协议实现。先查三者依赖的 internal 扩展、根导航 import、debug 及 UI 守卫扫描范围。若与 F-A09 同时改同一宿主则推迟本步。ViewerFrameMetrics 仅在实有共同遥控调用时跟随；WifiEntry 属设备页启动与权限，保留。AP/ui/device 空文件与截图由 B4 一次处理。
- **涉及文件**：上列诊断/页面文件、AP/AppServices、导航与测试引用、文档索引；新增热点 UI 包同时核对 app/src/main/baseline-prof.txt 规则。
- **验收标准**：
  - 命令：`git grep -n 'sharednew.database.logging' -- '*.kt'` → 诊断全组迁毕退出 1；G，B6 strict 通过。
  - 反向验收：让一个消费者保留已迁出的 import → G 编译失败；将数据库文件名故意改掉 → 新增或既有“升级打开原设备库”样例应读不到原相机，恢复后通过。
  - 不变项：G；数据库未迁址、未要求用户重新配对。
- **回退**：按诊断、遥控宿主分别 revert。
- **对用户可见功能的影响**：无。
- **规模与风险**：S～M；路径引用遗漏，或误把日志包移动理解成存储迁移。
- **前置**：相关文件无并行结构变动；可排在 B6 最后。

#### F-T01 用独立字节核对位置和时间【T1、T10、T11】优先级：高

- **大白话**：手机显示已经发送，只说明写过数据。日期错一天、经纬度颠倒，照片仍可能落到错误的地点和日期。
- **现状与证据**：【事实】CM/bluetooth/coordinator/LocationPacketBuilder.kt:28 直接读取墙上时钟；CM/bluetooth/coordinator/LocationDataConfig.kt:10 给出两种头。CT/bluetooth/session/CameraTimeSyncControllerTest.kt:49 已经核对季节切换；HT/bluetooth/coordinator/PlatformTimeZoneInfoTest.kt:61 只核对位置包后缀。app/src/testDebug 的 VirtualCameraTest.kt:70 经生产定位链写入，AD 下 VirtualCameraProtocol.kt:137 只解出坐标。CM/bluetooth/session/CameraTimeSyncController.kt 的发送见该文件约第 198 行，对回执设 30 秒上限见第 217 行。
- **目标**：只运行共享模块即可分别截住 G1/G2/G3/G7/G8；能指出错在头、坐标、UTC 时间还是时区；模拟相机集成继续独立运行。
- **做法**：
  1. B1 在 CT/bluetooth/coordinator/LocationPacketBuilderGoldenTest.kt 增加下表，输入固定坐标和 PlatformTimeZoneInfo，直接调用公开位置包入口。CT 不可构造任意时区，下文装配补充将后缀例放入 HT。断言原始长度、固定范围和逐字节值；辅助函数只把空格分隔的十六进制文本转 ByteArray，不调用生产常量、生产解析器或调试相机。测试函数分为 headerAndLength、signedCoordinates、utcFields、offsetSuffix，失败显示字段和绝对下标。
  2. B1 的时钟例用 HT 同包 LocationPacketUtcWindowTest，调用前后分别取 java.time.Instant.now()，按独立的 UTC 日历枚举闭区间内的整秒，与包中七字节整体匹配。限制窗口例如 2 秒；若宿主跳时或被暂停超限，报告时钟前提失败，不放宽到一天，不逐字段分别容许两个值。这样无需改一行生产代码即可检出日期 +1。固定历史日期暂时无法仅用 runTest 驱动 Clock.System。
  3. B2 作为独立、可回退的小提交给 LocationPacketBuilder 增加 internal 同名重载，最后参数 now: Instant；公开入口保留原签名，仅转交一次 Clock.System.now()。在 CT 用固定闰日整包取代依赖墙钟的历史日期断言；HT 仅保留公开入口确实用当前 UTC 的接线检查。对时已有 internal 固定时间入口，B1 即可在 CameraTimeSyncControllerTest 直接加表，再用现有 fixture 检查真正写往对时特征的值和成功通知。
- **涉及文件**：上述两个新测试、既有控制器测试，B2 才动生产 builder。VirtualCameraProtocol 不作为黄金期望值的提供者。
- **验收标准**：
  - 命令：`s 'LocationPacket*Test'`、`s 'CameraTimeSyncControllerTest'`、`s 'PlatformTimeZoneInfoTest'`、`a 'VirtualCameraTest'` 均退出 0。
  - 反向验收：一次只改一项。交换拼接顺序 → signedCoordinates 红；UTC 日 +1 → utcFields 或 HT 的窗口测试红；长包标志清零 → headerAndLength 红；乘数改为一百万或倒排四字节 → signedCoordinates 各红一次。只跑 sharednew 就要看到实际断言失败。再把对时当地日期改成 UTC 日期，跨年或闰日对照必须红。
  - 不变项：全套日常与守卫全绿；旧调试包测试仍检测 G1/G7/G8。
  - 真机验收：见冒烟第 3 项，比对当时的 UTC、当地时间与实拍照片。
- **回退**：分别 revert 对时测试、位置测试或重载与其固定时间用例所在提交；不要留下调用不存在重载的测试。
- **对用户可见功能的影响**：无。固定时间仅内部使用。
- **规模与风险**：M；带符号 Byte 比较先统一为无符号十六进制显示。时钟接缝晚于 B1，避免把改生产实现带入只加测试的批次。
- **前置**：无；真机证据见 F-T08。

**位置包对照卡（偏移从零起）。** 全包按下表的固定字面片段拼接，除日期的 B1 窗口外不得从实测返回值截一段回填期望。所有长度、字段位置、保留位及标志的唯一布局来源目前是上述两份 Sony 适配代码；经纬度换算、补码和公历可以独立手算，但这不证明特定固件接受该布局。既有单测是交叉印证，不充当厂商协议。没有独立协议文档或抓包处均列为待实机确认。

| 区间/输入 | 期望字节（十六进制） | 推导与确认点 |
|---|---|---|
| 0–10，无时区后缀 | 00 59 08 02 FC 00 00 00 10 10 10；总长 91 | 头中的 59 为 89，较包长少 2；标志在第 5 字节（零基），以 config 布局为候选 |
| 0–10，有时区 | 00 5D 08 02 FC 03 00 00 10 10 10；总长 95 | 5D 为 93；与短包只在规定头字段、尾部有差异 |
| 11–18，纬 +1、经 −2 | 00 98 96 80 FE CE D3 00 | 1×10⁷=10,000,000；−20,000,000 的 32 位补码；高位在前，纬先经后 |
| 纬 −1、经 +2；以及 0、0 | FF 67 69 80 01 31 2D 00；或八个 00 | 分开覆盖南纬和西经；两坐标不对称，互换不能蒙混 |
| 纬 +90、经 −180 | 35 A4 E9 00 94 B6 2E 00 | 900,000,000 和 −1,800,000,000，合法闭区间端点 |
| 纬 −90、经 +180 | CA 5B 17 00 6B 49 D2 00 | 相反半球端点，保留符号；不定义范围外业务行为 |
| 纬 0.00000019、经 −0.00000019 | 00 00 00 01 FF FF FF FF | 缩放得 ±1.9；依当前 toInt 向零截断。舍入约定仅有实现证据 |
| 19–25，2024-02-29T23:58:57Z | 07 E8 02 1D 17 3A 39 | 年 2024=07E8，月日时分秒均为二进制数；两种包都是 UTC，即使本地已到次日 |
| 26–90；短包到此结束 | 65 个 00 | 65 独立于生产 padding；显式断言无额外尾巴 |
| 91–94，标准 −210，夏令 +60；标准 +630，夏令 +30；UTC | FF 2E 00 3C；02 76 00 1E；00 00 00 00 | 两个独立有符号分钟数，各占两字节，不能把 DST 加进标准偏移。Lord Howe 的偏移拆分另由 java.time 守住 |

**对时的独立卡片。** 13 字节从左到右为长度标记、两个保留位、当地年高/低、月日时分秒、夏令开关、有符号标准小时、绝对分钟。当地日历由 UTC 加两段偏移手算；意义取自 CM/bluetooth/coordinator/LocationPacketBuilder.kt:69 与现有控制器字面测试，具体字段解释还需机身确认。每行比较整个包。

| UTC、标准分钟、DST 分钟 | 期望值 | 能发现的错误 |
|---|---|---|
| 2024-02-29T23:45:59Z，+345，0 | 0C 00 00 07 E8 03 01 05 1E 3B 00 05 2D | 45 分偏移、闰日进三月 |
| 2025-01-01T00:15:00Z，−210，0 | 0C 00 00 07 E8 0C 1F 14 2D 00 00 FD 1E | 退回上一年、半小时西区分钟保持正数 |
| 2024-12-31T13:00:00Z，+630，30 | 0C 00 00 07 E9 01 01 00 00 00 01 0A 1E | 半小时夏令进新年，标准小时没有被进位 |
| 2024-02-29T00:00:00Z，0，0 | 0C 00 00 07 E8 02 1D 00 00 00 00 00 00 | 零偏移的午夜；同一 Instant 的位置日期与对时日期语义各自受测 |

**装配补充**：CT 只能用无参的 expect PlatformTimeZoneInfo()。因此 CT 的 headerAndLength、signedCoordinates 不读取可变时区作为期望；上表后三组后缀的确定性断言放 HT，复用 actual 的 internal(Instant, ZoneId) 构造（AM/bluetooth/coordinator/PlatformTimeZoneInfo.android.kt:15），分别传 2024 年 7 月的 America/St_Johns、1 月的 Australia/Lord_Howe、UTC。B2 给固定时刻重载传原时区对象即可验证全部日期；CT 如需直接做含后缀的整包用例，把内部重载的时区参数写成 standardOffsetMinutes、dstMinutes 两个 Int，由公开入口拆入。VirtualCameraProtocol.kt:138 实际会先读生产 config 核对包头和长度，两边一起改时它也会接受坏包，这正是 G3 需要独立字面的原因。

#### F-T02 把连接意图交给真正的 Room 查询验证【T7】优先级：高

- **大白话**：只测手抄的账本，数据库把两次点击记成两笔也不会报警。
- **现状与证据**：【事实】CM/database/devices/CameraDeviceDAO.kt:55–86 中 setDeviceEnabled 返回 Unit，其余三个条件更新返回行数；只有启用占位检查名称，撤回检查版本和 owner，清理检查关闭状态和 owner。AI/ui/device/DeviceConnectionIntentRoomTest.kt:31 用真实 app 请求与交接复现并发，另一个测试从 v8 重开；它没有逐一制造所有 SQL 反例。HT/database/DeviceInfoMigrationTest.kt:28、:79 已能在 SDK 35 跑真 SQLite。sharednew/build.gradle.kts 第 307–319、347–351 行配好了主机依赖和 JVM 原生库。
- **目标**：日常共享主机任务发现 D1、D2；重读整行确认没有越权修改设置。
- **做法**：
  1. 新增 HT/database/CameraDeviceIntentDaoTest.kt，沿用 RobolectricTestRunner、Config(sdk=[35])、ApplicationProvider、Room.inMemoryDatabaseBuilder<LogDatabase>(context).setDriver(BundledSQLiteDriver()).build()；每例新库、runBlocking、finally close，用生成的 dao 直接操作。不要把 AP 类依赖倒引入 sharednew。
  2. repeatUserIntent：插入 enabled=true/version=0/无 owner，同值提交仍为 0；关闭两次为 1，重新开启两次为 2。pairedTakeover：owner=A 且已启用，同值用户提交也应 +1、清 owner，旧配对撤回返回 0；断言其余字段原样。
  3. staleVersion：以关闭、非自定义、非 always-on、匹配名称、owner=A、version=4 的单行分别开新库。仅把参数改为 3/5、其他 owner、其他名称，分别应 0 且整行不变。正确参数唯一更新一行至 enabled=true/version=5；再次以 4 提交为 0。withdraw 测错 owner、错版本、正确后 +1 并清 owner；clear 测错 owner、已启用不清、正确关闭行只清 owner 不涨版本。用小写地址调用并保留邻机行，保护键归一化与更新范围。
  4. 在 HT 的迁移先例中独立补文件库 v8→当前→close→reopen，取导出 schema 建库，比较旧名称、always-on、遥控设置和新版本字段；AI 保留系统 SQLite 建库与两代配对并发的装配验证。不要用新建当前库冒充旧版。
- **涉及文件**：上述 HT 新类、现有迁移测试；生产 DAO 和 schema 不改。
- **验收标准**：
  - 命令：`s 'CameraDeviceIntentDaoTest'`、`s 'DeviceInfoMigrationTest'` 退出 0。
  - 反向验收：单独去掉 setDeviceEnabled 最后的幂等条件 → repeatUserIntent 的第一次同值提交即红。另一次将 enablePlaceholder 的等式改成 `(:expectedVersion = :expectedVersion)`，保留合法绑定 → staleVersion 应读到不应出现的更新而红。Room 编译错误不能算检出。
  - 不变项：日常与守卫全绿；AI 的交接并发与迁移保留。
- **回退**：按测试类 revert。
- **对用户可见功能的影响**：无。
- **规模与风险**：M；版号和 owner 必须明确设置，否则其他 SQL 条件可能遮住错误。
- **前置**：无。

#### F-T03 补齐漏网与单点规则的另一种观察方式【T10】优先级：高

- **大白话**：单看返回值可能正常，实际却保存了另一张照片，或者给了错误的排障提示。
- **现状与证据**：【事实】审计逐例改动见 docs/audit-2026-12.md:424–455。共 13 个单点，含 Q1、A2，其中三个落在同一调试相机测试。
- **目标**：B1 收掉全部八个漏网；单点优先加能从另一个入口观察用户结果的例子。
- **做法**：
  1. 在 CT/remote/wifi 的 SonyImageTransfer 测试中固定条目，然后只改变重新读取的名称（W3）、只改变拍摄时间（W4）、只改变大小（W1）；每例拒绝该项、目的地无已提交文件，邻项仍能下载。正常对照三字段完全相同能落盘。转 JPG 的扩展名从最终目的文件观察（W2）；用 101 项合法小目录验证第 101 项可选（W6，不需生成十万张照片）。
  2. 在 CT/bluetooth/session 的生产 orchestrator fixture 注入认证失败后断开（C1），断言可区分的认证原因；状态 0（C2）正常断开不提示认证错误；复用业务状态和用户排障模型，避免仅验证日志次数。定位边界在 CT/bluetooth/location 测精度恰好门槛、略差、略好（L2）、过期前后（G4/L1）与实际写入次数，虚拟时钟推进；勿将“未发送”与队列尚未调度混淆。
  3. 格式选择从最终可下载 JPEG 的对象 ID 观察 F1，EXIF 从非正方形独立样本核对宽和高（X1）。Q1 用只有报头的超限输入，须在读正文前拒绝；A2 以退出完成后迟到操作的可见结果核对。G1/G7/G8 的另一入口使用 F-T01。新增断言随对应测试放在现有套件中，每块独立提交。
- **涉及文件**：CT 中 SonyImageTransfer、WifiFormatPolicy、ExifMetadataParser、CameraSessionOrchestrator、LocationTransmissionManager、PtpIpPacketCodec 的测试及 AT 的 AppExitGate 测试。
- **验收标准**：
  - 命令：G。分别执行本节的单点改动，保存 XML 中测试名与断言值。
  - 反向验收：W3/W4 分别去掉一个字段核对，C1 将认证归为未知，L2 把 ≤ 改 <；各红在预期断言。结合 F-T01、02，八个漏网各有失败记录。其余单点照审计表逐条复查；只新增覆盖相同分支的重复断言不算另一观察方式。
  - 不变项：撤销每个错误后日常与守卫全绿，原有检测者仍在。
- **回退**：按照片、连接、定位各自 revert。
- **对用户可见功能的影响**：无。
- **规模与风险**：M–L；回执、任务完成、文件提交是三个不同时间点，只在相应完成信号后断言。
- **前置**：与 F-T01、02 并行。

#### F-T04 给 Android 接线增加能碰到原件的测试【T2】优先级：高

- **大白话**：登记表记对了，并不能证明系统来的旧回调被送进了那张表；划走任务卡也绝不能把正在工作的蓝牙一起关掉。
- **现状与证据**：【事实】docs/audit-2026-12.md:263–275；AT/service/transport/GattConnectionRegistryTest.kt:44 测真实登记表，AT/service/coordinator/PendingHandleRetirementTest.kt:171 自己实现退休逻辑，两种证据的力度不同。app/build.gradle.kts 第 146–154 行有 JUnit、协程与设备测试库，没有主机 Android 环境。
- **目标**：下表每条风险都有具体观察点；对 SDK 提供的回调至少有一个从生产入口进入的例子，对射频、系统调度及 JNI 则保留上设备的证据。
- **做法**：
  1. 按主审副本实测，在 app 单测启用 isIncludeAndroidResources = true，添加 testImplementation(libs.robolectric) 和 testImplementation(libs.androidx.junit)，后者提供 ApplicationProvider。用 SDK 35 runner 验包名，再使用真实 CameraGpsApplication、AppServices 及 LocationSenderService，发无前台会话的断开命令，验 START_NOT_STICKY 且服务停止。主审 261 例零失败，用例共 3.9 秒。AndroidBleTransport、PairingManager、HEIF 原生库的主机可测范围【推测】，分别先跑最小入口探针，不可模拟的部分交设备验收。
  2. 每个接缝分别提交“生产入口的最小可替换边界 + 相应测试”。优先替换系统调用和调度器，保留真实路由、登记表、协调器和日志机制。已有测试仍从原入口调用；测试可令请求挂起至指定时刻，无需 sleep。
  3. MediaStore、JNI、API 36 的 presence 回调按表加设备测试；不为了让主机全绿而排除设备用例。

| 原件与建议层 | 最值得做的用例与观察点 |
|---|---|
| AP/service/LocationSenderService.kt:144、:188、:215；AT 新 LocationSenderServiceLifecycleTest 用 Robolectric 驱动 service controller | 调真实 onTaskRemoved：已接受下载收到取消且网络请求释放；有需求的 BLE/GPS、前台会话仍存活。可用记录型最终端口辨别 Wi-Fi 清理、BLE 清理和停止服务。精确/粗略权限都没有时启动方不发 FGS 请求；分别给任一权限时 hasLocationPermission 为真。新 Service 只收到 Shutdown/Disappeared 时没有先前前台会话，不升前台，返回 START_NOT_STICKY。不要把 onDestroy 当作系统杀进程的必经回调。 |
| AP/service/CameraDeviceCompanionService.kt:33、:76、:90；真实服务回调 + 可控 preferencesLoaded 与启动端口 | 在等待偏好期间同 association 消失，解除等待后没有迟到的启动；不同 association 的新请求仍能提交。模拟丢定位/蓝牙权限，记录系统启动请求为空。真实 API 36+ 上关联变化用设备/实体相机核对；SDK 35 runner 承担较旧 AssociationInfo 分支。后台进程重建时重新读取持久化断开意图，旧 presence 不能重新启用用户已断开的设备。 |
| AP/ui/pairing/PairingManager.kt:42、:79、:99；对 Android 配对端口用 Robolectric，对状态机继续纯测 | 生产广播接收器忽略其他相机和不相关 action，目标地址从 bonding 到 bonded 才交接；离页注销后迟到广播不二次交接；权限异常或非法地址不会崩，得到不可用/失败并留原因。配对系统弹窗及用户拒绝需实体手机实测。 |
| AP/service/transport/AndroidBleTransport.kt:227、:423；生产退休函数提取后用 AT，真实回调入口做一例接线测试 | 把 registry.retireParkedHandle、closeGatt、发 Disconnected 这段作为同包 internal 泛型函数，例如 retireParkedConnection(registry, mac, close, emit)，让 AndroidBleTransport 和原 PendingHandleRetirementTest **都调用该实现**。未曾报告断开的 parked handle 只关一次、发一次；已报告的只关不重发；替换后旧 GATT 的晚回调不能消掉新连接。保留 GattConnectionRegistryTest 验锁与代际。另在真实 transport 入口注入窄 GATT 适配器或 Robolectric 可用的 handle，验证委托确实发生。系统厂商的连接竞争仍上真机。 |
| AM/remote/wifi/AndroidCameraImageStore.kt:32–72；sharednew/androidDeviceTest 新 AndroidCameraImageStoreTest | 使用专属测试文件名，真实 resolver 查自身行：create 后 pending=1，写固定字节 commit 后 pending=0、能重新打开且逐字节一致；abort 后仅该 URI 消失；commit 后误到的 abort 不能删成品。异常路径可在 HT 用可失败的输出流模拟 open 失败后删除新行；设备用例 finally 仅删自己创建的 URI。 |
| AM/remote/wifi/AndroidHeifConverter.kt:16、:44；设备测试调用生产 convertAndroidHeifToJpeg | 已知 HIF 转 JPEG 后可解码，方向归一、长宽与 fixture 描述相符，有来源的 EXIF 被保留；损坏 HIF 不产生相册成品；取消传播，外层 destination 清理临时文件。先使用现有小 fixture；可选实拍 Sony 样本单列。Robolectric 无法证明发布 ABI 的 JNI 正常。 |
| AM/remote/wifi/AndroidCameraThumbnailDecoder.kt:7；与解码同设备任务 | 同一已知样本经 decodeAndroidCameraThumbnail 与 decodeAndroidCameraPreview 两个真实入口均能绘制，尺寸满足各自上限；坏数据不会作为正常缩略图呈现。 |

- **涉及文件**：上表七个生产文件所在包及对应测试目录、app/build.gradle.kts、原退休测试。对 AP 逻辑注入仅限确实无法控制的系统边界。
- **验收标准**：
  - 命令：`a 'LocationSenderServiceLifecycleTest'`、`a 'PendingHandleRetirementTest'`、`a 'GattConnectionRegistryTest'`、`a 'ConnectionReplayTest'`，以及 F-T05 两模块设备命令。新配对和 presence 类须出现在 app 完整测试 XML 中。
  - 反向验收：把真实 onTaskRemoved 的 Wi-Fi 清理拿掉、把 AndroidBleTransport 的退休委托改成直接返回 false、或让已断开 handle 再发事件，分别必须有失败。若只删真实委托仍绿，说明仍在测抄件，不能验收。
  - 不变项：日常全绿，旧 owner/epoch 和退休快照反例留存。项目仍只在 debug 提供虚拟相机。
  - 真机验收：见冒烟第 3–7 项；系统杀进程单列设备/API 和能复现的条件；强行停止应用具有额外系统语义，不能据此声称已测低内存杀进程。
- **回退**：一次 revert 一组接缝与测试，最后才撤无调用的测试依赖。
- **对用户可见功能的影响**：预期无；生命周期的清理时机保持。
- **规模与风险**：L，建议每个接缝 M 以内。测试框架模拟权限不能替代系统前台服务限制。
- **前置**：B1 保持全绿；F-T05 可先提供设备运行入口。

#### F-T05 把设备测试从可编译变成有执行记录【T2】优先级：高

- **大白话**：能打包测试 APK，并不说明它曾在手机上点过一个按钮。
- **现状与证据**：【事实】docs/audit-2026-12.md:272 盘点 app 66、sharednew 4、heif 4；sharednew/build.gradle.kts 第 237–248 行启用主机与设备测试。审计遗留的 sharednew Gradle 任务清单实际列出 connectedAndroidDeviceTest。两模块 minSdk 31。设备结果和耗时本轮未测。
- **目标**：每次需要设备证明时能给出安装设备、运行任务、执行数量和失败详情。
- **做法**：
  1. 在 SMOKE_TESTS.md 的设备段记录下列命令。启动一个解锁的 API 35 x86_64 AVD 或连接一台授权的 API≥31 arm64 手机；执行 `adb devices -l` 确认只有目标为 device，`adb shell getprop ro.build.version.sdk` 和 `adb shell getprop ro.product.cpu.abi` 记录版本。debug 有 x86_64；发布 ABI 另用 arm64 验收。涉及 API 36 新回调时补该版本；音频、蓝牙和真实相册行为以目标手机为准。
  2. 运行设备组；对 Sony 原图套件另加属性。用 `test -f sharednew/src/cameraImageTest/fixtures/sony/manifest.json` 核对 fixture 位置；使用自有目录时传其实际位置。不具备时记“实拍样本未跑”，不能算通过。
  3. 记录提交、命令、API、ABI、测试总数/跳过/失败、实测时长及 fixture 状态。保存模块 build/outputs/androidTest-results/connected 与 build/reports/androidTests/connected 下本轮 XML/HTML（若版本目录不同，用下面 find 定位）。在本机保留失败用例、经过脱敏的 logcat 片段，禁止上传整份设备日志。编译成功、零用例、设备离线、runner 崩溃均不能盖章。

```bash
./gradlew --no-daemon --rerun-tasks :app:connectedDebugAndroidTest
./gradlew --no-daemon --rerun-tasks :sharednew:connectedAndroidDeviceTest
./gradlew --no-daemon --rerun-tasks :heif:connectedDebugAndroidTest
./gradlew --no-daemon --rerun-tasks -PsonyImageFixtures=sharednew/src/cameraImageTest/fixtures/sony :sharednew:connectedAndroidDeviceTest
find app/build sharednew/build heif/build -type f \( -name 'TEST-*.xml' -o -name index.html \) -path '*connected*'
```

- **涉及文件**：SMOKE_TESTS.md；设备任务从既有 Gradle 配置生成。
- **验收标准**：
  - 命令：以上前三个任务逐个退出 0，每模块出现本轮非空运行报告；第四条仅代表额外样本配置。首次使用 `./gradlew :app:tasks :sharednew:tasks :heif:tasks --all` 确认任务名。相关 Android 接缝、原生库、资源、runner 改动及发版候选必须实际执行受影响套件；发版候选跑三组。
  - 反向验收：在一条仪器断言内暂时调错预期 → 对应设备任务非零且 XML 有该用例；还原后重跑通过。
  - 不变项：维持主机命令及 UI 守卫；测试 APK 独享样本。
- **回退**：revert 设备段落或失败的测试配置提交。
- **对用户可见功能的影响**：无。
- **规模与风险**：S–M；首次 SDK/AVD 安装耗时另计。
- **前置**：Android SDK 和至少一台在线设备。缺设备时主机工作继续，设备门保留待验。

#### F-T06 把八条核心路径写入冒烟清单【T1、T2、T4、T6】优先级：高

- **大白话**：修改一处后，仍要知道能否拍、能否定位、能否保存，以及退出会不会断错连接。
- **现状与证据**：【事实】docs/audit-2026-12.md:14–20；退出语义见 AGENTS.md 的“Android 后台与退出语义”和 docs/wifi-architecture.md。虚拟相机阶段 A 只覆盖蓝牙。
- **目标**：SMOKE_TESTS.md 的每行有动作、可见结果和证据位置。执行记录用“通过／失败／未运行及原因”，每次逐行核对。
- **做法**：
  1. B0 建下列清单，链接现有验证入口和 F-T05，记录版号与机身固件。每次改动跑主机自动部分；设备自动项按 F-T05 的触发条件执行；真机频率由所有者选，相关功能及候选发布不可用模拟器代签。
  2. 按实测纠正清单文字，例如机身对时菜单的实际命名，不把测试中的时间偏移写成相机所有型号都支持的功能。

| 编号 | 命令或操作 → 期望现象 |
|---|---|
| 自动 1 | 执行日常检查（B0 后为 `scripts/check.sh`）→ app 与 sharednew 的测试实际执行、零失败；debug 构建及仪器编译成功，verify_ui: PASS。 |
| 自动 2 | 执行 F-T05 设备命令 → 实际安装并运行，有逐模块非空结果；碰到相册/解码改动须看真实媒体字节和 fixture 用例。 |
| 真机 3 | 机身启用位置关联及受支持的时间同步，手机授权，连到设备、等待一次有效定位和对时回执，拍摄新照片 → 机身显示连接，相机时钟与手机当地时间一致至观察精度；照片时间正确，抽查 EXIF 的南北/东西及坐标与测试地点相符。记机型、同步结果与误差；不保存个人精确坐标。无对时能力的机身记不适用并另选支持的机身。 |
| 真机 4 | 开相机 Wi-Fi，打开相册、切换缩略图及预览、选一个尚未保存的文件下载 → 文件出现在系统相册，打开后尺寸/方向、拍摄时间正确；选同一文件再试按现有跳过规则处理。 |
| 真机 5 | 相机启用遥控、进入遥控并触发一次快门、退出页面 → 机身实际新增一张照片，没有重复触发，设备仍可继续使用。 |
| 真机 6 | 有 BLE 连接需求时 Home/锁屏/切换应用：无下载的 Wi-Fi 会话应结束；另起会话接受批量下载后再 Home → 完整任务保留，成功、失败或取消后仍在后台就释放。回前台不会重开已经结束的会话。后台最长 30 分钟由虚拟时钟测试守住。 |
| 真机 7 | 下载中分别划掉任务卡、从根页 Back 明确退出 → 立即取消 Wi-Fi 下载并清理未提交文件；BLE/GPS 仍按原需求维持，前台服务无主动关闭。独立做设备页“断开”并确认 → 再次出现 presence 不得复活持久化断开意图。 |
| 真机 8 | 使用测试手机在已断开/已启用两种状态下各做一次进程重建，再次进入或触发真实 presence → 按保存的意图恢复；旧 Wi-Fi 会话不自动重开；未经系统授予定位权限时不崩溃、不错误启动定位 FGS。若系统没有实际杀进程，记录重建手段，另标系统回收待验。 |

- **涉及文件**：SMOKE_TESTS.md（与总体方案共用一份）。
- **验收标准**：
  - 清单本身（B0 交付）：八条每条都有可观察的期望；所有者样例（5.3）逐条登记到对应的冒烟项。
  - 命令，分三层各自留证：
    - ① 主机：自动 1（日常检查；B0 后为 `scripts/check.sh`）通过——app 与 sharednew 的测试实际执行、零失败，debug 构建及仪器编译成功，`verify_ui: PASS`。
    - ② 设备：自动 2（F-T05）在已授权的设备上运行，本轮有逐模块非空报告、零失败；没有设备时记「待验」。
    - ③ 真机：第 3–8 项由所有者或指定持机人逐行填写现象、机型与日期，频率按 5.1 第 1 项；没做的项记「待真机验证」。第 8 项若系统没有实际回收进程，另标「系统回收待验」。
  - 反向验收：在隔离副本让后台下载一律断开 → 自动后台策略用例必须失败，第 6 项的下载结果也应有可观察差异。
  - 不变项：守卫严格模式全绿；不新增用户数据采集。
  - 真机验收：上述表格的第 3–8 项。
- **回退**：revert 清单变动。
- **对用户可见功能的影响**：无。
- **规模与风险**：S 编写，实测另计；相机端 GPS 写入可能要等有效 fix 后才拍，不能用既有照片验收。
- **前置**：B0 可先定清单，设备证据依赖持机与授权。

#### F-T07 正式应用 Kover 并保存第一份可复查的基线【T3】优先级：中

- **大白话**：覆盖率能指出哪些代码根本没跑过。只看一个绿色百分比，仍看不出照片时间写错没有。
- **现状与证据**：【事实】审计 T3 未在仓库配置覆盖率。主审在同提交临时副本验证了根聚合，详见第 10 节。
- **目标**：得到含 app 与 sharednew 的同一份 XML 和 HTML，能找到具体盲区。
- **做法**：
  1. 在 gradle/libs.versions.toml 的 versions 写 `kover = "0.9.11"`，plugins 写 `kover = { id = "org.jetbrains.kotlinx.kover", version.ref = "kover" }`。根及两个子模块的 plugins 均应用 `alias(libs.plugins.kover)`。
  2. 根构建加入 `dependencies { kover(project(":app")); kover(project(":sharednew")) }` 和 `kover { reports { filters { excludes { packages("cameragps.sharednew.generated.resources") } } } }`。第一步与聚合配置可合一配置提交，再独立提交基线。
  3. 记录提交、环境、过滤规则、模块和分包计数。四个易错点：使用 project 路径（项目无 projects.app 访问器）；排除生成资源；报告筛选须使用实际包名，不能把文档示例占位符留在配置中；配置样例中的 N 是占位符，试门槛须填整数；XML 类名使用斜线。默认不设置 verify 门槛。
- **涉及文件**：版本目录、根和两个子模块的构建脚本、架构文档中的基线摘要。
- **验收标准**：
  - 命令：`./gradlew --no-daemon koverXmlReport koverHtmlReport :sharednew:testAndroidHostTest --rerun :app:testDebugUnitTest --rerun && test -s build/reports/kover/html/index.html && rg -q '/LocationPacketBuilder"' build/reports/kover/report.xml && rg -q '/LocationSenderService"' build/reports/kover/report.xml` → 退出 0；按第 10 节同口径记录变化。
  - 反向验收：临时从报告排除 LocationPacketBuilder，上列类名检查退出非零，恢复后通过。门槛单独在原基线副本试 `verify { rule { minBound(73) } }`，koverVerify 失败，改 72 通过。
  - 不变项：G，真机与 JNI 的覆盖另验。
- **回退**：先撤基线接线，再撤聚合配置提交。
- **对用户可见功能的影响**：无。
- **规模与风险**：M；排除规则和 debug 代码影响口径。
- **前置**：依赖可解析；B0。

#### F-T08 留下可独立重放的一小段实机证据【T6、T11】优先级：高

- **大白话**：手算布局能发现程序写错，只有机身实际接收并表现正确，才能说明我们对字段含义的理解有依据。
- **现状与证据**：【事实】docs/audit-2026-12.md:322–331；实拍 DSC04119.HIF 和 ARW 头属于照片数据，不是握手记录。SonyPtpInitializer.kt:128 的实机经验没有配套逐帧样本。
- **目标**：先覆盖一款所有者使用的机身：至少留一笔对时写入及回执、一笔位置写入及机身结果、一笔 Wi-Fi 目录或对象信息输入及解析结果。
- **做法**：
  1. 获得所有者许可后在自己的设备上用测试地点、合成设备名及专用测试照片，记录机型、固件、时区、标准及 DST 偏移、操作和观察。若无法取得某一路原始数据，将其保留为待验证；不要从生产 encoder 导出“实机样本”。
  2. 本机原始记录分离保存。选取最少的方向、特征/操作、字段字节与回应；清除地址、序列号、Wi-Fi 名称、口令、私人照片、精确私人坐标及文件路径。若改写了载荷，记录改写范围和受影响长度，标“由实机样本脱敏派生”。读取授权仅限所选材料，不把原始记录提交仓库。
  3. 在 sharednew/src/commonTest/resources/sony/protocol/放审过的片段和 manifest：来源、观察时间的粒度、固件、输入含义、期望、脱敏范围、sha256。新增 HT 下 SonyProtocolFixtureTest 读取 classpath 二进制样本，调用生产解析器/固定时刻 builder；共用手算测试继续覆盖该机身没出现的边界。不能获准入库时在本地可选目录重放，文档说明“无公开实机样本”。
- **涉及文件**：新增授权的最小资源、manifest、HT/bluetooth/coordinator/SonyProtocolFixtureTest.kt；Wi-Fi 可独立用 HT/remote/wifi/SonyCatalogFixtureTest.kt。
- **验收标准**：
  - 命令：`s 'SonyProtocolFixtureTest'` 与 `s 'SonyCatalogFixtureTest'` 读取非空样本并通过。文件哈希在测试中按 manifest 核对；样本变动不得自动更新期望。
  - 反向验收：只改一份样本字节 → 哈希校验失败；另保持样本不变、改解析出的已知对象 ID 或日期 → 业务断言失败。
  - 不变项：日常与守卫全绿，继续区分有来源的实机样本与手算样本。
  - 真机验收：冒烟第 3、4 项，每个样本须能对应一次真实操作与结果。
- **回退**：分别撤销对应样本及测试提交。资料进入公开历史后难以彻底撤回，入库范围须在提交前决定。
- **对用户可见功能的影响**：无。
- **规模与风险**：M–L；能否观察两种位置包取决于机型能力，不以伪造第二种样本补齐数量。
- **前置**：所有者决定证据保管范围并提供设备；先完成无隐私数据的 F-T01。

#### F-T09 收拢替身并拆开过大的套件【T8】优先级：低

- **大白话**：同一个假账本有六种写法，改接口时容易只修好其中一份。
- **现状与证据**：【事实】docs/audit-2026-12.md:344–353；WifiRemoteControllerTest.kt 4,394 行、137 项，HT/ui/remote/ViewerDetailsDrawerComposeTest.kt:268、:330 有 32 行相同装配。FakeSource 等同名数仅为审计估计，同名不保证行为相同。
- **目标**：共用确实相同的装配，测试名字仍能说明行为；不让假 DAO 承担 SQLite 条件的权威解释。
- **做法**：
  1. AT 已有 ui/device/FakeCameraDeviceDao.kt，其他 AT 用例改为复用、特殊阻塞/故障用接口委托覆盖一项；CT 的三处共享 CT/database/FakeCameraDeviceDao.kt。两个模块分别复用，不为跨源集共享生产化测试替身。逐类比对地址大小写、Flow 发射、初始数据及故障时序。
  2. 在 CT/remote/wifi 同包抽 WifiRemoteTestRig（只负责建立连接、提供固定时钟与外部端口）。按浏览/下载、后台退出、拍摄/取景逐组移到 WifiRemoteDownloadTest、WifiRemoteLifecycleTest、WifiRemoteCaptureTest；每步仅移动一组，保留测试方法名和全部断言。把抽屉重复装配变成私有 helper，测试仍直接陈述各自观察。
- **涉及文件**：上述 AT、CT、HT 测试；生产 APK 不依赖测试资源。
- **验收标准**：
  - 命令：`s 'WifiRemote*Test'`、`a 'PendingHandleRetirementTest'`、`s 'ViewerDetailsDrawerComposeTest'`；拆分前后对照 XML 中的“旧类/方法→新类/方法”，每次迁移总例与名称映射守恒。
  - 反向验收：把后台保留下载条件取反 → 新位置的后台测试仍红；让假 DAO 不发必要变更 → 依赖观察的调用方测试红。若只靠新增 fake 才能发现 D1，不算 SQL 测试。
  - 不变项：日常与守卫全绿，竞态挂起点与虚拟时间语义不变。
- **回退**：每个测试组单独 revert。
- **对用户可见功能的影响**：无。
- **规模与风险**：M；把“故意做错”的替身强并会丢反例，只合并语义相同者。
- **前置**：F-T02、03；可待对应代码发生改动时实施。

#### F-T10 给弱断言和自算期望增加外部判据【T9、T11】优先级：中

- **大白话**：编码和解码同时把字段顺序搞错，往返后仍能读出原值。只看往返成功会漏掉互操作故障。
- **现状与证据**：【事实】docs/audit-2026-12.md:355–380。CT/remote/wifi/CameraHttpTransportTest.kt:61、:71 有宽泛异常；CT/remote/wifi/ExifMetadataParserTest.kt:136 仅防崩；导图开关关闭时，部分渲染测试只有 setup。GlassComponentLogicTest.kt:245 复述常量；协议已有一组独立请求字面值。
- **目标**：原有往返、抗崩、差分测试保留各自意义，重要分支另有独立可失败的观察。
- **做法**：
  1. HTTP 坏头按输入细分：重复长度、冲突传输、未知编码用 IllegalArgumentException；负 Content-Length 的 error 分支用 IllegalStateException。过长报头与过大 chunk 分别核对本实现的 require/error 分类及阶段，保持 open 失败后连接关闭的断言。不能把所有异常统一改成 Exception 来计数。
  2. EXIF 保留固定随机种子与不抛异常属性，另造有效非正方形 SOF + 损坏 EXIF，使宽高仍可恢复、坏字段无值；截断到无法含宽高时二者为空。截图导出测试在无导出环境也检查实际可见的标题、打开/退出和点击行为；纯导出步骤记为产物生成。将 Switch 的单一宽度常量检查替换为实际布局/语义（已选、可切换、足够热区）。
  3. 在 PtpIpPacketCodecTest 的字面请求旁加独立捕获或手工按 PTP/IP 标头推导的响应：固定长度、type、transaction ID、payload；一项只做 decode，一项只做 encode，禁用生产编码器构造 decoder 的输入。对 AndroidPtpIpConnectionTest，本地 server 发预置帧并检查收到的原始字节。格式策略/Viewer/动效两个生产函数的一致性断言保留，分别再用“可下载项 ID／正确方向与比例／指定起终点矩形”固定实例核实。
- **涉及文件**：上列测试，HT 的 GlassTopBarIslandComposeTest、DeviceHeroComposeTest、DeviceReflowComposeTest 和 SceneTransitionComposeTest。
- **验收标准**：
  - 命令：`s 'CameraHttpTransportTest'`、`s 'ExifMetadataParserTest'`、`s 'PtpIp*Test'` 并取得 G；不设置截图变量时，关键界面断言确实执行。
  - 反向验收：把错误换成无关 NullPointerException → HTTP 测试红；交换 codec 两端的标头字段 → 独立字节测试红；将渲染标题去掉 → 即使不导图对应测试也红。
  - 不变项：日常与守卫全绿；不要求每个属性测试都写无意义的 assert。
- **回退**：按协议、媒体、界面三类独立 revert。
- **对用户可见功能的影响**：无。
- **规模与风险**：M；套件断言协议边界，不规定与业务无关的逐字错误消息。
- **前置**：手算样本可先做；实机响应依赖 F-T08。

#### F-T11 与架构清理同步核对 59 个旧平台测试【T5】优先级：中

- **大白话**：12 项旧平台重连测试通过，容易让人以为 Android 的后台重连也经得起这 12 项检查。
- **现状与证据**：【事实】docs/audit-2026-12.md:301–320。RestorePolicy 11、AutoReconnectPolicy 12、AccessoryCameraName 8、AccessoryMigrationPlanner 12、AccessoryPickerCompletion 13、AccessoryPickerRunner 3，共 59。测试数量与生产引用要分别盘点。
- **目标**：删除决策由架构项负责；每组被删除的测试能追溯到同组无生产调用代码。Android 的重连测试单列。
- **做法**：
  1. 每组删除前执行整词搜索，查生产、调试、测试及 build 配置；若出现新的活跃调用方，退出该组删除。取得当次测试 XML 的类/方法清单。
  2. 架构提交同时删除专属测试，在提交说明列出旧类、数量以及仍覆盖 Android 重连的原件测试。不要临时加相同数量的空测试抵消数字。两个版本若同时新增了用例，用净变化解释。
- **涉及文件**：CT/bluetooth/{restore,accessory} 中对应套件；生产删除由 S5 所属项统一提交。
- **验收标准**：
  - 命令：`rg -n -w 'RestorePolicy|AutoReconnectPolicy|AccessoryCameraName|AccessoryMigrationPlanner|AccessoryPickerCompletion|AccessoryPickerRunner' app/src sharednew/src`，全部清完后预期无匹配（退出 1）；G 通过。相同起点只删这六组时测试减少恰为 59。
  - 反向验收：在隔离副本刻意保留一个引用已删类型的测试 → 编译门红；另改变活跃的 parked handle 退休逻辑 → F-T04 的运行断言红，证明 Android 重连还有独立证据。
  - 不变项：日常与守卫全绿；不得连带删除 PlatformTimeZoneInfo 或通用协议逻辑。
- **回退**：与对应生产类在同一提交 revert。
- **对用户可见功能的影响**：无。
- **规模与风险**：S；以实施时调用图为准。
- **前置**：S5 对应架构项确认；B2 可盘点，B4 随生产删除验收。

#### F-T12 把 Android Lint 作为单独的验收门【T4】优先级：中

- **大白话**：测试没有走到的权限、界面状态错误，有些可以在安装前被静态检查指出来。
- **现状与证据**：【事实】docs/audit-2026-12.md:287–300：app 10 错/40 警告，sharednew 15 错/15 警告/1 提示；检测约 85 秒。警告数量与执行过的测试数量没有换算关系。
- **目标**：由 B3 工程项处理旧错误并接入统一检查，这里提供验收与反例，避免两份不同的 Lint 规则。
- **做法**：
  1. 以模块、检查 ID、位置、处置理由逐项记录权限和 Compose 错误。权限判断还需 F-T04 的“拒绝授权”运行用例。共享库权限若确属由 app 提供，只在能给出合并清单与调用条件的位置窄范围说明。
  2. 由统一检查入口调用两个任务，警告另列，不能全局关闭报错、用基线遮住新增问题。Compose 中状态读取改动要跑相应页面测试。
- **涉及文件**：app 与 sharednew 的 Gradle 配置、B3 对应代码与统一检查入口。
- **验收标准**：
  - 命令：`./gradlew --continue :app:lintDebug :sharednew:lint` → 两个报告均无 error、命令 0，保留 warning 数量与处置记录。
  - 反向验收：在隔离副本回复一个已修复的 RememberInComposition 例子 → 对应模块报告应出现该 ID 且统一入口失败。
  - 不变项：日常与守卫全绿，测试目录也纳入原先检查范围。
- **回退**：与 B3 工程项共用提交；如只回退一处修复，不能同时放宽检查。
- **对用户可见功能的影响**：本项仅验收；真故障修复由对应代码项说明。
- **规模与风险**：S 设计，清理时长见工程项；禁止按未核实的“误报”批量豁免。
- **前置**：B3 工程项，无需等待有覆盖率数字。

#### F-T13 在四处错误边界核对原因、取消与用户结果【E5】优先级：中

- **大白话**：失败后用户能看到原因才有办法处理。正常离页取消若也记成发送失败，排障时就会查错方向。
- **现状与证据**：【事实】docs/audit-2026-12.md:539–552；CM/remote/wifi/WifiRemoteController.kt:652–662 的探测异常转 Failed，后续属性读取异常返回 null，两段已有取消重抛。AP/ui/device/DeviceDetailServiceActions.kt:75–86 启动协程后同步返回 true；AP/ui/pairing/PairingManager.kt:79–92 部分非法地址直接返回；CM/bluetooth/location/LocationTransmissionManager.kt:156、:198 使用 runCatching。取消是否实际被误记需验证。
- **目标**：每个所选失败至少有本地可识别的阶段和类别，最终业务结果可判断；取消不记业务失败，敏感数据不进入日志。
- **做法**：
  1. CT 在原控制器 fixture 注入 probeProperties 抛普通异常，期望 Failed + 一条带探测阶段、原因类别的本地警告；readShootingProperties 单独抛错，允许保留旧属性，期望日志能区分读取与探测。两处分别抛 CancellationException，记录警告数不增加，旧 session 不发布新状态。
  2. AT 注入后台 submit 或 startForeground 抛 RuntimeException，用可控 dispatcher 推进，观察真实请求生命周期和警告。resumeConnection 的同步 true 只说明发起尝试；不能断言它同步知道稍后结果，也不能把 true 当连接成功。断言最终退出进行中状态，或由设计约定的失败通知实际送达。非法地址在真实 Android 配对端口测试（F-T04）触发，返回 false，不启动配对，日志能区分权限拒绝和输入无效。
  3. CT 在周期发送与首次发送两路各注入普通异常/取消。普通异常有阶段与失败结果，取消应保持取消语义、没有“发送位置失败”错误；同时验证不会报告本次成功。用现成 RecordingLogger/KmLogging 或测试 Timber Tree 收集本次事件，finally 恢复。测试记录 Throwable、级别、阶段和最终状态；不要逐字固定中英文句子。把合成坐标、口令等哨兵同时放入输入或异常消息，检查最终可显示日志未泄露哨兵（含异常消息/堆栈呈现渠道），不调用上报接口。
  4. 每组先写红测试再随 E5 的生产处理一并提交。遇到取消已正确传播的路径，只补回归；不要以匹配到 catch 的数量作为故障数。
- **涉及文件**：上述四处与相应测试包；优先扩展现有日志测试 fixture，不新建全局日志框架。
- **验收标准**：
  - 命令：`s 'WifiRemote*Test'`、`s 'LocationTransmission*Test'`、`a 'Pairing*Test'`、`a 'DeviceDetailServiceActions*Test'` 并取得 G；命令过滤器必须匹配真实测试。测试名称含阶段，例如 probeFailureRecordsCause、cancelledSendDoesNotLogFailure。
  - 反向验收：删一条真实警告 → 对应原因断言红；吞取消转为普通异常 → 取消用例红；把异常中的敏感哨兵直接拼接进可见日志 → 脱敏断言红。
  - 不变项：无远端收集，正式包仍只用现有系统与内存日志，运行日志无精确坐标。
  - 真机验收：拒绝必要权限并尝试连接，查看设备状态与“设置→帮助与诊断→运行日志”；提示和原因一致，正常取消没有伪失败。
- **回退**：按故障边界 revert 对应测试与 E5 生产改动。
- **对用户可见功能的影响**：有，故障线索更明确；无线协议、权限申请与退出行为保持。
- **规模与风险**：M；全局 logger 的测试必须恢复状态，进程死亡后内存日志不能当作持久化证据。
- **前置**：B2 的真实系统入口，B5 的 E5 错误语义定稿。

#### F-E01 一条命令给出本机检查结果【E1、T4】优先级：高

- **大白话**：少跑一组检查也可能看到成功，尤其是上一次测试结果从缓存恢复时。
- **现状与证据**：【事实】AGENTS.md:27–28 分列四个 Gradle 任务及脚本；`scripts/verify_ui.sh` 第 6–22 行依次跑两个严格守卫、两个守卫自测，原样返回失败码。发版六个自测分别覆盖 APK、双源发布、本机配置、URL 限制、版本递增、版本注入；GitHub 自测自建沙箱和假网络。审计 §2.5 的埋错试验说明，真实执行也未必能抓到所有业务错误。
- **目标**：无手机、无私有发布配置即可本地运行；只有注册的各段都成功才有一行最终 PASS。每次给出两组测试本次执行的证据。
- **做法**：
  1. 增加可执行的 `scripts/check.sh`，定位脚本所在仓库，与调用者当前目录无关。增加 `run_step 名称 命令 参数…`，输出开始、用时、退出码；失败保留子命令原输出及报告位置，打印原样可重跑的非敏感命令，立即返回同一非零码。禁止全局命令回显，禁止调用发布入口或读取签名口令。
  2. 顺序：脚本编排自测（见下一步）→ `scripts/verify_ui.sh` → 发版离线自测（APK、配置、URL、版本号、注入、GitHub 沙箱；以后依脚本增删同步登记）→ 一次调用 `./gradlew --no-daemon --console=plain :sharednew:testAndroidHostTest --rerun :app:testDebugUnitTest --rerun :app:compileDebugAndroidTestKotlin :app:assembleDebug` → B3 接入两模块 Lint。明确列出各名称，新增自测用目录枚举对账；勿用所有自测通配重复运行守卫或递归调用自己。B0 的 PASS 摘要列出已运行的阶段；B3 以前不声称 Lint 通过。
  3. 两个测试任务各带任务选项 `--rerun`，其他任务仍可增量。单独关 build-cache 仍可能 UP-TO-DATE；全局 `--rerun-tasks` 连依赖也重做，留给定位缓存问题。落地先查 `./gradlew help --task :sharednew:testAndroidHostTest` 和 app 对应任务，连续运行两次，核对两条任务行均无 FROM-CACHE、UP-TO-DATE、SKIPPED、NO-SOURCE，XML 均有非空测试集。若该插件不支持单任务复跑，先用全局复跑保真，记录增加用时。测试数从本次 XML testsuite 汇总，不从历史日志摘取。
  4. 新增 `scripts/check_test.sh`，在临时目录放入口副本、假 gradlew 和各同名子脚本，逐段记录参数；入口调用的编排自测在夹具里用成功桩，避免递归。覆盖顺序、两次 --rerun、某步退出 17 时后续未调用、该步名可见、无最终 PASS、缺脚本不能跳过、从其它目录调用。另验 B3 失败报告路径。真实运行必须从仓库内定位子程序，测试注入仅经临时目录副本。
  5. AGENTS.md:28 改成「交付前从仓库根运行 `scripts/check.sh`，确认末行 `check: PASS`；涉及设备的改动另按 SMOKE_TESTS.md 记录真机结果。」主审依赖已缓存的冷跑分项与热态见第 10 节；六个离线自测可直接纳入（110 场景、949 断言）。增加参数位置反例：仅在末任务后给一次 --rerun，两个测试仍可能静默跳过，编排自测必须报错。
- **涉及文件**：上述两个新脚本、AGENTS.md；B3 在同入口加 Lint。
- **验收标准**：
  - 命令：`bash scripts/check_test.sh && scripts/check.sh` → 两者退出 0，末行 check: PASS，日志含两组本次测试及数量。
  - 反向验收：让夹具的 app 测试阶段返回 17 → check_test 中的失败传播断言通过；改入口吞掉 17 → 编排自测失败。
  - 不变项：G；不需要发布、不更改版本、不依赖手机。
- **回退**：先还原入口引用，再 revert 对应脚本提交。
- **对用户可见功能的影响**：无。
- **规模与风险**：M。把依赖任务的缓存命中误算为测试跳过会误报，只检查指定任务的完整路径与状态。
- **前置**：无。

#### F-E02 把四类工作规则写成可执行条文【M1、M2、M4】优先级：高

- **大白话**：新会话应能解释为什么改这里，修两轮还失败时应带着证据停下来。
- **现状与证据**：【事实】AGENTS.md:8–12 已有待办纪律；审计报告:625–641 核实缺开工声明、复现、熔断和决策日志。
- **目标**：一次修复可找回问题、假设、验证、回退点；所有者只需判断实际体验及授权范围。
- **做法**：
  1. 直接加四条，先不搬动原规约：
     - **任务前声明**。「读 todo 和 ARCHITECTURE；用一段话写清目标现象、归属模块、跨界调用、选此位置的原因、拟改文件与验收。小改一句即可。扩大范围先说明；业务选择、敏感数据、发布及不可逆动作等所有者确认。」
     - **修 bug**。「先用测试、真实样本或复现脚本得到红灯；设备专属问题记录机型、版本、触发操作和预期。复现不了先收脱敏证据。列出两三个能区分的原因和各自反证，用证据选根因；一次只改一个因果点。保存红转绿回归，确认相邻调用、整套检查与受影响真机路径。」
     - **熔断**。「相同验收连续两轮仍失败，停手，记录现象、两次改动、期望、实际、排除的假设和可回退提交。重新检验共同前提；无法区分时由独立会话复审证据，写出下一次能证伪的实验再恢复。」重试同一个命令两次不等于两轮修复。
     - **检查与决定**。「不得以删断言、跳测试、放宽守卫、改所有者期望样例取得通过。确需改约束，先记录动机、替代、影响及所有者结论，再改规则与反例。边界/数据流同步 ARCHITECTURE，核心路径同步 SMOKE_TESTS，重大决定向 DECISIONS 追加；完成项同提交移出 todo。」既有 UI 与动效基线只降的铁律继续执行。
  2. 每一批结束用一个新会话按提交差异独立对账；提供原验收条件和观察结果，先读提交再看实现者判断。复审着重问「哪个前提可能错、哪个测试在明显错误时仍会绿」。没有第二会话时标未复审，勿伪造签核。
- **涉及文件**：AGENTS.md、docs/todo.md、下项三份根文档。
- **验收标准**：
  - 命令：`rg -n '任务前声明|修 bug|熔断|检查与决定' AGENTS.md` → 四条均可定位。
  - 反向验收：用「两次改延迟都仍然失败」的纸面任务交给新会话；若继续第三次调整延迟而没有证伪实验，按四条人工验收判失败。
  - 不变项：G；既有工作授权不扩大。
- **回退**：revert 增补条文的提交。
- **对用户可见功能的影响**：无。
- **规模与风险**：S。避免所有小改都等批准，按业务与不可逆边界触发。
- **前置**：与 F-E03 同批，引用的文件须存在。

#### F-E03 建立架构、决定、冒烟三份短文档【M1、M3】优先级：高

- **大白话**：换人接手时要能找到「从哪里进、为什么这样定、用什么场景验」。
- **现状与证据**：【事实】审计报告:739–787 载模块关系；AGENTS.md:35–40 有完整退出约束，UI 计划:9–87 有已定选项，其余重大决定散在规约中。
- **目标**：三个问题各有一个可维护的入口；实现状态、已决定行为、未来设想可以辨别。
- **做法**：
  1. 新建根 ARCHITECTURE.md。第一节列 app 装配、Android 服务/系统接口、sharednew 业务与共享 UI、Room 设备存储、内存日志、heif JNI 与原生库、debug 注入。第二节画依赖 `app → sharednew → heif`（最后一条是 Android 解码接线）；界面读状态、发意图，服务协调器裁决，接口隔开业务和平台；sharednew 不引用 app。单列现有 S6 三处偏离，链接审计与后续 B6，勿把目标写成已完成。第三节用位置源→会话→BLE、相机 Wi-Fi→连接所有者→浏览/下载→本地存储两条路径说明资源所有权。关键接缝举 LocationSource、CameraBleTransport、CameraImageStore、AppExitGate 的 owner/epoch 与 DebugOverrides。第四节指向 docs/wifi-architecture.md、docs/design/ble-connection/README.md、docs/debug-virtual-camera.md、docs/design/motion/README.md、计划 §0。避免写函数行数、每个超时、每一个界面组件。
  2. 新建根 DECISIONS.md，只追加。结构为「编号｜记录日期｜决定日期或既有来源｜背景｜决定｜依据与代价｜放弃方案｜验证入口｜取代哪条」。没有同期记录就写“原决定日期/动机未见记录”，不要代替所有者编理由；改变决定另起编号引用旧编号。初始为回填记录，建议以下各占一条：

     |决定|已知依据、取舍与可观察结果|
     |---|---|
     |个人定制、无商店分发|AGENTS.md:4–6；README 只给现行发布渠道，不维护商店素材。|
     |数据本地处理，取消上报|AGENTS.md:6、privacy.md:12–35；排障靠本机日志，无法从远端收集崩溃。|
     |不支持预测性返回|AGENTS.md:39；业务离页只在返回完成触发，取消无副作用。|
     |BLE/GPS 与 Wi-Fi 退出语义不同|AGENTS.md:35–38；后台有连接需求的 BLE 继续；已接收的下载最多保留 30 分钟；划卡/根页 Back 立即取消 Wi-Fi。保持用户主动断开的持久意图及退休快照反例。|
     |release 仅 arm64，debug 增加 x86_64|AGENTS.md:31、计划 §0.3；真机发布体积及模拟器原生调试各有验证。|
     |双源有序发布、所有者批准|AGENTS.md:22–26；主仓库先成功才公开，次级失败可单独补发；公开前检查全部可达对象。|
     |窗口根持有背景与场景，前景飞行独立于背景降档|计划 §0.2、§0.4；待飞窗口默认 200 ms，有回退；记录采集、取消与回退原因。|

  3. 新建根 SMOKE_TESTS.md，条目与测试子任务共用一个维护者和编号。此处只定表头：「编号、业务承诺、前置/机型/系统/相机、操作、可观察结果、是否可用虚拟设备、失败证据位置」。5–10 条核心路径由测试子任务填。条目变更与核心功能同提交，有相机才可断言的结果标“待真机”；每轮记录提交号、构建类型、设备、逐条通过/失败/受阻与原因。运行记录放本机，脱敏结论按需写 todo，清单不积累流水账。
- **涉及文件**：三份根文档、AGENTS.md 的入口指针。
- **验收标准**：
  - 命令：`test -s ARCHITECTURE.md && test -s DECISIONS.md && test -s SMOKE_TESTS.md` → 0；独立会话沿链接说出“后台下载与根页 Back 差别”，能定位对应真机步骤。
  - 反向验收：将根页 Back 误写为保留下载 → 与 AGENTS.md:38 的逐条对账失败；改回再核。
  - 不变项：G；所有者决定有来源。
- **回退**：分别 revert 文档及引用的提交；后续决定只追加纠正，不删历史。
- **对用户可见功能的影响**：无。
- **规模与风险**：M。防止把拟议的模块拆分或虚拟流程写成真实设备证据。
- **前置**：B0；冒烟实际条目由测试子任务负责。

#### F-E04 清掉 25 个 Lint 错误并接入【T4、E1】优先级：高

- **大白话**：权限声明、界面状态刷新和测试焦点有三种不同问题，统一关掉警告会把真实错误也藏起来。
- **现状与证据**：【事实】审计报告:287–299 给出 app 10 错/40 警告、sharednew 15 错/15 警告/1 提示。此处用审计时留存的 lintAnalyze 局部 XML 与当前源码逐点对应；局部 XML 也列出等待应用清单合并裁决的候选项，同一行可能有两种检查，不能把局部记录行数当最终错误数。
- **目标**：两个模块各 0 错误，55 条警告有去向；撤权时本地句柄、业务状态、所有者代际与通知保持一致。
- **做法**：
  1. 先在实施副本执行 `./gradlew --continue :app:lintDebug :sharednew:lint`，保留最终 XML/HTML，按模块、规则、文件、行号对账。下面九处 app 蓝牙报错集中在**清理**路径。AP/service/transport/AndroidBleTransport.kt:383–392 的 closeGatt 尝试 disconnect 并在 finally 中 close，已处理调用失败。撤权就直接 return 会使内存句柄继续占用，尤其 presence 退休会被错误当成仍有连接。按下表拆小提交：

     |位置、数目|判断及改法|
     |---|---|
     |AP/AppServices.kt:154（1）|取消连接要调用 retireConnectingHandle。回调没有可持久保证的授权前置条件，不能只给装配函数贴注解。核对底层按当前世代退休并在 closeGatt 处理撤权后，将“尽力关闭并始终清理本地记录”的契约放在传输实现；对于确实无调用方授权要求的清理方法，同步去掉接口、实现上过强的 RequiresPermission，仅在实际系统调用周围捕获 SecurityException 并写明竞态。|
     |AP/service/LocationSenderService.kt:109、126（2）|分别为主动断开及 presence 退休。沿用同一清理契约，不在权限丢失时跳过 closeLink、linkRetired；只有退休返回成功才更新对应世代，保留其他设备的需求。测试撤权与新旧 handle 交错。|
     |debug 的 VirtualCameraController.kt:124、146（2）|remove/disconnect 已找到控制器管理的虚拟相机、持有锁，虚拟分支仅改 registry。无真实蓝牙权限前置；优先受益于清理契约修正。若保留共用接口注解，把纯虚拟动作提至只接受已登记虚拟地址的方法，自测非保留地址永不进入虚拟分支。|
     |debug 的 VirtualCameraTransport.kt:77、85、115、128（4）|四项是 disconnectAll、disconnectDevice、retireParkedHandle、retireConnectingHandle。前者直接访问真实 delegate，后三者按地址分流；不能以“debug”理由整体抑制。真实 delegate 的契约必须保证撤权也退休，虚拟路径则即时清理。逐条核对 AndroidBleTransport 的所有实现；若某项确实以授权才能操作硬件，将 @RequiresPermission 限定在硬件 helper，最近的系统边界检查并处理随后撤权，返回能区分失败与本地退休的结果。|

     拆分顺序：先加断开/退休的撤权回归；在接口和真实实现同次调整四个清理契约；再处理 debug 委派残余。保留正常连接、发现、配对所需的门禁。对于必须授权的操作，即使入口 checkSelfPermission 成功，系统调用仍要处理 SecurityException；仅能证明调用处前置条件却不被 Lint 理解时才在该表达式局部 SuppressLint 并注明检查位置与失效处理。不要把处理 IOException 等同于处理撤权。
  2. sharednew 六项是 AM/remote/wifi/AndroidWifiRemote.kt:124（allNetworks）、125（capabilities）、132/146/159（linkProperties 三处）、157（注册 callback）。全都依赖安装时普通权限 ACCESS_NETWORK_STATE，app/src/main/AndroidManifest.xml:10 已有，sharednew/src/androidMain/AndroidManifest.xml:2 是空清单。属于最终应用已满足、库自身未声明的契约。把 uses-permission 加在库清单，由 Manifest Merger 合并，允许 app 保留原声明，核对合并后仍只有一项。无需运行时弹窗，勿连带抑制附近真正需要动态授权的操作。
  3. AP/ui/device/AndroidDeviceDetailScreen.kt:97–101 与 CM/ui/device/DeviceDetailScreen.kt:110–115 均订阅会话流，又以 sessions.value 读取首值。要保首帧不闪断开态，先以 StateFlow 的无 initial 参数 collectAsState() 得到可观察 map，再按当前规范化设备地址取会话；若担心无关设备更新使整个页面重组，在 remember(viewModel, id) 的 derivedStateOf 内选取 map 中这一项（读取 State 对象的 value，不在外层解包）。切换相机、已有 ready 会话、删除当前会话各测一次；事件回调需要点击瞬间状态的读取保留，不盲改页内所有 .value。
  4. AM/ui/device/DeviceInfoReadTime.android.kt:13 同时读 configuration.locales 与非观察型系统默认。改读 Compose 的 androidx.compose.ui.text.intl.Locale.current，以 toLanguageTag 转成 java.util.Locale.forLanguageTag；保留系统 12/24 小时选择、已有日期骨架。测试同一时刻切换应用语言后月份显示随之变化。
  5. 七处测试全部是把刚构造的 FocusRequester() 传给 ViewerBody。ViewerDetailsDrawerComposeTest.kt:391、589、659；ViewerDownloadSlotComposeTest.kt:152；ViewerZoomComposeTest.kt:82、120；WifiFormatChooserComposeTest.kt:76。每个内容所有者用 remember { FocusRequester() }；测试需从外面操作焦点时，在 setContent 外建一个属于该测试的实例。不要共享到全测试类或删去还焦断言。重组后开关抽屉、焦点回到原按钮；不要为压警告修改生产抽屉订阅层级。
  6. 逐组修至两模块为零再接 `./gradlew --no-daemon --continue :app:lintDebug :sharednew:lint` 入 check.sh，明确 abortOnError=true（在两个模块各自 Android DSL 生效位置）；不用 baseline，不设 warningsAsErrors。55 条按 ID、模块、频数、实际风险和处理依据记一次脱敏摘要。权限/生命周期/资源泄漏先复核；版本提醒归 F-E05，废弃 API 对照 minSdk 与替代 API 再改，1 条提示单列。新警告评审时对比 ID、位置，旧警告减少不能抵销新增高风险项。接受误报须最小范围、有理由和移除条件，绝不禁用整个规则。报告路径随 AGP 输出，从 Gradle 日志取得，避免传错 release 或 vital 报告。
- **涉及文件**：上表代码、两个 Android 清单、四份测试、模块构建文件与 check.sh。
- **验收标准**：
  - 命令：`./gradlew --continue :app:lintDebug :sharednew:lint && scripts/check.sh` → 两报告 0 errors，摘要列警告、提示；全程退出 0。
  - 反向验收：把库的普通权限声明去掉或把一个 FocusRequester 改回内联构造 → 对应模块 Lint 非零，统一入口不报 PASS。
  - 不变项：G，退出、主动断开及连接需求裁决不变。
  - 真机验收：双设备或真实+虚拟交替，连接中撤权、回来重试，重复取消旧连接，另一设备状态正常，无假连接；设置中英文切换后设备页时间立即刷新；抽屉关闭能回到原按钮。系统撤权若杀进程，分别记录重新启动结果与可控 fake 中途撤权结果。
- **回退**：按权限、状态、语言、测试夹具、门禁分别 revert；回退门禁要记录原因并保持可单跑。
- **对用户可见功能的影响**：有，主要是设备状态首帧、时间语言与撤权清理。
- **规模与风险**：L。错误数来自审计时的最终报告，安装权限清单不会证明运行时蓝牙权限成立；对于真实句柄必须验证实际清理。
- **前置**：F-E01；与 B2 的传输测试共用夹具。

#### F-E05 盘点实际依赖，单独验证照片解码库【E2、E8】优先级：中

- **大白话**：目录里写了哪些库、手机里装了哪个版本、这个版本有没有已知问题，是三个问题。工具能跑完却没识别出依赖时，结果没有参考价值。
- **现状与证据**：【事实】审计报告:501–513 记载 48 个目录坐标和额外硬编码坐标，未做漏洞扫描；两个 gitlink 固定在 libheif f81f28ac、libde265 ba62bf4c。版本提示只是当时工具数据，不能拿来认定存在漏洞。正式包会读相机提供的图像，优先确认实际进入发布运行时的解析库。
- **目标**：有一次可重复的组件与版本盘点、扫描覆盖/未覆盖项和本机处置记录；更新原生库能定位到单一指针变更及真机结果。
- **做法**：
  1. 建议选核验发行校验值的 OSV-Scanner v2 独立二进制，由本机按依赖变动或发版准备时运行。它不改变 app 构建链，可读取 Gradle 锁文件或含 Maven 包标识的 SBOM。离线模式要先准备库，且不支持按提交号匹配；记录数据库日期。[支持的输入](https://google.github.io/osv-scanner/supported-languages-and-lockfiles/)；[离线限制](https://google.github.io/osv-scanner/usage/offline-mode/)
  2. OWASP Dependency-Check 的 Gradle 插件可直接分析选定配置产物，适合确需另一数据源时交叉核实；代价是要跟进 Gradle 兼容、NVD 数据库更新、下载限速与误匹配。本项目没有 CI 代管这些成本。Dependabot 镜像告警配置较轻，但镜像的分支、标签、依赖图与本机 main 不一定同步，Gradle 完整传递图还涉及依赖提交。不为开通知而上传私有仓库依赖图或开启 Actions。[插件配置](https://jeremylong.github.io/DependencyCheck/dependency-check-gradle/configuration.html)；[GitHub 支持范围](https://docs.github.com/en/code-security/reference/supply-chain-security/supported-ecosystems-and-repositories)
  3. **首轮本机试跑**。主审未在 PATH 找到 OSV-Scanner 或 Trivy。先核验工具版本与离线库日期；工具或数据库缺失记未扫描，获准联网后才能下载数据库。建一次性副本，在副本的 Gradle init 文件中给 app 启用 dependencyLocking 的 lockAllConfigurations()，仅解析 releaseRuntimeClasspath；不会改变正式项目的解析策略。下面示例假设已按官方安装说明校验并安装 v2；许可允许下载公开数据库。所有输出留临时目录。若 AGP 的变体名改变，先用 `:app:resolvableConfigurations` 查正式运行时名称。单独对 debug/test/构建插件扩展盘点并标注作用域；首轮结论只覆盖成功解析并识别的部分。[安装](https://google.github.io/osv-scanner/installation/)；[扫描用法](https://google.github.io/osv-scanner/usage/)

     ```bash
     # 在具有同一提交与完整子模块的一次性副本根执行
     scan_dir=$(mktemp -d)
     cat > "$scan_dir/locks.gradle" <<'GRADLE'
     allprojects {
         if (path == ':app') {
             dependencyLocking { lockAllConfigurations() }
         }
     }
     GRADLE
     ./gradlew -I "$scan_dir/locks.gradle" :app:dependencies \
       --configuration releaseRuntimeClasspath --write-locks > "$scan_dir/release-tree.txt"
     test -s app/gradle.lockfile
     osv-scanner --version
     osv-scanner scan source --offline \
       --all-packages --format json -L app/gradle.lockfile > "$scan_dir/osv.json"
     git submodule status --recursive
     ```

     分步看退出状态：依赖树出现 FAILED、空锁文件、数据库不可用、解析器无法识别、输出组件数为零均为「扫描未完成」。按锁里的 Maven 坐标及版本抽查 Room、Material3、一个仅传递引入的库，并查 BOM 或项目模块如何处理；比较扫描结果与锁中全部可发布外部组件，记未映射列表与处理依据。零发现也必须有组件清单。若锁格式不获该二进制支持，从 Gradle ResolutionResult 输出相同版本的 CycloneDX Maven purl SBOM 再扫描，先确认样本坐标再信结果。发现漏洞的非零退出与工具错误分别记录。只留日期、提交、工具与库版本、组件数量、受影响范围、公告、是否随包、修复版本/复查条件的脱敏摘要。不要把依赖树中的本机绝对路径入库。
  4. 原生库单独核对公开上游 tag、公告、补丁涉及的解码器及当前构建选项，再判断两个提交是否在修复范围；快照不能用模糊的 git describe 当作正式版本。【推测】两个库可以逐个升级；先核对兼容范围，如必须同时更新，在一次提交内解释依赖关系。记录旧新 SHA、公开上游依据、CMake 配置变动、ABI 和本地夹具结论；更新 gitlink 而非复制源码。未获确认不推送、不打 tag。已知高风险问题进入当前 todo；有条件未受影响的记具体条件和下一次复核日期。工具扫描不到 C++ 提交时单列人工审阅，不能计入已扫描组件。
  5. 真机前后用同一批照片：HEIF 有入库的 DSC04119.HIF，ARW 用获准本地样本；分别验证缩略图、进入预览、全图尺寸/方向/颜色、可用的嵌入预览和所选格式的下载；原件传输比较字节散列，解码结果与升级前参考图/尺寸对照（JPEG 转码不要求比特一致）。损坏或没有可用预览的文件应按既有回退，不崩溃、不阻断下张。arm64 实物为签收依据，x86_64 调试包只补 ABI/启动覆盖。记录真实走 JNI、系统解码或嵌入 JPEG 的路径，否则 ARW 能显示并不能证明 libheif 被调用。
- **涉及文件**：.gitmodules、heif 两个 gitlink、其 CMake 清单、sharednew/src/cameraImageTest、建议 docs/dependency-review.md（覆盖面、操作和更新条件，不写实时漏洞榜）。
- **验收标准**：
  - 命令：上述试跑及 `git diff --submodule=log && scripts/check.sh` → 列出解析与未覆盖范围、两个可追溯 SHA，验证 G。变动时另做本地 release 构建、使用既有 APK ABI 断言，不发布。
  - 反向验收：用无依赖空目录代替锁文件或移走离线数据库后禁下载 → 首轮验收不接受绿色；替换图片为损坏副本 → 解码错误有边界、下一张正常。
  - 不变项：G；公开镜像设置不因本地试跑改变。
  - 真机验收：按步骤 5 留 arm64、相机型号、样本种类和前后对照；缺 ARW 或兼容机器则原生升级未签收。
- **回退**：每次 gitlink 更新独立 revert，随后 `git submodule update --init --recursive` 恢复相配工作树，再跑同组图。
- **对用户可见功能的影响**：盘点无；升级有，照片解码兼容性必须验。
- **规模与风险**：首轮 M，原生升级 L；未知漏洞、未收录坐标、扫描库日期均限制结论。
- **前置**：设备和样本用于升级签收；本地盘点可先做。

#### F-E06 公开前指纹扫描兼顾误报与漏报【E6】优先级：高

- **大白话**：公开一个标签会把旧提交一起带出去；既要挡住不该公开的字，又要让读者能引用源码。
- **现状与证据**：【事实】`scripts/release_fingerprint_scan.py` 第 12–22、105–140、195–199、221–226 行；精确指纹先检查所有对象正文和树路径，通用规则另有不可变历史例外。现有源码位置判断同时用于早期对象扫描及按路径判定；仅检查后缀和紧邻的协议标记。审计时默认指纹文件缺失，扫描退化为通用模式。
- **目标**：明确无歧义的源码引用通过，同样字符出现在地址、普通文本、提交元数据或配置指纹中仍拦；公开步骤可确认本机名单已加载。
- **做法**：
  1. 最小新增语法限定在 Markdown blob 的独立源码引用：反引号内的**仓库相对路径**，以明确的 `./` 起始，或已验证的仓库目录和斜线起始，紧跟正整数行号，尾部闭合，不含 scheme、双斜线、查询、用户信息、父目录或绝对路径。要求路径能在该版本树中解析到受跟踪的普通文件；候选扩展名为本次需要的明确集合（kts、toml、txt、py、sh、cpp、cmake）。根文件写显式点斜线。裸「主机:数字」与「文件:行号」在字节上可以完全一样，任何仅凭新后缀放行裸文本的规则都会放过真实地址；含糊场合继续写“文件 第 N 行”。可优先只支持 `./` 一种写法，减少变更。如果树验证引入较大复杂度，先用明确路径的有限清单（完整路径，仓库内证明文件存在）替代全树索引，不泛化到任意后缀，新增条目要附测试。
  2. 不向当前跨对象调用的 source_location_reference 后缀表直接加扩展。保留旧历史兼容，对新增语法在匹配时取**原始字节与偏移**判断上下文，携带每次出现的上下文进入 blob 全路径检查；同一值的一次 Markdown 引用不能抵消另一处 URL 或普通文本。若同一 blob 在源码、文档两处复用，两处都要合法。文件树名、commit/tag 信息仍走正常检查。旧后缀裸匹配本身无法区分地址，另用专门回归评估收紧影响，不能承诺原算法可识别所有主机。配置精确命中从来不走豁免，不动历史白名单，不减扫描根与全部可达对象。若历史新增误报，逐对象查阅，优先写无歧义文档，禁止整目录豁免。
  3. 补本机说明：忽略规则在 .gitignore:10。以 `umask 077` 在本机创建 scripts/release.fingerprints（格式参考同目录 .example；已有文件不得覆盖），或用环境变量 ALPHAGPS_FINGERPRINTS_FILE 指向普通文件。UTF-8/LF，一行一个 FINGERPRINT=精确文本；可空行、以 # 开头注释；不加引号、不留首尾空白、大小写不重复，不接受控制符、反斜杠、反引号、引号、美元号。由所有者本机填私有主机/端口组合、裸主机名、私有仓库路径/产品名、账号邮箱及其他禁止标识，勿在命令行、日志、示例或自测里写实值。用 `git check-ignore scripts/release.fingerprints` 和 `python3 scripts/release_fingerprint_scan.py "$(git rev-parse HEAD)"` 验证显示「通用模式 + 本机配置指纹」；命中只报类型和对象 ID。通用模式成功不能验收为指纹齐全。建议在实际公开入口显式要求已加载非空配置，测试用临时名单；离线一般检查不必读真名单。全历史试扫只读，不会发布。
  4. 增加高确定性的私钥头和有固定供应方前缀、字符集、长度的 token 模式。规则先在全可达历史本地试扫，误命中按具体对象处理；夹具通过拼接构造合成字段，日志不展示值。不建立「任意 password=…」或高熵即拒绝的规则：构建配置引用密码环境变量本来就合法，随机二进制也会命中。已知敏感精确文本仍由本地名单负责，不建议把在用密码抄进名单。
  5. 新增 `scripts/release_fingerprint_scan_test.sh`，在 mktemp 的 Git 仓库内构造干净树、祖先有命中但 HEAD 已删、附注 tag 消息命中、文件名命中、共享 blob 多路径、浅克隆/无配置与显式坏配置。对新后缀及大小写各取正例（真实相对路径带行号）；反例覆盖同名裸地址、带协议/用户信息/协议相对 URL、IPv4、IPv6、文件不存在、未闭合代码引用、同一行同时含合法引用与敏感地址，以及精确名单恰好命中合法路径。生成合成域时避开已有 example/invalid 域豁免，由片段拼接；额外断言输出不含合成值。一例只改一个条件。先单跑，再纳入 F-E01 的发版自测及 release_github_test 的“失败时不推送”场景。
- **涉及文件**：上述扫描器、专用测试、脚本例子说明、发布入口及沙箱自测、check.sh。
- **验收标准**：
  - 命令：`bash scripts/release_fingerprint_scan_test.sh && bash scripts/release_github_test.sh && scripts/check.sh` → 0；真实本机只读扫描另验覆盖提示与退出码。
  - 反向验收：临时将新后缀改为无条件豁免或跳过精确名单 → 专用负例必失败；祖先命中而当前文件干净仍拒绝。
  - 不变项：G；主仓库成功后次级发布失败的退出码 40、推送目的地验证、所有可达对象及日志脱敏都保留。
- **回退**：规则及配套测试按小提交回退，公开前旧门禁仍生效；本机名单不在 Git 回退范围。
- **对用户可见功能的影响**：无。
- **规模与风险**：M–L。不能用当前工作树判断历史 blob 中的所有引用；采用有限清单时明确只覆盖那组固定引用。
- **前置**：F-E01；填真指纹由持有本机资料的人完成。

#### F-E07 README 能指导从新环境构建【E3】优先级：中

- **大白话**：同一条编译命令，在装过工具的电脑能跑，新电脑可能连平台包都找不到。
- **现状与证据**：【事实】README.md:54–61；`app/build.gradle.kts` 第 18–27、47–52、104–107 行；`heif/build.gradle.kts` 第 7–8、36–38 行；gradle/gradle-daemon-jvm.properties:12–13。app 用 API 37 的 minor 1，heif 指向基础 37；最低运行系统是 API 31。Java 源码目标 17 与 Gradle daemon 的 JetBrains JDK 21 有别。
- **目标**：新读者能分清需安装的工具、私有发版凭据与普通 debug 构建的区别，知道结果放哪里。
- **做法**：
  1. 在 README 构建代码块前列 Git、可执行 wrapper 的 shell、JetBrains JDK 21 或可下载对应 toolchain 的网络环境、Android SDK command-line tools/platform-tools、平台 37 与 37.1、兼容 Build Tools、NDK 29.0.14206865、CMake 3.22.1；确切平台包名由 `sdkmanager --list` 核对（本机目录形态为 android-37.0 / android-37.1）。用 SDK Manager 勾选精确版本并接受许可；未显式钉住的 Build Tools 不编造版本。设置 ANDROID_HOME 或未入库 local.properties 内的 sdk.dir，填写读者自己的 SDK 目录，不写机器绝对路径，不暗示 Java Properties 会展开 shell 变量。
  2. 给出 `git submodule update --init --recursive`、`git submodule status --recursive`、`./gradlew --version`、`./gradlew :app:assembleDebug`，用 `find app/build/outputs/apk/debug -name '*.apk'` 定位结果；说明第一次需联网获取公开组件，debug 不需发布签名。另链接 check.sh、真机验证、私有签名说明。不要把已缓存成功当作从零安装成功。
- **涉及文件**：README.md 构建段。
- **验收标准**：
  - 命令：新 SDK 与独立 GRADLE_USER_HOME 下依上段从头执行 → 子模块无前置减号/加号、构建成功、可找到 debug APK。
  - 反向验收：在临时检出不初始化原生子模块 → 冷构建或前置子模块检查失败，按 README 补齐后成功。
  - 不变项：G；公开说明不含私有路径。
- **回退**：revert README 提交。
- **对用户可见功能的影响**：无。
- **规模与风险**：S，冷机验收另计下载时间；代理和 SDK 许可可能阻断，记录实际错误。
- **前置**：干净环境才能签收冷构建，本方案未测。

#### F-E08 消除 versionName 占位和临时源码改写【E4】优先级：低

- **大白话**：按 README 构建出来的版本显示落后很多，正式构建还要在打包期间改源码再还原。
- **现状与证据**：【事实】`app/build.gradle.kts` 第 52 行是 0.3.2，gradle.properties:27 的 versionCode 为 45；`scripts/release_build.sh` 第 126–128、694–716、749–755、778–784 行，正式 manifest 期望 v 加三段版本。注入助手第 27–81 行负责残留备份、复制校验、失败还原。
- **目标**：普通本地构建可辨识版本；正式版本与请求、标签、APK 三方一致；旧归档可以补发。
- **做法**：
  1. 方案 A 最小：每次 bump 时更新 Kotlin 占位，保持注入脚本与失败还原测试原样；每次仍有两处版本来源。方案 B 推荐：根 gradle.properties 加 alphagps.versionName=X.Y.Z，构建 DSL 读取并生成已有的带 v manifest 形式；准备新发行时同提交更新 versionCode 和 name。预先在副本加失败用例，约束缺键、重键、非法值、CLI 与待发版本不符。复用当前三段格式校验；versionCode 的唯一位置及历史单调性不改。
  2. 在同一可用提交切换消费者：普通构建用属性，release_build 构建前核对当前提交属性与 CLI；移除注入调用、退出还原 trap、备份依赖以及无用助手/自测，将覆盖迁移到 `release_version_name_test.sh`。临时改写从此不存在，测试重点变成普通构建、故障时不动源码、APK 版本断言及历史兼容。若发现旧 .release-bak，提示人工核对而不删除。--publish-only / --publish-github-only 以目标 tag 和归档 APK 证据为准，旧 tag 没该字段仍走原逻辑，不用当前 main 的 versionName 拦截历史补发。同步更新 fake 仓库、check.sh 的自测名单、帮助和 AGENTS 描述。
  3. 方案 C 可保留仓库默认名，构建时通过 -P 提供正式显示名，避免改写源码；缺点是本地默认值仍需维护，且 CLI 可覆盖。除非需要独立开发包命名，推荐 B。
- **涉及文件**：gradle.properties、app 构建文件、release_build 与 release_version_inject 助手及其自测、release_lib、编排测试。
- **验收标准**：
  - 命令：`bash scripts/release_version_name_test.sh && bash scripts/release_version_code_test.sh && scripts/check.sh` → 0；沙箱核对旧 tag、新 tag、错误参数与失败后的源码字节。用 SDK 工具读取普通 APK 的 versionName，与属性约定一致。
  - 反向验收：夹具属性值与请求差一个补丁版本 → 构建/归档/tag 前非零，不能创建产物；篡改 APK manifest → 原产物断言仍失败。
  - 不变项：G；正式命名、证书、ABI、versionCode 递增与已有 tag 不变。
  - 真机验收：安装同一次 debug 构建，在系统应用信息核对显示版本。
- **回退**：revert 整个消费者切换提交，恢复旧助手及其自测，不操作既有发版历史。
- **对用户可见功能的影响**：有，普通构建显示正确版本。
- **规模与风险**：M。仅文案修订可在 B4，脚本改动必须通过全部发布自测。
- **前置**：F-E01、显示名称决定。

#### F-E09 清理构建注释及依赖写法【E7、E8】优先级：低

- **大白话**：旧注释会让人照着已经退出的分发流程改包，版本重复容易只改到其中一处。
- **现状与证据**：【事实】审计报告:569–593；根 `build.gradle.kts` 第 10–11 行、`gradle/libs.versions.toml` 第 16、24、67、80 行。目录里一个坐标自带单一版本不等于版本值已重复，逐个查所有消费者。
- **目标**：注释解释当前构建结果，同一依赖版本有唯一来源，发布依赖图可核对。
- **做法**：
  1. 只改注释的一次提交：app 构建第 25–26、63、98–99 行改为 NDK 与 heif 对齐、无签名数据可编 unsigned、说明保留对应产物选项的实际效果；heif CMakeLists 第 7 行写可复现构建目的。sharednew 构建第 23、76 行写仅 en/zh-rCN 的资源策略；settings 构建第 29–30 行删掉停用 camerasim 的失效指针。AP/service/TimberLogger.kt:8 只说明本机日志桥。
  2. compileSdk 一侧使用 37.1、一侧基础 37，统一写法之前先确认是否有意利用不同 minor API。保留行为；确需同目标时独立改动、比较两个模块合并 manifest 并编两个 ABI。根工程名及 Kotlin 包路径保留。发版构建第 131–133 行回退到私有 JDK 布局，改为尊重已设置 JAVA_HOME 或可用 toolchain，缺条件提示 README；不默默选择任意不兼容的 java。APK 元数据读取重复在 release_build 第 139–149 行、release_assert_apk 第 29–41、67–80 行：抽到 release_lib 的共用查找与读取函数，保留各自查找次序、错误码、无效/多值拒绝，先由沙箱的不同 aapt 输出锁住行为，再逐个替换调用。
  3. 目录化 KSP 插件和 Room 插件（Room 与 runtime 同 version.ref）；sqlite-bundled-jvm 与 sqlite 共版本但保留 JVM artifact；搜索 Timber、coroutines-test 和其它 Kotlin 版本的实际重复值，把硬编码引用改为目录 alias，同一升级周期才共享版本。优先只做不升级的整理，对照 releaseRuntimeClasspath 组件版本完全一致。
  4. 单独把 app 构建第 143 行 ui-tooling-preview 改为 debugImplementation；核对 debug 的 @Preview 能编，release 直接边消失；如仍由其他组件传递引入，如实记录来源。XML material 是主题父类的依赖，保留；日志桥两端仍有生产调用，保留。权限库先做兼容盘点，不凭上游提交频率判废弃。
  5. Material3 multiplatform 从 alpha 更新到经解析、兼容现行 Kotlin/Compose/Haze 的稳定版，另开提交；审计的提示版本只作为候选。先做 F-E05 盘点，比较传递依赖，运行 UI 基准图、亮暗主题、抽屉焦点、玻璃卡取样、照片页与系统移除动画的回归。若需一并跨大版本升级，另列依赖批次和兼容原因，不顺手重做 UI。
- **涉及文件**：根/app/sharednew/heif/settings 构建脚本、CMakeLists、目录、TimberLogger、release_lib 与其消费者。
- **验收标准**：
  - 命令：`./gradlew :app:dependencyInsight --configuration releaseRuntimeClasspath --dependency ui-tooling-preview` → 能解释全部残余路径；`./gradlew :app:assembleRelease && scripts/check.sh` → 成功、离线发版自测全过。正式发布照原签名与 APK 门禁另行确认。
  - 反向验收：把测试夹具里的 aapt 输出改成缺 versionCode → 元数据自测拒绝；把 preview 放回 implementation → release 依赖图人工对账失败。
  - 不变项：G；两种语言、包名、release ABI 与证书规则保留。
  - 真机验收：仅升级界面库时执行步骤 5 的场景，同时观察原图对比度及深色 Viewer。
- **回退**：注释、版本引用、工具读取、依赖作用域、实际升级分别 revert。
- **对用户可见功能的影响**：注释/写法无；界面库升级可能影响渲染。
- **规模与风险**：注释 S，工具收拢 M，库升级 M–L；不要用一个提交混合升级与写法整理。
- **前置**：F-E01；实际升级另依 F-E05。

#### F-E10 校准功能说明、隐私外链与待办依据【M4、M5】优先级：中

- **大白话**：用户应知道相机能如何遥控、点帮助链接会去哪里；执行者应能点到待办原始记录。
- **现状与证据**：【事实】README.md:10–20；privacy.md:29–31、54–58；AP/ui/device/AndroidDeviceDetailScreen.kt:141–147；CM/ui/help/SonyDocLinks.kt:15、19、23。审计 M4 勘误后共八处裸写「报告 §」。
- **目标**：三处资料可由真实界面与明确来源逐条验证。
- **做法**：
  1. README.md:10–20 在照片传输与后台项之间增加「遥控拍摄：支持的相机可用蓝牙快门，也可经相机 Wi-Fi 使用遥控、实时取景；功能取决于机型与会话能力」。README.md:50–52 同步补 Wi-Fi 遥控用途，不把支持 GPS 等同支持全部遥控功能。
  2. privacy.md:29–31 在 Wi-Fi 段补相机本地控制、实时画面和照片传输的数据流；权限表第 42、44 行补蓝牙快门、Wi-Fi 遥控和实时画面的用途及拒绝后影响。第 56–58 行补帮助可在外部浏览器打开索尼官方指南，保留 GitHub 源码/问题、仅关于页的上游赞助和外站隐私政策说明。使用该英文文档的语言，AP/ui/about/PrivacyScreen.kt:40、68–69 使用独立 Compose 资源，同一提交更新 sharednew 的 values 与 values-zh-rCN 中 m9_privacy_use_bluetooth_desc、m9_privacy_use_wifi_desc。
  3. docs/todo.md:20、25、30、42、47、52、57、62 各把「报告 §…」改为「docs/ui-review-2026-12-m4.md §…」，保留原小节/行号、已有类名和链接；同项的 ui-v5、cheatsheet、motion 简称改成其实际文件路径。今后依据写“文档相对路径 + 稳定小节/表格项”或“源码路径 + 符号”，拒绝只有“见报告”。不删除仍待真机验收的条目。
- **涉及文件**：README.md、privacy.md、docs/todo.md、对应的两份应用内隐私资源。
- **验收标准**：
  - 命令：`rg -n '遥控|实时取景' README.md && rg -ni 'Sony|live view' privacy.md && ! rg -n '报告 §' docs/todo.md` → 0；抽查 #70 与 #71 各能定位原表行。
  - 反向验收：还原 #71 的裸引用 → 上述命令非零；移去索尼说明 → 逐项与 SonyDocLinks 对账失败。
  - 不变项：G；不增加数据收集与外站入口。
- **回退**：按文档 revert。
- **对用户可见功能的影响**：功能无变化；读者能看到完整说明。
- **规模与风险**：S，不能把可选能力写成全部机型承诺。
- **前置**：无。

#### F-E11 让一次失败产生一份可用线索【E5】优先级：中

- **大白话**：用户看到「失败」时应知道下一步，开发者从本机日志能分辨是撤权、相机拒绝还是连接中断。
- **现状与证据**：【事实】CM/remote/wifi/WifiRemoteController.kt:652–662 两层已正确重抛取消，其他异常分别折成 Failed/null；AP/ui/device/DeviceDetailServiceActions.kt:75–86 启动协程后立即返回 true，异步失败不会改写已返回的值；AP/ui/pairing/PairingManager.kt:82–86 非法地址时返回 false；CM/bluetooth/location/LocationTransmissionManager.kt:156、198 的 runCatching 会捕获取消。审计中“约 60 个静默 catch”属启发式估计，不能拿来算完成率。
- **目标**：新代码依一页约定，既有问题按用户影响修；保留取消传播、日志本地化和现有反馈容器的业务区别。
- **做法**：
  1. 新建 docs/error-handling.md，控制在下列一页原则：
     - 在能说明业务结果的一层记录一次：用户发起的操作失败、外部权限变化、协议/文件解码失败、会影响资源释放/连接所有权的异常必须有阶段、操作、失败类别、是否可重试；异常对象仅在不带敏感数据时记录。禁记经纬度、无线凭据、原始命令/包、带秘密的 URL 或未经审查的异常文本；可用本机短期请求编号关联同一操作。
     - 可预期的「无值、已撤销、重复清理」用正常返回值。只有结果已被上层完整处理，或已证明是幂等清理的预期异常时才可局部吞，并说明具体类型、条件、保留的状态。资源清理失败可能使系统资源泄漏，应有脱敏本机线索。
     - 挂起路径先 catch CancellationException 然后 throw；runCatching 的 onFailure 也不得吞取消。不要用 catch(Throwable) 将内存错误或取消映射成业务失败。区分“已排队”“系统已受理”“相机已完成”；同一失败的业务理由由持有操作状态的一层给出，界面映射到一份英/简中资源。持续状态、单次提示与修复操作仍按设计 §0.5 选容器，避免同屏重复弹。
     - 自建长寿命后台根 scope 指定所有者、取消时机和 CoroutineExceptionHandler 做最后一层脱敏记录；独立任务确实需要互不取消时用 SupervisorJob。普通子协程沿用父 scope，生命周期 scope 不重复创建。handler 只处理未捕获根异常，不能恢复失败任务，也不能代替 async/await 的消费或 try/finally 清理。可预期失败在操作边界转换成状态；不可继续的错误交给已定终止策略。保留全局未捕获处理链，不新增持久日志和外部上报。
  2. 约定先行，新代码遵守；存量每次保留一个能红转绿的例子。优先修位置传输两处取消：协程中抛取消时不记录“发送失败”，不在取消后发布后续事件；真实传输故障仍记录，保留旧有重试节奏。接着补属性读取/解析的阶段和故障类别；保留现有取消重抛与 activeConnection 身份比较，晚结果不能覆盖新连接。
  3. 连接恢复的 true 先查所有调用者：若合同仅表示“成功入队”，明确命名/注释并订阅后续失败；若 UI 当作已连接，改为先排队状态，后续由同一个 request owner 更新受理/失败。不可将异步 true 直接一刀切 false，或在退出页面后弹出旧请求错误。PairingManager 捕获非法地址时只记录“地址格式错误”与阶段，不写地址；同时确认 isEnabled 等系统访问的撤权处理范围。对已知系统异步失败用一个领域原因映射至已有资源，优先 Wi-Fi 连接卡、照片页与遥控模型共用的理由，不合并语义不同的蓝牙四种容器。
  4. 自建 scope 逐个判定其 root/child/测试身份，先改一条有实际风险的长期后台启动点；根 handler 的单测注入假 logger 验证一次、无敏感值、失败状态已落定、旁边无关任务按设计继续。先用评审检查取消、日志、反馈三个问题；现阶段不写基于字符串的 catch 守卫，它区分不了正常缺值和丢失故障。仅在同一错误稳定复发且能以语义规则表达时再评估静态检查。
- **涉及文件**：上述源码，CM/ui/device/DeviceHeroContent.kt:421、CM/ui/remote/RemoteControlModels.kt:54、WifiConnectionOverlay.kt:245、WifiPhotoBrowser.kt:819，英/简中资源和相应测试。
- **验收标准**：
  - 命令：`./gradlew :sharednew:testAndroidHostTest --rerun :app:testDebugUnitTest --rerun && scripts/check.sh` → 0；新增回归分别断言取消传播、故障分类、一次反馈、旧请求无效。
  - 反向验收：在测试副本把取消改为普通 Failed → 对取消与错误计数的断言失败；复原后恢复绿色。
  - 不变项：G；生产日志留在本机，权限、危险操作与退出立即生效。
  - 真机验收：连相机时撤权、重新连接，制造一次可恢复失败；当前页面仅有一个可操作结果，运行日志有阶段/原因；主动返回没有伪错误。
- **回退**：每个 catch 家族、每个 scope 与 UI 映射分别 revert，不动其他路径。
- **对用户可见功能的影响**：有，失败解释更明确；业务成功与取消的时序保留。
- **规模与风险**：约定 S，逐项迁移 M；记录任意异常全文可能暴露隐私，优先受控分类。
- **前置**：F-E01、F-E02；涉及真实传输的改动复用 B2 夹具。

#### F-E12 AGENTS.md 分成铁律、流程、指针【M1、M2、E9、S10】优先级：中

- **大白话**：读者打开首页就能找到必须守住的承诺，具体参数仍能按任务找到原文。
- **现状与证据**：【事实】AGENTS.md:20、48 与本机远端及窗口宿主措辞不一致；AP/MainActivity.kt:106 安装窗口背景。CM/ui/components/glass/GlassBackground.kt:62–75 在已有 parentScene 时只布置页面 scope、导航输入门和内容取样，提前返回；第 76 行之后才建根场景/叠层。因此六处同名包装并不代表六个独立背景宿主。计划 docs/ui-architecture-plan-2026-12.md:60、70 另保留真机确认项。
- **目标**：根规约只保留违反后会导致发布、隐私、体验或工作流偏离的条文。所有移走的参数、例外、测试和出处有一一对应的新位置。
- **做法**：
  1. 第一层「项目铁律」留产品/包名/文件命名、无市场/无上报、两种语言、release ABI 和 debug 隔离、公共内容禁含标识、main 与上游策略、发版授权/顺序/凭据及全历史扫描、versionCode 唯一来源、退出及返回所有权、既有 owner/epoch 反例。UI 留六档文字/八角色、照片对比、禁系统窗口与原生控件、唯一宿主、动效 token、基线只降、不可改变业务时序；语言、ABI、隐私与 BLE 意图不随界面整理变化。第二层「工作流程」用 F-E02 四条、todo 纪律和 check.sh，一行列适用设备与发版专项。第三层「按任务找规范」每行列“何时读、去哪读”，不复制精细数值。
  2. 搬前按**分句**列核对单（旧位置/义务/条件/例外/验证证据/新位置），尤其逐句拆长行；放在本批变更说明，保留到独立会话签收。先补目标文档、后以短条与链接替换原文，一次只搬一类。建议映射如下：

     |原范围|留在根页|详细去向|
     |---|---|---|
     |AGENTS.md:3–18|名称、定位、隐私、todo 同提交删除和按优先级|品牌导出至 docs/brand/；演进版本及页面结构指向 docs/design/README.md；三份根文档入口|
     |第 19–33 行构建发版|本地配置不入库、授权/签名来源、目标与顺序、历史扫描、版本与 ABI/语言/debug 隔离|新 docs/release.md 收退出码 0/1/40、各 mode、失败恢复、远端 fetch/push URL 钉住、GitHub 二跳验证、历史特殊值、指纹清理沿革、ABI 与语言产物断言；README 构建段收 SDK/NDK；baseline profile、debug 接缝指向各自文件|
     |第 35–40 行前后台|Home/锁屏/切应用与划卡/根 Back 的区别，BLE 不误停、已接下载例外/明确退出，预测返回禁用|docs/wifi-architecture.md 放 30 分钟、owner/epoch、断开意图、测试与真机限制；蓝牙侧指向 docs/design/ble-connection/README.md；设置入口、帮助与赞助归组件速查或相应页面设计说明|
     |第 42–52 行 UI|排版、角色、宿主、叠层/焦点、对比度、控件与守卫原则|docs/ui-components-cheatsheet.md 收按钮/字号层级/页面入口/守卫速查；docs/glass-material-notes.md 收材质、Viewer 不透明抽屉与局部读状态、深度/Haze 特例、取样测试，视觉与设备结构指向 docs/design|
     |第 54–60 行动效|只用规定原语，真实状态瞬时，不改退出，严格守卫|docs/design/motion/README.md 收时长、曲线、边表、回退、焦点恢复、动态背景运行条件及 20/12/0 与恢复计时；脚本细则注明入口/基线和例外白名单|
     |第 62–65 行语言|仅 en + 简中、只改两个目录|构建文档补清理生成残留及 APK 二语断言，新增资源指向源集|

  3. AGENTS.md:20 改成「上游为公开的 Saschl/alpha-gps，仅按需取回；先在本机核对已有远端的 fetch 地址，或直接用公开上游 URL 获取到 FETCH_HEAD，再比较、挑选移植；不假定上游远端名，不向上游推送，不做整体 merge/rebase」。指令可用 `git fetch https://github.com/Saschl/alpha-gps.git HEAD`，仅在确有上游任务时执行；不要求创建 origin，不将本机远端配置输出进文档。
  4. AGENTS.md:48 与计划 §0.4 对齐为「应用窗口根创建唯一的背景绘制、场景和根叠层宿主。普通脚手架页复用窗口宿主；已有局部 GlassBackground 在父宿主下只提供页作用域、输入门和内容取样，照片网格不作取样源。独立预览/测试无父宿主时可自建根。新增页面先用脚手架。」已有六处实际包裹权限、欢迎、Wi-Fi、遥控、快门、遥控选择器，逐处验证用途再改。不为统一文案搬代码或删取样/输入门。保留 #85 的真机问题，软件渲染不代表真机材质。
     |B0 新条文|B7 最终位置|独立复核|
     |---|---|---|
     |任务前声明|工作流程／开始前|从新会话指出模块、跨界原因及拟改文件|
     |修 bug 流程|工作流程／修复|复现、失败测试、最小修正、复验能逐步定位|
     |熔断|工作流程／连续两轮失败|找到暂停补丁、汇总失败及独立复审条件|
     |检查与决定|工作流程／交付|找到禁止弱化守卫、记录决定、更新文档、同提交删待办的条文|

  5. 每类迁移后逐项反查可定位性；新会话从首页回答“证书从哪读、次级失败怎么补发、Viewer 警示色、焦点恢复、哪些页暂停背景、退出时谁可退休连接、什么时候删待办”。若需靠记忆或对话回答，补回指针或原文。
- **涉及文件**：AGENTS.md、docs/release.md、上述各主题文档、ARCHITECTURE.md、DECISIONS.md。
- **验收标准**：
  - 命令：`git diff --check && scripts/check.sh` → 0；以 `git show 2322d598:AGENTS.md` 对照原规约，每一分句有新位置或有依据的纠错，不能用篇幅下降代替逐条核对。
  - 反向验收：故意从迁移表删掉“二跳匿名”或“划卡中断已接下载” → 独立对照者必须指出缺项，恢复后才通过。
  - 不变项：G；所有已定铁律与严格基线保留。
- **回退**：按主题 revert 一组迁移，确保目标内容与入口同时恢复。
- **对用户可见功能的影响**：无。
- **规模与风险**：M。最大风险是短句删掉条件；不设字数硬指标。
- **前置**：F-E02、F-E03；B6 若更动模块边界，按最新代码复核。

#### F-E13 逐处对账 Wi-Fi 与界面架构文档【S10、M3】优先级：中

- **大白话**：找到不存在的接口会让下一次改动从错的起点开始；历史草案也不应被误当作开发指令。
- **现状与证据**：【事实】审计报告:216–232，docs/ui-architecture-plan-2026-12.md:11 明定 §0 优先，底层行为及真实名字下列可查。
- **目标**：架构文档可跟到当前代码，历史决定可追溯；不杜撰协议证据。
- **做法**：
  1. 在 docs/wifi-architecture.md 逐点修改，保留英文语言。第 3 行产品名为 AlphaGPS。第 247–248、251、266、612 行删除 browsePhotos/openPhotoBrowser 作为当前入口的说法，改为 browseDates→openCatalog、browseDate→dayPhotos，逐段区分打开目录与读某日；依据 CM/remote/wifi/WifiRemoteController.kt:55、61、865、910。第 333–334 行从“超过 300 张”改成“按缩略图占用字节预算淘汰旧项（目前 32 MiB）”，依据 CM/remote/wifi/ThumbnailBatching.kt:24–31。第 628 行改成“调试虚拟照片库提供浏览路径，可声明传输能力；不模拟真实网络、拍摄和实时取景，实际下载兼容性须上机”，依据 CM/remote/wifi/VirtualPhotoLibrary.kt:71–73、UI 计划 §0.3。第 73–74 行区分“iOS 平台接线已移除”与“公共源码仍含旧策略”，如 B4/T5 已清除则按合并后的源重写，不把已完成的清理写成遗留。
  2. 第 11 行移除失效的协议证据链接，链接现有 docs/design/remote-control/research.md 前先核对具体协议段落，若不足只指向本文的实现说明，明确抓包证据缺口。第 631 行以 docs/debug-virtual-camera.md 相对链接 `debug-virtual-camera.md` 指向虚拟场景，并把物理设备调查指向实际存在的 docs/design/remote-control/validation.md 支持的项目或本文日志段；不能将虚拟步骤称作 Android 真机测试指南。不创建只有标题的占位文件骗过链接检查。
  3. UI 计划第 117 行 TransitionContainer 标“原拟名，落地见 §0.4 StateTransitionBox”；第 325、361 行 ScenePendingBudgetMs 标“已由 §0.2 第 1 条取代，默认 200 ms”；第 347、370 行 StateTransitionController 标“草案结构，以现行状态容器/测试接线为准”；第 377 行 rememberAlphaHaptics 标“草案，已落地入口 LocalAlphaHaptics”。第 392 行注明 app 的 Root/Settings/Help 三表，页内第四表位于 CM/ui/device/DeviceTransitions.kt:11。宜在 §0 增一张对照并在历史段落加短指针，保留原始讨论。第 39–40 行 #67/#74 加注为“历史待办编号，查相应提交与 §0.4”，不作为当前开放项；第 60 行与 F-E12 同步解释根宿主与包装。若后续 B6 改入口，同提交改 ARCHITECTURE 的不变量与详细文档。
- **涉及文件**：docs/wifi-architecture.md、docs/ui-architecture-plan-2026-12.md、ARCHITECTURE.md。
- **验收标准**：
  - 命令：`! rg -n 'browsePhotos|openPhotoBrowser|wifi-remote-protocol-evidence|wifi-remote-android-testing' docs/wifi-architecture.md` → 0；`rg -n 'fun (browseDates|browseDate|openCatalog|dayPhotos)\(' sharednew/src` → 可找到生产入口；逐个打开两个新指针并核对内容。
  - 反向验收：还原旧 Android 指南链接 → 第一条命令非零；把 32 MiB 写回 300 张 → 对照 ThumbnailBatching 的文档评审失败。
  - 不变项：G；真机验证未做时明确记录。
- **回退**：各专题分提交 revert。
- **对用户可见功能的影响**：无。
- **规模与风险**：S–M。历史快照仅加修订提示，防止历史与现状被混写。
- **前置**：F-E12 的宿主措辞；iOS 残余以实施当时状态为准。

#### F-E14 补签名文件忽略规则，保留可用历史【E9】优先级：低

- **大白话**：防止误提交本地密钥只需补一行；改写已经发布的历史会让已有安装包更难追溯。
- **现状与证据**：【事实】`app/build.gradle.kts` 第 65 行默认 app/keystore.jks，审计报告:595–613 查到未被忽略、35 个轻量 tag、28.2 MiB 入库内容。默认落点未被跟踪，不需要删除历史。真实发布签名来自受保护的本机来源。
- **目标**：显式防止默认落点被普通 git add 收入；上游约定准确；保持已有标签及照片样本可追溯。
- **做法**：
  1. .gitignore 增加锚定规则 /app/keystore.jks，以路径做检查，无须创建真密钥。保留现有本机配置规则。推荐不泛化成忽略所有二进制，以免漏审真实素材。
  2. 保留轻量 tag。带附注标签能记录发布者、注释、可选签名，但增加 tag 对象与身份暴露面，需要分别处理 tag 对象 ID 和 peeled commit 比较、已有轻量标签复用、可达对象指纹扫描及双源一致性。现已有 release 说明、证书与资产哈希，可暂缓。若未来采用，仅对新 tag 另设计沙箱试验。
  3. 上游名修正归 F-E12，main 工作规则继续；旧重复标题及曾经的 merge 留在历史。PDF/真实 HIF 保留以供审阅与回归；后续大文件记录来源、授权与测试用途，超大新样本优先用本机夹具。此次不引入 LFS、历史瘦身或远端变更。
- **涉及文件**：.gitignore、AGENTS.md（F-E12）。
- **验收标准**：
  - 命令：`git check-ignore -v app/keystore.jks && test -z "$(git ls-files -- app/keystore.jks)"` → 匹配新规则且未跟踪；`git diff --stat` 只有预期改动。
  - 反向验收：在临时副本移除规则 → git check-ignore 对该路径返回非零。
  - 不变项：G；不变更任何 tag 和远端。
- **回退**：revert 忽略规则提交；不涉及密钥内容。
- **对用户可见功能的影响**：无。
- **规模与风险**：S。忽略规则不能阻止强制添加或清理已入库秘密，仍依赖发布扫描。
- **前置**：可独立完成；默认排在 B7 之后（5.1 第 14 项可提前单独决定）。

<a id="s8"></a>

## 8. 各批次验收门

### 总则

- 每批进入前读取当前待办（`docs/todo.md`）。批内只登记已经启动的小步；工作区留存每步提交号、命令、实际断言与设备状态；完成事项在对应提交删除。
- 每个 F 项按第 7 节自己的「验收标准」签收（专项命令 + 反向验收 + 不变项）。本节的「专项命令」是每批额外挑出的、最关键的一条，不代替各 F 项的验收。
- 每批最后运行日常检查并取得 G（F-E01 落地后即 `scripts/check.sh`，末行 `check: PASS`）。
- **「通过」必须有本轮证据**：命令输出、测试结果 XML、设备报告或持机人的现象记录。上一轮的、别的提交上的、推测的，都不算。取不到的证据逐项登记为「待验」，不计入通过。

### 设备与样本：四层证据，缺哪层就等哪步

| 层 | 是什么 | 需要什么 |
|---|---|---|
| ① 主机 | 电脑上的自动检查（日常检查、专项命令、埋错记录） | 只要电脑 |
| ② 设备自动测试 | 把测试包装到模拟器或手机上跑的仪器测试（F-T05） | 一台可安装测试包的设备 |
| ③ 真机冒烟 | 真实手机 + 相机，按 F-T06 第 3–8 项逐条记录现象 | 手机、相机、持机人 |
| ④ 可选样本 | 录制的相机协议片段、ARW 样本（F-T08） | 5.1 第 4、5 项的授权 |

| 手上有什么 | 可以完成 | 必须等 |
|---|---|---|
| 只有电脑（现状） | B0、B1、B2 的主机部分（2a）、B3、B7、B8；B4 除「自动入网」的真机复核；B5 除相机复核；B6 里**只加测试、不动生产代码**的准备步骤 | B2 的设备与样本部分（2b）；B6 的全部生产改动 |
| 电脑 + 本项目专用模拟器（无相机） | 上面全部，再加 B2 的 2b 中不依赖相机的仪器测试；B6 的 F-A08（蓝牙与 Wi-Fi 解环）、F-A09 里的开关 / 蓝牙广播 / 电池卡 / ISO 四项 | 冒烟第 3–8 项；B4 的自动入网复核；B6 的配对、删设备和 F-A10 |
| 电脑 + 测试手机 + 相机 + 持机人 | 全部批次 | — |
| 另有授权样本 | 上面全部，再加 F-T08 的样本测试 | — |

**B6 的硬门槛**（缺一不可，满足前不进入 B6）：

1. 层②：设备自动测试在待验提交上零失败，至少一次。
2. 层③：冒烟第 6 项（后台下载保留与释放）和第 7 项（划卡 / 根页 Back 立即取消、主动断开不复活）各至少一次通过——它们正是 F-A10 与定时器 / owner 拆分的直接保护对象。
3. F-A07 严格守卫和自测已在日常检查里运行；B5 的行为基线已签收。
4. F-A09 里「配对」「删设备」两个流程动手前，另需冒烟第 3、5 项各一次通过。

### 回退通则

源码、测试、脚本、文档都按提交逐个 `git revert`，每撤一步重跑该步的专项命令，最后跑 G。撤不回来的只有两类：已推送到公开 GitHub 的提交与样本文件（所以样本入库前必须先定 5.1 第 4、5 项）、已发布的安装包。B6 的回退顺序单独写在下面。

### B0 护栏先行

- **进入条件**：已有审计基线；5.1 第 1、2 项已决定（未决定按默认）。
- **专项命令**：`bash scripts/check_test.sh && scripts/check.sh && scripts/check.sh` → 两次都真实执行两组测试；按 F-T07 生成非空报告。
- **数字对照**：日常测试 1,841（1,582 + 259）不变；覆盖率报告从无到有（行 72.33% 仅记录，不设门槛）；`ARCHITECTURE.md`、`DECISIONS.md`、`SMOKE_TESTS.md` 从无到非空；六个发版自测（110 场景 / 949 断言）从「各自手动跑」变成统一入口的一部分。
- **设备与样本**：不需要。
- **放行**：统一入口连跑两次均为真实执行；末行 `check: PASS`；三份文档非空；覆盖率报告非空。

### B1 堵最要紧的洞

- **进入条件**：B0 入口可用。
- **专项命令**：`s 'LocationPacket*Test' && s 'CameraDeviceIntentDaoTest'` → 零失败。
- **数字对照**：生产代码零改动（`git diff --stat` 只含测试源集与测试资源）；8 个漏网（G2、G3、W3、W4、D1、D2、C1、L2）从 0/8 被发现变成 8/8；13 个单点保护各有至少 2 个互相独立的测试守着；测试数只增不减，增量逐类登记。
- **反向验收**：八个反例各自「先红后绿」——在临时副本里埋错、指定测试失败、还原、转绿，保存每次的结果 XML。
- **设备与样本**：不需要。
- **放行**：八种错误各自使指定测试失败；G。

### B2 系统接缝安全网

分两次签收：**2a 主机部分**（F-T01 的时钟重载、F-T04 的 Robolectric 接缝、F-T09、F-T10），**2b 设备与样本部分**（F-T05、F-T08）。

- **进入条件**：B1 已签收；先做 F-T01 的内部时钟重载。
- **专项命令**：`a 'LocationSenderServiceLifecycleTest'` → 真实的 `LocationSenderService` 被实际调用；2b 另执行 F-T05 的设备命令。
- **数字对照**：app 的 Robolectric 测试从 0 个到大于 0；F-T04 的七个接缝各有用例并逐项标注「主机可测 / 只能真机」；设备报告从 0 份到 3 份非空（app 66 项、sharednew 4 项、heif 4 项是源文件盘点数，以本轮 XML 为准）；app 行覆盖 25.17% 只记录。
- **设备与样本**：2b 需要一台设备（模拟器或手机）；冒烟第 3–8 项与协议片段、ARW 样本分别按 5.2 的授权进行，未授权的逐项记「待验」。
- **放行**：2a——主机接缝用例通过；2b——本轮三份设备报告非空、零失败，样本的授权状态逐项注明。B3 只等 2a。

### B3 检查闭环

- **进入条件**：B2 的 2a 已签收；5.1 第 6、7 项已决定（未决定按默认）。
- **专项命令**：`./gradlew --continue :app:lintDebug :sharednew:lint && scripts/architecture_guard.sh --strict && scripts/architecture_guard_test.sh` → 两模块 Lint 零错误；守卫自测通过。
- **数字对照**：
  - Lint 错误 25 → 0（app 10、sharednew 15）；警告 55 与提示 1 不作门槛，只记录。
  - 架构守卫六项先在 2322d598 上复算，并与主审原型对照（第 10 节）：服务→界面 8 处 / 3 文件；公共库 Wi-Fi→蓝牙、界面、应用 8 / 4；蓝牙→Wi-Fi 11 / 3；公共库→应用 0；界面→系统蓝牙栈 13 / 7；Android API 35 处 / 12 文件在豁免 `androidMain` 与 `*.android.kt` 后为 0。然后按当前提交逐键解释增减，全限定名、平台工厂、图片例外另列。
  - 依赖：48 个库各有扫描记录，或明确记「未扫描（等待 5.1 第 6 项）」。
- **反向验收**：恢复一处已修的 Lint 错误，统一入口必须失败；在 `AP/service` 临时加一行对界面包的 import，守卫严格模式必须失败；把这一行写进基线文件后，严格模式必须**拒绝**（基线只能下降）；只保留旧违规、不改代码时严格模式为绿——这**不算**守卫有效的证据。
- **设备与样本**：撤回再授予权限后重连无崩溃（模拟器或手机即可）；原生库若有变更，另验照片可读。
- **放行**：Lint 零错误；守卫及自测已在统一入口运行；G。

### B4 低风险清理

- **进入条件**：B3 已签收；5.1 第 8–11 项已决定；删除按组取得授权（5.2）。
- **专项命令**：`git diff --check && scripts/check.sh` → 退出 0；两种语言的资源仍能编译；自动入网的生产工厂仍可被调用。
- **数字对照**：对每个已删符号 `git grep -nw '<符号>'` 退出 1；删除的测试逐组登记数量（苹果组 59 个），测试总数的下降必须等于登记数；`README.md`、`privacy.md` 与代码对账无出入；开发包显示真实版本。
- **设备与样本**：真机或模拟器上打开设备列表，完成一次自动入网并打开照片。
- **放行**：逐组核对引用与授权；未授权的组保持原样并登记；G。

### B5 一致性收拢

- **进入条件**：B4 已签收，或已注明保留的组；5.1 第 12 项已决定。
- **专项命令**：`s SonyCameraRulesTest && s 'WifiRemote*Test'` → 协议版本分界两侧的参数、超时、取消及旧 owner 反例通过。
- **数字对照**：`vendorCodeVersion >= 310` 从 11 处 / 9 个文件变成只出现在规则文件；散落的超时数字从 15 个文件集中到一处；7 组重复实现各剩 1 份；F-T13 的四处错误边界各有测试。
- **设备与样本**：分别浏览、遥控、下载后按 Home，按冒烟第 4–7 项记录。
- **放行**：新旧协议分界及失败路径均通过；G。

### B6 结构整改（风险最高）

顺序固定：F-A08（解环）→ F-A09（业务流程移出界面）→ F-A10（拆分控制器）→ F-A11（包归属）。每个工作单元一个提交。

- **进入条件**：上面的 B6 硬门槛四条全部满足；5.1 第 13 项已决定。
- **专项命令**：`scripts/architecture_guard.sh --strict && a RemoveAssociatedCameraTest && a AppEnabledControlTest && s 'WifiRemote*Test'`。
- **数字对照**：服务→界面 8 → 0；`CM/remote/wifi` 对蓝牙 / 界面 / 应用的引用 8 → 0（F-A08 的 `rg` 退出 1）；`AM` 工厂里剩下的装配引用逐键登记在守卫基线的允许清单里（写明理由、记入 `DECISIONS.md`、不新增）；蓝牙→Wi-Fi 11 → 只剩登记表实现契约所需的键（逐键列明），其余 0；界面→系统蓝牙栈 13 → 0（确需保留的逐键登记并写明理由）。这些登记是技术性记录，不需要所有者逐条批准。`WifiRemoteController.kt` 从 1,852 行逐步下降——行数不是通过条件，每个工作单元的「入口用例 + 埋错检出记录」才是。
- **反向验收**：每个工作单元至少挑一例埋错并记录检出；重点反例：`retiredBackgroundTimerCannotKillNewSameCameraSession`（上一轮连接的迟到定时器不能断掉新连接）、`cancellationAfterSavingAFileDoesNotStartTheNextDownload`（取消后不得开始下一次下载）。
- **设备与样本**：真机上删除再配对设备，旧回调不影响新关联；浏览与遥控切换；下载中分别 Home 和划卡，按冒烟第 6–7 项判定。
- **回退顺序**：先撤 F-A11，再逆序撤 F-A10 的每个工作单元、F-A09 的每个流程、F-A08 的各次搬迁；每次只 `git revert` 一个提交并跑 G，保留 B3 的守卫。
- **放行**：逐提交验证 owner、回调和退出；守卫数字达到上面的目标，保留的键均已逐键登记；G。

### B7 说明书收口

- **进入条件**：B6 合并后，以最终的符号名对账。
- **专项命令**：`test -s ARCHITECTURE.md && test -s DECISIONS.md && test -s SMOKE_TESTS.md` → 三份非空；逐条运行 F-E12、F-E13 的索引与文档检查。
- **数字对照**：`AGENTS.md` 从 65 行 / 20,707 字节 / 12 行超过 600 字符，变成「铁律 / 流程 / 指针」三层加一张映射表；`git show 2322d598:AGENTS.md` 的每一句规约在映射表里有去处（保留、拆分、移到别处或作废，作废须有决定记录）。
- **设备与样本**：不需要。
- **放行**：原规约逐条有去处；三份文档非空；G。

### B8 仓库卫生

- **进入条件**：可独立完成；默认排在 B7 之后。5.1 第 14 项可提前单独做。
- **专项命令**：`git check-ignore -v app/keystore.jks` → 退出 0；`git ls-files app/keystore.jks` 无输出。
- **规模**：1 个提交、1 个文件（`.gitignore` 加一行）。若决定第 14 项选 B（改附注标签），另开提交并单独测试发版脚本。
- **放行**：密钥路径未被跟踪且被忽略；G。

### 持续进行

**抽查埋错**（每次改动核心模块后；B1 首次补洞须逐项跑指定反例，以后每次挑 3–5 个，不必重复 30 个）。从此次受影响的业务规则里挑：优先一个边界、一个顺序 / 旧 owner、一个用户可观察的结果；不要挑会直接编译失败的无效改动。在干净、独立、包含待验改动的临时副本进行，所有者的编辑区保持原样。

1. 记录待验提交号、受影响规则、基线命令与结果 XML。先跑目标测试确认是绿；写清范围，例如「位置包：G2 / G3 / G1 / G7 / G8，`s '*LocationPacket*Test'`」「数据库：D1 / D2 / 错 owner，`s '*CameraDeviceIntentDaoTest'`」。
2. 一次只改变一个判定并保存 diff；用该行的命令重新执行，记录结果属于哪一种：指定断言失败、别的断言失败、编译 / 环境失败、未发现。只有触发相关行为断言才算有效检出。
3. 在该副本用 `git diff -- <本例文件>` 确认只含此次埋错，反向应用补丁或只还原该文件；不得整仓 reset。`git diff --exit-code` 无差异后重跑同一测试转绿，再开始下一例。
4. 全部还原后跑 G；记录「提交 / 规则 / 改动 / 命令 / 原始与错误结果 / 实际捕获用例 / 恢复后结果」。如漏网：先解释后果，补最小断言，再重做同一单点；两轮失败回到根因分析。保留本机简短记录，公开摘要去掉机器绝对路径。审核者按字段独立复核，特别核对「期望值来自哪里」。
5. 只能报告「本次抽的 N 个中有 M 个被检出」。全量变异工具（PIT / Descartes）的接入会增加 Android / KMP / JVM 字节码适配、Robolectric 与协程状态机噪声、等价变异筛查和多次执行成本；对当前项目，手挑更容易说明与用户故障的关系。若今后核心 JVM 类变多并反复出现同类漏网，可在单个纯逻辑包限时试点，记录耗时、可解释变异、等价项和新增发现，再决定是否扩展。没有全量得分时标「未测」。

**待办的登记规则。** `docs/todo.md` 一次只加入已启动批次的可执行小步，按现有最高编号向后分配空号，不复用 #67 / #74 等旧号；F 编号是方案里的稳定标识，独立于日常待办数字。并行进行的当期待办（例如已发现影响发版的缺陷）按当日纪律登记，不能以「未来批次」拖延；遵循 P1 > P2 > P3。条目写法：做什么写对象和边界，验收写命令、期望输出和反例，依据写批准方案的 F 编号、`docs/audit-2026-12.md` 对应条目、源码路径及符号；标题示例「编号 N · B3 / F-E04：修正 Wi-Fi 库的普通权限声明」。不要把全部计划项一次复制进去。

**结束一个小步。** 验收者保留提交号、实际日志和未验项目；需真机而尚缺机器时，机器可验的部分独立提交，真机项留在待办。已完成、已过期或已放弃的条目在同一提交删除，不保留勾选行、完成区或另一份待办。一次提交里写清实现、依据、验收、删项；通过 Git 历史回看 F 编号。批末由**独立会话**核对 G、该批专门反例和真实设备结果，再启动下一批。本轮方案撰写没有完成仓库现有九项待办中的任何一项。

<a id="s9"></a>

## 9. 追溯矩阵

|审计项|已观察到的问题|实施项|批次|
|---|---|---|---|
|S1|`WifiRemoteController` 一个类管十类事（约 1,660 行）|F-A10|B6|
|S2|界面函数里直接写业务流程|F-A05、F-A09|B5、B6|
|S3|新增一款相机要改十几个文件|F-A04|B5|
|S4|同一件事有多份实现，而且已经不一致|F-A05|B5|
|S5|死代码和永远运行不到的代码约 800 行|F-A01、F-A02|B4|
|S6|依赖方向有 3 处越界|F-A07、F-A08、F-A09|B3、B6|
|S7|Wi-Fi 的超时和上限数字散落在 15 个文件|F-A06|B5|
|S8|几个「杂货抽屉」包|F-A09、F-A11|B6|
|S9|零散的 TODO / FIXME（共 3 处）|F-A01、F-A03|B4|
|S10|架构文档有 4 处与代码不符，另有 2 个断链|F-A03、F-E12、F-E13|B4、B7|
|T1|发给相机的「GPS 位置包」，里面写了什么几乎没人核对|F-T01、F-T06|B0、B1、B2|
|T2|直接连着 Android 系统的代码，自动检查碰不到|F-T04、F-T05、F-T06|B0、B2|
|T3|说不清「有多少代码被测试跑到过」；「检查通过」有时并没有真的跑测试|F-T07、F-E01|B0|
|T4|Android 官方的 Lint 不在检查流程里，一跑就报 25 个错误|F-T06、F-T12、F-E01、F-E04|B0、B3|
|T5|59 个测试在测这个应用里永远不会运行的代码|F-A01、F-A02、F-T11|B4|
|T6|没有一份相机「说话的原始记录」|F-T06、F-T08|B0、B2|
|T7|数据库里的规则只有手写的「假账本」在测|F-T02|B1|
|T8|「假相机 / 假账本」抄了多份，个别测试文件过大|F-T09|B2|
|T9|少量测试其实什么都没检查|F-T10|B2|
|T10|若干规则只有 1 个测试守着|F-T01、F-T03|B1、B2|
|T11|一部分期望值是由被测代码自己算出来的|F-T01、F-T08、F-T10|B1、B2|
|E1|没有一条命令能跑完全部检查|F-E01、F-E04|B0、B3|
|E2|没有依赖漏洞检查；两个解析照片的底层库停在旧快照|F-E05|B3|
|E3|README 没写构建的前置条件|F-E07|B3|
|E4|仓库里的版本号是占位值 0.3.2|F-E08|B4|
|E5|出错时经常不留线索，没有统一的错误处理约定|F-T13、F-E11|B5|
|E6|公开发布前的「指纹扫描」现在只按通用规则在跑|F-E06|B3|
|E7|构建脚本里留着旧东西|F-E09|B4|
|E8|依赖方面的小毛病|F-E05、F-E09|B3、B4|
|E9|Git：规则与做法曾三周不一致、成对的重复提交等|F-E12、F-E14|B7、B8|
|M1|AGENTS.md 缺四类「怎么干活」的规则|F-E02、F-E03、F-E12|B0、B7|
|M2|AGENTS.md 是两万字节的小册子，铁律埋在设计细节里|F-E02、F-E12|B0、B7|
|M3|「为什么这样定」只有界面部分有记录|F-E03、F-E13|B0、B7|
|M4|待办里的「依据」不写明是哪份报告|F-E02、F-E10|B0、B4|
|M5|README 和隐私政策没写「遥控拍摄」；外链说明不完整|F-E10|B4|

<a id="s10"></a>

## 10. 数字基线与实测

所有数字取自审计（`docs/audit-2026-12.md`）或主审在同一提交（2322d598）的临时副本里的实测。带【推测】的是估算。各批次的「数字对照」以本节为起点。

### 10.1 数字基线总表

| 方面 | 指标 | 基线 | 来源 |
|---|---|---|---|
| 代码规模 | Kotlin 行数 / 文件数 | 111,060 行 / 552 文件（生产 55,524、测试 55,536；不含构建产物） | 审计 §3 |
| | 界面代码占生产的比例 | 59.9%（33,248 / 55,529 行） | 审计 §4 |
| | 最大的文件 | `WifiPhotoViewer.kt` 2,100 行；`WifiRemoteController.kt` 1,852 行 | 审计 S1 |
| | 最长的函数 | `CameraDeviceManager.kt` 第 83–664 行，单个函数 582 行 | 审计 S2 |
| | `>= 310` 协议分界规则 | 11 处 / 9 个文件 | 审计 S3 |
| | 语义重复的实现 | 7 组 | 审计 S4 |
| | 死代码 | 约 800 行 | 审计 S5 |
| | 散落的超时数字 | 15 个文件 | 审计 S7 |
| 测试 | 日常检查的 JVM 测试 | 1,841 = sharednew 1,582 + app 259，全部通过 | 审计 / 实测 |
| | `@Test` 源文件盘点 | 1,911（含仪器测试 74 项：app 66、sharednew 4、heif 4；未执行） | 审计 T2 |
| | 最大的测试文件 | `WifiRemoteControllerTest.kt` 4,394 行 / 137 个测试 | 审计 T8 |
| 埋错 | 手挑埋错被发现的比例 | 30 个中 22 个被发现（73%）；前 18 个 89%，后 12 个 50% | 审计 §2.5 |
| | 只被 1 个测试守着的规则 | 13 处 | 审计 T10 |
| | 漏网的埋错 | 8 个：G2、G3、W3、W4、D1、D2、C1、L2 | 审计 §2.5 |
| 覆盖率 | 行 / 分支（排除生成的资源类） | 72.33%（19,961 / 27,596）/ 61.72%（13,464 / 21,814）；类 79.76%、方法 71.80% | 实测 10.2 |
| | sharednew 行覆盖 | 87.45%（18,275 / 20,897），分支 70.59% | 实测 10.2 |
| | app 行覆盖（含调试代码） | 25.17%（1,686 / 6,699），分支 27.80% | 实测 10.2 |
| 静态检查 | Android Lint | 错误 25（app 10、sharednew 15）、警告 55、提示 1 | 审计 T4 |
| | 逐字重复（jscpd，min-tokens 70 / min-lines 5） | 生产 0.57%（37 处 / 335 行）；测试 3.15%（160 处 / 1,747 行） | 审计 §3 |
| | 架构守卫原型（只数 import） | 见 10.2 | 实测 10.2 |
| | 格式化 / 复杂度扫描 / 依赖漏洞扫描 / 覆盖率工具 | 均未配置 | 审计 E1、E2、T3 |
| 依赖 | 版本目录条目 | 48 条（全部在用）+ 1 条写死的版本号 | 审计 E8 |
| | app 调试包运行时解析的构件 | 212 个 | 审计 §3 |
| 文档与协作 | `AGENTS.md` | 65 行 / 20,707 字节；12 行超过 600 字符 | 审计 M2 |
| | `ARCHITECTURE.md` / `DECISIONS.md` / `SMOKE_TESTS.md` | 均不存在 | 审计 M1、M3 |
| 仓库 | 提交 / 标签 | 1,672 个提交；35 个标签（全部为轻量标签） | 审计 E9 |
| 发版自测 | 6 个脚本 | 110 场景 / 949 断言，全通过，47.7 秒 | 实测 10.2 |

### 10.2 主审实测

**覆盖率（Kover 0.9.11，根聚合，排除生成的资源访问包）。** 项目原本没有覆盖率工具；审计时用外挂脚本没有接通，这次直接在临时副本改构建脚本后跑通，做法见 F-T07。

- 合计：行 **72.33%**（19,961 / 27,596），分支 **61.72%**（13,464 / 21,814），类 79.76%，方法 71.80%。
- `sharednew` 自己的代码：行 **87.45%**（18,275 / 20,897），分支 70.59%。
- `app`（含只在调试包里存在的代码）：行 **25.17%**（1,686 / 6,699），分支 27.80%。
- 分包（行覆盖，括号里是行数）：
  - 几乎没被执行到的：app `notification` 0%（126）、`ui/preview` 0%（272，调试预览）、`ui/settings` 0.23%（430）、`ui` 3.9%（410）、`utils` 8.6%（221）、`ui/about` 9.3%（279）、`service` **10.2%**（599，前台服务本体）、`ui/nav` 14.1%（170）、`ui/device` **14.5%**（1,488）、根包 18.1%（537）、`service/transport` 34.6%（364，蓝牙传输）、`ui/pairing` 44.1%（447）、`debug` 47.5%（728）、`service/location` 66.1%（56）。
  - 执行得多的：app `service/coordinator` 92.75%（538）；sharednew `bluetooth/session` 95.6%（794）、`ui/remote` 90.7%（5,186）、`ui/device` 87.4%（1,826）、`remote/wifi` 84.3%（4,700）、`ui/components` 94.6%（4,355）、`ui/theme` 99.5%（561）。
  - sharednew 里偏低的：`whatsnew` 27.75%（191）、`database/devices` **32.4%**（429，数据库查询本体）、`ui/logs` 52.9%（138）、`ui/settings` 70.5%（278）、`database` 72%（107）、`ui/devicelist` 75.3%（275）。
- 怎么读：数字与审计的埋错实验互相印证——`sharednew` 行覆盖 87%，但 30 个手挑埋错里仍有 8 个没被发现。**覆盖率高只说明代码被执行过，不说明结果被检查过。** 所以覆盖率只当「哪里还没被测到」的地图，不当追分的指标。地图直接指出三块空白：app 的前台服务与通知（T2）、数据库查询（T7）、界面里直接写的业务流程（S2）。app 的数字包含调试包专属代码（`debug` 728 行、`ui/preview` 272 行），按发布包口径统计会略高【推测】。
- 门槛机制【事实】：`koverVerify` 配 `rule { minBound(N) }`，N = 80、73 时失败并给出明确信息（`Rule 'total line coverage' violated: lines covered percentage is 72.332900, but expected minimum is 73`），N = 72、70、50 时通过；测试没变时重跑约 10 秒。技术上可以设门槛，是否设置见 5.1 第 2 项（建议不设）。

**app 模块的 Robolectric。** 三行配置即可启用（`isIncludeAndroidResources = true`、`testImplementation(libs.robolectric)`、`testImplementation(libs.androidx.junit)`）。两个探针（应用上下文；真实 `LocationSenderService` + 真实应用级装配处理一次「断开」命令）通过；全量 261 个测试 0 失败，墙钟 12 秒（原 0.8 秒）。尚未验证【推测】：`AndroidBleTransport` 在 Robolectric 里能做到哪一步；HEIF 原生库是否可用。`PairingManager` 的系统配对界面只能真机验证。

**统一检查命令的写法。** `--rerun` 是任务选项，只作用于紧挨在前面的那一个任务：单任务带 `--rerun` 连跑两次都真实执行，各 12 秒；不带则 `UP-TO-DATE`。只在整条命令末尾写一个 `--rerun`，两个测试任务都不会重跑。逐任务带 `--rerun` 的四任务命令，热态合计 58 秒，两个测试任务真实执行（1,582 + 259，0 失败）。过滤模式匹配不到任何类时 Gradle 直接失败。

**架构守卫原型。** 主审在仓库外写了一个约 70 行的原型：逐行读 `import`，跳过注释，扫描 4 个生产根共 310 个 Kotlin 文件，用时 0.02 秒。

| 规则 | 命中 | 位置 |
|---|---|---|
| R1 应用的 service 包引用界面包 | 8 处 / 3 文件 | `AP/service/LocationSenderService.kt:24`；`AP/service/coordinator/ServiceConnectionRequests.kt:5`；`AP/service/coordinator/DeviceConnectionRequests.kt:9-14` |
| R2 公共库 remote/wifi 引用蓝牙 / 界面 / 应用 | 8 处 / 4 文件 | `CM/remote/wifi/WifiRemoteController.kt:5-6`、`WifiPreparationSummary.kt:3-4`、`SonyWifiBootstrap.kt:4-6`；`AM/remote/wifi/AndroidWifiRemote.kt:11` |
| R3 公共库 bluetooth 引用 remote/wifi | 11 处 / 3 文件 | `CM/bluetooth/session/QueuedBleGattPort.kt:8`、`CameraSessionRegistry.kt:6-8`、`CameraSessionOrchestrator.kt:30-36` |
| R4 公共库引用应用 | 0 | — |
| R5 公共库直接用 Android API | 35 处 / 12 文件；豁免 `androidMain` 与 `*.android.kt` 后 0 | 全部在允许的两类文件里 |
| R6 界面包直接引用系统蓝牙栈（`android.bluetooth` / `android.companion`） | 13 处 / 7 文件 | `AP/ui/AssociatedDevicesList.kt:3`；`AP/ui/pairing/PairingManager.kt:5-6`；`AP/ui/device/` 下的 `ScanForDevicesMenu.kt:4-5`、`DevicesScreen.kt:5`、`DeviceDetailViewModelFactory.kt:3`、`CameraDeviceManager.kt:4-6`、`AndroidDeviceDetailScreen.kt:4-6` |

原型的局限：只数 import，不认全限定名、别名与文件改名；所以 F-A07 的正式守卫要按完整语法扫描并在固定提交上重新生成逐键基线，F-A08 保留的契约键须逐条登记。

**六个发版自测**（在副本里逐个运行）：

| 脚本 | 退出码 | 场景 / 断言 | 耗时 |
|---|---|---|---|
| `scripts/release_version_code_test.sh` | 0 | 36 / 122 | 4.3 秒 |
| `scripts/release_local_env_test.sh` | 0 | 16 / 232 | 2.6 秒 |
| `scripts/release_github_test.sh` | 0 | 23 / 479 | 39.6 秒 |
| `scripts/release_version_inject_test.sh` | 0 | 10 / 40 | 0.4 秒 |
| `scripts/release_url_guard_test.sh` | 0 | 15 / 66 | 0.5 秒 |
| `scripts/release_assert_apk_test.sh` | 0 | 10 / 10 | 0.3 秒 |
| 合计 | 全 0 | 110 / 949 | 47.7 秒 |

跑完后副本的 `git status` 没有新增改动（自测不污染工作区）。加上 `scripts/verify_ui.sh`（约 4 秒，动效守卫自测 73 例），**全部自测串起来约 52 秒**，可以进统一检查命令。

**时间预算**（冷跑，依赖已在本地缓存）：

| 检查 | 命令 | 耗时 |
|---|---|---|
| 日常测试 + 打包 | `./gradlew :sharednew:testAndroidHostTest :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin`（`--rerun-tasks --no-build-cache`） | 1 分 27 秒 |
| 同上，逐任务 `--rerun`（热态） | 见第 7 节的 `daily` | 58 秒 |
| 加覆盖率报告 | 加 `koverXmlReport koverHtmlReport` | 1 分 43 秒（另列，不计入下行的合计） |
| UI 守卫 + 自测 | `scripts/verify_ui.sh` | 约 4 秒 |
| 发版自测 ×6 | 见上表 | 约 48 秒 |
| Lint | `./gradlew :app:lintDebug :sharednew:lint` | 约 1 分 25 秒（现有 25 个错误会让它失败） |
| 合计 | — | 约 3 分 45 秒 |

合计的口径：四任务冷跑 + UI 守卫 + 六个自测 + Lint 的**分项估算相加**，不是整套连跑的实测值；热态整套（含 Lint）的总耗时和增量场景的耗时都**没有测**。全新机器首次下载依赖的耗时另计，未实测。

**设备环境。** 仪器测试（app 66 项、sharednew 4 项、heif 4 项，源文件盘点数）尚无执行结果。电脑上有一台正在运行的模拟器，属于另一个项目，本方案没有在上面安装任何东西；设备测试须等 5.1 第 3 项的决定。

**尚未核实的事项**（执行到对应批次时第一次实跑要补上）：真机行为与仪器测试结果；正式架构守卫对全限定名、文件改名、平台工厂例外的逐键判定；`AndroidBleTransport` 在 Robolectric 里能做到哪一步；Kover 在全新环境下的兼容性；外部工具（漏洞扫描器）的可用性；全新机器从零下载依赖的构建。

**审计勘误。** 写方案期间核对源码，对审计报告做了四处更正（已同步改入 `docs/audit-2026-12.md`）：`>= 310` 是 9 个文件 11 处（原写 10 个文件）；单点保护是 13 处（原写 11 处，Q1、A2 也各只有 1 个测试）；待办里「报告 §」的引用有 8 行（原举例 4 行）；6 个页面根部的 `GlassBackground` 在已有窗口级宿主时只包内容容器，不产生第二层背景——「窗口根是唯一的背景」实际成立，问题只是 `AGENTS.md` 与计划文档的字面相反。

### 10.3 验收命令速查

| 目的 | 命令 | 通过表现 |
|---|---|---|
| 日常交付 | `scripts/check.sh` | 末行 `check: PASS`，两个测试任务真实执行 |
| 界面规约 | `scripts/verify_ui.sh` | `verify_ui: PASS` |
| 覆盖地图 | `./gradlew koverXmlReport koverHtmlReport` | 根报告非空 |
| 权限 / API 检查 | `./gradlew --continue :app:lintDebug :sharednew:lint` | 两模块零错误 |
| 依赖方向 | `scripts/architecture_guard.sh --strict` | 退出 0 |
| 设备 | 按 F-T05 对已授权的设备执行三个模块的任务 | 本轮三份非空报告、零失败 |
