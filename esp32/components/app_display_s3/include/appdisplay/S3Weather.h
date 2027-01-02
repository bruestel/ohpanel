/* The weather icon that moves: Meteocons' Lottie animation, drawn as vectors (ThorVG) in a task of its own. */

#pragma once

#include <lvgl.h>

#include <cstdint>
#include <functional>
#include <vector>

namespace appdisplay::s3 {

/* `image` shows picture `id`, still, w x h: it moves instead, hidden until its first frame is drawn, or goes on from
   the last one of the page before. `json` gives the animation, asked
   for only if it is another one than before. `bottom`: it stands on its place's bottom, else in the middle. All of
   these with LVGL's lock. */
void weather_show(lv_obj_t *image, int id, int w, int h, bool bottom, const std::function<bool(std::vector<uint8_t> &)> &json);
bool weather_waits();              // it is hidden still
/* For a page nobody sees: the icon as it was last, as RGB565A8. False: not drawn yet (`missing`; its first frame is
   drawn then, weather_wanted until it is there), or the still picture is to show. */
bool weather_still(int id, int w, int h, bool bottom, std::vector<uint8_t> &frame, bool &missing, const std::function<bool(std::vector<uint8_t> &)> &json);
bool weather_wanted();
bool weather_missed();             // since asked last, weather_still had one that is not drawn yet
void weather_speed(int percent);   // of Meteocons' own pace; 0: still
void weather_dark(bool dark);      // the screen off: nothing drawn meanwhile

}  // namespace appdisplay::s3
