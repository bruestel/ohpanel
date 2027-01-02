/* How the display is reached: the Nextion on its UART. */

#pragma once

#include "appdisplay/Display.h"
#include "board.h"

namespace board {

inline appdisplay::Config display_config() {
  return {
      .port = UART_NUM_2,
      .tx = PIN_DISPLAY_TX,
      .rx = PIN_DISPLAY_RX,
      .baud = 921600,   // the design's (its Program.s): no switching at runtime
  };
}

}  // namespace board
