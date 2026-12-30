plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
}

val androidEnabled = extra["ledgerlineAndroid"] as Boolean
if (androidEnabled) {
    extra["ledgerlineNamespace"] = "app.ledgerline.ui"
    extra["ledgerlineAndroidResDir"] = file("fonts/res")
    apply(plugin = "com.android.library")
    apply(from = rootProject.file("gradle/android-kmp-target.gradle"))
}

// The fonts live once in fonts/res/font: Android packs them as font resources (R.font.*), desktop
// reads them from the classpath (font/*.ttf). :ui deliberately does NOT apply the Compose Multiplatform
// Gradle plugin: its 1.6.11 resources wiring predates AGP 9 and breaks the Android build either way
// (KGP resource publication needs the removed processJavaResources task; the single-module path adds a
// Provider to the Android SourceSet API, which AGP 9 rejects). Fonts were the only resources.

// compose.desktop.currentOs without the Compose plugin: the Skiko-backed desktop runtime for this machine.
val desktopTarget: String = run {
    val os = System.getProperty("os.name").lowercase()
    val arch = if (System.getProperty("os.arch").lowercase().let { it == "aarch64" || it == "arm64" }) "arm64" else "x64"
    when {
        os.contains("mac") -> "macos-$arch"
        os.contains("win") -> "windows-x64"
        else -> "linux-$arch"
    }
}

kotlin {
    jvm("desktop")

    sourceSets {
        commonMain.dependencies {
            api(projects.shared)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui.tooling.preview)
            implementation(libs.androidx.lifecycle.runtime.compose.jb)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
        }
        getByName("desktopMain").resources.srcDir("fonts/res")
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test.junit4)
            implementation("org.jetbrains.compose.desktop:desktop-jvm-$desktopTarget:${libs.versions.compose.multiplatform.get()}")
        }
    }
}

