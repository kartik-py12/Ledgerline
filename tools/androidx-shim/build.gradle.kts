import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

// Plugins come from Maven Central through the buildscript classpath (no Gradle Plugin Portal needed).
buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0") }
}

// Sources under <module>/src are copied from AOSP by scripts/build-androidx-shim.sh.
// Layout mirrors AOSP: commonMain -> jvmMain -> desktopMain, compiled for one JVM target.
val coroutines = "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0"
val kmpModules = mapOf(
    "annotation" to listOf<String>(),
    "collection" to listOf(":annotation"),
    "lifecycle-common" to listOf(":annotation", coroutines),
    "lifecycle-runtime" to listOf(":annotation", ":lifecycle-common", ":arch-core-common", coroutines),
    "lifecycle-viewmodel" to listOf(":annotation", coroutines),
)

subprojects {
    tasks.withType<JavaCompile>().configureEach { options.release.set(11) }
    if (name == "arch-core-common") {
        apply(plugin = "java-library")
        extensions.configure<JavaPluginExtension> { sourceSets["main"].java.srcDir("src/main/java") }
        dependencies { "api"(project(":annotation")) }
        return@subprojects
    }
    apply(plugin = "org.jetbrains.kotlin.multiplatform")
    val deps = kmpModules.getValue(name)
    extensions.configure<KotlinMultiplatformExtension> {
        jvm("desktop") { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }
        compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
        sourceSets.configureEach {
            languageSettings.optIn("kotlin.RequiresOptIn")
            languageSettings.optIn("kotlin.contracts.ExperimentalContracts")
        }
        val commonMain = sourceSets.getByName("commonMain")
        val jvmMain = sourceSets.create("jvmMain") { dependsOn(commonMain) }
        // The build script moves AOSP's src/jvmMain/java to src/desktopMain/java, which KGP compiles
        // together with the Kotlin sources of the desktop target.
        sourceSets.getByName("desktopMain").dependsOn(jvmMain)
        commonMain.dependencies {
            deps.forEach { if (it.startsWith(":")) api(project(it)) else api(it) }
        }
        jvmMain.dependencies { api("org.jspecify:jspecify:1.0.0") }
    }
}
