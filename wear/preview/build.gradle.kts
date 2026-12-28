// :wearPreview — desktop (JVM) companion of :wear. It compiles the watch's platform-free code straight
// from wear/src/main (packages app.ledgerline.wear.logic and app.ledgerline.wear.face) so that:
//   1. the watch logic's unit tests (wear/src/test) run here on the JVM without the Android SDK, and
//   2. the real watch faces render to PNG for the guide: ./gradlew :wearPreview:renderWatchScreens
//      -> docs/screenshots/watch/*-preview.png (round 450x450, density 2).
// Anything Wear-only (Compose for Wear OS, Tiles, Data Layer) stays in :wear and is built by CI.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val wearSrc = rootProject.layout.projectDirectory.dir("wear/src")
val wearPkg = wearSrc.dir("main/kotlin/app/ledgerline/wear")

sourceSets {
    main {
        kotlin {
            srcDir(wearPkg.dir("logic"))
            srcDir(wearPkg.dir("face"))
        }
    }
    test {
        kotlin { srcDir(wearSrc.dir("test/kotlin")) }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(projects.shared)
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test { useJUnit() }

val watchShots = rootProject.layout.projectDirectory.dir("docs/screenshots/watch")
val fontDir = wearSrc.dir("main/res/font")

tasks.register<JavaExec>("renderWatchScreens") {
    group = "ledgerline"
    description = "Renders the watch faces (round 450x450) to docs/screenshots/watch/*-preview.png headlessly."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.ledgerline.wear.preview.RenderWatchKt")
    jvmArgs("-Djava.awt.headless=true", "-Xmx1g")
    args(watchShots.asFile.absolutePath, fontDir.asFile.absolutePath)
    outputs.dir(watchShots)
    outputs.upToDateWhen { false }
}
