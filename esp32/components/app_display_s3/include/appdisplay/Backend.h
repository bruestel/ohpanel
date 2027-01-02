/* What Display.h takes from the display's driver, here the RGB display's (the Nextion's: components/app_display). */

#pragma once

#include <cstdint>
#include <string>

namespace appdisplay {

struct Config {};
struct DeviceInfo {
  std::string model = "ESP32-S3-4848S040";
  std::string firmware = "S3";
  std::string mcu = "ESP32-S3";
  std::string serial;
  uint32_t flash = 0;
  bool touch = true;
};

}  // namespace appdisplay
