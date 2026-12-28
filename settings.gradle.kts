rootProject.name = "ledgerline"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

// Google Maven only serves Android/Google artifacts. Content filters keep Gradle from asking it
// for anything else, so builds where Google Maven is unreachable still resolve the JVM graph.
fun RepositoryHandler.googleAndroidOnly() = google {
    mavenContent {
        includeGroupAndSubgroups("androidx")
        includeGroupAndSubgroups("com.android")
        includeGroupAndSubgroups("com.google.android")
        includeGroupAndSubgroups("com.google.testing.platform")
        includeGroup("com.google.firebase")
    }
}

pluginManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google.android")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

/*
 * Android on/off switch (see docs/BUILD.md).
 *
 *  -Pledgerline.android=true|false   wins if given (also via gradle.properties or ORG_GRADLE_PROJECT_ledgerline.android)
 *  otherwise Android is ON when an SDK is found (ANDROID_HOME / ANDROID_SDK_ROOT / local.properties sdk.dir)
 *
 * When OFF: :androidApp, :capture and :wear are not included, :shared and :ui build only their
 * desktop (JVM) target, and AGP is never put on the classpath, so the build needs Maven Central only.
 */
val androidProperty: String? = providers.gradleProperty("ledgerline.android").orNull
val sdkFromEnv: String? = providers.environmentVariable("ANDROID_HOME").orNull
    ?: providers.environmentVariable("ANDROID_SDK_ROOT").orNull
val localProps = file("local.properties")
val sdkFromLocalProps: Boolean = localProps.isFile && localProps.readLines().any { it.trim().startsWith("sdk.dir=") }
val androidEnabled: Boolean = androidProperty?.trim()?.toBooleanStrictOrNull()
    ?: ((sdkFromEnv != null && file(sdkFromEnv).isDirectory) || sdkFromLocalProps)

gradle.beforeProject {
    extensions.extraProperties.set("ledgerlineAndroid", androidEnabled)
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (androidEnabled) googleAndroidOnly()
        mavenCentral()
    }
}

include(":shared")
include(":ui")
include(":desktopPreview")

if (androidEnabled) {
    include(":capture")
    include(":androidApp")
    include(":wear")
} else {
    logger.lifecycle("Ledgerline: Android modules OFF (no Android SDK found or -Pledgerline.android=false). Building JVM/desktop targets only.")
}
