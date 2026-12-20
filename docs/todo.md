# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-20

## P1

### 141. 两个自测的临时目录创建失败后仍然执行 git（落到当前检出）

- 做什么：`scripts/architecture_guard_test.sh:42-50` 与 `scripts/release_test.sh:23` 的沙箱目录用 `mktemp -d` 创建，失败时不退出，后面的 `git -C ""` 指向当前检出，可能把本地改动提交进去。改成创建失败立即退出，并在提交前断言沙箱目录在夹具根之下。
- 验收：把 `TMPDIR` 指向不可写路径后两个自测都以非零退出码结束，当前检出的 `git status --short` 前后一致。
- 依据：独立评估 `a2c7e916..1b8c8ad2`「必须修」第 2 条（`DECISIONS.md` D-058 之后所有者要求的那次评估）。

### 142. 发版自测检查假 curl 记录的参数

- 做什么：`scripts/release_test.sh:60` 把 curl 的参数记进了日志，但 `:361` 只查 stdout/stderr，凭据进了参数仍然通过。补上三条断言：口令与 token 不出现在任何 curl 参数里、认证只经 `-K -` 配置流、下载对账请求不带 Authorization。
- 验收：把假口令拼进任一 curl 参数后用例 7 转红；正常情况下 `scripts/release_test.sh` 仍是全部通过。
- 依据：`DECISIONS.md` D-057；同上评估「必须修」第 3 条。

## P2

### 143. 按独立评估补回的小用例（每条不超过 10 行）

- 做什么：
  - `pre-push` 对注解 tag 消息里的指纹命中（`scripts/git_hooks_test.sh:91` 附近）。
  - 两个界面守卫扫到空目录时退出 2（`scripts/ui_style_guard.sh:85`、`scripts/ui_motion_guard.sh:386`）。
  - 发版：非白名单重定向、二次跳转、API 错误体不回显、同名不同 sha 的资产中止、HEAD 领先 tag 时「加了又删」的改动（`scripts/release_build.sh:319、328、413、447、609`）。
  - 发布包多出第三种语言（`scripts/release_assert_apk.sh:102`）；版本注入的残留备份与还原失败时保留备份（`scripts/release_version_inject.sh:26、41`）。
  - 扫描器对合成 token 与路径的命中（`scripts/release_fingerprint_scan.py:221`）；`rl_log_filter` 对普通 URL 的打码（`scripts/release_lib.sh:623`）；Lint 门禁不读预放的旧干净报告（`scripts/lint_gate_test.sh:57`）。
  - 四处可能假绿：`scripts/release_test.sh:282、285、341`（下载请求确实发出、零 push、远端 tag 未动）与 `scripts/git_hooks_test.sh:92`（删除前先确认建 tag 成功）。
- 验收：每条用例在它守的那段代码被改坏时转红；补完后 `scripts/release_test.sh` 仍不超过约 550 行。
- 依据：同上评估「建议补回」清单。

## P3

### 144. 指纹扫描器不检查字节码里的绝对路径

- 做什么：`scripts/release_fingerprint_scan.py:17` 的 `/home/` 规则要求前一个字节不是字母数字，Python 字节码里的路径前恰好是长度字节，漏检。现在只靠 `.gitignore` 的 `__pycache__/` 挡住。评估是否给 `__pycache__/` 与 `*.pyc` 路径加一条独立规则（按 D-054 先在 `DECISIONS.md` 记一条，再改规则和它的反例）。
- 验收：往夹具提交一个含绝对路径的 `.pyc` 后，全量扫描报命中。
- 依据：2026-12-20 合并拆除批次时一次 `git add -A` 带进了字节码，由评估发现后在推送前移除（`e8b5a519`）。

### 138. 设备矩阵截图在下次设备验证时改用唯一 URI（低优先级）

- 做什么：下次需要跑设备截图时，顺手将 `ScrollableContentMatrixTest.saveScreenshot`（`ScrollableContentMatrixTest.kt:351`）从固定文件名先删后插改为写入带运行标识/时间戳的唯一路径并打印实际写入的 URI，避免 MediaStore 生成 `(1)` 后缀导致按原名拉取旧图。
- 验收：下次使用设备截图时按输出 URI 拉取到当次运行截图且文件大小大于 0；`scripts/check.sh` 末行 `check: PASS`（无需为对比截图改动生产文案或做像素差分）。
- 依据：`docs/audit-2026-12-plan.md` 第 8 节「待办批次」#73 B-01；`app/src/androidTest/java/com/saschl/cameragps/ui/ScrollableContentMatrixTest.kt:351`。
