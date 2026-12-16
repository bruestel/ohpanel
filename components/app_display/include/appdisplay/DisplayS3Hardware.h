/*
   S3 display hardware driver declarations.
*/

#pragma once

#include "appdisplay/S3Renderer.h"

namespace appdisplay::s3 {

// Initialize display hardware (RGB panel, ST7701S, backlight, touch)
// Starts the display task
bool display_hardware_init();

// Set the S3Renderer instance (called from DisplayS3.cpp begin())
void display_set_renderer(S3Renderer *renderer);

// Get touch coordinates
bool display_get_touch(int16_t *x, int16_t *y, bool *pressed);

// Set backlight brightness (0-100)
void display_set_backlight(uint8_t brightness);

}  // namespace appdisplay::s3