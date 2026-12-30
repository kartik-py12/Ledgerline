// :hubclient — Ledgerline's connection to the Wristline hub on the owner's Mac.
// Pure Kotlin/JVM (OkHttp + coroutines + kotlinx.serialization), so it builds and tests everywhere and
// the Android app consumes it as a plain jar. It deliberately does NOT depend on :shared: a JVM module
// pulling :shared's desktop variant next to the app's Android variant would duplicate classes. The app
// maps its ledger to the replica DTOs here (app.ledgerline.hub.replica).
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

tasks.test {
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
