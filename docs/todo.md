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

### 138. 设备矩阵截图用固定文件名先删后插，按原名拉图可能拿到旧文件（复审 B-01）

- 做什么：`ScrollableContentMatrixTest.saveScreenshot`（`ScrollableContentMatrixTest.kt:351`）用固定文件名先删除再插入，MediaStore 会把后来的文件存成带 `(1)`、`(2)`、`(3)` 后缀的名字；复审者连跑整类后 `adb shell ls -lt` 看到同一格原图时间 20:28、后缀 (1) 20:30、(2) 20:37、(3) 20:38，原名仍是第一次的图。改成每次运行写进带运行标识的子目录（或文件名带时间戳），把实际写入的 URI 打到测试输出里，取图脚本按 URI 拉，并核对文件大小大于 0、时间戳属于本次运行。
- 验收：同一格连跑两次，两次拉到的图时间戳分别属于各自运行；两次之间改一行生产文案后再跑，两张图像素不同；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-01；`app/src/androidTest/java/com/saschl/cameragps/ui/ScrollableContentMatrixTest.kt:351`。

### 139. 未纳入滚动矩阵的四个容器在 2× 英文横屏下溢出却没有滚动条（复审 B-02）

- 做什么：复审者的临时主机探针（真实夹具，英文 2×，mdpi）显示下面这些容器内容超出、能滚，却不在 #73 的自动化目标里，也没有滚动条：`DeviceHeroLayout.kt:145`（并发故障下 640×180 整页可滚 596 px）与 `:197`（640×360 / 460 主区可滚 601 / 501 px）；`WifiPhotoViewer.kt:1568`（带 EXIF 的 640×360 侧栏可滚 539 px；`WindowClass.kt:24` 说明矮而宽的窗口归为横屏，真实横屏会走到这里）；`WifiConnectionOverlay.kt:345`（同窗 VPN 失败提示可滚 143 px）。逐处确认在真实横屏下末项是否可达、是否需要滚动条；需要的按 #73 的做法加 `verticalScrollbar` 与焦点层，各补同窗主机测试与截图；不需要的写明理由。
- 验收：四处各有结论（要改 / 不改及理由）；要改的先有红灯——撤掉滚动条的变异让新测试变红，提交版本全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-02；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/device/DeviceHeroLayout.kt:145`、`:197`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiPhotoViewer.kt:1568`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiConnectionOverlay.kt:345`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/theme/WindowClass.kt:24`。
