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

### 75. 核对设备清单时钟、未保存设备路径与缺硬件状态
- 做什么：拆成两部分：① 纯代码核查（可并入后续批次）：`SharedDeviceList.kt:367` 的 30 s 分钟时钟边界与精确唤醒，`AssociatedDevicesList.kt:75–97` 恒传 `isSaved = true` 后 `SharedDeviceList` 未保存分支是否仍有其他平台或测试调用；② 缺硬件分支（`CameraDeviceManager.kt:291` 的 CDM/蓝牙不可用）用可控系统替身在主机/模拟器验证（真机观察已由所有者决定不做，`DECISIONS.md` D-032）。
- 验收：用固定时钟验证分钟跳变边界；删改任何未保存路径前找全各平台与测试调用；缺硬件与权限缺失可清晰区分。
- 依据：`SharedDeviceList.kt:367`、`AssociatedDevicesList.kt:75–97`、`DeviceListViewModel`、`CameraDeviceManager.kt:291`、`DeviceListLayoutTest`；`docs/ui-review-2026-12-m4.md` §5.1 第 2、11 行（第 278、287 行）、§5.2 第 18 行（第 315 行）。

### 73. 核对长内容滚动、滚动条与焦点恢复
- 做什么：在模拟器/自动 2 跑 2× 中英文、矮窗与焦点恢复矩阵（真机抽查已由所有者决定不做，`DECISIONS.md` D-032）。分开核对可聚焦列表、只读文章与带嵌套滚动的高面板（`CapsuleDialog.kt:321` 已有焦点层，不盲目批量替换 `verticalScroll` 以免引入滚动争抢回归），仅对复现问题处补滚动条/焦点层。
- 验收：2× 中英、矮窗、键盘/读屏下能到末项，弹出菜单关闭回到原按钮，Viewer 滚动与拖动不争抢。
- 依据：`CapsuleDialog.kt:321`、`GlassBottomSheet`、`WifiPhotoViewer`、`WifiConnectionOverlay`、`SharedWelcomeScreen`；`docs/ui-components-cheatsheet.md` §4；`docs/ui-review-2026-12-m4.md` S20（无滚动条 `verticalScroll` 部分，第 257 行）、§5.3 第 8 行（第 331 行）、§5.4 第 14 行（卡内滚动，第 350 行）、§5.9.1 第 7 行（第 416 行）。

### 131. 下载的取消用例无法单独识别 `download()` 吞掉取消（复审 B-01）
- 做什么：`SonyImageTransferTest` 新增的取消用例只观测已取消的 `Deferred.await()` 抛出的异常；把 `SonyImageTransfer.kt` 的 `throw cancelled` 改成返回 `Failed` 后这条用例仍然通过（目前由既有的两个用例抓到）。在 `async` 里记录 `download()` 的直接返回或异常并原样重抛，任务结束后断言没有返回状态且直接异常是 `CancellationException`，保留原来的 `await` 与日志断言。
- 验收：先有红灯——上述变异让这条用例自身变红；恢复生产代码后单类全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#117 B-01；`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransferTest.kt:1208`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:431`。

### 132. 下载清理异常的样本只覆盖同一继承分支（复审 B-02）
- 做什么：`SonyImageTransferTest` 的清理异常样本只有 `IllegalStateException` 与 `CancellationException`（JVM 上后者是前者的子类），把 `SonyImageTransfer.kt` 清理处的捕获收窄到 `IllegalStateException` 仍然全绿。保留现有样本，补一个 `SecurityException`（对应 `AndroidCameraImageStore.kt:87` 删除时权限被拒）。
- 验收：先有红灯——收窄捕获的变异让带新样本的分类用例变红；提交版本单类全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#117 B-02；`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransferTest.kt:1152`；`sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/AndroidCameraImageStore.kt:80`。

### 133. 详情入口的替换提示没有回归用例（复审 B-01）
- 做什么：`DeviceRemovalFeedbackTest` 里从详情（`Camera info`）进入的用例只走拒绝重试，替换正例只从清单进入；把 `CameraDeviceManager.kt:750` 的提示宿主限制为只在未选中详情时挂载，整类 13 项仍然全绿。按复审者临时用例 `reviewDetailReplacementVisible` 的做法（详情入口 `:519–541` + 替换样本 `:691–695`）补一条详情入口的替换正例，断言英文提示可见、`Camera info` 仍显示、清单标题不在语义树中、平台解除记录只有目标关联。
- 验收：先有红灯——宿主只在清单挂载时新用例变红、清单正例仍通过；提交版本单类全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#116 B-01；`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:750`；`app/src/test/java/com/saschl/cameragps/ui/device/DeviceRemovalFeedbackTest.kt:519`、`:691`。

### 134. 两台设备的移除结果在同一次重组前返回时丢失前一条提示（复审 B-02）
- 做什么：`CameraDeviceManager.kt:314–323` 的待显示提示只有一个值，`:510–514` 的在途集合只限制同一台设备；一台的 Wi-Fi 关闭挂起时另一台可以提交，两个不同名的替换结果在下一次组合读取之前先后写回，只有后一条进入 `GlassSnackbar` 的队列（静态推演，未实测）。把提示改成按结果入队（至少不覆盖尚未显示的值），并用可控的关闭等待与组合时钟写出复现：同一轮读取前完成的两个不同名替换都按返回顺序各显示一次，普通重组不重播。
- 验收：先有红灯——新用例在现状下变红（丢前一条）；提交版本单类全绿；同名合并（`GlassSnackbar.kt:91–106` 的去重）行为不变；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#116 B-02；`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:314`、`:510`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/glass/GlassSnackbar.kt:91`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/device/DeviceInfoDialogs.kt:238`。
