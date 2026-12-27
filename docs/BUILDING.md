# 构建与验证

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
涉及设备的改动按 [SMOKE_TESTS.md](../SMOKE_TESTS.md) 跑设备自动测试（真机冒烟不做，`DECISIONS.md` D-032）。
构建与发版细节见 [AGENTS.md](../AGENTS.md) 的「构建与发版要点」与 `scripts/release_build.sh`。发版是手动确认的步骤。
