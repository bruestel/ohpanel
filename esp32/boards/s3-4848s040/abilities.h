/*
   What the ESP32-S3-4848S040 (Guition, Sunton, JCZN) can do; see boards/nspanel/abilities.h.
*/

#pragma once

namespace board {

constexpr const char *NAME = "s3-4848s040";

constexpr bool HAS_RELAYS = true;          // on a module of its own, where one is connected
constexpr int MAX_RELAYS = 3;             // home shows the first two
constexpr bool HAS_CONNECTOR = true;
constexpr bool HAS_HUMIDITY = true;        // a BME280, where one is connected and switched on in the settings
constexpr bool HAS_AUTO_CLOCK = true;
constexpr bool HAS_PAGE_SLIDE = true;
constexpr bool HAS_QUICK_HEAP = false;
constexpr bool HAS_SCREEN_BUTTONS = true;    // home's relays as buttons to touch (home.relay_style); else labels over its own buttons
constexpr int BUTTON_TILES = 12;            // ... the third row where the page is high enough (Engine::lay_out)

constexpr bool HAS_PICTURES = true;
constexpr bool HAS_WIFI_SLEEP = false;
constexpr bool HAS_START_VIEW = true;        // says itself what the panel does as it starts: the boot page only sets it up
constexpr bool HAS_FILES = true;             // a partition for files of one's own: background pictures

}  // namespace board
