plugins {
    id("mk.android.library")
}

android {
    namespace = "dev.planetarium.sky.capabilities.notify"
}

dependencies {
    implementation(project(":plugin-api"))
    implementation(project(":default-assets"))
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
