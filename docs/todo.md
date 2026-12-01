# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-01（v0.8.2 已发布；versionCode 见 gradle.properties）

## P1

### 实机复测照片入口和遥控取景
- 要做什么：在报告问题的相机上分别从拍摄、回看、结束照片传输三种状态进入遥控；另测 BLE 已就绪时打开照片、权限弹窗旋转和切到后台。
- 验收：每次照片点击只打开一次浏览页或给出可操作原因，权限返回不在后台重连。用移动镜头确认遥控显示实时画面；若仍显示回看，记录退出机身回看前后画面的变化。在各状态持续取景至少一分钟，记录是否再次出现 HTTP 提前结束、重试后画面及控制是否恢复。
- 补充验收：登记机型、固件、手机系统及构建；三种起点各移动镜头并拍一张，记录第二次开流来源与 PTP 是否仍就绪。验证下载中拒绝切换、退出重进不误关新会话、根退出仅结束 Wi-Fi。若怀疑移除拍后预览控制造成回归，按[实机裁决与发布门槛](design/wifi-entry/README.md#4-机身回看与取景中断)做单变量对照。统一发布的候选修复版为 v0.8.2，本项结果决定是否需要后续修复版。
- 依据：设备页 Wi-Fi 入口日志、`SonyLiveViewStream.kt`、`CameraHttpTransport.kt`；现场日志中首帧约 13 秒后出现 `Camera HTTP truncated`。

## P2

### 手机 VPN 禁止绕过时给出可操作的失败原因
- 要做什么：`AndroidCameraByteConnection.open` 捕获到绑定网络被拒（原因链含 `Binding socket to network … EPERM`）时映射为独立的失败类型，连接卡片说明「手机 VPN 正在运行且不允许绕过：在 VPN 应用中允许绕过、把本应用加入不代理列表，或暂时断开 VPN」，并提供「打开 VPN 设置」按钮；日志记录分类名。其它 IOException / SecurityException 仍归 `NetworkConnectionFailed`。
- 验收：开启「阻止不使用 VPN 的连接」的 VPN 时，遥控与照片传输都在同一位置失败并显示上述文案与按钮，日志出现分类名；关闭 VPN 后一次连接成功；单元测试覆盖 EPERM 分类与其它 IOException 的原有归类。
- 依据：2026-12-01 23:05 现场日志 `Binding socket to network 112 failed: EPERM (Operation not permitted)`（`AndroidPtpIpConnection.kt`、`WifiConnectionOverlay.kt`）。

## P3

### 22. JPG-only 提示对齐（0.2.1 复审 P3，待决策）
- 做什么：决定是否对齐 JPG-only 场景的提示语义——“无 JPG 且 RAW/HEIF 原件全部超限”的照片：网格仍显示原件大小 + 无 JPG 警示（NoJpeg），预览页回退原件计划为空显示“超限”并禁用下载；不误下载也不误报已保存，属 JPG-only 批量与手动 Original 动作的语义区别。
- 验收：明确对齐或不对齐并记录理由；若对齐，改提示文案并补用例。
- 依据：`WifiPhotoBrowser.kt` 下载悬浮区、`WifiFormatPolicy.kt` 计划生成。
