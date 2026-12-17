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

### 148. 恢复系统驻留后，关联才消失或同址换主时没有补停路径（复审 C 类）

- 做什么：`DeviceDisassociationCoordinator.kt` 在移除设备被拒后恢复已经停掉的系统驻留，只拿到「启动入口正常返回」，应用不登记这次恢复（`presenceRestored` 只在该文件内使用，`AssociatedDeviceCompat.kt:156-190` 的结果类型里没有「恢复后关联是否仍在」）。若关联在恢复之后才真正消失，没有自动补停的路径；同址换主时按地址启动也可能赶上新的关联；平台是否自行撤销无法从代码确定。用主机替身覆盖「启动后关联消失」与「同址换主」两种情形，明确由谁清理（或为什么不清理）并写下理由。`presenceRestored` 不改变任何提示，不得向用户承诺「已恢复系统唤醒」。
- 验收：两种情形各有主机用例——要处理的先有红灯（撤掉处理的变异让新用例变红），不处理的写明依据与反证；清理责任落在哪个对象写进 `ARCHITECTURE.md` 对应段落；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#119 的 C 类与「批次收尾与交接」（所有者 2026-12-17 指示放入待办）；`app/src/main/java/com/saschl/cameragps/service/coordinator/DeviceDisassociationCoordinator.kt:36`、`:179`；`app/src/main/java/com/saschl/cameragps/service/AssociatedDeviceCompat.kt:156`；`app/src/test/java/com/saschl/cameragps/service/coordinator/DeviceDisassociationCoordinatorTest.kt:302`。

### 149. 滚动矩阵的截图补站点差分与多内容比例检查（#73 复审 C-01）

- 做什么：#73 的自动化只核对溢出标志并截公共列 D；复审者的两个变异表明「只在一个站点撤掉滚动条」和「改动滚动条几何」都不会让测试变红，公共列 D 只采一种内容比例（缩略图约 38.7 dp，碰不到 24 dp 下限）。给每个站点补两类检查：① 站点差分——同一格、同一轮里各截「有滚动条 / 没有滚动条」两张，两张的像素差必须落在该站点滚动条的位置；② 多内容比例——同一站点换几种内容长度截图，量出的缩略图长度不低于 `minThumbSize`（`ScrollbarLazyColumn.kt:67`，24 dp）。关闭滚动条的开关属于测试缝，需要时先在本条写明再加；截图文件名按 #138 的做法带运行标识。
- 验收：单站撤条的变异让对应站点的差分检查变红；把 24 dp 改小的变异让比例检查变红；提交版本全绿；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 的 C-01 与「批次收尾与交接」（所有者 2026-12-17 指示放入待办）；`app/src/androidTest/java/com/saschl/cameragps/ui/ScrollableContentMatrixTest.kt:351`；`sharednew/src/commonMain/kotlin/com/saschl/cameragps/sharednew/ui/components/ScrollbarLazyColumn.kt:67`。

### 150. 取消信号的来源约束：#144 的用例不靠测试常量认出调用者的取消信号（#146 复审 C-01）

- 做什么：`SonyImageTransferTest.kt:689` 给调用者的取消信号写了一句固定的文案，#144 的用例（`:683`）按「类型加 `message`」认它；把 `SonyImageTransfer.kt:420` 换成「只在调用者已取消时抛出一句文案照抄的普通 `CancellationException`」整类全绿（集成者数据点 x5、复审者的 ec）。让用例不依赖预先知道的常量：调用者信号每次运行带唯一标识，或按异常身份断言；两种写法都先在提交版本上确认是绿的，再对上述变异确认变红。冻结清单里「比较类型加 `message`」的口径（#146 的 C2）相应改写，先改口径再改用例；需要生产代码保证重抛的是同一个异常对象时，先在本条写明再做。
- 验收：上述变异只让 #144 变红；提交版本整类全绿；生产代码没有改动（确需改动时先在本条写明）；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#146 的 C-01 与「批次收尾与交接」（所有者 2026-12-17 指示放入待办）；`sharednew/src/commonMain/kotlin/com/saschl/cameragps/sharednew/remote/wifi/SonyImageTransfer.kt:420`；`sharednew/src/commonTest/kotlin/com/saschl/cameragps/sharednew/remote/wifi/SonyImageTransferTest.kt:683`、`:689`。

### 151. 把本批总结的流程调整定下来，写进工作规则

- 做什么：逐条决定并记录：① 复审的 B 类发现先进待办积压，是否派发、何时派发由所有者决定，不自动接着派发；② 编排期间每完成 3–4 项向所有者汇报一次再继续；③ 按风险裁剪流程——纯补测试、不改行为的条目可以省掉反向验收里的设备变异等环节，行为改动仍走全套；④ 会话连续运行超过一天，集成者主动提议换新会话；⑤ 该请示所有者的地方（换模型、扩大批次范围、一项引出下一项）先停下来问。顺序按 `AGENTS.md`「检查与决定」：先在 `DECISIONS.md` 追加动机、替代方案、影响与所有者结论，再改 `AGENTS.md`「分工与复审」。
- 验收：`DECISIONS.md` 新增一条，写明五点各自的取舍与理由；`AGENTS.md` 对应段落与新决定一致；`scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「批次收尾与交接」（集成者自评与建议；所有者 2026-12-17 指示「都放入待办」）。
