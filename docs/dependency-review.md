# 依赖与已知漏洞盘点（首轮，2026-12）

本文是 F-E05 的首轮盘点记录：把 `:app` 发布运行时的全部外部组件固定成锁文件去查已知漏洞，并对照两个原生子模块（libde265、libheif）的上游公告。**只盘点，不升级**：所有版本保持基线不变，是否升级由所有者决定（`DECISIONS.md` D-012）。

## 0. 概要

| 对象 | 版本 | 结果 |
|---|---|---|
| `:app` 发布运行时的 Maven 组件 | 207 个（第 2 节） | 已知漏洞 0 条（OSV-Scanner v2.7.1 与 OSV 接口各查一次，结果一致，阳性对照通过） |
| `heif/src/main/cpp/vendor/libde265` | v1.1.3 | 上游已发布的 13 条公告全部已含修复；另有 1 条修复在上游主干、尚未发布，3 条待定（第 4.3 节） |
| `heif/src/main/cpp/vendor/libheif` | v1.23.7（2026-12-20 从 v1.23.6 升级） | v1.23.6 时缺的 16 条公告修复已全部包含（14 High、1 Moderate、1 Low）；升级前按本仓库的构建开关与调用面初判，5 条在解码路径上可达、11 条不可达（含 2 条依赖已关闭的 `ENABLE_PARALLEL_TILE_DECODING`；第 4.4 节） |

- 盘点日期 2026-12-06。基线提交 `6652243e665d1557268b1ee3f72c284488600443`；版本目录 `gradle/libs.versions.toml`；Gradle 9.8.2（wrapper）、AGP 9.4.1、Kotlin 2.4.21。
- 结论：Maven 部分没有需要处理的公告。原生库部分**不能签「无已知漏洞」**：libheif 盘点时落后上游一个带安全修复的版本，2026-12-20 已升到 v1.23.7（所有者确认，`DECISIONS.md` D-060），16 条公告的修复已包含（第 4.4 节）。
- 本文不含本机路径、依赖缓存位置与任何凭据；锁文件与工具二进制放在仓库外的临时目录，用完即删，不入库。

## 1. 覆盖范围

已扫描：`:app` 的 `releaseRuntimeClasspath`。`app` 直接依赖 `:sharednew`，后者在 Android 源集上再依赖 `:heif`，两个工程模块的外部运行时依赖一并进入这条类路径；工程模块本身没有 Maven 坐标，不出现在锁文件里。

未扫描：

| 作用域 | 内容 | 说明 |
|---|---|---|
| debug 专属依赖 | `ui-tooling`、`ui-test-manifest` | 只进调试包 |
| 单元测试 / 仪器测试类路径 | JUnit 4.13.2、Robolectric 4.14.1、androidx.test、Espresso 3.7.0 等 | 单元测试只在开发机运行，仪器测试只在设备或模拟器测试包中运行 |
| 注解处理与 KSP | `androidx.room:room-compiler` 2.8.5 | 构建期，不进 APK |
| 构建脚本类路径 | AGP 9.4.1、Kotlin Gradle 插件 2.4.21、Compose 插件、kover 0.9.11 | 风险在构建环境，不在应用 |
| Lint | AGP 自带 | 构建期 |
| 工具链本体 | Gradle 发行版、NDK 29.0.14206865、CMake 3.22.1、SDK Build Tools、守护进程 JDK | 不走 Maven 坐标，OSV 的 Maven 查询覆盖不到 |
| 原生库的可选第三方组件 | 各编解码器 | 全部关闭，只编译 libde265（第 4.2 节） |

补扫任一作用域时沿用第 3.1 节的办法：在临时副本里对该配置执行 `--write-locks`，再用同一把扫描器。

## 2. 锁文件

- 207 条，全部形如 `group:name:version=releaseRuntimeClasspath`；没有 `(c)` 约束行，末行是锁文件惯例的 `empty=`。66 个 group，41 个不同版本。
- 预发布模块 3 个（各有不带后缀与带 `-android` 的两条坐标）：`androidx.compose.material3:material3` 1.5.0-alpha22、`org.jetbrains.compose.material3:material3` 1.12.0-alpha03、`org.jetbrains.compose.material:material-ripple` 1.12.0-beta01。
- 平台条目 4 个：`androidx.compose:compose-bom` 2026.09.00、`org.jetbrains.kotlinx:kotlinx-coroutines-bom` 1.9.0、`org.jetbrains.kotlinx:kotlinx-serialization-bom` 1.12.0、`org.jetbrains.kotlin:kotlin-bom` 1.8.22（由 `com.google.android.material:material` 1.14.0 带入的纯约束平台，不改变实际解析出的 `kotlin-stdlib` 2.4.21）。
- 仅对经上述依赖解析锁定的公开 Maven 坐标统计已知漏洞（0 条）；与最终 APK 字节级封装内容、原生 C/C++ 代码及构建工具链存在界线（不涵盖它们）。
- 解析加了 `--offline`，只用本机 Gradle 缓存。版本目录里的直接声明没有动态版本或 SNAPSHOT，但离线与联网解析是否完全一致仍取决于传递依赖约束及本地缓存元数据（本轮未做联网重解对照）。

## 3. 方法与工具状态

### 3.1 Maven 组件

1. 锁文件：在仓库外的临时目录导出一份基线提交（不含子模块内容），用 init script 只给 `:app` 打开 `dependencyLocking { lockAllConfigurations() }`，然后执行：

   ```bash
   git archive <基线提交> | tar -x -C "$WORK"
   ./gradlew -I "$LOCKS" :app:dependencies --configuration releaseRuntimeClasspath --write-locks --offline
   ```

   仓库内没有改动任何构建文件，也没有提交 `gradle.lockfile`。锁文件为空、任务失败或组件数为 0 都按「扫描未完成」处理；本轮三者都没有出现。
2. OSV-Scanner v2.7.1（独立二进制，`osv-scanner scan --lockfile gradle.lockfile`）：`found 207 packages`、`No issues found`，退出码 0。二进制的 sha256 与上游同一个 Release 的 `SHA256SUMS` 一致；这只是同一次发布的完整性核对，不是独立签名验证，Release 另附的 SLSA 证明没有验签。
3. OSV 接口 `POST https://api.osv.dev/v1/querybatch`（ecosystem `Maven`，每批 100 条，只发送组件名与版本）：207 个组件，0 个带公告。
4. 阳性对照：把 `com.google.guava:guava` 30.0-jre 写进一份临时锁文件，两条路径都报出 GHSA-5mg8-w23w-74h3、GHSA-7g45-4rm6-3mm3、GHSA-xxph-c9ww-hj94，说明扫描确实会报。
5. 边界：两条路径查的是同一个 OSV 数据库，结果一致是预期，不算两个独立来源；数据库是查询时刻（2026-12-06）的在线版本。OSV 不收录 libde265 与 libheif（`experimental/search` 无结果），这两个库按第 3.2 节处理。

### 3.2 原生库

- 数据来源：上游公开仓库的 tag、提交信息里的 GHSA 编号、仓库的 Security Advisories 已发布公告页（`https://github.com/strukturag/<仓库>/security/advisories`）。
- 判定口径：能对上修复提交的，看它是否是本仓库 gitlink 的祖先；对不上的，看公告给出的修复版本是否不高于本仓库版本。
- GitHub 全库公告检索（`https://github.com/advisories`）里与两库名称相关的条目多数是「未复核的 CVE 导入」，没有受影响版本与修复版本；这类条目单列在 4.3 与 4.5，不当作已判定。
- 只读公开网页；没有使用本机保存的 GitHub 凭据（未登录的接口有限流，改读网页）。

## 4. 原生库

### 4.1 当前版本

| 子模块 | gitlink | 上游 tag | tag 日期 | 上游现状（2026-12-06） |
|---|---|---|---|---|
| `heif/src/main/cpp/vendor/libde265` | `ba62bf4cfb3242f3bf0a45617ff09e35236e4d82` | v1.1.3（轻量 tag） | 2026-09-14 | 主干比 v1.1.3 多 4 个提交（至 2026-09-30），没有更新的 tag |
| `heif/src/main/cpp/vendor/libheif` | `12a259a5882dd99d45ec5fc77e296a3b620d1e2e` | v1.23.7（轻量 tag） | 2026-10-26 | 盘点时（2026-12-06）已是当前主干；2026-12-20 由 v1.23.6 `f81f28ac` 升级 |

### 4.2 本仓库怎么用它们（可达性初判的依据）

- 构建开关（`heif/src/main/cpp/CMakeLists.txt`）：只开 `WITH_LIBDE265`，解码器直接链入（`WITH_LIBDE265_PLUGIN` 关闭）。x265、x264、kvazaar、uvg266、vvdec、vvenc、OpenH264、dav1d、AOM、SVT-AV1、rav1e、JPEG、OpenJPEG、FFmpeg、OpenJPH 的编解码器全部关闭；`ENABLE_PLUGIN_LOADING` 关闭，运行时不加载外部插件；`WITH_EXAMPLES`、`BUILD_TESTING`、`WITH_GDK_PIXBUF`、`WITH_UNCOMPRESSED_CODEC`、`WITH_HEADER_COMPRESSION`、`WITH_LIBSHARPYUV`、`ENABLE_PARALLEL_TILE_DECODING` 关闭。
- 调用面（`heif/src/main/cpp/heif_decoder.cpp`）：`decodeHeif` 先分配安全限额并收紧 `max_image_size_pixels` 与内存上限，设置解码线程数为 1、编解码器线程数为 2，再读文件或内存 → 取主图像句柄与尺寸 → `heif_decode_image` → 必要时 `heif_image_scale_image`。只解码主图像；不调用序列（track）接口，不调用编码接口。另外 `readHeifExif` 另开一个只读 `heif_context` 读取主图像 EXIF 元数据并交给上层 AndroidX `ExifInterface` 消费，与未构建的 `heifio` CLI 工具路径无关。
- 输入来源：经相机 Wi-Fi 列出的照片文件（HEIF）。ARW 的内嵌预览不经过这两个库。

### 4.3 libde265 v1.1.3

上游已发布的仓库公告 13 条，全部已含修复：

| GHSA | CVE | 严重度 | 受影响 | 修复版本 | 判定 |
|---|---|---|---|---|---|
| GHSA-vm5w-mrw5-q329 | – | High | >= 1.0.16, <= 1.1.2 | 1.1.3 | 已含 |
| GHSA-mm7m-v26f-wf8x | – | Moderate | <= 1.1.1 | 1.1.2 | 已含 |
| GHSA-xp3h-6f5r-8cxp | – | Moderate | <= 1.1.1 | 1.1.2 | 已含 |
| GHSA-ccfw-29x7-rrx3 | CVE-2026-54240 | High | <= 1.0.18 | 1.1.1 | 已含 |
| GHSA-j2qq-x2xq-g9wr | CVE-2026-54241 | High | <= 1.0.18 | 1.1.1 | 已含（按公告版本） |
| GHSA-hwhx-x2mq-ccr9 | CVE-2026-45382 | Moderate | <= 1.0.18 | 1.0.19 | 已含 |
| GHSA-wg9q-ppqw-6q38 | CVE-2026-45383 | Moderate | <= 1.0.18 | 1.0.19 | 已含（按公告版本） |
| GHSA-wqrf-6rf5-v78r | CVE-2026-33164 | High | <= 1.0.16 | >= 1.0.17 | 已含（按公告版本） |
| GHSA-653q-9f73-8hvg | CVE-2026-33165 | Moderate | <= 1.0.16 | >= 1.0.17 | 已含（按公告版本） |
| GHSA-g5hj-rf9f-7vxm | CVE-2026-49337 | Low | <= 1.0.19 | 公告写 1.0.20，该 tag 不存在 | 已含（修复提交在 v1.1.0） |
| GHSA-g2rg-wj66-w594 | CVE-2026-49295 | Medium-High | <= 1.0.19 | 公告写 1.0.20，该 tag 不存在 | 已含（修复提交在 v1.1.0） |
| GHSA-vv8h-932h-7r86 | CVE-2026-49346 | High | <= 1.0.19 | 未填 | 已含（修复提交在 v1.1.0） |
| GHSA-x27c-jp65-g395 | – | Medium | <= 1.0.19 | 未填 | 已含（修复提交在 v1.1.0） |

「按公告版本」指上游提交记录里没有找到对应的修复提交，只凭公告给出的修复版本不高于 v1.1.3 判定。

待定项：

| 条目 | 内容 | 判定 |
|---|---|---|
| GHSA-gcwv-rhgp-4mpm | 修复提交 956cd8c0（2026-09-30）：SPS 的一致性窗口偏移改为与剩余范围比较，避免两个编码值相加回绕。公告页尚未公开，严重度未知 | **未含**：提交不在任何 tag 里 |
| CVE-2026-88373（GHSA-24mr-r2pj-2fq7，High 7.5） | 零长度 NAL 单元导致向空目标 `memcpy` | **已有防护**：v1.1.3 的 `NAL_Parser::push_NAL` 在改动状态前拒绝长度小于 2 的输入（提交 f8d32491，2026-08-26） |
| CVE-2025-61147（GHSA-4phc-m7h5-frwr，Moderate 6.2） | `decoder_context::compute_framedrop_table()` 段错误 | **未决**：该函数在报告提交与 v1.1.3 之间没有变化，上游没有对应的修复提交，也没有复现样本 |
| CVE-2025-29482（GHSA-43jx-m6w2-jq4p，Moderate） | libheif 1.19.7 内置 libde265 的 SAO 缓冲区溢出，未给修复版本 | **未证实**：疑似与 GHSA-j2qq-x2xq-g9wr 同一问题（已含修复），无法确认 |
| CVE-2026-134040（GHSA-6jqx-44gr-w24x，High 7.8） | 另一图像软件解析 HEIC 时堆溢出，称「使用了有漏洞的 libde265」，未给版本 | **无法判定**：等公告给出受影响版本或修复版本 |

### 4.4 libheif（盘点时 v1.23.6，2026-12-20 升到 v1.23.7）

上游已发布的仓库公告 90 条：72 条的修复版本不高于 v1.23.6（盘点时已含）；16 条的修复只在 v1.23.7（盘点时**本仓库未含**，2026-12-20 升级后已含）；另 2 条，一条标注不受影响，一条只影响未构建的 heifio TIFF 工具路径且未给修复版本。另有 1 条（GHSA-c6m8-778m-cf4f，限制元数据解压的累计工作量）只出现在 v1.23.7 的提交记录里、公告页尚未公开，未评估。

升级前未含的 16 条公告（均发布于 2026-10-26，v1.23.7 已修复）与盘点时按第 4.2 节的初判（5 条可达、11 条不可达）：

| GHSA | 严重度 | 问题 | 初判 | 依据 |
|---|---|---|---|---|
| GHSA-48p4-gj45-w9v6 | High | 派生图像反复解码大图，CPU 耗尽 | 可达 | 派生图像（网格、叠加、恒等、变换）在主图像解码路径上；修复落在 `context.cc` 与 `image-items/` |
| GHSA-hhg3-fxg7-3gxw | High | 打开带色彩配置关联的文件时 CPU 消耗过高 | 可达 | 发生在读取文件阶段；修复落在 `context.cc` |
| GHSA-2g6j-vhr6-6wrj | High | 一个图像项含多张编码画面，CPU 耗尽 | 可达 | 修复覆盖 `codecs/hevc_dec.cc`，本仓库唯一的解码器走这里 |
| GHSA-7qm8-hj35-269r | High | 反复图像变换，CPU 耗尽 | 可达 | 变换在解码路径上；修复落在 `context.cc` 与 `security_limits.h` |
| GHSA-74mj-m37q-h3q9 | High | `stsc` 查找是二次复杂度，打开文件时 CPU 拒绝服务；公告未填修复版本 | 可达 | 文件读取路径即解析 `moov` 与轨道盒子（不需调用序列解码）；修复落在 `sequences/seq_boxes.cc` |
| GHSA-rcqc-842v-m26h | High | 网格里被跳过的图块经 item ID 0 造成解码死锁 | 不可达 | 上游公告明确要求至少两个并行图块解码线程，对应 `grid.cc` 中受 `#if ENABLE_PARALLEL_TILE_DECODING` 保护的任务派发；`CMakeLists.txt` 第 37 行强制设为 `OFF` |
| GHSA-35mc-3887-rr37 | High | 派生网格图块的并行解码堆 use-after-free，只影响 1.23.6 | 不可达 | 同样受 `ENABLE_PARALLEL_TILE_DECODING=OFF` 编译开关直接关闭（不同于可调的编解码线程数 `num_codec_threads`） |
| GHSA-73j7-gvm9-x8q6 | High | 序列样本反复不产出解码结果，CPU 耗尽 | 不可达 | 需要解码序列轨道；修复落在 vvdec 插件与 `sequences/track_visual.cc` |
| GHSA-hpg4-g2gc-pq42 | High | 混合尺寸序列帧的填充堆溢出 | 不可达 | 序列与编码器路径 |
| GHSA-9rpf-2x22-78m9 | High | 编码时缩略图句柄未初始化 | 不可达 | 编码路径（`heif_enc` 示例与辅助图像接口） |
| GHSA-xwcv-cp39-m2w4 | High | 无法解析的 AVC SPS 在 OpenH264 中越界读 | 不可达 | 没有编译任何 AVC 解码器且 `ENABLE_PLUGIN_LOADING=OFF` |
| GHSA-fpr5-xpfr-vcq3 | High | AV1 长 UVLC 绕过编码尺寸限制 | 不可达 | 所有 AV1 解码器（libaom、dav1d 等）编译选项均关闭，且 `ENABLE_PLUGIN_LOADING=OFF` 运行时不加载外部插件 |
| GHSA-jx54-6rm6-2cgj | High | AV1 OBU 封装不匹配 | 不可达 | 同上，所有 AV1 解码器均关闭且运行时不加载外部插件 |
| GHSA-pfcm-ffqg-84hx | High | Exif IFD 环状指针，CPU 耗尽 | 不可达（按公告描述） | 公告范围是 `heifio` 工具（本仓库未构建）；修复落在 `heifio/exif.cc`（本仓库 EXIF 经 `readHeifExif` + AndroidX `ExifInterface` 读取） |
| GHSA-r9cg-w542-g7hj | Low | `heif-dec` 与 `heif-info` 释放未初始化的指针 | 不可达 | 不构建示例工具 |
| GHSA-gff5-3vgr-p8h2 | Moderate | gdk-pixbuf 加载器使用未初始化的图像指针 | 不可达 | 不构建 gdk-pixbuf 加载器 |

- 初判只依据公告描述、修复提交改动的文件与本仓库的构建开关和调用面，没有用样本验证；「不可达」不等于已经证明安全，升级后不必再逐条证明。
- 可达的 5 条都是资源耗尽（解码卡住、耗电），没有公告把它们标为 Critical，也没有代码执行类的描述。前提是攻击者能让应用去解码一个构造过的文件，本仓库的输入来自相机存储。应用层对解码有没有超时保护没有核对。
- `WITH_HEADER_COMPRESSION` 关闭，未压缩编解码器关闭，这两类相关的旧公告在本构建里没有入口。

### 4.5 第三方条目（不计入判定）

GitHub 全库检索到的其余条目有两类：第三方软件（sharp、Krita、astro、next、pillow-heif）打包旧版本 libheif / libde265 的公告，以及没有版本信息的 CVE 导入。前者给出的修复版本都不高于本仓库版本；后者里 CVE-2026-134042（Krita 解析 HEIC 越界写，称使用了有漏洞的 libheif）没有版本信息，无法判定，复查条件见第 7 节。

## 5. 处理建议与升级前置（待所有者决策）

1. libheif：升到 v1.23.7（提交 `12a259a5882dd99d45ec5fc77e296a3b620d1e2e`）——**2026-12-20 已完成**（所有者确认，`DECISIONS.md` D-060），消除 5 条可达的资源耗尽类问题。升级是 gitlink 变更，须所有者确认后再做（`DECISIONS.md` 追加决定，`docs/todo.md` 立项）。
2. libde265：保持 v1.1.3。GHSA-gcwv-rhgp-4mpm 的修复尚未发布，不跟进到主干提交；等上游发布新 tag 再评估。

升级后的验证路径（真机升级前置）：

- 构建与静态检查：`./gradlew :app:assembleDebug`（debug 变体含 arm64-v8a 与 x86_64 两个 ABI）→ `scripts/check.sh` 末行 `check: PASS`。
- 公告复核：按第 3.2 节重跑，确认 16 条变为已含，并检查新版本没有引入新的未含公告。
- 真机冒烟（`SMOKE_TESTS.md` 的 Wi-Fi 照片项，由所有者安排时间）：HEIF 缩略图浏览、单张与批量下载并转 JPEG、尺寸与方向正确、与升级前同一批样张逐张比对；ARW 预览回归（不经 libheif，确认未被波及）；异常样本（截断文件、非 HEIF 改名文件）报错不崩溃。
- 体积与 ABI：`scripts/release_assert_apk.sh` 通过；对比升级前后 `libheif.so` 与 `libde265.so` 的大小。
- 回退：还原 gitlink 提交即可，两个库没有数据迁移。

**所有者决定（2026-12-12，`DECISIONS.md` D-030）**：原生解码库升级单独立项（`docs/todo.md` #112），先按本节与第 7 节复查候选版本，待 arm64 手机与相机实拍样本到位后再实施并完成签收，不与 B3–B5 清理/收拢混做。

**所有者补充（2026-12-13，`DECISIONS.md` D-033）**：升级搁置，`libheif` / `libde265` 保持当前版本，待办 #112 删除。日常使用中遇到解码问题，或上游公告出现影响本机输入来源的修复时再立项；立项时的验收改用主机测试、模拟器设备测试与公告复核，不再要求真机。

## 6. 外部依赖抽查（Maven）

| 版本目录 | 声明 | 锁文件里的坐标 | 说明 |
|---|---|---|---|
| Room | 2.8.5 | `androidx.room:room-runtime`、`room-ktx`、`room-common`（含 `-jvm`）、`room-runtime-android` 全部 2.8.5 | 5 条坐标版本一致；`room-compiler` 只在 KSP 类路径 |
| Compose BOM | 2026.09.00 | `androidx.compose:compose-bom` 2026.09.00；`androidx.compose.ui:ui` 等 1.12.1 | Compose 库在版本目录里不写版本，由 BOM 决定 |
| Material3（Jetpack） | 由 BOM 决定 | `androidx.compose.material3:material3` 1.5.0-alpha22 | 预发布版；app 直接声明，多平台的 material3 也依赖它 |
| Material3（多平台） | 1.12.0-alpha03 | `org.jetbrains.compose.material3:material3` 1.12.0-alpha03 | 预发布版，`sharednew` 直接声明 |
| Compose 多平台插件 | 1.12.2 | `org.jetbrains.compose.ui:ui-android` 1.12.2 → `androidx.compose.ui:ui-android` 1.12.1 | `sharednew` 的 Compose 依赖经多平台坐标转到 Jetpack 坐标 |
| lifecycle | 2.11.0 | `androidx.lifecycle:*` 与 `org.jetbrains.androidx.lifecycle:*` 2.11.0 | 两套坐标并存，版本一致 |
| navigation3 / navigationevent | 1.2.0 | `androidx.navigation3:*`、`androidx.navigationevent` 1.2.0 | 一致 |
| activity-compose | 1.13.0 | `androidx.activity:*` 1.13.0 | 一致 |
| appcompat | 1.8.0 | `androidx.appcompat:*` 1.8.0 | 一致 |
| core-ktx | 1.19.1 | `androidx.core:*` 1.19.1 | 一致 |
| haze | 2.1.0 | `dev.chrisbanes.haze:haze`、`haze-blur`、`haze-utils`（含 `-android`）2.1.0 | 一致 |
| kotlinx-serialization-core | 1.12.0 | `kotlinx-serialization-core`（含 `-jvm`）1.12.0 与 `kotlinx-serialization-bom` 1.12.0 | 一致 |

传递依赖的处理：

- 只经传递进入、版本目录没有声明的例子：`com.google.errorprone:error_prone_annotations` 2.15.0、`androidx.constraintlayout:constraintlayout` 2.2.1、`androidx.fragment:fragment` 1.5.4（经 `com.google.android.material:material` 1.14.0 与 appcompat）；`com.google.guava:listenablefuture` 1.0（经 `androidx.concurrent:concurrent-futures` 与 `androidx.core`）；`co.touchlab:stately-concurrency` 2.1.0（经 `com.diamondedge:logging`）；`org.jspecify:jspecify` 1.0.0（经 `androidx.collection` 与 `lifecycle-common`）；`androidx.sqlite:sqlite-bundled-android` 2.7.1（经 `sharednew`）。
- 传递依赖同样在 207 条里、同样被扫描；锁文件按坐标固定，所以它们的版本也随锁文件确定。
- 版本冲突由 Gradle 取高，例如 `androidx.annotation` 1.8.1 → 1.10.0、`androidx.fragment` 1.2.5 → 1.5.4、`kotlin-stdlib` 2.0.x → 2.4.21。

上游现状（信息项，不代表要升级；2026-12-06 查询公开仓库索引）：

| 坐标 | 本仓库 | 上游最新稳定版 |
|---|---|---|
| `androidx.room:room-runtime` | 2.8.5 | 2.8.5 |
| `androidx.compose:compose-bom` | 2026.09.00 | 2026.12.00 |
| `androidx.compose.ui:ui` | 1.12.1 | 1.13.1 |
| `androidx.compose.material3:material3` | 1.5.0-alpha22 | 1.5.0（稳定版已发布） |
| `org.jetbrains.compose.material3:material3` | 1.12.0-alpha03 | 1.13.0 |
| `org.jetbrains.compose:compose-gradle-plugin` | 1.12.2 | 1.13.0 |
| `androidx.lifecycle:lifecycle-runtime` | 2.11.0 | 2.11.1 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | 1.9.0 | 1.11.0 |
| `dev.chrisbanes.haze:haze` | 2.1.0 | 2.2.0 |
| `com.google.android.material:material` | 1.14.0 | 1.14.0 |
| `androidx.sqlite:sqlite-bundled` | 2.7.1 | 2.7.1 |
| `com.android.tools.build:gradle`（构建期） | 9.4.1 | 9.5.3 |
| `org.jetbrains.kotlin:kotlin-gradle-plugin`（构建期） | 2.4.21 | 2.5.0 |

`androidx.navigation3` 与 `com.google.accompanist:accompanist-permissions` 的索引没有取到，未核对。

**Material3 多平台 alpha 单独批次**：`sharednew` 直接依赖的 `org.jetbrains.compose.material3:material3` 1.12.0-alpha03 是预发布版，Jetpack 侧落在 1.5.0-alpha22。若后续升到稳定版（目前多平台已有 1.13.0，是否需连带调整 Compose 多平台插件与 Compose BOM 属于待验证的依赖假设），会改动组件默认行为与动效，受「既有 UI 与动效基线只降不升」约束，须在独立检出里先核对候选依赖图并做真机 UI 回归，不并入依赖例行更新。

## 7. 复查触发条件

- `gradle/libs.versions.toml` 或构建脚本直接依赖有版本变化或新增依赖；两个子模块的 gitlink 或原生编解码构建开关（`heif/src/main/cpp/CMakeLists.txt`）发生变化。
- 距上次盘点超过 90 天，或发版（`scripts/release_build.sh`）前距上次盘点超过 90 天。
- 上游发布新 tag：libde265（尤其含 GHSA-gcwv-rhgp-4mpm 修复的版本）、libheif。
- 第 4.3 与 4.4 节的待定条目有了版本信息、修复版本或复现样本：CVE-2025-61147、CVE-2025-29482、CVE-2026-134040、CVE-2026-134042、GHSA-c6m8-778m-cf4f。
- Android 安全公告或 OSV 新增涉及本文坐标的条目。

复查时按第 3 节重跑，只更新对应小节的数字与结论，并在第 0 节改盘点日期与基线提交。

## 8. 签核状态

- Maven 发布运行时：已扫描，已知漏洞 0 条，阳性对照通过。
- libde265：13 条已发布公告已含修复；1 条未发布的修复与 3 条待定（第 4.3 节），记「未决」，不签「无已知漏洞」。
- libheif：2026-12-20 升到 v1.23.7，16 条公告的修复已含（盘点时初判 5 条可达、11 条不可达）；主机解码测试通过，升级后的真机验证未做（所有者决定不做，D-032）。
- 未覆盖范围见第 1 节；升级后的真机验证未做。
