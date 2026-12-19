# 历史改写对应表

改写历史之后，提交说明、复审证据、日志和外部笔记里记的旧提交号在这张表里换成新提交号。表里的每一次改写都不改作者、提交者与时间；范围之外的提交哈希不变。

| 日期 | 范围 | 旧链顶 → 新链顶 | 随之迁移的标签 | 对应表 |
|---|---|---|---|---|
| 2026-11 | 自有提交全部（两次） | 未记录 | 10 个 `v0.*` 标签，未记录 | 无（摘要见 `AGENTS.md`「历史已净化」） |
| 2026-12-10 | `main` 最后 18 个提交，只改提交说明 | `fa024519` → `7baf8b0c` | 无 | `docs/audit-2026-12-plan.md` 第 8 节（`DECISIONS.md` D-029） |
| 2026-12-15 第一次 | `7baf8b0c` 之后的 46 个提交，只换 4 个文档对象里的一个字面量 | 输入端点 `57a08449`（第一次输入链，第 46 项，已作废）→ 输出端点 `c03c3cca`（第一次输出链，第 46 项，已作废；现行链同序位 `281d9b1d`） | `v0.16.3`：`ae28a781` → `15f4d2f3`；`v0.16.4`：`a3cd2b28` → `652b7772`（两个标签现在指向 `fa468273`、`abfcbcdc`，见第二次改写一行） | 本页对应表（`DECISIONS.md` D-043） |
| 2026-12-15 第二次 | `7baf8b0c` 之后的 49 个提交，只换 2 个文档对象里的一处字面量 | 输入端点 `8d72ef47`（第二次输入链，第 49 项，已作废）→ 输出端点 `34966b34`（第二次输出链，第 49 项） | `v0.16.3`：`15f4d2f3` → `fa468273`；`v0.16.4`：`652b7772` → `abfcbcdc` | 同一张对应表（`DECISIONS.md` D-046） |
| 2026-12-19 | `v0.17.0`（`367e5a89`）之后的 10 个提交（当时都未推送），只换 1 个测试夹具 blob 里的 1 处字面量 | `da339704` → `77117eaa` | 无（本地标签 `v0.17.1` 尚未推送，删除后在新链顶之后的提交上重打） | 本页「2026-12-19」一节 |

## 2026-12-15 第一次（`DECISIONS.md` D-043）

- **改了什么**：`DECISIONS.md` 与 `docs/audit-2026-12-plan.md` 的旧版本里引用的一处署名尾注邮箱字面量换成 `noreply@example.invalid`（4 个 blob，各 1 处）。提交对象逐个取原始字节，只换 `tree` 与 `parent` 行；提交说明没有改，说明里引用的更早的旧号按上一次的对应表换算。
- **没改什么**：`7baf8b0c` 及更早的提交、其余 36 个本地标签与 `int/pre-r9`（订正：原先写 35 个，当时本地共 38 个标签）；链顶的树与改写前逐字节相同。
- **怎么核对**：`git rev-parse 281d9b1d~46 57a08449~46` 都是 `7baf8b0c`（按改写链顶数，不对 `main` 数：之后的新提交会让偏移失效；订正：第一次改写后的链顶是 `c03c3cca`，第二次改写后换算为 `281d9b1d`）；`git diff 57a08449 281d9b1d` 为空（旧链顶在本机对象库回收之前还能从 reflog 找回）；第一次改写前与现在两条链各有 46 个提交、4 个 blob、15 个树不同，其余对象相同。
- **完整对象号（第一次改写后的号，现已作废）**：`57a084491bf692d20b0d5a9ce6b1b114965dc649` → `c03c3cca183abe8225204ce0be09e766b8bfdf12`；`ae28a781495e01baa953b4387ef87e7281f0d64e` → `15f4d2f3ad5174cfac844942632f3d964627199e`；`a3cd2b28f4ee3eee01d968f8b56178794af88063` → `652b7772344f2a187a8114ab92458736590c0a2b`。现在的号见下一节。

## 2026-12-15 第二次（`DECISIONS.md` D-046）

- **为什么**：第一次改写的复审（sol，2026-12-15）发现第二次输入链（已作废）第 1–8 项，即 `15f4d2f3`（当时的 `v0.16.3`）到 `73c66144~1`（即 `5557ba60`）这 8 个提交的 `DECISIONS.md` 里，D-029「影响」一条写着本机远端名的远端引用写法；对应第二次输出链（现行链）第 1–8 项 `fa468273` 到 `8f7c4958` 为清理后的结果。这种写法没有格式特征，指纹扫描拦不住；所有者决定再改写一次。
- **改了什么**：`DECISIONS.md` 旧版本里的那一处换成「主仓库与 GitHub 的 `main`」（与 2026-12-13 订正后的现行文案相同；2 个 blob，各 1 处）。提交对象逐个取原始字节，只换 `tree` 与 `parent` 行；提交说明没有改，说明里引用的旧号按上一次的对应表换算。
- **没改什么**：`7baf8b0c` 及更早的提交、其余 36 个本地标签与 `int/pre-r9`；`main` 与 `v0.16.4` 的树与改写前逐字节相同，`v0.16.3` 的树只差 `DECISIONS.md`。
- **怎么核对**：`git rev-parse 34966b34~49 8d72ef47~49` 都是 `7baf8b0c`（按改写链顶数，不对 `main` 数；`8d72ef47` 是已作废的旧链顶）；第一次改写后的链顶换算过来是链上第 46 个提交，`git rev-parse 281d9b1d~46 57a08449~46` 也都是 `7baf8b0c`（`57a08449` 是第一次改写前的旧链顶，已作废）；`git diff 8d72ef47 34966b34`、`git diff 652b7772 abfcbcdc` 为空，`git diff 15f4d2f3 fa468273` 只有 `DECISIONS.md`（已作废的旧提交在本机对象库回收之前还能从 reflog 找回）；49 对提交里 8 对的树不同，都在 `DECISIONS.md`；新旧两条链各有 49 个提交、2 个 blob、8 个树不同，其余对象相同；`git log -S'<远端名>/' main v0.16.3 v0.16.4` 为 0。
- **完整对象号（左边都是已作废的第一次改写后的号）**：链顶 `8d72ef479bd93fa9a6f92a5af7ee6dd821361545` → `34966b34ae1b8927a8eca6eec5863b3b7f93755b`；`v0.16.3`：`15f4d2f3ad5174cfac844942632f3d964627199e` → `fa46827399b3610be398993f975d74912ba92d75`；`v0.16.4`：`652b7772344f2a187a8114ab92458736590c0a2b` → `abfcbcdc35fed1c1ff97ea3072ff2adbdae74e1e`；第一次改写后的链顶（第 46 个提交）：`c03c3cca183abe8225204ce0be09e766b8bfdf12` → `281d9b1d7a64d144addc729fd879225d46277302`。

## 对应表（两次改写合并）

「第一次改写后（已作废）」一列的 49 个旧号，在 `main` 可达的提交说明里出现在两个提交里：两次改写之间写下的（例如原 `4311e023`、现为 `c61a6b28` 的说明引用了 `413a48e0`），以及第二次改写之后仍引用旧号的（例如 `9f9ce7cb` 的说明引用了 `8d72ef47`、`c03c3cca`）。按 `main` 的当前树核对，这 49 个号只出现在本表、本文档的说明、`DECISIONS.md` 与 `docs/audit-2026-12-plan.md` 于第二次改写之后写入或修订的两次改写、复审、强推与清理记录里：入库文件中的常规任务引用已经换算过，其余入库文件均未命中；`main` 较早的可达版本不计入这份文件清单，其中仍有换算前的引用（见 `docs/audit-2026-12-plan.md` 第 8 节「引用换算」）与后来已移出的 `docs/todo.md` 条目。在可达历史之外，本机不入库归档里主要集中在 `archive-20261215/`（后续盘点与复审材料也会引用这些旧号）：其中 `archive-20261215/` 内包括两次改写各自的清单、映射、脚本与核对日志（`rewrite1/`、`rewrite2/`）、两次改写之间写下的材料（`commit-msg/commit-msg-20261215-gh.txt`、`review/history-github-sol-r1/`），以及第二次改写之后写下的复审报告、熔断记录、检查日志与清理记录（`review/history-github-sol-r2/` 至 `r6/report.md`、`review/history-github-circuit-breaker/`、`checks/` 与 `CLEANUP.md`）；涉及工作项引用时，查表一律按「现在」一列换算。此表的「已作废」只指从现行 `main`、`v0.16.3`、`v0.16.4` 均不可达（`git merge-base --is-ancestor` 退出 1），不推断对象已被回收、`git rev-parse` 失败或远端已同步：本机对象库回收之前，主检出里 `git rev-parse` 这些号仍然成功（`git merge-base --is-ancestor 8d72ef47 main` 返回 1），不要拿「能解析」当作它们还在用的依据。命令 `57a08449~46` 里的「已作废」只绑起算号 `57a08449`，不绑结果 `7baf8b0c`（两条链共用的基线，仍可从现行 `main` 可达）。

| 第一次改写前 | 第一次改写后（已作废） | 现在 | 主题 |
|---|---|---|---|
| `ae28a781` | `15f4d2f3` | `fa468273` | build(hooks): 提交说明不带署名尾注：入库钩子、自测与 D-029 |
| `a9c375f8` | `80230478` | `a71cd895` | chore(git): B8 / F-E14 忽略默认签名落点 /app/keystore.jks |
| `bfc3ac9c` | `6ca73453` | `372c1476` | docs: 落定 D-025/D-030/D-031 并完成 Wave 0 待办与执行方案校准 |
| `08b7cf74` | `ba4d55e9` | `13f35951` | fix(device): #101 保护配对选择器结果里的蓝牙名称与地址读取 |
| `f24ff354` | `acf96fd0` | `54c398e3` | fix: guard CompanionDeviceManager disassociate rejections (#102) |
| `f8cab355` | `fcaa67b7` | `f87c8e99` | fix(wifi): #103 区分传输写入与 prepare 阶段的取消与 I/O 异常重叠 |
| `534738bb` | `197d5a04` | `4adede0c` | test(wifi): #105 照片存储设备测试改为行为验收并收紧清理所有权 |
| `d30ad96b` | `5557ba60` | `8f7c4958` | docs: 登记设备测试结果守卫待办 #113（退出码 0 不等于测试执行过） |
| `1d7e97b3` | `73c66144` | `ce725ab2` | docs: 落定 D-032 至 D-035，登记 Wave 1 复审处置与待办校准 |
| `31acc79a` | `ea0430c9` | `be45d751` | feat(scripts): #115 入库 pre-push 钩子，推送前扫描新增的 Git 对象 |
| `bd7fc178` | `51897848` | `2ae5023f` | fix(device): #114 Wave 1 复审必修项：读不到关联时保留本地设备并补三处测试 |
| `6d1a611b` | `6a567564` | `450f253c` | test(wifi): 下载用例逐次记录已发布状态，取消后先报 Downloading(1/2) 的埋错变红 |
| `626dcb88` | `e913ae9f` | `58f66b8d` | docs: #114 集成与反向验收记录（限范围复核进行中） |
| `44491d9e` | `3748c4eb` | `d85c5216` | fix(scripts): 推送清单逐行严格解析，提交说明只在差异段内跳过剪刀线之后的内容 |
| `c94084fe` | `4badb74b` | `344a317f` | fix(scripts): --new-only 按完整路径判断树路径命中是否新增，不再看 tree 对象新旧 |
| `0db8daea` | `4be32b03` | `d9790759` | test(wifi): 受控重复写入按地址持有它登记的行，不再按名称差集认领 |
| `72c18c2e` | `f25658fb` | `e8d3becb` | docs: 第二轮限范围复核的发现、处置与反向验收记录，登记 #118、#119，D-035 订正 |
| `b64c58db` | `e3024c55` | `8373ea8d` | fix(scripts): pre-push 拆字段时不按当前目录展开通配符 |
| `3f0b4e30` | `154a78c0` | `8da99a26` | docs: Wave 1 第三轮限范围复核通过与签收记录，D-036，D-035 订正 |
| `3d6a10e9` | `83c28dde` | `686d677d` | refactor(app): 将调试接缝 DebugOverrides.kt 迁至应用根包（D-025 第 1 步） |
| `837045f9` | `811da998` | `b743d37c` | docs: Wave 2 #99 第 1 步记录与剩余两步 |
| `8d539641` | `7bce0ad3` | `4ba1232f` | docs: D-037 Wave 2 批末复审改由 Gemini 4 Hydrogen 执行 |
| `08e35311` | `55b2f1b8` | `55eb6626` | docs: D-037 扩到 Wave 3（批末复审同用 Gemini 4 Hydrogen） |
| `4e7f3d20` | `0b04b1dd` | `b4508721` | docs: 记录 #99 归类子任务中止与 Hydrogen 审阅 |
| `bda740a8` | `e859a703` | `2f9086fc` | docs: D-038 / D-039 #99 按族清点与合流，合入后发布 0.16.4 |
| `2bcc0eb5` | `ab02f1b0` | `8bf1bd81` | scripts: 统一入口显式编译 release 变体并核对任务行（#99 T1） |
| `85063740` | `8d202eae` | `31694983` | docs: D-040 分工按角色固定（开发 glm、只跑测试 zlm、审阅 sol） |
| `7a50296c` | `cc814936` | `fe50043b` | docs(release): 提交规范归入发版流程文档 |
| `f1fe24ab` | `a03f9bd9` | `bd66af09` | feat(scripts): 架构守卫改为包互斥 + 词法检查，退役绑定解析与类型推断（#99 第 2、3 步） |
| `1e04d86e` | `50f2059f` | `9f25fb66` | test(scripts): 架构守卫自测按族清理，新增包互斥与 R7 词法检查的红绿对照 |
| `eca35dba` | `8a20b778` | `0930b2b0` | docs: #99 T2 合入与反向验收记录，待 sol 复审 |
| `23af2c82` | `128a75b9` | `3f2b974a` | fix(guard): T3 复审 A 类必修——R7 生产子包误报与声明收集断言 |
| `ddccc2fc` | `5212c668` | `7aa4e4aa` | fix(guard): sol r1b 复审——同名生产子包与截短全限定名判定、族表覆盖断言、release 编译产物取证 |
| `66505e37` | `627c8aa5` | `79944b8e` | fix(guard): sol r2 复审——生产顶层声明按生产引用解释、生产包前缀星号导入放行、产物取证加魔数与时间上限 |
| `a0c496e8` | `2d28e30f` | `29aee63c` | fix(guard): sol r3 复审——调试包星号导入优先命中、生产声明前缀更贴近链时放行、索引决定性夹具 |
| `750f5caa` | `c04c5360` | `11b6cea8` | docs: 记录 #99 R7 三轮未通过的熔断与 astra 分析派发 |
| `d2fec190` | `1ebd4c9d` | `f37555ca` | test(guard): 修正 r7propmember 非法样本与变异 16b 语法错误取证 |
| `4c1cdad3` | `9eb23c2a` | `ff15e0f1` | docs(decisions): D-041 R7 契约改为调试保留子树 + 明写路径 |
| `b3608a16` | `08bb5ebf` | `3eeee587` | chore(guard): implement D-041 reserved debug roots and written-path R7 |
| `0c27e467` | `5f020ce8` | `2fd17c2e` | docs(guard): update R7 contract, test mapping, and audit plan for D-041 |
| `66a1d8dd` | `e4764192` | `53c1f246` | test(guard): cover DEBUG_ROOTS second root and record D-041 integration |
| `15fdebec` | `065923e4` | `dee53ed7` | fix(guard): report debug-root layout before module checks and tighten r4 review gaps |
| `384a62cd` | `2915a174` | `d5c9f2a3` | fix(guard): match rule diagnostics by full line and cover historical F7 entries |
| `1e4332be` | `74401903` | `b8d28e95` | test(guard): commit update-mode baseline and verify single-call refusal |
| `a3cd2b28` | `652b7772` | `abfcbcdc` | docs: sign off #99 after sol r7 review; bump versionCode for 0.16.4 |
| `57a08449` | `c03c3cca` | `281d9b1d` | docs: record D-042 and 0.16.4 release result |
| — | `413a48e0` | `107e9c72` | docs: 记录定点改写、GitHub 恢复与分工调整（D-043 至 D-045） |
| — | `4311e023` | `c61a6b28` | docs: 记录 GitHub 补发受阻于令牌权限，新增待办 #121 |
| — | `8d72ef47` | `34966b34` | docs: 记录 GitHub 补发完成并删除待办 #121，新增 #122 |

## 2026-12-19（发版 `v0.17.1` 前，未推送）

- **为什么**：`v0.17.1` 第一次 `--publish-only` 被入库的 `pre-push` 钩子拒绝：指纹扫描的通用 `home` 类在新增对象上命中 1 处，是 `86428dba` 新增的 `GlassPlatformFallbackTest.kt`（`sharednew/src/androidHostTest/` 下 `ui/components/glass/`）里 `sanitizeShaderErrorStripsSensitiveMessage` 用的合成异常消息写成了用户主目录形式的绝对路径。是测试夹具的合成值，不是真实路径；钩子要求处理命中内容而不是 `--no-verify`，而这 10 个提交当时没有推送到任何远端，所以在推送前定点改写。
- **改了什么**：该字面量换成不含路径形式的合成值（1 个 blob，1 处）。`git filter-branch --index-filter` 只在含该文件的提交上替换这个 blob；提交对象逐个保留作者、提交者、时间与提交说明。
- **没改什么**：`367e5a89`（`v0.17.0`）及更早的提交；Lane 2–4 的三个提交（`3c5ddeda`、`648d1585`、`a73d6646`）不含该文件，哈希不变。合并提交 `04c5535b` 的说明里引用的 `86428dba` 是改写前的号，按下面的表换算。
- **怎么核对**：`git rev-parse 77117eaa~7` 是 `367e5a89`（按第一父链数，不对 `main` 数：之后的新提交会让偏移失效）；`git rev-list --count 367e5a89..77117eaa` 为 10；7 对提交的树各只差该测试文件的 1 行，其余对象相同；`git diff da339704 77117eaa` 只有该文件（旧链顶在本机对象库回收之前还能从 reflog 找回）；`python3 scripts/release_fingerprint_scan.py --new-only 77117eaa` 通过。
- **完整对象号**：链顶 `da339704092390c16bcb4a988e4284a505c8444f` → `77117eaa39ba14074a89b7528a47669ae3a1aa16`；`86428dba028edb8e54174af052fdb3e1c0083e85` → `ae5feaaba104157a152c4f59e742586d6141eaa5`。
- **谁引用旧号**：sol 对本批的复审记录（2026-12-19，四轮：`v0.17.0..2123864f` 首轮、`2123864f..484ec6b2`、`484ec6b2..d7125e00`、`d7125e00..f7b2df45`）与车道派发记录都写的改写前的号，一律按下面的表换算。

| 改写前 | 现在 | 主题 |
|---|---|---|
| `86428dba` | `ae5feaab` | feat(glass): 新增材质光学 Token、API 33+ AGSL 折射层与低版本降级 |
| `3c5ddeda` | `3c5ddeda`（不变） | fix(remote): 修复参数块亮色对比度并统一浏览下载浮条材质等级 |
| `648d1585` | `648d1585`（不变） | ui(devicelist): 下调顶栏护边并接入设备清单正文取样与视口 |
| `a73d6646` | `a73d6646`（不变） | feat(ui): 实现 G3 模态景深模糊与按压位置动态高光 |
| `94fbf4a1` | `04c5535b` | Merge commit '86428dba'; commit '3c5ddeda'; commit '648d1585'; commit 'a73d6646' |
| `2123864f` | `870698d0` | chore(glass): 对齐光学 Token、接入悬浮控件角色与按压高光并修复集成问题 |
| `484ec6b2` | `0715eb54` | fix(glass): 修复 sol 复审发现的 A1-A6 缺陷并补齐回归测试 |
| `d7125e00` | `9b6909c7` | fix(glass): 绑定景深资格至页面所有者并纳入场景飞行过渡 |
| `f7b2df45` | `84faaa7f` | fix(glass): 复用 OverlayPageScope 的 pageOwner 登记景深资格 |
| `da339704` | `77117eaa` | chore(release): bump versionCode to 49 for 0.17.1 |
