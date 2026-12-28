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

// ./gradlew :desktopPreview:renderScreens  -> docs/screenshots/phone/<id>.png + contact-sheet.png (headless)
tasks.register<JavaExec>("renderScreens") {
    group = "ledgerline"
    description = "Renders every PreviewCatalog screen to docs/screenshots/*.png headlessly."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.ledgerline.preview.RenderScreensKt")
    jvmArgs("-Djava.awt.headless=true", "-Xmx1g")
    // -Ponly=today,timeline renders just the ids with those prefixes (and skips the contact sheet).
    val only = (project.findProperty("only") as String?)?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
    args(listOf(screenshotsDir.asFile.absolutePath) + only)
    outputs.dir(screenshotsDir)
    outputs.upToDateWhen { false }
}

tasks.named<JavaExec>("run") {
    args(screenshotsDir.asFile.absolutePath)
}
