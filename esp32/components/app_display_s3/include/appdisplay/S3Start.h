/*
   What the panel is doing while it starts, on the boot page (as android MainActivity.kt StartScreen): one line of it, how
   far it is, its three steps, small at the bottom what it is and where; the logo's mark is at work meanwhile. Not in
   setup mode, there the page is the engine's.
*/

#pragma once

#include "appdisplay/Engine.h"
#include "appdisplay/S3LVGLRenderer.h"

#include <array>
#include <cstdint>
#include <string>

namespace appdisplay::s3 {

class S3Start {
 public:
  S3Start(S3LVGLRenderer &renderer, lv_obj_t *layer) : renderer_(renderer), layer_(layer) {}

  // `here`: the panel starts.
  void show(bool here, const PanelStatus &status, const Texts &texts, const std::string &language, int text, int dim,
            int64_t now);

 private:
  enum class Step { None, Waiting, Busy, Done, Failed, Skipped };
  struct Mark {
    lv_obj_t *root = nullptr, *sign = nullptr, *label = nullptr;
    Step step = Step::None;
  };

  void build();
  void work(int64_t now);   // the logo's mark
  void set(Mark &mark, Step step);
  uint32_t text() const;
  uint32_t dim() const;
  void place_marks();
  std::string fitting(const std::string &address, const std::string &before) const;

  S3LVGLRenderer &renderer_;
  lv_obj_t *layer_;
  lv_obj_t *root_ = nullptr, *line_ = nullptr, *bar_ = nullptr, *why_ = nullptr, *what_ = nullptr, *where_ = nullptr;
  std::array<lv_obj_t *, 2> written_{}, switched_{};
  std::array<Mark, 3> marks_{};
  std::string language_, network_, items_;
  bool openhab_set_ = false;
  int text_ = 0xFFFF, dim_ = 0x8C71;   // the theme's, RGB565
  double share_ = 0;
  int64_t since_ = 0, looked_ = 0, waiting_ = 0;   // since when it shows, last looked, openHAB does not come
};

}  // namespace appdisplay::s3
