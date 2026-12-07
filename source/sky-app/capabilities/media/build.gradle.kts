plugins {
    id("mk.android.library")
    id("mk.compose")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.planetarium.sky.capabilities.media"
}

dependencies {
    api(project(":plugin-api"))
    implementation(project(":default-assets"))
    implementation(project(":capabilities:security"))
    implementation(project(":capabilities:storage"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.google.tink.android)

    implementation(libs.coil3.core)
    implementation(libs.coil3.compose)
    implementation(libs.coil3.svg)
    implementation(libs.coil3.gif)
    implementation(libs.lottie.compose)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.squareup.okio)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
