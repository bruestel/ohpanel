/*
   Home's relay buttons on the screen, as the NSPanel Pro shows them (android HomePage.kt: Relays, and
   ButtonGestures.kt): drawn over every page in a layer of their own, and what a finger does on them.
*/
#pragma once

#include "appdisplay/ButtonGesture.h"
#include "appdisplay/Engine.h"
#include "appdisplay/S3LVGLRenderer.h"

#include <lvgl.h>

#include <array>
#include <functional>
#include <string>
#include <vector>

namespace appdisplay::s3 {

class S3Buttons {
 public:
  S3Buttons(S3LVGLRenderer &renderer, lv_obj_t *layer) : renderer_(renderer), layer_(layer) {}

  // What they show now; `here`: the page on show has them. Draws what is different.
  void show(const Engine::ScreenButtons &buttons, bool here, const std::array<std::string, 2> &states);
  int at(int x, int y) const;        // the one under a finger, -1: none
  void press(int index, bool down);  // it goes in, or back out

 private:
  struct Button {
    lv_obj_t *root = nullptr;
    int x = 0, y = 0, w = 0, h = 0;
    int fill = 0;                                   // how far it is on, of 256
    std::vector<std::function<void(double)>> fades;   // what changes its colour with it, 0 to 1
  };
  void build(int index);
  static void fade_to(void *button, int32_t fill);
  static void scale_to(void *object, int32_t scale);

  S3LVGLRenderer &renderer_;
  lv_obj_t *layer_;
  Engine::ScreenButtons shown_;
  std::array<std::string, 2> states_;
  bool here_ = false;
  Button button_[Engine::ScreenButtons::kCount];
};

/* The presses on one of them, as ButtonGestures.kt counts them: a tap acts at once as it is let go, unless a second or
   third may follow (`more`), then a third of a second later; held 0.8 s it is a hold, let go then the end of it. */
class S3Presses {
 public:
  static constexpr int64_t kMoreMs = 333, kHoldMs = 800;

  void down(int64_t now) {
    down_ms_ = now;
    held_ = false;
  }
  Gesture up(int64_t now, bool more) {
    if (!down_ms_)
      return Gesture::None;
    down_ms_ = 0;
    if (held_) {
      held_ = false;
      return Gesture::Clear;
    }
    if (!more)
      return Gesture::Single;
    count_++;
    up_ms_ = now;
    return Gesture::None;
  }
  // The finger went elsewhere: no press. One held ends all the same.
  Gesture cancel() {
    const bool held = held_;
    down_ms_ = 0;
    held_ = false;
    return held ? Gesture::Clear : Gesture::None;
  }
  // Time alone: a hold, or no further tap came.
  Gesture wait(int64_t now) {
    if (down_ms_) {
      if (held_ || now - down_ms_ < kHoldMs)
        return Gesture::None;
      held_ = true;
      count_ = 0;
      return Gesture::Hold;
    }
    if (!count_ || now - up_ms_ < kMoreMs)
      return Gesture::None;
    const int n = count_;
    count_ = 0;
    return n >= 3 ? Gesture::Triple : n == 2 ? Gesture::Double : Gesture::Single;
  }
  bool is_down() const { return down_ms_ != 0; }
  bool held() const { return held_; }

 private:
  int64_t down_ms_ = 0, up_ms_ = 0;
  int count_ = 0;
  bool held_ = false;
};

}  // namespace appdisplay::s3
