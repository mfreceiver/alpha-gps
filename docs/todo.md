# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-17

## P3

### 139. 常用手机横屏下 `WifiConnectionOverlay` 失败卡片与 `WifiPhotoViewer` EXIF 侧栏的滚动发现性与操作可达性

- 做什么：检查常用手机横屏下 `WifiConnectionOverlay` 失败卡片（`WifiConnectionOverlay.kt:345`）与 `WifiPhotoViewer` EXIF 侧栏（`WifiPhotoViewer.kt:1568`）的滚动发现性与操作可达性，确认末项及操作按钮在真实横屏下是否可达、是否需要补 `verticalScrollbar` 或微调布局交互，并补对应主机测试（不做 4 站点像素差分与 2× 英文强制矩阵检查）。
- 验收：两处容器在常用手机横屏下可发现可滚动且末项操作可达；对应主机测试通过；批次交付前 `scripts/check.sh` 末行 `check: PASS`。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-02；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiConnectionOverlay.kt:345`；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiPhotoViewer.kt:1568`。

### 138. 设备矩阵截图在下次设备验证时改用唯一 URI（低优先级）

- 做什么：下次需要跑设备截图时，顺手将 `ScrollableContentMatrixTest.saveScreenshot`（`ScrollableContentMatrixTest.kt:351`）从固定文件名先删后插改为写入带运行标识/时间戳的唯一路径并打印实际写入的 URI，避免 MediaStore 生成 `(1)` 后缀导致按原名拉取旧图。
- 验收：下次使用设备截图时按输出 URI 拉取到当次运行截图且文件大小大于 0；`scripts/check.sh` 末行 `check: PASS`（无需为对比截图改动生产文案或做像素差分）。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-01；`app/src/androidTest/java/com/saschl/cameragps/ui/ScrollableContentMatrixTest.kt:351`。
