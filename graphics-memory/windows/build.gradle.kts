plugins { id("org.jetbrains.kotlin.multiplatform") version "2.4.21"; id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" }
kotlin {
    mingwX64 { binaries.executable { } }
    sourceSets.commonMain.dependencies { implementation("com.isycat.compose:foundation:" + providers.gradleProperty("composeRevision").getOrElse("1.13.0-20")) }
}
