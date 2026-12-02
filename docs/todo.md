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

### 55. v0.9.0 真机复测：连接链路与设备页
- 做什么：v0.9.0 改了握手失败的处理和设备页，发版后第一次接相机时逐项确认。用现场小米机与一台 API 低于 37 的 arm64 手机各走一遍，记下机型、系统 API、相机型号与固件、应用版本和起始状态。
  1. 握手超时：连接过程中让相机不应答（握手时关机或拿远）。预期约 15 秒内（发现阶段最长 30 秒）设备页显示「蓝牙连接超时」并给出「连接」，不再停在「正在连接蓝牙…」；再点「连接」能重新连上；运行日志里每次尝试只有一条握手摘要。
  2. 保持连接：对开了「保持连接」的相机重复上一步，确认之后的自动恢复路径仍会重新连接，不需要每次手动点。
  3. 写入被拒：在运行日志里查必需的握手步骤是否出现 `Writing characteristic failed. Result: 201` 并导致失败；出现就记下相机与系统版本。
  4. 纯 GPS：三次冷连、一次自动重连（先在无定位处，再移到可定位处）；两台相机同时有需求时断开其中一台，另一台继续写入。
  5. 照片传输：点「照片传输」后在蓝牙等待时离页再进；批准与拒绝网络各一次；同机同用途重进；由照片切到遥控。
  6. 设备页十种状态逐个走查（已连接、连接中、断开中、未连接、链路失败、机身暂停定位、写入失败、信号弱、未配对、配对中），亮与暗、中与英、横屏、TalkBack、200% 字号各看一遍；Home、锁屏、切应用、划卡、根页 Back 的退出语义不变。
- 验收：每组都有「通过 / 不通过 / 未测」的结论；不通过的写明复现步骤并新建待办。
- 依据：`AGENTS.md`「Android 后台与退出语义」；`CameraSessionOrchestrator.kt` 的 `failRequiredSetup`；`AndroidBleTransport.kt` 的 `writeCharacteristicCompat`；`docs/design/ui-v4/README.md`。

### 56. 连接链路：统一带来源的每设备连接请求与持久意图提交
- 做什么：现在「保持连接的需求、发起一次连接、页面等结果」各走各的入口（配对交接、presence、恢复、开机批量、照片入口、页面按钮），设备启用状态的写入没有所有者。要做一个每设备的统一请求入口：请求带来源和本次身份；决策读系统关联、系统配对状态、数据库里最后的用户意图及其版本；用户每写一次意图，版本加一，补偿和撤回只按自己预期的版本做条件更新；开机批量改为逐台提交同类请求；长耗时读取返回后重新核对，旧请求不能落副作用。
- 验收：用真实数据库测「重新关联同一地址后，旧的配对交接不会把用户刚启用的相机关掉」、同值重复写入、进程重建、旧行迁移；用可暂停的数据库和假平台验证多个启动者只开一个句柄，全部失败且没有需求才停服务，另一台相机的保持连接不受影响；扩展表结构时保留旧的启用状态和设置。
- 依据：`app/src/main/java/com/saschl/cameragps/ui/device/AssociatedPairingHandoff.kt`（启用占位后按关联是否仍有效补偿写 `setDeviceEnabled(false)`）、`CameraDeviceDAO.kt`（启用状态只按地址更新）、`AppServices.kt`、`DeviceDetailServiceActions.kt`、`CameraDeviceCompanionService.kt`、`ServiceCommandRouter.kt`、`LocationSenderService.kt`、`ServiceShutdownCoordinator.kt`、`MainActivity.kt`。不得改变后台与退出语义、30 秒照片闸、持久化断开意图、Wi-Fi 的访问与尝试管线。

## P2

### 57. 连接链路：用受理回执替代页面猜阶段
- 做什么：连接请求被受理后，由业务返回「新建 / 加入已有尝试 / 被拒」以及带身份的终态；页面不再靠挂起标记和观察到的中间阶段推断某次点击的结果。照片入口只消费一次就绪，离页即作废。页面继续负责系统选择器、配对确认、二次断开确认和导航。
- 验收：同一帧里「连接中」变「出错」时页面立即显示失败；快速双击只发起一次；30 秒边界之后的迟到成功不打开照片页；旋转后状态一致；放弃等待不拆蓝牙。
- 依据：`DeviceConnectGate.kt`、`DevicePairingRequests.kt`、共享 `ui/device/DeviceDetailViewModel.kt`、`DeviceDetailStateStore.kt`、`app/.../ui/device/CameraDeviceManager.kt`。

### 58. 设备页真机评图与细节收尾
- 做什么：在真机上看正式机身图的效果——亮与暗主题下的抠图边缘、暗色漫光、小尺寸下的可辨认度；决定是否缩短指标格标签（390 dp 宽时会折成两行）。
- 验收：亮暗底边缘无杂色、机身与背景分离清楚；标签改为一行，或明确保留折行并更新 `docs/design/ui-v4/README.md`。
- 依据：`docs/design/ui-v4/README.md` 第 5、10 节；`sharednew/.../ui/device/DeviceHeroContent.kt` 的 `DeviceIndicatorStrip`。

## P3

### 59. 连接链路：可重复的跨层回放与握手预算校准
- 做什么：把「相机出现与消失、挂起的数据库读、手动断开、重新关联、授权晚到、两台相机、队列超时、页面退出」做成固定随机种子的序列回放，失败时输出最短事件序列；用真机日志校准握手总预算（影子值 135 秒 = 发现 30 秒 + 7 个 15 秒步骤），再决定是否设硬上限。
- 验收：回放断言每个句柄同一时刻至多一个在途读写、旧请求零副作用、每轮至多一次终态、每个资源释放一次；预算是否启用有真机数据支撑。
- 依据：`CameraLocationLinkingTest.kt`、`PresenceStartRequestsTest.kt`、`WifiRemoteControllerTest.kt`；`BleOperationQueue.kt`、`PairingRetryPolicy.kt`、`AppServices.kt`。

### 22. JPG-only 提示对齐（0.2.1 复审 P3，待决策）
- 做什么：决定是否对齐 JPG-only 场景的提示语义——“无 JPG 且 RAW/HEIF 原件全部超限”的照片：网格仍显示原件大小 + 无 JPG 警示（NoJpeg），预览页回退原件计划为空显示“超限”并禁用下载；不误下载也不误报已保存，属 JPG-only 批量与手动 Original 动作的语义区别。
- 验收：明确对齐或不对齐并记录理由；若对齐，改提示文案并补用例。
- 依据：`WifiPhotoBrowser.kt` 网格大小标签、`WifiPhotoViewerModel.kt` 预览下载动作、`WifiFormatPolicy.kt` 计划生成。
