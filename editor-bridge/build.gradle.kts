plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "io.github.clementpoiret.ltandroid.bridge"
    compileSdk = 35

    defaultConfig {
        minSdk = 33
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":policy-engine"))
    api(project(":session-core"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
