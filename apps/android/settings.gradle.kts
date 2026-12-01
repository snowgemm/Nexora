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
        maven {
            name = "MavenCentralRepo1ShizukuFallback"
            url = uri("https://repo1.maven.org/maven2")
            content {
                includeGroup("dev.rikka.shizuku")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "NexoraAndroid"
include(":saf", ":app")
