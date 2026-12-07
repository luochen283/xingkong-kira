plugins {
    id("mk.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.planetarium.sky.pluginloader"
}

dependencies {
    implementation(project(":plugin-api"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
}
