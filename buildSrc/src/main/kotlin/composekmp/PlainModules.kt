package composekmp

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.publish.tasks.GenerateModuleMetadata
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Jar
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import java.io.File

/**
 * The module a build names, `com.isycat.compose:ui`, which tells Gradle where each target's library is.
 *
 * Kotlin's plugin writes it with this build's own targets. To those this adds every target JetBrains publishes of the same
 * module, each with no files and a dependency on JetBrains', so a build for Linux and the browser takes Linux's library
 * from here and the browser's from Maven Central. What code shared by several targets compiles against is JetBrains' own,
 * carried here as they compiled it, with this build's targets named as ones it serves.
 */
object PlainModules {
    /** The configuration JetBrains' own module is read with, where nothing may stand in for it. */
    const val UPSTREAM = "upstreamModule"
    private const val TARGET = "org.jetbrains.kotlin.native.target"
    private const val CATEGORY = "org.gradle.category"
    private const val USAGE = "org.gradle.usage"
    private const val METADATA = "metadataApiElements"
    private const val MANIFEST = "META-INF/MANIFEST.MF"
    private const val STRUCTURE = "META-INF/kotlin-project-structure-metadata.json"

    /** The source sets only Apple's targets share. A target of this build has all others that macOS has. */
    private val APPLE = setOf("appleMain", "darwinMain", "macosMain")

    /**
     * Adds the targets of JetBrains' module [upstream] (`group:name:version`), but those in [own] (`linux_x64`), to
     * [project]'s. [ours] gives this build's project for each module of JetBrains' that it stands in for, and
     * [desktop] the source set whose API JetBrains' module lacks, for code that all of [own] share (`desktopNativeMain`).
     */
    fun apply(project: Project, upstream: String, ours: Map<String, String>, own: Set<String>, desktop: String? = null) {
        val (group, name, version) = upstream.split(':')
        fun published(configuration: String, notation: String): Configuration {
            project.dependencies.add(project.configurations.create(configuration) { isCanBeConsumed = false; isTransitive = false }.name, notation)
            return project.configurations.getByName(configuration)
        }
        val module = published(UPSTREAM, "$group:$name:$version@module")
        // The source sets every system compiles are in the module's own jar, and those only a Mac does in each Apple target's.
        val common = published("${UPSTREAM}Common", "$group:$name:$version@jar")
        val apple = published("${UPSTREAM}Apple", "$group:$name-iosarm64:$version:metadata@jar")
        val names = { ours.mapValues { (_, path) -> project.project(path).let { listOf("${it.group}", it.name, "${it.version}") } } }

        val shared = project.tasks.register("sharedMetadata", Sync::class.java) {
            description = "Takes what shared code compiles against from JetBrains' $name."
            inputs.property("ours", project.provider { names().toString() })
            for (jar in listOf(common, apple)) from(jar.elements.map { files -> files.map { project.zipTree(it) } }) { exclude(MANIFEST) }
            includeEmptyDirs = false
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            into(project.layout.buildDirectory.dir("shared-metadata"))
            doLast { File(destinationDir, STRUCTURE).let { it.writeText(structure(it, own, names(), desktop)) } }
        }
        project.tasks.withType(Jar::class.java).matching { it.name == "allMetadataJar" }.configureEach {
            from(shared)
            // In place of what Kotlin's plugin puts there, of this build's targets alone.
            eachFile { if (path != MANIFEST && relativePath.segments[0] != desktop && !file.startsWith(shared.get().destinationDir)) exclude() }
        }
        // JetBrains' compiled source sets stand in for compiling them again, which Kotlin's plugin could not do here: with
        // native targets alone it takes commonMain for native code. This build's own is compiled against them.
        project.tasks.withType(KotlinNativeCompile::class.java).matching { it.name.startsWith("compile") && it.name.endsWith("KotlinMetadata") }.configureEach {
            val set = this.name.removePrefix("compile").removeSuffix("KotlinMetadata").replaceFirstChar(Char::lowercase)
            if (set == desktop) return@configureEach
            inputs.files(shared)
            val from = shared.map { File(it.destinationDir, set) }
            val to = outputFile
            onlyIf("JetBrains' module has it") { from.get().isDirectory }
            actions.clear()
            doLast {
                to.get().deleteRecursively()
                from.get().copyRecursively(to.get())
            }
        }
        project.tasks.withType(GenerateModuleMetadata::class.java).matching { it.name.contains("KotlinMultiplatform") }.configureEach {
            inputs.files(module)
            doLast { outputFile.get().asFile.let { it.writeText(module(it, module.singleFile, "$group:$name:$version", own, names())) } }
        }
    }

    /** The module file [ours] with the targets [theirs] has beside [own], and with the dependencies of its shared code. */
    @Suppress("UNCHECKED_CAST")
    private fun module(ours: File, theirs: File, upstream: String, own: Set<String>, names: Map<String, List<String>>): String {
        val (group, name, version) = upstream.split(':')
        val module = JsonSlurper().parse(ours) as MutableMap<String, Any?>
        val targets = objects(module, "variants").filter { it["available-at"] != null && target(it) in own }
        check(targets.map(::target).toSet() == own) { "$ours names only ${targets.map(::target)} of $own" }
        val shared = objects(module, "variants").single { it["name"] == METADATA } as MutableMap<String, Any?>
        val libraries = objects(JsonSlurper().parse(theirs) as Map<String, Any?>, "variants").filter { attributes(it)[CATEGORY] == "library" }
        val upstreamShared = libraries.single { it["name"] == METADATA }
        for (key in listOf("dependencies", "dependencyConstraints")) {
            shared[key] = objects(upstreamShared, key).map { dependency ->
                val our = names["${dependency["group"]}:${dependency["module"]}"] ?: return@map dependency
                dependency + mapOf("group" to our[0], "module" to our[1], "version" to mapOf("requires" to our[2]))
            }
        }
        // A target of JetBrains' names this build's modules too, each of which leads to JetBrains' in turn: Kotlin's plugin
        // lets shared code see a module only where every target it is shared by has that module among its own.
        val siblings = objects(shared, "dependencies").filter { listOf(it["group"], it["module"]) in names.values.map { our -> our.take(2) } }
        // Apple's targets have their shared source sets in this module's jar, so none names a file of them.
        val upstreams = libraries.filter { target(it) !in own && it !== upstreamShared && attributes(it)[USAGE] != "kotlin-metadata" }.map {
            mapOf(
                "name" to it["name"], "attributes" to attributes(it),
                "dependencies" to listOf(mapOf("group" to group, "module" to name, "version" to mapOf("requires" to version))) +
                    // JetBrains' skiko names a library for Android that is not on Maven Central, and Compose for Android uses none.
                    siblings.filter { sibling -> sibling["module"] != "skiko" || !"${it["name"]}".startsWith("android") },
            )
        }
        module["variants"] = listOf(shared) + targets + upstreams
        return JsonOutput.prettyPrint(JsonOutput.toJson(module))
    }

    /** JetBrains' [file] of which source sets each target has, with [own] targets added and this build's names for modules. */
    @Suppress("UNCHECKED_CAST")
    private fun structure(file: File, own: Set<String>, names: Map<String, List<String>>, desktop: String?): String {
        val json = JsonSlurper().parse(file) as Map<String, Any?>
        val structure = json["projectStructure"] as MutableMap<String, Any?>
        val variants = objects(structure, "variants")
        val macos = variants.single { it["name"] == "macosArm64ApiElements" }["sourceSet"] as List<String>
        val targets = own.map { it.replace(Regex("_(.)")) { part -> part.groupValues[1].uppercase() } + "ApiElements" }
        structure["variants"] = variants.filter { it["name"] !in targets } + targets.map { mapOf("name" to it, "sourceSet" to listOfNotNull(desktop) + (macos - APPLE)) }
        structure["sourceSets"] = objects(structure, "sourceSets").map { set ->
            val modules = (set["moduleDependency"] as List<String>).map { names[it]?.take(2)?.joinToString(":") ?: it }
            set - "hostSpecific" + ("moduleDependency" to modules)
        }.let { sets ->
            val native = sets.single { it["name"] == "nativeMain" }
            if (desktop == null) sets
            else sets + mapOf("name" to desktop, "dependsOn" to listOf("nativeMain"), "moduleDependency" to native["moduleDependency"], "binaryLayout" to "klib")
        }
        return JsonOutput.prettyPrint(JsonOutput.toJson(json))
    }

    @Suppress("UNCHECKED_CAST")
    private fun objects(of: Map<String, Any?>, key: String) = of[key] as List<Map<String, Any?>>? ?: emptyList()

    @Suppress("UNCHECKED_CAST")
    private fun attributes(variant: Map<String, Any?>) = variant["attributes"] as Map<String, Any?>

    private fun target(variant: Map<String, Any?>) = attributes(variant)[TARGET]
}
