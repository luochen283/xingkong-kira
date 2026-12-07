plugins {
    id("mk.android.library")
    id("mk.compose")
}

android {
    namespace = "dev.planetarium.sky.pluginapi"
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.squareup.okio)

    testImplementation(libs.junit4)
}
