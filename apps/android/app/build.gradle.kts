import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val nexoraBuildNumber = project.findProperty("nexoraBuildNumber")
    ?.toString()
    ?.takeIf(String::isNotBlank) ?: "local"

val releaseKeystorePath = System.getenv("NEXORA_KEYSTORE_PATH")?.takeIf(String::isNotBlank)
val releaseStorePassword = System.getenv("NEXORA_KEYSTORE_PASSWORD")?.takeIf(String::isNotBlank)
val releaseKeyAlias = System.getenv("NEXORA_KEY_ALIAS")?.takeIf(String::isNotBlank)
val releaseKeyPassword = System.getenv("NEXORA_KEY_PASSWORD")?.takeIf(String::isNotBlank)
val releaseSigningEnabled = listOf(
    releaseKeystorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).all { it != null } && releaseKeystorePath?.let { file(it).isFile } == true

android {
    namespace = "com.snowgemm.nexora"
    compileSdk = 36

    flavorDimensions += "distribution"

    productFlavors {
        create("nightly") {
            dimension = "distribution"
            versionNameSuffix = "-nightly.$nexoraBuildNumber"
        }

        create("stable") {
            dimension = "distribution"
        }
    }

    signingConfigs {
        if (releaseSigningEnabled) {
            create("release") {
                storeFile = file(requireNotNull(releaseKeystorePath))
                storePassword = requireNotNull(releaseStorePassword)
                keyAlias = requireNotNull(releaseKeyAlias)
                keyPassword = requireNotNull(releaseKeyPassword)
                storeType = System.getenv("NEXORA_KEYSTORE_TYPE")
                    ?.takeIf(String::isNotBlank) ?: "JKS"
            }
        }
    }

    defaultConfig {
        applicationId = "com.snowgemm.nexora"
        minSdk = 23
        targetSdk = 36
        versionCode = project.findProperty("nexoraVersionCode")?.toString()?.toIntOrNull() ?: 1
        versionName = project.findProperty("nexoraVersionName")?.toString() ?: "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
        prefab = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    ndkVersion = "28.2.13676358"

    packaging {
        resources {
            // Kotlin documents this debugger-only resource as unnecessary at Android runtime.
            excludes += "DebugProbesKt.bin"
        }
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
        }

        getByName("release") {
            // AGP 9.3+ enables R8 code/resource optimization and optimized default rules.
            optimization {
                enable = true
            }
            proguardFiles("proguard-rules.pro")

            if (releaseSigningEnabled) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = false
    }
}

dependencies {
    implementation(project(":saf"))

    val composeBom = platform("androidx.compose:compose-bom:2026.06.00")
    implementation(composeBom)

    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.core:core:1.17.0")
    implementation("androidx.games:games-activity:4.4.2")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("junit:junit:4.13.2")
    // The provider host process (com.*.debug.test) loads ONLY the test APK, so its
    // Kotlin classes need kotlin-stdlib packaged in the test APK itself — relying on
    // the app APK's copy is not enough there (NoClassDefFoundError: Intrinsics).
    androidTestImplementation(kotlin("stdlib"))
}



tasks.register("inspectReleaseCoroutineAgentOrigins") {
    doLast {
        val targetPrefix = "kotlinx/coroutines/debug/"
        val targetClasses = setOf(
            "kotlinx/coroutines/debug/AgentPremain.class",
            "kotlinx/coroutines/debug/internal/AgentInstallationType.class",
            "kotlinx/coroutines/debug/internal/DebugProbesImpl.class",
            "net/bytebuddy/agent/ByteBuddyAgent.class",
            "com/sun/jna/Native.class"
        )

        fun scanJarStream(
            input: java.io.InputStream,
            owner: String,
            matches: MutableList<String>
        ) {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory &&
                        (entry.name in targetClasses || entry.name.startsWith(targetPrefix))
                    ) {
                        matches += owner + " -> " + entry.name
                    }
                }
            }
        }

        listOf(
            "nightlyReleaseRuntimeClasspath",
            "stableReleaseRuntimeClasspath"
        ).forEach { configurationName ->
            val configuration = configurations.getByName(configurationName)
            val matches = mutableListOf<String>()
            // Ignore project modules here: the SAF project has no external artifact coordinate
            // and can make Gradle's variant resolver ambiguous for flavored runtime classpaths.
            val artifacts = configuration.incoming.artifactView {
                componentFilter {
                    it is org.gradle.api.artifacts.component.ModuleComponentIdentifier
                }
            }.artifacts.artifacts

            artifacts.forEach { artifact ->
                val file = artifact.file
                val owner = artifact.id.componentIdentifier.displayName
                when (file.extension.lowercase()) {
                    "jar" -> file.inputStream().use { scanJarStream(it, owner, matches) }
                    "aar" -> {
                        ZipFile(file).use { aar ->
                            val entries = aar.entries()
                            while (entries.hasMoreElements()) {
                                val entry = entries.nextElement()
                                val isLibraryJar = entry.name == "classes.jar" ||
                                    (entry.name.startsWith("libs/") && entry.name.endsWith(".jar"))
                                if (!entry.isDirectory && isLibraryJar) {
                                    aar.getInputStream(entry).use { nested ->
                                        scanJarStream(
                                            nested,
                                            owner + "!/" + entry.name,
                                            matches
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            logger.lifecycle("Coroutine-agent bytecode audit: " + configurationName)
            if (matches.isEmpty()) {
                logger.lifecycle("No coroutine debug-agent classes found in resolved runtime JAR/AAR archives.")
            } else {
                matches.distinct().sorted().forEach { logger.lifecycle("FOUND " + it) }
            }
            artifacts.filter {
                it.id.componentIdentifier.displayName.contains("coroutines", ignoreCase = true)
            }.forEach {
                logger.lifecycle(
                    "COROUTINE DEPENDENCY " + it.id.componentIdentifier.displayName
                )
            }
        }
    }
}
