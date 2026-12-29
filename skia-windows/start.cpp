// Has Skia look what the processor can do as the DLL is loaded: until then it draws with what every x64 one can (SSE2),
// which takes twice as long as AVX2 where the processor draws a scaled picture. The two round otherwise in places, and so
// may two processors: with SKIKO_CPU=baseline in the environment Skia doesn't look, for tests that hold pictures against
// kept ones.
#include "include/core/SkGraphics.h"

#include <cstdlib>
#include <cstring>

static bool start() {
    const char* cpu = std::getenv("SKIKO_CPU");
    if (cpu && !std::strcmp(cpu, "baseline")) return false;
    SkGraphics::Init();
    return true;
}

[[maybe_unused]] static const bool started = start();
