plugins {
    id("mk.android.library")
    id("mk.compose")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.planetarium.sky.kernel"
}

// Pure microkernel module: zero compile/runtime coupling to concrete storage, media,
// scheduler, notification, permission, network, or default-assets implementations.
dependencies {
    api(project(":plugin-api"))
    api(project(":kernel:compat"))
    implementation(project(":capabilities:security"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.google.tink.android)
    testImplementation(project(":capabilities:storage"))
}
