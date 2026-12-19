plugins {
    `kotlin-dsl`
}

repositories {
    maven("https://maven-central.storage-download.googleapis.com/maven2/")
    gradlePluginPortal()
    mavenCentral()
}

val kotlinVersion = Regex("""(?m)^kotlin\s*=\s*"([^"]+)"""")
    .find(file("../gradle/libs.versions.toml").readText())
    ?.groupValues?.get(1)
    ?: error("gradle/libs.versions.toml names no kotlin version")

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
    implementation("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$kotlinVersion")
}
