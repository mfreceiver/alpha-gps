# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-02

## P2

### 61. 连接链路：连接尝试在观察者安装前错过断链终态
- 做什么：修复「Connect 命令还在服务队列里等待（例如 Room 读挂起）时相机掉线，等命令执行并安装 watcher 时 `DeviceDisconnected` 已经过去，回执永不结算、页面停在“正在连接”」的竞态。先定语义：手动 Connect 在相机消失后应**继续等待**（autoConnect，等相机回来）还是**以失败/取消收尾**；两种选择对「相机没开时点连接」「30 秒照片闸」「presence 恢复」的影响不同，选定后再引入「尝试窗口 / 链路代次」：投递时记录代次，安装 watcher 时若代次已前进且未就绪则立即结算，同时保证该等待的继续等待。
- 验收：取消 `ConnectionReplayTest.retiringAParkedHandleSettlesTheReceiptThatJoinedAfterLinkLoss` 的 `@Ignore` 后通过；种子 `0–199` × 长度 `48/96` 全绿；`ALPHAGPS_REPLAY_EVENTS='Appear:B Connect:A PauseServiceRead:A Tick:B Connect:A Disappear:A'` 通过；后台与退出语义、30 秒照片闸、持久化断开意图、Wi-Fi 管线不变。
- 依据：`app/src/test/java/com/saschl/cameragps/service/coordinator/ConnectionReplayTest.kt:71`、`ConnectionReplayRig.kt:460`（`unfinished-receipt`）；`app/src/main/java/com/saschl/cameragps/service/coordinator/DeviceConnectionRequests.kt`（`watchDeviceConnection` / `serviceConnect`）、`app/src/main/java/com/saschl/cameragps/service/transport/AndroidBleTransport.kt`（句柄回收）。
