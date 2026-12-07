plugins {
    id("mk.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.planetarium.sky.capabilities.security"
}

dependencies {
    implementation(project(":plugin-api"))

    api(libs.google.tink.android)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
