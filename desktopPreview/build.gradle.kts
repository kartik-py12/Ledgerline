plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    application
}

dependencies {
    implementation(projects.ui)
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.runtime)
    implementation(libs.compose.ui)
}

application {
    mainClass.set("app.ledgerline.preview.RenderScreensKt")
    applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true")
}

val screenshotsDir = rootProject.layout.projectDirectory.dir("docs/screenshots")

// ./gradlew :desktopPreview:renderScreens  -> docs/screenshots/<id>.png (headless, no display needed)
tasks.register<JavaExec>("renderScreens") {
    group = "ledgerline"
    description = "Renders every PreviewCatalog screen to docs/screenshots/*.png headlessly."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.ledgerline.preview.RenderScreensKt")
    jvmArgs("-Djava.awt.headless=true", "-Xmx1g")
    args(screenshotsDir.asFile.absolutePath)
    outputs.dir(screenshotsDir)
    outputs.upToDateWhen { false }
}

tasks.named<JavaExec>("run") {
    args(screenshotsDir.asFile.absolutePath)
}
