# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-17

> 前端与动效的架构背景、逐条核查和完整转场规格表见 `docs/ui-architecture-plan-2026-12.md`（§0 为所有者决定与修订，与正文冲突时以 §0 为准）。阶段 1a、1b、2、3、4、5 与调试基建（调试包 x86_64、虚拟相机与虚拟照片库）已合入，落地状态见方案 §0.4，跨页反馈的逐组结论见方案 §0.5；原 #85 的真机确认已由所有者决定不做（`DECISIONS.md` D-032）。下文 `app/.../ui/` 指 `app/src/main/java/com/saschl/cameragps/ui/`，`sharednew/.../ui/` 指 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`。

## P2

## P3

### 138. 设备矩阵截图用固定文件名先删后插，按原名拉图可能拿到旧文件（复审 B-01）

- 做什么：`ScrollableContentMatrixTest.saveScreenshot`（`ScrollableContentMatrixTest.kt:351`）用固定文件名先删除再插入，MediaStore 会把后来的文件存成带 `(1)`、`(2)`、`(3)` 后缀的名字；复审者连跑整类后 `adb shell ls -lt` 看到同一格原图时间 20:28、后缀 (1) 20:30、(2) 20:37、(3) 20:38，原名仍是第一次的图。改成每次运行写进带运行标识的子目录（或文件名带时间戳），把实际写入的 URI 打到测试输出里，取图脚本按 URI 拉，并核对文件大小大于 0、时间戳属于本次运行。
- 验收：同一格连跑两次，两次拉到的图时间戳分别属于各自运行；两次之间改一行生产文案后再跑，两张图像素不同；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-01；`app/src/androidTest/java/com/saschl/cameragps/ui/ScrollableContentMatrixTest.kt:351`。

### 139. 未纳入滚动矩阵的四个容器在 2× 英文横屏下溢出却没有滚动条（复审 B-02）

- 做什么：复审者的临时主机探针（真实夹具，英文 2×，mdpi）显示下面这些容器内容超出、能滚，却不在 #73 的自动化目标里，也没有滚动条：`DeviceHeroLayout.kt:145`（并发故障下 640×180 整页可滚 596 px）与 `:197`（640×360 / 460 主区可滚 601 / 501 px）；`WifiPhotoViewer.kt:1568`（带 EXIF 的 640×360 侧栏可滚 539 px；`WindowClass.kt:24` 说明矮而宽的窗口归为横屏，真实横屏会走到这里）；`WifiConnectionOverlay.kt:345`（同窗 VPN 失败提示可滚 143 px）。逐处确认在真实横屏下末项是否可达、是否需要滚动条；需要的按 #73 的做法加 `verticalScrollbar` 与焦点层，各补同窗主机测试与截图；不需要的写明理由。
- 验收：四处各有结论（要改 / 不改及理由）；要改的先有红灯——撤掉滚动条的变异让新测试变红，提交版本全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-02；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/device/DeviceHeroLayout.kt:145`、`:197`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiPhotoViewer.kt:1568`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiConnectionOverlay.kt:345`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/theme/WindowClass.kt:24`。

### 145. 替换提示：补「一批两条提示各提交一次」的用例（复审 B-01）

- 做什么：`CameraDeviceManager.kt:325` 的已读清理只删第一条（`removeAt(0)`）时整类 18 项全绿——同批两条逐条提交后列表里还留着一条，下一批会再提交一次；`GlassSnackbar.kt:103-108` 的队列按文案判重，把多余的提交丢掉，现有用例只看展示（`DeviceRemovalFeedbackTest.kt:716-723`），所以看不出。补一条用例，记录去重之前的提交调用序列（或让残项再次入队时原提示已经离开队列），断言同批每条提示只提交一次。
- 验收：把 `:325` 改成只删第一条后，只有新用例变红；提交版本整类全绿；生产代码零改动（确实需要测试缝时先在本条写明再做）；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#142 B-01；`app/src/main/java/com/saschl/cameragps/ui/device/CameraDeviceManager.kt:325`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/glass/GlassSnackbar.kt:103-108`；`app/src/test/java/com/saschl/cameragps/ui/device/DeviceRemovalFeedbackTest.kt:716-723`。

### 146. 取消样本 #144 分不清调用者取消与超时分支自己抛出的超时异常（复审 B-01）

- 做什么：`SonyImageTransferTest.kt:700` 的 `thrown is CancellationException` 对 `TimeoutCancellationException` 也成立。把 `SonyImageTransfer.kt:420` 改成「调用者已取消时重抛刚捕获的超时」（普通超时仍返回 `Failed(Timeout)`）后整类 43 项全绿——#144 分不清「调用者取消」与「超时分支自己抛出的超时异常」。收紧 #144：取消处用明确的调用者取消信号，断言处验证异常来源，至少排除 `TimeoutCancellationException`。
- 验收：应用上面的变异后只有 #144 变红；还原后整类全绿；生产代码零改动；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#143 + #144 B-01；`sharednew/src/commonTest/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransferTest.kt:700`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:420`。
