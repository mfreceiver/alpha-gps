import java.util.concurrent.TimeUnit
import org.gradle.api.GradleException
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.kotlin.serialization)
    alias(libs.plugins.jetbrains.compose)
    id("androidx.room")
    id("com.google.devtools.ksp")
    alias(libs.plugins.kover)
}

room {
    schemaDirectory("$projectDir/schemas")
}

android {
    namespace = "com.saschl.cameragps"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    // Reproducible builds: native libs (libsqliteJni.so from sqlite-bundled) are
    // stripped with the NDK's llvm-strip, so CI and F-Droid must use the SAME
    // NDK. Keep in sync with `ndk:` in the fdroiddata
    ndkVersion = "29.0.14206865"

    androidResources {
        generateLocaleConfig = true
        // Ship only the English baseline + Simplified Chinese; keeps library
        // locales (Material etc.) out of the APK too. Sync res dirs & AGENTS.md
        // when changing this.
        localeFilters.addAll(listOf("en", "zh-rCN"))
    }

    bundle {
        language {
            enableSplit = false
        }
    }

    // Host (JVM) tests may use Robolectric: they need the merged manifest and resources.
    // Style: @RunWith(RobolectricTestRunner::class) + @Config(sdk = [35]) per test class.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }


    defaultConfig {
        // Custom build: distinct applicationId so it installs alongside the
        // original com.saschl.cameragps. Namespace stays com.saschl.cameragps
        // so Kotlin packages / R class are untouched.
        applicationId = "cn.vectory.alphagps"
        minSdk = 31
        targetSdk = 37
        versionCode = providers.gradleProperty("alphagps.versionCode").get().toInt()
        versionName = "0.3.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Release packages only arm64-v8a. Keep the debug ABI addition in sync
        // with the heif module so every packaged ABI has the native decoder.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // F-Droid builds from source without the keystore or signing secrets — release
    // must fall back to an unsigned APK instead of failing.
    val releaseKeystore = file(System.getenv("SIGNING_KEYSTORE_PATH") ?: "keystore.jks")
    val releaseSigningAvailable =
        releaseKeystore.exists() && System.getenv("SIGNING_KEY_ALIAS") != null

    signingConfigs {
        create("release") {
            keyAlias = System.getenv("SIGNING_KEY_ALIAS")
            keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            storeFile = releaseKeystore
            storePassword = System.getenv("SIGNING_STORE_PASSWORD")
        }
    }

    buildTypes {
        debug {
            ndk {
                abiFilters += "x86_64"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig =
                if (releaseSigningAvailable) signingConfigs.getByName("release") else null

        }
    }

    dependenciesInfo {
        // The dependency-info block is an encrypted blob only Google Play can read;
        // F-Droid rejects APKs that contain it.
        includeInApk = false
        includeInBundle = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        // The NDK filter applies to the APK. Also filter the merged JNI
        // libraries, which can include other ABIs from dependencies.
        variant.packaging.jniLibs.excludes.addAll(
            "lib/armeabi-v7a/**",
            "lib/x86/**",
            "lib/x86_64/**",
        )
    }
}

// The device tests need the background location grant to be absent when the runner starts. An
// install over an earlier build keeps the grants that build was given, and the test process
// cannot take the grant away from itself: the system ends the app's processes after a revoke.
// So the grant is taken back here, before the install, while the app on the device is still the
// old one. A device without the app, or without the grant, is left as it is.
val revokeBackgroundLocationBeforeDeviceTests =
    tasks.register("revokeBackgroundLocationBeforeDeviceTests") {
        group = "verification"
        description =
            "Takes the background location grant away from the installed app before the device tests run."
        val sdkDirectory = androidComponents.sdkComponents.sdkDirectory
        val applicationId = android.defaultConfig.applicationId
        outputs.upToDateWhen { false }

        doLast {
            val appId =
                applicationId ?: throw GradleException("The app has no applicationId to check.")
            val adb = sdkDirectory.get().file("platform-tools/adb").asFile
            val permission = "android.permission.ACCESS_BACKGROUND_LOCATION"
            val grant = Regex(Regex.escape(permission) + ":\\s*granted=(true|false)")

            fun run(vararg arguments: String): String {
                val process =
                    ProcessBuilder(listOf(adb.absolutePath) + arguments)
                        .redirectErrorStream(true)
                        .start()
                val output = process.inputStream.bufferedReader().readText()
                if (!process.waitFor(60, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    throw GradleException("adb ${arguments.first()} did not finish within 60 s.")
                }
                return output
            }

            val serials =
                System.getenv("ANDROID_SERIAL")?.trim()?.takeIf { it.isNotEmpty() }?.let(::listOf)
                    ?: run("devices").lines().filter { it.matches(Regex("\\S+\\s+device")) }
                        .map { it.trim().substringBefore(' ') }
            if (serials.isEmpty()) {
                throw GradleException("No device or emulator is connected for the device tests.")
            }

            serials.forEachIndexed { index, serial ->
                fun onDevice(vararg arguments: String) = run("-s", serial, *arguments)
                fun granted() =
                    grant.find(onDevice("shell", "dumpsys", "package", appId))
                        ?.groupValues?.get(1) == "true"
                val wasGranted = granted()
                if (wasGranted) {
                    onDevice("shell", "pm", "revoke", appId, permission)
                }
                if (granted()) {
                    throw GradleException(
                        "The background location grant is still there on device ${index + 1}. " +
                            "The device tests need it ungranted; uninstall the app from that device " +
                            "or revoke it by hand."
                    )
                }
                logger.lifecycle(
                    "background location before the device tests, device ${index + 1}: " +
                        if (wasGranted) "grant taken away" else "no grant to take away"
                )
            }
        }
    }

tasks.matching { it.name == "connectedDebugAndroidTest" }.configureEach {
    dependsOn(revokeBackgroundLocationBeforeDeviceTests)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }

}

dependencies {

    implementation(project(":sharednew"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.lifecycle.service)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.junit)
    // Host (JVM) unit tests only, as in sharednew: the android-attributed sqlite-bundled artifact
    // carries Android natives; the -jvm variant extracts its own desktop native library, so the
    // bundled driver the app ships with is also the one its host tests run on.
    testImplementation(libs.androidx.sqlite.bundled.jvm)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.sqlite.bundled)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)

    implementation(libs.timber)
    implementation(libs.logging)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.accompanist.permissions)

    implementation(libs.material)

    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.androidx.lifecycle.process)


    // Room database dependencies
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)


    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.androidx.appcompat)

    implementation(libs.components.resources)

}

