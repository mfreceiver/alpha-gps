# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-27

## P1

- #146 统一设备清单、详情和通知的定位状态。无首点、过期、联动关闭、双机与恢复不误报断开，保留写入和真实断开提醒。依据 [阶段二](plan-1.0.md) 及 AndroidDeviceListDataSource、TransmissionNotificationCoordinator。
- #147 修复主机结果计数，消除已过期的能力、隐私和缓存说明。跳过用例单列，零实际执行拒绝通过，双语资源与可用入口一致。依据 [阶段一](plan-1.0.md) 及 scripts/check.sh、privacy.md、docs/wifi-architecture.md。

## P2

- #148 完善定位源恢复、可选精度限制、授权及启动异常。失效有界重试，撤权停止，默认策略兼容，设备出现与消失顺序测试通过。依据 [阶段三](plan-1.0.md) 及 PlatformLocationSource、RebootReceiver。
- #149 优化图库索引、批量计划、保存记录和缩略图统计。验证大图库复用、下载中免重算、有界统计、重复滚动。依据 [阶段四](plan-1.0.md) 及 WifiRemoteController、WifiPhotoBrowser。
- #150 修复部分下载后的隐藏选择与累计统计，完善失败分类、格式说明和可选本地下载历史。验证跨日、重试、取消、换卡和清除记录。依据 [阶段四](plan-1.0.md) 及 WifiRemoteScreen、WifiFormatPolicy。
- #151 完善 PTP/IP 失帧退出、HEIF 取消及并发、取景数据复制。验证释放等待者、不重发动作、旧图隔离和分片正确性。依据 [阶段五](plan-1.0.md) 及 PtpIpCommandQueue、heif_jni.cpp、SonyLiveViewFrameDecoder。
- #152 依次发布五个 patch，核对升级、兼容性和复审结果后发布 1.0.0。逐版 --full 通过，签名、tag 与下载摘要对账。依据 [发布方案](plan-1.0.md) 与 D-061。

## P3

- #153 核查测试耗时、Lint 与可维护性，随阶段调整有收益的部分，保留既有配对时间断言和架构冻结范围。验收为定向测试与前后数据对照。依据 [收口方案](plan-1.0.md) 与 PairingManagerTest、Lint 报告。
