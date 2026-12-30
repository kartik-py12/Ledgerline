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
        includeGroup("com.google.mlkit")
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

// AndroidX shim (see scripts/build-androidx-shim.sh and docs/BUILD.md). Compose Multiplatform's desktop
// jars depend on androidx annotation/collection/lifecycle/arch-core, which only Google Maven serves. When the
// Android switch is OFF we resolve those two groups from a committed local repo built from AOSP source,
// pinned to one version, so the desktop build needs nothing but Maven Central.
val shimRepo = file("tools/androidx-shim/repo")
val shimGroups = setOf("androidx.annotation", "androidx.collection", "androidx.arch.core", "androidx.lifecycle")
val shimVersion = "ledgerline-shim-1"
val useShim: Boolean = !androidEnabled && shimRepo.isDirectory

gradle.beforeProject {
    extensions.extraProperties.set("ledgerlineAndroid", androidEnabled)
    if (useShim) {
        configurations.configureEach {
            resolutionStrategy.eachDependency {
                if (requested.group in shimGroups) {
                    useVersion(shimVersion)
                    because("Google Maven unreachable: AndroidX shim built from AOSP source")
                }
            }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (androidEnabled) googleAndroidOnly()
        if (useShim) {
            exclusiveContent {
                forRepository { maven(shimRepo) { name = "androidxShim" } }
                filter { shimGroups.forEach { includeGroup(it) } }
            }
        }
        mavenCentral()
    }
}

include(":shared")
include(":ui")
include(":desktopPreview")
// Pure JVM: Ledgerline <-> Wristline hub client (always built; the Android app depends on it).
include(":hubclient")

// Local compile check for framework-only Android code (tools/android-check, docs/BUILD.md). Needs the
// android.jar from scripts/make-local-sdk.sh; never used when real Android modules are ON.
val localAndroidJar = providers.gradleProperty("ledgerline.localAndroidJar").orNull
    ?: file("build-local-sdk/platforms/android-37/android.jar").takeIf { it.isFile }?.absolutePath
if (!androidEnabled && localAndroidJar != null) {
    include(":androidCheck")
    project(":androidCheck").projectDir = file("tools/android-check")
    // Same idea for :androidApp's framework-only files and its pure-JVM unit tests (tools/app-check).
    include(":appCheck")
    project(":appCheck").projectDir = file("tools/app-check")
    gradle.beforeProject { extensions.extraProperties.set("ledgerline.localAndroidJar", localAndroidJar) }
}

if (androidEnabled) {
    include(":capture")
    include(":androidApp")
    include(":wear")
} else {
    logger.lifecycle("Ledgerline: Android modules OFF (no Android SDK found or -Pledgerline.android=false). Building JVM/desktop targets only.")
}

include(":wearPreview"); project(":wearPreview").projectDir = file("wear/preview") // watch logic tests + face previews on the JVM (wear/preview/build.gradle.kts)
