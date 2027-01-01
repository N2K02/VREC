import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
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

// One ABI list for Android packaging and the generated Rust library.
val packagedAbis = listOf("arm64-v8a", "armeabi-v7a") +
    if (providers.gradleProperty("emulatorAbi").isPresent) listOf("x86_64") else emptyList()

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
            abiFilters += packagedAbis
        }
    }
    // Compressed in the APK, so an update downloads about half as much.
    packaging { jniLibs { useLegacyPackaging = true } }

    // The library ships stripped, verified JNI bytes; do not re-strip them.
    packaging.jniLibs.keepDebugSymbols += "**/libadb_frame_scan.so"
    packaging.jniLibs.keepDebugSymbols += "**/libn2k02_network_jni.so"
    packaging.jniLibs.keepDebugSymbols += "**/libn2k02_updater_metadata.so"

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
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    // Match n2k02theme and n2k02updater's Material 3 ABI. A stale 1.3.0 runtime
    // crashes when users open ModalBottomSheet with NoSuchMethodError.
    implementation("androidx.compose.material3:material3:1.6.0-alpha03")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0") // persistent periodic ADB watchdog
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.compose.material:material-icons-extended")
    // Apache-2.0 alternative of libadb; TLS pairing and X509 identity dependencies.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.87")
    implementation("org.conscrypt:conscrypt-android:2.10.0")
    // Speech recognition on the phone itself (Apache-2.0). Nothing is sent anywhere.
    implementation("com.k2fsa.sherpa.onnx:sherpa-onnx-static-link-onnxruntime:1.13.8@aar")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

// Exact reviewed shared dashboard release; no automatic version selection.
val themeVersion = "0.1.0-exp-bbf520932885"
configurations.configureEach {
    resolutionStrategy.force("dev.n2k02:theme:$themeVersion")
    resolutionStrategy.force("dev.n2k02:updater:0.1.0-exp-11a68d0c2f74")
}
dependencies {
    implementation("dev.n2k02:theme:$themeVersion") { version { strictly(themeVersion) } }
    implementation("dev.n2k02:updater:0.1.0-exp-11a68d0c2f74") { version { strictly("0.1.0-exp-11a68d0c2f74") } }
    implementation("dev.n2k02:adb-core:0.1.0-exp-9caa17b8470c")
    // Explicitly anchor the same updater runtime dependency on all app classpaths.
    implementation("dev.n2k02:networkcore:0.1.0-exp-0da0bf8b156e")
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
// The bounded Rust Ogg verifier is compiled for the exact same ABIs as the
// existing APK. It is a tiny independent cdylib; no Rust runtime dependency,
// external package repository, or change to the Android codec path.
val rustCrate = rootProject.file("native/ogg-integrity")
val rustAbis = packagedAbis
val rustOutput = layout.buildDirectory.dir("generated/vrecRustJni/" + rustAbis.joinToString("-"))
val rustTargets = layout.buildDirectory.dir("intermediates/rust-ogg-target")
val androidSdk = androidComponents.sdkComponents.sdkDirectory
// AGP's source-set DSL accepts a concrete directory; the Provider stays
// on the producing Exec task, with explicit native merge dependencies.
android.sourceSets.getByName("main").jniLibs.srcDir(rustOutput.get().asFile)
val buildRustOggIntegrity = tasks.register<Exec>("buildRustOggIntegrity") {
    workingDir = rootProject.projectDir
    inputs.files(fileTree(rustCrate) { exclude("target/**", "**/__pycache__/**") })
    inputs.file(rootProject.file("scripts/build-rust-ogg.sh"))
    inputs.property("abis", rustAbis)
    inputs.property("androidSdkPath", androidSdk.map { it.asFile.absolutePath })
    outputs.dir(rustOutput)
    // Set a valid executable before task input validation, while resolving
    // the Android SDK provider only for an actual native build.
    commandLine("bash", "scripts/build-rust-ogg.sh")
    doFirst {
        commandLine(listOf("bash", "scripts/build-rust-ogg.sh", androidSdk.get().asFile.absolutePath,
            rustOutput.get().asFile.absolutePath, rustTargets.get().asFile.absolutePath) + rustAbis)
    }
}
// Explicitly order the native packaging task as well as preBuild.
tasks.matching { it.name.matches(Regex("merge.*(JniLibFolders|NativeLibs)")) }.configureEach {
    dependsOn(buildRustOggIntegrity)
}

// Both classpaths must package the Material 3 ABI used by n2k02theme/updater.
// Compilation alone is not enough: a mismatched runtime can cause NoSuchMethodError
// only when the recording overflow's ModalBottomSheet is first shown.
val verifyComposeMaterial3RuntimeAbi = tasks.register("verifyComposeMaterial3RuntimeAbi") {
    group = "verification"
    description = "Fail the build if Material 3's compile and runtime versions diverge"
    doLast {
        val expected = "1.6.0-alpha03"
        val sharedPins = mapOf("theme" to themeVersion, "updater" to "0.1.0-exp-11a68d0c2f74", "adb-core" to "0.1.0-exp-9caa17b8470c", "networkcore" to "0.1.0-exp-0da0bf8b156e")
        listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath").forEach { configurationName ->
            val resolvedModules = configurations.getByName(configurationName)
                .incoming.resolutionResult.allComponents
                .mapNotNull { it.moduleVersion }
            val selectedVersions = resolvedModules
                .filter { it.group == "androidx.compose.material3" && it.name == "material3" }
                .map { it.version }
                .distinct()
            check(selectedVersions == listOf(expected)) {
                "$configurationName resolved Material 3 $selectedVersions instead of $expected; " +
                    "this can crash ModalBottomSheet with NoSuchMethodError."
            }
            sharedPins.forEach { (name, pin) ->
                val versions = resolvedModules.filter { it.group == "dev.n2k02" && it.name == name }
                    .map { it.version }.distinct()
                check(versions == listOf(pin)) {
                    "$configurationName resolved dev.n2k02:$name $versions instead of $pin"
                }
            }
        }
        println("Compose Material 3 compile/runtime ABI verified at $expected; shared pins $sharedPins")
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
    dependsOn(buildRustOggIntegrity)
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
            // This one reviewed immutable updater is admitted only with the checksum gate below.
            if (version == "0.1.0-exp-11a68d0c2f74") return@forEach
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
    dependsOn(verifyComposeMaterial3RuntimeAbi)
}


// Exact immutable experimental AAR: reject a substituted package before app builds.
// The library publication checked the same tested artifact and real minified JNI.
val verifyAdbCoreArtifact = tasks.register("verifyAdbCoreArtifact") {
    group = "verification"
    val library = configurations.detachedConfiguration(
        dependencies.create("dev.n2k02:adb-core:0.1.0-exp-9caa17b8470c@aar"))
    library.isTransitive = false
    inputs.files(library)
    doLast {
        val digest = MessageDigest.getInstance("SHA-256").digest(library.singleFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(digest == "278275a8e5525a84398c7fbde8a5e169d9b14776c8625bd67725bb6d37c137c1") { "Shared adb-core package checksum mismatch: $digest" }
        println("Verified pinned adb-core AAR sha256=$digest")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyAdbCoreArtifact)
}

// Independently read back the reviewed staged/signed/R8 tested Rust metadata publication.
val verifyExperimentalUpdaterArtifact = tasks.register("verifyExperimentalUpdaterArtifact") {
    group = "verification"
    description = "Require the reviewed immutable updater AAR and exact NetworkCore dependency edge"
    doLast {
        val updaterVersion = "0.1.0-exp-11a68d0c2f74"
        val networkCoreVersion = "0.1.0-exp-0da0bf8b156e"
        val artifact = configurations.detachedConfiguration(
            dependencies.create("dev.n2k02:updater:$updaterVersion@aar")
        ).apply { isTransitive = false }.singleFile
        val digest = MessageDigest.getInstance("SHA-256").digest(artifact.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(digest == "163ef0ec28efa79f458cea2901d2da613fb25ce2d61aad7d2fc956963621f698") {
            "Shared updater experimental AAR checksum mismatch"
        }
        ZipFile(artifact).use { aar ->
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
                check(aar.getEntry("jni/$abi/libn2k02_updater_metadata.so") != null) { "Updater AAR missing $abi" }
        }
        for (name in listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")) {
            val graph = configurations.getByName(name).incoming.resolutionResult
            val updater = graph.allComponents.mapNotNull { it.moduleVersion }
                .filter { it.group == "dev.n2k02" && it.name == "updater" }.map { it.version }.toSet()
            check(updater == setOf(updaterVersion)) { "$name selected unexpected shared updater $updater" }
            if (name.endsWith("RuntimeClasspath")) {
                val edges = graph.allDependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                    .filter { it.from.moduleVersion?.group == "dev.n2k02" && it.from.moduleVersion?.name == "updater" }
                    .filter { it.requested is org.gradle.api.artifacts.component.ModuleComponentSelector }
                    .map { it.requested as org.gradle.api.artifacts.component.ModuleComponentSelector }
                    .filter { it.group == "dev.n2k02" && it.module == "networkcore" }.map { it.version }.toSet()
                check(edges == setOf(networkCoreVersion)) { "$name updater requested unexpected NetworkCore $edges" }
            }
        }
        println("Verified exact experimental updater AAR and transitive NetworkCore dependency edge")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyExperimentalUpdaterArtifact)
}

// Verify the reviewed core runtime package before allowing updater code to ship.
val verifyNetworkCoreArtifact = tasks.register("verifyNetworkCoreArtifact") {
    group = "verification"
    doLast {
        val artifact = configurations.detachedConfiguration(
            dependencies.create("dev.n2k02:networkcore:0.1.0-exp-0da0bf8b156e@aar")
        ).apply { isTransitive = false }.singleFile
        val digest = MessageDigest.getInstance("SHA-256").digest(artifact.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(digest == "274d5549e4918b3be87618b368bcd51a68c9b189e5e4a87ead7b5eaf1c52bcb7") { "NetworkCore AAR checksum mismatch" }
        ZipFile(artifact).use { aar ->
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
                check(aar.getEntry("jni/$abi/libn2k02_network_jni.so") != null) { "NetworkCore AAR missing $abi" }
        }
        println("Verified exact NetworkCore AAR")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyNetworkCoreArtifact)
}

// Read back the independently verified experimental dashboard AAR before either APK.
val verifyDashboardThemeArtifact = tasks.register("verifyDashboardThemeArtifact") {
    group = "verification"
    doLast {
        val artifact = configurations.detachedConfiguration(
            dependencies.create("dev.n2k02:theme:$themeVersion@aar")
        ).apply { isTransitive = false }.singleFile
        val digest = MessageDigest.getInstance("SHA-256").digest(artifact.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(digest == "dcb9757972cdc9c35683446157456371b9269a3ceb307e1c4f830e2b3878b812") {
            "Shared dashboard Theme AAR checksum mismatch"
        }
        println("Verified exact dashboard Theme AAR, sha256=$digest")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyDashboardThemeArtifact)
}
