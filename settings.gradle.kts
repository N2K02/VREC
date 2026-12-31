pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
        // sherpa-onnx publishes its Android library as a plain file. app/build.gradle.kts checks it.
        ivy {
            name = "SherpaOnnx"
            url = uri("https://huggingface.co/csukuangfj2/sherpa-onnx-libs/resolve/main/android/aar")
            patternLayout { artifact("[revision]/[module]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeGroup("com.k2fsa.sherpa.onnx") }
        }
        run {
            val token = providers.environmentVariable("N2K02_PACKAGES_TOKEN").orNull
            require(!token.isNullOrBlank()) { "N2K02_PACKAGES_TOKEN is required" }
            listOf("n2k02theme" to "theme", "n2k02updater" to "updater",
                "n2k02AdbCoreLibrary" to "adb-core", "n2k02NetworkCore" to "networkcore").forEach { (repo, artifact) ->
                maven {
                    name = "N2K02_" + artifact
                    url = uri("https://maven.pkg.github.com/N2K02/$repo")
                    credentials {
                        username = "N2K02"
                        password = token
                    }
                    content { includeModule("dev.n2k02", artifact) }
                }
            }
        }
    }
}

rootProject.name = "VREC"
include(":app")
