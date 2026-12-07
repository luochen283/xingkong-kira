plugins {
    id("mk.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.planetarium.sky.kernel.compat"
}

dependencies {
    implementation(project(":plugin-api"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
}
