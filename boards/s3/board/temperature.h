/* No NTC temperature sensor on the ESP32-S3-4848S040. */
#pragma once

#include <cstdint>

namespace temperature {
inline bool begin() { return false; }
inline void tick(int64_t) {}
inline double celsius() { return __builtin_nan(""); }
inline double raw_celsius() { return __builtin_nan(""); }
}  // namespace temperature
