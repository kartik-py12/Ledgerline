// Phone app (Galaxy S23). Only configured when the Android switch is ON (see settings.gradle.kts).
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/**
 * Build-time switches. Never committed: pass them as Gradle properties or environment variables.
 * Empty (the default) turns the feature off in the app:
 *   ledgerline.sharingBaseUrl / LEDGERLINE_SHARING_BASE_URL          https URL of the sharing server
 *   ledgerline.googleServerClientId / LEDGERLINE_GOOGLE_SERVER_CLIENT_ID   OAuth *web* client id: Google
 *       sign-in for sharing (ID token audience) and the switch for Gmail read-only capture
 */
fun switch(prop: String, env: String): String =
    providers.gradleProperty(prop).orElse(providers.environmentVariable(env)).orElse("").get().trim()

val sharingBaseUrl = switch("ledgerline.sharingBaseUrl", "LEDGERLINE_SHARING_BASE_URL")
val googleServerClientId = switch("ledgerline.googleServerClientId", "LEDGERLINE_GOOGLE_SERVER_CLIENT_ID")
fun quoted(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "app.ledgerline.android"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "app.ledgerline"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "SHARING_BASE_URL", quoted(sharingBaseUrl))
        buildConfigField("String", "GOOGLE_SERVER_CLIENT_ID", quoted(googleServerClientId))
    }

    // Shared debug key (keystore/README.md): phone and watch must be signed alike for the Data Layer.
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("keystore/ledgerline-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("debug") }
        getByName("release") {
            isMinifyEnabled = false
            // No release signing here on purpose: the owner adds a private key outside git.
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/INDEX.LIST",
                "/META-INF/io.netty.versions.properties",
                "/META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(projects.ui)
    implementation(projects.shared)
    implementation(projects.capture)
    implementation(projects.hubclient)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.serialization.json)

    // Encrypted ledger: SQLDelight's Android driver over SQLCipher.
    implementation(libs.sqldelight.android.driver)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)

    // Sharing server client engine, hub WebSocket.
    implementation(libs.ktor.client.android)
    implementation(libs.okhttp)

    // Watch Data Layer, Gmail read-only authorisation, Google sign-in for sharing.
    implementation(libs.play.services.wearable)
    implementation(libs.play.services.auth)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
}
