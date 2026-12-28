import java.io.IOException
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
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
            minorApiLevel = 2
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

    lint {
        // An error fails the build; scripts/lint_gate.sh also counts what the reports hold.
        abortOnError = true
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
//
// The script does all of it: which devices (ANDROID_SERIAL; task-level --serial is rejected
// because AGP 9.4.1 throws on it), the user the tests run as, every adb call with its timeout,
// and the result. This task only hands over what the script cannot look up itself, and fails when
// the script fails: a grant that could not be read is never taken as absent.
// scripts/revoke_background_location_for_device_tests_test.sh self-tests the script offline.
abstract class RevokeBackgroundLocationBeforeDeviceTests : DefaultTask() {
    @get:Input
    abstract val adbPath: Property<String>

    @get:Input
    abstract val applicationId: Property<String>

    @get:Input
    abstract val minSdk: Property<Int>

    /** The task names and task options of this invocation, in command-line order. */
    @get:Input
    abstract val commandLineArguments: ListProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val scriptFile: RegularFileProperty

    @TaskAction
    fun revoke() {
        val command =
            listOf(
                "python3",
                scriptFile.get().asFile.absolutePath,
                "--adb",
                adbPath.get(),
                "--application-id",
                applicationId.get(),
                "--min-sdk",
                minSdk.get().toString(),
                "--reject-task-serial",
            ) + commandLineArguments.get().map { "--gradle-arg=$it" }
        val process =
            try {
                ProcessBuilder(command).redirectErrorStream(true).start()
            } catch (error: IOException) {
                throw GradleException(
                    "Could not start ${command.first()} to take the background location grant " +
                        "away (${error.message}). The device tests need the grant to be absent, " +
                        "so they do not start. python3 (standard library only) has to be on the PATH.",
                    error,
                )
            }
        // The output is drained while the process runs: a script that says more than a pipe holds
        // would otherwise block for good behind a reader that waits for the process first.
        val lines = Collections.synchronizedList(mutableListOf<String>())
        val reader =
            thread(isDaemon = true, name = "revoke-background-location-output") {
                process.inputStream.bufferedReader().useLines { output ->
                    output.forEach { lines.add(it) }
                }
            }
        if (!process.waitFor(30, TimeUnit.MINUTES)) {
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
            throw GradleException(
                "The script that takes the background location grant away did not finish within " +
                    "30 minutes and was stopped. Its output so far:\n${snapshot(lines)}"
            )
        }
        reader.join(10_000)
        snapshot(lines).forEach { logger.lifecycle(it) }
        val exitCode = process.exitValue()
        if (exitCode != 0) {
            throw GradleException(
                "Taking the background location grant away failed (exit code $exitCode), so the " +
                    "device tests do not start. The reason is in the output above."
            )
        }
    }

    private fun snapshot(lines: List<String>): List<String> = synchronized(lines) { lines.toList() }
}

// Read here, at configuration time, from the public API; the task action does not touch Gradle.
val deviceTestTaskArguments = gradle.startParameter.taskRequests.flatMap { it.args }
val revokeBackgroundLocationBeforeDeviceTests =
    tasks.register<RevokeBackgroundLocationBeforeDeviceTests>("revokeBackgroundLocationBeforeDeviceTests") {
        group = "verification"
        description =
            "Takes the background location grant away from the installed app before the device tests run."
        val sdkDirectory = androidComponents.sdkComponents.sdkDirectory
        outputs.upToDateWhen { false }

        adbPath.set(sdkDirectory.map { it.file("platform-tools/adb").asFile.absolutePath })
        applicationId.set(
            checkNotNull(android.defaultConfig.applicationId) { "The app has no applicationId to check." }
        )
        minSdk.set(checkNotNull(android.defaultConfig.minSdk) { "The app has no minSdk." })
        commandLineArguments.set(deviceTestTaskArguments)
        scriptFile.set(
            rootProject.layout.projectDirectory.file("scripts/revoke_background_location_for_device_tests.py")
        )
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
    implementation(libs.kotlinx.coroutines.core)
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
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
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

