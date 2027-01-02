/*
   What the Sonoff NSPanel can do (EU and US). The code shared by the boards asks for these with "if constexpr",
   never for the board's name; what a board lacks is not in its firmware. Every board has this file with the same
   names (boards/<board>/abilities.h, found by every component: the project's CMakeLists.txt).
*/

#pragma once

namespace board {

constexpr const char *NAME = "nspanel";

constexpr bool HAS_RELAYS = true;
constexpr int MAX_RELAYS = 2;
constexpr bool HAS_CONNECTOR = false;     // its relays are an extra: which there are is a setting (appcfg::Connector)
constexpr bool HAS_HUMIDITY = false;       // a humidity sensor (humidity.h)
constexpr bool HAS_AUTO_CLOCK = false;     // the CPU's clock may change while running, also by itself; else at a restart only
constexpr bool HAS_PAGE_SLIDE = false;     // the display draws a page unseen and pulls it in with the finger (Engine::around)
constexpr bool HAS_QUICK_HEAP = true;      // looking through the whole heap, the stacks disturbs nothing (appcfg::largest_block, check_stacks)
constexpr bool HAS_SCREEN_BUTTONS = false;   // home's relays as buttons to touch (home.relay_style); else labels over its own buttons
constexpr int BUTTON_TILES = 8;             // a button page's tiles, as many as fit (the display's page has them all)

constexpr bool HAS_START_VIEW = false;     // what the panel does as it starts is said by the display's own part, not by the boot page
constexpr bool HAS_PICTURES = false;       // the display shows a cover, a camera's picture as it is; else drawn in rectangles (Cover)
constexpr bool HAS_WIFI_SLEEP = true;       // the radio sleeps between the access point's beacons: cooler, each answer up to 0.1 s later
constexpr bool HAS_FILES = false;

}  // namespace board
