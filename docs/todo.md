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

### 64. v0.15.0 收尾与发版
- 做什么：预览页竖屏新布局（所有者 2026-12-03 最新思路：格式标签跟在文件名后、不显示文件大小、详情按钮放参数条右端、下载居中）替换上一版「一行坞」，经所有者看渲染确认；Hydrogen 复核二提出的参数条双焦点目标已修；`--no-build-cache` 全量验证；之后发版 v0.15.0（主仓库 + GitHub）。更新说明 `whats_new_0150_*` 与 `alphagps.versionCode=39` 已就绪。
- 验收：四项 Gradle 任务与两套守卫 `--strict` 通过；Hydrogen 通过；`release_build.sh 0.15.0` 与 `--publish-only` 退出 0；发版后 `docs/todo.md` 清空。
- 依据：`AGENTS.md`「构建与发版要点」；`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/whatsnew/ReleaseNotes.kt`；`gradle.properties`。
