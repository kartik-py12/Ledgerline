plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

val androidEnabled = extra["ledgerlineAndroid"] as Boolean
if (androidEnabled) {
    extra["ledgerlineNamespace"] = "app.ledgerline.ui"
    extra["ledgerlineAndroidResources"] = true
    apply(plugin = "com.android.kotlin.multiplatform.library")
    apply(from = rootProject.file("gradle/android-kmp-library.gradle"))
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
            implementation(libs.compose.components.resources)
            implementation(libs.compose.ui.tooling.preview)
            implementation(libs.androidx.lifecycle.runtime.compose.jb)
            implementation(libs.androidx.lifecycle.viewmodel.compose.jb)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test.junit4)
            implementation(compose.desktop.currentOs)
        }
    }
}

compose.resources {
    packageOfResClass = "app.ledgerline.ui.generated.resources"
    publicResClass = true
}
