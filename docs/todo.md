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

## P3

### 125. 对应表表前说明的「只出现在」未涵盖第二次改写之后仍引用旧号的归档复审报告（复审 B-01）
- 做什么：`docs/history-rewrites.md` 对应表前说明写「『第一次改写后（已作废）』一列的号只出现在两次改写之间写下的复审证据、日志与提交说明里，以及第二次改写之后仍引用旧号的提交说明里」，没有涵盖第二次改写之后写下的归档复审报告（例如 `archive-20261215/review/history-github-sol-r3/report.md` 等引用的旧号）。要么把归档复审报告补进这句的范围，要么说明报告属本机归档、不在可达历史里所以不计入；只改表述，不改表体。
- 验收：该句范围与实际出现旧号的位置一致（按 52 号清单 `git grep` 表外命中逐行核对）；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「历史清理批次：第二轮至第六轮复审、熔断与签收」；`docs/history-rewrites.md` 对应表前说明；复审证据本机归档 `archive-20261215/review/history-github-sol-r6/report.md`。

### 127. `HostAppRig` 测试夹具的残余出口没有专门用例（#120 第 3、4 轮复审 B 类）
- 做什么：只改 `app/src/test`。① 出口表 #15（服务作业已全部完成、`running.isEmpty()`，而取消步骤 `cancelAndWait` 直接抛错）没有用例：删掉 `close()` 里保留该异常的 `else if (cancelStepFailure != null)` 整段后，`HostAppRigTest` + `ServiceWorkScopeCloseTest` 24 条仍全绿。补确定性用例，并顺带覆盖 `onServiceTimeout()` 抛错与宽限等待里被中断。② `HostAppRigTest` 5 条挂起服务用例把 `running.countDown()` 放在 `try` 之前，移进 `try` 首行（与同文件其余 4 处一致）。③ 补「留存 2 个各自受跟踪的未关库实例」的诊断用例，核对计数与全部实例名。④ `GatedClose.finish` 的关库条件加 `&& ::gated.isInitialized`（集成者核对：`gated.close()` 已在 `runCatching` 内，不会抛出，这一条只是整洁性）。
- 验收：① 删掉该分支或把 `onServiceTimeout()` 移出 `runCatching` 时仅新增用例变红，其余全绿；② 改后定向 20 轮全绿；③ 把计数硬编码成 1 时仅该用例变红；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#120；`app/src/test/java/com/saschl/cameragps/service/HostAppRig.kt:247-253`、`:326-330`；`app/src/test/java/com/saschl/cameragps/service/HostAppRigTest.kt:309`、`:383`、`:456`、`:513`、`:574`、`:999`；复审证据本机归档 `todo-batch-20261215/review/120-r4/`、`review/120-r3/`。

### 128. `release_github_test` 场景 25 的环境断言只覆盖推送路径，提示匹配正则过宽（#122 复审 B 类）
- 做什么：只改 `scripts/release_github_test.sh`。① 场景 25c 只检查推送路径的记录 `s25_push.env`（`:1228`），幂等路径的 `s25_idem.env`（`:1220`）记下后没有检查——默认的幂等路径单独丢掉 `GIT_NO_LAZY_FETCH`（或另两个固定对象变量之一）时自测仍全绿。对两份记录分别断言三个变量，并按路径区分必须出现的子命令（幂等路径没有 `push` 与 `symbolic-ref`）。② `has_grafts_advice`（`:1208`）与两条内联断言（`:1218`、`:1222`）把任意行首的 `hint:` / `提示：` 都当作 grafts 提示，日志里出现一条无关的 git 提示就会误报。抽成一个要求 grafts 特征（`info/grafts`、中英文原文或 `advice.graftFileDeprecated`）的匹配函数，三处共用。
- 验收：① 只在默认路径丢掉一个变量时仅 25c 变红，正常幂等路径全绿；② 只含一行无关 `hint:` 的样本不命中，中英文 grafts 提示样本都命中，零提示仍明确 `SKIP`；`bash scripts/release_github_test.sh` 零失败，`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#122；`scripts/release_github_test.sh:1207-1209`、`:1218`、`:1220`、`:1222`、`:1227-1238`；复审证据本机归档 `todo-batch-20261215/review/122-r1/`（`idem.log`、`other`）。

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
