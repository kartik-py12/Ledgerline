// Root build. Every Gradle plugin goes on THIS buildscript classpath so that the Kotlin and
// Android plugins share one classloader, and so that AGP can be left off entirely when the
// Android switch is OFF (see settings.gradle.kts and docs/BUILD.md). Modules therefore apply
// plugins by id without a version.
buildscript {
    val androidEnabled = extra["ledgerlineAndroid"] as Boolean
    repositories {
        if (androidEnabled) {
            google {
                mavenContent {
                    includeGroupAndSubgroups("androidx")
                    includeGroupAndSubgroups("com.android")
                    includeGroupAndSubgroups("com.google.android")
                    includeGroupAndSubgroups("com.google.testing.platform")
                }
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
    dependencies {
        classpath(libs.gradleplugin.kotlin)
        classpath(libs.gradleplugin.kotlin.serialization)
        classpath(libs.gradleplugin.compose.compiler)
        classpath(libs.gradleplugin.compose.multiplatform)
        classpath(libs.gradleplugin.sqldelight)
        if (androidEnabled) classpath(libs.gradleplugin.android)
    }
}

val androidEnabled = extra["ledgerlineAndroid"] as Boolean

tasks.register("ledgerlineInfo") {
    group = "help"
    description = "Prints which Ledgerline modules and targets this build configures."
    val enabled = androidEnabled
    doLast {
        println("Android modules: ${if (enabled) "ON" else "OFF (JVM/desktop only)"}")
    }
}
