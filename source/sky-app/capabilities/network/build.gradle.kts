plugins {
    id("mk.android.library")
}

android {
    namespace = "dev.planetarium.sky.capabilities.network"
}

dependencies {
    implementation(project(":plugin-api"))
}
