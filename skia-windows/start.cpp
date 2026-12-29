// Has Skia look what the processor can do as the DLL is loaded: until then it draws with what every x64 one can (SSE2),
// which takes twice as long as AVX2 where the processor draws a scaled picture.
#include "include/core/SkGraphics.h"

[[maybe_unused]] static const bool started = (SkGraphics::Init(), true);
