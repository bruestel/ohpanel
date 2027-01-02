#pragma once

#include "abilities.h"

#include <esp_heap_caps.h>

#include <cstddef>
#include <cstdint>

namespace appcfg {

/* The largest free piece of a memory, for the web interface and the log; 0 where it is not looked for. Counting goes
   through every block with the interrupts off: up to 8 ms with the ESP32-S3-4848S040's thousands of them (LVGL's objects), and
   its display, which takes a new piece of the picture every 0.5 ms from an interrupt, jumps. */
inline size_t largest_block(uint32_t caps) {
  return board::HAS_QUICK_HEAP ? heap_caps_get_largest_free_block(caps) : 0;
}

}  // namespace appcfg
