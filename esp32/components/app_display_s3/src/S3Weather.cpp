#include "appdisplay/S3Weather.h"
#include "appdisplay/DisplayS3Hardware.h"

#include <esp_heap_caps.h>
#include <esp_log.h>
#include <esp_lvgl_port.h>
#include <esp_timer.h>
#include <freertos/FreeRTOS.h>
#include <freertos/idf_additions.h>
#include <freertos/task.h>
#include <src/libs/thorvg/thorvg_capi.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <functional>
#include <iterator>
#include <string_view>
#include <utility>

namespace appdisplay::s3 {

namespace {

constexpr char TAG[] = "s3_weather";
constexpr int kFrameMs = 200;          // five a second: at a pace for a panel on the wall it moves a pixel or two each
constexpr float kTallest = 6 / 7.f;    // the tall ones no higher than that of their place, as on the NSPanel Pro
constexpr int kMargin = 2;
constexpr int kPriority = 1, kFirstPriority = 4;   // the first frame as urgent as the pages: behind them it took up to 27 s

/* An icon at its size, with its last frame: a page that comes back shows that at once and goes on from there. */
struct Icon {
  int id = -1, w = 0, h = 0;
  bool bottom = false;
  lv_image_dsc_t picture[2] = {};      // one on show, one to draw the next frame in
  int front = -1;                      // -1: none drawn yet
  float at = 0;                        // how far it is, 0 to 1
  int64_t not_before = 0;              // it could not be drawn: the still picture until then
  uint32_t used = 0;
};

/* With LVGL's lock. */
Icon s_icons[8];                       // home's, the days of the weather page and of a forecast
Icon *s_icon = nullptr;                // the one asked for last
Icon *s_drawing = nullptr;             // the task draws in it, without the lock
uint32_t s_used = 0;
lv_obj_t *s_image = nullptr;           // null: none on the page
std::atomic<bool> s_hidden{false};     // it waits for its first frame: the still picture looks another way
int64_t s_hidden_since = 0;
std::vector<uint8_t> s_json;           // of another icon, for the task to take
bool s_anew = false;
Icon *s_wanted = nullptr;              // its first frame is to be drawn for a page nobody sees
std::vector<uint8_t> s_wanted_json;
bool s_missed = false;
constexpr int64_t kAgainUs = 60 * 1000000;
std::atomic<int> s_speed{15};
std::atomic<bool> s_dark{false};
TaskHandle_t s_task = nullptr;

void unhide() {
  if (s_hidden && s_image)
    lv_obj_remove_flag(s_image, LV_OBJ_FLAG_HIDDEN);
  s_hidden = false;
}

// Just after a start all else comes first: the still picture then, rather than none.
void hidden_long() {
  if (!s_hidden || !lvgl_port_lock(0))
    return;
  if (esp_timer_get_time() - s_hidden_since > 5000 * 1000)
    unhide();
  lvgl_port_unlock();
}

// A place for an icon, in place of the one longest unused: neither on show nor drawn in, home's (at the bottom) last.
Icon *icon_of(int id, int w, int h, bool bottom) {
  Icon *icon = nullptr;
  for (Icon &i : s_icons)
    if (i.id == id && i.w == w && i.h == h && i.bottom == bottom)
      icon = &i;
  if (!icon) {
    for (Icon &i : s_icons)
      if (&i != s_drawing && &i != s_icon && &i != s_wanted && (!icon || (i.bottom != icon->bottom ? icon->bottom : i.used < icon->used)))
        icon = &i;
    for (lv_image_dsc_t &p : icon->picture)
      heap_caps_free(const_cast<uint8_t *>(p.data));
    *icon = {};
    icon->id = id;
    icon->w = w;
    icon->h = h;
    icon->bottom = bottom;
  }
  icon->used = ++s_used;
  return icon;
}

/* What an animation draws in any of its frames, in parts of its side: looked for once (0.5 s), whatever the size. */
struct Ink {
  size_t of = 0;   // a hash of its JSON
  float left = 0, top = 0, right = 0, below = 0;
};

struct Animation {
  Tvg_Animation *animation = nullptr;
  Tvg_Canvas *canvas = nullptr;
  Tvg_Paint *picture = nullptr;
  uint32_t *pixels = nullptr;
  int w = 0, h = 0;
  float frames = 0, seconds = 0;
  Ink inks[6];     // the last ones
  int next_ink = 0;

  ~Animation() { close(); }
  void close() {
    if (canvas)
      tvg_canvas_clear(canvas, false);
    if (animation)
      tvg_animation_del(animation);
    if (canvas)
      tvg_canvas_destroy(canvas);
    heap_caps_free(pixels);
    animation = nullptr;
    canvas = nullptr;
    picture = nullptr;
    pixels = nullptr;
  }

  bool draw(float frame) {
    std::memset(pixels, 0, static_cast<size_t>(w) * h * 4);
    tvg_animation_set_frame(animation, frame);
    tvg_canvas_update(canvas);
    return tvg_canvas_draw(canvas) == TVG_RESULT_SUCCESS && tvg_canvas_sync(canvas) == TVG_RESULT_SUCCESS;
  }

  // Its size and place such that what it draws in any of its frames fills the picture.
  bool open(const std::vector<uint8_t> &json, const Icon &icon) {
    close();
    w = icon.w;
    h = icon.h;
    pixels = static_cast<uint32_t *>(heap_caps_malloc(static_cast<size_t>(w) * h * 4, MALLOC_CAP_SPIRAM));
    animation = tvg_animation_new();
    canvas = tvg_swcanvas_create();
    picture = animation ? tvg_animation_get_picture(animation) : nullptr;
    if (!pixels || !canvas || !picture ||
        tvg_picture_load_data(picture, reinterpret_cast<const char *>(json.data()), json.size(), "lottie", true) != TVG_RESULT_SUCCESS)
      return false;
    tvg_animation_get_total_frame(animation, &frames);
    tvg_animation_get_duration(animation, &seconds);
    const int side = std::min(w, h);
    tvg_picture_set_size(picture, side, side);
    if (frames < 2 || seconds <= 0 ||
        tvg_swcanvas_set_target(canvas, pixels, w, w, h, TVG_COLORSPACE_ARGB8888S) != TVG_RESULT_SUCCESS ||
        tvg_canvas_push(canvas, picture) != TVG_RESULT_SUCCESS)
      return false;
    const size_t of = std::hash<std::string_view>{}({reinterpret_cast<const char *>(json.data()), json.size()});
    const Ink *ink = std::find_if(std::begin(inks), std::end(inks), [of](const Ink &i) { return i.right > 0 && i.of == of; });
    if (ink == std::end(inks) && !(ink = measure(of, side)))
      return false;
    const float ink_w = (ink->right - ink->left) * side, ink_h = (ink->below - ink->top) * side;
    const float k = std::min((w - 2 * kMargin) / ink_w, (h - 2 * kMargin) * kTallest / ink_h);
    tvg_picture_set_size(picture, side * k, side * k);
    tvg_paint_translate(picture, (w - ink_w * k) / 2 - ink->left * side * k,
                        icon.bottom ? h - kMargin - ink->below * side * k : (h - ink_h * k) / 2 - ink->top * side * k);
    return true;
  }

  const Ink *measure(size_t of, int side) {
    int left = w, top = h, right = -1, below = -1;
    constexpr int kLooks = 12;
    for (int i = 0; i < kLooks; i++) {
      if (!draw(frames * i / kLooks))
        return nullptr;
      for (int y = 0; y < h; y++)
        for (int x = 0; x < w; x++)
          if (pixels[y * w + x] >> 24 > 8) {
            left = std::min(left, x);
            right = std::max(right, x);
            top = std::min(top, y);
            below = std::max(below, y);
          }
      hidden_long();
      vTaskDelay(1);
    }
    if (right < left)
      return nullptr;
    Ink &ink = inks[next_ink];
    next_ink = (next_ink + 1) % static_cast<int>(std::size(inks));
    const float whole = side;
    ink = {of, left / whole, top / whole, (right + 1) / whole, (below + 1) / whole};
    return &ink;
  }
};

bool room_for(lv_image_dsc_t &picture, int w, int h) {
  if (picture.data && picture.header.w == w && picture.header.h == h)
    return true;
  heap_caps_free(const_cast<uint8_t *>(picture.data));
  picture = {};
  picture.header.magic = LV_IMAGE_HEADER_MAGIC;
  picture.header.cf = LV_COLOR_FORMAT_RGB565A8;
  picture.header.w = static_cast<uint16_t>(w);
  picture.header.h = static_cast<uint16_t>(h);
  picture.header.stride = static_cast<uint16_t>(w * 2);
  picture.data_size = static_cast<uint32_t>(w) * h * 3;
  picture.data = static_cast<const uint8_t *>(heap_caps_malloc(picture.data_size, MALLOC_CAP_SPIRAM));
  return picture.data != nullptr;
}

void convert(const uint32_t *from, lv_image_dsc_t &picture) {
  const size_t count = static_cast<size_t>(picture.header.w) * picture.header.h;
  auto *const rgb = reinterpret_cast<uint16_t *>(const_cast<uint8_t *>(picture.data));
  uint8_t *const alpha = const_cast<uint8_t *>(picture.data) + count * 2;
  for (size_t i = 0; i < count; i++) {
    const uint32_t c = from[i];
    rgb[i] = static_cast<uint16_t>((c >> 8 & 0xF800) | (c >> 5 & 0x07E0) | (c >> 3 & 0x001F));
    alpha[i] = static_cast<uint8_t>(c >> 24);
  }
}

// The first frame of an icon no page shows yet. With the lock, but not while it is drawn.
void draw_wanted() {
  Icon *const icon = s_wanted;
  const std::vector<uint8_t> json = std::move(s_wanted_json);
  s_wanted_json.clear();
  const bool room = icon->front < 0 && room_for(icon->picture[0], icon->w, icon->h);
  lvgl_port_unlock();
  bool drawn = false;
  if (room) {
    vTaskPrioritySet(nullptr, kFirstPriority);
    Animation once;
    drawn = once.open(json, *icon) && once.draw(0);
    if (drawn)
      convert(once.pixels, icon->picture[0]);
    vTaskPrioritySet(nullptr, kPriority);
  }
  lvgl_port_lock(0);
  if (drawn && icon->front < 0)
    icon->front = 0;
  if (!drawn && icon->front < 0)
    icon->not_before = esp_timer_get_time() + kAgainUs;
  s_wanted = nullptr;
}

void task(void *) {
  Animation animation;
  std::vector<uint8_t> json;
  Icon *open = nullptr;   // whose animation it is
  bool good = false;
  for (;;) {
    vTaskDelay(pdMS_TO_TICKS(s_hidden ? kFrameMs / 8 : kFrameMs));
    if ((s_dark && !s_hidden) || !lvgl_port_lock(0))
      continue;
    const int speed = s_speed;
    if (speed == 0)
      unhide();
    if (s_wanted == s_icon || speed == 0)
      s_wanted = nullptr;   // the page on show draws it
    if (s_wanted && !s_hidden && !display_moving()) {
      draw_wanted();
      lvgl_port_unlock();
      continue;
    }
    const bool may = s_image && speed > 0 && (s_hidden ? !display_moving() && display_drawn() : display_resting());
    const bool anew = may && s_anew;
    if (anew) {
      json = std::move(s_json);
      json.push_back(0);   // ThorVG reads to the text's end, but copies it without one: what lay after it decided
      s_json.clear();
      open = s_icon;
      s_anew = false;
    }
    Icon *const icon = may ? s_icon : nullptr;
    const int back = icon && icon->front == 0 ? 1 : 0;
    good = good && !anew;
    if (icon && !room_for(icon->picture[back], icon->w, icon->h)) {
      if (anew)
        s_icon = nullptr;   // asked for again with the next page
      unhide();
      lvgl_port_unlock();
      continue;
    }
    s_drawing = icon;
    lvgl_port_unlock();
    if (!icon)
      continue;
    if (icon->front < 0)
      vTaskPrioritySet(nullptr, kFirstPriority);
    if (anew) {
      good = animation.open(json, *icon);
      json = {};
      if (!good)
        ESP_LOGW(TAG, "The animation of picture %d cannot be drawn", icon->id);
    }
    bool drawn = false;
    float at = icon->at;
    if (good && open == icon) {
      if (icon->front >= 0)
        at = std::fmod(at + kFrameMs / 1000.f / animation.seconds * speed / 100, 1.f);
      drawn = animation.draw(at * animation.frames);
      if (drawn)
        convert(animation.pixels, icon->picture[back]);
    }
    vTaskPrioritySet(nullptr, kPriority);
    lvgl_port_lock(0);
    s_drawing = nullptr;
    const bool here = s_image && s_icon == icon && !s_anew;
    if (!drawn && icon->front < 0)
      icon->not_before = esp_timer_get_time() + kAgainUs;
    if (drawn && here && (s_hidden ? !display_moving() && display_drawn() : display_resting())) {
      icon->front = back;
      icon->at = at;
      lv_image_set_src(s_image, &icon->picture[back]);
      lv_obj_invalidate(s_image);
      unhide();
    } else if (!drawn && here) {
      unhide();   // the still picture then
    } else if (drawn && icon->front < 0) {
      icon->front = back;   // swiped on meanwhile: the first frame is there for the next time
    }
    lvgl_port_unlock();
  }
}

}  // namespace

static bool start_task() {
  // its stack in the PSRAM: it never writes to the flash
  if (!s_task && xTaskCreateWithCaps(task, "s3_weather", 32768, nullptr, kPriority, &s_task, MALLOC_CAP_SPIRAM) != pdPASS)
    s_task = nullptr;
  return s_task;
}

void weather_show(lv_obj_t *image, int id, int w, int h, bool bottom, const std::function<bool(std::vector<uint8_t> &)> &json) {
  if (!start_task())
    return;
  unhide();   // another image of this page before it
  Icon *icon = nullptr;
  for (Icon &i : s_icons)
    if (i.id == id && i.w == w && i.h == h && i.bottom == bottom)
      icon = &i;
  const bool other = !icon || icon != s_icon;
  if (other && !json(s_json))
    return;
  icon = icon_of(id, w, h, bottom);
  if (other) {
    if (s_icon && s_icon != s_drawing && s_icon->front >= 0) {   // not on show any more: its last frame is enough
      lv_image_dsc_t &next = s_icon->picture[1 - s_icon->front];
      heap_caps_free(const_cast<uint8_t *>(next.data));
      next = {};
    }
    s_icon = icon;
    s_anew = true;
  }
  s_image = image;
  if (icon->front >= 0 && s_speed > 0) {   // the page drawn anew: on where it was
    lv_image_set_src(image, &icon->picture[icon->front]);
  } else if (s_speed > 0 && esp_timer_get_time() >= icon->not_before) {
    lv_obj_add_flag(image, LV_OBJ_FLAG_HIDDEN);
    s_hidden = true;
    s_hidden_since = esp_timer_get_time();
  }
  lv_obj_add_event_cb(image, [](lv_event_t *e) {
    if (lv_event_get_target_obj(e) == s_image) {
      s_image = nullptr;
      s_hidden = false;
    }
  }, LV_EVENT_DELETE, nullptr);
}

bool weather_still(int id, int w, int h, bool bottom, std::vector<uint8_t> &frame, bool &missing, const std::function<bool(std::vector<uint8_t> &)> &json) {
  if (s_speed == 0)
    return false;
  for (const Icon &i : s_icons)
    if (i.id == id && i.w == w && i.h == h && i.bottom == bottom && i.front >= 0) {
      const lv_image_dsc_t &p = i.picture[i.front];
      frame.assign(p.data, p.data + p.data_size);
      return true;
    } else if (i.id == id && i.w == w && i.h == h && i.bottom == bottom && esp_timer_get_time() < i.not_before) {
      return false;
    }
  if (!s_wanted && start_task() && json(s_wanted_json)) {
    s_wanted_json.push_back(0);   // as the task does
    s_wanted = icon_of(id, w, h, bottom);
  }
  missing = s_wanted != nullptr;
  s_missed |= missing;
  return false;
}

bool weather_wanted() { return s_wanted; }

bool weather_missed() { return std::exchange(s_missed, false); }

bool weather_waits() { return s_hidden; }

void weather_dark(bool dark) { s_dark = dark; }

void weather_speed(int percent) { s_speed = std::clamp(percent, 0, 100); }

}  // namespace appdisplay::s3
