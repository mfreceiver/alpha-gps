# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-02

## P1

### 56. 连接链路：统一带来源的每设备连接请求与持久意图提交
- 做什么：现在「保持连接的需求、发起一次连接、页面等结果」各走各的入口（配对交接、presence、恢复、开机批量、照片入口、页面按钮），设备启用状态的写入没有所有者。要做一个每设备的统一请求入口：请求带来源和本次身份；决策读系统关联、系统配对状态、数据库里最后的用户意图及其版本；用户每写一次意图，版本加一，补偿和撤回只按自己预期的版本做条件更新；开机批量改为逐台提交同类请求；长耗时读取返回后重新核对，旧请求不能落副作用。
- 验收：用真实数据库测「重新关联同一地址后，旧的配对交接不会把用户刚启用的相机关掉」、同值重复写入、进程重建、旧行迁移；用可暂停的数据库和假平台验证多个启动者只开一个句柄，全部失败且没有需求才停服务，另一台相机的保持连接不受影响；扩展表结构时保留旧的启用状态和设置。
- 依据：`app/src/main/java/com/saschl/cameragps/ui/device/AssociatedPairingHandoff.kt`（启用占位后按关联是否仍有效补偿写 `setDeviceEnabled(false)`）、`CameraDeviceDAO.kt`（启用状态只按地址更新）、`AppServices.kt`、`DeviceDetailServiceActions.kt`、`CameraDeviceCompanionService.kt`、`ServiceCommandRouter.kt`、`LocationSenderService.kt`、`ServiceShutdownCoordinator.kt`、`MainActivity.kt`。不得改变后台与退出语义、30 秒照片闸、持久化断开意图、Wi-Fi 的访问与尝试管线。

## P2

### 57. 连接链路：用受理回执替代页面猜阶段
- 做什么：连接请求被受理后，由业务返回「新建 / 加入已有尝试 / 被拒」以及带身份的终态；页面不再靠挂起标记和观察到的中间阶段推断某次点击的结果。照片入口只消费一次就绪，离页即作废。页面继续负责系统选择器、配对确认、二次断开确认和导航。
- 验收：同一帧里「连接中」变「出错」时页面立即显示失败；快速双击只发起一次；30 秒边界之后的迟到成功不打开照片页；旋转后状态一致；放弃等待不拆蓝牙。
- 依据：`DeviceConnectGate.kt`、`DevicePairingRequests.kt`、共享 `ui/device/DeviceDetailViewModel.kt`、`DeviceDetailStateStore.kt`、`app/.../ui/device/CameraDeviceManager.kt`。

## P3

### 59. 连接链路：可重复的跨层回放与握手预算校准
- 做什么：把「相机出现与消失、挂起的数据库读、手动断开、重新关联、授权晚到、两台相机、队列超时、页面退出」做成固定随机种子的序列回放，失败时输出最短事件序列；用真机日志校准握手总预算（影子值 135 秒 = 发现 30 秒 + 7 个 15 秒步骤），再决定是否设硬上限。
- 验收：回放断言每个句柄同一时刻至多一个在途读写、旧请求零副作用、每轮至多一次终态、每个资源释放一次；预算是否启用有真机数据支撑。
- 依据：`CameraLocationLinkingTest.kt`、`PresenceStartRequestsTest.kt`、`WifiRemoteControllerTest.kt`；`BleOperationQueue.kt`、`PairingRetryPolicy.kt`、`AppServices.kt`。
