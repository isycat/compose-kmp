apply(plugin = "org.jetbrains.kotlin.multiplatform")
apply(plugin = "org.jetbrains.kotlin.plugin.compose")
configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
    mingwX64 { binaries.executable(listOf(org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE)) { baseName = "starts" } }
    sourceSets.getByName("mingwX64Main").dependencies {
        implementation(project(":ui"))
        implementation("org.jetbrains.compose.runtime:runtime:1.13.0")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    }
}
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        for (m in listOf("ui-util","ui-geometry","ui-unit","ui-graphics","ui-text","ui-skiko","ui-backhandler","ui")) substitute(module("org.jetbrains.compose.ui:$m")).using(project(":$m"))
        substitute(module("com.isycat.compose:skiko-mingwx64")).using(module("com.isycat.compose:skiko-mingwx64:0.156.1-2"))
    }
}
