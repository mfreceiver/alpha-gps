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

## P3

### 135. 下载用例没有「调用者仍活跃、下层自己抛取消异常」的样本（复审 B1）
- 做什么：`SonyImageTransferTest` 的取消用例都是取消调用方（`result.cancel()`），所以删掉 `SonyImageTransfer.kt:426-431` 的取消分支后，`:437` 的 `ensureActive()` 会替它抛出取消异常，整类仍然全绿。新增一个用例：调用方不被取消，替身 `Destination` 的 `write` 直接抛 `CancellationException`（替身加一个开关，不改既有用例），断言 `download()` 原样抛出这个取消异常、`abort` 恰好一次、没有 `download failed` 诊断。
- 验收：先有红灯——删掉 `:426-431` 整个取消分支时新用例变红（取消异常被当成失败分类），提交版本单类全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#131 / #132 B1；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:426`、`:437`；`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransferTest.kt:120`（替身 `Destination`）。

### 136. 下载清理在取消后能否做完没有用例守住（复审 B2）
- 做什么：`CameraImageDestination.abort()` 是挂起函数（`SonyImageTransfer.kt:26`），生产把清理包在 `withContext(NonCancellable)` 里（`:448`）；替身的 `abort()` 既不挂起也不检查取消，去掉这层包装整类仍然全绿。新增用例：替身的 `abort()` 先做一次取消检查（`currentCoroutineContext().ensureActive()` 或等价写法）再记录完成，取消下载后断言清理记录到位、`abort` 恰好一次、没有 `download cleanup failed` 诊断。
- 验收：先有红灯——去掉 `withContext(NonCancellable)` 时新用例变红，提交版本单类全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#131 / #132 B2；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:26`、`:447`；`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransferTest.kt:154`。

### 137. 清理异常样本抓不出「捕获收窄到 `RuntimeException`」（复审 B3）
- 做什么：`SonyImageTransferTest` 分类用例的三个清理异常样本（`IllegalStateException`、`CancellationException`、`SecurityException`）都是 `RuntimeException` 的子类，把 `SonyImageTransfer.kt:451` 的 `catch (cleanup: Exception)` 改成 `catch (cleanup: RuntimeException)` 整类仍然全绿。在样本表加一个普通 `Exception`（消息带一个像路径的串），循环体对每个样本的断言不变。
- 验收：先有红灯——收窄到 `RuntimeException` 的变异让分类用例变红并指向新样本，提交版本单类全绿，放宽到 `Throwable` 仍全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#131 / #132 B3；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:451`；`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransferTest.kt:1152`。

### 133. 详情入口的替换提示没有回归用例（复审 B-01）
- 做什么：`DeviceRemovalFeedbackTest` 里从详情（`Camera info`）进入的用例只走拒绝重试，替换正例只从清单进入；把 `CameraDeviceManager.kt:750` 的提示宿主限制为只在未选中详情时挂载，整类 13 项仍然全绿。按复审者临时用例 `reviewDetailReplacementVisible` 的做法（详情入口 `:519–541` + 替换样本 `:691–695`）补一条详情入口的替换正例，断言英文提示可见、`Camera info` 仍显示、清单标题不在语义树中、平台解除记录只有目标关联。
- 验收：先有红灯——宿主只在清单挂载时新用例变红、清单正例仍通过；提交版本单类全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#116 B-01；`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:750`；`app/src/test/java/com/saschl/cameragps/ui/device/DeviceRemovalFeedbackTest.kt:519`、`:691`。

### 134. 两台设备的移除结果在同一次重组前返回时丢失前一条提示（复审 B-02）
- 做什么：`CameraDeviceManager.kt:314–323` 的待显示提示只有一个值，`:510–514` 的在途集合只限制同一台设备；一台的 Wi-Fi 关闭挂起时另一台可以提交，两个不同名的替换结果在下一次组合读取之前先后写回，只有后一条进入 `GlassSnackbar` 的队列（静态推演，未实测）。把提示改成按结果入队（至少不覆盖尚未显示的值），并用可控的关闭等待与组合时钟写出复现：同一轮读取前完成的两个不同名替换都按返回顺序各显示一次，普通重组不重播。
- 验收：先有红灯——新用例在现状下变红（丢前一条）；提交版本单类全绿；同名合并（`GlassSnackbar.kt:91–106` 的去重）行为不变；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#116 B-02；`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:314`、`:510`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/glass/GlassSnackbar.kt:91`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/device/DeviceInfoDialogs.kt:238`。
