# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-19

## P2

### 139. 发版脚本离线自测的沙箱仓库随宿主全局 git 配置而失败

- 做什么：让会新建临时仓库并提交的自测（`release_github_test.sh`、`release_version_code_test.sh`、`release_version_inject_test.sh`）的沙箱自洽——每个沙箱仓库显式设置 `core.hooksPath`（空目录或本仓库钩子副本）与 `user.name` / `user.email`，不继承宿主的全局配置；不改宿主配置、不加 `--no-verify`、不跳过测试。
- 验收：在设有全局 `core.hooksPath`（指向外部 pre-commit 钩子）的宿主上 `scripts/check.sh` 末行 `check: PASS`；在 `GIT_CONFIG_GLOBAL=/dev/null` 且身份仅由环境变量给出的环境下同样 `check: PASS`；`bash scripts/check_test.sh` 通过，自测仍不联网、不碰真实仓库。
- 依据：2026-12-19 `v0.17.1` 发版前后在发布提交上两次 `scripts/check.sh` 都停在 `release_github_test exit=1`：带宿主全局配置时报 `ERROR [global pre-commit]: gitleaks detected potential secret(s) in staged changes.`（合成假 token 被宿主钩子拦，同一原因使单独运行的 `release_version_code_test` 93/122、`release_version_inject_test` 35/40）；用 `GIT_CONFIG_GLOBAL=/dev/null` 隔离后改报 `致命错误：无法自动探测邮件地址`，再补环境变量身份仍有全链场景不通过，说明这三份自测目前只能在特定宿主配置下评估。登记位置 `scripts/check.sh:37-41`。

## P3

### 138. 设备矩阵截图在下次设备验证时改用唯一 URI（低优先级）

- 做什么：下次需要跑设备截图时，顺手将 `ScrollableContentMatrixTest.saveScreenshot`（`ScrollableContentMatrixTest.kt:351`）从固定文件名先删后插改为写入带运行标识/时间戳的唯一路径并打印实际写入的 URI，避免 MediaStore 生成 `(1)` 后缀导致按原名拉取旧图。
- 验收：下次使用设备截图时按输出 URI 拉取到当次运行截图且文件大小大于 0；`scripts/check.sh` 末行 `check: PASS`（无需为对比截图改动生产文案或做像素差分）。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-01；`app/src/androidTest/java/com/saschl/cameragps/ui/ScrollableContentMatrixTest.kt:351`。

### 140. 补写液态玻璃批次（`v0.17.0..v0.17.1`）的复审与签收记录

- 做什么：在 `docs/audit-2026-12-plan.md` 第 8 节补本批（Wave 1 四条车道、Wave 2 接线、sol 对 A1–A6 的四轮复审）的复审与签收记录：每轮复审的提交范围、A 类发现与闭环提交、复审人与结论；提交号按 `docs/history-rewrites.md` 的 2026-12-19 对应表换算成新号；发版前完整 `scripts/check.sh` 的实际状态如实写（见 #139），真机项写「所有者决定不做真机验证」。由掌握当批记录的人写，不在记录里的部分标「未复审」，不代签。
- 验收：第 8 节有本批条目且范围、发现、闭环提交、结论齐全；引用的提交号在新历史上都能解析到对应提交。
- 依据：`AGENTS.md`「分工与复审」要求签收记录写在 `docs/audit-2026-12-plan.md` 第 8 节；当前第 8 节最后一条为 2026-12-15 的条目，本批发版（`2862014a`，tag `v0.17.1`）前没有留下记录。

