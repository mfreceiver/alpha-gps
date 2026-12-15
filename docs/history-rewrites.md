# 历史改写对应表

改写历史之后，提交说明、复审证据、日志和外部笔记里记的旧提交号在这张表里换成新提交号。三次改写都不改作者、提交者与时间；范围之外的提交哈希不变。

| 日期 | 范围 | 旧链顶 → 新链顶 | 随之迁移的标签 | 对应表 |
|---|---|---|---|---|
| 2026-11 | 自有提交全部（两次） | 未记录 | 10 个 `v0.*` 标签，未记录 | 无（摘要见 `AGENTS.md`「历史已净化」） |
| 2026-12-10 | `main` 最后 18 个提交，只改提交说明 | `fa024519` → `7baf8b0c` | 无 | `docs/audit-2026-12-plan.md` 第 8 节（`DECISIONS.md` D-029） |
| 2026-12-15 | `7baf8b0c` 之后的 46 个提交，只换 4 个文档对象里的一个字面量 | `57a08449` → `c03c3cca` | `v0.16.3`：`ae28a781` → `15f4d2f3`；`v0.16.4`：`a3cd2b28` → `652b7772` | 本表（`DECISIONS.md` D-043） |

## 2026-12-15（`DECISIONS.md` D-043）

- **改了什么**：`DECISIONS.md` 与 `docs/audit-2026-12-plan.md` 的旧版本里引用的一处署名尾注邮箱字面量换成 `noreply@example.invalid`（4 个 blob，各 1 处）。提交对象逐个取原始字节，只换 `tree` 与 `parent` 行；提交说明没有改，说明里引用的更早的旧号按上一次的对应表换算。
- **没改什么**：`7baf8b0c` 及更早的提交、其余 35 个本地标签与 `int/pre-r9`；链顶的树与改写前逐字节相同。
- **怎么核对**：`git rev-parse main~46` 仍是 `7baf8b0c`；`git diff 57a08449 c03c3cca` 为空（旧链顶在本机对象库回收之前还能从 reflog 找回）；新旧两条链各有 46 个提交、4 个 blob、15 个树不同，其余对象相同。
- **完整对象号**：`57a084491bf692d20b0d5a9ce6b1b114965dc649` → `c03c3cca183abe8225204ce0be09e766b8bfdf12`；`ae28a781495e01baa953b4387ef87e7281f0d64e` → `15f4d2f3ad5174cfac844942632f3d964627199e`；`a3cd2b28f4ee3eee01d968f8b56178794af88063` → `652b7772344f2a187a8114ab92458736590c0a2b`。

| 旧 | 新 | 主题 |
|---|---|---|
| `ae28a781` | `15f4d2f3` | build(hooks): 提交说明不带署名尾注：入库钩子、自测与 D-029 |
| `a9c375f8` | `80230478` | chore(git): B8 / F-E14 忽略默认签名落点 /app/keystore.jks |
| `bfc3ac9c` | `6ca73453` | docs: 落定 D-025/D-030/D-031 并完成 Wave 0 待办与执行方案校准 |
| `08b7cf74` | `ba4d55e9` | fix(device): #101 保护配对选择器结果里的蓝牙名称与地址读取 |
| `f24ff354` | `acf96fd0` | fix: guard CompanionDeviceManager disassociate rejections (#102) |
| `f8cab355` | `fcaa67b7` | fix(wifi): #103 区分传输写入与 prepare 阶段的取消与 I/O 异常重叠 |
| `534738bb` | `197d5a04` | test(wifi): #105 照片存储设备测试改为行为验收并收紧清理所有权 |
| `d30ad96b` | `5557ba60` | docs: 登记设备测试结果守卫待办 #113（退出码 0 不等于测试执行过） |
| `1d7e97b3` | `73c66144` | docs: 落定 D-032 至 D-035，登记 Wave 1 复审处置与待办校准 |
| `31acc79a` | `ea0430c9` | feat(scripts): #115 入库 pre-push 钩子，推送前扫描新增的 Git 对象 |
| `bd7fc178` | `51897848` | fix(device): #114 Wave 1 复审必修项：读不到关联时保留本地设备并补三处测试 |
| `6d1a611b` | `6a567564` | test(wifi): 下载用例逐次记录已发布状态，取消后先报 Downloading(1/2) 的埋错变红 |
| `626dcb88` | `e913ae9f` | docs: #114 集成与反向验收记录（限范围复核进行中） |
| `44491d9e` | `3748c4eb` | fix(scripts): 推送清单逐行严格解析，提交说明只在差异段内跳过剪刀线之后的内容 |
| `c94084fe` | `4badb74b` | fix(scripts): --new-only 按完整路径判断树路径命中是否新增，不再看 tree 对象新旧 |
| `0db8daea` | `4be32b03` | test(wifi): 受控重复写入按地址持有它登记的行，不再按名称差集认领 |
| `72c18c2e` | `f25658fb` | docs: 第二轮限范围复核的发现、处置与反向验收记录，登记 #118、#119，D-035 订正 |
| `b64c58db` | `e3024c55` | fix(scripts): pre-push 拆字段时不按当前目录展开通配符 |
| `3f0b4e30` | `154a78c0` | docs: Wave 1 第三轮限范围复核通过与签收记录，D-036，D-035 订正 |
| `3d6a10e9` | `83c28dde` | refactor(app): 将调试接缝 DebugOverrides.kt 迁至应用根包（D-025 第 1 步） |
| `837045f9` | `811da998` | docs: Wave 2 #99 第 1 步记录与剩余两步 |
| `8d539641` | `7bce0ad3` | docs: D-037 Wave 2 批末复审改由 Gemini 4 Hydrogen 执行 |
| `08e35311` | `55b2f1b8` | docs: D-037 扩到 Wave 3（批末复审同用 Gemini 4 Hydrogen） |
| `4e7f3d20` | `0b04b1dd` | docs: 记录 #99 归类子任务中止与 Hydrogen 审阅 |
| `bda740a8` | `e859a703` | docs: D-038 / D-039 #99 按族清点与合流，合入后发布 0.16.4 |
| `2bcc0eb5` | `ab02f1b0` | scripts: 统一入口显式编译 release 变体并核对任务行（#99 T1） |
| `85063740` | `8d202eae` | docs: D-040 分工按角色固定（开发 glm、只跑测试 zlm、审阅 sol） |
| `7a50296c` | `cc814936` | docs(release): 提交规范归入发版流程文档 |
| `f1fe24ab` | `a03f9bd9` | feat(scripts): 架构守卫改为包互斥 + 词法检查，退役绑定解析与类型推断（#99 第 2、3 步） |
| `1e04d86e` | `50f2059f` | test(scripts): 架构守卫自测按族清理，新增包互斥与 R7 词法检查的红绿对照 |
| `eca35dba` | `8a20b778` | docs: #99 T2 合入与反向验收记录，待 sol 复审 |
| `23af2c82` | `128a75b9` | fix(guard): T3 复审 A 类必修——R7 生产子包误报与声明收集断言 |
| `ddccc2fc` | `5212c668` | fix(guard): sol r1b 复审——同名生产子包与截短全限定名判定、族表覆盖断言、release 编译产物取证 |
| `66505e37` | `627c8aa5` | fix(guard): sol r2 复审——生产顶层声明按生产引用解释、生产包前缀星号导入放行、产物取证加魔数与时间上限 |
| `a0c496e8` | `2d28e30f` | fix(guard): sol r3 复审——调试包星号导入优先命中、生产声明前缀更贴近链时放行、索引决定性夹具 |
| `750f5caa` | `c04c5360` | docs: 记录 #99 R7 三轮未通过的熔断与 astra 分析派发 |
| `d2fec190` | `1ebd4c9d` | test(guard): 修正 r7propmember 非法样本与变异 16b 语法错误取证 |
| `4c1cdad3` | `9eb23c2a` | docs(decisions): D-041 R7 契约改为调试保留子树 + 明写路径 |
| `b3608a16` | `08bb5ebf` | chore(guard): implement D-041 reserved debug roots and written-path R7 |
| `0c27e467` | `5f020ce8` | docs(guard): update R7 contract, test mapping, and audit plan for D-041 |
| `66a1d8dd` | `e4764192` | test(guard): cover DEBUG_ROOTS second root and record D-041 integration |
| `15fdebec` | `065923e4` | fix(guard): report debug-root layout before module checks and tighten r4 review gaps |
| `384a62cd` | `2915a174` | fix(guard): match rule diagnostics by full line and cover historical F7 entries |
| `1e4332be` | `74401903` | test(guard): commit update-mode baseline and verify single-call refusal |
| `a3cd2b28` | `652b7772` | docs: sign off #99 after sol r7 review; bump versionCode for 0.16.4 |
| `57a08449` | `c03c3cca` | docs: record D-042 and 0.16.4 release result |
