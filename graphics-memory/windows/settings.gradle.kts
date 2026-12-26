rootProject.name = "hostwindows"
pluginManagement { repositories { maven("https://maven-central.storage-download.googleapis.com/maven2/"); gradlePluginPortal() } }
dependencyResolutionManagement { repositories {
    if (providers.gradleProperty("local").isPresent) mavenLocal { content { includeGroup("com.isycat.compose") } }
    maven("https://repo.isycat.com") { content { includeGroup("com.isycat.compose") } }
    google(); maven("https://maven-central.storage-download.googleapis.com/maven2/"); mavenCentral() } }
