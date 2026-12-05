// Top-level build file where you can add configuration options common to all sub-projects/modules.
import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.jetbrains.compose) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.jetbrains.kotlin.serialization) apply false
    id("com.google.devtools.ksp") version "2.3.12" apply false
    id("androidx.room") version "2.8.5" apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.kover)

}

// 覆盖率报告（Kover）：在根项目聚合 app 与 sharednew，生成的资源访问类不计入。
// 只记录、不设门槛（DECISIONS.md D-009）。报告在 build/reports/kover/（report.xml 与 html/）。
// 生成命令见 SMOKE_TESTS.md 与 docs/audit-2026-12-plan.md 的 F-T07。
dependencies {
    kover(project(":app"))
    kover(project(":sharednew"))
}

// 主机测试的 JVM 临时目录放在各自模块的构建目录下。Robolectric 会把原生运行时和字体解压到
// java.io.tmpdir；/tmp 是一块不大的内存盘时，它可能被别的程序占满，几百个界面测试会同时报
// 「设备上没有空间」。磁盘上的构建目录不受影响，也随 clean 一起清掉。
subprojects {
    tasks.withType<Test>().configureEach {
        val hostTestTmp = layout.buildDirectory.dir("tmp/${name}")
        doFirst("Create the host-test temp directory") { hostTestTmp.get().asFile.mkdirs() }
        jvmArgs("-Djava.io.tmpdir=${hostTestTmp.get().asFile.absolutePath}")
    }
}

kover {
    reports {
        filters {
            excludes {
                packages("cameragps.sharednew.generated.resources")
            }
        }
    }
}
