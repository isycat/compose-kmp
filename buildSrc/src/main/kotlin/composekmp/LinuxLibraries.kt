package composekmp

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.tasks.CInteropProcess
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink
import org.jetbrains.kotlin.konan.target.HostManager
import org.jetbrains.kotlin.konan.target.KonanTarget
import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject

/**
 * The Linux desktop's libraries for Kotlin/Native's linuxX64 (X11, XCB, GLX, fontconfig, GLib's GIO), which its own
 * sysroot does not carry: it holds glibc 2.19 and zlib alone. Their headers and shared libraries come from Ubuntu
 * 14.04's packages (fontconfig 18.04's, below), pinned by SHA-256, the release whose glibc is the sysroot's, so a program links against them cleanly
 * and runs on every Linux desktop since, which loads its own copies by their names (libX11.so.6, libGL.so.1, ...).
 * Unpacked once per machine beside Kotlin/Native's own dependencies, by the first build that compiles or links for
 * linuxX64, on any system that builds for it.
 */
object LinuxLibraries {
    /** Raised whenever [PACKAGES] changes, so a machine unpacks the new set beside the old. */
    private const val SET = "ubuntu-14.04-3"
    private const val ARCHIVE = "http://archive.ubuntu.com/ubuntu/"
    private const val TASK = "linuxLibraries"

    /** Each package's path in the archive and its SHA-256, as the release's index (dists/trusty) lists them. */
    private val PACKAGES = listOf(
        "pool/main/libx/libx11/libx11-dev_1.6.2-1ubuntu2_amd64.deb" to "6b56bcc0d2542404e49aca99d533805b36677ccfaf92772ad3a92d361803c328",
        "pool/main/libx/libx11/libx11-6_1.6.2-1ubuntu2_amd64.deb" to "a5cbc9452e82fc1495e657a0bfe67aa964071c09e05a89f6ca037f2cda1af963",
        "pool/main/x/x11proto-core/x11proto-core-dev_7.0.24-1_all.deb" to "93096e2e2a6ad0b8f4978b4189d031bc5177dce7f931cd51d33a5f1e27ec8855",
        "pool/main/x/x11proto-kb/x11proto-kb-dev_1.0.6-2_all.deb" to "d1bfc998cf8237291eaf913dc703a6cb7ea02d127a347d275767b1d1adc7d654",
        "pool/main/x/x11proto-input/x11proto-input-dev_2.3-1_all.deb" to "d80943d8e56d6b984815d01fe2fe6d1fd305464557222d272632c9adaa471a60",
        "pool/main/libx/libxext/libxext6_1.3.2-1_amd64.deb" to "dbb408e9f3fafc406350cdfc04e1668033468d1b662201df48fe30188115bb8f",
        "pool/main/libx/libxcb/libxcb1_1.10-2ubuntu1_amd64.deb" to "0cfedaf1edf8a3dc92d2b522f891ddbe3c417ef911ab9c84aaf1ac3b951ab176",
        "pool/main/libx/libxcb/libxcb1-dev_1.10-2ubuntu1_amd64.deb" to "0d7fb48c48565d2a5cdf54e964f6eacbcad50659f862acbf048d4810ddafb024",
        "pool/main/libx/libx11/libx11-xcb1_1.6.2-1ubuntu2_amd64.deb" to "0bbaba8d4536c014edbfc3f3d7223edfaa47ea9385eeeedbaab6f2f35a250795",
        "pool/main/libx/libx11/libx11-xcb-dev_1.6.2-1ubuntu2_amd64.deb" to "2635753ffa1388c86a259baf2f52da9c93a6ed4d7745c018e93ede65270466b9",
        "pool/main/libx/libxcb/libxcb-present0_1.10-2ubuntu1_amd64.deb" to "039e88f424a359ba5caa9af0999e46fa322b916533246a2ad0a924123ebe001c",
        "pool/main/libx/libxau/libxau6_1.0.8-1_amd64.deb" to "881544ee71d85e89ebf224e45acc94930f6a309da2fb33dbf850bd1434e70597",
        "pool/main/libx/libxdmcp/libxdmcp6_1.1.1-1_amd64.deb" to "a490df1d9157d5f86606bde52fe73963d2b764953a5741275e671614a7f03d38",
        "pool/main/m/mesa/mesa-common-dev_10.1.0-4ubuntu5_amd64.deb" to "316f5eb3dd92d76fff49d016a4ef4222fbb9f52a0192e40f34eb19b4c4f4781f",
        "pool/main/m/mesa/libgl1-mesa-glx_10.1.0-4ubuntu5_amd64.deb" to "1a72cbd7d6af9a534e8a525da7f35f0f09fa1f4b44fe66951ec266500e1a46ce",
        "pool/main/m/mesa/libgl1-mesa-dev_10.1.0-4ubuntu5_amd64.deb" to "b5063a01aa7ddab7b7743559016f53860ee6c129096501e5cb922e4772b75956",
        // fontconfig from 18.04 (2.12.6, dists/bionic): Skia from skiko 0.156 calls FcPatternGetWithBinding (2.12.5);
        // it needs glibc 2.14 at most, so it links against the sysroot's 2.19.
        "pool/main/f/fontconfig/libfontconfig1_2.12.6-0ubuntu2_amd64.deb" to "647bb8f09e751a39d488b0260db6015ce1118c56114cc771dd5bf907180f0c80",
        "pool/main/f/fontconfig/libfontconfig1-dev_2.12.6-0ubuntu2_amd64.deb" to "ce4d63624128b06eef6ea0f2d04f0baa1cba22d7325fcbcce48ce5cbe2533b1a",
        "pool/main/f/freetype/libfreetype6_2.5.2-1ubuntu2_amd64.deb" to "5d93857c89e97e6a735e75bfdb5e880a071076ddfa87839920e70ac8ae22460f",
        "pool/main/e/expat/libexpat1_2.1.0-4ubuntu1_amd64.deb" to "f2afcc23ec364cd9df7aaaa1ecd73a1dae9c0b05c404fda05eb55756da8bfadb",
        "pool/main/g/glib2.0/libglib2.0-0_2.40.0-2_amd64.deb" to "46643eac9c42c58a91395f1ab186315e20f0da3b71bfac75a631de7c11123e6f",
        "pool/main/g/glib2.0/libglib2.0-dev_2.40.0-2_amd64.deb" to "0c513fb48e314d3934e8b9072aafb0125762b9fc593abde33cae9c9da82a0bd9",
        "pool/main/libf/libffi/libffi6_3.1~rc1+r3.0.13-12_amd64.deb" to "43f6f8e0a4886c12eaf3c912f171eaa0ae750eb56683d6a0b57724b2aa372297",
        "pool/main/p/pcre3/libpcre3_8.31-2ubuntu2_amd64.deb" to "fcf61648b4853e8e7569accde66ee7ec85df5ff67e8684b587c0f7a6ce1faeb1",
        "pool/main/libs/libselinux/libselinux1_2.2.2-1_amd64.deb" to "2c8a7c1e3ce83ab9eefe66b10f004acd8378716f8f0ee6d6c3886deface142dd",
    )

    /** Where the set is unpacked: beside Kotlin/Native's sysroot, in its data directory. */
    val home: File
        get() = File(konanData, "dependencies/compose-kmp-linux-x64-libraries-$SET")

    /** Kotlin/Native's data directory: its compilers, and what they depend on. */
    private val konanData: File
        get() = File(System.getenv("KONAN_DATA_DIR") ?: File(System.getProperty("user.home"), ".konan").path)

    /** The directories the bindings' headers are found in, ahead of the sysroot's. */
    val includes: List<File>
        get() = listOf("usr/include", "usr/include/glib-2.0", "usr/lib/x86_64-linux-gnu/glib-2.0/include").map { File(home, it) }

    /** The directories its libraries are linked from: Mesa puts libGL in its own. */
    val libraries: List<File>
        get() = listOf("usr/lib/x86_64-linux-gnu", "usr/lib/x86_64-linux-gnu/mesa", "lib/x86_64-linux-gnu").map { File(home, it) }

    /** Gives [project]'s linuxX64 bindings and programs the set, unpacked before the first needs it; once per project. */
    fun apply(project: Project) = project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        if (project.tasks.findByName(TASK) != null) return@withId
        val install = project.tasks.register(TASK) {
            description = "Unpacks the Linux desktop's libraries for linuxX64 ($SET) where they are not yet."
            outputs.upToDateWhen { File(home, ".complete").isFile }
            doLast { install() }
        }
        val linux = { task: Task -> (task as? CInteropProcess)?.konanTarget == KonanTarget.LINUX_X64 }
        project.tasks.withType(CInteropProcess::class.java).configureEach { if (linux(this)) dependsOn(install) }
        project.tasks.withType(KotlinNativeLink::class.java).configureEach {
            if (binary.target.konanTarget == KonanTarget.LINUX_X64) dependsOn(install)
        }
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).targets
            .withType(KotlinNativeTarget::class.java)
            .matching { it.konanTarget == KonanTarget.LINUX_X64 }
            .configureEach {
                compilations.configureEach {
                    cinterops.configureEach { compilerOpts(includes.flatMap { listOf("-isystem", it.path) }) }
                }
                binaries.all {
                    linkerOpts(libraries.flatMap { listOf("-L${it.path}", "-rpath-link", it.path) })
                }
            }
    }

    /**
     * Puts [LinuxCalls] of the libraries [names] (libX11.so.6) into the library [target] makes, so that programs link
     * wherever they are built, without these libraries and without options of their own.
     */
    fun carry(project: Project, target: KotlinNativeTarget, names: List<String>) {
        val directory = project.layout.buildDirectory.dir("linux-calls")
        val archives = names.map { name -> directory.map { it.file("${name.substringBefore(".so")}-calls.a") } }
        val calls = project.tasks.register("linuxCalls", CompileLinuxCalls::class.java) {
            description = "Compiles the calls ${project.name} makes into the Linux desktop's libraries."
            dependsOn(TASK, "downloadKotlinNativeDistribution")
            libraries.set(names)
            set.set(SET)
            kotlin.set(project.getKotlinPluginVersion())
            into.set(directory)
        }
        target.compilations.getByName("main").compileTaskProvider.configure {
            inputs.files(calls)
            compilerOptions.freeCompilerArgs.addAll(archives.flatMap { listOf("-include-binary", it.get().asFile.path) })
        }
    }

    /** Compiles [LinuxCalls] of each library to an archive (libX11-calls.a), with Kotlin/Native's own C compiler. */
    abstract class CompileLinuxCalls @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
        @get:Input abstract val libraries: ListProperty<String>
        @get:Input abstract val set: Property<String>
        @get:Input abstract val kotlin: Property<String>
        @get:OutputDirectory abstract val into: DirectoryProperty

        @TaskAction
        fun compile() {
            val directory = into.get().asFile.apply { deleteRecursively(); mkdirs() }
            for (name in libraries.get()) {
                val library = LinuxLibraries.libraries.map { File(it, name) }.firstOrNull(File::exists) ?: error("No $name in $home")
                val base = File(directory, "${name.substringBefore(".so")}-calls").path
                val source = File(temporaryDir, "$name.c").apply { writeText(LinuxCalls.source(library)) }
                val compiled = File(temporaryDir, "$name.o")
                konan("clang", "clang", "linux_x64", "-O2", "-c", source.path, "-o", compiled.path)
                konan("llvm", "llvm-ar", "rcs", "$base.a", compiled.path)
            }
        }

        private fun konan(vararg arguments: String) {
            val windows = HostManager.hostIsMingw
            val home = File(konanData, "kotlin-native-prebuilt-${HostManager.platformName()}-${kotlin.get()}")
            exec.exec {
                environment("JAVA_HOME", System.getProperty("java.home"))
                commandLine(listOf(File(home, if (windows) "bin/run_konan.bat" else "bin/run_konan").path) + arguments)
            }
        }
    }

    /**
     * Downloads, checks and unpacks the set into [home], where it is not complete yet; one build at a time per machine.
     * Synchronized, as every module's task runs it, in parallel in one JVM, which may hold one lock on a file only (a second
     * thread's `lock()` throws OverlappingFileLockException: the CI's Windows job, 12-10).
     */
    @Synchronized
    fun install() {
        val done = File(home, ".complete")
        if (done.isFile) return
        home.parentFile.mkdirs()
        RandomAccessFile(File(home.parentFile, "${home.name}.lock"), "rw").use { lock ->
            lock.channel.lock().use {
                if (done.isFile) return
                val staging = File(home.parentFile, "${home.name}.partial").apply { deleteRecursively(); mkdirs() }
                for ((path, sha256) in PACKAGES) unpack(path, sha256, staging)
                rootLinks(staging)
                File(staging, ".complete").writeText(SET)
                home.deleteRecursively()
                check(staging.renameTo(home)) { "could not move the Linux libraries into $home" }
            }
        }
    }

    /** One package: a Debian archive (`ar`) whose data.tar.* holds its files, unpacked by the system's tar into [into]. */
    private fun unpack(path: String, sha256: String, into: File) {
        val deb = File.createTempFile("compose-kmp-linux-", ".deb")
        val data = File.createTempFile("compose-kmp-linux-", ".tar")
        try {
            URI(ARCHIVE + path).toURL().openStream().use { Files.copy(it, deb.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            val digest = sha256(deb)
            check(digest == sha256) { "Linux library package $path has SHA-256 $digest, expected $sha256" }
            Files.write(data.toPath(), dataOf(deb.readBytes(), path))
            val process = ProcessBuilder("tar", "-xf", data.absolutePath, "-C", into.absolutePath).inheritIO().start()
            check(process.waitFor() == 0) { "could not unpack $path" }
        } finally {
            deb.delete()
            data.delete()
        }
    }

    /**
     * A package's links to absolute paths (libglib-2.0.so to /lib/x86_64-linux-gnu/libglib-2.0.so.0) made to point
     * inside [root], where those files are, rather than at the build machine's own.
     */
    private fun rootLinks(root: File) = Files.walk(root.toPath()).use { paths ->
        for (link in paths.filter(Files::isSymbolicLink).toList()) {
            val target = Files.readSymbolicLink(link)
            if (!target.isAbsolute) continue
            Files.delete(link)
            Files.createSymbolicLink(link, link.parent.relativize(root.toPath().resolve(target.toString().removePrefix("/"))))
        }
    }

    /** The data.tar.* member of a Debian package: an `ar` archive of 60-byte headers, each member padded to an even size. */
    private fun dataOf(deb: ByteArray, path: String): ByteArray {
        check(String(deb, 0, 8, Charsets.US_ASCII) == "!<arch>\n") { "$path is not a Debian package" }
        var at = 8
        while (at + 60 <= deb.size) {
            val name = String(deb, at, 16, Charsets.US_ASCII).trim().removeSuffix("/")
            val size = String(deb, at + 48, 10, Charsets.US_ASCII).trim().toInt()
            if (name.startsWith("data.tar")) return deb.copyOfRange(at + 60, at + 60 + size)
            at += 60 + size + (size and 1)
        }
        error("$path holds no data.tar")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
