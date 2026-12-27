import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}

// Release builds get their version from CI (-PappVersion=1.x). Local builds default to 0.1,
// below every release, so the in-app updater and Android can install releases over them.
val appVersion = (findProperty("appVersion") as String?) ?: "0.1"
require(Regex("""\d+\.\d""").matches(appVersion)) {
    "appVersion must look like 5.7, got $appVersion"
}
val appVersionCode = appVersion.split(".").let { (major, minor) ->
    major.toInt() * 10 + minor.toInt()
}

android {
    namespace = "com.vrec.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    // Needed by the source-built shell-side recorder jar (d8 36.0.0).
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.vrec.app"
        minSdk = 26
        targetSdk = 37
        versionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull() ?: appVersionCode
        versionName = appVersion + ((findProperty("appVersionSuffix") as String?) ?: "")
    }

    defaultConfig {
        ndk {
            // The speech library is large, so ship it for real phones only. Emulator checks add theirs.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            if (providers.gradleProperty("emulatorAbi").isPresent) abiFilters += "x86_64"
        }
    }
    // Compressed in the APK, so an update downloads about half as much.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // The Kreol model only runs on 64-bit phones, so 32-bit ones don't carry its library.
            excludes += listOf("lib/armeabi-v7a/libonnxruntime.so", "lib/armeabi-v7a/libonnxruntime4j_jni.so")
            // Both speech libraries bring a file of the same name for 32-bit PCs, which VREC is never built for.
            excludes += "lib/x86/**"
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }


    signingConfigs {
        getByName("debug") {
            // Distribution restores the original keystore before Gradle configures the
            // project. PR checks without that private file use AGP's ordinary debug
            // signing identity instead of failing validation.
            val distributionKeystore = file("debug.keystore")
            if (distributionKeystore.isFile) {
                storeFile = distributionKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            versionNameSuffix = "-debug"
            signingConfig = signingConfigs.getByName("debug")
        }
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Preserve the existing signing identity for in-place upgrades.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    // Match n2k02theme and n2k02updater's Material 3 ABI. A stale 1.3.0 runtime
    // crashes when users open ModalBottomSheet with NoSuchMethodError.
    implementation("androidx.compose.material3:material3:1.6.0-alpha01")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0") // persistent periodic ADB watchdog
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.compose.material:material-icons-extended")
    // Apache-2.0 alternative of libadb; TLS pairing and X509 identity dependencies.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.87")
    implementation("org.conscrypt:conscrypt-android:2.9.0")
    // Speech recognition on the phone itself (Apache-2.0). Nothing is sent anywhere.
    implementation("com.k2fsa.sherpa.onnx:sherpa-onnx-static-link-onnxruntime:1.13.8@aar")
    // Runs the imported Kreol model (MIT). Newer versions carry telemetry and ask for internet
    // access, which VREC promises not to have: read the library's manifest before changing this.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

 // Opt-in compile-only shared library evaluation; no production runtime cutover.
dependencies {
    implementation("dev.n2k02:theme:0.1.19")
        implementation("dev.n2k02:updater:0.1.46")
    implementation("dev.n2k02:adb-core:0.1.8")
}


// Build the Apache-2.0 JemRec-derived shell recorder (with its embedded scrcpy audio runtime) FROM SOURCE.
// The jar is bundled in the APK; no runtime download or companion app.
val daemonDir = rootProject.file("shellserver")
val daemonJar = File(daemonDir, "vrec-capture.jar")
val buildVrecShellDaemon = tasks.register<Exec>("buildVrecShellDaemon") {
    workingDir = daemonDir
    commandLine("bash", "build.sh")
    inputs.dir(File(daemonDir, "src"))
    inputs.file(File(daemonDir, "build.sh"))
    outputs.file(daemonJar)
}
val bundleVrecShellDaemon = tasks.register<Copy>("bundleVrecShellDaemon") {
    dependsOn(buildVrecShellDaemon)
    from(daemonJar)
    into(layout.projectDirectory.dir("src/main/assets"))
}
// Both classpaths must package the Material 3 ABI used by n2k02theme/updater.
// Compilation alone is not enough: a mismatched runtime can cause NoSuchMethodError
// only when the recording overflow's ModalBottomSheet is first shown.
val verifyComposeMaterial3RuntimeAbi = tasks.register("verifyComposeMaterial3RuntimeAbi") {
    group = "verification"
    description = "Fail the build if Material 3's compile and runtime versions diverge"
    doLast {
        val expected = "1.6.0-alpha01"
        listOf("debugCompileClasspath", "debugRuntimeClasspath").forEach { configurationName ->
            val selectedVersions = configurations.getByName(configurationName)
                .incoming.resolutionResult.allComponents
                .mapNotNull { it.moduleVersion }
                .filter { it.group == "androidx.compose.material3" && it.name == "material3" }
                .map { it.version }
                .distinct()
            check(selectedVersions == listOf(expected)) {
                "$configurationName resolved Material 3 $selectedVersions instead of $expected; " +
                    "this can crash ModalBottomSheet with NoSuchMethodError."
            }
        }
        println("Compose Material 3 compile/runtime ABI verified at $expected")
    }
}

// The speech library comes from a file host rather than a package repository, so pin its content.
val verifySpeechLibrary = tasks.register("verifySpeechLibrary") {
    group = "verification"
    description = "Reject a sherpa-onnx library that isn't the reviewed one"
    val library = configurations.detachedConfiguration(
        dependencies.create("com.k2fsa.sherpa.onnx:sherpa-onnx-static-link-onnxruntime:1.13.8@aar"))
    inputs.files(library)
    doLast {
        val digest = MessageDigest.getInstance("SHA-256").digest(library.singleFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(digest == "0dca55c15b73ddfe1e36a9f969b413ec357f94984344a51278595e29aa05fbd8") {
            "sherpa-onnx has checksum $digest, which was never reviewed"
        }
    }
}

tasks.named("preBuild") {
    dependsOn(bundleVrecShellDaemon)
    dependsOn(verifySpeechLibrary)
    dependsOn(verifyComposeMaterial3RuntimeAbi)
}

 
// Shared updater compatibility contract: every Android build must use a pinned
// dev.n2k02:updater version >= 0.1.19. This task is also available standalone.
val verifySharedUpdaterVersion = tasks.register("verifySharedUpdaterVersion") {
    group = "verification"
    description = "Reject missing, dynamic, or outdated shared Android updater dependencies"
    doLast {
        val updaterDependencies = configurations
            .filter { it.name == "implementation" || it.name == "api" || it.name.endsWith("Implementation") }
            .flatMap { it.dependencies }
            .filter { it.group == "dev.n2k02" && it.name == "updater" }
        check(updaterDependencies.isNotEmpty()) {
            "Missing dev.n2k02:updater dependency. Require a pinned version >= 0.1.19."
        }
        updaterDependencies.forEach { dependency ->
            val version = dependency.version ?: error("dev.n2k02:updater must have a pinned version >= 0.1.19")
            val segments = version.split('.').map { it.toIntOrNull() }
            check(segments.size >= 3 && segments.all { it != null }) {
                "dev.n2k02:updater:$version is not a pinned numeric release version."
            }
            val different = segments.filterNotNull().zip(listOf(0, 1, 19))
                .firstOrNull { (actual, minimum) -> actual != minimum }
            check(different == null || different.first > different.second) {
                "dev.n2k02:updater:$version is outdated; require >= 0.1.19."
            }
        }
    }
}
// preBuild precedes both release and debug APK builds; check covers verification.
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifySharedUpdaterVersion)
}
