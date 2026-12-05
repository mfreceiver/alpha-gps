// Top-level build file where you can add configuration options common to all sub-projects/modules.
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

kover {
    reports {
        filters {
            excludes {
                packages("cameragps.sharednew.generated.resources")
            }
        }
    }
}
