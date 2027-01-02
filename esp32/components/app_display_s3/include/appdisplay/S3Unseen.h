/*
   The pages nobody sees yet, drawn on a display of LVGL's of their own (display_unseen) for the pictures a swipe brings
   in: an engine and a renderer as those of the page on show, which is never touched for it. One page at a time, in short
   steps of the display's task.
*/

#pragma once

#include "appdisplay/Engine.h"
#include "appdisplay/S3Buttons.h"
#include "appdisplay/S3EngineSink.h"
#include "appdisplay/S3LVGLRenderer.h"
#include "appdisplay/S3Renderer.h"

#include <cstdint>
#include <ctime>
#include <functional>
#include <string>
#include <vector>

namespace appdisplay::s3 {

class S3Unseen {
 public:
  using Look = std::function<Engine::ScreenButtons(Engine &engine, std::array<std::string, 2> &states)>;

  /* `callbacks`: those of the engine on show; of them only what asks for something is taken. `look`: home's buttons as
     they are now. */
  S3Unseen(const Engine &on_show, const S3Renderer &like, const S3LVGLRenderer &seen, const Callbacks &callbacks, Look look,
           lv_obj_t *screen, lv_obj_t *layer);

  Engine &engine() { return engine_; }
  S3Renderer &renderer() { return renderer_; }

  const std::string &page() const { return page_; }   // the one being drawn, "": none
  void begin(const std::string &key, bool near, int64_t now_ms, time_t now);   // near: a swipe away
  enum class Step { More, Kept, Failed };
  Step step(int64_t now_ms);   // some 30 ms at most but for the page's first, that lays it out
  void not_known(const std::string &group) { no_rows_ |= group == group_; }   // its members, asked for while it is drawn
  bool half() const { return half_; }   // its weather icon was not there yet: to be drawn again
  void drop() {
    page_.clear();
    lvgl_.drop_photos();
    engine_.photo_done();
  }

 private:
  Callbacks only_asking(const Callbacks &all);
  void drain();
  void draw();

  const Engine &on_show_;
  S3Renderer renderer_;
  S3LVGLRenderer lvgl_;
  S3EngineSink sink_;
  Engine engine_;
  S3Buttons buttons_;
  Look look_;
  std::string page_;
  enum class At { Drawn, Laid, Waiting, Taken } at_ = At::Drawn;
  int64_t since_ = 0;
  bool near_ = false;
  bool no_photo_ = false;   // the page would show one that is not there
  bool half_ = false;
  std::string group_;      // of the page: without its members it is no picture to keep
  bool no_rows_ = false;
  bool no_icon_ = false;   // laid without its weather icon, which is not drawn yet
  bool again_ = false;   // drawn once more, now with the weather icon
};

}  // namespace appdisplay::s3
