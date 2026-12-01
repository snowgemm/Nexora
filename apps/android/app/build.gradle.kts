import java.util.zip.ZipFile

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
    }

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
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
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

        fun scanJar(jarFile: File, owner: String, matches: MutableList<String>) {
            if (!jarFile.isFile) return
            ZipFile(jarFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    if (entry.name in targetClasses || entry.name.startsWith(targetPrefix)) {
                        matches += "\${owner} -> \${entry.name}"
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
            val artifacts = configuration.incoming.artifacts.artifacts

            artifacts.forEach { artifact ->
                val file = artifact.file
                val owner = artifact.id.componentIdentifier.displayName
                when (file.extension.lowercase()) {
                    "jar" -> scanJar(file, owner, matches)
                    "aar" -> {
                        ZipFile(file).use { aar ->
                            val entries = aar.entries()
                            var nestedIndex = 0
                            while (entries.hasMoreElements()) {
                                val entry = entries.nextElement()
                                val isLibraryJar = entry.name == "classes.jar" ||
                                    (entry.name.startsWith("libs/") && entry.name.endsWith(".jar"))
                                if (!entry.isDirectory && isLibraryJar) {
                                    val nestedJar = temporaryDir.resolve(
                                        "runtime-\${configurationName}-\${nestedIndex++}.jar"
                                    )
                                    aar.getInputStream(entry).use { input ->
                                        nestedJar.outputStream().use(input::copyTo)
                                    }
                                    scanJar(nestedJar, "\${owner}!/\${entry.name}", matches)
                                }
                            }
                        }
                    }
                }
            }

            logger.lifecycle("Coroutine-agent bytecode audit: \${configurationName}")
            if (matches.isEmpty()) {
                logger.lifecycle("No coroutine debug-agent classes found in resolved runtime JAR/AAR archives.")
            } else {
                matches.distinct().sorted().forEach { logger.lifecycle("FOUND \${it}") }
            }
            artifacts.filter {
                it.id.componentIdentifier.displayName.contains("coroutines", ignoreCase = true)
            }.forEach {
                logger.lifecycle("COROUTINE DEPENDENCY \${it.id.componentIdentifier.displayName}")
            }
        }
    }
}
