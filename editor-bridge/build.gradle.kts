plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.clementpoiret.ltandroid.bridge"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        minSdk = 33
    }
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    api(project(":policy-engine"))
    api(project(":session-core"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
