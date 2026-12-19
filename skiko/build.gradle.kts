// Skiko's Kotlin bindings for Windows native (mingwX64), linking against skiko-windows-x64.dll built by skia-windows/.
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

apply(plugin = "org.jetbrains.kotlin.multiplatform")
apply(plugin = "maven-publish")

group = "com.isycat.compose"
val skikoRevision = providers.gradleProperty("skikoRevision").orElse("1").get()
version = providers.gradleProperty("skikoPublishVersion").orElse("${libs.versions.skiko.get()}-$skikoRevision").get()

val skiaWindows: String? = providers.gradleProperty("ditto.skia.windows").orNull
val skikoSources = rootProject.tasks.named<DefaultTask>("skikoSources")
val sources = rootProject.layout.buildDirectory.dir("skiko-sources")

fun upstream(set: String) = files(sources.map { it.dir("skiko/src/$set/kotlin") }).builtBy(skikoSources)

configure<KotlinMultiplatformExtension> {
    mingwX64 {
        if (skiaWindows != null) {
            compilations.getByName("main").compileTaskProvider.configure {
                val library = file("$skiaWindows/skiko-windows-x64.lib")
                inputs.file(library)
                compilerOptions.freeCompilerArgs.addAll("-include-binary", library.path)
            }
        }
    }
    sourceSets {
        val nativeJsMain = create("nativeJsMain") { dependsOn(getByName("commonMain")); kotlin.srcDir(upstream("nativeJsMain")) }
        val nativeMain = create("skikoNativeMain") {
            dependsOn(nativeJsMain)
            kotlin.srcDir(upstream("nativeMain"))
            kotlin.exclude("**/skiko/Resources.native.kt")
        }
        getByName("mingwX64Main").dependsOn(nativeMain)
        getByName("commonMain") {
            kotlin.srcDir(upstream("commonMain"))
            dependencies { implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0") }
        }
        configureEach {
            languageSettings {
                optIn("kotlin.native.SymbolNameIsInternal")
                optIn("kotlinx.cinterop.ExperimentalForeignApi")
                optIn("org.jetbrains.skiko.InternalSkikoApi")
            }
        }
    }
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach { dependsOn(skikoSources) }
tasks.matching { it.name.startsWith("compile") && it.name.endsWith("KotlinMetadata") }.configureEach { enabled = false }

val runtimeZip = tasks.register<Zip>("skiaWindowsRuntime") {
    description = "Packs Skia's Windows DLL, ICU's data, and third-party notices for mingwX64 consumers."
    val directory = skiaWindows ?: return@register
    from(file("$directory/skiko-windows-x64.dll"), file("$directory/icudtl.dat"), rootProject.file("THIRD-PARTY-NOTICES.txt"))
    archiveClassifier.set("runtime")
    destinationDirectory.set(layout.buildDirectory.dir("skia-windows-runtime"))
}

configure<PublishingExtension> {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("compose-kmp (skiko-mingwx64)")
            description.set("Skiko Kotlin/Native bindings and Windows x64 runtime for mingwX64")
            url.set("https://github.com/isycat/compose-kmp")
            licenses {
                license {
                    name.set("Apache-2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0")
                }
            }
            developers {
                developer {
                    id.set("isycat")
                    name.set("isycat")
                }
            }
            scm {
                url.set("https://github.com/isycat/compose-kmp")
                connection.set("scm:git:https://github.com/isycat/compose-kmp.git")
                developerConnection.set("scm:git:ssh://git@github.com/isycat/compose-kmp.git")
            }
        }
    }
    if (skiaWindows != null) {
        publications.withType<MavenPublication>().matching { it.name == "mingwX64" }.configureEach {
            artifact(runtimeZip) { classifier = "runtime" }
        }
    }
    repositories.maven {
        name = "isycat"
        url = uri("https://repo.isycat.com")
        credentials(HttpHeaderCredentials::class) {
            name = "Authorization"
            value = "Bearer " + System.getenv("ISYCAT_REPO_MASTER_TOKEN").orEmpty()
        }
        authentication { create<HttpHeaderAuthentication>("header") }
    }
}
