# compose-kmp

Kotlin/Native desktop targets (`linuxX64` and `mingwX64`) for **Compose Multiplatform UI**, and **Skiko** for the native desktops (`linuxX64`, `mingwX64` and `macosArm64`), built from upstream JetBrains Compose Multiplatform and Skiko sources and published under `com.isycat.compose` on [repo.isycat.com](https://repo.isycat.com).

## Use

Name it once, as any Kotlin Multiplatform library:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        maven("https://repo.isycat.com") { content { includeGroup("com.isycat.compose") } }
        google()
        mavenCentral()
    }
}
```

```kotlin
// build.gradle.kts
kotlin {
    linuxX64 { binaries.executable() }
    mingwX64 { binaries.executable() }
    // jvm(), androidTarget(), macosArm64(), iosArm64(), js(), wasmJs() ...

    sourceSets.commonMain.dependencies {
        implementation("com.isycat.compose:foundation:<version>")
    }
}
```

Linux and Windows get the libraries built here. Every other target gets JetBrains' own from Maven Central, by the same line, and shared code compiles against JetBrains' common API. Code that only Linux and Windows share also has `Window` and `runWindows`.

- **Linux** programs need no linker options and no development packages. They find X11, OpenGL and fontconfig on the system they run on.
- **Windows** programs need `skiko-windows-x64.dll` and `icudtl.dat` beside the `.exe`, from the `runtime` zip of `com.isycat.compose:skiko-mingwx64`.
- Skia draws with the fastest instructions the processor has (AVX2, AVX-512), which round a little otherwise. **Tests that hold pictures against kept ones** run with `SKIKO_CPU=baseline` in the environment: then Linux and Windows programs draw the same on every x64 processor, more slowly.
- For Skiko itself, name `com.isycat.compose:skiko`. Beside this library, `org.jetbrains.skiko:skiko` would give a Linux program Skiko twice, which Kotlin/Native refuses.
- JetBrains' other Compose libraries (Material 3, resources) and libraries built on Compose have no Linux or Windows native build here.

## What is built

Each module below is published by its plain name, which leads each target to its library, and as `<module>-linuxx64` and `<module>-mingwx64`.

- **Compose Multiplatform modules (`linuxX64` + `mingwX64`):** `ui-util`, `ui-geometry`, `ui-unit`, `ui-graphics`, `ui-text`, `ui-skiko`, `ui-backhandler`, `ui`, `animation-core`, `foundation-layout`, `animation`, `foundation`
- **Windows Skiko (`mingwX64`):** `com.isycat.compose:skiko-mingwx64` plus `runtime` zip containing `skiko-windows-x64.dll` and `icudtl.dat`
- **Linux and macOS Skiko (`linuxX64`, `macosArm64`):** `com.isycat.compose:skiko-linuxx64` and `skiko-macosarm64`, JetBrains' libraries with the Kotlin files under `skiko/src` in the place of theirs. The Skia they carry is JetBrains' own, unchanged. Each stands in for `org.jetbrains.skiko:skiko-<target>` and keeps its library name, so a program takes one or the other, never both

## Versioning & Publishing

- Pushes to `main` publish mutable `<composeVersion>-SNAPSHOT` and `<skikoVersion>-SNAPSHOT` artifacts to `https://repo.isycat.com`.
- Tags matching `release-*` (or manual workflow dispatch in `release` mode) publish immutable `<composeVersion>-<revision>` and `<skikoVersion>-<skikoRevision>` artifacts.

## Building locally

Build the Windows Skia/Skiko bridge DLL (on Windows with Visual Studio / LLVM):

```bat
skia-windows\build.cmd build\skia-windows
```

Compile and publish locally to `mavenLocal`:

```bash
./gradlew publishKotlinMultiplatformPublicationToMavenLocal publishLinuxX64PublicationToMavenLocal publishMingwX64PublicationToMavenLocal publishMacosArm64PublicationToMavenLocal -Pditto.skia.windows="$PWD/build/skia-windows"
```

## License

Apache License 2.0 (matching upstream JetBrains Compose Multiplatform & Skiko).
