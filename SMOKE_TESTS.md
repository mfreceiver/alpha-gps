# 核心路径冒烟清单（SMOKE_TESTS）

> 每次改动之后，用这张清单回答一个问题：**「还能不能连上相机、写进位置、把照片拿到手；退出时会不会断错连接？」**
> 条目只在核心行为变化时修改，并与改动同一次提交。清单本身不记流水账：运行记录放在本机的记录文件里（见文末），脱敏后的结论按需要写进 `docs/todo.md`。

## 怎么用

- **每一条都有八个字段**：编号、业务承诺、前置（机型 / 系统 / 相机）、操作、可观察结果、是否可用虚拟设备、失败证据位置、什么时候跑。
- **结果写法**：`通过`、`失败`、`未运行`（写原因）；真机项由所有者豁免（`DECISIONS.md` D-032），结果栏写 `所有者豁免`（不再写 `待真机验证`）。D-061 本批次的自动 2 设备实跑也记 `所有者豁免`，模拟器行为和原生解码的设备结果不得记作通过。做了但系统没有真的触发（例如进程没有被回收）另标 `系统回收待验`。编译成功、零用例、设备离线都不算通过。
- **什么时候跑**（`DECISIONS.md` D-008、D-032、D-054、D-058、D-061）：
  - **自动 1**：批次交付前跑 `scripts/check.sh`，发版前跑 `scripts/check.sh --full`（开发过程中跑定向测试）。
  - **自动 2**：改到 Android 系统接缝、原生解码库、资源、测试运行器、相关核心功能，以及发版候选时，跑对应的设备自动测试。D-061 的 v0.17.3 至 v1.0.0 批次豁免实跑；每版仍须运行 `scripts/check.sh --full` 并编译仪器测试，批次结束后恢复本要求。
  - **真机 3 到 8（所有者豁免）**：2026-12-13 起所有者决定不做真机验证（`DECISIONS.md` D-032，取代 D-020）。真机 3 到 8 不再执行，记录统一写 `所有者豁免`；下表（原功能对应关系）与文末五场景索引仅保留备查，改到相关功能时按自动 2 的常规规定及 D-061 批次豁免执行对应测试（批末再统一跑自动 1）。
- **执行者不得为了让结果变成通过而修改所有者给的期望**（文末「所有者的验收样例」）。

| 改到哪一类功能（路径在 `ARCHITECTURE.md`） | 原对应真机项（已豁免，保留备查） |
|---|---|
| 蓝牙配对、建联、握手、对时、写位置（`sharednew/bluetooth/`、`app/service/`、`app/ui/pairing/`） | 3、7、8 |
| 相机 Wi-Fi 连接、浏览、下载、落盘（`sharednew/remote/wifi/`、`sharednew/ui/remote/`） | 4、6、7 |
| 遥控拍摄、快门、实时取景（`remote/wifi` 的遥控部分、`ui/remote`） | 5、6 |
| 退出、后台、前台服务、通知（`service/coordinator/`、`notification/`） | 6、7、8 |
| 发版候选 | 3 到 8 全部 |

## 清单

### 自动 1　日常检查

- **业务承诺**：电脑上能跑的测试都真实执行并通过，调试包能构建，设备测试能编译，界面、架构与 Lint 零错误守卫均通过。
- **前置**：JDK 21、Android SDK、NDK 与 CMake；具体版本与安装步骤见 [README.md](README.md) 的构建前置条件。不需要设备。
- **操作**：在仓库根目录运行 `scripts/check.sh`（默认：主机测试、release Kotlin 编译与各守卫；发版前加 `--full`，另含调试包、仪器测试编译与覆盖率报告）。
- **可观察结果**：末行是 `check: PASS (...)`（含 `architecture-guard` 与 `lint-gate`）；输出里有 `sharednew:testAndroidHostTest：N 个测试（本次执行）` 和 `app:testDebugUnitTest：N 个测试（本次执行）`（2026-12-05 的基线是 1,582 与 259），`verify_ui: PASS (2 guards, 2 self-tests)`，`architecture-guard: PASS (...)`，以及 `lint: PASS (errors=0, warnings=app N / sharednew M)`（2026-12-06 的告警基线为 app 40 / sharednew 15）。测试数应当只随测试的增减而变化；明显不对时要查原因。`scripts/check.sh --full` 另跑 `assembleDebug`、仪器测试编译与 Kover 覆盖率报告，并打印 `行覆盖：NN.NN%（a / b 行）`（只记录，见下面「覆盖率报告」）。
- **定位恢复补充**：`PlatformLocationSourceTest` 用假提供程序与虚拟调度验证停用切换、稳定恢复后的轮转、有限退避、撤权、旧回调隔离与停止清理，并以真实发送管理器验证撤权停发与恢复；`LocationSenderServiceLifecycleTest` 覆盖精确 AppOp 被拒、仅粗略授权、已有相机时的授权恢复及前台提升受限分类；`LocationTransmissionStateTest` 以真实 BLE 队列验证撤权后旧排队位置不能发送，另覆盖系统缓存仍有旧点和主线程回查前已恢复授权的情形；`RebootReceiverTest` 覆盖启动被拒、空回执及开关条件。
- **是否可用虚拟设备**：不需要设备。
- **失败证据位置**：失败时末行是 `check: FAIL (<哪一段> exit=<退出码>)`，输出里有该段的 `FAILED exit=N` 行，以及它打印的日志目录（名字以 `alphagps-check.` 开头；成功时自动删除，失败时保留）。退出码的含义：某一段自己失败时原样返回它的退出码；3 = 入口配置有误（例如有自测没登记）；4 = 测试证据不对（测试没有真实执行，或结果读不到、个数为 0）；5 = 命令成功了但日志没写进去（同时出现 `RECORD-FAILED`）。
- **什么时候跑**：批次交付前跑 `scripts/check.sh`，发版前跑 `scripts/check.sh --full`（开发过程中跑定向测试，见 D-058）。
- **覆盖率报告（只记录，不设门槛，`DECISIONS.md` D-009）**：由 `scripts/check.sh --full` 一起生成。报告在 `build/reports/kover/`（`report.xml` 与 `html/index.html`，不入库）。用它找「哪里还没被测到」，不追分数；基线数字见 `docs/audit-2026-12-plan.md` 第 10 节。

- **精度开关与存在事件**：默认关闭时保留原发送策略。开启后验证粗略授权、未知精度、30 米边界和超限提示。在蓝牙忙重试期间依次收到 10、50、20 米定位，第一笔不得补发。核对关闭限制后首个可用定位提示只发一次。直接调用设备存在事件入口，覆盖等待偏好时出现、消失、重现和双机关联隔离，系统实际派发另属设备验证。

#### 照片下载与本地历史（自动 1）

- 主机测试覆盖跨日选择和重试累计、单文件失败绑定、原件格式、取消与目录代次；清空本地历史后只保留本会话保存标记。换卡或物理卡、数据库身份缺失时不得恢复记录。
- 在目录加载时重复打开，确认首个已接受请求仍能显示日期。照片发布后取消历史写入，已保存照片仍计成功且退出不等待历史查询。
- 模拟观察器注册或查询挂起，验证两秒后图库仍能打开，清空记录不等待媒体查询。模拟相册新增无关照片、删除已恢复照片、媒体库重建后复用行号和代次、回前台。删除后复核超时应允许普通下载，保留本次会话的保存标记。明确行号时只查询相关媒体，无法确定行号时重新核验已恢复记录。清空历史或观察器失效后，迟到的查询不得恢复旧标记。
- 验证十万项目录的后台身份匹配、取消与旧代次隔离；已保存的 JPG+RAW 在「每次询问」下重新下载时可分别提交 JPG、RAW 或全部原件。历史默认关闭，仅保存在本机；设备结果按 D-032 / D-061 豁免记录。

#### 通信失流、取景与预览（自动 1）

- `PtpIpCommandQueueTest`、`PtpIpEventMonitorTest`、`PtpIpSessionOpenerTest`、`AndroidPtpIpConnectionTest` 与 `SonyWifiSessionTest` 覆盖畸形帧、超时读丢片、事件失流、网络先失联与 EOF：立即释放等待者（含交接窗口），排队动作不发送；关闭异常不重复尝试，失流或握手失败、超时时一个物理关闭阻塞不妨碍另一通道关闭和有界退出，旧清理不影响用户重连后的新会话，握手错误分类与取消保留。正常关闭及在线握手取消仍等待两通道清理，等待中失联可有界退出；`IndependentPhase5HandshakeProbe` 覆盖租约释放顺序、握手超时、迟到 socket 隔离以及原始 socket 关闭阻塞时的在线取消和后续失联。`AutomaticWifiRemoteConnectorTest` 与 `Phase5BoundaryProbe` 另覆盖自动请求 Ready 后立即失联、交付前失联、事件流异常、握手和初始化中失联、主动取消与延迟返回的连接、退出和模式切换中失联、原始 TCP 建连失败后的阻塞关闭；`Phase5SelectedTcpReviewProbe` 覆盖所选网络失联时 TCP 建连阻塞与租约释放，`AndroidCameraConnectionFailureTest` 覆盖快速关闭异常保留；TCP 使用真实 IO 与真实时间同步。
- `SonyLiveViewFrameDecoderTest`、`SonyLiveViewStreamTest`、`CameraHttpTransportTest` 覆盖碎片、填充、读取块所有权与慢消费者丢帧顺序；`PreviewDecodeTest` 和 `WifiRemoteDownloadTest` 覆盖预览取消、原生并发上限、旧图隔离与缩略图暂停归零。下载、历史、跳过及持久集合回归继续运行。
- 用 `:heif:externalNativeBuildDebug :heif:compileDebugAndroidTestSources` 编译双 ABI JNI 和 HEIF 仪器测试；仅编译不证明原生取消运行时行为或真实相机兼容性。设备测试仍按 D-032 豁免。

#### 位置状态与通知（自动 1，D-062）

- 用主机测试模拟两台相机握手完成、尚无定位、拿到定位、分别成功和失败。清单与详情只显示各自的回执，通知不能把第二台也计为成功。联动关闭时显示相机的报告，保留 BLE 发送尝试。
- 让定位超过发送有效期，随后恢复。过期时保留上次回执时间，恢复后等待本轮写入，定位变化均不得触发断连渠道。再让两台相机依次断开，确认提醒按真实连接变化触发，最后一台断开后回到等待连接。同一轮调度内让同一台相机断开再重连，确认只发一次独立提醒，常驻通知保持已连接。多机确认数不变时，失败与联动关闭也应刷新。通知渠道禁用与服务销毁的原有测试仍须通过。
- 让已启动的位置写入超时，确认仅仍持有该操作的旧 GATT 会被关闭。旧回调不能确认新位置，已回调、未发起或已换连接时不得误关。另测写入中相机正常掉线，仍有连接需求时保留自动重连机会，手动断开后不能自行重连。替换连接再次无应答时不创建第三个句柄。只有匹配的位置写入成功才恢复该机的自动替换机会。

### 自动 2　设备自动测试

- **业务承诺**：需要真实 Android 系统的测试（界面仪器测试、原生解码）在设备上实际安装并运行过。
- **前置**：一台已解锁的设备或模拟器。调试包同时含 arm64-v8a 与 x86_64 两种 ABI，arm64 手机和 x86_64 模拟器都能装。**共用模拟器按它所属项目的使用纪律执行**（纪律原文在那个项目的本机资料里，不入库）：先向它的管理脚本查状态，确认空闲再用；所有 adb 设备命令都显式写 `-s <串号>`，不用 `-e`、`-d`，也不用不带设备参数的命令；不执行 `adb kill-server`、`adb disconnect`；Gradle 设备测试一律带 `ANDROID_SERIAL=<串号>`；本机同一时刻只跑一个模拟器；是自己启动的，用完就关，是别人启动的，用完不去关；局域网里的其它设备一律不碰。**设备上如果装有同包名的旧版本（正式包或以前的调试包），Gradle 的设备测试会用本次调试包覆盖它，并在测试结束后卸载，旧版本里的数据会随之丢失**；需要保留时先问所有者（2026-12-05 第一次实跑时就覆盖并卸载了共用模拟器上原有的安装）。开始前用 `adb -s <串号> shell getprop ro.build.version.sdk` 与 `adb -s <串号> shell getprop ro.product.cpu.abi` 记录 API 级别与 ABI。
- **操作**（`<串号>` 换成那台共用模拟器的串号；AGP 9.4.1 的任务级 `--serial` 会在 `DeviceProviderInstrumentTestTask.getFilteredDevices` 对不可变集合调用 `remove` 抛 `UnsupportedOperationException`，前置收权任务已明确拒绝它，选设备一律通过 `ANDROID_SERIAL`。两条规矩：**同一台设备同一时刻只跑一个设备测试**——两个检出同时跑会让 instrumentation 启动失败，而 Gradle 仍退出 0；**Gradle 退出 0 不等于测试执行过，退出 0 之后仍须过守卫**）：

每条命令都按「标记起点 → 跑 Gradle → 过守卫」三步执行（以下 `STAMP` 用临时文件，完事后删掉即可）。按类筛选时 `-Pandroid.testInstrumentationRunnerArguments.class=<全限定类名>` **只能写一个类**：AGP 的 `android-test-engine`（`AndroidTestConfiguration`）按逗号拆分 `android-test.instrumentation-args`，写成 `class=A,B` 时后面的 `B` 无 `=` 会被静默丢弃、只跑 `A` 且 Gradle 仍退出 0；要跑多个类时拆成多次独立运行，每次只传一个类并分别带 `--class` 过守卫：

```bash
STAMP=$(mktemp) && trap 'rm -f -- "$STAMP"' EXIT

touch "$STAMP" \
  && ANDROID_SERIAL=<串号> ./gradlew --no-daemon --rerun-tasks :app:connectedDebugAndroidTest \
  && python3 scripts/device_test_results_guard.py --module app --results app/build/outputs/androidTest-results/connected/debug --since "$STAMP" --serial <串号>

touch "$STAMP" \
  && ANDROID_SERIAL=<串号> ./gradlew --no-daemon --rerun-tasks :sharednew:connectedAndroidDeviceTest \
  && python3 scripts/device_test_results_guard.py --module sharednew --results sharednew/build/outputs/androidTest-results/connected/androidMain --since "$STAMP" --serial <串号>

touch "$STAMP" \
  && ANDROID_SERIAL=<串号> ./gradlew --no-daemon --rerun-tasks :heif:connectedDebugAndroidTest \
  && python3 scripts/device_test_results_guard.py --module heif --results heif/build/outputs/androidTest-results/connected/debug --since "$STAMP" --serial <串号>

# 额外：用相机原图样本跑照片解码（样本只在本机，见 DECISIONS.md D-011）；样本不在时这一条不跑
if test -f sharednew/src/cameraImageTest/fixtures/sony/manifest.json; then
  touch "$STAMP" \
    && ANDROID_SERIAL=<串号> ./gradlew --no-daemon --rerun-tasks -PsonyImageFixtures=sharednew/src/cameraImageTest/fixtures/sony :sharednew:connectedAndroidDeviceTest \
    && python3 scripts/device_test_results_guard.py --module sharednew --results sharednew/build/outputs/androidTest-results/connected/androidMain --since "$STAMP" --serial <串号> --class com.sasch.cameragps.sharednew.remote.wifi.SonyCameraImageFixtureTest
fi
```

- **可观察结果**：每个模块都有守卫输出的通过摘要行（`device-test-results-guard: PASS (...)`，含文件数、`tests` / `failures` / `errors` / `skipped`、按类核对结果与 XML 时间），记录提交号、命令、API 级别、ABI、测试总数 / 跳过 / 失败、耗时，以及原图样本是否到位。带样本的那次运行，守卫的 `--class` 核对必须通过且报告里包含 `SonyCameraImageFixtureTest` 的用例，才说明样本真的被执行了；样本不在本机时那一条记 `未运行（实拍样本未跑）`。报告位置用下面这条命令找：
  `find app/build sharednew/build heif/build -type f \( -name 'TEST-*.xml' -o -name index.html \) -path '*connected*'`
- **基线与判定**：
  - **2026-12-05 首次基线**（共用模拟器，Android 15 / API 35 / x86_64，提交 `d320f8b4`，应用代码与审计时相同）：`app` 66 个测试 7 个失败；`sharednew` 不带样本全过（被后一次覆盖未留计数）；`heif` 4 个全过；`sharednew` 带样本 1,024 个 2 个失败（`SonyCameraImageFixtureTest` 找不到 `libalpha_heif.so`）。
  - **7 + 2 个失败的逐条分类与处置**（F-T05）：
    1. `AdaptiveLayoutTest.longCameraNameWrapsWithLargeText`：测试自身问题（断言早于两行省略设计，`f4663e77` 改为核对两行与省略号）。
    2. `DeviceReviewFeedbackTest.emptyListExpandsPreviouslyScrolledToolbar`：模拟器密度与测试自身问题（像素阈值未随密度换算，`07f447ec` 改用 dp）。
    3. `WifiSettingsFeedbackTest.vpnSettingsFailureIsReportedByBothPurposes`：测试自身问题（同一 Activity 二次装配，`274e7cb5` 拆成各自成例）。
    4. `TransmissionNotificationTest.blockedDisconnectAlertsStillUpdateCountsAndRestoreWaiting`：测试自身问题（期望表早于单机通知设计，`c42713c4` 按单机与双机核对）。
    5. `AlphaNavDisplayTest.pendingFlightSnapsAndHoldsTheCommittedDestinationUntilFallback`、`matchedTitleSnapsTheStackAndOwnsTheLockUntilItLands`：测试自身问题（夹具文本无字号、返回滑动晚一帧挂载，`33c309a6`、`ed7e2626` 补字号并等待挂载）。
    6. `LocationPermissionBoxTest.foregroundGrantRequiresSeparateBackgroundAccess`：模拟器环境前置问题（复用覆盖安装保留了先前授予的后台定位权限，测试内自我收权会触发 AOSP `killUid`；由 `app:revokeBackgroundLocationBeforeDeviceTests` 在设备测试前通过 `scripts/revoke_background_location_for_device_tests.py` 显式收回授权，`ae505309`、`4880ac11`、`ad00ee4e`、`cf1daae7`、`2ebf2b11`、`9ba7c3f9`）。
    7. `sharednew` `SonyCameraImageFixtureTest`（2 个失败）：构建配置问题（KMP 编译未请求构建类型，原生解码库落入仅含 arm64 的变体；`7a5296f5`、`90649dcf` 修正）。
  - **2026-12-06 第 2 批清零实跑**（共用模拟器，Android 15 / API 35 / x86_64，提交 `9ba7c3f9`）：四条命令全部退出 0、0 失败——`:app:connectedDebugAndroidTest` 67 项 0 败（117 s）、`:sharednew:connectedAndroidDeviceTest`（不带样本）1,069 项 0 败（68 s）、`:heif:connectedDebugAndroidTest` 4 项 0 败（13 s）、`:sharednew:connectedAndroidDeviceTest -PsonyImageFixtures=…` 1,071 项 0 败（74 s，含 `SonyCameraImageFixtureTest` 2 个用例）。反向验证：将 `LocationPermissionBoxTest` 的 `PERMISSION_DENIED` 改为 `PERMISSION_GRANTED` 后 `:app:connectedDebugAndroidTest` 返回非零且 XML 报告含该失败用例；还原后重跑通过。自动 2 现已通过（待办 #93 关闭）。
- **是否可用虚拟设备**：可以。模拟器没有蓝牙和相机，只能覆盖不依赖它们的部分；共用模拟器的使用已获所有者同意（`DECISIONS.md` D-010），并按它所属项目的纪律使用（见前置）。
- **失败证据位置**：守卫输出的拒绝行（`device-test-results-guard: FAIL (...)`），以及上面找到的 XML 与 HTML 报告；本机保留失败用例和脱敏后的 logcat 片段，不上传整份设备日志。
- **什么时候跑**：见「怎么用」。

### 真机 3　新设备首次建联、对时、写位置

- **业务承诺**：一台没配对过的相机也能连上，并且位置和时间写得进去。
- **前置**：手机与相机。机身启用位置关联功能及它支持的时间同步方式（菜单名称以实机为准，实测后回填这里）；手机已授予权限。先在系统的蓝牙设置里取消配对（或换一台没配对过的相机），再开始。记下机型与固件版本。
- **操作**：在应用里完成首次配对与建联 → 等到一次有效定位和对时回执 → 拍一张新照片。
- **可观察结果**：机身显示已连接；相机的时钟与手机当地时间一致（在观察得到的精度内）；新照片的时间正确；抽查照片的位置信息，南纬 / 北纬、东经 / 西经与测试地点相符。记下机型、同步结果与误差，不保存精确坐标。机身没有对时能力时记「不适用」，并换一台支持的机身。
- **是否可用虚拟设备**：否。调试包的虚拟相机只能验证流程，不能代替机身行为。
- **失败证据位置**：应用内运行日志（设置 → 帮助与诊断 → 运行日志）里这次连接的尝试摘要；`DECISIONS.md` D-002 规定日志里不出现坐标。
- **什么时候跑**：已由所有者豁免（D-032），不再执行（原触发条件：改到蓝牙配对、建联、对时、定位；发版候选）。

### 真机 4　浏览照片并下载；返回后再进入能重新连上

- **业务承诺**：能打开相册、下载照片到手机；离开照片页面再回来时，Wi-Fi 能重新拉起。
- **前置**：手机与相机，相机 Wi-Fi 已开启，相机里至少有两天的照片和一个还没保存过的文件。
- **操作**：经蓝牙拉起相机的 Wi-Fi → 打开相册，切换缩略图与预览 → 选一个尚未保存的文件下载 → 再选一次同一个文件 → 用系统返回回到设备页 → 再次进入传输界面。
- **可观察结果**：下载的文件出现在系统相册，打开后尺寸、方向、拍摄时间正确；同一个文件再选一次，按现有的跳过规则处理；返回设备页后再次进入时，不用手动干预就能重新连上 Wi-Fi 并看到照片。
- **是否可用虚拟设备**：否。调试包的虚拟照片库只能看浏览流程，没有真实的 Wi-Fi 握手。
- **失败证据位置**：应用内运行日志里这次 Wi-Fi 会话的记录。
- **什么时候跑**：已由所有者豁免（D-032），不再执行（原触发条件：改到相机 Wi-Fi 连接、浏览、下载；发版候选）。

### 真机 5　遥控拍摄

- **业务承诺**：能遥控按下快门，而且只拍一张；退出后再进入还能用。
- **前置**：手机与相机，相机启用遥控。
- **操作**：进入遥控界面 → 等到实时取景出现 → 触发一次快门 → 退出页面 → 再次进入遥控界面。
- **可观察结果**：相机里实际新增一张照片，没有重复触发；退出后再进入时取景重新出现，设备仍可继续使用。
- **是否可用虚拟设备**：否。
- **失败证据位置**：应用内运行日志里这次遥控会话的记录。
- **什么时候跑**：已由所有者豁免（D-032），不再执行（原触发条件：改到遥控、快门、取景；发版候选）。

### 真机 6　后台时保留下载、不留连接

- **业务承诺**：退到后台时，没有下载的 Wi-Fi 会话结束；正在进行的下载完整保留，做完就释放。
- **前置**：手机与相机，有蓝牙连接需求，相机里有可批量下载的照片。
- **操作**：分两次做。第一次：打开相册但不下载，按 Home、锁屏、切换到别的应用。第二次：新开一次会话，接受批量下载后立刻按 Home，等它跑完再回到应用。
- **可观察结果**：第一次，Wi-Fi 会话结束，蓝牙与定位照常。第二次，整个下载任务保留，不因为退到后台而中断。结果分两种写：全部成功时，所有文件都保存成功；中途有文件失败或被用户取消时，失败的文件不留下半成品，其余已完成的文件保留。两种情况下，任务结束之后如果应用还在后台，Wi-Fi 会话都自动释放；回到前台不会重开已经结束的会话。后台最长保留 30 分钟（这一条由电脑上的虚拟时钟测试守住，真机不必等满）。
- **是否可用虚拟设备**：后台时长的规则可以；「相机会不会断开」不行。
- **失败证据位置**：应用内运行日志；电脑上的 `BackgroundWifiPolicyTest`、`WifiRemoteControllerTest` 结果。
- **什么时候跑**：已由所有者豁免（D-032），不再执行（原触发条件：改到 Wi-Fi 生命周期、下载、前后台切换；发版候选）。

### 真机 7　明确退出立即取消；主动断开不复活

- **业务承诺**：划走任务卡或在根页按返回是明确退出，下载会立即取消；蓝牙与定位不受影响。用户主动断开的设备不会自己连回来。
- **前置**：手机与相机，相机里有可下载的照片。
- **操作**：分三次做。第一次：下载进行中划走任务卡。第二次：下载进行中在根页按返回。第三次：独立做一次——在设备页点「断开」并确认，然后让设备重新出现（例如关开一次相机）。
- **可观察结果**：前两次，Wi-Fi 下载立即取消，未提交的文件被清理；蓝牙与定位按原有需求继续，前台服务没有被主动关闭。第三次，设备再次出现时不会把已断开的设备重新连上。
- **是否可用虚拟设备**：退出时序的规则可以；「断开不复活」的整机行为不行。
- **失败证据位置**：应用内运行日志；电脑上的 `AppExitGateTest`。
- **什么时候跑**：已由所有者豁免（D-032），不再执行（原触发条件：改到退出、后台、前台服务、断开；发版候选）。

### 真机 8　进程被回收后按保存的意图恢复

- **业务承诺**：系统回收进程之后，应用按之前保存的意图恢复，不会重开旧的 Wi-Fi 会话，也不会在没授权时启动定位服务。
- **前置**：测试手机。分别在「设备已断开」与「设备已启用」两种状态下各做一次。
- **操作**：让进程重建（在系统设置里强行停止，或等系统回收），再次进入应用或触发一次设备出现。
- **可观察结果**：按保存的意图恢复连接状态；旧的 Wi-Fi 会话不会自动重开；没有授予定位权限时不崩溃，也不错误地启动定位前台服务。如果系统没有真的回收进程，记下用了什么办法重建，并另标 `系统回收待验`。强行停止应用有额外的系统语义，不能据此声称已测过低内存回收。
- **是否可用虚拟设备**：部分可以（进程重建的流程）；系统实际回收不行。
- **失败证据位置**：应用内运行日志；「意图保存在设备上」这一步的规则由设备测试 `DeviceConnectionIntentRoomTest` 检查。
- **什么时候跑**：已由所有者豁免（D-032），不再执行（原触发条件：改到设备状态保存、开机重连、服务启动；发版候选）。

## 所有者的验收样例

所有者 2026-12-05 给出的两条（原话，登记在 `docs/audit-2026-12-plan.md` 5.4）。所有者只给了这两条；清单里其余条目是执行者按审计与方案拟定的，所有者可以随时增删或修改。这两条描述的是担心会出问题的地方，对应到上面的条目如下；对应条目的操作与可观察结果里已经写入。

| 所有者原话 | 对应条目 |
|---|---|
| 「无法正常建联，尤其是新设备。」 | 真机 3（首次建联） |
| 「通过蓝牙拉起WiFi连接传输照片，随后返回设备页面，再次进入传输或遥控界面，担心WiFi连接未能成功再次拉起。」 | 真机 4、真机 5（返回后再进入） |

执行者不得修改这两条期望。所有者已说明（2026-12-05，`DECISIONS.md` D-020）：这两条说的是**担心改动之后会出问题**，现在的版本是正常的。所以它们是回归防线——结构调整之前先有对应的自动测试或冒烟记录，之后每一批都要保持通过；不需要当作现存的缺陷去修。

## 真机合并验证索引（五场景）

> 2026-12-13 起不再执行（`DECISIONS.md` D-032），保留备查。

为减少反复拆装连接，上面「真机 3 到 8」以及 `docs/todo.md` 里的真机观察项，可以按以下五个连贯场景在一次集中时段内完成（建议以 B5 候选提交为测试版本，优先保证 B6 硬门槛所需的真机 6、7 及配对/移除所需的真机 3、5）：

| 场景 | 操作顺序 | 覆盖的冒烟与待办 | 最小证据 |
|---|---|---|---|
| ① 首次配对与建联 | 未配对相机首次建联、定位、对时、拍照；另做受控等待验证约 60 s 重读、重试与唯一失败提示 | **真机 3**，#72、#101、#75 | 手机/系统、机型/固件、一次成功记录、等待时长、照片时间与位置半球/方向 |
| ② 照片浏览、重试与重入网 | 蓝牙拉起 Wi-Fi，先拒后授权限，测连接中取消/Back、卡外触摸与失败重试；浏览两天照片、预览/缩放/抽屉、下载与重复下载、返回再进入自动重连 | 真机 4，#70、#71、#73、#85，B4 自动入网 | 连接重试与照片飞行各一段短录屏、下载/重复处理、方向与二次入网结果 |
| ③ 遥控与视觉/性能 | 从传输回设备页再进遥控，实时取景、单击与长按快门、EV 与拨盘还焦、退出重进；顺带测触感两态、全页侧滑与 Haze、2× 字号与关于页入口、背景降档 | **真机 5**，#71、#65、#73、#76、#77、#85 | 实增照片数、拨盘原始/显示值、触感两态、页面录屏、帧统计与 `AlphaScene` 异常摘要 |
| ④ 后台下载与明确退出 | 无下载 Home/锁屏/切应用；接受批量下载后 Home 至完成/取消/失败；下载中划卡；下载中抵达真实根页 Back；主动断开后开关相机 | **真机 6、7（B6 核心硬门槛）**，#65、#70、#103 | 每项单独结果、Wi-Fi 释放时机、已完成/残留行、BLE/GPS 与前台服务状态、断开不复活 |
| ⑤ 权限撤回与进程重建 | 连接并传输中撤回再重授「附近的设备」权限并手动重连；已启用与主动断开两态重建进程；删除再配对 | 真机 8，#104、#102、#72，B6 后续回归 | 是否系统杀进程、异常与退休次数、重连结果、旧 Wi-Fi 不重开、意图恢复 |

**三处容易产生假通过的核对点**：
- **下载页拦截 Back vs 根页 Back**：下载进行中 `WifiRemoteScreen` 会拦住离开图库，只有实际到达 `MainActivity` 根退出入口才会触发根页 Back 清理；如当前操作路径在下载中无法到达根页，记为「未触发，根页退出待验」，不按拦截结果判通过。
- **撤权后系统杀进程 vs 进程内保护**：关闭权限若被系统直接结束进程，照实记系统行为与重授权后的恢复结果，进程内 GATT 撤权保护另记待验；强行停止同样不能替代低内存系统回收。
- **背景帧率按设备档位分档**：普通设备验证 20 → 12 → 0，低内存设备默认上限 12 fps 只验证 12 → 0，未自然触发的降档或恢复如实标注。

## 运行记录

记录放在本机、仓库之外，例如 `~/notes/alphagps-smoke-runs.md`（不入库）。每一轮一张表：

| 条目 | 提交号 | 构建类型（debug / release） | 日期 | 手机机型与系统版本 | 相机机型与固件 | 结果 | 现象与证据位置 |
|---|---|---|---|---|---|---|---|
| 自动 1 | | debug | | — | — | | |
| 自动 2 | | debug | | | — | | |
| 真机 3 | | | | | | | |

不写精确坐标、Wi-Fi 名称或密码。某一轮没做的自动条目照实写 `未运行`（写原因），不留空；D-061 本批次免跑的自动 2 记 `所有者豁免`，不得记为通过；真机项自 2026-12-13 起统一写 `所有者豁免`（D-032），不再写 `待真机验证`。
