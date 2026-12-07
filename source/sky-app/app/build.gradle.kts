plugins {
    id("mk.android.application")
    id("mk.compose")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.planetarium.sky"

    defaultConfig {
        applicationId = "dev.planetarium.sky"
        // Production version is deliberately newer than the last documented v0.7.2 (code 12).
        versionCode = 13
        versionName = "0.8.0"
    }

    // Explicit opt-in: keep the M1 test install separate from the user's existing app/data.
    buildTypes.getByName("debug") {
        if (providers.gradleProperty("m1TestApk").orNull == "true") {
            // Optional second isolated install: no collision with the existing test package
            // if its temporary signing key is no longer available.
            applicationIdSuffix = if (providers.gradleProperty("contrastTestApk").orNull == "true") ".contrast.m1test" else ".m1test"
            versionNameSuffix = if (providers.gradleProperty("contrastTestApk").orNull == "true") "-contrast-test" else "-m2-test"
        }
    }
    if (providers.gradleProperty("m1TestApk").orNull == "true") {
        sourceSets.getByName("debug").manifest.srcFile(
            if (providers.gradleProperty("contrastTestApk").orNull == "true") "src/contrastDebug/AndroidManifest.xml"
            else "src/m1Debug/AndroidManifest.xml"
        )
    }
}

// Explicit opt-in distribution guard; it builds the release APK first, then checks
// its identity, debug flags, known test fixtures, and expected signing state.
tasks.register<Exec>("verifyReleaseDistribution") {
    group = "verification"
    description = "Builds and verifies the release APK; set -PreleaseSignedCheck=true for a signed artifact."
    dependsOn("assembleRelease")
    val signed = providers.gradleProperty("releaseSignedCheck").orNull == "true"
    val testMode = providers.gradleProperty("m1TestApk").orNull == "true" ||
        providers.gradleProperty("contrastTestApk").orNull == "true"
    doFirst {
        check(!testMode) { "Do not combine release distribution verification with test APK properties." }
        val apkName = if (signed) "app-release.apk" else "app-release-unsigned.apk"
        val apk = layout.buildDirectory.file("outputs/apk/release/$apkName").get().asFile
        val command = mutableListOf("python3", rootProject.file("scripts/verify-release-apk.py").absolutePath, apk.absolutePath)
        if (signed) command.add("--expect-signed")
        commandLine(command)
    }
}

dependencies {
    implementation(project(":kernel"))
    implementation(project(":kernel:compat"))
    implementation(project(":plugin-api"))
    implementation(project(":plugin-loader"))

    // Host composition root wires concrete capability providers into `PluginCapabilityProvider`
    implementation(project(":capabilities:security"))
    implementation(project(":capabilities:storage"))
    implementation(project(":capabilities:permission"))
    implementation(project(":capabilities:media"))
    implementation(project(":capabilities:scheduler"))
    implementation(project(":capabilities:notify"))

    if (providers.gradleProperty("m1TestApk").orNull == "true") {
        // Only compile the ordinary debug installer; it is never invoked in this isolated test APK.
        // Excluding LeakCanary runtime reduces dex memory. Ordinary debug remains unchanged.
        debugCompileOnly(libs.leakcanary.android)
    } else {
        debugImplementation(libs.leakcanary.android)
    }

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3.window.size)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
