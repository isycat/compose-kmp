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

/** [to] in the place of [from] in a file of upstream's, where that stands [times] times: any other number ends the build, as after an update of Compose. */
class Change(val from: String, val to: String, val times: Int = 1)

class Module(
    val upstream: String,
    val api: List<String> = emptyList(),
    val implementation: List<String> = emptyList(),
    val optIns: List<String> = emptyList(),
    val sharedFromMacos: List<String> = emptyList(),
    val replaced: Map<String, List<String>> = emptyMap(),
    /** Upstream's files that are taken with changes, by source set: of each, by its path, what stands in it and what comes there. */
    val changed: Map<String, Map<String, List<Change>>> = emptyMap(),
    /** Whether src/desktopNativeMain has an API of its own (`Window`), and not only what upstream expects of a system. */
    val desktopApi: Boolean = false,
)

val collection = "androidx.collection:collection:1.6.0"
val annotation = "androidx.annotation:annotation:1.9.1"
val runtime = "org.jetbrains.compose.runtime:runtime:$composeVersion"
val saveable = "org.jetbrains.compose.runtime:runtime-saveable:$composeVersion"
val collectionInternal = "org.jetbrains.compose.collection-internal:collection:1.10.0"
val annotationInternal = "org.jetbrains.compose.annotation-internal:annotation:1.10.0"
val atomicfu = "org.jetbrains.kotlinx:atomicfu:0.28.0"
val coroutines = "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0"
val skiko = ":skiko"

/**
 * What a window drawn by the processor needs of Compose's layers and texts: that they note what they draw (ui-skiko's
 * Drawn.kt), so that only what changed is drawn again.
 */
val drawnNotes = mapOf(
    "androidx/compose/ui/graphics/layer/SkikoGraphicsLayer.nonAndroid.kt" to listOf(
        Change("    renderNode: RenderNode,\n)", "    renderNode: RenderNode,\n    private val light: Light,\n)"),
        Change("    private val canvasHolder : SkiaCanvasHolder = SkiaCanvasHolder()\n", """    private val canvasHolder : SkiaCanvasHolder = SkiaCanvasHolder()

    internal val id = Ids.next()

    // How the layer looks, what is drawn in it, and both together with its layers' as last asked for ([state]).
    private var look: Look? = null
    private var drawn = Drawn.BLIND
    private var state: LayerState? = null

    /** The layer as it is now: the same object until something in it changes. */
    internal fun state(): LayerState {
        val look = look?.takeIf { it.light == light.version } ?: look().also { look = it }
        val before = state?.takeIf { it.drawn === drawn && !drawn.blind }
        val layers = LayerState.of(drawn, before?.layers)
        if (before != null && before.look === look && before.layers === layers) return before
        return LayerState(look, drawn, layers).also { state = it }
    }

    private fun look(): Look {
        val pivot = if (pivotOffset.isUnspecified) Offset(size.width / 2f, size.height / 2f) else pivotOffset
        val outline = LayerState.area(cachedOutline, outsetLeft.toFloat(), outsetTop.toFloat())
        val paint = cachedLayerPaint
        return Look(
            place = if (rotationX != 0f || rotationY != 0f) null
                else LayerState.place(topLeft, outsetLeft, outsetTop, pivot + outsetOffset(), scaleX, scaleY, rotationZ, translationX, translationY),
            clip = if (cachedClip && cachedOutline != null) outline else Area.EVERYWHERE,
            shadow = if (shadowElevation > 0f && cachedOutline != null) outline.outset(light.reach(shadowElevation)) else Area.EMPTY,
            filter = paint?.takeIf { renderEffect != null },
            everywhere = paint != null && !DrawnNotes.leavesRest(paint.blendMode),
            light = light.version,
        )
    }
"""),
        Change("        set(value) {\n            field = value\n", "        set(value) {\n            if (field != value) look = null\n            field = value\n", times = 17),
        Change("        cachedOutline = outline\n", "        look = null\n        cachedOutline = outline\n"),
        Change("        this.topLeft = topLeft\n", "        if (this.topLeft != topLeft || this.size != size) look = null\n        this.topLeft = topLeft\n"),
        Change("            outsetLeft = left\n", "            look = null\n            outsetLeft = left\n"),
        Change("        val recordingCanvas = renderNode.beginRecording()\n", "        val recordingCanvas = renderNode.beginRecording()\n        val notes = if (layersNote) DrawnNotes() else null\n        val around = DrawnNotes.current\n        DrawnNotes.current = notes\n        canvasHolder.skiaBackedCanvas.notes = notes\n"),
        Change("            renderNode.endRecording()\n", "            renderNode.endRecording()\n            canvasHolder.skiaBackedCanvas.notes = null\n            DrawnNotes.current = around\n            drawn = notes?.done() ?: Drawn.BLIND\n"),
        Change("        renderNode?.drawInto(canvas.skiaCanvas)\n", """        if (canvas is SkiaBackedCanvas) {
            val notes = canvas.notes
            if (notes != null) notes.layer(this) else DrawnNotes.current?.blind()
            renderNode?.drawInto(canvas.internalSkiaCanvas)
        } else renderNode?.drawInto(canvas.skiaCanvas)
"""),
        Change("import androidx.compose.ui.graphics.BlendMode\n", """import androidx.compose.ui.graphics.Area
import androidx.compose.ui.graphics.Drawn
import androidx.compose.ui.graphics.DrawnNotes
import androidx.compose.ui.graphics.Ids
import androidx.compose.ui.graphics.SkiaBackedCanvas
import androidx.compose.ui.graphics.layersNote
import androidx.compose.ui.graphics.BlendMode
"""),
    ),
    "androidx/compose/ui/graphics/SkikoGraphics.nonAndroid.kt" to listOf(
        Change("SkShader.makeLinearGradient(\n            from.x,\n            from.y,\n            to.x,\n            to.y,\n            colors.toSkiaGradient(\n                colorStops = colorStops,\n                tileMode = tileMode,\n            ),\n        ).asComposeShader()", "Alike.of(\"linear\", from, to, colors.toList(), colorStops?.toList(), tileMode) {\n            SkShader.makeLinearGradient(from.x, from.y, to.x, to.y, colors.toSkiaGradient(colorStops = colorStops, tileMode = tileMode))\n        }.asComposeShader()"),
        Change("SkShader.makeRadialGradient(\n            center.x,\n            center.y,\n            radius,\n            colors.toSkiaGradient(\n                colorStops = colorStops,\n                tileMode = tileMode,\n            ),\n        ).asComposeShader()", "Alike.of(\"radial\", center, radius, colors.toList(), colorStops?.toList(), tileMode) {\n            SkShader.makeRadialGradient(center.x, center.y, radius, colors.toSkiaGradient(colorStops = colorStops, tileMode = tileMode))\n        }.asComposeShader()"),
        Change("SkShader.makeSweepGradient(\n            center.x,\n            center.y,\n            colors.toSkiaGradient(colorStops = colorStops),\n        ).asComposeShader()", "Alike.of(\"sweep\", center, colors.toList(), colorStops?.toList()) {\n            SkShader.makeSweepGradient(center.x, center.y, colors.toSkiaGradient(colorStops = colorStops))\n        }.asComposeShader()"),
        Change("MaskFilter.makeBlur(FilterBlurMode.NORMAL, BlurEffect.convertRadiusToSigma(radius))", "Alike.of(\"blur\", radius) { MaskFilter.makeBlur(FilterBlurMode.NORMAL, BlurEffect.convertRadiusToSigma(radius)) }"),
        Change("SkColorFilter.makeBlend(color.toArgb(), blendMode.toSkia()) ?: PassThroughColorFilter", "Alike.of(\"tint\", color.toArgb(), blendMode) { SkColorFilter.makeBlend(color.toArgb(), blendMode.toSkia()) ?: PassThroughColorFilter }"),
        Change("SkColorFilter.makeMatrix(SkColorMatrix(remappedValues))", "Alike.of(\"matrix\", remappedValues.toList()) { SkColorFilter.makeMatrix(SkColorMatrix(remappedValues)) }"),
        Change("SkColorFilter.makeLighting(multiply.toArgb(), add.toArgb())", "Alike.of(\"lighting\", multiply.toArgb(), add.toArgb()) { SkColorFilter.makeLighting(multiply.toArgb(), add.toArgb()) }"),
        Change("SkPathEffect.makeCorner(radius)", "Alike.of(\"corner\", radius) { SkPathEffect.makeCorner(radius) }"),
        Change("SkPathEffect.makeDash(intervals, phase)", "Alike.of(\"dash\", intervals.toList(), phase) { SkPathEffect.makeDash(intervals, phase) }"),
    ),
    "androidx/compose/ui/graphics/SkiaGraphicsContext.nonAndroid.kt" to listOf(
        Change("    private val renderNodeContext = ", "    private val light = Light()\n    private val renderNodeContext = "),
        Change("        super.setLightingInfo(centerX,", "        light.set(centerX, centerY, centerZ, radius)\n        super.setLightingInfo(centerX,"),
        Change("SkikoGraphicsLayer(renderNode)", "SkikoGraphicsLayer(renderNode, light)"),
        Change("import androidx.compose.ui.graphics.layer.SkikoGraphicsLayer\n", "import androidx.compose.ui.graphics.layer.Light\nimport androidx.compose.ui.graphics.layer.SkikoGraphicsLayer\n"),
    ),
    "androidx/compose/ui/text/SkikoParagraph.nonAndroid.kt" to listOf(
        Change("        paragraph.paint(canvas.skiaCanvas, 0.0f, 0.0f)\n", "        canvas.drawText(paragraph, layouter.ink)\n", times = 3),
        Change("import androidx.compose.ui.graphics.skiaCanvas\n", "import androidx.compose.ui.graphics.drawText\n"),
    ),
    "androidx/compose/ui/text/platform/ParagraphLayouter.nonAndroid.kt" to listOf(
        Change("    private var width: Float = Float.NaN\n", "    private var width: Float = Float.NaN\n\n    /** A new one each time the paragraph changes. */\n    internal var ink = androidx.compose.ui.graphics.Ink()\n        private set\n"),
        Change("paragraph.layout(width)\n", "paragraph.layout(width)\n            ink = androidx.compose.ui.graphics.Ink()\n", times = 2),
    ),
)

/**
 * androidx's own fix, not yet in this release of Compose: what compares a layout's modifiers let go of neither list
 * afterwards. Both go on to other layouts, so one still shown kept the modifiers of one long gone, and all they reach
 * (a closed document). An update of Compose that has it ends the build here: then this goes.
 */
val differLetsGo = mapOf(
    "androidx/compose/ui/node/NodeChain.kt" to listOf(
        Change("import androidx.collection.MutableObjectList\n", "import androidx.collection.MutableObjectList\nimport androidx.collection.ObjectList\nimport androidx.collection.emptyObjectList\n"),
        Change("""    private fun getDiffer(
        head: Modifier.Node,
        offset: Int,
        before: MutableObjectList<Modifier.Element>,
        after: MutableObjectList<Modifier.Element>,
        shouldAttachOnInsert: Boolean,
    ): Differ {
        val current = cachedDiffer
        @Suppress("IfThenToElvis")
        return if (current == null) {
            Differ(
                    head,
                    offset,
                    before,
                    after,
                    // TODO: is this always true?
                    shouldAttachOnInsert,
                )
                .also { cachedDiffer = it }
        } else {
            current.also {
                it.node = head
                it.offset = offset
                it.before = before
                it.after = after
                it.shouldAttachOnInsert = shouldAttachOnInsert
            }
        }
    }

""", ""),
        Change("""    private inner class Differ(
        var node: Modifier.Node,
        var offset: Int,
        var before: MutableObjectList<Modifier.Element>,
        var after: MutableObjectList<Modifier.Element>,
        var shouldAttachOnInsert: Boolean,
    ) : DiffCallback {
""", """    private inner class Differ : DiffCallback {
        private var node: Modifier.Node = sentinelHead
        private var offset = 0
        private var before: ObjectList<Modifier.Element> = emptyObjectList()
        private var after: ObjectList<Modifier.Element> = emptyObjectList()
        private var shouldAttachOnInsert = false

        fun update(
            tail: Modifier.Node,
            offset: Int,
            before: ObjectList<Modifier.Element>,
            after: ObjectList<Modifier.Element>,
            shouldAttachOnInsert: Boolean,
        ) {
            this.node = tail
            this.offset = offset
            this.before = before
            this.after = after
            this.shouldAttachOnInsert = shouldAttachOnInsert
        }

        /**
         * Drops what [update] gave this Differ. The modifier lists go back to the root chain's pool
         * after the diff, where another LayoutNode can take them, and [node] can be removed later
         * without another diff, so a cached Differ must not keep them.
         */
        fun reset() {
            node = sentinelHead
            offset = 0
            before = emptyObjectList()
            after = emptyObjectList()
            shouldAttachOnInsert = false
        }

"""),
        Change("""        val differ = getDiffer(tail, offset, before, after, shouldAttachOnInsert)
        cachedDiffer = null
        executeDiff(before.size - offset, after.size - offset, differ)
""", """        val differ = cachedDiffer ?: Differ()
        cachedDiffer = null
        // TODO: is shouldAttachOnInsert always true?
        differ.update(tail, offset, before, after, shouldAttachOnInsert)
        executeDiff(before.size - offset, after.size - offset, differ)
        differ.reset()
"""),
    ),
)

val modules = mapOf(
    "ui-util" to Module("compose/ui/ui-util", implementation = listOf(collection, runtime, atomicfu), desktopApi = true),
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
        replaced = mapOf(
            "nativeMain" to listOf("androidx/compose/ui/text/platform/NativeFont.native.kt"),
            "nonAndroidMain" to listOf("androidx/compose/ui/graphics/SkiaBackedCanvas.nonAndroid.kt"),
        ),
        changed = mapOf("nonAndroidMain" to drawnNotes),
        desktopApi = true,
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
        changed = mapOf("commonMain" to differLetsGo),
        sharedFromMacos = listOf("Key.macos.kt"),
        desktopApi = true,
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
            "DefaultTextSelectionColors", "SelectionGestures", "SelectionHandles", "Scrollable", "TextFieldScroll", "ContextMenu",
            "TextFieldSelectionManager", "BasicTextField",
        ).map { "$it.macos.kt" },
        replaced = mapOf("nativeMain" to listOf("androidx/compose/foundation/text/KeyEventHelpers.native.kt")),
    ),
)

/** A module of this build by its project, so that what is published names it as com.isycat.compose's, and any other as it is. */
fun Project.dependency(notation: String): Any = if (notation.startsWith(":")) project(notation) else notation

fun jetbrainsModule(name: String): String =
    "org.jetbrains.compose.${modules.getValue(name).upstream.split('/')[1]}:$name"

/** This build's modules by the names of JetBrains'. */
val ours = modules.keys.associate { jetbrainsModule(it) to ":$it" } + ("org.jetbrains.skiko:skiko" to ":skiko")

/** The system's libraries each module calls on Linux. */
val linuxLibraries = mapOf("ui" to listOf("libX11.so.6", "libX11-xcb.so.1", "libxcb.so.1", "libxcb-present.so.0", "libGL.so.1", "libXext.so.6"))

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
    configurations.matching { !it.name.startsWith(composekmp.PlainModules.UPSTREAM) }.configureEach {
        resolutionStrategy.dependencySubstitution {
            for (other in modules.keys) substitute(module(jetbrainsModule(other))).using(project(":$other"))
            substitute(module("org.jetbrains.skiko:skiko")).using(project(":skiko"))
        }
    }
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
    composekmp.PlainModules.apply(
        project, "${jetbrainsModule(name)}:$composeVersion", ours, own = setOf("linux_x64", "mingw_x64"),
        desktop = "desktopNativeMain".takeIf { module.desktopApi },
    )
    val upstream = rootProject.tasks.named("composeSources").map { sources.get().dir("${module.upstream}/src") }
    val sharedFromMacos = tasks.register<Sync>("sharedFromMacos") {
        dependsOn(composeSources)
        from(upstream.map { it.dir("macosMain/kotlin") }) { include { it.isDirectory || it.name in module.sharedFromMacos } }
        includeEmptyDirs = false
        into(layout.buildDirectory.dir("shared-from-macos"))
    }
    val changedSources = tasks.register("changedSources") {
        description = "Compose's own files that this build takes with changes."
        dependsOn(composeSources)
        val changes = module.changed
        val from = upstream
        val into = layout.buildDirectory.dir("changed-sources")
        inputs.property("changes", changes.mapValues { (_, files) -> files.mapValues { (_, all) -> all.map { listOf(it.from, it.to, it.times.toString()) } } })
        for (set in changes.keys) inputs.dir(from.map { it.dir("$set/kotlin") })
        outputs.dir(into)
        doLast {
            into.get().asFile.deleteRecursively()
            for ((set, files) in changes) for ((path, all) in files) {
                var text = from.get().file("$set/kotlin/$path").asFile.readText().replace("\r\n", "\n")
                for (change in all) {
                    val times = text.windowed(change.from.length).count { it == change.from }
                    check(times == change.times) { "$path has this $times times, not ${change.times}:\n${change.from}" }
                    text = text.replace(change.from, change.to)
                }
                // Under a name of its own, as the file it takes the place of is left out by its path.
                into.get().file("$set/${path.removeSuffix(".kt")}.changed.kt").asFile.apply { parentFile.mkdirs() }.writeText(text)
            }
        }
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
        linuxLibraries[project.name]?.let { composekmp.LinuxLibraries.carry(project, linuxX64(), it) }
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
            // What desktopNativeMain only declares, as it can't be compiled for both systems at once.
            if (set == "linuxMain" || set == "mingwMain") kotlin.srcDir("src/desktopNativeTargets/kotlin")
            if (set == "nonAndroidMain") kotlin.srcDir(upstream.map { it.dir("jbMain/kotlin") })
            val changed = module.changed[set].orEmpty()
            val left = module.replaced[set].orEmpty() + changed.keys
            if (left.isNotEmpty()) kotlin.exclude { it.path in left }
            if (changed.isNotEmpty()) kotlin.srcDir(changedSources.map { layout.buildDirectory.dir("changed-sources/$set") })
            languageSettings {
                optIn("kotlin.RequiresOptIn")
                optIn("kotlinx.cinterop.ExperimentalForeignApi")
                optIn("kotlin.experimental.ExperimentalNativeApi")
                module.optIns.forEach(::optIn)
            }
        }
        sourceSets.getByName("commonMain").dependencies {
            for (dependency in module.api) api(dependency(dependency))
            for (dependency in module.implementation) implementation(dependency(dependency))
        }
        sourceSets.getByName("commonTest").dependencies { implementation(kotlin("test")) }
        compilerOptions {
            freeCompilerArgs.addAll("-Xexpect-actual-classes", "-Xcontext-parameters")
            languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
            apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
        }
    }
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach { dependsOn(composeSources) }
}
