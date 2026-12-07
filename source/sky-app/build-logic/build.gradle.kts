plugins {
    `kotlin-dsl`
}

group = "dev.planetarium.sky.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.android.gradleApi)
    implementation(libs.android.sdkCommon)
    implementation(libs.kotlinpoet)
    compileOnly(libs.kotlin.gradlePlugin)
    compileOnly(libs.compose.gradlePlugin)

    testImplementation(libs.junit4)
    testImplementation(gradleTestKit())
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "192m"
    jvmArgs("-XX:+UseSerialGC", "-XX:MaxMetaspaceSize=160m")
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "mk.android.application"
            implementationClass = "dev.planetarium.sky.buildlogic.AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "mk.android.library"
            implementationClass = "dev.planetarium.sky.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("compose") {
            id = "mk.compose"
            implementationClass = "dev.planetarium.sky.buildlogic.ComposeConventionPlugin"
        }
        register("kernelPlugin") {
            id = "mk.plugin"
            implementationClass = "dev.planetarium.sky.buildlogic.KernelPluginConventionPlugin"
        }
        register("defaultAssets") {
            id = "mk.default-assets"
            implementationClass = "dev.planetarium.sky.buildlogic.DefaultAssetsConventionPlugin"
        }
    }
}
