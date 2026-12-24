import org.gradle.api.artifacts.CacheableRule
import org.gradle.api.artifacts.ComponentMetadataContext
import org.gradle.api.artifacts.ComponentMetadataRule
import org.gradle.api.attributes.Attribute
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import javax.inject.Inject

// Upstream Compose sources at the configured release, fetched once via sparse git checkout.
val composeVersion = libs.versions.compose.get()
/** Default revision suffix for immutable releases of this Compose version. */
val revision = providers.gradleProperty("composeRevision").orElse("10").get()
val publishVersion = providers.gradleProperty("publishVersion").orElse("$composeVersion-$revision").get()
val composeRelease = "v$composeVersion"
val sources = layout.buildDirectory.dir("compose-sources")

/**
 * Fetches only [paths] from an upstream git release tag via `git clone --sparse` + `sparse-checkout set`.
 */
abstract class GitSources @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:Input abstract val repository: Property<String>
    @get:Input abstract val release: Property<String>
    @get:Input abstract val paths: ListProperty<String>
    @get:OutputDirectory abstract val target: DirectoryProperty

    @TaskAction
    fun fetch() {
        val directory = target.get().asFile
        directory.deleteRecursively()
        exec.exec {
            commandLine(
                "git", "-c", "advice.detachedHead=false", "clone", "--config", "core.longpaths=true", "-q", "--depth", "1",
                "--branch", release.get(), "--filter=blob:none", "--sparse", repository.get(), directory.path,
            )
        }
        exec.exec { commandLine(listOf("git", "-C", directory.path, "sparse-checkout", "set") + paths.get()) }
    }
}

val composeSources by tasks.registering(GitSources::class) {
    description = "Fetches Compose's sources at $composeRelease."
    repository = "https://github.com/JetBrains/compose-multiplatform-core.git"
    release = composeRelease
    paths = provider { modules.values.map { "${it.upstream}/src" } }
    target = sources
}

tasks.register<GitSources>("skikoSources") {
    description = "Fetches Skiko's Kotlin sources."
    repository = "https://github.com/JetBrains/skiko.git"
    release = "v${libs.versions.skiko.get()}"
    paths = listOf("common", "nativeJs", "native", "linux", "darwin", "macos").map { "skiko/src/${it}Main/kotlin" }
    target = layout.buildDirectory.dir("skiko-sources")
}

class Module(
    val upstream: String,
    val api: List<String> = emptyList(),
    val implementation: List<String> = emptyList(),
    val optIns: List<String> = emptyList(),
    val sharedFromMacos: List<String> = emptyList(),
    val replaced: Map<String, List<String>> = emptyMap(),
)

val collection = "androidx.collection:collection:1.6.0"
val annotation = "androidx.annotation:annotation:1.9.1"
val runtime = "org.jetbrains.compose.runtime:runtime:$composeVersion"
val saveable = "org.jetbrains.compose.runtime:runtime-saveable:$composeVersion"
val collectionInternal = "org.jetbrains.compose.collection-internal:collection:1.10.0"
val annotationInternal = "org.jetbrains.compose.annotation-internal:annotation:1.10.0"
val atomicfu = "org.jetbrains.kotlinx:atomicfu:0.28.0"
val coroutines = "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0"
val skiko = "org.jetbrains.skiko:skiko:${libs.versions.skiko.get()}"

val modules = mapOf(
    "ui-util" to Module("compose/ui/ui-util", implementation = listOf(collection, runtime, atomicfu)),
    "ui-geometry" to Module("compose/ui/ui-geometry", api = listOf(annotation), implementation = listOf(runtime, ":ui-util")),
    "ui-unit" to Module(
        "compose/ui/ui-unit", api = listOf(annotation, ":ui-geometry"),
        implementation = listOf(collection, runtime, ":ui-util", annotationInternal, collectionInternal, atomicfu),
    ),
    "ui-graphics" to Module(
        "compose/ui/ui-graphics", api = listOf(annotation, ":ui-unit", skiko),
        implementation = listOf(collection, runtime, ":ui-util", collectionInternal, atomicfu),
    ),
    "ui-text" to Module(
        "compose/ui/ui-text", api = listOf(":ui-graphics", ":ui-unit"),
        implementation = listOf(collection, runtime, saveable, ":ui-util", collectionInternal, atomicfu, coroutines),
        optIns = listOf("androidx.compose.ui.text.ExperimentalTextApi"),
        replaced = mapOf("commonMain" to listOf("androidx/compose/ui/text/platform/Dispatcher.kt")),
    ),
    "ui-skiko" to Module(
        "compose/ui/ui-skiko", api = listOf(":ui-graphics", ":ui-text", skiko),
        implementation = listOf(runtime, ":ui-util", atomicfu),
    ),
    "ui-backhandler" to Module(
        "compose/ui/ui-backhandler", api = listOf(runtime, ":ui-util"),
        implementation = listOf("androidx.navigationevent:navigationevent-compose:1.1.0"),
    ),
    "ui" to Module(
        "compose/ui/ui",
        api = listOf(
            saveable, ":ui-geometry", ":ui-graphics", ":ui-text", ":ui-unit", ":ui-util", ":ui-skiko", skiko,
            "androidx.compose.runtime:runtime-retain:$composeVersion", "androidx.savedstate:savedstate-compose:1.4.0",
            "androidx.lifecycle:lifecycle-runtime-compose:2.11.0",
        ),
        implementation = listOf(
            annotation, collection, runtime, ":ui-backhandler", annotationInternal, collectionInternal, atomicfu, coroutines,
            "androidx.lifecycle:lifecycle-viewmodel:2.11.0",
            "androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0",
            "androidx.lifecycle:lifecycle-viewmodel-savedstate:2.11.0",
            "androidx.navigationevent:navigationevent-compose:1.1.0",
        ),
        optIns = listOf("androidx.compose.ui.ExperimentalComposeUiApi", "androidx.compose.ui.InternalComposeUiApi"),
        replaced = mapOf("nonJvmMain" to listOf("androidx/compose/ui/Actuals.nonJvm.kt")),
        sharedFromMacos = listOf("Key.macos.kt"),
    ),
    "animation-core" to Module(
        "compose/animation/animation-core", api = listOf(coroutines),
        implementation = listOf(collection, runtime, ":ui", ":ui-graphics", ":ui-unit", ":ui-util", collectionInternal, atomicfu),
    ),
    "foundation-layout" to Module(
        "compose/foundation/foundation-layout", api = listOf(":ui"),
        implementation = listOf(collection, runtime, ":ui-unit", ":ui-util", ":animation-core"),
    ),
    "animation" to Module(
        "compose/animation/animation", api = listOf(":animation-core", ":foundation-layout", runtime, ":ui-geometry"),
        implementation = listOf(collection, ":ui", ":ui-graphics", ":ui-util"),
    ),
    "foundation" to Module(
        "compose/foundation/foundation", api = listOf(":animation", runtime, ":ui", collection),
        implementation = listOf(":foundation-layout", ":ui-text", ":ui-util", ":ui-skiko", atomicfu, skiko, "androidx.graphics:graphics-shapes:1.1.0"),
        optIns = listOf("androidx.compose.foundation.ExperimentalFoundationApi"),
        sharedFromMacos = listOf(
            "Clickable", "Overscroll", "RequestFocusOnClick", "LazyList", "CoreTextField", "TextFieldPointerModifier",
            "TouchMode", "TextFieldCoreModifier", "TextFieldKeyEventHandler", "TextFieldMagnifierNode", "SelectionController",
            "DefaultTextSelectionColors", "SelectionGestures", "SelectionHandles", "Scrollable", "TextFieldScroll", "ContextMenu", "SelectionManager",
            "TextFieldSelectionManager", "BasicTextField",
        ).map { "$it.macos.kt" },
    ),
)

fun coordinates(dependency: String): String {
    val name = dependency.removePrefix(":").takeIf { it != dependency } ?: return dependency
    return "${jetbrainsModule(name)}:$composeVersion"
}

fun jetbrainsModule(name: String): String =
    "org.jetbrains.compose.${modules.getValue(name).upstream.split('/')[1]}:$name"

// Snapshots always overwrite in-place on repo.isycat.com; immutable releases skip if already uploaded.
subprojects {
    tasks.withType<PublishToMavenRepository>().configureEach {
        onlyIf("snapshot or version is not on repo.isycat.com yet") {
            if (publication.version.endsWith("-SNAPSHOT")) return@onlyIf true
            val listed = runCatching {
                uri("https://repo.isycat.com/com/isycat/compose/${publication.artifactId}/maven-metadata.xml").toURL().readText()
            }.getOrDefault("")
            "<version>${publication.version}</version>" !in listed
        }
    }
}

subprojects {
    composekmp.LinuxLibraries.apply(this)
    val module = modules[name] ?: return@subprojects
    configurations.configureEach {
        resolutionStrategy.dependencySubstitution {
            for (other in modules.keys) substitute(module(jetbrainsModule(other))).using(project(":$other"))
            for (target in listOf("linuxx64", "mingwx64")) substitute(module("com.isycat.compose:skiko-$target")).using(project(":skiko"))
        }
    }
    dependencies.components.withModule("org.jetbrains.skiko:skiko", SkikoForWindows::class.java)
    dependencies.components.withModule("org.jetbrains.skiko:skiko-linuxx64", SkikoForLinux::class.java)
    apply(plugin = "org.jetbrains.kotlin.multiplatform")
    apply(plugin = "org.jetbrains.kotlin.plugin.compose")
    apply(plugin = "maven-publish")
    configure<PublishingExtension> {
        publications.withType<MavenPublication>().configureEach {
            pom {
                name.set("compose-kmp (${project.name})")
                description.set("Compose Multiplatform UI native desktop targets (linuxX64, mingwX64)")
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
    group = "com.isycat.compose"
    version = publishVersion
    val upstream = rootProject.tasks.named("composeSources").map { sources.get().dir("${module.upstream}/src") }
    val sharedFromMacos = tasks.register<Sync>("sharedFromMacos") {
        dependsOn(composeSources)
        from(upstream.map { it.dir("macosMain/kotlin") }) { include { it.isDirectory || it.name in module.sharedFromMacos } }
        includeEmptyDirs = false
        into(layout.buildDirectory.dir("shared-from-macos"))
    }
    configure<KotlinMultiplatformExtension> {
        for ((target, system) in listOf(linuxX64() to "linux", mingwX64() to "mingw")) target.apply {
            val defs = project.file("src/nativeInterop/cinterop/$system").listFiles { f -> f.extension == "def" }.orEmpty()
            compilations.getByName("main").cinterops { for (def in defs) create(def.nameWithoutExtension) { definitionFile.set(def) } }
            val manifest = project.file("src/${system}Main/klib.manifest")
            if (manifest.exists()) {
                compilations.getByName("main").compileTaskProvider.configure {
                    inputs.file(manifest)
                    compilerOptions.freeCompilerArgs.addAll("-manifest", manifest.path)
                }
            }
        }
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
        applyHierarchyTemplate {
            common {
                group("nonAndroid") {
                    group("skiko") {
                        group("nonAndroidExcludingWeb") {
                            group("skikoExcludingWeb") {
                                group("nonJvm") {
                                    group("native") {
                                        group("desktopNative") {
                                            group("linux") { withLinuxX64() }
                                            group("mingw") { withMingwX64() }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        sourceSets.configureEach {
            val set = name
            if (set.endsWith("Main") && set !in setOf("desktopNativeMain", "linuxMain", "linuxX64Main", "mingwMain", "mingwX64Main")) {
                kotlin.srcDir(upstream.map { it.dir("$set/kotlin") })
            }
            if (set == "desktopNativeMain" && module.sharedFromMacos.isNotEmpty()) kotlin.srcDir(sharedFromMacos)
            if (set == "nonAndroidMain") kotlin.srcDir(upstream.map { it.dir("jbMain/kotlin") })
            module.replaced[set]?.let { files -> kotlin.exclude { it.path in files } }
            languageSettings {
                optIn("kotlin.RequiresOptIn")
                optIn("kotlinx.cinterop.ExperimentalForeignApi")
                optIn("kotlin.experimental.ExperimentalNativeApi")
                module.optIns.forEach(::optIn)
            }
        }
        sourceSets.getByName("commonMain").dependencies {
            for (dependency in module.api) api(coordinates(dependency))
            for (dependency in module.implementation) implementation(coordinates(dependency))
        }
        sourceSets.getByName("commonTest").dependencies { implementation(kotlin("test")) }
        compilerOptions {
            freeCompilerArgs.addAll("-Xexpect-actual-classes", "-Xcontext-parameters")
            languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
            apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
        }
    }
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach { dependsOn(composeSources) }
    tasks.matching { it.name.startsWith("compile") && it.name.endsWith("KotlinMetadata") }.configureEach { enabled = false }
}

@CacheableRule
abstract class SkikoForWindows : ComponentMetadataRule {
    override fun execute(context: ComponentMetadataContext) {
        val version = context.details.id.version
        context.details.addVariant("mingwX64ApiElements-published") {
            attributes {
                attribute(Attribute.of("org.gradle.category", String::class.java), "library")
                attribute(Attribute.of("org.gradle.jvm.environment", String::class.java), "non-jvm")
                attribute(Attribute.of("org.gradle.usage", String::class.java), "kotlin-api")
                attribute(Attribute.of("org.jetbrains.kotlin.platform.type", String::class.java), "native")
                attribute(Attribute.of("org.jetbrains.kotlin.native.target", String::class.java), "mingw_x64")
            }
            withDependencies { add("com.isycat.compose:skiko-mingwx64:$version") }
        }
    }
}

/** Our build of skiko in the place of the library JetBrains publishes for Linux. */
@CacheableRule
abstract class SkikoForLinux : ComponentMetadataRule {
    override fun execute(context: ComponentMetadataContext) {
        val version = context.details.id.version
        context.details.withVariant("linuxX64ApiElements-published") {
            // Gradle keeps a variant's files where a rule removes them and adds none: the pom, which no compiler reads, is one.
            withFiles { removeAllFiles(); addFile("skiko-linuxx64-$version.pom") }
            withDependencies { add("com.isycat.compose:skiko-linuxx64:$version") }
        }
    }
}
