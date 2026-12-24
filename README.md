# compose-kmp

Kotlin/Native desktop targets (`linuxX64` and `mingwX64`) for **Compose Multiplatform UI**, and **Skiko** for the native desktops (`linuxX64`, `mingwX64` and `macosArm64`), built from upstream JetBrains Compose Multiplatform and Skiko sources and published under `com.isycat.compose` on [repo.isycat.com](https://repo.isycat.com).

## What is built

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
./gradlew publishLinuxX64PublicationToMavenLocal publishMingwX64PublicationToMavenLocal publishMacosArm64PublicationToMavenLocal -Pditto.skia.windows="$PWD/build/skia-windows"
```

## License

Apache License 2.0 (matching upstream JetBrains Compose Multiplatform & Skiko).
