plugins {
    id("mk.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.planetarium.sky.capabilities.storage"
}

dependencies {
    api(project(":plugin-api"))
    implementation(project(":capabilities:security"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.google.tink.android)
    implementation(libs.sqlcipher.android)
    api(libs.androidx.sqlite)
    implementation(libs.androidx.sqlite.ktx)
    api(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.datastore.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
