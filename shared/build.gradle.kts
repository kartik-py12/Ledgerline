plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("app.cash.sqldelight")
}

val androidEnabled = extra["ledgerlineAndroid"] as Boolean
if (androidEnabled) {
    extra["ledgerlineNamespace"] = "app.ledgerline.shared"
    apply(plugin = "com.android.kotlin.multiplatform.library")
    apply(from = rootProject.file("gradle/android-kmp-library.gradle"))
}

kotlin {
    jvm("desktop")

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.datetime)
            implementation(libs.sqldelight.runtime)
            implementation(libs.sqldelight.coroutines)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.sqldelight.sqlite.driver)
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
