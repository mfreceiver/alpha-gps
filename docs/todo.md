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

### 63. 预览页（竖屏）：信息条与操作行位置固定，顶栏下加一条简略 EXIF
- 做什么：`PortraitViewer` 不再按拟合后的图片高度把「信息条 + 操作行」垫进照片区。改为：顶栏下一条 EXIF 玻璃条（快门 · 光圈 · ISO · 焦距，沿用实时取景只读条的样式；EXIF 未读到时只显示分辨率），照片居中在 EXIF 条与信息条之间，信息条与操作行固定在照片区下方、胶片条上方。近方形 / 横屏布局不动（右侧面板已常驻拍摄参数）。
- 验收：图片加载前后，信息条与 `viewerActionRow` 的 `boundsInRoot` 不变；照片区与信息条 / 操作行不重叠；EXIF 条按 `ViewerDetails.exif` 有值的格显示；Robolectric 截图经所有者确认。
- 依据：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiPhotoViewer.kt:606-641`（`PortraitViewer`）；`docs/design/ui-v3/mockups/view_port.svg`、`view_full.svg`（原设计：信息条在照片下方、胶片条上方）；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/remote/WifiRemoteParametersSheet.kt:268-316`（`RemoteTopReadOnlyStrip`）；所有者 2026-12-03 第 8 条意见。

## P2

### 64. v0.15.0 收尾与发版
- 做什么：更新说明 `whats_new_0150_*`（中英）、`alphagps.versionCode=39`、`--no-build-cache` 全量验证、Hydrogen 审阅；经所有者确认后发版（主仓库 + GitHub）。
- 验收：四项 Gradle 任务与两套守卫 `--strict` 通过；Hydrogen 通过；`release_build.sh 0.15.0` 与 `--publish-only` 退出 0；发版后 `docs/todo.md` 清空。
- 依据：`AGENTS.md`「构建与发版要点」；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/whatsnew/ReleaseNotes.kt`；`gradle.properties`。
