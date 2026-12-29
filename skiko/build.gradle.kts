// Skiko's Kotlin bindings for the native desktops, from upstream's sources with the files of src/ in the place of its own:
// Windows (mingwX64) links against skiko-windows-x64.dll built by skia-windows/; Linux and macOS carry the Skia
// archives of JetBrains' own library of the same version, unchanged.
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

apply(plugin = "org.jetbrains.kotlin.multiplatform")
apply(plugin = "maven-publish")

group = "com.isycat.compose"
val skikoRevision = providers.gradleProperty("skikoRevision").orElse("6").get()
version = providers.gradleProperty("skikoPublishVersion").orElse("${libs.versions.skiko.get()}-$skikoRevision").get()

val skiaWindows: String? = providers.gradleProperty("ditto.skia.windows").orNull
val skikoSources = rootProject.tasks.named<DefaultTask>("skikoSources")
val sources = rootProject.layout.buildDirectory.dir("skiko-sources")

fun upstream(set: String) = files(sources.map { it.dir("skiko/src/$set/kotlin") }).builtBy(skikoSources)

/** One file of JetBrains' library for [target], of skiko's version: [artifact] is its classifier and type. */
fun published(target: String, name: String, artifact: String): Configuration {
    val files = configurations.create("${target}Published$name") {
        isCanBeConsumed = false
        isTransitive = false
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named("kotlin-api"))
    }
    dependencies.add(files.name, "org.jetbrains.skiko:skiko-${target.lowercase()}:${libs.versions.skiko.get()}$artifact")
    return files
}

/**
 * Archives of JetBrains' Linux library that are left out, as every object in them is in another one it carries too, byte
 * for byte: libicu.a's in libskunicode_icu.a, libharfbuzz.a's in libskshaper.a and libskia.a. With them the library is
 * 35 MB, more than repo.isycat.com takes in one file (413 above 32 MB).
 */
val carriedTwice = mapOf("linuxX64" to listOf("libicu.a", "libharfbuzz.a"))

/** JetBrains' library for [target], unpacked: a directory of the Skia archives it carries, but [carriedTwice]'s. */
fun skiaArchives(target: String): TaskProvider<Sync> {
    val published = published(target, "Skiko", "@klib")
    return tasks.register<Sync>("${target}SkiaArchives") {
        description = "Unpacks the Skia archives of JetBrains' skiko for $target."
        val leftOut = carriedTwice[target].orEmpty()
        // Gradle does not run the task again for a changed exclude alone, as it looks at the whole klib.
        inputs.property("leftOut", leftOut)
        from(published.elements.map { it.map { klib -> zipTree(klib) } }) {
            include("default/targets/*/included/*.a")
            exclude(leftOut.map { "**/$it" })
            eachFile { path = name }
        }
        includeEmptyDirs = false
        into(layout.buildDirectory.dir("skia-archives/$target"))
    }
}

/** `Version.kt` of JetBrains' library for [target], which their build writes and their repository does not hold. */
fun publishedVersion(target: String): TaskProvider<Sync> {
    val published = published(target, "SkikoSources", ":sources@jar")
    return tasks.register<Sync>("${target}SkikoVersion") {
        description = "Takes skiko's Version.kt from JetBrains' sources for $target."
        from(published.elements.map { it.map { jar -> zipTree(jar) } }) {
            include("**/org/jetbrains/skiko/Version.kt")
            eachFile { path = name }
        }
        includeEmptyDirs = false
        into(layout.buildDirectory.dir("skiko-version/$target"))
    }
}

composekmp.LinuxLibraries.apply(project)

configure<KotlinMultiplatformExtension> {
    for (target in listOf(linuxX64(), macosArm64())) target.compilations.getByName("main") {
        val archives = skiaArchives(target.name)
        compileTaskProvider.configure {
            inputs.files(archives)
            // The name JetBrains' library has: libraries built against that one ask for theirs by it.
            compilerOptions.moduleName.set("org.jetbrains.skiko:skiko")
            compilerOptions.freeCompilerArgs.addAll(archives.map { task ->
                task.destinationDir.listFiles().orEmpty().sorted().flatMap { listOf("-include-binary", it.path) }
            })
        }
        defaultSourceSet.kotlin.srcDir(publishedVersion(target.name))
    }
    // JetBrains' cinterop library names the frameworks Skia needs; a program takes it from JetBrains, beside this library.
    val frameworks = published("macosArm64", "SkikoCinterop", ":cinterop-skiko@klib")
    macosArm64 { compilations.configureEach { compileDependencyFiles += frameworks } }
    composekmp.LinuxLibraries.carry(project, linuxX64(), listOf("libfontconfig.so.1"))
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
        // A file under src/ takes the place of upstream's of the same path.
        val own = file("src/nativeJsMain/kotlin")
        nativeJsMain.kotlin.exclude { !it.isDirectory && !it.file.startsWith(own) && own.resolve(it.path).isFile }
        val nativeMain = create("skikoNativeMain") {
            dependsOn(nativeJsMain)
            kotlin.srcDir(upstream("nativeMain"))
            kotlin.exclude("**/skiko/Resources.native.kt", "**/impl/Library.native.kt")
        }
        getByName("mingwX64Main").dependsOn(nativeMain)
        val posixMain = create("posixMain") {
            dependsOn(nativeMain)
            kotlin.srcDir(upstream("nativeMain"))
            kotlin.include("**/skiko/Resources.native.kt")
        }
        getByName("linuxX64Main") { dependsOn(posixMain); kotlin.srcDir(upstream("linuxMain")) }
        getByName("macosArm64Main") { dependsOn(posixMain); kotlin.srcDir(upstream("darwinMain")); kotlin.srcDir(upstream("macosMain")) }
        getByName("commonTest").dependencies { implementation(kotlin("test")) }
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

// The pictures its tests hold against kept ones are the same on every processor (BaselineTest).
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach { environment("SKIKO_CPU", "baseline") }

val runtimeZip = tasks.register<Zip>("skiaWindowsRuntime") {
    description = "Packs Skia's Windows DLL, ICU's data, and third-party notices for mingwX64 consumers."
    val directory = skiaWindows ?: return@register
    from(file("$directory/skiko-windows-x64.dll"), file("$directory/icudtl.dat"), rootProject.file("THIRD-PARTY-NOTICES.txt"))
    archiveClassifier.set("runtime")
    destinationDirectory.set(layout.buildDirectory.dir("skia-windows-runtime"))
}

// macOS takes JetBrains' skiko by the plain name, as JetBrains' own Compose for it does. Ours is skiko-macosarm64.
composekmp.PlainModules.apply(project, "org.jetbrains.skiko:skiko:${libs.versions.skiko.get()}", mapOf("org.jetbrains.skiko:skiko" to ":skiko"), own = setOf("linux_x64", "mingw_x64"))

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
