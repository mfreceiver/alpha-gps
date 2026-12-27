<p align="left"><img width="96" src="docs/brand/alpha-gps-icon.svg" alt="AlphaGPS icon" /></p>

# AlphaGPS

[![Release](https://img.shields.io/github/v/release/mfreceiver/alpha-gps?display_name=tag&sort=semver)](https://github.com/mfreceiver/alpha-gps/releases)

**通过蓝牙向索尼 Alpha 相机写入 GPS 位置与时间，并提供蓝牙快门及相机 Wi-Fi 取景、遥控和照片传输。**

AlphaGPS 是 [Saschl/alpha-gps](https://github.com/Saschl/alpha-gps)（GPL-3.0）的个人定制分支，
由 mfreceiver 自 2026-11 起维护。不通过任何应用市场分发。

## 功能

- **GPS 位置与时间写入** —— 在获得授权后读取手机位置，经蓝牙低功耗（BLE）写入配对的索尼相机，
  照片在相机端完成地理标记；时间来自手机系统时钟，时区与夏令时来自系统设置。校时和区域调整取决于相机能力及菜单设置。
  设置中的「仅发送精确位置」默认关闭。开启后，仅当手机获得精确位置权限且报告的水平精度在 30 米以内时才发送位置。精度未知时等待下一次定位，校时不受影响。
- **遥控拍摄** —— 支持 BLE 快门，以及相机 Wi-Fi 实时取景、快门和相机支持的拍摄参数（如快门速度、光圈、ISO、曝光补偿与白平衡）。可用功能和参数随相机及当前模式变化；部分机型的蓝牙遥控与位置联动可能互斥。
- **相机 Wi-Fi 照片浏览与下载** —— 连接相机 Wi-Fi 后浏览相机内照片：
  - 按日期分组（最新在前）的图库，缩略图懒加载；
  - 多选与长按拖动跨日区间选择；
  - 下载格式：**每次询问**（默认）、**JPG**、**RAW** 或 **全部原件**；不含所选格式的照片自动跳过，
    并在结果汇总中计数。JPG 和 RAW 选项下载相应原件；全部原件选项下载所有原件，包括 HEIF，不自动转换。
  - 「仅未保存」默认只看本次会话。可在设置中开启「记住下载记录」，下次连接时也会核对相机文件身份和本机相册记录。清空或关闭下载记录不会删除照片。需要副本时，可在预览页重新下载。
  - HEIF 预览会尝试解码；解码不可用时回退显示相机缩略图。原件下载独立于预览解码。
- **后台保持与自动重连** —— 基于 companion device 的连接方式配合前台服务；可选“相机离开后待机”
  模式，保持服务就绪以自动重连。

仅支持英文与简体中文，仅支持 Android。

## 支持的相机

凡是支持与 Imaging Edge Mobile 或 Creators' App 蓝牙位置联动的索尼相机原则上均可使用。
以下型号的 GPS 地理标记已经上游用户实测确认：

| 型号 | 备注 | Issues 链接 |
| --- | --- | --- |
| A1 | — | — |
| [A7 III](https://github.com/Saschl/alpha-gps/issues/260) | — | [#260](https://github.com/Saschl/alpha-gps/issues/260) |
| [A7 IV](https://github.com/Saschl/alpha-gps/issues/301) | — | [#301](https://github.com/Saschl/alpha-gps/issues/301) |
| [A7 V](https://github.com/Saschl/alpha-gps/issues/79) | — | [#79](https://github.com/Saschl/alpha-gps/issues/79) |
| A7C II | 经邮件确认 | — |
| [A7R III](https://github.com/Saschl/alpha-gps/issues/95#issuecomment-5609520240) | 需在相机菜单启用 **Location Info. Link** | [#95](https://github.com/Saschl/alpha-gps/issues/95#issuecomment-5609520240) |
| [A7R V](https://github.com/Saschl/alpha-gps/issues/199) | — | [#199](https://github.com/Saschl/alpha-gps/issues/199) |
| [A99 II](https://github.com/Saschl/alpha-gps/issues/294) | GPS 已确认；报告中时间校正与区域调整被禁用 | [#294](https://github.com/Saschl/alpha-gps/issues/294) |
| [A6400](https://github.com/Saschl/alpha-gps/issues/195) | — | [#195](https://github.com/Saschl/alpha-gps/issues/195) |
| [A6500](https://github.com/Saschl/alpha-gps/issues/301) | 地理标记已确认；其余功能受相机能力限制 | [#301](https://github.com/Saschl/alpha-gps/issues/301) |
| [A6700](https://github.com/Saschl/alpha-gps/issues/294) | — | [#294](https://github.com/Saschl/alpha-gps/issues/294) |
| [ZV-1](https://github.com/Saschl/alpha-gps/issues/100) | — | [#100](https://github.com/Saschl/alpha-gps/issues/100) |
| [ZV-E10](https://github.com/Saschl/alpha-gps/issues/67#issuecomment-3678222970) | — | [#67](https://github.com/Saschl/alpha-gps/issues/67#issuecomment-3678222970) |

以上为用户报告，不构成保证。仅 Wi-Fi 联动的机型（如
[A6000](https://github.com/Saschl/alpha-gps/issues/236)）无法使用蓝牙地理标记。

## 系统要求

- Android 12（API 31）及以上。发布包仅支持 **arm64**（`arm64-v8a`），调试包额外支持 x86_64 模拟器原生运行。
- 支持蓝牙位置联动的索尼相机（见上表）用于 GPS 写入；相机 Wi-Fi 用于照片浏览、下载和遥控；各功能取决于相机支持的能力。
- 仅 Android：iOS 应用与 Apple 相关源集已从本仓库移除。

## 构建

### 前置条件

- **Git**：除克隆仓库外，还要能取回 HEIF 解码用的原生子模块（libheif、libde265）。
- **可执行 Gradle wrapper 的 shell**：`./gradlew` 是 POSIX shell 脚本，Windows 在 WSL 或 Git Bash 下执行，或改用 `gradlew.bat`。
- **启动 Java 与 JDK 21（JetBrains Runtime）**：Gradle wrapper（`./gradlew` / `gradlew.bat`）在启动阶段就需要 `JAVA_HOME` 或 `PATH` 里已有可用的 `java` 才能拉起 Gradle，继而按 `gradle/gradle-daemon-jvm.properties` 的要求经 `api.foojay.io` 自动下载 **JetBrains 21** 作为守护进程 JDK（需要联网，放到 Gradle 用户目录）。执行 `./gradlew --version` 时会分别打印两项：`Launcher JVM`（用于启动 wrapper 的本机 Java）与 `Daemon JVM`（按条件钉住的 JetBrains 21）。源码与 Kotlin JVM 目标仍为 **17**（`app/build.gradle.kts`），只装 JDK 17 但没有可用启动 Java 时 `./gradlew` 无法起步，也不匹配守护进程要求。
- **Android SDK**：最低运行系统是 **Android 12（API 31）**；构建需安装 Command-line Tools（提供 `sdkmanager`）与 Platform-Tools（`adb`），并接受 SDK 许可，具体组件：
  - 编译平台 `android-37.0` 与 `android-37.1`（`app` 与 `sharednew` 以 37.1 为 compileSdk，`heif` 模块以 37.0 为 compileSdk；确切包名以 `sdkmanager --list` 为准）；
  - Build Tools：仓库没有钉住版本，使用 AGP 自带的默认版本，缺失时 Gradle 自动下载；已安装的版本用 `sdkmanager --list` 核对；
  - NDK `29.0.14206865`（app 与 heif 两个模块的 `ndkVersion`）与 CMake `3.22.1`（`heif/build.gradle.kts` 的 `externalNativeBuild.cmake.version`）；缺失时 Gradle 自动下载。
- **SDK 路径**：二选一——设置环境变量 `ANDROID_HOME`，或在仓库根目录写不入库的 `local.properties`。

  ```properties
  sdk.dir=<你的 Android SDK 路径>
  ```

  Java Properties 不展开 `$HOME` 或环境变量，这里要写真实的绝对路径。

SDK 组件可以用命令行一次装齐：

```bash
sdkmanager "platform-tools" "platforms;android-37.0" "platforms;android-37.1" "ndk;29.0.14206865" "cmake;3.22.1"
```

### 构建调试包

```bash
git submodule update --init --recursive            # 首次检出、或子模块指针变化后必须执行
git submodule status --recursive                   # 每行以空格开头表示与记录一致；- 表示未初始化，+ 表示检出的提交与记录不一致
./gradlew --version                                # 显示 Gradle 9.8.2，Daemon JVM 为 JetBrains 21（Launcher JVM 为本机启动用 Java）
./gradlew :app:assembleDebug
find app/build/outputs/apk/debug -name '*.apk'     # app-debug.apk
```

首次构建需要联网：下载 Gradle 发行版、JetBrains Runtime 21、公开的 Maven 依赖，以及缺失的 SDK 组件。
调试包用自动生成的 debug keystore 签名，不需要发布签名凭据。

交付前在仓库根目录运行 `scripts/check.sh`（UI 守卫、架构守卫、离线自测、单元测试与 release Kotlin 编译、Lint 零错误门禁，末行应为 `check: PASS`；发版前加 `--full` 另含调试包、仪器测试编译与覆盖率报告）；新检出首次运行前须先启用入库钩子（提交说明检查与推送前指纹扫描；`git config core.hooksPath scripts/git-hooks`，否则 `git_hooks_test` 会失败）；
涉及设备的改动按 [SMOKE_TESTS.md](SMOKE_TESTS.md) 跑设备自动测试（真机冒烟不做，`DECISIONS.md` D-032）。
构建与发版细节见 [AGENTS.md](AGENTS.md) 的「构建与发版要点」与 `scripts/release_build.sh`。发版是手动确认的步骤。

## 来源与致谢

本项目是 [Saschl/alpha-gps](https://github.com/Saschl/alpha-gps)（GPL-3.0）的分支，许可证仍为 GPL-3.0。
上游项目又得益于：

- [anoulis/sony_camera_bluetooth_external_gps](https://github.com/anoulis/sony_camera_bluetooth_external_gps) ——
  弄清索尼蓝牙 GPS 协议的 Python 脚本。
- [mlapaglia/AlphaSync](https://github.com/mlapaglia/AlphaSync) —— 为使用 Creators' App（而非
  Imaging Edge）的设备启用该功能的经验。

如需支持**上游原作者（Saschl）**，见其 [Buy Me A Coffee](https://buymeacoffee.com/wj8tism4dq) 页面。

## 商标声明

AlphaGPS 与索尼公司无关联，未获其认可或赞助。"Sony" 与 "Alpha" 是 Sony Group Corporation 的商标。
本项目是与其相机互操作的独立工具。

## 隐私

AlphaGPS 不收集、不上传任何数据，详见 [privacy.md](privacy.md)。
