plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("app.cash.sqldelight")
}

val androidEnabled = extra["ledgerlineAndroid"] as Boolean
if (androidEnabled) {
    extra["ledgerlineNamespace"] = "app.ledgerline.shared"
    apply(plugin = "com.android.library")
    apply(from = rootProject.file("gradle/android-kmp-target.gradle"))
}

kotlin {
    jvm("desktop")

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.datetime)
            implementation(libs.sqldelight.runtime)
            implementation(libs.sqldelight.coroutines)
            // Sharing server client (app.ledgerline.net). The app supplies the engine
            // (ktor-client-android on the phone, MockEngine in tests), so no engine here.
            api(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.sqldelight.sqlite.driver)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.ktor.client.mock)
        }
        if (androidEnabled) {
            getByName("androidMain").dependencies {
                implementation(libs.sqldelight.android.driver)
            }
        }
    }
}

sqldelight {
    databases {
        create("LedgerDb") {
            packageName.set("app.ledgerline.db")
            srcDirs.setFrom("src/commonMain/sqldelight")
        }
    }
}
