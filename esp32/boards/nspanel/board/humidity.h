/*
   No humidity sensor on the original Sonoff NSPanel.
*/

#pragma once

#include <cstdint>

namespace humidity {

inline bool begin() { return false; }
inline void tick(int64_t) {}
inline double percent() { return __builtin_nan(""); }
inline bool available() { return false; }

}  // namespace humidity