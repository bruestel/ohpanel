/*
   The screen while a firmware is uploaded or a picture of one's own saved (`saving`): the logo's mark, two lines, a bar. It is on show without the CPU then
   (display_still) and has room for little: one colour behind it all, few letters, a bar without round ends.
*/

#pragma once

#include "appdisplay/S3LVGLRenderer.h"

#include <string>

namespace appdisplay::s3 {

class S3Update {
 public:
  static constexpr int kBarY = 284, kBarW = 300;
  static constexpr uint16_t kBarColour = 0xE243;   // the logo's orange

  S3Update(S3LVGLRenderer &renderer, lv_obj_t *layer, const std::string &language, bool saving);
  void remove();

 private:
  lv_obj_t *root_;
};

}  // namespace appdisplay::s3
