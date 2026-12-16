# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-16

> 前端与动效的架构背景、逐条核查和完整转场规格表见 `docs/ui-architecture-plan-2026-12.md`（§0 为所有者决定与修订，与正文冲突时以 §0 为准）。阶段 1a、1b、2、3、4、5 与调试基建（调试包 x86_64、虚拟相机与虚拟照片库）已合入，落地状态见方案 §0.4，跨页反馈的逐组结论见方案 §0.5；原 #85 的真机确认已由所有者决定不做（`DECISIONS.md` D-032）。下文 `app/.../ui/` 指 `app/src/main/java/com/saschl/cameragps/ui/`，`sharednew/.../ui/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`。

## P2

### 142. 替换提示的两个调度交错用例：整表清理与去掉批次键（复审 B-01，#140）

- 做什么：`CameraDeviceManager.kt:325` 的已读清理是前缀清理（`subList(0, consumedCount).clear()`），`:321` 的 `LaunchedEffect` 带批次键；换成整表 `clear()` 或去掉批次键，整类 16 项仍然全绿（#140 的用例只守住「上一批提示已消失后再替换」）。复审者用现有挂起点构造出两种能区分的交错，不需要新增生产接缝：① 前缀清理——先挂起第二台的替换结果，再移除第一台，在 `CameraDeviceManager` 之前注册条件 `DisposableEffect`，提交组合时释放第二台，让恢复任务排在 effect 之前：整表清理会吞掉刚追加的那条，用例等不到新提示；② 同名批次——`concurrentSameNameReplacementsDeduplicateToSingleNotice` 里先挂起第一台，让第二台先完成，组件之后的 `SideEffect` 再释放第一台，使清理之后、下一次读到空列表之前写回相同文本；再把第二台的替换结果改成不同名称，首条消失后再替换一次：去掉批次键会跳过同名消费，下一批重播旧文本。把这两组探针固化成回归用例。
- 验收：两个用例在提交版本全绿；把 `:325` 换成整表 `clear()` 只有第一个变红；去掉 `:321` 的批次键只有第二个变红；各重复两次结果相同；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#140 B-01；`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:321`、`:325`；`app/src/test/java/com/saschl/cameragps/ui/device/DeviceRemovalFeedbackTest.kt:651`、`:757`；复审者探针 `review/140-r1/independent/probe.sh`（本机证据目录 `todo-batch-20261215/`，不入库）。

## P3

### 143. 写入成功返回前取消调用者的样本（复审 B-01，#141）

- 做什么：`SonyImageTransfer.kt:375` 的取消检查在 `write` 返回之后、进度通知之前；删掉这一行，整类 41 项仍然全绿（#141 的样本只在进度回调里取消）。补一个用例：`write` 写完一块后取消调用者并正常返回，断言进度回调一次都没被调用、没有返回状态、抛出 `CancellationException`、中止一次、未提交。
- 验收：提交版本整类全绿；删掉 `:375` 只有这个用例变红（失败在进度次数，期望 0、实际 1）；重复两次结果相同；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#141 B-01；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:367-377`；复审者探针 `review/141-r1/reviewer/probe.py`（本机证据目录 `todo-batch-20261215/`，不入库）。

### 144. 超时与调用者取消交叠的样本（复审 B-02，#141）

- 做什么：`SonyImageTransfer.kt:420` 的取消检查在超时分支里（`:414-425`）；删掉这一行，整类 41 项仍然全绿，超时与调用者取消同时发生时会返回 `Failed(Timeout)`。补一个用例：`write` 里挂起到取消并在 `finally` 里取消调用者，测试时钟推进 5 分钟，断言不返回状态、抛出 `CancellationException`、中止一次、未提交。
- 验收：提交版本整类全绿；删掉 `:420` 只有这个用例变红（失败在「不应返回状态」，实际 `Failed(Timeout)`）；重复两次结果相同；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#141 B-02；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:312`、`:414-425`；复审者探针 `review/141-r1/reviewer/probe.py`（本机证据目录 `todo-batch-20261215/`，不入库）。

### 138. 设备矩阵截图用固定文件名先删后插，按原名拉图可能拿到旧文件（复审 B-01）

- 做什么：`ScrollableContentMatrixTest.saveScreenshot`（`ScrollableContentMatrixTest.kt:351`）用固定文件名先删除再插入，MediaStore 会把后来的文件存成带 `(1)`、`(2)`、`(3)` 后缀的名字；复审者连跑整类后 `adb shell ls -lt` 看到同一格原图时间 20:28、后缀 (1) 20:30、(2) 20:37、(3) 20:38，原名仍是第一次的图。改成每次运行写进带运行标识的子目录（或文件名带时间戳），把实际写入的 URI 打到测试输出里，取图脚本按 URI 拉，并核对文件大小大于 0、时间戳属于本次运行。
- 验收：同一格连跑两次，两次拉到的图时间戳分别属于各自运行；两次之间改一行生产文案后再跑，两张图像素不同；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-01；`app/src/androidTest/java/com/saschl/cameragps/ui/ScrollableContentMatrixTest.kt:351`。

### 139. 未纳入滚动矩阵的四个容器在 2× 英文横屏下溢出却没有滚动条（复审 B-02）

- 做什么：复审者的临时主机探针（真实夹具，英文 2×，mdpi）显示下面这些容器内容超出、能滚，却不在 #73 的自动化目标里，也没有滚动条：`DeviceHeroLayout.kt:145`（并发故障下 640×180 整页可滚 596 px）与 `:197`（640×360 / 460 主区可滚 601 / 501 px）；`WifiPhotoViewer.kt:1568`（带 EXIF 的 640×360 侧栏可滚 539 px；`WindowClass.kt:24` 说明矮而宽的窗口归为横屏，真实横屏会走到这里）；`WifiConnectionOverlay.kt:345`（同窗 VPN 失败提示可滚 143 px）。逐处确认在真实横屏下末项是否可达、是否需要滚动条；需要的按 #73 的做法加 `verticalScrollbar` 与焦点层，各补同窗主机测试与截图；不需要的写明理由。
- 验收：四处各有结论（要改 / 不改及理由）；要改的先有红灯——撤掉滚动条的变异让新测试变红，提交版本全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-02；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/device/DeviceHeroLayout.kt:145`、`:197`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiPhotoViewer.kt:1568`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiConnectionOverlay.kt:345`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/theme/WindowClass.kt:24`。
