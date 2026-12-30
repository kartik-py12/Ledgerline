// Standalone build (NOT part of the Ledgerline build). Compiles the JVM/desktop flavour of the few
// AndroidX libraries that Compose Multiplatform 1.6.x desktop depends on, from AOSP source, so the
// desktop Compose graph resolves with Maven Central only. Driven by scripts/build-androidx-shim.sh;
// see docs/BUILD.md "AndroidX shim".
pluginManagement { repositories { mavenCentral() } }
dependencyResolutionManagement { repositories { mavenCentral() } }
rootProject.name = "androidx-shim"
include(":annotation", ":collection", ":arch-core-common", ":lifecycle-common", ":lifecycle-runtime", ":lifecycle-viewmodel")
