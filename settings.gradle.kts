// Compose Multiplatform UI for native desktop targets JetBrains does not publish (linuxX64, mingwX64),
// plus Skiko for Windows native (mingwX64), published as com.isycat.compose.
rootProject.name = "compose-kmp"

pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven("https://repo.isycat.com") }
            filter { includeGroup("com.isycat.compose") }
        }
        exclusiveContent {
            forRepository { google() }
            filter { includeGroupByRegex("""androidx\..*""") }
        }
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

include(
    ":ui-util", ":ui-geometry", ":ui-unit", ":ui-graphics", ":ui-text", ":ui-skiko", ":ui-backhandler", ":ui",
    ":animation-core", ":foundation-layout", ":animation", ":foundation", ":skiko", ":starts",
)

// A module with no files of its own (all upstream Compose sources) has no directory in git: Gradle wants one to build in.
rootProject.children.forEach { it.projectDir.mkdirs() }
