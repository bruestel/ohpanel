/* How the display is reached: nothing to say, its driver knows the pins (board.h). */

#pragma once

#include "appdisplay/Display.h"

namespace board {

inline appdisplay::Config display_config() { return {}; }

}  // namespace board
