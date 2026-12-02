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

### 62. 连接链路：停放句柄因离场被回收时，未结算该地址的后台连接等待
- 做什么：修复「相机断链已上报后，后台请求（Resume / Presence / Boot）在原停放句柄上新建等待；随后相机被判离场，停放句柄被回收——断链已上报，不再发 `Disconnected`，这个等待永不结算」。残留的等待留在 `DeviceConnectionRequests.running` 里，之后页面点「连接」会并入它且不再向服务发命令，页面一直转圈，相机回来也不会重连，直到取消。方向：回收停放句柄成功时，按地址把该等待及其并入者结算为 `Cancelled`（与已安装观察者收到 `DeviceDisconnected` 的结果一致）；不改回收条件，不断开其它句柄。
- 验收：`ALPHAGPS_REPLAY_EVENTS='PauseServiceRead:A ReplaceStart:B Appear:A ReplaceStart:B Disappear:B'` 通过并固化为显式事件回归用例；单元测试覆盖「后台等待被结算且观察者释放」「并入它的页面回执得到 `Cancelled`，再次点连接会打开新句柄」「句柄未被回收时不结算」；默认种子、`ALPHAGPS_REPLAY_SEEDS=0..999 ALPHAGPS_REPLAY_LENGTHS=48`、`ALPHAGPS_REPLAY_SEEDS=0..199 ALPHAGPS_REPLAY_LENGTHS=96` 全绿；后台与退出语义、30 秒照片闸、持久化断开意图、Wi-Fi 管线不变。
- 依据：`app/src/test/java/com/saschl/cameragps/service/coordinator/ConnectionReplayRig.kt:480`（`unreleased-observer-or-command`）；`app/src/main/java/com/saschl/cameragps/service/coordinator/ServicePresenceCoordinator.kt`（`retireParkedHandle`）、`DeviceConnectionRequests.kt`（`serviceConnect` / `joinConnection` / `finish`）、`app/src/main/java/com/saschl/cameragps/service/transport/GattConnectionRegistry.kt`（`retireParkedHandle` 只在首次上报时发事件）。
