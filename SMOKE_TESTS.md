# 核心路径冒烟清单（SMOKE_TESTS）

> 每次改动之后，用这张清单回答一个问题：**「还能不能连上相机、写进位置、把照片拿到手；退出时会不会断错连接？」**
> 条目只在核心行为变化时修改，并与改动同一次提交。清单本身不记流水账：运行记录放在本机的记录文件里（见文末），脱敏后的结论按需要写进 `docs/todo.md`。

## 怎么用

- **每一条都有八个字段**：编号、业务承诺、前置（机型 / 系统 / 相机）、操作、可观察结果、是否可用虚拟设备、失败证据位置、什么时候跑。
- **结果只有四种写法**：`通过`、`失败`、`未运行`（写原因）、`待真机验证`。做了但系统没有真的触发（例如进程没有被回收）另标 `系统回收待验`。编译成功、零用例、设备离线都不算通过。
- **什么时候跑**（`DECISIONS.md` D-008）：
  - 自动 1：每次改动交付前。
  - 自动 2：改到 Android 系统接缝、原生解码库、资源、测试运行器时，以及发版候选。
  - 真机 3 到 8：改到相关功能时，以及发版候选。对应关系见下表。需要手机和相机的真机项由所有者安排时间执行（`DECISIONS.md` D-020）；执行者拿不到设备时照实写 `待真机验证`，不写通过。
- **执行者不得为了让结果变成通过而修改所有者给的期望**（文末「所有者的验收样例」）。

| 改到哪一类功能（路径在 `ARCHITECTURE.md`） | 至少要跑的真机项 |
|---|---|
| 蓝牙配对、建联、握手、对时、写位置（`sharednew/bluetooth/`、`app/service/`、`app/ui/pairing/`） | 3、7、8 |
| 相机 Wi-Fi 连接、浏览、下载、落盘（`sharednew/remote/wifi/`、`sharednew/ui/remote/`） | 4、6、7 |
| 遥控拍摄、快门、实时取景（`remote/wifi` 的遥控部分、`ui/remote`） | 5、6 |
| 退出、后台、前台服务、通知（`service/coordinator/`、`notification/`） | 6、7、8 |
| 发版候选 | 3 到 8 全部 |

## 清单

### 自动 1　日常检查

- **业务承诺**：电脑上能跑的测试都真实执行并通过，调试包能构建，设备测试能编译，界面、架构与 Lint 零错误守卫均通过。
- **前置**：JDK 21、Android SDK、NDK 与 CMake。具体版本与安装步骤排在《改进方案》F-E07（补 README 的前置条件）；在那之前以 `gradle/gradle-daemon-jvm.properties`、`app/build.gradle.kts` 与 `heif/build.gradle.kts` 里写的为准。不需要设备。
- **操作**：在仓库根目录运行 `scripts/check.sh`。
- **可观察结果**：末行是 `check: PASS (...)`（含 `architecture-guard` 与 `lint-gate`）；输出里有 `sharednew:testAndroidHostTest：N 个测试（本次执行）` 和 `app:testDebugUnitTest：N 个测试（本次执行）`（2026-12-05 的基线是 1,582 与 259），`verify_ui: PASS (2 guards, 2 self-tests)`，`architecture-guard: PASS (...)`，以及 `lint: PASS (errors=0, warnings=app N / sharednew M)`（2026-12-06 的告警基线为 app 40 / sharednew 15）。测试数应当只随测试的增减而变化；明显不对时要查原因。Gradle 测试后还会打印一行 `行覆盖：NN.NN%（a / b 行）`（只记录，见下面「覆盖率报告」）。
- **是否可用虚拟设备**：不需要设备。
- **失败证据位置**：失败时末行是 `check: FAIL (<哪一段> exit=<退出码>)`，输出里有该段的 `FAILED exit=N` 行，以及它打印的日志目录（名字以 `alphagps-check.` 开头；成功时自动删除，失败时保留）。退出码的含义：某一段自己失败时原样返回它的退出码；3 = 入口配置有误（例如有自测没登记）；4 = 测试证据不对（测试没有真实执行，或结果读不到、个数为 0）；5 = 命令成功了但日志没写进去（同时出现 `RECORD-FAILED`）。
- **什么时候跑**：每次改动交付前。
- **覆盖率报告（只记录，不设门槛，`DECISIONS.md` D-009）**：由同一条命令一起生成，每次都重算。报告在 `build/reports/kover/`（`report.xml` 与 `html/index.html`，不入库）。用它找「哪里还没被测到」，不追分数；基线数字见 `docs/audit-2026-12-plan.md` 第 10 节。

### 自动 2　设备自动测试

- **业务承诺**：需要真实 Android 系统的测试（界面仪器测试、原生解码）在设备上实际安装并运行过。
- **前置**：一台已解锁的设备或模拟器。调试包同时含 arm64-v8a 与 x86_64 两种 ABI，arm64 手机和 x86_64 模拟器都能装。**共用模拟器按它所属项目的使用纪律执行**（纪律原文在那个项目的本机资料里，不入库）：先向它的管理脚本查状态，确认空闲再用；所有 adb 设备命令都显式写 `-s <串号>`，不用 `-e`、`-d`，也不用不带设备参数的命令；不执行 `adb kill-server`、`adb disconnect`；Gradle 设备测试一律带 `ANDROID_SERIAL=<串号>`；本机同一时刻只跑一个模拟器；是自己启动的，用完就关，是别人启动的，用完不去关；局域网里的其它设备一律不碰。**设备上如果装有同包名的旧版本（正式包或以前的调试包），Gradle 的设备测试会用本次调试包覆盖它，并在测试结束后卸载，旧版本里的数据会随之丢失**；需要保留时先问所有者（2026-12-05 第一次实跑时就覆盖并卸载了共用模拟器上原有的安装）。开始前用 `adb -s <串号> shell getprop ro.build.version.sdk` 与 `adb -s <串号> shell getprop ro.product.cpu.abi` 记录 API 级别与 ABI。
- **操作**（`<串号>` 换成那台共用模拟器的串号；AGP 9.4.1 的任务级 `--serial` 会在 `DeviceProviderInstrumentTestTask.getFilteredDevices` 对不可变集合调用 `remove` 抛 `UnsupportedOperationException`，前置收权任务已明确拒绝它，选设备一律通过 `ANDROID_SERIAL`）：

```bash
ANDROID_SERIAL=<串号> ./gradlew --no-daemon --rerun-tasks :app:connectedDebugAndroidTest
ANDROID_SERIAL=<串号> ./gradlew --no-daemon --rerun-tasks :sharednew:connectedAndroidDeviceTest
ANDROID_SERIAL=<串号> ./gradlew --no-daemon --rerun-tasks :heif:connectedDebugAndroidTest
# 额外：用相机原图样本跑照片解码（样本只在本机，见 DECISIONS.md D-011）；样本不在时这一条不跑
test -f sharednew/src/cameraImageTest/fixtures/sony/manifest.json \
  && ANDROID_SERIAL=<串号> ./gradlew --no-daemon --rerun-tasks -PsonyImageFixtures=sharednew/src/cameraImageTest/fixtures/sony :sharednew:connectedAndroidDeviceTest
```

- **可观察结果**：每个模块都有本轮的非空报告，记录提交号、命令、API 级别、ABI、测试总数 / 跳过 / 失败、耗时，以及原图样本是否到位。带样本的那次运行，报告里必须有 `SonyCameraImageFixtureTest` 的用例，才说明样本真的被执行了；样本不在本机时那一条记 `未运行（实拍样本未跑）`。报告位置用下面这条命令找：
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
- **失败证据位置**：上面找到的 XML 与 HTML 报告；本机保留失败用例和脱敏后的 logcat 片段，不上传整份设备日志。
- **什么时候跑**：见「怎么用」。

### 真机 3　新设备首次建联、对时、写位置

- **业务承诺**：一台没配对过的相机也能连上，并且位置和时间写得进去。
- **前置**：手机与相机。机身启用位置关联功能及它支持的时间同步方式（菜单名称以实机为准，实测后回填这里）；手机已授予权限。先在系统的蓝牙设置里取消配对（或换一台没配对过的相机），再开始。记下机型与固件版本。
- **操作**：在应用里完成首次配对与建联 → 等到一次有效定位和对时回执 → 拍一张新照片。
- **可观察结果**：机身显示已连接；相机的时钟与手机当地时间一致（在观察得到的精度内）；新照片的时间正确；抽查照片的位置信息，南纬 / 北纬、东经 / 西经与测试地点相符。记下机型、同步结果与误差，不保存精确坐标。机身没有对时能力时记「不适用」，并换一台支持的机身。
- **是否可用虚拟设备**：否。调试包的虚拟相机只能验证流程，不能代替机身行为。
- **失败证据位置**：应用内运行日志（设置 → 帮助与诊断 → 运行日志）里这次连接的尝试摘要；`DECISIONS.md` D-002 规定日志里不出现坐标。
- **什么时候跑**：改到蓝牙配对、建联、对时、定位；发版候选。

### 真机 4　浏览照片并下载；返回后再进入能重新连上

- **业务承诺**：能打开相册、下载照片到手机；离开照片页面再回来时，Wi-Fi 能重新拉起。
- **前置**：手机与相机，相机 Wi-Fi 已开启，相机里至少有两天的照片和一个还没保存过的文件。
- **操作**：经蓝牙拉起相机的 Wi-Fi → 打开相册，切换缩略图与预览 → 选一个尚未保存的文件下载 → 再选一次同一个文件 → 用系统返回回到设备页 → 再次进入传输界面。
- **可观察结果**：下载的文件出现在系统相册，打开后尺寸、方向、拍摄时间正确；同一个文件再选一次，按现有的跳过规则处理；返回设备页后再次进入时，不用手动干预就能重新连上 Wi-Fi 并看到照片。
- **是否可用虚拟设备**：否。调试包的虚拟照片库只能看浏览流程，没有真实的 Wi-Fi 握手。
- **失败证据位置**：应用内运行日志里这次 Wi-Fi 会话的记录。
- **什么时候跑**：改到相机 Wi-Fi 连接、浏览、下载；发版候选。

### 真机 5　遥控拍摄

- **业务承诺**：能遥控按下快门，而且只拍一张；退出后再进入还能用。
- **前置**：手机与相机，相机启用遥控。
- **操作**：进入遥控界面 → 等到实时取景出现 → 触发一次快门 → 退出页面 → 再次进入遥控界面。
- **可观察结果**：相机里实际新增一张照片，没有重复触发；退出后再进入时取景重新出现，设备仍可继续使用。
- **是否可用虚拟设备**：否。
- **失败证据位置**：应用内运行日志里这次遥控会话的记录。
- **什么时候跑**：改到遥控、快门、取景；发版候选。

### 真机 6　后台时保留下载、不留连接

- **业务承诺**：退到后台时，没有下载的 Wi-Fi 会话结束；正在进行的下载完整保留，做完就释放。
- **前置**：手机与相机，有蓝牙连接需求，相机里有可批量下载的照片。
- **操作**：分两次做。第一次：打开相册但不下载，按 Home、锁屏、切换到别的应用。第二次：新开一次会话，接受批量下载后立刻按 Home，等它跑完再回到应用。
- **可观察结果**：第一次，Wi-Fi 会话结束，蓝牙与定位照常。第二次，整个下载任务保留，不因为退到后台而中断。结果分两种写：全部成功时，所有文件都保存成功；中途有文件失败或被用户取消时，失败的文件不留下半成品，其余已完成的文件保留。两种情况下，任务结束之后如果应用还在后台，Wi-Fi 会话都自动释放；回到前台不会重开已经结束的会话。后台最长保留 30 分钟（这一条由电脑上的虚拟时钟测试守住，真机不必等满）。
- **是否可用虚拟设备**：后台时长的规则可以；「相机会不会断开」不行。
- **失败证据位置**：应用内运行日志；电脑上的 `BackgroundWifiPolicyTest`、`WifiRemoteControllerTest` 结果。
- **什么时候跑**：改到 Wi-Fi 生命周期、下载、前后台切换；发版候选。

### 真机 7　明确退出立即取消；主动断开不复活

- **业务承诺**：划走任务卡或在根页按返回是明确退出，下载会立即取消；蓝牙与定位不受影响。用户主动断开的设备不会自己连回来。
- **前置**：手机与相机，相机里有可下载的照片。
- **操作**：分三次做。第一次：下载进行中划走任务卡。第二次：下载进行中在根页按返回。第三次：独立做一次——在设备页点「断开」并确认，然后让设备重新出现（例如关开一次相机）。
- **可观察结果**：前两次，Wi-Fi 下载立即取消，未提交的文件被清理；蓝牙与定位按原有需求继续，前台服务没有被主动关闭。第三次，设备再次出现时不会把已断开的设备重新连上。
- **是否可用虚拟设备**：退出时序的规则可以；「断开不复活」的整机行为不行。
- **失败证据位置**：应用内运行日志；电脑上的 `AppExitGateTest`。
- **什么时候跑**：改到退出、后台、前台服务、断开；发版候选。

### 真机 8　进程被回收后按保存的意图恢复

- **业务承诺**：系统回收进程之后，应用按之前保存的意图恢复，不会重开旧的 Wi-Fi 会话，也不会在没授权时启动定位服务。
- **前置**：测试手机。分别在「设备已断开」与「设备已启用」两种状态下各做一次。
- **操作**：让进程重建（在系统设置里强行停止，或等系统回收），再次进入应用或触发一次设备出现。
- **可观察结果**：按保存的意图恢复连接状态；旧的 Wi-Fi 会话不会自动重开；没有授予定位权限时不崩溃，也不错误地启动定位前台服务。如果系统没有真的回收进程，记下用了什么办法重建，并另标 `系统回收待验`。强行停止应用有额外的系统语义，不能据此声称已测过低内存回收。
- **是否可用虚拟设备**：部分可以（进程重建的流程）；系统实际回收不行。
- **失败证据位置**：应用内运行日志；「意图保存在设备上」这一步的规则由设备测试 `DeviceConnectionIntentRoomTest` 检查。
- **什么时候跑**：改到设备状态保存、开机重连、服务启动；发版候选。

## 所有者的验收样例

所有者 2026-12-05 给出的两条（原话，登记在 `docs/audit-2026-12-plan.md` 5.4）。所有者只给了这两条；清单里其余条目是执行者按审计与方案拟定的，所有者可以随时增删或修改。这两条描述的是担心会出问题的地方，对应到上面的条目如下；对应条目的操作与可观察结果里已经写入。

| 所有者原话 | 对应条目 |
|---|---|
| 「无法正常建联，尤其是新设备。」 | 真机 3（首次建联） |
| 「通过蓝牙拉起WiFi连接传输照片，随后返回设备页面，再次进入传输或遥控界面，担心WiFi连接未能成功再次拉起。」 | 真机 4、真机 5（返回后再进入） |

执行者不得修改这两条期望。所有者已说明（2026-12-05，`DECISIONS.md` D-020）：这两条说的是**担心改动之后会出问题**，现在的版本是正常的。所以它们是回归防线——结构调整之前先有对应的自动测试或冒烟记录，之后每一批都要保持通过；不需要当作现存的缺陷去修。

## 运行记录

记录放在本机、仓库之外，例如 `~/notes/alphagps-smoke-runs.md`（不入库）。每一轮一张表：

| 条目 | 提交号 | 构建类型（debug / release） | 日期 | 手机机型与系统版本 | 相机机型与固件 | 结果 | 现象与证据位置 |
|---|---|---|---|---|---|---|---|
| 自动 1 | | debug | | — | — | | |
| 自动 2 | | debug | | | — | | |
| 真机 3 | | | | | | | |

不写精确坐标、Wi-Fi 名称或密码。某一轮没做的条目照实写 `未运行` 或 `待真机验证`，不留空。
