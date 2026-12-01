plugins {
    id("com.android.library")
}

android {
    namespace = "com.snowgemm.nexora.saf"
    compileSdk = 36

    defaultConfig {
        minSdk = 23
        consumerProguardFiles("consumer-rules.pro")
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
    implementation("androidx.activity:activity:1.12.4")
    testImplementation("junit:junit:4.13.2")
}
