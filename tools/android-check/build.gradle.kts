// :androidCheck — local compile check for framework-only Android code, used where AGP and Google
// Maven are unreachable (docs/BUILD.md "Android without Google Maven"). Included by settings.gradle.kts
// only when the Android switch is OFF and scripts/make-local-sdk.sh has produced android.jar.
//
// It compiles :capture's Kotlin sources with plain kotlin-jvm against that android.jar and :shared.
// Files that import androidx.* or com.google.* (WorkManager, core-ktx, Play services) cannot be checked
// here and are skipped; run `./gradlew :androidCheck:skippedFiles` to list them. CI is the real check.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val androidJar: String = extra["ledgerline.localAndroidJar"] as String
val checkedDirs = listOf("capture/src/main/kotlin", "capture/src/main/java")
    .map { rootProject.layout.projectDirectory.dir(it).asFile }

// An object (not a script-level function) so task actions stay configuration-cache friendly.
object GoogleOnlyImports {
    private val pattern = Regex("""^import\s+(androidx\.|com\.google\.)""", RegexOption.MULTILINE)
    fun foundIn(file: java.io.File): Boolean = pattern.containsMatchIn(file.readText())
}

sourceSets {
    main {
        kotlin {
            checkedDirs.forEach { srcDir(it) }
            exclude { element -> !element.isDirectory && GoogleOnlyImports.foundIn(element.file) }
        }
    }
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
}

tasks.register("skippedFiles") {
    group = "verification"
    description = "Lists capture/ sources that :androidCheck cannot compile (they import androidx/Google libraries)."
    val dirs = checkedDirs
    doLast {
        val skipped = dirs.filter { it.isDirectory }.flatMap { d ->
            d.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                .filter { GoogleOnlyImports.foundIn(it) }.toList()
        }
        if (skipped.isEmpty()) println("androidCheck: every capture/ source file is compile-checked.")
        else skipped.forEach { println("androidCheck: skipped (Google Maven only deps) ${it.path}") }
    }
}
