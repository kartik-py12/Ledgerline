// :androidCheck — local compile check for framework-only Android code, used where AGP and Google
// Maven are unreachable (docs/BUILD.md "Android without Google Maven"). Included by settings.gradle.kts
// only when the Android switch is OFF and scripts/make-local-sdk.sh has produced android.jar.
//
// It compiles :capture's Kotlin sources (and runs capture/src/test) with plain kotlin-jvm against that android.jar and :shared.
// Files that import androidx.* or com.google.* (WorkManager, core-ktx, Play services) cannot be checked
// here and are skipped; run `./gradlew :androidCheck:skippedFiles` to list them. CI is the real check.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val androidJar: String = extra["ledgerline.localAndroidJar"] as String
val checkedDirs = listOf("capture/src/main/kotlin", "capture/src/main/java")
    .map { rootProject.layout.projectDirectory.dir(it).asFile }

fun usesGoogleMavenOnly(text: String): Boolean =
    Regex("""^import\s+(androidx\.|com\.google\.)""", RegexOption.MULTILINE).containsMatchIn(text)

// Computed at configuration time: a filter lambda calling a script function breaks the configuration cache.
// Transitive: a file that uses a skipped file's class (BootReceiver -> GmailSyncWorker) is skipped too.
val skippedPaths: Set<String> = run {
    val files = checkedDirs.filter { it.isDirectory }.flatMap { d -> d.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
    val text = files.associateWith { it.readText() }
    val skipped = files.filter { usesGoogleMavenOnly(text.getValue(it)) }.toMutableSet()
    while (true) {
        val names = skipped.map { it.nameWithoutExtension }
        val more = files.filter { it !in skipped && names.any { n -> Regex("^import\\s+[\\w.]+\\.$n\\b", RegexOption.MULTILINE).containsMatchIn(text.getValue(it)) } }
        if (more.isEmpty()) break
        skipped += more
    }
    skipped.map { it.absolutePath }.toSet()
}

sourceSets {
    main {
        kotlin {
            checkedDirs.forEach { srcDir(it) }
            val skip = skippedPaths // a local, so the filter captures no script object
            exclude { element -> element.file.absolutePath in skip }
        }
    }
    // capture/'s unit tests are pure JVM (fakes for the store, the sink and the Gmail API), so they
    // run here as well as on CI (testDebugUnitTest).
    test {
        kotlin { srcDir(rootProject.layout.projectDirectory.dir("capture/src/test/kotlin").asFile) }
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("capture.main", rootProject.layout.projectDirectory.dir("capture/src/main").asFile.absolutePath)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // capture/ may use the same opt-ins as the real Android module.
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
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.datetime)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
}

tasks.register("skippedFiles") {
    group = "verification"
    description = "Lists capture/ sources that :androidCheck cannot compile (they import androidx/Google libraries)."
    val paths = skippedPaths
    doLast {
        val skipped = paths.map { File(it) }
        if (skipped.isEmpty()) println("androidCheck: every capture/ source file is compile-checked.")
        else skipped.forEach { println("androidCheck: skipped (Google Maven only deps) ${it.path}") }
    }
}
