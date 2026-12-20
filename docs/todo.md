# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-20

## P3

### 138. 设备矩阵截图在下次设备验证时改用唯一 URI（低优先级）

- 做什么：下次需要跑设备截图时，顺手将 `ScrollableContentMatrixTest.saveScreenshot`（`ScrollableContentMatrixTest.kt:351`）从固定文件名先删后插改为写入带运行标识/时间戳的唯一路径并打印实际写入的 URI，避免 MediaStore 生成 `(1)` 后缀导致按原名拉取旧图。
- 验收：下次使用设备截图时按输出 URI 拉取到当次运行截图且文件大小大于 0；`scripts/check.sh` 末行 `check: PASS`（无需为对比截图改动生产文案或做像素差分）。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-01；`app/src/androidTest/java/com/saschl/cameragps/ui/ScrollableContentMatrixTest.kt:351`。

### 145. 没有 Wi-Fi 硬件的设备上隐藏遥控入口（低优先级）

- 做什么：设备没有 `android.hardware.wifi` 特性时，设备页不再提供照片传输 / 遥控入口，或进入时直接说明「此设备没有 Wi-Fi」，而不是等到连接时才报「Wi-Fi 未开启」。上游 `f2b0fd7b` 让控制器可空并给 `DeviceDetailScreen` 加 `wifiRemoteAvailable`；本项目里 `AppServices.wifiRemote` 被多个页面直接读取（`AndroidWifiRemoteScreen.kt:37`、`AndroidWifiRemoteControlScreen.kt:32`），需要单独设计，不照搬。
- 验收：主机测试里去掉 `FEATURE_WIFI` 后，设备页不显示遥控入口或显示明确说明；有该特性时行为不变；`scripts/check.sh` 末行 `check: PASS`。
- 依据：提交 `edcf3ad0` 只做了崩溃防护与清单的非必需声明；`sharednew/src/androidMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/AndroidWifiRemote.kt` 的 `hasWifiHardware`；上游 `d53674ae` 的 `f2b0fd7b`。
