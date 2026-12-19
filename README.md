# compose-kmp

Kotlin/Native desktop targets (`linuxX64` and `mingwX64`) for **Compose Multiplatform UI** and **Skiko** (`skiko-mingwx64`), built from upstream JetBrains Compose Multiplatform and Skiko sources and published under `com.isycat.compose` on [repo.isycat.com](https://repo.isycat.com).

## What is built

- **Compose Multiplatform modules (`linuxX64` + `mingwX64`):** `ui-util`, `ui-geometry`, `ui-unit`, `ui-graphics`, `ui-text`, `ui-skiko`, `ui-backhandler`, `ui`, `animation-core`, `foundation-layout`, `animation`, `foundation`
- **Windows Skiko (`mingwX64`):** `com.isycat.compose:skiko-mingwx64` plus `runtime` zip containing `skiko-windows-x64.dll` and `icudtl.dat`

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
./gradlew publishLinuxX64PublicationToMavenLocal publishMingwX64PublicationToMavenLocal -Pditto.skia.windows="$PWD/build/skia-windows"
```

## License

Apache License 2.0 (matching upstream JetBrains Compose Multiplatform & Skiko).
