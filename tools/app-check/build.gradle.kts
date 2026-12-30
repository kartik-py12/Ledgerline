// :appCheck — local compile check AND unit tests for :androidApp where AGP and Google Maven are
// unreachable (docs/BUILD.md "Android without Google Maven"). Included only when the Android switch
// is OFF and scripts/make-local-sdk.sh has produced android.jar, like :androidCheck.
//
// It compiles androidApp/src/main/kotlin with plain kotlin-jvm against android.jar, :shared (desktop
// variant), :ui (desktop variant: the app implements its LedgerRepository and Platform), :hubclient and :androidCheck (the capture classes), skipping files that import androidx.*
// or com.google.* (Activity, Play services, Credential Manager, WorkManager, SQLCipher's
// androidx.sqlite glue). androidApp/src/test/kotlin is pure JVM and runs here as well as on CI
// (testDebugUnitTest). `./gradlew :appCheck:skippedFiles` lists what only CI compiles.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

val androidJar: String = extra["ledgerline.localAndroidJar"] as String
val appSrc = rootProject.layout.projectDirectory.dir("androidApp/src/main/kotlin").asFile
val appTest = rootProject.layout.projectDirectory.dir("androidApp/src/test/kotlin").asFile

fun usesGoogleMavenOnly(text: String): Boolean =
    // androidx.compose.* is checked against Compose Multiplatform's desktop jars (same packages and API).
    Regex("""^import\s+(androidx\.(?!compose\.)|com\.google\.|net\.zetetic\.|app\.cash\.sqldelight\.driver\.android)""", RegexOption.MULTILINE).containsMatchIn(text)

// Computed at configuration time: a filter lambda calling a script function breaks the configuration cache.
// Transitive, across capture/ too: a file that uses a skipped class is skipped as well.
val skippedPaths: Set<String> = run {
    val captureDir = rootProject.layout.projectDirectory.dir("capture/src/main/kotlin").asFile
    val all = listOf(captureDir, appSrc).filter { it.isDirectory }.flatMap { d -> d.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
    val text = all.associateWith { it.readText() }
    val skipped = all.filter { usesGoogleMavenOnly(text.getValue(it)) }.toMutableSet()
    while (true) {
        val names = skipped.map { it.nameWithoutExtension }
        val more = all.filter { it !in skipped && names.any { n -> Regex("^import\\s+[\\w.]+\\.$n\\b", RegexOption.MULTILINE).containsMatchIn(text.getValue(it)) } }
        if (more.isEmpty()) break
        skipped += more
    }
    skipped.filter { it.startsWith(appSrc) }.map { it.absolutePath }.toSet()
}

sourceSets {
    main {
        kotlin {
            srcDir(appSrc)
            val skip = skippedPaths // a local, so the filter captures no script object
            exclude { element -> element.file.absolutePath in skip }
        }
    }
    test {
        kotlin { srcDir(appTest) }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        optIn.add("kotlin.RequiresOptIn")
    }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    compileOnly(files(androidJar))
    implementation(projects.shared)
    implementation(projects.ui)
    implementation(projects.hubclient)
    implementation(project(":androidCheck"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.datetime)
    compileOnly(libs.ktor.client.android)
    // The desktop (JVM) flavour of the same Compose Multiplatform version the app uses.
    val cmp = libs.versions.compose.multiplatform.get()
    listOf("runtime:runtime", "foundation:foundation", "material3:material3", "ui:ui").forEach { m ->
        compileOnly("org.jetbrains.compose.$m-desktop:$cmp")
        testCompileOnly("org.jetbrains.compose.$m-desktop:$cmp") // the compose compiler checks for the runtime
    }
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
}

tasks.register("skippedFiles") {
    group = "verification"
    description = "Lists androidApp sources that :appCheck cannot compile (they import androidx/Google libraries)."
    val paths = skippedPaths.sorted()
    doLast {
        if (paths.isEmpty()) println("appCheck: every androidApp source file is compile-checked.")
        paths.forEach { println("appCheck: CI only (Google Maven deps, directly or through another skipped file) $it") }
    }
}
