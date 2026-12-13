# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-13

> 前端与动效的架构背景、逐条核查和完整转场规格表见 `docs/ui-architecture-plan-2026-12.md`（§0 为所有者决定与修订，与正文冲突时以 §0 为准）。阶段 1a、1b、2、3、4、5 与调试基建（调试包 x86_64、虚拟相机与虚拟照片库）已合入，落地状态见方案 §0.4，跨页反馈的逐组结论见方案 §0.5；原 #85 的真机确认已由所有者决定不做（`DECISIONS.md` D-032）。下文 `app/.../ui/` 指 `app/src/main/java/com/saschl/cameragps/ui/`，`sharednew/.../ui/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`。

## P1

### 114. Wave 1 复审必修项：移除设备读不到关联时保留本地设备，并补两处会漏掉错误的测试
- 做什么：按 `DECISIONS.md` D-034 处理 Wave 1 批末复审（`gpt-6.2-sol`，2026-12-13）的必修项，不改其它行为。
  ① **A-01（产品行为）**：`DeviceDisassociationCoordinator` 在平台解除成功后读取关联，读到 `Unreadable` 仍返回 `Removed`，并按地址删库、断开连接、请求服务停机。改为只有可靠读到「关联已不存在」才做按地址清理；读不到时保留本地设备，返回可重试或缺权限的结果（`finishAlreadyMissing()` 的二次读取同样只排除 `Replaced`，一并改）。按 MAC 停止观察之前先确认目标仍独占该地址。
  ② **A-02（测试）**：`removalFailureDialogComposesInsideGlassBackgroundForBothFailureReasons` 只装配不点击，三个回调都是空函数（把「重试」接到关闭回调后仍 5/5 通过）。改为从列表与详情两个入口各注入一次平台拒绝，找到可见对话框后点击主操作，核对重试的是原来的关联 ID，第二次成功后核对列表与状态。`normalRemovalRunsFullSequenceInOrder` 的成功对照由「解除后关联仍在」改为「已不存在」，另跑 `Unreadable` 与「地址被别的设备占用」两种。
  ③ **A-04（测试）**：`ImageStoreGallery.observeEntries` 把查询结果里所有同目录、形如 `stem (N).ext` 的行都登记进 `GalleryRowsRule`，随后清理会删掉并非本次创建的行。改为只接纳有本次创建证据的行（受控的重复写入流程），并用独立插入的同形名称行做反例。
  ④ **A-03（不改产品代码）**：批量下载最后一张已保存、收尾时取消，终态保持 `Saved`（所有者裁决，行为说明已写入方案第 8 节）。加一条末张取消的用例守住它（现有用例只取消批量里的第一张，且 `StateFlow` 采样看不到中间值）。
- 验收：每条先有红灯再修（A-01 用复审留下的反例 `reviewUnreadableAfterPlatformSuccessCannotProveNoReplacement`，A-04 用「独立插入的同形行」反例）。① 读到 `Unreadable` 时不删库、不断开、不停服务，结果可重试；读到已不存在时流程与现在一致。② 把「重试」按钮接到关闭回调时测试变红。③ 独立插入的行在清理后仍在，本次写入的行被清理。④ 末张取消用例断言终态 `Saved`、两个文件都在 `savedDownloads`、`completedFiles = 2`。`scripts/check.sh` 末行 `check: PASS`；A-04 在共用模拟器上逐类跑 `ImageStoreGalleryDeviceTest`、`AndroidCameraImageStoreDeviceTest`、`GalleryCleanupDeviceTest`、`GalleryCleanupMatrixDeviceTest`，核对 XML 为本次新写、`tests > 0`、零失败（#113 落地前人工核对）。修完交 `gpt-6.2-sol` 限范围复核（只看这四条与直接回归），通过后 Wave 1 签收并记入 `docs/audit-2026-12-plan.md` 第 8 节。
- 依据：`DECISIONS.md` D-034；`docs/audit-2026-12-plan.md` 第 8 节「Wave 1 批末复审与处置」；`app/src/main/java/com/saschl/cameragps/service/coordinator/DeviceDisassociationCoordinator.kt:76-97`、`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:719`、`app/src/test/java/com/saschl/cameragps/ui/device/DeviceRemovalFeedbackTest.kt:263`、`app/src/test/java/com/saschl/cameragps/service/coordinator/DeviceDisassociationCoordinatorTest.kt:600`、`sharednew/src/androidDeviceTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/ImageStoreGallery.kt:138`、`sharednew/src/androidDeviceTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/ImageStoreGalleryDeviceTest.kt:159`、`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/WifiRemoteController.kt:1398`、`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/WifiRemoteDownloadTest.kt:3147`；复审证据在本机归档 `archive-20261213/review/wave1-sol/`。

### 99. B3 / F-A07：依赖方向守卫按已批准的 D-025 收口
- 做什么：D-025 已于 2026-12-12 获所有者批准（见 `DECISIONS.md` D-025、D-030），旧解析器路线终止、`b3-b57-inflight`（`45605936`）只存档不续修。按冻结清单三步收口：① 把主代码的 `DebugOverrides.kt`（含 `DebugHooks`、`VirtualAssociation`）迁到应用根包（14 个 Kotlin 文件改导入，调试实现与反射目标不变）；② 增加「调试与生产声明包互斥」检查，并将 `:app:compileReleaseKotlin` 显式写进 `scripts/check.sh`（同时保留两组测试各自的 `--rerun`）；③ 逐项归类旧的 1,761 项自测后退役手写绑定解析，保留词法规则、单键基线与整文件改名校验，汇总 B3 已有分项证据并补齐 B3 整批签收。
- 验收：生产与调试声明包交集为零；调试加载、缺类回退、虚拟关联与照片库接缝正常；迁移后工作树与 `--git-ref HEAD` 的严格扫描通过，对**同一份含冲突包的快照**工作树与 `--git-ref` 入口都失败；回看迁移前两棵历史树（`2322d598`、`781b4d8d`）时，依赖诊断保持 58 处 / 57 键，旧布局的混包冲突单列（历史严格模式的旧绿灯由固定旧实现复现）；1,761 项旧断言按「同一语义继续 / 由布局或编译器接手 / 归档」清点且总数一致；指定反向埋错逐项变红；`scripts/check.sh` 任务图显式出现 `:app:compileReleaseKotlin` 且末行 `check: PASS`。
- 依据：`DECISIONS.md` D-025、D-030、D-031；`docs/audit-2026-12-plan.md` F-A07、第 8 节 B3（Wave 2）；`docs/audit-2026-12.md` S6；本机归档 `archive-20261209/dev/FA07-decision.md`、`review/B3-F-A07-astra.md`；分支 `b3-b57-inflight`（仅存档）。

## P2

### 115. 指纹防线前移：入库 `pre-push` 钩子，推送前扫描新增的 Git 对象
- 做什么：按 `DECISIONS.md` D-035 第 3 项，新增入库的 `scripts/git-hooks/pre-push`（POSIX sh，权限 100755）：读取 `git pre-push` 标准输入的 `<本地引用> <本地提交> <远端引用> <远端提交>`，删除引用的推送（本地提交全零）直接放行；其余对每个待推提交调用 `scripts/release_fingerprint_scan.py`，只把落在新增 Git 对象（从待推提交可达、但不可从任何远端跟踪引用到达）上的命中算数，路径放行判断仍按完整的树。扫描器增加对应选项；命中时退出非零并打印类别与对象 ID；已经在远端的历史命中只打印一行说明。扫描器或 Git 读取出错时拒绝推送。没有格式特征的私有词（主机名、仓库路径、产品名、本机远端名）不在钩子范围内，由集成者提交前对照本机配置 `git grep` 核对。
- 验收：`scripts/git_hooks_test.sh` 新增场景——新增提交带入合成指纹时推送被拒（输出含类别，不含合成值本身）；同一命中只存在于远端已有历史时放行并带说明；删除引用的推送不触发扫描；扫描器缺失或不可读时拒绝推送；把钩子换成一律放行后，「推送被拒」的正例必须失败（变异能被识破）；主检出里 `git ls-files -s` 显示 `pre-push` 为 `100755`。`scripts/release_fingerprint_scan_test.sh` 为新选项补正反例（新对象命中 → 拒绝；仅旧对象命中 → 放行；去掉「新增对象」过滤的变异被识破）。自测仍登记在 `scripts/check.sh`，末行 `check: PASS`。在真实仓库上对本次待推提交实跑一次钩子并记录耗时。复审并入 #114 之后的 `gpt-6.2-sol` 限范围复核，同一轮覆盖 `ae28a781`（原 #111：提交说明去署名钩子与自测尚未独立复审）。
- 依据：`DECISIONS.md` D-035、D-029、D-030；`AGENTS.md` 构建与发版要点；`scripts/git-hooks/commit-msg`（写法参照）；`scripts/git_hooks_test.sh`；`scripts/release_fingerprint_scan.py`；`scripts/release_fingerprint_scan_test.sh`。

## P3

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
- 验收：守卫自测覆盖四种反例并全部拒绝——`tests="0"` 的报告、上一次运行遗留的旧报告、含 `failure` / `error` 的报告、筛选了两个类但报告里只有一个；`534738bb` 的真实全量报告（1,214 项 0 败）通过；自测登记进 `scripts/check.sh`；`SMOKE_TESTS.md` 自动 2 的操作与可观察结果同步。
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
