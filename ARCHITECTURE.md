# 架构说明（ARCHITECTURE）

> 本文只记不随实现细节变化的部分：系统由什么组成、依赖朝哪个方向、资源归谁管、关键接缝在哪里。
> 行数、超时数值、界面组件、函数签名不写在这里。与代码不一致时以代码为准，并在同一次改动里修正本文。

## 1. 组成

| 部分 | 位置 | 职责 |
|---|---|---|
| 装配与 Android 服务 | `app/src/main/java/com/saschl/cameragps/` | `AppServices` 把各部件接起来，`MainActivity` 是入口。`service/` 承载前台定位服务 `LocationSenderService`、系统的伴随设备服务 `CameraDeviceCompanionService`、连接 / 断开 / 退出的裁决（`service/coordinator/`）和真正打开蓝牙的传输实现（`service/transport/`）。`ui/` 是设备页、配对、设置、关于与导航。 |
| 调试注入（仅调试包） | `app/src/debug/` | 虚拟相机与虚拟照片库，经主代码的两个接缝接入：`debug/DebugOverrides.kt` 里的 `DebugOverrides` 与 `service/transport/CameraBleTransport.kt` 里的 `CameraBleTransport`。release 包不编译这个源集，接缝加载不到实现。见 `docs/debug-virtual-camera.md`。 |
| 业务与共享界面 | `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/`（Android 专有部分在 `sharednew/src/androidMain/`） | `bluetooth/`：会话编排（连接 → 握手 → 认证 → 对时 → 写位置）、蓝牙遥控、定位包编码、状态汇集。`remote/wifi/`：索尼 Wi-Fi 协议（HTTP、PTP/IP）、连接与页面状态机、浏览、下载、取景。`database/`：Room 相机表与内存运行日志。`ui/`：共享的页面与组件（设备详情、照片浏览与遥控、设置、帮助、玻璃控件库、动效库）；应用自己的页面（设备总览、配对、关于、导航）在 `app/…/ui/`。 |
| 照片解码 | `heif/` | `HeifDecoder.java` 加自写 C++（`heif_jni.cpp`、`heif_decoder.cpp`），调用 git 子模块 libheif / libde265，把索尼 HEIF 照片解码成位图（入口是 `sharednew/src/androidMain/` 里的 `convertAndroidHeifToJpeg`）。ARW 不走这里：`sharednew/…/remote/wifi/SonyArwPreview.kt` 直接取出 ARW 文件里内嵌的 JPEG 预览。 |

## 2. 依赖方向

```
app ──► sharednew ──► heif
```

- 最后一条（sharednew → heif）只是 Android 上的解码接线，在 `sharednew/src/androidMain/`。
- 界面读状态、发用户意图；服务里的协调器裁决（谁要连接、何时断开、何时退出）；接口把业务和平台隔开：sharednew 声明接口，app 实现（见第 4 节）。
- sharednew 不引用 app；`sharednew/bluetooth/` 与 `sharednew/database/` 不引用界面。
- 当前三处已知的偏离。这是现状，不是目标；依赖守卫排在 `docs/audit-2026-12-plan.md` 的第 3 批（F-A07），结构整改排在第 6 批（F-A08、F-A09）：
  1. `remote/wifi` 与 `bluetooth` 互相依赖：会话登记表 `CameraSessionRegistry` 保存每台设备的 Wi-Fi 状态，而 `WifiRemoteController`、`SonyWifiBootstrap` 反过来引用会话类型。
  2. `app/service` 引用界面里的数据类型：`DeviceConnectionRequests`、`ServiceConnectionRequests`、`LocationSenderService` 从 `app/ui/` 与 `sharednew/ui/` 取连接回执、配对结果等类型。
  3. `remote/wifi` 引用界面的 `ImageBitmap`（取景帧）：commonMain 里有 8 个文件，`sharednew/src/androidMain/` 里还有 `AndroidCameraThumbnailDecoder.kt`。
- 审计时点的完整现状图与模块职责表见 `docs/audit-2026-12.md` 第 4 节；目标分层与依赖规则表见 `docs/audit-2026-12-plan.md` 第 3 节。
- 上述偏离由 `scripts/architecture_guard.sh` 守住（方案 F-A07；实现 `scripts/architecture_guard.py`，自测 `scripts/architecture_guard_test.sh`）。它逐词读四个生产源集（`app/src/main`、`app/src/debug`、`sharednew/src/commonMain`、`sharednew/src/androidMain`）的 package、import（含别名与星号）和代码里的全限定名（含字符串模板里的代码；注释与字符串不读），规则：R1 应用 `service` → 应用 `ui` 与公共库 `ui`；R2 公共库 `remote/wifi` → 公共库 `bluetooth`、公共库 `ui`、`androidx.compose`、应用；R3 公共库 `bluetooth` → 公共库 `remote/wifi`；R4 公共库 → 应用；R5 公共库 → `android.` / `java.` / `javax.`（`sharednew/src/androidMain/` 源集与 `*.android.kt` 文件豁免）；R6 应用 `ui` → `android.bluetooth`、`android.companion`；R7 应用 main 源集与公共库 → 只在 `app/src/debug` 声明的包。现有命中逐条登记在 `docs/architecture-guard-baseline.txt`（规则 ID | 源集 | 文件路径 | 目标完整限定符 | 次数）；第 3 点的图片 API 按具体类冻结（commonMain 8 个文件 14 处，`sharednew/src/androidMain/` 的 `AndroidCameraThumbnailDecoder.kt` 2 处），不开放整个界面框架。基线只允许下降：`--strict` 要求扫描结果与基线完全一致，`--update-baseline` 只做差集和减计数（当前树比基线多任何一处都拒绝更新），工作区的基线按（规则, 目标）合计不得高于 HEAD 里已提交的版本——手改基线放行新越界在提交前就会被拒绝，提交之后才出现的增量靠复审提交差异发现。修掉一处依赖时在同一次提交里下调或删除对应行；文件改名时手改路径。`--git-ref <提交>` 读该版本的源码复算，用于与审计原型对照。

## 3. 资源归谁管

**位置 → 相机（蓝牙）。** 前台定位服务 `LocationSenderService` 承载这条路径，部件由 `AppServices` 装配。`PlatformLocationSource`（实现 `LocationSource`）给出定位 → `LocationTransmissionManager` 按新鲜度与精度决定是否采用，并周期重发 → `LocationPacketBuilder` 编码 → `CameraSessionOrchestrator` 经传输层写进相机。有连接需求时，蓝牙与定位在后台继续：Home、锁屏、切换应用、划走任务卡都不主动断开。

**相机 Wi-Fi → 手机存储。** `WifiRemoteController` 是 Wi-Fi 会话的所有者：会话归属与代纪（owner / epoch）、前后台计时、后台下载最多保留多久，都在这里裁决。Android 专有的网络访问在 `sharednew/src/androidMain/`（`AndroidPtpIpConnection`、HTTP 传输，以及 `AndroidWifiRemote.kt` 里的工厂 `createAndroidWifiRemoteController`）；浏览与下载由 `SonyContentCatalog`、`SonyImageTransfer` 完成；落盘经 `CameraImageStore`（实现是 `AndroidCameraImageStore`），需要转码时走 heif。Wi-Fi 默认只在应用可见时保留；例外是已接受的单张或批量下载，它们在后台保留到任务结束。划走任务卡或在根页按返回是明确退出，下载也立即取消。完整规则与时限见 `AGENTS.md`「Android 后台与退出语义」。

**退出。** `AppExitGate` 给每次退出清理盖上有归属（owner）与代纪（epoch）的戳：旧 Activity 的迟到回调、已退休的退出流的迟到回调都被拒绝，新的连接请求可以取消尚未执行的退出。完整规则见 `AGENTS.md`「Android 后台与退出语义」。

## 4. 关键接缝与文档指针

下表路径里的省略号各代表一段固定的目录：`app/…/` 指 `app/src/main/java/com/saschl/cameragps/`，`app/src/debug/…/` 指 `app/src/debug/java/com/sasch/cameragps/`，`sharednew/…/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/`，`sharednew/src/androidMain/…/` 指 `sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/`。

| 接缝 | 声明 | 实现 | 说明 |
|---|---|---|---|
| `LocationSource` | `sharednew/…/bluetooth/location/LocationSource.kt` | `app/…/service/location/PlatformLocationSource.kt` | 平台无关的定位来源，新鲜度按单调时钟判断 |
| `BlePeripheralTransport`、`CameraBleTransport` | `sharednew/…/bluetooth/transport/BlePeripheralTransport.kt`；`app/…/service/transport/CameraBleTransport.kt` | `AndroidBleTransport`；调试包可换成 `VirtualCameraTransport` | 真正收发蓝牙字节。`DebugOverrides.createTransport` 决定用哪一个 |
| `CameraImageStore` | `sharednew/…/remote/wifi/SonyImageTransfer.kt` | `sharednew/src/androidMain/…/remote/wifi/AndroidCameraImageStore.kt` | 照片落盘与格式转换 |
| `DebugOverrides` | `app/…/debug/DebugOverrides.kt` | `app/src/debug/…/debug/RuntimeOverrides.kt` | 调试包的替换入口；release 里为空 |
| `AppExitGate` | `app/…/service/coordinator/AppExitGate.kt` | — | 退出清理的 owner / epoch 守卫；反例测试 `AppExitGateTest` |

其它文档（都在仓库里，点开即可）：

- Wi-Fi 架构与生命周期：[docs/wifi-architecture.md](docs/wifi-architecture.md)
- 蓝牙首次配对、建联与握手规格：[docs/design/ble-connection/README.md](docs/design/ble-connection/README.md)
- 调试虚拟相机：[docs/debug-virtual-camera.md](docs/debug-virtual-camera.md)
- 动效与动态背景：[docs/design/motion/README.md](docs/design/motion/README.md)
- 界面架构的所有者决定：[docs/ui-architecture-plan-2026-12.md](docs/ui-architecture-plan-2026-12.md) §0
- 规约（构建发版、后台与退出语义、组件库用法）：[AGENTS.md](AGENTS.md)
- 已决定的重大事项（只追加）：[DECISIONS.md](DECISIONS.md)；核心路径冒烟清单：[SMOKE_TESTS.md](SMOKE_TESTS.md)
