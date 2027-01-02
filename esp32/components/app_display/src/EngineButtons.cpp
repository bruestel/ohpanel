/*
   Home's relay buttons on a display that shows them as buttons to touch (board::HAS_SCREEN_BUTTONS), as the NSPanel
   Pro's (android HomePage.kt, Relays): what they show. The display draws them and tells what a finger does on them
   (hardware_gesture). A file of its own: a panel that has buttons beside its display takes nothing of it.
*/

#include "appdisplay/Engine.h"
#include "appdisplay/Icons.h"
#include "EngineDetail.h"

#include <cmath>

namespace appdisplay {
using namespace detail;

namespace {
/* Which of them show, and how, from a configuration. `relays`: how many are connected. */
Engine::ScreenButtons frame_of(const cJSON *home, int relays) {
  Engine::ScreenButtons b;
  b.style = str(home, "relay_style", "glass");
  b.low = str(home, "relay_height") == "low";
  b.everywhere = str(home, "relays_on") == "all";
  if (b.style == "none")
    return b;
  for (int i = 0; i < b.kCount; i++) {
    const cJSON *r = slot(home, "relays", i);
    // a relay without an entry shows as a button; a label and a bar for nothing configured mean nothing
    b.button[i].shown = r ? !flag(r, "hidden") : i < relays && b.style != "label";
  }
  return b;
}
}  // namespace

int Engine::ScreenButtons::room() const {
  constexpr double kScale = 480.0 / 450.0;   // the design's pixels, as on the Pro's screen
  return !any() ? 0 : static_cast<int>(std::lround((style == "label" ? 52 : (low ? 60 : 84) + 24) * kScale));
}

void Engine::rooms_of(const std::string &config, int &home, int &others) const {
  cJSON *parsed = cJSON_ParseWithLength(config.data(), config.size());
  const ScreenButtons b = frame_of(member(parsed, "home"), relay_count());
  home = b.room();
  others = b.everywhere ? home : 0;
  cJSON_Delete(parsed);
}

Engine::ScreenButtons Engine::screen_buttons() const {
  const cJSON *home = member(config_, "home");
  ScreenButtons b = frame_of(home, relay_count());
  b.accent = theme_.accent;
  b.text = theme_.text;
  b.dim = theme_.dim;
  b.tile = theme_.tile;
  b.tile_text = theme_.tile_text;
  b.tile_dim = theme_.tile_dim;
  b.tile_on = theme_.tile_on;
  b.tile_on_text = theme_.tile_on_text;
  b.pill = theme_.pill;
  b.track = theme_.track;
  b.ring = theme_.ring;
  b.light = theme_.light;
  for (int i = 0; i < b.kCount; i++) {
    ScreenButton &out = b.button[i];
    if (!out.shown)
      continue;
    const cJSON *r = slot(home, "relays", i);
    // the relay where the button switches it or it has no item, else the button's item (as draw_relays)
    const cJSON *ref = relay_ref(r);
    const bool own = member(r, "item") && ref != r;
    out.on = own ? on(r) : i < relay_count() ? relays_[i] : has_state(ref) && on(ref);
    out.toggles = str(r, "open").empty() && status_.openhab && !str(own ? r : ref, "item").empty();
    const cJSON *text = member(r, "text");
    out.label = has_state(text) && !state_of(text).undefined() ? value_of(text) : "";
    if (out.label.empty())
      out.label = str(r, "label");
    if (out.label.empty() && b.style != "label")
      out.label = std::to_string(i + 1);
    const cJSON *info = member(r, "info");
    out.info = has_state(info) && !state_of(info).undefined() ? value_of(info) : "";
    const std::string icon = str(r, "icon", "power");
    out.icon = icon_glyph(icon.c_str());
  }
  return b;
}

std::string Engine::on_off(bool on) const { return on ? settings_.texts.on : settings_.texts.off; }

bool Engine::screen_buttons_here(const ScreenButtons &b) const {
  if (!link_ || asleep_ || confirm_ || !b.any())
    return false;
  if (home_shown())
    return true;
  return b.everywhere && current_ != "home" && shown_ == template_of(page_config(current_));
}

void Engine::touch_tone() { sound(settings_.sound.touch, screen_.touch_volume); }

namespace {
std::function<void(const std::string &, int, bool)> s_arrange;
}

void Engine::on_arrange(std::function<void(const std::string &, int, bool)> how) { s_arrange = std::move(how); }

void Engine::arrange(const std::string &page, int count, bool spread) {
  if (s_arrange)
    s_arrange(page, count, spread);
}

int Engine::rows_fit(const std::string &style) const {   // EntitiesPage.kt
  constexpr double kScale = 480.0 / 450.0;
  const double top = style == "cards" || style == "rows" ? 44 : 46, step = style == "cards" ? 64 : style == "rows" ? 36 : 35;
  const double room = (display_size_.h - others_room_) / kScale - 30 - top + (style == "cards" ? 6 : 0);
  return std::clamp(static_cast<int>(room / step), 1, style == "cards" ? 5 : 10) * (style == "cards" ? 2 : 1);
}

void Engine::lay_out(int others, int tiles) {
  others_room_ = others;
  tiles_ = std::clamp(tiles, 1, board::BUTTON_TILES);
}

void Engine::place_box(const std::string &page, const std::string &field, int x, int y, int w, int h) {
  if (const auto p = boxes_.find(page); p != boxes_.end())
    if (const auto f = p->second.find(field); f != p->second.end())
      f->second = {x, y, w, h};
}

}  // namespace appdisplay
