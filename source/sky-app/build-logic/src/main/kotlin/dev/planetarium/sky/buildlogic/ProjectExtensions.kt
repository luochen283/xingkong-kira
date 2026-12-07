package dev.planetarium.sky.buildlogic

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun Project.configureCommonAndroid(commonExtension: CommonExtension) {
    val compileSdkVer = libs.findVersion("compileSdk").get().requiredVersion.toInt()
    val compileSdkMinorVer = libs.findVersion("compileSdkMinor").get().requiredVersion.toInt()
    val minSdkVer = libs.findVersion("minSdk").get().requiredVersion.toInt()

    commonExtension.compileSdk = compileSdkVer
    commonExtension.compileSdkMinor = compileSdkMinorVer
    commonExtension.defaultConfig.minSdk = minSdkVer

    commonExtension.compileOptions.apply {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    commonExtension.lint.apply {
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
    }

    tasks.withType(KotlinCompile::class.java).configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    tasks.withType(Test::class.java).configureEach {
        maxHeapSize = "192m"
        maxParallelForks = 1
        jvmArgs("-XX:MaxMetaspaceSize=160m", "-XX:+UseSerialGC")
    }
}
