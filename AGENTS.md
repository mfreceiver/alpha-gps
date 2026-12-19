# AGENTS.md（alpha-gps 定制版）

## 项目定位与名称规范
- 产品名一律 **AlphaGPS**（无连字符，A/G/P/S 大写，显示时区分大小写）。保持小写不动的只有：包名 `cn.vectory.alphagps`、仓库名 `alphagps`、文件名 `alpha-gps-*`。
- 定位：向索尼 Alpha 相机经蓝牙写入 GPS 位置与时间 + 经相机 Wi-Fi 浏览/下载照片的个人定制版；**不涉及任何应用市场分发**（无 Google Play / F-Droid / App Store / Obtainium，商店徽章与 fastlane/website 素材已删除）。
- 崩溃上报（Sentry）不用：W2 移除后应用完全不收集、不上传任何数据（见 privacy.md）。
- `docs/brand/` 项目品牌图标（彩带相机：位图母版 + SVG 源，含导出方法）；`docs/design/` 界面设计方案（索引 `docs/design/README.md`，视觉体系（颜色 / 材质 / 背景 / 图标）当前生效版本 v5，设备页结构 v4，其余页面版面 v3）。

## 待办纪律
- 待办唯一入口：`docs/todo.md`，**只放当前待完成**的事项。
- 完成一项，在**同一次提交**中把对应条目从文件里删除；不打勾保留，不建“已完成”区。完成历史靠 git 记录。
- 新发现的事项当天写入（要做什么 / 验收标准 / 依据位置），按 P1>P2>P3 排序。
- 开始一次工作前先读 `docs/todo.md`；结束时核对其中是否有已完成或已过期的条目。

## 文档目录
- `docs/todo.md` 待办；`docs/wifi-architecture.md` Wi-Fi 架构；`docs/design/` 界面设计方案（索引 `docs/design/README.md`，视觉体系（颜色 / 材质 / 背景 / 图标）当前生效版本 v5，设备页结构 v4，其余页面版面 v3）。设计里的待开发拆分不复制进 todo，开发时再按上面的纪律入 todo。
- `docs/design/motion/README.md` 动效标准与动态背景（v0.12.0）：动效原语与时长、导航与返回所有权、页内叠层、照片飞行、背景时钟 / 驻留 / 帧率降级。
- `docs/history-rewrites.md` 历史改写对应表（旧提交号 → 新提交号；提交说明、复审证据与日志里引用旧号的记录按它换算）。
- 根目录三份短文档：`ARCHITECTURE.md` 架构（组成、依赖方向、资源归谁管、关键接缝）；`DECISIONS.md` 已决定的重大事项（只追加，改变决定另起编号）；`SMOKE_TESTS.md` 核心路径冒烟清单（自动项与真机项、什么时候跑、结果怎么记）。边界或数据流变了同步第一份，核心路径变了同步第三份，重大决定追加到第二份。

## 工作规则（任务前声明 / 风险分级 / 修 bug / 熔断 / 检查与决定 / 分工与复审 / 派发暂停）
适用于所有由 AI 执行的改动（`DECISIONS.md` D-021、D-054）。目标：在把重流程集中到高风险核心路径的同时，确保每次改动都能找回「要解决什么、假设是什么、怎么验证、从哪里回退」。
- **任务前声明**：动手前先读 `docs/todo.md` 与 `ARCHITECTURE.md`，用一段话写清目标现象、归属模块、跨哪些边界、为什么在此处改、拟改文件、验收命令；小改一句话即可。每批开始前锁定范围，不把关联问题或复审新发现擅自并入本批；要扩大范围先说明，业务取舍、敏感数据、发布和其它不可逆动作须所有者确认（实施期间的授权见 `DECISIONS.md` D-019、D-021；推送主发布仓库已由 D-035 放开；发版仍须确认，确认发版即包含 GitHub 步骤，要跳过须所有者明说，`DECISIONS.md` D-044）。
- **风险分级与验证节奏**（`DECISIONS.md` D-054）：按变更风险分三级处理；开发过程中跑定向测试与定向守卫，仅在批次交付前（及发版前）运行一次完整 `scripts/check.sh`：
  - **低风险**（文档、文案、纯测试调整、非关键视觉调整）：定向检查 + 简短差异审阅。
  - **中风险**（页面布局、滚动、交互细节、常规设置）：对应主机测试 + 按批复审。
  - **高风险**（BLE、GPS、Wi-Fi 生命周期、并发取消、照片保存、权限、删除设备、发版）：保留红灯复现、完整检查、独立复审，连续三轮未通过触发熔断。
- **修 bug**：高风险及行为类缺陷先用测试、真实样本或复现步骤得到红灯（设备专属问题记机型、系统版本、触发操作与预期）；复现不了先收集脱敏证据。列出两三个能区分的原因和各自的反证，用证据选定根因；一次只改一个因果点。保留由红转绿的回归测试，开发过程中先做定向回归并确认相邻调用，批次交付前通过 `scripts/check.sh` 与受影响的自动冒烟项（`SMOKE_TESTS.md`）。
- **熔断**：高风险项同一验收问题连续三轮仍未通过就停手：记录现象、三轮改动、期望与实际、已排除的假设、可回退的提交；重新检验共同前提，请当批指定的独立模型分析原因并给出建议（**本文件不写具体模型名**，模型人选由所有者在当批指令中指定，见 `DECISIONS.md` D-049、D-054；未到三轮的复杂疑难交谁，届时先问所有者），按建议写出下一次能证伪的实验再继续。重复执行同一条命令不算一轮修复。真机验证已由所有者决定不做（`DECISIONS.md` D-032）：只在主机、模拟器与设备自动测试上验证，记录里写「所有者决定不做真机验证」，不写「待真机验证」，也不得写成真机通过。
- **检查与决定**：不得用删断言、跳过测试、放宽守卫、修改所有者的期望样例来换取通过。冻结 `scripts/architecture_guard.py` 与 UI 视觉矩阵的规则扩张（D-054），保持现有守卫可用即可；确需改变约束：先在 `DECISIONS.md` 追加动机、替代方案、影响与所有者结论，再改规则和它的反例。边界或数据流变化同步 `ARCHITECTURE.md`；核心路径变化同步 `SMOKE_TESTS.md`；完成的事项在同一提交移出 `docs/todo.md`。批次交付前 `scripts/check.sh` 末行必须是 `check: PASS`；既有 UI 与动效基线只降不升的铁律不变。
- **分工与复审**（`DECISIONS.md` D-021、D-049、D-054）：**本文件不指定具体模型**，开发、只跑测试、独立复审、熔断决策各交哪个模型及并行上限均由所有者在当批指令中指定（不再每换一次模型就修改 `DECISIONS.md`）。中、高风险开发由指定的开发模型在独立检出里完成，由集成者合并、按风险做定向验证或批末统一检查，并在高风险路径做反向验收后才提交；只跑测试、不做判断与改动的任务交给指定的模型执行；低风险项走简短差异审阅，中、高风险项按批由指定的独立模型按提交差异复审（重点问「哪个前提可能错、哪个测试在代码明显有错时仍然会绿」）。复审按冻结验收清单执行：A 类契约内缺陷必修；**B 类与 C 类新发现不自动连环派发为下一项开发任务**（低价值测试防御不再立项；需保留的 B 类进待办由所有者决定是否及何时排入后续批次，C 类须先获授权）。修复后只复核原发现与直接回归，签收记录写在 `docs/audit-2026-12-plan.md` 第 8 节（或当批记录）。没有复审就标「未复审」，不得代签。派发前在模型列表里核对具体的提供方与模型 ID，对不上就问所有者，不自行换成别的模型。
- **派发暂停**（`DECISIONS.md` D-023）：子会话被回收、失败或用尽额度的，暂停派发新的子任务——不自动补派同一任务的新子会话，也不接着派发下一项；保留分支、提交与证据，把已完成的部分合入或存档，等所有者确认后再继续。

## 构建与发版要点
- 开发分支即 `main`（不再使用独立功能分支）；主发布仓库地址（host/仓库路径/本机远端名）**不入库**，见本机 `scripts/release.local.env`（已 .gitignore，格式示例见入库的 `scripts/release.local.env.example`，也可用环境变量 `ALPHAGPS_PRIMARY_HOST/REPO/REMOTE`）；公开地址只写 GitHub：https://github.com/mfreceiver/alpha-gps（Issues：/issues）。**任何入库文件/代码/注释/测试不得出现主发布仓库的主机名、端口、仓库路径或其产品名。** `origin` 是上游 Saschl/alpha-gps，仅用于 fetch，不再全量跟踪上游：只在需要时 `git fetch origin`，对比差异后挑选有价值的改动（`git cherry-pick`/手工移植）到 `main`，不做整体 merge/rebase。
- 包名 `cn.vectory.alphagps`（与上游 `com.saschl.cameragps` 共存），签名复用统一密钥，证书 SHA256 `a29cedb9...b0498`（2026-11-11 换新 keystore 后更新）。发版脚本从 `pass android/release-shared/{store-file,store-password,key-alias,key-password}` 读取统一签名凭据；可在 `release.local.env`（或同名环境变量）设可选键 `ALPHAGPS_SIGNING_KEYSTORE`（绝对路径或 `~/` 开头，仅此一种展开）/ `ALPHAGPS_SIGNING_ALIAS` 覆盖 pass 中的路径和 alias（值白名单校验、非法 fail-closed；口令仅来自 pass，不入配置文件，不进 argv/日志）。
- 发版：`scripts/release_build.sh <X.Y.Z>` 构建归档并打 tag，`--publish-only` 推送并发布到主仓库（release.local.env 配置）。**versionCode 只在仓库根 `gradle.properties` 的 `alphagps.versionCode` 一处 bump**；发版脚本对该平面文件做严格解析（key 恰好一行、整行精确匹配 canonical 正整数），断言 APK 并校验相对上一发布 tag 递增（`scripts/release_lib.sh`，不再解析 Kotlin 源码；v0.1.0–v0.1.2 用内置历史表）。发版属对外动作，须用户确认。
- **双源发布（M10）**：**GitHub 渠道自 2026-12-15 起恢复（`DECISIONS.md` D-044）**：`--publish` / `--publish-only` 在主仓库成功后默认执行 GitHub 步骤，要跳过须显式 `--no-github`。流程：先发主仓库，**成功后**才做 GitHub 步骤（github.com/mfreceiver/alpha-gps）：推 tag 到本机 GitHub 远端（名由 `release.local.env` 的 `ALPHAGPS_GITHUB_REMOTE` 配置，默认 `github`；不存在则 fail-closed 并提示 `git remote add github https://github.com/mfreceiver/alpha-gps.git`，脚本不自动创建）→ api.github.com 建/复用 release → uploads.github.com 上传 → 下载 `browser_download_url`（手动走一跳到白名单 CDN 域，二跳匿名、不再跟随）重算 sha256 对账。凭据走 `git credential fill`（host=github.com），token 不进日志/argv。选项：`--no-github` 跳过 GitHub 步骤；`--publish-github-only` 只补 GitHub 步骤（同 tag 同名同 sha256 资产跳过、同名不同 sha 中止，幂等）；HEAD 可以领先 tag，但领先部分只能改 `scripts/`（发版脚本自身的修正，例如指纹扫描规则），其它一律拒绝；`--github-tag-only`（默认）只推 tag，`--github-push-branch` 才再推当前分支。**GitHub 步骤会推送 tag（`--github-push-branch` 时再加当前分支），其可达的历史对公开可见。**
- 发版脚本退出码：`0` 成功；`1` 失败（用法/配置/前置/构建/主仓库发布，此时 GitHub 步骤未执行）；`40` GitHub 步骤失败（若出现在主仓库成功之后，主仓库不回滚，修复后 `--publish-github-only` 重跑）。仅 `--publish-github-only` 失败时 40 不涉及主仓库。
- GitHub 目的地规则：本机 GitHub 远端的 fetch 与 push 侧都必须解析到唯一公开 URL，传输钉在 URL 字面量上（见 `rl_gh_verify_remote`）。
- **凭据与远端 URL 纪律**：凭据只经 `git credential fill` / `pass` 等按需取得，经 `curl -K -` 标准输入配置流传递，绝不进 argv、文件或日志；任何 git 远端 URL 严禁携带 userinfo（`user:token@`），读取或报错打印远端/资产 URL 前须先脱敏（如 `rl_gh_url_display` 或 `sed -E 's#(://)[^/@]+@#\1***@#'`）；不在会话/日志中回显未脱敏 URL、环境文件或真实密钥。
- **历史已净化（2026-11）**：自有提交范围的私有主机/仓库/账号标识、`@local`/私有邮箱作者与旧版设计 PDF 已从历史移除（保留包名 `cn.vectory.alphagps`）；tag v0.1.x 已随之迁移，已发布 APK 不变。2026-11 再次改写自有历史（10 个 v0.* tag 哈希随之变化、已发布 APK 不变）：移除了发版脚本及其自测中对另一内部项目的名称/路径/证书 DN 引用（统一换成通用默认值 `alphagps/signing/release.jks`、alias `release`，本机真实路径走上面的可选键）；新增入库内容同样不得出现另一内部项目的名称。**每次向 GitHub 推送前必须对待推 tag/分支的全部可达对象做指纹扫描**（私有主机名、端口、主发布仓库的产品名、私有邮箱、`/home/<user>/` 绝对路径），非空不得推送；新增入库内容也不得带这些标识。推送主发布仓库没有 GitHub 步骤，改由入库的 `scripts/git-hooks/pre-push` 在推送前对待推提交里的新增 Git 对象运行同一个扫描器（命中即拒绝，`DECISIONS.md` D-035）。没有格式特征的私有词里，主机名与本机远端名的远端引用写法由本机指纹名单 `scripts/release.fingerprints` 拦下（不入库；格式 `FINGERPRINT=<精确文本>` 一行一条，不分大小写、按子串匹配；可用环境变量 `ALPHAGPS_FINGERPRINTS_FILE` 指定其它文件；新检出重建后先对 `HEAD` 全量自检零命中，`DECISIONS.md` D-043、D-046）；仓库路径、产品名、本机远端名的裸词脚本拦不住，提交前对照 `scripts/release.local.env` 与 `git remote -v` 逐个核对：`git grep` 查当前树，`git log -S<词>` 查全部历史——只查当前树会漏掉已经进历史的引用（`DECISIONS.md` D-046）。2026-12-15 两次定点改写（`DECISIONS.md` D-043、D-046）：只重写 `7baf8b0c` 之后的提交（第一次 46 个，第二次 49 个），去掉两份文档旧版本里引用的一处署名尾注邮箱字面量与一处本机远端名引用，`v0.16.3` / `v0.16.4` 随之迁移（已发布 APK 不变）；对应表在 `docs/history-rewrites.md`，引用旧提交号的记录按它换算。
- 发版脚本自测：`scripts/*_test.sh`（无网络、沙箱 + fake curl，不碰真实仓库），由 `scripts/check.sh` 逐个运行；新增自测必须在 `scripts/check.sh` 登记，否则入口失败。
- **提交说明不带署名尾注**（`DECISIONS.md` D-029）：`Co-Authored-By`、`Assisted-By`、`Generated-By` 一律不写，会话与人相同，没有任何工具或说明要求带它们。入库的钩子有两个：`scripts/git-hooks/commit-msg` 拒收带尾注的提交；`scripts/git-hooks/pre-push` 在推送前对待推提交里的新增 Git 对象运行指纹扫描器（命中即拒绝，扫描器缺失或自身出错也拒绝；只删除远端引用的推送不扫描）。新检出在仓库根执行一次 `git config core.hooksPath scripts/git-hooks` 启用（同一仓库的工作树共用这一条配置），`scripts/git_hooks_test.sh` 守住两个钩子的逻辑、入库权限 100755 与本检出的启用状态。指纹扫描把尾注当作邮箱命中是预期行为，不给扫描器加例外；日常推送与发版都不要用 `--no-verify`。
- 验证命令：交付前从仓库根运行 `scripts/check.sh`，确认末行 `check: PASS (...)`；涉及设备的改动另按 `SMOKE_TESTS.md` 跑设备自动测试并记录结果（真机项由所有者决定不做，`DECISIONS.md` D-032）。失败时末行是 `check: FAIL (<哪一段> exit=<退出码>)`：某一段自己失败就原样返回它的退出码，3 = 入口配置有误，4 = 测试没有真实执行或结果读不到，5 = 日志没写进去。入口依次跑编排自测、`scripts/verify_ui.sh`、`scripts/architecture_guard.sh --strict`、离线自测，再一次 Gradle 调用（`:sharednew:testAndroidHostTest --rerun :app:testDebugUnitTest --rerun`、`:app:compileReleaseKotlin --rerun`、`assembleDebug`、仪器测试编译、根项目的 `:koverXmlReport :koverHtmlReport`），最后跑 `scripts/lint_gate.sh`（`:app:lintDebug :sharednew:lint` 零错误门禁）；运行前清掉上一次的测试结果与旧 Lint 报告，核对两组测试与 release 变体的 Kotlin 编译本次真实执行及测试数量（调试源码不进 release 变体，接缝能否编译只有真编一次才知道，`DECISIONS.md` D-025），并打印行覆盖（只记录、不设门槛，`DECISIONS.md` D-009；报告在 `build/reports/kover/`，不入库）；任一段失败立即结束。单独重跑测试时 `--rerun` 是任务选项，须紧跟对应任务（只写在整条命令末尾时测试会被静默跳过）。改动 `scripts/check.sh` 后须通过 `bash scripts/check_test.sh`。设备测试不在入口内；真机冒烟不再执行（D-032）。
- 手写 Baseline Profile：`app/src/main/baseline-prof.txt`（HRF 通配规则，AGP `expandReleaseArtProfileWildcards` 展开、R8 改写后编入 APK 的 `assets/dexopt/baseline.prof`；profileinstaller 随 Compose 传递依赖进入 release）。新增热点 UI 包时同步规则。
- 本机 `local.properties` 的 `sdk.dir=$HOME/Android/Sdk` 不入库（已被 .gitignore 忽略）。
- **发版仅 arm64**：app 与 heif 的 release 变体仅构建和打包 `arm64-v8a`；debug 变体额外包含 `x86_64`，可在 x86_64 模拟器上原生运行。`scripts/release_assert_apk.sh` 断言发布 APK 的 `lib/` 下仅含 `arm64-v8a` 且至少一个 `.so`。
- **调试包专属的虚拟相机**：仅在 debug 包提供，入口在设置总览末尾的「调试 · 虚拟相机」；面板、adb 广播与模拟器定位注入见 `docs/debug-virtual-camera.md`。阶段 A 只覆盖蓝牙层（`app/src/debug` + 主源集的 `DebugOverrides` / `CameraBleTransport` 接缝），release 不含调试类与资源；不得为此打开 `buildConfig`。
- `release_build.sh` 构建前清理 compose 资源生成残留（sharednew/build 与 app/build 的生成/中间 assets 目录），并断言 APK 仅含 en+zh-rCN 的 composeResources（`assets/composeResources/*/values*` ⊆ {values, values-zh-rCN}）。

## Android 后台与退出语义
- Home/锁屏/切换应用/划走任务卡/根页 Back 均不主动断开 BLE/GPS，不停止仍有连接需求的前台服务；设备页用户主动“断开”的持久化意图、二次确认与 presence 退休逻辑保持独立。
- Wi-Fi 照片传输只在应用可见时保留；退后台无用户下载即结束。有已接受的单张/批量下载则保留整个下载任务与网络请求，成功/失败/取消后若仍在后台自动结束；缩略图、预览、结果汇总不算下载。回前台取消待结束，不能自动重开已结束会话。
- 划卡/根页 Back 为明确退出，即使下载中也立即取消并结束 Wi-Fi；不加任何 BLE/GATT 或 FGS 关闭回调。`AppExitGate` 的 owner/epoch 与退休快照反例必须保留。后台下载保留最多 30 分钟（超时记日志并走正常取消清理）；生命周期与真机限制见 `docs/wifi-architecture.md`。
- **不支持预测性返回**（所有者决定）：清单 `android:enableOnBackInvokedCallback="false"`，不定义 `predictivePopTransitionSpec`；所有 `NavigationBackHandler` 只在返回完成时执行业务操作，手势取消不触发任何离页回调。
- 应用内通用帮助与运行日志的入口在设置页“帮助与诊断”组（设置总览按 通用 / 照片传输 / 通知与后台 / 帮助与诊断 分组，用 `SharedSettingsGroup`；日志级别在运行日志页顶部，不在设置页）（设备清单顶栏只留设置图标；清单底部“需要帮助？”进入连接故障排查），赞助链接仅保留在关于页（标明受益人为上游作者）；连接故障排查不等同于通用帮助入口。

## UI 组件库用法（版面 v3 / v4，视觉 v5）
- 速查（组件签名、示例、旧控件→新组件对照）：`docs/ui-components-cheatsheet.md`；玻璃材质参数与取值依据、Haze 行为验证：`docs/glass-material-notes.md`；规范来源 `docs/ui-audit-2026-11.md`；动效与动态背景规格 `docs/design/motion/README.md`。组件在 `sharednew/.../ui/components/glass/`，token 在 `sharednew/.../ui/theme/`。主题唯一入口 `CameraGpsTheme`（固定彩带色系，不用动态色；强调色亮 `#5533AB` / 暗 `#C8B9FF`，底色亮 `#F6F5FB` / 暗 `#101320`）。
- **文字只用 `AlphaType` 6 档**：Title 22/28 SB、Heading 18/24 SB、Body 15/22、Label 15/20 SB、Caption 13/18、Tag 11/14 SB，日志/许可证用 Mono 12；letterSpacing 0。`MaterialTheme.typography` 槽已映射到同 6 档，但新代码不直接用；过渡别名 `AlphaTextStyles` 已删除（0.3.0）。
- **颜色只用 8 个角色**（`AlphaTheme.colors`）：textPrimary / textSecondary / textMuted / accent / success / warning（文字 `warningText`、图标 `warningIcon`）/ danger / onPhoto（及 onPhotoSecondary、onPhotoMuted）。Viewer 与照片上（GV 在亮暗主题都是深色）的警示/错误用照片专用的 `onPhotoWarning`（浅琥珀 #FFE08A）/ `onPhotoDanger`（浅红 #FFDAD6），**不得**用 `warningText`/`warningIcon`/`danger`/`success`（亮色主题值在深色 Viewer 上仅 ≈1.0–3.3:1）；`GlassIconButton(container = GlassLevel.Viewer)` 的 Danger 自动取 onPhotoDanger。品牌识别色 token `bluetoothBlue`（亮 #006BC6 / 暗 #73C5FF）只用于设备页蓝牙图标，不作状态色。正文 ≥4.5:1，大字/图标/textMuted ≥3:1，由 `PaletteContrastTest` 矩阵守住——不达标调 token，不放宽阈值。
- 预览页竖屏详情抽屉是**不透明**面板（`AlphaTheme.colors.viewerSheet`，非玻璃、不模糊），动画只用遮罩 alpha + 面板 `graphicsLayer` 位移；抽屉开关状态只在抽屉层与语义闸读取（`ViewerDrawerState`/`ViewerBody`），不得在 `WifiPhotoViewer` 页面作用域读取（`ViewerDetailsDrawerComposeTest` 用重组计数守住）。
- **守卫**：UI 目录（`sharednew/.../ui/`、`app/.../cameragps/ui/` 与 `app/src/debug` 的 UI，`ui/theme/` 除外）不得出现 `fontSize =`、`MaterialTheme.typography`、`Color.White` / `Color.Black`、`Color(0x`（含 `Color(color = 0x`）、`.sp`、`letterSpacing`、`lineHeight`；不得使用 M3 原生控件（`Button` / `TextButton` / `AlertDialog` / `Dialog` / `Popup` / `DropdownMenu` / `ModalBottomSheet` / `HorizontalDivider`，`Scaffold` 与 `Role.Button` 除外）；业务 UI 不得读取 M3 颜色别名（`primary` / `onSurface` / `error` / `background` 等，`ui/components/glass/` 除外）。`scripts/ui_style_guard.sh` 以 `docs/ui-style-guard-baseline.txt` 为基线只允许下降；迁移完页面后 `--update-baseline` 下调并一起提交；`--strict` 要求基线与当前计数一致（修掉的条目同步下调或移除）。改守卫后跑 `scripts/ui_style_guard_test.sh`。`scripts/verify_ui.sh` 顺序运行两个严格守卫与两个自测。动效守卫见下「动效与动态背景规则」。
- 每个页面根部用 `GlassBackground { … }`（背景光斑与彩带 + 模糊取样源 + 页内叠层宿主；彩带配方在 `ui/theme/BackdropRibbons.kt`，改配方须同步替换 `BackdropMasterComposeTest` 的参考图并保持每点 < 1.5:1、峰值 > 1.1:1）；卡片 / 行用 `GlassCard`/`GlassSurface(level = …)`，按角色选 G1 Card / G2 Float / G3 Modal / GV Viewer；卡片内的玻璃自动降为不模糊的半透明片。`GlassSurface`/`GlassCard` 的外框按**父级**深度解析玻璃（顶层卡片真实模糊并带阴影），只向内容提供 depth + 1；`.glass()` 不得移回 `LocalGlassDepth` 提供者内部，由 `GlassSurfaceComposeTest` 守住。照片网格不作模糊取样源（`GlassBackground(contentIsBackdropSource = false)` 或不包进取样区）。
- **页内叠层规则**：菜单、气泡、提示、Snackbar、底部面板、对话框一律走 `GlassOverlayHost`（`GlassMenu`/`GlassPopover`/`GlassSnackbarHost`/`GlassBottomSheet`/`CapsuleDialog`/`GlassIconButton` 自带 tooltip），**不得新开系统窗口**（`Popup`/`Dialog`/`DropdownMenu`/`ModalBottomSheet`/`AlertDialog`/M3 `TooltipBox`）——Haze 跨窗口取样未验证。modal 叠层仅最顶层可获焦（底页与被盖住的下层弹层拒绝焦点且对读屏隐藏），关闭时逐层恢复焦点到下层原按钮/输入框（焦点路径经叠层自有焦点层保存，弹层/页面内列表用 `ScrollbarLazyColumn`；见 `GlassOverlayFocus.kt`、todo #27）。
- 按钮：文字操作一律 `CapsuleButton`（role Primary/Secondary/Tonal/Danger/DangerOutlined/GlassPrimary，`glass = true` 为玻璃变体，文字永远 Label，size 只管高度/圆角/内边距，≥48dp）；纯图标用 `GlassIconButton`（必须给 contentDescription）；信息标签用 `InfoTag`（不可点），状态用 `StatusBadge`/`StatusLine`/`StatusRow`。开关/单选/复选/输入/分段/进度/顶栏用 `GlassSwitch`/`GlassRadio`/`GlassCheckbox`/`GlassTextField`/`GlassSegmented`/`GlassProgress*`/`GlassTopBar`，不用 M3 原生控件。对话框一律 `CapsuleDialog`（取消左、确认右，危险操作 `destructive = true`）。不用分隔线。警示卡里的修复动作用 `Primary`，与它并列的重试用 `Secondary`；`danger` 只落在图标或短标题上，说明文字用文字色（同一反馈在各页的呈现规则见 `docs/ui-components-cheatsheet.md` §7「跨页规则」）。
- 窗口适配用 `windowClassOf(widthDp, heightDp)` / `currentWindowClass()`（A 竖长 / B 近方形 / C 横屏）。

### 动效与动态背景规则（v0.12.0 / v0.13.0，规格 `docs/design/motion/README.md`）
- 装饰动效只用 `MotionTokens`（120 / 200 / 280 ms 与三条曲线）和八个原语的助手（`ui/components/motion/`：`MotionEnter`（纯文字的展开用 `motionTextReveal`）、`motionReplacement`、`motionPress`、`rememberMotionFloat`、`ActivityIndicator`、`OverlayMotion`、`PhotoFlight` 的 `capturePhoto` / `scenePhotoEndpoint`（`PhotoFlightGeometry.kt`）、`SceneTransition` 的 `capture(spec)` / `captureTitle` / `captureShell` / `fallback`、`StateTransitionBox`）；生产 UI 不得内联动画时长、专用 easing 或 spring，帧值只在 `graphicsLayer` / draw 里读，不用 `animateContentSize` / `expandVertically` / `shrinkVertically`，`animate*AsState` 不得省略 `animationSpec`。由 `scripts/ui_motion_guard.sh --strict` 守住：受管范围含 `app/src/debug`，豁免只有显式白名单里的 `ui/theme/MotionTokens.kt`、`AlphaMotion.kt`、`AlphaOverlayMotion.kt`；页面目录另拦 `Animatable(`、挂起 `animate(` 与省略过渡参数的过渡调用（`import … as` 改名与同名局部函数都不算豁免）；基线只允许下降，`--strict` 要求基线与当前计数一致且没有省略 `animationSpec` 的 `animate*AsState`。改守卫后跑 `scripts/ui_motion_guard_test.sh`。
- 权限、真实进度、状态色、危险操作可用性、生命周期、实时帧、敏感值、布局断点、滚动中的列表**保持瞬时**；系统「移除动画」时直接呈现目标状态；动效不得改变业务时序与退出语义（离页、断开、取消立即生效）。需要响应「中途移除动画」的动画走 `animate*AsState` 路线（`Animatable.animateTo` 在开始时就固定了倍率）。
- 导航统一走 app 层 `AlphaNavDisplay(edgeSpec = …)`，边由纯函数边表声明（根栈 / 设置子栈 / 帮助子栈三张表在 `app/.../ui/nav/AppTransitions.kt`，页内设备边表在 `sharednew/.../ui/device/DeviceTransitions.kt`）：未声明的边推进 280 ms、弹出 200 ms，`Instant` 边与栈替换瞬时；边表声明飞行且宿主里有同键同向的交接时该边瞬时换页，由标题 / 外壳飞行承担过渡（转场期间锁背景相位，离场页拒绝触摸 / 焦点 / 读屏）。页面不得自行判断哪条边飞。返回所有权：模态叠层 → 页内处理器 → 子栈 → 根栈 → 根页明确退出。
- **跨页 / 外壳移动只走场景层**：同名标题或等圆角外壳要「飞」时用 `SceneTransition`（导航回调前 `host.capture(spec)` 或 `captureTitle` / `captureShell`，返回 `returning = true`；两端 `sceneTitleEndpoint` / `sceneShellEndpoint`；页内状态切换用 `StateTransitionBox`），页面里不得直接用 `SharedTransitionLayout` / `sharedElement` / `animateBounds` / `LookaheadScope`。采集失败、目标失配或等待超时都走该边声明的回退（源采集失败：导航滑动 / 页内入场；提交后失配：目的页根部 `sceneFallbackMotion` 补播），不得硬切；等待期间目的页的共享元素与正文保持不可见；不为动画滚动寻找原项。场景飞行与顶栏岛式不读背景帧率档位，只遵循前景动效策略。
- **顶栏**：页面用 `GlassTopBar`（经 `GlassPageScaffold` / `SharedSettingsScreen` / `DeviceDetailTopBar` / `SharedDevicesScreen`），滚动后是居中的标题岛 + 独立的圆形返回 / 动作按钮；有滚动源的页面传 `listState` / `scrollState` 或 `collapsedState`，不得自绘整宽玻璃条。
- 页内叠层的进退场、延迟卸载与逐层还焦由 `GlassOverlayHost` 负责（`beginClose` / `finishClose`）：关闭时业务内容当帧移除，空壳与遮罩退场；不透明高面板用 `GlassBottomSheet(opaque = true, anchor)`。带文字的面板（提示条）用 `exitWithContent` 随内容一起退场，不得把显示中的文字抽成空外框。
- 动态背景：一个窗口一个 `BackdropClock`；运行 = 前台 ∧ 有焦点 ∧ 用户开关 ∧ 非省电 ∧ 未移除动画 ∧ 非常驻页 ∧ 未锁 ∧ 帧率上限 > 0，默认最高 20 fps（低内存 12）；照片、取景、快门、日志、帮助正文、排障正文、隐私进入即停（`BackdropPause(reason)`）；性能不足 20 → 12 → 0，120 s 冷却后试播，降级与恢复写运行日志（`AlphaBackdrop`）；绘制与 `backdropColorAt(..., phase)` 共用相位几何，任意相位每点 < 1.5:1、峰值 > 1.1:1（`PaletteContrastTest`）。

## 语言资源纪律
- 仅支持英文基线（`values/`）+ 简体中文（`values-zh-rCN/`）；其余语言已移除，`app/build.gradle.kts` 用 `androidResources.localeFilters`（en、zh-rCN）屏蔽依赖库语言。
- 新增文案只需写 `values/` 与 `values-zh-rCN/` 两处（app 的 `app/src/main/res` 与 sharednew 的 `commonMain/composeResources` 同理），不要新增其它语言目录。
- 删减语言后必须清理 sharednew/build 的 compose 资源生成目录再验证 APK，增量构建会残留旧语言。

## 提交信息

提交信息规范属于发版流程，见 [docs/RELEASING.md](docs/RELEASING.md)。
