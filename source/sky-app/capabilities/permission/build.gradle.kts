plugins {
    id("mk.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.planetarium.sky.capabilities.permission"
}

dependencies {
    implementation(project(":plugin-api"))
    implementation(project(":capabilities:security"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
