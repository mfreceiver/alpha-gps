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

### 140. 替换提示补「上一批结束后再替换」的回归用例（复审 B-01）

- 做什么：#134 的用例只覆盖同一批里的先后替换、同名合并与普通重组不重播，没有覆盖「一批提示显示并消失之后再做一次替换」。复审者的临时探针显示：删掉 `CameraDeviceManager.kt:325` 按已消费数量清理的那一行（`pendingReplacementNotices.subList(0, consumedCount).clear()`）后，现有用例整类仍然全绿。在 `concurrentDifferentNameReplacementsBeforeRecompositionShowBothNotices` 的两条提示都消失之后接着做跨批场景：把关联 100 的替换结果改成关联 101（同一地址、同名），再走一次 OTHER_CAMERA 的移除，断言解除顺序为 `[ASSOC_TARGET, ASSOC_OTHER, 100]`、旧的第一台提示节点数为 0、新提示可见。
- 验收：新场景在提交版本通过；删掉 `CameraDeviceManager.kt:325` 的清理行后整类只有这一条变红；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#134 B-01；`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:321-328`；`app/src/test/java/com/saschl/cameragps/ui/device/DeviceRemovalFeedbackTest.kt:651-720`。

### 141. 进度回调里取消调用者并抛普通异常的样本（复审 B-01，#135 + #136 + #137）

- 做什么：`download()` 用 `SonyImageTransfer.kt:437` 的 `currentCoroutineContext().ensureActive()` 兜住「调用者的作业在普通异常传播的同一时刻被取消」这一交叠；但只删这一行时整类全绿（开发与复审者各自实测），既有的两条「取消 + I/O 交叠」用例（`SonyImageTransferTest.kt:915`、`:992`）守不住它。复审者的临时探针（`review/135-137-r1/independent/probe.py`）证明经 `:377` 的进度回调可以绕过 `:370-373`、`:393-396` 的局部取消检查：回调里先取消调用者的 Job，再立即抛 `IllegalStateException`。原版抛取消异常、没有警告日志、清理一次；删掉 `:437` 后 `download()` 返回 `Failed` 并留下 `download failed: IllegalStateException reason=Unknown`。把这条探针固化成回归用例：在 `launch` 里记录返回值与异常（不能只看外层 Job 的取消状态），断言不返回状态、抛出的是取消异常、`logger.warnings` 为空、`abortAttempts == 1`、`committed` 为假。
- 验收：新用例在提交版本通过；删掉 `SonyImageTransfer.kt:437` 的 `ensureActive()` 后整类只有这一条变红；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#135 + #136 + #137 B-01；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:377`、`:432-445`；`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransferTest.kt:915`、`:992`。

## P3

### 138. 设备矩阵截图用固定文件名先删后插，按原名拉图可能拿到旧文件（复审 B-01）

- 做什么：`ScrollableContentMatrixTest.saveScreenshot`（`ScrollableContentMatrixTest.kt:351`）用固定文件名先删除再插入，MediaStore 会把后来的文件存成带 `(1)`、`(2)`、`(3)` 后缀的名字；复审者连跑整类后 `adb shell ls -lt` 看到同一格原图时间 20:28、后缀 (1) 20:30、(2) 20:37、(3) 20:38，原名仍是第一次的图。改成每次运行写进带运行标识的子目录（或文件名带时间戳），把实际写入的 URI 打到测试输出里，取图脚本按 URI 拉，并核对文件大小大于 0、时间戳属于本次运行。
- 验收：同一格连跑两次，两次拉到的图时间戳分别属于各自运行；两次之间改一行生产文案后再跑，两张图像素不同；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-01；`app/src/androidTest/java/com/saschl/cameragps/ui/ScrollableContentMatrixTest.kt:351`。

### 139. 未纳入滚动矩阵的四个容器在 2× 英文横屏下溢出却没有滚动条（复审 B-02）

- 做什么：复审者的临时主机探针（真实夹具，英文 2×，mdpi）显示下面这些容器内容超出、能滚，却不在 #73 的自动化目标里，也没有滚动条：`DeviceHeroLayout.kt:145`（并发故障下 640×180 整页可滚 596 px）与 `:197`（640×360 / 460 主区可滚 601 / 501 px）；`WifiPhotoViewer.kt:1568`（带 EXIF 的 640×360 侧栏可滚 539 px；`WindowClass.kt:24` 说明矮而宽的窗口归为横屏，真实横屏会走到这里）；`WifiConnectionOverlay.kt:345`（同窗 VPN 失败提示可滚 143 px）。逐处确认在真实横屏下末项是否可达、是否需要滚动条；需要的按 #73 的做法加 `verticalScrollbar` 与焦点层，各补同窗主机测试与截图；不需要的写明理由。
- 验收：四处各有结论（要改 / 不改及理由）；要改的先有红灯——撤掉滚动条的变异让新测试变红，提交版本全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-02；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/device/DeviceHeroLayout.kt:145`、`:197`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiPhotoViewer.kt:1568`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiConnectionOverlay.kt:345`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/theme/WindowClass.kt:24`。
