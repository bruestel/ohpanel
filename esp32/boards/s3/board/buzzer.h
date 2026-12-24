/* No buzzer on the base ESP32-S3-4848S040 board: tones are no-ops. */
#pragma once

#include <cstdint>
#include <vector>

namespace buzzer {
struct Note {
  uint16_t hz;
  uint16_t ms;
  uint8_t level = 100;
};
inline bool begin() { return false; }
inline void play(const std::vector<Note> &, int) {}
inline void stop() {}
}  // namespace buzzer
