# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-15

> 前端与动效的架构背景、逐条核查和完整转场规格表见 `docs/ui-architecture-plan-2026-12.md`（§0 为所有者决定与修订，与正文冲突时以 §0 为准）。阶段 1a、1b、2、3、4、5 与调试基建（调试包 x86_64、虚拟相机与虚拟照片库）已合入，落地状态见方案 §0.4，跨页反馈的逐组结论见方案 §0.5；原 #85 的真机确认已由所有者决定不做（`DECISIONS.md` D-032）。下文 `app/.../ui/` 指 `app/src/main/java/com/saschl/cameragps/ui/`，`sharednew/.../ui/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`。

## P1

### 118. 其它「历史里从未出现某状态」断言可能被调度器合并抽样（复审 R2-05）
- 做什么：`BleAttemptSummaryTest` 第 575 行附近与 `CameraLocationLinkingTest` 第 1256 行附近的用例，用普通测试调度器把 `orchestrator.sessions` 收进列表，再断言阶段序列；与 `WifiRemoteDownloadTest` 在 `450f253c` 修之前是同一种写法，`StateFlow` 背靠背的两次更新会被合并，断言看到的是抽样值。按同一做法换成逐次记录（`UnconfinedTestDispatcher`），断言不动；动手时 `git grep` 找全同类写法，不限于这两处。
- 验收：每处先埋一个「只在两次更新之间闪现该状态」的错确认变红、还原后通过；同类写法清零；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`DECISIONS.md` D-034；`docs/audit-2026-12-plan.md` 第 8 节「Wave 1 限范围复核（第二轮）与处置」R2-05；`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/bluetooth/session/BleAttemptSummaryTest.kt:575`、`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/bluetooth/session/CameraLocationLinkingTest.kt:1256`；`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/WifiRemoteDownloadTest.kt`（`recordWifiRemoteStates`）。

## P2

### 120. 单元测试进程偶发原生崩溃：数据库关闭后仍有协程在查询设备表
- 做什么：`:app:testDebugUnitTest` 的测试进程在 `BundledSQLiteStatementKt.nativeBindText` 里 SIGSEGV（退出码 134），调用来自 Default 调度器上一个不在测试调用栈上的协程（`CameraDeviceDAO_Impl.findDevice`）。`HostAppRig.close()` 只等到 `AppServices.scope` 的 Job 完成就关数据库，注释写明不等「图自己另起、scope 的 Job 覆盖不到的工作」。找出是哪一个被测组件在 scope 之外另起工作并读设备表（先查 `CameraDeviceCompanionServiceTest`、`HostAppRigTest`、`AssociatedDeviceReadTest` 这三个用真实 Room 的测试类），把这份工作归到 rig 会等的 Job 下，或让 rig 在关库前等它结束；不改断言。
- 验收：先做出能重复出现的红灯（关库时后台查询仍在途的用例，或连续 `--rerun` 的崩溃统计），修后转绿；`:app:testDebugUnitTest --rerun` 连续 10 次没有进程崩溃、不产生 `app/hs_err_pid*.log`；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「历史清理、GitHub 恢复与分工调整」的统一检查记录（2026-12-15 第一次失败、第二次通过）；`app/src/test/java/com/saschl/cameragps/service/HostAppRig.kt:221-238`（`cancelAndWait` 不等的范围）。

## P3

### 122. 发版脚本的 GitHub 步骤日志里夹一组 grafts 过时提示
- 做什么：`scripts/release_build.sh:436` 为了固定待扫对象导出 `GIT_GRAFT_FILE=/dev/null`，git 2.47 对非默认的 graft 文件会打印「提示： 对 …/info/grafts 的支持已过时…」；两份 `--publish-github-only` 日志（`v0.16.3`、`v0.16.4`）各夹了一组 8 行（仓库里并没有 grafts 文件），混在真正的结果行之间，出现在哪一次 git 调用还没有定位。先找出触发它的调用，再只对需要固定对象的那几条命令临时设置这个变量，或用 `git -c advice.graftFileDeprecated=false` 包住；核对 `scripts/release_fingerprint_scan.py:71` 的同类设置有没有同样输出。
- 验收：`scripts/release_build.sh 0.16.4 --publish-github-only`（幂等：同 tag 同名同 sha256 的资产跳过）的日志里没有「提示」行，指纹扫描报告的可达对象数不变；`scripts/check.sh` 末行 `check: PASS`（发版脚本自测同步）。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「历史清理、GitHub 恢复与分工调整」的 GitHub 补发（完成）一条；`scripts/release_build.sh:436`；`scripts/release_fingerprint_scan.py:71`。

### 123. 本机 T3 检查点引用仍指着已作废的旧链，保留期限待定
- 做什么：2026-12-15 两次定点改写（`DECISIONS.md` D-043、D-046）之后，本机的 T3 检查点引用仍指着改写前的提交，`git rev-list --all` 仍可达这些旧提交（旧版本文档里还带着已经清掉的两处字面量）。盘点（2026-12-15 强推之前，`git for-each-ref --contains <旧链首提交> refs/t3`）：指着第一条旧链（第一次改写前，首提交 `ae28a781`）的 5 个，分布在两个线程；指着第二条旧链（第一次改写后，首提交 `15f4d2f3`，已作废）的 8 个，也分布在两个线程；两组没有重叠，合计 13 个。另有 3 个远端跟踪引用的链顶还停在第二条旧链上，强推之后随 fetch 换到新链。它们是 T3 Code 的线程检查点，删除前由所有者定保留期限；到期后删掉指向旧链的检查点引用并回收对象，在此之前不要把任何本机引用推到远端。订正（sol 第二轮复审 B-02）：原先只记了 5 个，漏了第二条旧链的 8 个。
- 验收：所有者给出保留期限并记在 `DECISIONS.md`；到期后 `git for-each-ref --contains ae28a781 refs/t3` 与 `git for-each-ref --contains 15f4d2f3 refs/t3`（两个都是已作废的旧链首提交）都为空，`git rev-list --all` 不再可达 `7baf8b0c` 之后两条旧链上的提交，`git log -S --all` 对已清除的两个字面量为 0。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「历史清理、GitHub 恢复与分工调整」的复审 B-01 与第二轮复审 B-02；`docs/history-rewrites.md`；复审证据本机归档 `archive-20261215/review/history-github-sol-r1/old-chain-refs.log`、`archive-20261215/review/history-github-sol-r2/t3-checkpoint-overlap.log`。

### 124. 钩子自测 S14 的前置条件在「历史已改写、尚未强推」的检出里不成立
- 做什么：`scripts/git_hooks_test.sh` 的 S14 取「最新且是 `HEAD` 祖先的远端跟踪引用的链顶」当样本提交；本检出改写了历史、还没强推的时候，远端跟踪引用的链顶都在已作废的链上，样本找不到，统一检查在 `git_hooks_test` 这一段就停（2026-12-15 第二次改写之后实测：主检出 119 通过、1 失败，S14 的放行断言被跳过；sol 第二轮复审在新检出里实测 121 项全过，并在另一个副本里把远端跟踪引用指到旧链，复现同样的 119 / 1——订正：原先的验收数量写 120，那是主检出里实际执行到的断言数，S14 的前置条件成立时是 121）。由所有者决定：保持现状（强推并 fetch 之后再跑统一检查，`docs/audit-2026-12-plan.md` 第 8 节照实记各次结果），或者把样本改成 `git merge-base HEAD <远端跟踪引用>`（同样「已在远端且在 `HEAD` 历史上」，放行断言不变，没有样本时仍然失败；复审者用两边的共同祖先直接重放钩子，返回 0、报告新增对象 0）并在自测里加一个「远端链顶不是 `HEAD` 祖先」的夹具；通过数按启用的断言与新增夹具记。未经决定不改自测。
- 验收：选后者时 `bash scripts/git_hooks_test.sh` 在「本地改写、未推送」的检出里全过（S14 的放行断言不再被跳过，加上新夹具的断言，数量按实际启用的断言记），新夹具在样本选择退回只认链顶时变红；选前者时在 `DECISIONS.md` 记一笔，`docs/audit-2026-12-plan.md` 留着各次结果的记录。
- 依据：`scripts/git_hooks_test.sh:375-386`；`scripts/check.sh` 第 4 段；`DECISIONS.md` D-046；`docs/audit-2026-12-plan.md` 第 8 节「第二次定点改写」的统一检查记录。

### 125. 对应表表前说明的「只出现在」未涵盖第二次改写之后仍引用旧号的归档复审报告（复审 B-01）
- 做什么：`docs/history-rewrites.md` 对应表前说明写「『第一次改写后（已作废）』一列的号只出现在两次改写之间写下的复审证据、日志与提交说明里，以及第二次改写之后仍引用旧号的提交说明里」，没有涵盖第二次改写之后写下的归档复审报告（例如 `archive-20261215/review/history-github-sol-r3/report.md` 等引用的旧号）。要么把归档复审报告补进这句的范围，要么说明报告属本机归档、不在可达历史里所以不计入；只改表述，不改表体。
- 验收：该句范围与实际出现旧号的位置一致（按 52 号清单 `git grep` 表外命中逐行核对）；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「历史清理批次：第二轮至第六轮复审、熔断与签收」；`docs/history-rewrites.md` 对应表前说明；复审证据本机归档 `archive-20261215/review/history-github-sol-r6/report.md`。

### 97. 为 HEIF 方向用例准备四角可辨的样本
- 做什么：`generateHeifTestFixtures` 生成的样本目前只是包装纯红图，旋转样本只能证明转正尺寸，分不清正反 90° 转向。准备一张四角颜色互不相同的确定性样本，覆盖 90° / 180° / 270° 三种方向并核对转正后的像素位置。
- 验收：设备测试对 90° / 180° / 270° 三种方向各核对至少两个角的像素颜色；把样本的方向标记改错时用例变红。
- 依据：`sharednew/build.gradle.kts`（第 206–224 行）的 `generateHeifTestFixtures`；`AndroidHeifConverterDeviceTest.kt:100–119`；第 2 批第一对独立复审。

### 110. 限范围修正 #96 第 4 轮复审点名的两处诊断测试构造问题
- 做什么：按 `DECISIONS.md` D-028 与 D-030，#96 保持关闭、不重开第 11 轮、不动解码器与无计数取消观测；仅一次性修正 `AndroidHeifConverterDeviceTest` 分层诊断用例里的两处构造缺陷：① `toldUnder()` 按 `"; "` 拆行会截断真实异常中的 `"; job=..."` 后缀；② 带请求时差的 3 组构造尝试配了 `Policy.NEVER` 空观察记录，同时输出了请求时差与 `the watcher did not call cancel()` 的矛盾文本。
- 验收：带 `"; job=..."` 分号的完整输出用例通过，截去任一层 job 或交换两层结局时变红；正、零、负三种时差用同一条有决断的观察记录核对首尾，注入「未调用」须变红，无请求对照保持通过；仅改该诊断用例，最多一次针对性复核。
- 依据：`sharednew/src/androidDeviceTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/AndroidHeifConverterDeviceTest.kt:488–629`；`DECISIONS.md` D-028、D-030；`docs/audit-2026-12-plan.md` 第 8 节 #96 第 4 轮复审第 1、2 项。

### 113. 设备测试结果守卫：退出码 0 不等于测试执行过
- 做什么：设备测试在 instrumentation 没能启动时仍然成功退出（`am instrument` 报 `INSTRUMENTATION_FAILED`，Gradle 照样 `BUILD SUCCESSFUL`、退出 0，本轮 XML 是 `tests="0"`）；按类筛选时 `-Pandroid.testInstrumentationRunnerArguments.class=A,B` 只执行 A，其余类被静默丢弃，同样退出 0（推断是 AGP 把该属性值里的逗号当作多个 runner 参数的分隔符，实施时核实）。主机测试已有同类守卫（`scripts/check.sh` 退出码 4），设备测试没有。增加一个设备测试结果守卫脚本：读取本轮 `TEST-*.xml`，要求报告是本次运行新写的、`tests > 0`、`failures = errors = 0`，按类筛选时逐类核对都出现在报告里；接入 `SMOKE_TESTS.md` 自动 2 的操作，并写明同一台设备同一时刻只跑一个设备测试、退出 0 之后仍须过守卫。
- 验收：守卫自测覆盖四种反例并全部拒绝——`tests="0"` 的报告、上一次运行遗留的旧报告、含 `failure` / `error` 的报告、筛选了两个类但报告里只有一个；`4adede0c` 的真实全量报告（1,214 项 0 败）通过；自测登记进 `scripts/check.sh`；`SMOKE_TESTS.md` 自动 2 的操作与可观察结果同步。
- 依据：2026-12-13 集成 #105 时在共用模拟器（API 35 / x86_64）实测——主检出与 worktree 同时跑 `:sharednew:connectedAndroidDeviceTest`，日志出现 `android.util.AndroidException: INSTRUMENTATION_FAILED: com.sasch.cameragps.sharednew.test/androidx.test.runner.AndroidJUnitRunner` 后两个检出都退出 0 且 `sharednew/build/outputs/androidTest-results/connected/androidMain/TEST-*.xml` 为 `tests="0"`；逗号分隔的 4 个类只跑了第一个（10 项），不带筛选的全量运行为 1,214 项。`SMOKE_TESTS.md` 自动 2（第 41–53 行）；`scripts/check.sh` 的退出码 4。

### 75. 核对设备清单时钟、未保存设备路径与缺硬件状态
- 做什么：拆成两部分：① 纯代码核查（可并入后续批次）：`SharedDeviceList.kt:367` 的 30 s 分钟时钟边界与精确唤醒，`AssociatedDevicesList.kt:75–97` 恒传 `isSaved = true` 后 `SharedDeviceList` 未保存分支是否仍有其他平台或测试调用；② 缺硬件分支（`CameraDeviceManager.kt:291` 的 CDM/蓝牙不可用）用可控系统替身在主机/模拟器验证（真机观察已由所有者决定不做，`DECISIONS.md` D-032）。
- 验收：用固定时钟验证分钟跳变边界；删改任何未保存路径前找全各平台与测试调用；缺硬件与权限缺失可清晰区分。
- 依据：`SharedDeviceList.kt:367`、`AssociatedDevicesList.kt:75–97`、`DeviceListViewModel`、`CameraDeviceManager.kt:291`、`DeviceListLayoutTest`；`docs/ui-review-2026-12-m4.md` §5.1 第 2、11 行（第 278、287 行）、§5.2 第 18 行（第 315 行）。

### 73. 核对长内容滚动、滚动条与焦点恢复
- 做什么：在模拟器/自动 2 跑 2× 中英文、矮窗与焦点恢复矩阵（真机抽查已由所有者决定不做，`DECISIONS.md` D-032）。分开核对可聚焦列表、只读文章与带嵌套滚动的高面板（`CapsuleDialog.kt:321` 已有焦点层，不盲目批量替换 `verticalScroll` 以免引入滚动争抢回归），仅对复现问题处补滚动条/焦点层。
- 验收：2× 中英、矮窗、键盘/读屏下能到末项，弹出菜单关闭回到原按钮，Viewer 滚动与拖动不争抢。
- 依据：`CapsuleDialog.kt:321`、`GlassBottomSheet`、`WifiPhotoViewer`、`WifiConnectionOverlay`、`SharedWelcomeScreen`；`docs/ui-components-cheatsheet.md` §4；`docs/ui-review-2026-12-m4.md` S20（无滚动条 `verticalScroll` 部分，第 257 行）、§5.3 第 8 行（第 331 行）、§5.4 第 14 行（卡内滚动，第 350 行）、§5.9.1 第 7 行（第 416 行）。

### 116. 移除设备时关 Wi-Fi 之后才发现关联被替换，页面没有可见提示（复审 C-01）
- 做什么：`DeviceDisassociationCoordinator` 首次读取已看到替换时会跳过 Wi-Fi 关闭；如果是关闭之后复查才看到替换，旧会话已进入关闭流程，页面只刷新关联、保留路由并写日志，用户不知道发生了什么。拟补一个可见提示（文案走 `values/` 与 `values-zh-rCN/`，提示用页内叠层组件）；动手前先确认替换场景下页面应停留的位置。
- 验收：先有红灯：构造「首次读取为当前、复查为替换」的序列，断言出现提示；两种语言各一条；不提示的反例（复查仍为当前）保持通过。`scripts/check.sh` 末行 `check: PASS`，UI 守卫基线不升。
- 依据：`DECISIONS.md` D-034；`docs/audit-2026-12-plan.md` 第 8 节「Wave 1 批末复审与处置」C-01；`app/src/main/java/com/saschl/cameragps/service/coordinator/DeviceDisassociationCoordinator.kt:76`、`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:785`。

### 117. 下载取消时清理临时文件出错会盖掉原来的取消或 I/O 分类（复审 B-01）
- 做什么：`SonyImageTransfer.abort()` 已隔离流关闭的次生异常，随后仍执行删除；删除本身（`AndroidCameraImageStore`）抛异常时，`finally` 可能覆盖原先的取消或 I/O 分类。拟改为清理失败只记诊断，不改变已经定下的结果分类；动手前先用替身复现现状。
- 验收：先有红灯：注入「流关闭成功、删除抛异常」的替身，核对对外结果仍是原来的取消 / I/O 分类，并带有清理失败的诊断；清理正常时行为不变。`scripts/check.sh` 末行 `check: PASS`。
- 依据：`DECISIONS.md` D-034；`docs/audit-2026-12-plan.md` 第 8 节「Wave 1 批末复审与处置」B-01；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:447`、`sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/AndroidCameraImageStore.kt:80`。

### 119. 移除设备被拒时不恢复已经停掉的驻留（复审 R2 集成声明核对）
- 做什么：解除前确认目标独占该地址（`Current`）时，平台调用带着按 MAC 停驻留；如果平台最终复读仍是 `Current` 并返回拒绝（目标没有被移除），驻留已经停掉且不恢复，平台最终的驻留状态也没有验证。先用替身复现「解除前 `Current` → 平台解除 → 复读 `Current` → 拒绝」这条序列，核对驻留之后是否保持运行；确需恢复时在拒绝分支恢复，并确认恢复不会与新的关联归属冲突。
- 验收：先有红灯：该序列下断言驻留仍在运行（或由所有者决定明确记为不恢复）；反例 `Missing` 照常停驻留、不恢复；`DeviceDisassociationCoordinatorTest` 与 `scripts/check.sh` 末行 `check: PASS`。
- 依据：`DECISIONS.md` D-034；`docs/audit-2026-12-plan.md` 第 8 节「Wave 1 限范围复核（第二轮）与处置」；`app/src/main/java/com/saschl/cameragps/service/coordinator/DeviceDisassociationCoordinator.kt:98-100`、`app/src/test/java/com/saschl/cameragps/service/coordinator/DeviceDisassociationCoordinatorTest.kt`。
