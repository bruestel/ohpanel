/*
   The display logic.

   Object names are those of the display design (boards/nspanel/nextion/ohpanel_hmi.py); the
   mapping from the configuration to them follows the Arduino firmware's MainController.
*/

#include "appdisplay/Engine.h"
#include "abilities.h"
#include "appdisplay/Cover.h"
#include "appdisplay/Icons.h"
#include "appdisplay/OhIcons.h"
#include "sound/Sound.h"

#include <qrcodegen.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#include "EngineDetail.h"

#ifdef ESP_PLATFORM
#include <esp_log.h>
#else
#define ESP_LOGI(tag, format, ...) printf(format "\n", ##__VA_ARGS__)
#define ESP_LOGW(tag, format, ...) printf("W: " format "\n", ##__VA_ARGS__)
#define ESP_LOGE(tag, format, ...) printf("E: " format "\n", ##__VA_ARGS__)
#define ESP_LOGD(tag, format, ...) printf("D: " format "\n", ##__VA_ARGS__)
#endif

namespace appdisplay {

namespace {
/* `text` as a whole number ("3.0", " 3 ", "3.00" -> "3"); "" when it is none (a name such as "01d", "3.5"). */
std::string whole_number(const std::string &text) {
  const char *begin = text.c_str();
  char *end = nullptr;
  const double v = std::strtod(begin, &end);
  if (end == begin)
    return "";
  while (*end == ' ' || *end == '\t')
    end++;
  if (*end || !std::isfinite(v) || v != std::floor(v) || std::fabs(v) > 1e9)
    return "";
  return std::to_string(static_cast<long>(v));
}
}  // namespace
using namespace detail;


Engine::Engine(Sink &sink, Callbacks callbacks) : sink_(sink), cb_(std::move(callbacks)) {
  settings_ = display_settings(nullptr);
  settings_page_ = cJSON_Parse(R"({"id": "settings", "type": "settings"})");
  info_page_ = cJSON_Parse(R"({"id": "info", "type": "system"})");
}

Engine::~Engine() {
  cJSON_Delete(settings_page_);
  cJSON_Delete(info_page_);
  cJSON_Delete(member_page_);
  cJSON_Delete(config_);
  cJSON_Delete(weather_);
  forget_group_rows();
  feed_reset();
  weather_feeds_reset();
}

/* `text` as it fits the field: cut with "..." where it is wider (the display
   would cut it off at the edge). Widths from the design's font; a character
   outside the known range counts as "?". What counts is the ink: the blank
   columns of the first character before it and of the last after it may
   stick out (a 72 px "12:33" is 164 px of advances, its ink fits 160). */
/* The font obj shows text in when it may take a smaller one: its own (the manifest's) if
   the text fits, else the next smaller of the design's text fonts -- `steps` at most --
   that it fits in, else the smallest of them. -1: obj not in the manifest. */
int Engine::font_to_fit(const std::string &page, const std::string &obj, const std::string &text, int steps) const {
  const auto p = fit_.find(page);
  if (p == fit_.end())
    return -1;
  const auto o = p->second.find(obj);
  if (o == p->second.end())
    return -1;
  int font = o->second.font;
  for (int k = 0; k < steps && font > 0 && text_width(font, text) > o->second.width; k++)
    font--;
  return font;
}

std::string Engine::fitted(const std::string &page, const std::string &obj, const std::string &text, int font) const {
  if constexpr (board::HAS_SCREEN_BUTTONS)   // drawn here, in the font that fits (S3LVGLRenderer)
    return text;
  const auto p = fit_.find(page);
  if (p == fit_.end())
    return text;
  const auto o = p->second.find(obj);
  if (o == p->second.end())
    return text;
  const auto f = fonts_.find(font < 0 ? o->second.font : font);
  if (f == fonts_.end() || f->second.widths.empty())
    return within_bytes(text, o->second.maxl);
  const FontWidths &fw = f->second;
  const auto index = [&fw](uint32_t c) { return fw.index(c); };
  const int room = o->second.width, dot = index('.');
  const int dots = 3 * fw.widths[dot] - fw.trail[dot];  // "..." up to its ink
  int used = 0, lead = 0;
  size_t cut = 0;  // the end of the last character that still leaves room for the dots
  for (size_t i = 0; i < text.size();) {
    const unsigned char b = text[i];
    const size_t n = b < 0x80 ? 1 : (b >> 5) == 6 ? 2 : (b >> 4) == 14 ? 3 : (b >> 3) == 30 ? 4 : 1;
    uint32_t c = n == 1 ? b : b & (0x7F >> n);
    for (size_t k = 1; k < n && i + k < text.size(); k++)
      c = c << 6 | (static_cast<unsigned char>(text[i + k]) & 0x3F);
    const uint32_t k = index(c);
    if (i == 0)
      lead = fw.lead[k];
    used += fw.widths[k];
    if (used - fw.trail[k] - lead > room)
      return within_bytes(text.substr(0, cut) + "...", o->second.maxl);
    if (used + dots - lead <= room)
      cut = i + n;
    i += n;
  }
  return within_bytes(text, o->second.maxl);
}

/* No more than `maxl` bytes (a field's txt_maxl; 0: no limit): else cut at a character's start, "..." after it --
   the display would cut it itself, silently and in the middle of a letter's bytes ("Frühstüc"). */
std::string Engine::within_bytes(const std::string &text, int maxl) {
  if (maxl <= 0 || static_cast<int>(text.size()) <= maxl)
    return text;
  std::string body = text;
  if (body.size() >= 3 && body.compare(body.size() - 3, 3, "...") == 0)
    body.resize(body.size() - 3);
  size_t cut = static_cast<size_t>(std::max(0, maxl - 3));
  while (cut > 0 && (static_cast<unsigned char>(body[cut]) & 0xC0) == 0x80)
    cut--;   // not inside a character
  return body.substr(0, cut) + "...";
}

/* How wide `text` is in a font of the design; a font without known widths
   (the icon font) counts its height per character. */
bool Engine::fits(const std::string &page, const std::string &obj, const std::string &text) const {
  const auto p = fit_.find(page);
  const auto o = p == fit_.end() ? decltype(p->second.end()){} : p->second.find(obj);
  if (p == fit_.end() || o == p->second.end())
    return true;
  return text_width(o->second.font, text) <= o->second.width &&
         (o->second.maxl <= 0 || static_cast<int>(text.size()) <= o->second.maxl);
}

std::pair<std::string, std::string> Engine::two_lines(const std::string &page, const std::string &first,
                                                      const std::string &text) const {
  // the longest start that fits, ending at a space where there is one
  size_t cut = 0, space = std::string::npos;
  for (size_t i = 0; i < text.size();) {
    const unsigned char b = text[i];
    const size_t n = b < 0x80 ? 1 : (b >> 5) == 6 ? 2 : (b >> 4) == 14 ? 3 : (b >> 3) == 30 ? 4 : 1;
    if (!fits(page, first, text.substr(0, i + n)))
      break;
    i += n;
    cut = i;
    if (i < text.size() && text[i] == ' ')
      space = i;
  }
  if (cut >= text.size())
    return {text, ""};
  if (space != std::string::npos && space > 0)
    cut = space;
  std::string rest = text.substr(cut);
  while (!rest.empty() && rest[0] == ' ')
    rest.erase(0, 1);
  return {text.substr(0, cut), rest};
}

uint32_t Engine::FontWidths::index(uint32_t c) const {
  if (ranges.empty())
    return c >= first && c - first < widths.size() ? c - first : '?' - first;
  uint32_t at = 0, question = 0;
  for (const auto &[from, count] : ranges) {
    if (c >= from && c - from < count)
      return at + (c - from);
    if ('?' >= from && '?' - from < count)
      question = at + ('?' - from);
    at += count;
  }
  return question;
}

int Engine::text_width(int font, const std::string &text) const {
  const auto f = fonts_.find(font);
  int w = 0;
  for (size_t i = 0; i < text.size();) {
    const unsigned char b = text[i];
    const size_t n = b < 0x80 ? 1 : (b >> 5) == 6 ? 2 : (b >> 4) == 14 ? 3 : (b >> 3) == 30 ? 4 : 1;
    uint32_t c = n == 1 ? b : b & (0x7F >> n);
    for (size_t k = 1; k < n && i + k < text.size(); k++)
      c = c << 6 | (static_cast<unsigned char>(text[i + k]) & 0x3F);
    if (f == fonts_.end() || f->second.widths.empty()) {
      w += 24;
    } else {
      w += f->second.widths[f->second.index(c)];
    }
    i += n;
  }
  return w;
}

// ------------------------------------------------------------------ setup --

bool Engine::load_design(const char *manifest_json, const char *weather_json) {
  cJSON *m = cJSON_Parse(manifest_json);
  if (!m)
    return false;
  pages_.clear();
  backgrounds_.clear();
  const cJSON *bgs = member(m, "backgrounds");
  bg_themes_.clear();
  for (const cJSON *b = cJSON_IsArray(bgs) ? bgs->child : nullptr; b; b = b->next) {
    backgrounds_[str(b, "id")] = static_cast<int>(cJSON_GetNumberValue(member(b, "pic")));
    const cJSON *t = member(b, "theme");
    Theme theme;
    theme.accent = color_of(t, "accent", theme.accent);
    theme.text = color_of(t, "text", theme.text);
    theme.dim = color_of(t, "dim", theme.dim);
    theme.tile = color_of(t, "tile", theme.tile);
    theme.tile_text = color_of(t, "tile_text", theme.tile_text);
    theme.tile_dim = color_of(t, "tile_dim", theme.tile_dim);
    theme.tile_on = color_of(t, "tile_on", theme.tile_on);
    theme.tile_on_text = color_of(t, "tile_on_text", theme.tile_on_text);
    theme.pill = color_of(t, "pill", theme.pill);
    theme.track = color_of(t, "track", theme.track);
    theme.track_on = color_of(t, "track_on", theme.track_on);
    theme.state = color_of(t, "state", theme.state);
    theme.state_on = color_of(t, "state_on", theme.state_on);
    theme.ring = flag(t, "ring");
    theme.light = flag(t, "light");
    const cJSON *pal = member(t, "palette");
    for (const cJSON *c = cJSON_IsObject(pal) ? pal->child : nullptr; c; c = c->next)
      if (const int v = color_of(pal, c->string, -1); v >= 0)
        theme.palette[c->string] = v;
    bg_themes_[str(b, "id")] = theme;
  }
  theme_vars_.clear();
  const cJSON *vars = member(m, "theme_vars");
  for (const cJSON *v = cJSON_IsArray(vars) ? vars->child : nullptr; v; v = v->next)
    if (cJSON_IsString(v))
      theme_vars_.emplace_back(v->valuestring);
  default_background_ = str(m, "default_background");
  const cJSON *pages = member(m, "pages");
  for (const cJSON *p = cJSON_IsObject(pages) ? pages->child : nullptr; p; p = p->next) {
    PageInfo info;
    info.id = static_cast<int>(cJSON_GetNumberValue(member(p, "id")));
    info.background = flag(p, "background");
    info.close = flag(p, "close");
    for (const cJSON *c = member(p, "crop") ? member(p, "crop")->child : nullptr; c; c = c->next)
      if (cJSON_IsString(c))
        info.crop.emplace_back(c->valuestring);
    pages_[p->string] = info;
  }
  /* "pictures": background -> slot -> picture -> id (boards/nspanel/nextion/assets/compose.py) */
  pictures_.clear();
  const cJSON *pics = member(m, "pictures");
  for (const cJSON *bg = cJSON_IsObject(pics) ? pics->child : nullptr; bg; bg = bg->next)
    for (const cJSON *slot = bg->child; slot; slot = slot->next)
      for (const cJSON *pic = slot->child; pic; pic = pic->next)
        if (cJSON_IsNumber(pic))
          pictures_[bg->string][std::string(slot->string) + "/" + pic->string] = pic->valueint;
  fonts_.clear();
  const cJSON *fonts = member(m, "fonts");
  for (const cJSON *f = cJSON_IsObject(fonts) ? fonts->child : nullptr; f; f = f->next) {
    FontWidths fw;
    fw.first = static_cast<uint32_t>(cJSON_GetNumberValue(member(f, "first")));
    const auto list = [f](const char *key, std::vector<uint8_t> &out) {
      const cJSON *w = member(f, key);
      for (const cJSON *e = cJSON_IsArray(w) ? w->child : nullptr; e; e = e->next)
        out.push_back(static_cast<uint8_t>(e->valueint));
    };
    list("widths", fw.widths);
    list("lead", fw.lead);
    list("trail", fw.trail);
    size_t held = 0;
    const cJSON *runs = member(f, "ranges");
    for (const cJSON *r = cJSON_IsArray(runs) ? runs->child : nullptr; r; r = r->next) {
      const auto from = static_cast<uint32_t>(cJSON_GetNumberValue(cJSON_GetArrayItem(r, 0)));
      const auto count = static_cast<uint32_t>(cJSON_GetNumberValue(cJSON_GetArrayItem(r, 1)));
      fw.ranges.emplace_back(from, count);
      held += count;
    }
    if (held != fw.widths.size())   // not matching the lists: no run is trusted
      fw.ranges.clear();
    if (fw.lead.size() != fw.widths.size() || fw.trail.size() != fw.widths.size())
      fw.lead.assign(fw.widths.size(), 0), fw.trail.assign(fw.widths.size(), 0);
    fonts_[atoi(f->string)] = std::move(fw);
  }
  units_.clear();
  const cJSON *units = member(m, "units");
  for (const cJSON *u = cJSON_IsObject(units) ? units->child : nullptr; u; u = u->next) {
    UnitPlaces p;
    p.x = cJSON_GetNumberValue(member(u, "x"));
    p.step = std::max(1, static_cast<int>(cJSON_GetNumberValue(member(u, "step"))));
    p.n = cJSON_GetNumberValue(member(u, "n"));
    p.font = cJSON_GetNumberValue(member(u, "font"));
    p.field = str(u, "field");
    p.numbers = str(u, "numbers");
    units_[u->string] = p;
  }
  const cJSON *range = member(m, "range");
  const auto number = [range](const char *key, int dflt) {
    const cJSON *v = member(range, key);
    return cJSON_IsNumber(v) ? v->valueint : dflt;
  };
  range_.step = number("step", 1);
  range_.n = number("n", 0);
  range_.font = number("font", 0);
  const cJSON *wl = member(m, "weather_line");
  const auto wnum = [wl](const char *key, int dflt) {
    const cJSON *v = member(wl, key);
    return cJSON_IsNumber(v) ? v->valueint : dflt;
  };
  weather_line_ = {wnum("x0", 0), std::max(1, wnum("step", 1)), wnum("n", 0), wnum("font", 0), wnum("high_x", 0)};
  const cJSON *sc = member(m, "screen");
  const auto snum = [sc](const char *key, int dflt) {
    const cJSON *v = member(sc, key);
    return cJSON_IsNumber(v) && v->valueint > 0 ? v->valueint : dflt;
  };
  display_size_ = {snum("w", 480), snum("h", 320), snum("visible_w", 450), snum("visible_h", 320)};
  const cJSON *dm = member(m, "dots");
  dots_max_ = cJSON_IsNumber(dm) && dm->valueint > 0 ? dm->valueint : 8;
  fit_.clear();
  const cJSON *fit = member(m, "fit");
  for (const cJSON *pg = cJSON_IsObject(fit) ? fit->child : nullptr; pg; pg = pg->next)
    for (const cJSON *o = pg->child; o; o = o->next)
      if (cJSON_GetArraySize(o) >= 2)   // [font, width, maxl]; the byte limit since design 2026-10-17
        fit_[pg->string][o->string] = {cJSON_GetArrayItem(o, 0)->valueint, cJSON_GetArrayItem(o, 1)->valueint,
                                       cJSON_GetArraySize(o) > 2 ? cJSON_GetArrayItem(o, 2)->valueint : 0};
  // the clock style's shortcut places: counted into the embedded manifest (tools/gen_display_assets.py, which leaves
  // the objects out), else from the objects (the whole manifest: the host tests)
  badge_widths_.clear();
  const cJSON *badges = member(m, "badges");
  for (const cJSON *f = cJSON_IsObject(badges) ? badges->child : nullptr; f; f = f->next)
    for (const cJSON *w = f->child; w; w = w->next)
      if (cJSON_IsNumber(w))
        badge_widths_[atoi(f->string)][w->string] = w->valueint;
  clock_places_ = cJSON_IsNumber(member(m, "clock_slots")) ? member(m, "clock_slots")->valueint : 0;
  const cJSON *clock_objects = member(member(m, "objects"), "home_clock");
  for (const cJSON *o = cJSON_IsArray(clock_objects) && !member(m, "clock_slots") ? clock_objects->child : nullptr; o;
       o = o->next)
    if (const char *n = cJSON_GetStringValue(o); n && std::strncmp(n, "slot", 4) == 0 && std::strstr(n, "_icon"))
      clock_places_++;
  boxes_.clear();
  const cJSON *boxes = member(m, "boxes");
  for (const cJSON *pg = cJSON_IsObject(boxes) ? boxes->child : nullptr; pg; pg = pg->next)
    for (const cJSON *o = pg->child; o; o = o->next)
      if (cJSON_GetArraySize(o) == 4)
        boxes_[pg->string][o->string] = {cJSON_GetArrayItem(o, 0)->valueint, cJSON_GetArrayItem(o, 1)->valueint,
                                              cJSON_GetArrayItem(o, 2)->valueint, cJSON_GetArrayItem(o, 3)->valueint};
  cJSON_Delete(m);
  cJSON_Delete(weather_);
  weather_ = cJSON_Parse(weather_json);
  update_theme();
  return weather_ != nullptr && !pages_.empty();
}

void Engine::update_theme() {
  // a background the design has not (one of the other design's): its default background's, as send_theme shows it
  auto it = bg_themes_.find(settings_.background.empty() ? default_background_ : settings_.background);
  if (it == bg_themes_.end())
    it = bg_themes_.find(default_background_);
  theme_ = it != bg_themes_.end() ? it->second : Theme{};
  // the background's palette first: a colour of the configuration's theme ("yellow") is read as it shows on it
  set_palette_overrides(theme_.palette);
  const cJSON *t = member(member(config_, "display"), "theme");
  theme_.accent = color_of(t, "accent", theme_.accent);
  theme_.text = color_of(t, "text", theme_.text);
  theme_.dim = color_of(t, "dim", theme_.dim);
  set_theme_colors(theme_.accent, theme_.text, theme_.dim);   // what "theme-accent" & co. stand for
  send_theme();
}

/* The value of one of the design's variables for its fixed colours (theme_vars_; ohpanel_hmi.py
   extra_var_values says the same for the design's start): a page's title in the text's colour on a light
   background, else in its grey. */
int Engine::theme_var(const std::string &name) const {
  if (name == "th_tile") return theme_.tile;
  if (name == "th_ttext") return theme_.tile_text;
  if (name == "th_tdim") return theme_.tile_dim;
  if (name == "th_pill") return theme_.pill;
  if (name == "th_title") return theme_.light || board::HAS_SCREEN_BUTTONS ? theme_.text : 50712;
  if (name == "th_ton") return theme_.tile_on;
  if (name == "th_tontext") return theme_.tile_on_text;
  return -1;
}

/* The theme in the display's global variables (th_accent, th_text, th_dim,
   boards/nspanel/nextion/ohpanel_hmi.py): the pages colour their fixed parts with them when
   they load, so those need no command each time. Sent again when the display
   restarts (its variables start at the design's defaults then). */
void Engine::send_theme() {
  /* The background as well (bg_pic, bg_close: boards/nspanel/nextion/ohpanel_hmi.py
     background_globals): the pages showing it take it before they draw.
     Before the start too: the boot page shows it, and its logo is the one of
     that background (draw_boot) -- with the design's default background
     under the logo of another one, it looked odd. */
  const std::string want = settings_.background.empty() ? default_background_ : settings_.background;
  const auto bg = backgrounds_.find(want) != backgrounds_.end() ? backgrounds_.find(want)
                                                                : backgrounds_.find(default_background_);
  const int pic = bg != backgrounds_.end() ? bg->second : -1, close = picture("close", "x");
  std::string v = std::to_string(theme_.accent) + "," + std::to_string(theme_.text) + "," +
                  std::to_string(theme_.dim) + "," + std::to_string(pic) + "," + std::to_string(close);
  for (const std::string &var : theme_vars_)   // the extra design's fixed colours (ohpanel_hmi.py fixed_colours)
    v += "," + std::to_string(theme_var(var));
  if (v == theme_sent_)
    return;
  const bool other_background = pic != bg_sent_;
  theme_sent_ = v;
  bg_sent_ = pic;
  send("th_accent=" + std::to_string(theme_.accent));
  send("th_text=" + std::to_string(theme_.text));
  send("th_dim=" + std::to_string(theme_.dim));
  for (const std::string &var : theme_vars_)
    if (const int c = theme_var(var); c >= 0)
      send(var + "=" + std::to_string(c));
  if (pic >= 0)
    send("bg_pic=" + std::to_string(pic));
  if (close >= 0)
    send("bg_close=" + std::to_string(close));
  if (!started_ && other_background && shown_ == "boot")
    show_physical("boot");   // the boot page on it: loaded again (its fields take the background as they load)
}

void Engine::set_config(const std::string &json) {
  drop_confirm();   // the tile it asks for may be gone
  forget_group_rows();
  feed_reset();   // its rows hold the page's icon and colours: made anew, and the list asked for again
  bindings_.clear();   // they point into the configuration going now: drawn again once the page is built anew
  weather_feeds_reset();   // the days hold the language's decimal separator, the page's icon set
  cJSON_Delete(config_);
  config_ = cJSON_ParseWithLength(json.data(), json.size());
  dated_rules_ = json.find("\"within_days\"") != std::string::npos;
  const ScreenSettings before = settings_.screen;
  settings_ = display_settings(member(config_, "display"));
  make_swipe_row();
  screen_config(before);
  const std::string notify = str(member(member(config_, "display"), "notifications"), "item");
  const std::string wake = str(member(member(config_, "display"), "notifications"), "wake_and_keep_on");
  wake_level_ = wake == "info" ? 0 : wake == "warning" ? 1 : wake == "alert" ? 2 : 3;
  if (notify != notify_item_) {
    notify_item_ = notify;
    notify_known_ = false;
  }
  const std::string open_item = str(member(member(config_, "display"), "open_page"), "item");
  if (open_item != open_item_) {
    open_item_ = open_item;
    open_known_ = false;
  }
  page_item_ = str(member(member(config_, "display"), "current_page"), "item");
  start_item_ = str(member(member(config_, "display"), "start_page"), "item");
  start_over_.clear();
  if (const std::string id = start_state_id(); !id.empty())
    start_over_ = id;   // taken as it is: what is shown is settled below
  if (settings_.sound.play_item != play_item_) {
    play_item_ = settings_.sound.play_item;
    play_known_ = false;
  }
  update_theme();
  if (status_.openhab) {
    prefetch_at_ = now_ms_ + kPrefetchDelayMs;   // a catalogue the new configuration names
    follow_relays(nullptr);   // a relay given an item whose state is known already: no state will come for it
  }
  // the page shown may be gone -- or home, taken out of the row: the start page then
  const bool home_in_row = std::find(swipe_row_.begin(), swipe_row_.end(), "home") != swipe_row_.end();
  if ((current_ != "home" && !page_config(current_)) || (current_ == "home" && !home_in_row)) {
    current_ = start_page();
    history_.clear();
  }
  if (started_)
    show_current();
}

void Engine::set_status(const PanelStatus &status) {
  const bool setup_changed = status.setup != status_.setup;
  if (status.openhab && !status_.openhab)
    prefetch_at_ = now_ms_ + kPrefetchDelayMs;   // the catalogues, once home has had its states
  status_ = status;
  if (started_ && setup_changed) {   // the setup page comes, or goes again
    show_current();
    return;
  }
  /* Not started (no network yet) and not knowing what the display shows --
     switched on with the panel, its boot page reported before anyone listened:
     the boot page asked for, so what it says gets drawn. */
  if (!started_ && shown_.empty() && expected_.empty()) {
    show_physical("boot");
    return;
  }
  if (shown_ == "boot")
    draw_boot();
  else if (home_shown())
    draw_wifi();
}

/* The WiFi icon on home: only without a connection (red, crossed out). */
void Engine::draw_wifi() {
  constexpr int kRed = 63488;
  txt("wifi", status_.wifi ? "" : icon_glyph("wifi-off"));
  num("wifi", "pco", kRed);
}

void Engine::set_relay(int index, bool on) {
  if (index < 0 || index >= relay_count())
    return;
  relays_[index] = on;
  if (home_shown())
    draw_relays();
  relay_tiles();
}

void Engine::start() {
  if (started_)
    return;
  started_ = true;
  current_ = start_page();
  history_.clear();
  send_theme();
  if (shown_ == "boot" && boot_shown_ms_ >= 0 && now_ms_ - boot_shown_ms_ < kBootPageMinMs) {
    start_at_ms_ = boot_shown_ms_ + kBootPageMinMs;   // the boot page a moment longer (idle())
    return;
  }
  show_current();
}

// ----------------------------------------------------------------- output --

/* While a notification is drawn nothing draws on the page under it; the
   display's variables and the page and brightness go through. */
void Engine::send(const std::string &command) {
  if (!link_)
    return;   // nobody to tell: drawn anew once the link is up (link_up)
  if (note_drawn_ && command.rfind("th_", 0) != 0 && command.rfind("bg_", 0) != 0 &&
      command.rfind("dim=", 0) != 0 && command.rfind("page ", 0) != 0)
    return;
  if (hold_refresh_ == 1) {   // the first change of a batch: refreshing paused before it (batch_refresh)
    hold_refresh_ = 2;
    sink_.send("ref_stop");
  }
  sink_.send(command);
}

/* `draw` with the display's refreshing paused, so that what it changes shows in one go (a tile's picture and its
   fields' colours): ref_stop before the first command it sends, ref_star after the last -- nothing when it sends
   nothing. */
void Engine::batch_refresh(const std::function<void()> &draw) {
  if (hold_refresh_) {
    draw();
    return;
  }
  hold_refresh_ = 1;
  draw();
  const bool sent = hold_refresh_ == 2;
  hold_refresh_ = 0;
  if (sent)
    send("ref_star");
  // rings asked for meanwhile: over the pictures drawn now
  std::vector<PendingRing> rings;
  rings.swap(rings_pending_);
  for (const PendingRing &r : rings)
    draw_ring(r.box, r.radius, r.colour);
}

void Engine::fill(int x, int y, int w, int h, int colour, bool over_note) {
  if (w <= 0 || h <= 0)
    return;
  const std::string c = "fill " + std::to_string(x) + "," + std::to_string(y) + "," + std::to_string(w) + "," +
                        std::to_string(h) + "," + std::to_string(colour);
  if (!over_note)
    send(c);
  else if (link_)
    sink_.send(c);
}

/* A disc: the display's own (cirs) is a polygon, flat on top, at the bottom and on the diagonals. It is drawn by rows
   instead (a run of rows as wide as each other a rectangle), the pixels within r + 0.5 of the middle one: round to the
   pixel, as wide as cirs draws it. The ESP32-S3-4848S040 draws small ones itself, smooth. */
constexpr int kRoundFrom = board::HAS_SCREEN_BUTTONS ? 12 : 0;

void Engine::disc(int x, int y, int r, int colour, bool over_note) {
  if (kRoundFrom == 0 || r >= kRoundFrom) {
    int run_y = 0, run_h = 0, run_k = -1;
    for (int dy = -r; dy <= r; dy++) {
      const int k = static_cast<int>(std::sqrt((r + 0.5) * (r + 0.5) - dy * dy));   // the row: x - k .. x + k
      if (run_h && k == run_k) {
        run_h++;
        continue;
      }
      if (run_h)
        fill(x - run_k, run_y, 2 * run_k + 1, run_h, colour, over_note);
      run_y = y + dy;
      run_h = 1;
      run_k = k;
    }
    fill(x - run_k, run_y, 2 * run_k + 1, run_h, colour, over_note);
    return;
  }
  const std::string c = "cirs " + std::to_string(x) + "," + std::to_string(y) + "," + std::to_string(r) + "," +
                        std::to_string(colour);
  if (!over_note)
    send(c);
  else if (link_)
    sink_.send(c);
}

/* Row by row from the top, each run of rows as wide as the corners leave it (as disc draws them), the middle in one:
   no bar or square shows first while it is drawn (two bars and the corners' discs did, on the cover page). */
void Engine::rounded(int x, int y, int w, int h, int r, int colour, bool over_note) {
  std::vector<std::pair<int, int>> runs;   // the top corners' rows: an inset each, how many rows have it
  for (int dy = 0; dy < r; dy++) {
    const int in = r - static_cast<int>(std::sqrt((r + 0.5) * (r + 0.5) - (r - dy) * (r - dy)));
    if (!runs.empty() && runs.back().first == in)
      runs.back().second++;
    else
      runs.emplace_back(in, 1);
  }
  int at = y;
  for (const auto &[in, rows] : runs) {
    fill(x + in, at, w - 2 * in, rows, colour, over_note);
    at += rows;
  }
  fill(x, y + r, w, h - 2 * r, colour, over_note);
  at = y + h - r;
  for (auto run = runs.rbegin(); run != runs.rend(); ++run) {   // the bottom ones mirrored
    fill(x + run->first, at, w - 2 * run->first, run->second, colour, over_note);
    at += run->second;
  }
}

/* The ring round a tile that is on (a background with "ring": White), in the accent: 4 px wide along the tile's
   edge -- the tile is its picture's box 2 px in, its corners of `radius` (generate.py wide_tile) --, row by row as
   rounded() draws, a run of rows alike in one fill (a side's straight part: two). The picture under it is drawn by
   the display when its page refreshes: this goes after that (ref_star), else the picture paints over it. */
void Engine::draw_ring(const Box &b, int radius, int colour) {
  if (colour < 0)
    colour = theme_.accent;
  constexpr int kIn = 2, kWidth = 4;
  const int ox = b.x + kIn, oy = b.y + kIn, ow = b.w - 2 * kIn, oh = b.h - 2 * kIn;
  const int ix = ox + kWidth, iy = oy + kWidth, iw = ow - 2 * kWidth, ih = oh - 2 * kWidth;
  const int ir = std::max(0, radius - kWidth);
  if (ow <= 0 || oh <= 0)
    return;
  if (hold_refresh_) {   // the pictures not drawn yet: after them (batch_refresh)
    rings_pending_.push_back({b, radius, colour});
    return;
  }
  // how far in a rounded box (h rows, corners r) starts on row dy: as rounded() and disc() round
  const auto inset = [](int r, int dy, int h) {
    const int d = dy < r ? dy : dy >= h - r ? h - 1 - dy : -1;
    return d < 0 ? 0 : r - static_cast<int>(std::sqrt((r + 0.5) * (r + 0.5) - (r - d) * (r - d)));
  };
  struct Row {
    int x1, w1, x2, w2;
    bool operator==(const Row &o) const { return x1 == o.x1 && w1 == o.w1 && x2 == o.x2 && w2 == o.w2; }
  };
  Row run{};
  int run_y = oy, run_h = 0;
  const auto flush = [&] {
    if (run_h > 0) {
      fill(run.x1, run_y, run.w1, run_h, colour);
      fill(run.x2, run_y, run.w2, run_h, colour);
    }
  };
  for (int dy = 0; dy < oh; dy++) {
    const int y = oy + dy, lo = inset(radius, dy, oh);
    Row row{ox + lo, ow - 2 * lo, 0, 0};
    if (y >= iy && y < iy + ih) {   // beside the inside: the band left and right of it
      const int li = inset(ir, y - iy, ih);
      row = {ox + lo, ix + li - (ox + lo), ix + iw - li, ox + ow - lo - (ix + iw - li)};
    }
    if (run_h > 0 && row == run) {
      run_h++;
      continue;
    }
    flush();
    run = row;
    run_y = y;
    run_h = 1;
  }
  flush();
}

/* The ring round a tile picture the manifest's "boxes" name (a page's tile, its corners in proportion to its
   size: 20 px on a 100 px tile, generate.py). */
void Engine::ring_at(const char *page, const std::string &tile, bool on, int radius) {
  if (!theme_.ring)
    return;
  const auto pg = boxes_.find(page);
  if (pg == boxes_.end())
    return;
  const auto box = pg->second.find(tile);
  if (box == pg->second.end())
    return;
  bool &drawn = rings_drawn_[std::string(page) + "/" + tile];
  if (!on && !drawn)
    return;   // nothing to take away (a page loaded anew has none: painting over does no harm)
  // the tile's corners: the button pages' tiles 20 px whatever their size, the side tiles in proportion (generate.py)
  draw_ring(box->second, radius >= 0 ? radius : static_cast<int>(std::lround(20.0 * box->second.w / 100)),
            on ? -1 : theme_.tile);
  drawn = on;
}

/* A pill's shape in `colour`: round ends (2r + 1 px across), the middle as high -- from kRoundFrom row by row from
   the top, each row across its whole width, so that no square middle shows first. */
void Engine::pill_shape(const Box &b, int colour) {
  const int r = (b.h - 1) / 2, top = b.y + (b.h - (2 * r + 1)) / 2;
  if (kRoundFrom != 0 && r < kRoundFrom) {
    fill(b.x + r, top, b.w - 2 * r, 2 * r + 1, colour);
    disc(b.x + r, top + r, r, colour);
    disc(b.x + b.w - 1 - r, top + r, r, colour);
    return;
  }
  int run_y = 0, run_h = 0, run_k = -1;
  for (int dy = -r; dy <= r; dy++) {
    const int k = static_cast<int>(std::sqrt((r + 0.5) * (r + 0.5) - dy * dy));   // the ends' row, as disc
    if (run_h && k == run_k) {
      run_h++;
      continue;
    }
    if (run_h)
      fill(b.x + r - run_k, run_y, b.w - 2 * r + 2 * run_k, run_h, colour);
    run_y = top + r + dy;
    run_h = 1;
    run_k = k;
  }
  fill(b.x + r - run_k, run_y, b.w - 2 * r + 2 * run_k, run_h, colour);
}

/* A pill: its ends discs of radius r (2r + 1 px across), the middle as high -- else the ends stand out --; the label
   drawn on it (a field's corners would stand out of it) on the pill's colour, not without a background: the font's
   smoothed edges are mixed with the background given, black would fray them. Its box as high as the text and in
   from the ends as far as the round ends leave that height (it would cut into them). */
void Engine::pill(const Box &b, int colour, int ink, const std::string &label, const std::string &glyph, int font) {
  if constexpr (board::HAS_SCREEN_BUTTONS)   // smaller rather than cut, as on the NSPanel Pro
    if (font > 0 && text_width(font, label) > b.w - (glyph.empty() ? b.h / 3 + 2 : b.h / 3 + 32))
      font--;
  const int r = (b.h - 1) / 2, top = b.y + (b.h - (2 * r + 1)) / 2, cy = top + r;
  pill_shape(b, colour);
  // a box half `h` high: in from the ends as far as the round ends (pill_shape: radius r + 0.5) are that high
  const auto in_from = [r](int h) {
    return r - static_cast<int>(std::sqrt(std::max(0.0, (r + 0.5) * (r + 0.5) - h * h)));
  };
  const int hh = std::min(font == 1 ? 9 : 11, r);   // the font's cell, 18 or 22 px
  const int inset = in_from(hh);
  const std::string bg = std::to_string(colour);
  if (glyph.empty()) {
    send("xstr " + std::to_string(b.x + inset) + "," + std::to_string(cy - hh) + "," + std::to_string(b.w - 2 * inset) +
         "," + std::to_string(2 * hh) + "," + std::to_string(font) + "," + std::to_string(ink) + "," + bg + ",1,1,1,\"" +
         nextion::quote(shorten(font, label, b.w - 2 * inset - 2, false)) +
         "\"");
    return;
  }
  // the icon (24 px font, 3 px higher: it draws its icons low in its cell) and the label, centred together
  constexpr int kIconW = 24, kGap = 6, kIconUp = 3;
  const int ih_half = std::min(12, r);   // the icon font's 24 px
  const std::string word = shorten(font, label, b.w - 2 * in_from(ih_half) - kIconW - kGap, false);
  const int tw = text_width(font, word), x = b.x + (b.w - (kIconW + kGap + tw)) / 2;
  // its box not above the pill (a low pill: raised less, its background would show over the page)
  const int iy = std::max(top, cy - ih_half - kIconUp), ih = cy + ih_half - kIconUp - iy;
  send("xstr " + std::to_string(x) + "," + std::to_string(iy) + "," + std::to_string(kIconW + kGap) + "," +
       std::to_string(ih) + ",7," + std::to_string(ink) + "," + bg + ",0,1,1,\"" + nextion::quote(glyph) + "\"");
  send("xstr " + std::to_string(x + kIconW + kGap) + "," + std::to_string(cy - hh) + "," + std::to_string(tw + 2) + "," +
       std::to_string(2 * hh) + "," + std::to_string(font) + "," + std::to_string(ink) + "," + bg + ",0,1,1,\"" +
       nextion::quote(word) + "\"");
}

void Engine::restore(int x, int y, int w, int h) {
  if (bg_sent_ >= 0 && w > 0 && h > 0)
    send("picq " + std::to_string(x) + "," + std::to_string(y) + "," + std::to_string(w) + "," + std::to_string(h) +
         "," + std::to_string(bg_sent_));
}

/* Values are only sent when they change: a Nextion object redraws on every
   assignment, even of the same text, which flickers. What a field shows
   before the first assignment since its page loaded is not known -- the
   design's text, or what was there when the page was not reloaded (the
   display outliving a restart of the panel) -- so that one is always sent,
   an empty text too. A text too wide for its field is shortened with "..."
   (the fields the manifest lists, of the page on screen), whoever writes it. */
void Engine::txt(const std::string &obj, const std::string &whole, int font) {
  const std::string text = fitted(shown_, obj, whole, font);
  const std::string key = obj + ".txt";
  const auto it = sent_.find(key);
  if (it != sent_.end() && it->second == text)
    return;
  sent_[key] = text;
  send(obj + ".txt=\"" + nextion::quote(text) + "\"");
}

void Engine::num(const std::string &obj, const char *attr, int value) {
  const std::string v = std::to_string(value);
  auto &last = sent_[obj + "." + attr];
  if (last == v)
    return;
  last = v;
  send(obj + "." + attr + "=" + v);
}

/* Back to the colour the page gave obj when it loaded (a th_* variable), if
   obj got another one since: nothing to send otherwise. */
void Engine::page_colour(const std::string &obj, int value) {
  if (sent_.count(obj + ".pco"))
    num(obj, "pco", value);
}

void Engine::vis(const std::string &obj, bool visible) {
  const std::string v = visible ? "1" : "0";
  auto &last = sent_[obj + ".vis"];
  if (last == v)
    return;
  last = v;
  send("vis " + obj + "," + v);
}

// ------------------------------------------------------------------ model --

const cJSON *Engine::page_config(const std::string &id) const {
  for (const cJSON *p = member(config_, "pages") ? member(config_, "pages")->child : nullptr; p; p = p->next)
    if (str(p, "id") == id)
      return type_of(p) == PageType::None ? nullptr : p;   // of a type the ESP32 has not (video): as if it were not there
  // the settings page is built in: always there, never configured; so is the
  // info page, which a configuration may give a title (a page "info")
  if (id == "settings")
    return settings_page_;
  if (id == "info")
    return info_page_;
  if (id == "@cover")   // a member of a cover group page (covers_event)
    return member_page_;
  return nullptr;
}

/* The design's pages are named after the page types that draw on them
   (boards/nspanel/nextion/ohpanel_hmi.py); an entity page has one per style. */
std::string Engine::template_of(const cJSON *page) const {
  const std::string type = str(page, "type");   // the design's page of the same name, but for these
  if (type_of(page) == PageType::MediaFavorites) return "buttons";   // tiles as on a button page
  if (type_of(page) == PageType::Image) return "qr";   // its title and close cross; the picture where the code goes
  if (type_of(page) == PageType::Cover && member(page, "group") && pages_.count("covers")) return "covers";   // its rows
  if (type_of(page) == PageType::Cover && member(page, "pair") && pages_.count("cover2")) return "cover2";   // two
  if (type_of(page) == PageType::Entities) {
    const std::string style = str(page, "style");
    if ((style == "cards" || style == "rows") && pages_.count("entities_" + style))
      return "entities_" + style;
  }
  return pages_.count(type) ? type : "home";
}

appoh::ItemState Engine::state_of(const cJSON *ref) const {
  appoh::ItemState s;
  const std::string item = str(ref, "item");
  if (item.empty() || !cb_.state || !cb_.state(item, s)) {
    s = appoh::ItemState{};
  }
  return s;
}

bool Engine::has_state(const cJSON *ref) const {
  appoh::ItemState s;
  const std::string item = str(ref, "item");
  return !item.empty() && cb_.state && cb_.state(item, s);
}

std::string Engine::value_of(const cJSON *ref, const cJSON *dflt, const RuleStyle *style) const {
  if (!ref)
    return {};
  if (member(ref, "text"))
    return str(ref, "text");
  if (!has_state(ref))
    return {};
  const auto from = [&](const char *key) { return member(ref, key) ? member(ref, key) : dflt ? member(dflt, key) : nullptr; };
  const cJSON *fmt = from("format"), *factor = from("factor"), *decimals = from("decimals");
  if (style && !style->format.empty())
    return format_state(state_of(ref), style->format.c_str(), settings_, style->factor);
  return format_state(state_of(ref), cJSON_IsString(fmt) ? fmt->valuestring : "", settings_,
                      cJSON_IsNumber(factor) ? factor->valuedouble : 1, cJSON_IsNumber(decimals) ? decimals->valueint : 0);
}

void Engine::number_and_unit(const cJSON *ref, std::string &number, std::string &unit,
                             const RuleStyle *style) const {
  unit.clear();
  const appoh::ItemState s = has_state(ref) ? state_of(ref) : appoh::ItemState{};
  const bool numeric = s.has_numeric && (s.type == "Quantity" || s.type == "Decimal" || s.type == "Percent");
  if (!numeric || member(ref, "format") || member(ref, "text") || (style && !style->format.empty())) {
    number = value_of(ref, nullptr, style);
    if (member(ref, "text"))   // a fixed value (a weather feed's temperature): its unit with it
      unit = str(ref, "unit");
    return;
  }
  const cJSON *d = member(ref, "decimals");
  const int decimals = cJSON_IsNumber(d) ? std::clamp(d->valueint, 0, 3) : 0;
  const cJSON *f = member(ref, "factor");
  const double factor = cJSON_IsNumber(f) ? f->valuedouble : 1;
  number = format_number(s.numeric * factor, decimals, false, settings_.decimal);
  // scaled, it is another unit: a format says which
  unit = factor == 1 ? unit_of(s) : "";
}

/* The unit right after the number: of the places one digit apart, the first
   past the number's width. */
/* A number and its unit on home (manifest "units", home_layout in
   boards/nspanel/nextion/ohpanel_hmi.py): with a unit, the number in the narrow field as wide
   as it (numbers 1..n, one digit apart) and the unit right after it (prefix
   1..n); without, the text in the wide field. A field repaints its whole box
   when its text changes, so the narrow field ends where its unit begins; and
   hiding a field repaints the background over its box, so all that go are
   hidden before the one that comes shows. */
void Engine::show_number(const std::string &prefix, bool shown, const std::string &number,
                         const std::string &unit, int colour, int blink) {
  const auto it = units_.find(prefix);
  if (it == units_.end())
    return;
  const UnitPlaces &p = it->second;
  int k = 0;  // 0: the wide field
  if (shown && !unit.empty()) {
    const int width = text_width(p.font, number);
    k = std::clamp((width + p.step - 1) / p.step, 1, std::max(1, p.n));
  }
  const auto place = [&](int j, bool visible) {
    if (j == 0) {
      vis(p.field, visible);
      if (!visible)
        anims_.erase(p.field);  // blinking stops with it
    } else {
      vis(p.numbers + std::to_string(j), visible);
      vis(prefix + std::to_string(j), visible);
      if (!visible) {
        anims_.erase(p.numbers + std::to_string(j));
        anims_.erase(prefix + std::to_string(j));
      }
    }
  };
  // a rule's colour, else the page's (the number th_text, its unit th_dim); blinking with it
  const auto put = [&](const std::string &obj, const std::string &text, int page) {
    if (colour >= 0)
      num(obj, "pco", colour);
    else
      page_colour(obj, page);
    show_text(obj, text, blink);
  };
  for (int j = 0; j <= p.n; j++)
    if (j != k || !shown)
      place(j, false);
  if (!shown)
    return;
  if (k == 0) {
    put(p.field, number, theme_.text);
  } else {
    put(p.numbers + std::to_string(k), number, theme_.text);
    put(prefix + std::to_string(k), unit, theme_.dim);
  }
  place(k, true);
}

/* Today's high and low under the outdoor temperature: "↑22° ↓9°", the high first as on the weather page (forum
   #182) (home_page in boards/nspanel/nextion/ohpanel_hmi.py, manifest "range"). The design names its fields for
   the old order, low first: the first value goes in the field as wide as it (low1..n, half digits, its arrow
   low_arrow), the second's arrow and value right after it (high_arrowN/highN, the same place; place 0, at the
   first's own place, for a second without a first). The firmware writes the arrows, so a design of before
   0.27.6 shows the new order too. Fields that go are hidden first: hiding repaints the background over a
   field's box. */
void Engine::draw_range(const cJSON *home) {
  const cJSON *hi = home_weather(home, "outdoor_high"), *lo = home_weather(home, "outdoor_low");
  const auto text = [this](const cJSON *ref) {
    std::string number, unit;
    number_and_unit(ref, number, unit);
    return number + degrees_only(unit);
  };
  static const std::string kUp = "\xEF\xA6\xB1", kDown = "\xEF\xA6\xB2";   // MDI arrow-up-thin / arrow-down-thin
  // the first value and the second: the high, then the low (a low alone at place 0, in front)
  const cJSON *first = hi, *second = lo;
  const std::string a = first ? text(first) : "", b = second ? text(second) : "";
  const int n = std::max(1, range_.n), step = std::max(1, range_.step);
  const int k = first ? std::clamp((text_width(range_.font, a) + step - 1) / step, 1, n) : 0;
  const auto at = [](const char *part, int j) { return std::string(part) + std::to_string(j); };
  if (!first)
    vis("low_arrow", false);
  for (int j = 0; j <= n; j++) {
    if (j && (!first || j != k))
      vis(at("low", j), false);
    if (!second || j != k) {
      vis(at("high_arrow", j), false);
      vis(at("high", j), false);
    }
  }
  if (first) {
    txt("low_arrow", kUp);
    txt(at("low", k), a);
    vis("low_arrow", true);
    vis(at("low", k), true);
  }
  if (second) {
    txt(at("high_arrow", k), kDown);
    txt(at("high", k), b);
    vis(at("high_arrow", k), true);
    vis(at("high", k), true);
  }
}

/* A temperature in the weather block as weather apps show it: "°" without
   the scale ("°C" -> "°"); any other unit as it is, after a space. */
std::string Engine::degrees_only(const std::string &unit) {
  if (unit.rfind("°", 0) == 0)
    return "°";
  return unit.empty() ? unit : " " + unit;
}

/* Whether ref's item is on: the states its "on" names (a state or a list,
   e.g. "PLAYING" of a player's String item), a number beyond a limit
   ({"above": 7}, "below", "at_least", "at_most") or a date near ({"within_days": 1, "from"?, "until"?}) -- as a
   rule's condition (rule_matches) --, or else ON, OPEN, PLAY or a number above 0. */
bool Engine::on(const cJSON *ref) const {
  if (!has_state(ref))
    return false;
  const appoh::ItemState s = state_of(ref);
  const cJSON *want = member(ref, "on");
  if (cJSON_IsObject(want))   // a number beyond a limit ({"above": 7}), a date near ({"within_days": 1}): as a rule's
    return rule_matches(want, s, now_);
  if (cJSON_IsString(want))
    return s.state == want->valuestring;
  if (cJSON_IsArray(want)) {
    for (const cJSON *e = want->child; e; e = e->next)
      if (cJSON_IsString(e) && s.state == e->valuestring)
        return true;
    return false;
  }
  return is_on(s);
}

/* The command that flips an item: ON or OFF for the types that take them
   (Switch, Dimmer, Color), decided by the state the panel knows -- explicit,
   so it also works on an item without a binding, where openHAB has nothing
   to resolve a TOGGLE against. TOGGLE only when the state is unknown or the
   type takes neither. */
/* Whether a status icon or shortcut shows: "show" says when, by default while
   its item is on, always without one. */
bool Engine::shown(const cJSON *indicator) const {
  if (!visible(indicator))
    return false;
  return str(indicator, "show", member(indicator, "item") ? "when_on" : "always") == "always" || on(indicator);
}

/* Another item's state, for a rule or a "visible" that names one. */
std::function<bool(const std::string &, appoh::ItemState &)> Engine::lookup() const {
  return [this](const std::string &item, appoh::ItemState &out) { return cb_.state && cb_.state(item, out); };
}

bool Engine::visible(const cJSON *ref) const {
  const cJSON *v = member(ref, "visible");
  if (!cJSON_IsObject(v))
    return true;
  appoh::ItemState st;
  if (!cb_.state || !cb_.state(str(v, "item"), st) || st.undefined())
    return false;   // not known (yet): hidden, as a sitemap's
  for (const char *k : {"equals", "above", "below", "at_most", "at_least", "within_days"})
    if (member(v, k))
      return rule_matches(v, st, now_, member(ref, "meta"), lookup());
  return is_on(st);
}

std::string Engine::toggle_command(const cJSON *ref) const {
  if (!has_state(ref))
    return "TOGGLE";
  const appoh::ItemState s = state_of(ref);
  if (s.type == "OnOff" || s.type == "Percent" || s.type == "HSB")
    return is_on(s) ? "OFF" : "ON";
  return "TOGGLE";
}

/* The picture for `name` in a slot, in the variant of the background in use
   (the display has no transparency, see boards/nspanel/nextion/assets/compose.py); -1 if the
   design has none. */
int Engine::picture(const std::string &slot, const std::string &name) const {
  auto bg = pictures_.find(settings_.background.empty() ? default_background_ : settings_.background);
  if (bg == pictures_.end())
    bg = pictures_.find(default_background_);
  if (bg == pictures_.end())
    return -1;
  const auto it = bg->second.find(slot + "/" + name);
  return it == bg->second.end() ? -1 : it->second;
}

/* The weather icon for the condition code in `ref`'s item, from the icon set
   it names (shared/design/weather-icons.json: code -> icon name). A code
   the set does not have as it is, but as a whole number ("3.0" from a Number item,
   " 3"), counts as that number ("3"): a WMO code of Open-Meteo showed N/A. */
std::string Engine::weather_icon(const cJSON *ref) const {
  const cJSON *set = member(weather_, str(ref, "codes", "openweathermap").c_str());
  if (!set)
    return "";
  std::string name = str(set, "default");
  if (member(ref, "code") || has_state(ref)) {   // a fixed code (a weather feed's day), or the item's
    const cJSON *codes = member(set, "codes");
    const std::string state = member(ref, "code") ? str(ref, "code") : state_of(ref).state;
    const cJSON *icon = member(codes, state.c_str());
    if (!cJSON_IsString(icon))
      if (const std::string whole = whole_number(state); !whole.empty())
        icon = member(codes, whole.c_str());
    if (cJSON_IsString(icon))
      name = icon->valuestring;
  }
  return name;
}

int Engine::weather_pic(const cJSON *ref, const char *slot) const {
  const std::string name = weather_icon(ref);
  return name.empty() ? -1 : picture(slot, name);
}

std::string Engine::glyph(const cJSON *obj, const char *key) const {
  const cJSON *v = member(obj, key);
  // a list of icons (an indicator's animation): its first
  const char *first = cJSON_IsArray(v) ? cJSON_GetStringValue(cJSON_GetArrayItem(v, 0)) : nullptr;
  return icon_glyph(icon_name(obj, first ? first : str(obj, key)).c_str());
}

std::string Engine::icon_name(const cJSON *ref, const std::string &name) const {
  if (name != "openhab")
    return name;
  std::string category = str(ref, "category");   // a group member's, from the group's list
  if (!member(ref, "category") && cb_.category)
    cb_.category(str(ref, "item"), category);
  if (category.empty())
    return {};
  if (!has_state(ref))
    return oh_icon(category, nullptr);
  const appoh::ItemState st = state_of(ref);
  return oh_icon(category, &st);
}

/* An indicator's icon in obj: one, or a list of them shown in turn every
   "interval" ms (animate(); a playing speaker's waves, say). */
/* What the first matching rule of `ref`'s value_style (or `rules`) sets for
   its item's state; nothing without a state. */
RuleStyle Engine::style_of(const cJSON *ref, const cJSON *rules) const {
  const cJSON *list = member(ref, "value_style") ? member(ref, "value_style") : rules;
  if (!list)
    return {};
  appoh::ItemState own;
  if (has_state(ref)) {
    own = state_of(ref);
  } else {   // no state of its own: only rules that name an item of their own can match
    bool other = false;
    for (const cJSON *r = cJSON_IsArray(list) ? list->child : nullptr; r && !other; r = r->next)
      other = member(r, "item") != nullptr;
    if (!other)
      return {};
  }
  return rule_style(list, own, now_, member(ref, "meta"), lookup());   // a group member's metadata: its "@key"s
}

/* Frames shown in turn in obj, interval_ms each (one: just shown); one that
   goes on with the same frames goes on where it is. */
void Engine::show_frames(const std::string &obj, std::vector<std::string> frames, int interval_ms) {
  if (frames.size() < 2) {
    anims_.erase(obj);
    txt(obj, frames.empty() ? "" : frames[0]);
    return;
  }
  const auto old = anims_.find(obj);
  if (old != anims_.end() && old->second.frames == frames) {
    old->second.interval_ms = interval_ms;
    return;
  }
  Animation a;
  a.frames = std::move(frames);
  a.interval_ms = interval_ms;
  txt(obj, a.frames[0]);
  anims_[obj] = std::move(a);
}

/* A text, blinking (shown and gone, blink_ms each) when a rule says so. */
void Engine::show_text(const std::string &obj, const std::string &text, int blink_ms) {
  if (blink_ms > 0 && !text.empty())
    show_frames(obj, {text, ""}, std::clamp(blink_ms, 200, 2000));
  else
    show_frames(obj, {text}, 0);
}

/* An indicator's icon in obj, in `colour` -- one, or a list of them shown in
   turn every "interval" ms; blinking with "blink". A matching rule of its
   value_style may set another icon, colour and blinking. */
void Engine::show_icon(const std::string &obj, const cJSON *ref, int colour) {
  const RuleStyle style = style_of(ref);
  const cJSON *icon = member(ref, "icon");
  std::vector<std::string> frames;
  int interval = 500;
  if (!style.icon.empty()) {
    frames = {icon_glyph(style.icon.c_str())};
  } else if (cJSON_IsArray(icon) && cJSON_GetArraySize(icon) >= 2) {
    for (const cJSON *e = icon->child; e; e = e->next)
      frames.push_back(icon_glyph(cJSON_GetStringValue(e) ? e->valuestring : ""));
    const cJSON *iv = member(ref, "interval");
    interval = cJSON_IsNumber(iv) ? std::clamp(iv->valueint, 200, 5000) : 500;
  } else {
    frames = {glyph(ref)};
  }
  const cJSON *b = member(ref, "blink");
  const int blink = style.blink > 0 ? style.blink : cJSON_IsNumber(b) ? b->valueint : 0;
  if (frames.size() == 1 && blink > 0) {
    frames.push_back("");
    interval = std::clamp(blink, 200, 2000);
  }
  show_frames(obj, std::move(frames), interval);
  num(obj, "pco", style.color >= 0 ? style.color : colour);
}

void Engine::animate(int64_t now_ms) {
  if (shown_.empty())   // the display away: nothing (a command in an upload breaks it)
    return;
  for (auto &[obj, a] : anims_) {
    if (a.next_ms < 0 || now_ms - a.next_ms > 5000) {   // just started, or a long pause: from now
      a.next_ms = now_ms + a.interval_ms;
      continue;
    }
    if (now_ms < a.next_ms)
      continue;
    a.at = (a.at + 1) % a.frames.size();
    txt(obj, a.frames[a.at]);
    a.next_ms += a.interval_ms;
  }
}

/* Remembers what to redraw when the item of `ref` changes, and draws it now. */
void Engine::bind(const cJSON *ref, std::function<void()> draw) {
  const std::string item = str(ref, "item");
  std::vector<std::string> items;
  if (!item.empty())
    items.push_back(item);
  // the other items its rules and its "visible" name: a change of theirs draws it again too
  const cJSON *rules = member(ref, "value_style");
  for (const cJSON *r = cJSON_IsArray(rules) ? rules->child : nullptr; r; r = r->next)
    if (const std::string other = str(r, "item"); !other.empty())
      items.push_back(other);
  if (const std::string other = str(member(ref, "visible"), "item"); !other.empty())
    items.push_back(other);
  std::sort(items.begin(), items.end());
  items.erase(std::unique(items.begin(), items.end()), items.end());
  for (const std::string &i : items)
    bindings_.push_back({i, draw});
  draw();
}

// ------------------------------------------------------------- navigation --

void Engine::show_physical(const std::string &wanted) {
  const std::string name = status_.setup ? "boot" : wanted;  // the setup page stays while it is wanted
  const auto it = pages_.find(name);
  if (it == pages_.end())
    return;
  expected_ = name;
  // what was still to be drawn belongs to the page going: on the next it would land wherever it lands
  logo_queue_.clear();
  cover_job_.reset();
  anims_.clear();   // their frames too: until the display reports the next page they went to its objects (0x1A)
  // and the states drawn on the page going: a state coming before the next page has loaded drew there (home's
  // upright labels, written straight onto the screen, over the next page); the next page binds its own as it loads
  bindings_.clear();
  // the start page (not home) has no close cross: the page hides it as it loads (ohpanel_hmi.py no_close_on_start)
  const cJSON *cfg = current_ == "home" ? nullptr : page_config(current_);
  const bool no_close = cfg && current_ == start_page() && name == template_of(cfg);
  if (no_close != no_close_sent_) {
    no_close_sent_ = no_close;
    send(std::string("no_close=") + (no_close ? "1" : "0"));
  }
  if (note_drawn_ && link_)
    sink_.send("sendxy=0");   // the card goes with the page: touches report as the next page's again (the black page too)
  if (confirm_ && confirm_->drawn) {   // the question likewise: drawn again (sendxy with it) if it is wanted still
    confirm_->drawn = false;
    if (link_ && !note_drawn_)
      sink_.send("sendxy=0");
  }
  send("page " + std::to_string(it->second.id));
  note_drawn_ = false;
  report_page(name);
}

/* display.current_page: the page now on screen to openHAB, as a command (a rule's "received command" sees each
   opening), only when it is another one than last time: drawn again (a configuration saved) it is not sent. The
   screen off (the black page) sends nothing; woken, the page is sent again. The boot and setup pages are none. */
void Engine::report_page(const std::string &shown) {
  if (shown == "blank") {
    page_sent_.clear();
    return;
  }
  if (!started_ || shown == "boot" || current_ == page_sent_)
    return;
  page_sent_ = current_;
  if (!page_item_.empty() && cb_.command && status_.openhab)
    cb_.command(page_item_, current_);
}

void Engine::open(const std::string &id, bool remember, bool last_sheet) {
  const cJSON *page = id == "home" ? nullptr : page_config(id);
  if (id != "home" && !page)
    return;
  drop_confirm();   // another page: the question goes unanswered
  if (remember && id != current_)
    history_.push_back(current_);
  if (id == start_page())
    history_.clear();
  current_ = id;
  feed_reset();   // a feed's list is asked for as its page opens
  // "only_on": the members on as the page opens (rows_of), so that a tile stays where it is while the page shows
  if (const auto it = group_rows_.find(id); it != group_rows_.end() && flag(page, "only_on")) {
    cJSON_Delete(it->second);
    group_rows_.erase(it);
  }
  sheet_ = last_sheet ? std::max(0, sheets_of(page) - 1) : 0;   // a swipe back: where it ends
  light_view_ = 0;
  cover2_pick_ = 1;   // both
  cover2_dragging_ = -1;
  cover2_held_ = -1;
  station_sheet_ = 0;
  favorites_asked_ = false;
  group_asked_ = false;
  labels_asked_ = false;
  show_physical(page ? template_of(page) : home_page());
}

void Engine::back() {
  std::string target = start_page();
  while (!history_.empty()) {
    target = history_.back();
    history_.pop_back();
    if (target == "home" || page_config(target))
      break;
    target = start_page();
  }
  open(target, false);
}

std::string Engine::picture_key() const {
  const cJSON *page = current_ == "home" ? nullptr : page_config(current_);
  if (asleep_ || confirm_ || note_drawn_ || shown_ != (page ? template_of(page) : home_page()))
    return "";
  return current_ + "#" + std::to_string(type_of(page) == PageType::MediaFavorites ? station_sheet_ : sheet_);
}

std::string Engine::going_to() const {
  const cJSON *page = current_ == "home" ? nullptr : page_config(current_);
  if (asleep_ || confirm_ || note_ || expected_.empty() || expected_ != (page ? template_of(page) : home_page()))
    return "";
  return current_ + "#" + std::to_string(type_of(page) == PageType::MediaFavorites ? station_sheet_ : sheet_);
}

bool Engine::row_has(const std::string &key) const {
  const std::vector<std::string> &row = swipe_row();
  return std::find(row.begin(), row.end(), key.substr(0, key.rfind('#'))) != row.end();
}

std::string Engine::group_of(const std::string &key) const {
  return str(page_config(key.substr(0, key.rfind('#'))), "group");
}

std::string Engine::beside(bool forward) {   // as swipe() goes
  if (picture_key().empty() || (shown_ == "thermostat" && !thermo_swiped_ && now_ms_ - thermo_drag_.since_ms < 1000) ||
      ((shown_ == "cover" || shown_ == "cover2") && now_ms_ - cover_drag_.since_ms < 1000))
    return "";
  return next_to(picture_key(), forward);
}

std::string Engine::next_to(const std::string &key, bool forward) {
  const size_t mark = key.rfind('#');
  const std::string from = key.substr(0, mark);
  const cJSON *page = from == "home" ? nullptr : page_config(from);
  const bool stations = type_of(page) == PageType::MediaFavorites;
  const int sheets = stations ? (static_cast<int>(stations_of(page).size()) + tiles_per_sheet() - 1) / tiles_per_sheet() : sheets_of(page);
  const int next = (mark == std::string::npos ? 0 : std::atoi(key.c_str() + mark + 1)) + (forward ? 1 : -1);
  if (next >= 0 && next < sheets)
    return from + "#" + std::to_string(next);
  const std::vector<std::string> &row = swipe_row();
  const auto it = std::find(row.begin(), row.end(), from);
  if (stations || it == row.end() || row.size() < 2)
    return "";
  const size_t n = row.size(), at = static_cast<size_t>(it - row.begin());
  const std::string &id = row[(at + (forward ? 1 : n - 1)) % n];
  const int last = forward || id == "home" ? 0 : std::max(0, sheets_of(page_config(id)) - 1);
  return id + "#" + std::to_string(last);
}

/* The pages a page's tiles, buttons and icons lead to. */
static void links_of(const cJSON *at, std::vector<std::string> &out) {
  for (const cJSON *e = at ? at->child : nullptr; e; e = e->next) {
    if (cJSON_IsString(e) && e->string && (!std::strcmp(e->string, "open") || !std::strcmp(e->string, "weather_page")))
      out.push_back(e->valuestring);
    links_of(e, out);
  }
}

std::vector<std::string> Engine::around(const std::string &key, size_t &near, size_t &links) {
  std::vector<std::string> out;
  const auto add = [&](const std::string &other) {
    if (!other.empty() && other != key && std::find(out.begin(), out.end(), other) == out.end())
      out.push_back(other);
  };
  add(next_to(key, true));
  add(next_to(key, false));
  const size_t mark = key.rfind('#');
  const std::string from = key.substr(0, mark);
  const int sheet = mark == std::string::npos ? 0 : std::atoi(key.c_str() + mark + 1);
  const std::vector<std::string> &row = swipe_row();
  const auto it = std::find(row.begin(), row.end(), from);
  if (it == row.end())
    add((history_.empty() ? start_page() : history_.back()) + "#0");   // as back() goes
  const cJSON *page = from == "home" ? nullptr : page_config(from);
  if (type_of(page) != PageType::MediaFavorites)
    for (int d = 1, n = sheets_of(page); d < n; d++)
      for (const int other : {sheet + d, sheet - d})
        if (other >= 0 && other < n)
          add(from + "#" + std::to_string(other));
  near = out.size();
  const size_t n = row.size(), at = it == row.end() ? 0 : static_cast<size_t>(it - row.begin());
  for (size_t d = 1; d <= n / 2; d++) {
    const std::string &back = row[(at + n - d) % n];
    add(row[(at + d) % n] + "#0");
    add(back + "#" + std::to_string(back == "home" ? 0 : sheets_of(page_config(back)) - 1));   // where a swipe back ends
  }
  links = out.size();
  std::vector<std::string> ids;
  links_of(from == "home" ? member(config_, "home") : page, ids);
  for (const std::string &id : ids)
    if (page_config(id))
      add(id + "#0");
  return out;
}

void Engine::take_over(const Engine &seen) {
  std::copy(std::begin(seen.relays_), std::end(seen.relays_), relays_);
  hint_ = seen.hint_;
  stations_heard_ = seen.stations_heard_;
  station_logos_ = seen.station_logos_;
  cover_ = seen.cover_;   // the photo itself is shared
  cover_before_ = seen.cover_before_;
  cover_asked_ = seen.cover_asked_;
  cover_asked_reveal_ = seen.cover_asked_reveal_;
  image_gen_ = seen.image_gen_;
  image_loaded_ms_ = now_ms_;   // the one there is, however old
  bindings_.clear();   // they hold the rows
  forget_group_rows();
  weather_feeds_reset();
}

void Engine::finish_unseen() {
  meridiem_tick();
  for (int guard = 0; guard < 500 && !logo_queue_.empty(); guard++)
    draw_next_logo();
  draw_art_step();
  draw_image_step();
}

uint32_t Engine::relays_on() const {
  uint32_t on = 0;
  for (size_t i = 0; i < std::size(relays_); i++)
    on |= static_cast<uint32_t>(relays_[i]) << i;
  return on;
}

void Engine::show_unseen(const std::string &key) {
  const size_t mark = key.rfind('#');
  const std::string id = key.substr(0, mark);
  start_over_ = start_state_id();   // the start page has no close cross
  open(id, false);
  if (current_ == id && mark != std::string::npos)   // drawn once the display reports the page
    (type_of(page_config(id)) == PageType::MediaFavorites ? station_sheet_ : sheet_) = std::atoi(key.c_str() + mark + 1);
}

/* left/right walk the configured row -- or the sheets of a long entity list (not in the row). */
void Engine::swipe(const std::string &direction) {
  const cJSON *page = current_ == "home" ? nullptr : page_config(current_);
  if (((shown_ == "cover" || shown_ == "cover2") && now_ms_ - cover_drag_.since_ms < 1000) ||
      (shown_ == "thermostat" && !thermo_swiped_ && now_ms_ - thermo_drag_.since_ms < 1000))
    return;   // a finger moving on the cover's drawing, on the thermostat's ring (not off it sideways): not a swipe
  const std::vector<std::string> &row = swipe_row();
  if (const int sheets = sheets_of(page); sheets > 1 && (direction == "left" || direction == "right")) {
    // the finger moving left brings the next sheet (rows, a day), as the next page in the row; past the last (the
    // first) one, a page in the row goes on to the next page (the one before, on its last sheet)
    const int next = sheet_ + (direction == "left" ? 1 : -1);
    if (next >= 0 && next < sheets) {
      sheet_ = next;
      show_physical(template_of(page));
      return;
    }
  }
  if (type_of(page) == PageType::MediaFavorites) {   // sheets of stations: the finger moving left or up brings the next
    const int count = static_cast<int>(stations_of(page).size());
    const int sheets = std::max(1, (count + tiles_per_sheet() - 1) / tiles_per_sheet());
    const int next = station_sheet_ + (direction == "left" || direction == "up" ? 1 : -1);
    if (next >= 0 && next < sheets) {
      station_sheet_ = next;
      show_physical(template_of(page));
    }
    return;
  }
  if (direction != "left" && direction != "right")
    return;
  const int n = static_cast<int>(row.size());
  const auto it = std::find(row.begin(), row.end(), current_);
  if (it == row.end() || n < 2)
    return;
  // the finger moving left brings the next page in, as on a phone
  const int at = static_cast<int>(it - row.begin());
  fade_to(row[(at + (direction == "left" ? 1 : n - 1)) % n], direction == "right");
}

/* A hardware button's "open": "next" / "previous": the next page in the swipe row, or the one before, as a swipe
   brings it (on its first sheet: a page's sheets are the finger's); from a page not in the row its first page (the
   last). A screen that is off is only woken, on the start page as by a touch: one presses it to look. */
void Engine::step_row(bool forward) {
  touched_ms_ = now_ms_;
  if (asleep_)
    return;   // screen_tick wakes it
  const std::vector<std::string> &row = swipe_row();
  const int n = static_cast<int>(row.size());
  if (n < 2)
    return;
  const std::string &from = fade_.phase == 1 ? fade_.target : current_;   // a fade under way: on from where it lands
  const auto it = std::find(row.begin(), row.end(), from);
  const std::string &to = it == row.end() ? row[forward ? 0 : n - 1]
                                          : row[(static_cast<int>(it - row.begin()) + (forward ? 1 : n - 1)) % n];
  if (fade_.phase == 1)
    fade_.target = to;
  else if (to != current_)
    fade_to(to, false);
}

bool Engine::in_swipe_row() const {
  return swipe_row_.size() > 1 && std::find(swipe_row_.begin(), swipe_row_.end(), current_) != swipe_row_.end();
}

std::string Engine::sheet_dots(int sheets, int at) const {
  std::string dots;
  for (int k = 0; k < sheets; k++)
    dots += icon_glyph(k == at ? "circle-medium" : "circle-small");
  return dots;
}

int Engine::sheets_of(const cJSON *page) {
  if (type_of(page) == PageType::Weather)
    return std::max(1, static_cast<int>(days_of(page).size()));
  if (type_of(page) == PageType::Cover && member(page, "group"))   // the group's rows, the whole group first
    return std::max(1, (static_cast<int>(cover_rows(page).size()) + cover_rows_per_sheet(page) - 1) /
                           cover_rows_per_sheet(page));
  if (type_of(page) == PageType::Entities || (type_of(page) == PageType::Buttons && member(page, "group"))) {
    const cJSON *rows = rows_of(page);
    const int count = cJSON_IsArray(rows) ? cJSON_GetArraySize(rows) : 0;
    const int per = rows_per_sheet(page);
    return std::max(1, (count + per - 1) / per);
  }
  if constexpr (board::HAS_SCREEN_BUTTONS)   // its own buttons: more than its tiles on further sheets
    if (type_of(page) == PageType::Buttons)
      return std::max(1, (cJSON_GetArraySize(member(page, "buttons")) + tiles_per_sheet() - 1) / tiles_per_sheet());
  return 1;
}

/* The swipe's page change, softened: the backlight down in a few steps, the
   page, and once it has loaded and been drawn, up again -- the display cannot
   move a page, and this hides its drawing line by line. The steps go out
   from idle(), one every fade_step_ms_; the brightness in use (level_) stays
   what screen_tick() keeps -- the steps are sent past it. */
namespace {
constexpr int kFadeSteps = 4;
constexpr int64_t kFadeWaitMs = 1500;   // the page not there by then: the light back anyway
}  // namespace

void Engine::fade_to(const std::string &id, bool last_sheet) {
  // display.page_fade: so long each way, in kFadeSteps steps
  fade_step_ms_ = board::HAS_PAGE_SLIDE ? 0 : settings_.page_fade / kFadeSteps;
  if (fade_step_ms_ <= 0 || level_ <= 0 || asleep_) {
    open(id, false, last_sheet);
    return;
  }
  fade_ = Fade{1, 0, now_ms_ - fade_step_ms_, id, last_sheet};   // the first step at once
  fade_tick();
}

void Engine::fade_tick() {
  if (!fade_.phase || now_ms_ - fade_.at < fade_step_ms_)
    return;
  const int full = std::max(level_, 0);
  if (fade_.phase == 1) {
    fade_.at = now_ms_;
    fade_.step++;
    send("dim=" + std::to_string(full * (kFadeSteps - fade_.step) / kFadeSteps));
    if (fade_.step >= kFadeSteps) {
      fade_.phase = 2;
      open(fade_.target, false, fade_.last_sheet);
    }
  } else if (fade_.phase == 2) {
    if (now_ms_ - fade_.at >= kFadeWaitMs) {   // never loaded: back to the brightness in use
      send("dim=" + std::to_string(full));
      fade_ = Fade{};
    }
  } else if (fade_.phase == 3) {
    fade_.at = now_ms_;
    fade_.step++;
    send("dim=" + std::to_string(full * fade_.step / kFadeSteps));
    if (fade_.step >= kFadeSteps)
      fade_ = Fade{};
  }
}

/* The pages reached by swiping, in the configuration's order ("swipe"), made once a configuration: home, if it names
   it, and pages of the types that may be in it -- buttons, entities, weather, QR, info (the configuration checks
   that too, Schema); the others open from a tile or a shortcut. Its first is the start page (start_page()); none
   (no row): home alone. */
bool Engine::startable(const std::string &id) const {
  // the same types as the configuration's check (panel/Schema.cpp swipe_type: another component)
  const PageType type = type_of(page_config(id));
  return id == "home" || type == PageType::Buttons || type == PageType::Entities || type == PageType::Weather ||
         type == PageType::Qr || type == PageType::System || type == PageType::Thermostat ||
         type == PageType::Keypad || type == PageType::Image;
}

void Engine::make_swipe_row() {
  swipe_row_.clear();
  const cJSON *list = member(config_, "swipe");
  for (const cJSON *e = cJSON_IsArray(list) ? list->child : nullptr; e; e = e->next) {
    if (!cJSON_IsString(e) || std::find(swipe_row_.begin(), swipe_row_.end(), e->valuestring) != swipe_row_.end())
      continue;
    if (startable(e->valuestring))
      swipe_row_.push_back(e->valuestring);
  }
  if (swipe_row_.empty())
    swipe_row_.push_back("home");
}

void Engine::on_page_loaded(const std::string &name) {
  shown_ = name;
  slider_moved_ms_ = -100000;   // a page anew: no finger on its slider
  slider_resync_ = false;
  slider_left_ = -1;
  cover_drag_.clear();
  thermo_sent_.clear();
  mode_tapped_.clear();
  button_lit_.clear();
  note_drawn_ = false;  // the page covers it
  sent_.clear();
  drawn_.clear();
  rings_drawn_.clear();
  logo_queue_.clear();
  cover_job_.reset();
  bindings_.clear();
  anims_.clear();
  if (name == "boot") {
    // The boot page while another one is on its way (asked for since): gone
    // before anything drawn on it arrives -- it does not count as shown
    // (set_status would draw on it)
    if (expected_.empty() || expected_ == "boot") {
      expected_.clear();
      if (!started_)
        boot_shown_ms_ = now_ms_;
      draw_boot();
    } else {
      shown_.clear();
    }
    // a started panel goes to its page -- unless the boot page is what it wants (the setup hotspot opened
    // by hand): asked for again, it loaded again and again, flickering
    if (started_ && !status_.setup && expected_ != "boot")
      show_current();
    return;
  }
  if (name == "blank") {  // the black page of the night: nothing on it
    expected_.clear();
    feed_.asked = false;   // woken, a feed's list is asked for again
    labels_asked_ = false; // ... and the rows' labels, if old
    return;
  }
  if (!started_ && name != expected_) {
    // The display moved by itself before the panel started (its own program
    // going home, say): back to the boot page -- home would show what is not
    // there yet, the crossed-out WiFi icon first.
    show_physical("boot");
    return;
  }
  if (name != expected_) {
    // The display moved by itself (to home, e.g. after its own restart): the start page
    if (name == "home") {
      current_ = start_page();
      history_.clear();
      if (current_ != "home") {
        show_current();
        return;
      }
    } else {
      return;  // a page this firmware does not drive (settings)
    }
  }
  expected_.clear();
  render();
  if (fade_.phase == 2) {   // the swipe's page there: the light up again (fade_tick)
    fade_.phase = 3;
    fade_.step = 0;
    fade_.at = now_ms_;
  }
  draw_note();
}

/* The busy indicator's dots (boards/nspanel/nextion/ohpanel_hmi.py busy_indicator); sent as
   they are, past the cache: "vis 255,1" shows them too. */
void Engine::hide_busy() {
  for (const char *dot : {"busy1", "busy2", "busy3"})
    send(std::string("vis ") + dot + ",0");
}

/* The display shows nothing of ours (it restarts, or is being rewritten):
   nothing is drawn until it reports a page again -- the bindings would write to
   objects of a page it does not show. */
void Engine::display_away() {
  level_ = -1;  // a display that restarts comes back at its own brightness
  anims_.clear();
  shown_.clear();
  expected_.clear();
  sent_.clear();
  drawn_.clear();
  rings_drawn_.clear();
  logo_queue_.clear();
  cover_job_.reset();
  bindings_.clear();
  theme_sent_.clear();
  bg_sent_ = -1;
}

void Engine::link_down() {
  link_ = false;
  display_away();
}

/* The display found (at the start, after it restarted or was rewritten):
   whatever it shows, the theme and the page it should show -- the boot page
   until the panel has started. */
void Engine::link_up() {
  display_away();
  link_ = true;
  no_close_sent_ = false;   // a display (re)started: its no_close is 0 again
  send_theme();
  if (started_)
    show_current();
  else
    show_physical("boot");
}

void Engine::render() {
  if (confirm_ && shown_ == "qr") {   // a tile's question over its page
    draw_confirm();
    return;
  }
  if (shown_ == "volpage") {   // the media page's volume, a page of its own
    draw_volume_page();
    return;
  }
  if (shown_ == "netpage") {   // the info page's network details, over it
    draw_network_page();
    return;
  }
  // the page's busy indicator (boards/nspanel/nextion/ohpanel_hmi.py busy_indicator) stays away
  send("busy_tm.en=0");
  hide_busy();
  if (current_ == "home") {
    // built with the display's refreshing paused, drawn in one go
    send("ref_stop");
    refresh_paused_ = true;
    draw_home();
    refresh_paused_ = false;
    send("ref_star");
  } else if (const cJSON *page = page_config(current_)) {
    switch (type_of(page)) {
      case PageType::Buttons: draw_buttons(page); break;
      case PageType::MediaFavorites: draw_favorites(page); break;
      case PageType::Entities: draw_entities(page, shown_); break;
      case PageType::Cover: draw_cover(page); break;
      case PageType::Thermostat: draw_thermostat(page); break;
      case PageType::Keypad: draw_keypad(page); break;
      case PageType::Light: draw_light(page); break;
      case PageType::Media: draw_media(page); break;
      case PageType::Weather: draw_weather(page); break;
      case PageType::Qr: draw_qr(page); break;
      case PageType::System: draw_system(page); break;
      case PageType::Settings: draw_settings(page); break;
      case PageType::Image:
        bind(page, [this] {   // its item: a new picture (or address)
          if (const cJSON *p = current_ == "home" ? nullptr : page_config(current_); p && type_of(p) == PageType::Image)
            draw_image(p);
        });
        break;
      case PageType::None: break;
    }
  }
  draw_dots();
  // the start page, when it is not home: nothing to go back to, no close cross
  if (current_ != "home" && current_ == start_page()) {
    vis("close", false);
    vis("close_hs", false);
  }
}

/* The design ships with one background; another one is set at runtime on the
   page and on every object that crops from it, then the page is redrawn. */

namespace {
/* The items of what in `obj` (a page, home) shows its item's icon in openHAB ("icon": "openhab"). */
void oh_icon_items(const cJSON *obj, std::vector<std::string> &out) {
  if (!obj)
    return;
  if (cJSON_IsObject(obj)) {
    const cJSON *icon = cJSON_GetObjectItem(obj, "icon"), *it = cJSON_GetObjectItem(obj, "item");
    if (cJSON_IsString(icon) && std::strcmp(icon->valuestring, "openhab") == 0 && cJSON_IsString(it) && *it->valuestring)
      out.push_back(it->valuestring);
  }
  for (const cJSON *c = obj->child; c; c = c->next)
    if (cJSON_IsObject(c) || cJSON_IsArray(c))
      oh_icon_items(c, out);
}

bool shows_oh_icon(const cJSON *obj, const std::string &item) {
  std::vector<std::string> items;
  oh_icon_items(obj, items);
  return std::find(items.begin(), items.end(), item) != items.end();
}
}  // namespace

void Engine::prefetch_options() {
  std::vector<appoh::Option> out;
  appoh::Limits l;
  const cJSON *pages = member(config_, "pages");
  for (const cJSON *pg = cJSON_IsArray(pages) ? pages->child : nullptr; pg; pg = pg->next) {
    const PageType type = type_of(pg);
    if (type == PageType::MediaFavorites && cb_.options) {
      if (const std::string item = str(member(pg, "stations"), "item"); !item.empty())
        cb_.options(item, out, true);
    } else if (type == PageType::Light && cb_.limits && (!member(pg, "min") || !member(pg, "max"))) {
      if (const std::string item = str(member(pg, "color_temperature"), "item"); !item.empty())
        cb_.limits(item, l);
    } else if (type == PageType::Thermostat) {   // the target's range and step, the modes: there when it opens
      if (cb_.limits && !str(pg, "item").empty())
        cb_.limits(str(pg, "item"), l);
      if (cb_.options && !str(member(pg, "mode"), "item").empty() && !member(pg, "modes"))
        cb_.options(str(member(pg, "mode"), "item"), out, false);
    } else if (type == PageType::Cover) {   // its item's metadata (style, presets), a group's members: there when it opens
      std::map<std::string, appoh::Metadata> md;
      std::vector<appoh::Member> members;
      if (cb_.metadata && !str(pg, "item").empty())
        cb_.metadata(str(pg, "item"), md, false);
      for (int k = 0; cb_.metadata && k < 2; k++)   // a pair's
        if (const std::string it = pair_item(pg, k); !it.empty())
          cb_.metadata(it, md, false);
      if (cb_.members && !str(pg, "group").empty())
        cb_.members(str(pg, "group"), members, false);
      if (cb_.metadata && !str(pg, "group").empty())   // the group's presets
        cb_.metadata(str(pg, "group"), md, false);
    }
  }
  // fixed rows without a label: their items' labels -- last, so that they crowd out none of the above (the fetches
  // wait in a short queue); what does not fit is asked for as its page opens
  std::string label;
  for (const cJSON *pg = cJSON_IsArray(pages) ? pages->child : nullptr; pg && cb_.label; pg = pg->next)
    for (const cJSON *r : unlabelled_rows(pg))
      cb_.label(str(r, "item"), label, -1);
  // "icon": "openhab": the items' icons in openHAB (their category), there before their page opens
  std::vector<std::string> oh;
  oh_icon_items(config_, oh);
  std::string category;
  for (const std::string &item : oh)
    if (cb_.category)
      cb_.category(item, category);
}

/* The volume page (boards/nspanel/nextion/ohpanel_hmi.py volume_page()), over the media
   page that opened it (current_ stays that page): the volume between minus
   and plus, the slider, the mute button. */

void Engine::on_options(const std::string &item) {
  const cJSON *page = current_ == "home" ? nullptr : page_config(current_);
  // an item's icon in openHAB (its category) may have come: what shows it drawn anew -- after the rest (below)
  const bool oh_icon = shows_oh_icon(page ? page : member(config_, "home"), item);
  // a group's members: its pages' rows made anew, the one shown drawn anew (its bindings hold the rows going)
  for (const cJSON *p = cJSON_IsArray(member(config_, "pages")) ? member(config_, "pages")->child : nullptr; p; p = p->next)
    if (str(p, "group") == item)
      if (const auto it = group_rows_.find(str(p, "id")); it != group_rows_.end()) {
        if (p == page)
          bindings_.clear();
        cJSON_Delete(it->second);
        group_rows_.erase(it);
      }
  if (page && str(page, "group") == item && shown_ == template_of(page))
    redraw_rows(page);
  // an item's label: fixed rows without one of their own show it
  if (page && shown_ == template_of(page))
    for (const cJSON *r : unlabelled_rows(page))
      if (str(r, "item") == item) {
        redraw_rows(page);
        break;
      }
  // a cover group's members: the rows drawn again where they are (no page anew: no flicker)
  if (page && type_of(page) == PageType::Cover && shown_ == "covers" && str(page, "group") == item) {
    drawn_.clear();
    bindings_.clear();
    if (cover_look_key(cover_look(page)) != covers_drawn_key_)
      show_physical("covers");   // the presets came or went: the page anew (the first row's place changes)
    else
      draw_covers(page);
  }
  // a cover's metadata: only if it changes what the page shows (its style, presets) -- the page anew then (its
  // pills where they are now); else only what it says
  if (page && type_of(page) == PageType::Cover && shown_ == "cover2" &&
      (pair_item(page, 0) == item || pair_item(page, 1) == item)) {
    if (cover_look_key(cover_look(page, pair_item(page, 0))) + "|" + cover_look_key(cover_look(page, pair_item(page, 1))) !=
        cover_drawn_key_) {
      drawn_.clear();
      bindings_.clear();
      show_physical("cover2");
    } else {
      cover2_refresh(page);
    }
  }
  if (page && type_of(page) == PageType::Cover && shown_ == "cover" && cover_item(page) == item) {
    if (cover_look_key(cover_look(page)) != cover_drawn_key_) {
      drawn_.clear();
      bindings_.clear();
      show_physical("cover");
    } else {
      cover_refresh(page);
    }
  }
  if (page && type_of(page) == PageType::MediaFavorites && str(member(page, "stations"), "item") == item &&
      shown_ == "buttons")
    draw_favorites(page);
  // a thermostat's range (its target's item) or its modes (the mode item's options) have come: the page anew (the
  // set of mode touch areas may change)
  if (page && type_of(page) == PageType::Thermostat && shown_ == "thermostat" &&
      (str(page, "item") == item || (str(member(page, "mode"), "item") == item && !member(page, "modes")))) {
    if (thermo_key(page) != thermo_drawn_key_) {
      drawn_.clear();
      bindings_.clear();
      show_physical("thermostat");
    } else {
      thermo_refresh(page);
    }
  }
  // a light's colour temperature range has come (its ends in openHAB): its slider anew
  if (page && type_of(page) == PageType::Light && str(member(page, "color_temperature"), "item") == item &&
      shown_ == "light")
    light_refresh(page);
  if (oh_icon) {
    drawn_.clear();
    bindings_.clear();
    show_current();
  }
}

/* A weather page's days: its "days", or the page itself (a page of one day, as before "days" came). */
/* The dots of a page's sheet, and which is lit: in the swipe row one for every sheet of the row's pages, as one row of
   screens -- more than the field takes: a dot a page. Out of the row its own sheets. */
void Engine::dots_of(const std::string &key, int &count, int &lit) {
  const size_t mark = key.rfind('#');
  const std::string page = key.substr(0, mark);
  const int sheet = mark == std::string::npos ? 0 : std::atoi(key.c_str() + mark + 1);
  count = lit = 0;
  if (!row_has(key)) {
    const cJSON *cfg = page_config(page);
    count = type_of(cfg) == PageType::MediaFavorites
                ? (static_cast<int>(stations_of(cfg).size()) + tiles_per_sheet() - 1) / tiles_per_sheet() : sheets_of(cfg);
    lit = sheet;
    return;
  }
  int at = 0, page_at = 0;
  for (size_t i = 0; i < swipe_row_.size(); i++) {
    const std::string &id = swipe_row_[i];
    const int n = id == "home" ? 1 : sheets_of(page_config(id));
    if (id == page)
      at = count + (n > 1 ? sheet : 0), page_at = static_cast<int>(i);
    count += n;
  }
  lit = at;
  if (count > dots_max_)
    count = static_cast<int>(swipe_row_.size()), lit = page_at;
}

void Engine::draw_dots() {
  const cJSON *cfg = current_ == "home" ? nullptr : page_config(current_);
  const bool in_row = in_swipe_row();
  if (!in_row && (type_of(cfg) == PageType::MediaFavorites || sheets_of(cfg) > 1))
    return;   // out of the row their dots are their sheets (draw_favorites, draw_entities, draw_weather, draw_covers)
  const auto page = pages_.find(shown_);
  if (page == pages_.end() || std::find(page->second.crop.begin(), page->second.crop.end(), "dots") ==
                                  page->second.crop.end())
    return;
  int count = 0, lit = 0;
  if (in_row)
    dots_of(current_ + "#" + std::to_string(sheet_), count, lit);
  txt("dots", sheet_dots(count, lit));
  vis("dots", in_row);   // (a page that hides everything as it loads: the info page, a list)
}

// ----------------------------------------------------------------- events --

void Engine::on_message(const nextion::Message &m) {
  using Kind = nextion::Message::Kind;
  ESP_LOGD("s3_display", "ENGINE_ON_MESSAGE: kind=%d name=%s text=%s", static_cast<int>(m.kind), m.name.c_str(),
           shown_ == "keypad" ? "-" : m.text.c_str());   // (a code)
  // someone is using the panel (idle()) -- a slider moving, the colour wheel too; not a page that loaded (the
  // display reports every one, the night's black page too: it woke the screen again at once)
  const bool loaded = m.kind == Kind::Event && m.text.find("\"currentpage\"") != std::string::npos;
  if ((m.kind == Kind::Event && !loaded) || m.kind == Kind::Touch || m.kind == Kind::Point || m.kind == Kind::Value)
    touched_ms_ = now_ms_;
  // a finger down on the black page wakes the screen: the card is there again before it lifts, and lifting it must
  // not close the card (a touch on it does); any later touch down starts a touch of its own
  if ((m.kind == Kind::Touch || m.kind == Kind::Point) && m.press)
    wake_touch_ = asleep_;
  if (confirm_ && confirm_->drawn && !note_drawn_ && (m.kind == Kind::Point || m.kind == Kind::Touch)) {
    // a tile's question: a finger lifted on its buttons answers it (the one that woke the screen does nothing)
    if (m.kind == Kind::Point && !m.press) {
      if (wake_touch_)
        wake_touch_ = false;
      else
        confirm_touch(m.x, m.y);
    }
    return;
  }
  if (m.kind == Kind::Value && shown_ == "volpage" && (m.name == "vols" || m.name == "volu")) {
    volume_slider(m.name == "volu", static_cast<int>(m.value));
    return;
  }
  if (note_drawn_) {
    // a notification on screen: a touch closes it and does nothing else
    bool load = false;
    if (m.kind == Kind::Event) {
      cJSON *e = cJSON_Parse(m.text.c_str());
      load = str(e, "component") == "currentpage";
      cJSON_Delete(e);
    }
    if (!load) {
      const bool lifted = ((m.kind == Kind::Point || m.kind == Kind::Touch) && !m.press) ||
                          (m.kind == Kind::Event && m.text.find("release") != std::string::npos);
      if (lifted && wake_touch_) {
        wake_touch_ = false;   // the touch that woke the screen
      } else if (lifted) {
        sound(settings_.sound.touch, screen_.touch_volume);
        close_note(true);
      }
      return;
    }
  }
  switch (m.kind) {
    case Kind::Event: {
      cJSON *e = cJSON_Parse(m.text.c_str());
      if (e) {
        const cJSON *v = member(e, "value");
        std::string value = cJSON_IsString(v) ? v->valuestring : "";
        if (cJSON_IsNumber(v))
          value = std::to_string(v->valueint);
        on_event(str(e, "page"), str(e, "component"), value);
        cJSON_Delete(e);
      }
      break;
    }
    case Kind::Value:
      // the settings page's sliders, set0 .. set2
      if (!asleep_ && m.name.size() == 4 && m.name.rfind("set", 0) == 0 && m.name[3] >= '0' && m.name[3] <= '2')
        settings_value(m.name[3] - '0', static_cast<int>(m.value));
      else if (!asleep_ && shown_ == "light")   // the light's and the cover's (control_page)
        light_value(m.name, static_cast<int>(m.value));
      else if (!asleep_ && shown_ == "cover")
        cover_value(m.name, static_cast<int>(m.value));
      else if (!asleep_ && shown_ == "cover2")
        cover2_value(m.name, static_cast<int>(m.value));
      else if (!asleep_ && shown_ == "thermostat")
        thermo_value(m.name, static_cast<int>(m.value));
      break;
    default:
      break;
  }
}

/* A swipe ends with the release of whatever the finger is on when it lifts
   -- that release does nothing: one coming within kSwipeQuietMs after a swipe
   is dropped, and every other one waits release_wait_ms_ for a swipe that may
   still come (the display reports the two in either order). */
constexpr int64_t kSwipeQuietMs = 300;

void Engine::on_event(const std::string &from, const std::string &component, const std::string &value) {
  ESP_LOGD("s3_display", "ENGINE_ON_EVENT: from=%s component=%s value=%s", from.c_str(), component.c_str(),
           from == "keypad" ? "-" : value.c_str());
  if (component == "currentpage") {
    on_page_loaded(from);
    return;
  }
  const std::string &page = from == "home_clock" ? std::string("home") : from;   // home in its clock style
  if (value == "press")   // a finger down: the drawing rests until its release has come (kPressRestMs)
    draw_rest_until_ms_ = now_ms_ + kPressRestMs;
  // a touch that did not move (the design reports it as a swipe "none"): someone is at the panel -- counted as such
  // (on_message: it wakes a dimmed screen), nothing else; no swipe, so the release it may come with still counts
  if (component == "swipe" && value == "none")
    return;
  if (component == "swipe") {
    last_swipe_ms_ = now_ms_;
    pending_.reset();
  } else if (value == "release" && release_wait_ms_ > 0) {
    if (now_ms_ - last_swipe_ms_ < kSwipeQuietMs)
      return;   // the end of a swipe
    pending_ = Pending{page, component, value, now_ms_};
    return;
  }
  act(page, component, value);
}

void Engine::act(const std::string &page, const std::string &component, const std::string &value) {
  if (asleep_)
    return;  // the touch that wakes the screen (idle() does) presses nothing
  touch_sound(page, component, value);
  if (page == "settings" && component == "restart" && value == "release") {
    if (restart_armed_ && now_ms_ - restart_armed_ < 5000) {
      if (cb_.restart)
        cb_.restart();
    } else {
      restart_armed_ = now_ms_ ? now_ms_ : 1;
      txt("restart", settings_.texts.restart_confirm);
    }
    return;
  }
  if (component == "swipe") {
    swipe(value);
    return;
  }
  if (page == "netpage") {   // the network page: over the info page, which comes back when it closes
    if ((component == "close" || component == "back") && value == "release")
      show_current();
    return;
  }
  if (page == "system" && component == "card7" && value == "release") {
    show_physical("netpage");
    return;
  }
  if (page == "volpage") {   // the volume page: over the media page, which comes back when it closes
    if (component == "close")
      show_current();
    else
      volume_event(component);
    return;
  }
  if (component == "close") {
    if (value == "release")   // on letting go, as every touch
      back();
    return;
  }
  const cJSON *cfg = current_ == "home" ? nullptr : page_config(current_);

  if (page == "home") {
    if (component.rfind("short", 0) == 0 && value == "release")   // short1 .. short12
      act_shortcut(atoi(component.c_str() + 5) - 1);
    else if (component.rfind("slot", 0) == 0 && value == "release") {   // the clock style's row (draw_home)
      const size_t k = static_cast<size_t>(atoi(component.c_str() + 4) - 1);
      if (k < clock_slots_.size() && clock_slots_[k] >= 0)
        act_shortcut(clock_slots_[k]);
    }
    else if (component == "weather" && value == "release") {
      const std::string target = str(member(config_, "home"), "weather_page");
      if (!target.empty())
        open(target);
    } else if (component == "clock" && value == "release") {   // the clock and the date
      const std::string target = str(member(config_, "home"), "clock_page");
      if (!target.empty())
        open(target);
    }
    return;
  }
  if (!cfg)
    return;
  const std::string item = str(cfg, "item");

  if (page == "buttons" && component.rfind("tile", 0) == 0 && value == "release") {
    int tile_index = component[4] - '1';
    if constexpr (board::BUTTON_TILES > 9)
      tile_index = atoi(component.c_str() + 4) - 1;
    ESP_LOGD("s3_display", "ACT_BUTTON: page=%s component=%s index=%d type=%d", page.c_str(), component.c_str(), tile_index, type_of(cfg));
    if (type_of(cfg) == PageType::MediaFavorites)
      favorites_event(cfg, tile_index);
    else
      act_button(cfg, tile_index);
  } else if (page == "cover" && value == "release") {
    cover_event(cfg, component);
  } else if (page == "cover2" && value == "release") {
    cover2_event(cfg, component);
  } else if (page == "covers" && value == "release") {
    covers_event(cfg, component);
  } else if (page == "thermostat" && value == "release") {
    thermo_event(cfg, component);
  } else if (page == "keypad") {
    keypad_event(cfg, component, value);   // a key touched; a button, the code typed as its value
  } else if (page == "light" && component.rfind("side", 0) == 0 && component.size() == 5 && value == "release") {
    light_view_ = std::clamp(component[4] - '1', 0, 2);   // another view of the light: the page anew
    show_physical("light");
  } else if (page == "light" && component == "power" && value == "release") {
    light_power(cfg);
  } else if (page == "media") {
    media_event(cfg, component);
  }
}

/* A shortcut follows its link whenever it is shown; hidden, it is no target
   to touch by chance. */
void Engine::act_shortcut(int index) {
  const cJSON *s = slot(member(config_, "home"), "shortcuts", index);
  if (!s || !shown(s))
    return;
  if (member(s, "open"))
    open(str(s, "open"));
  else if (const int r = relay_to_switch(s); r >= 0)   // "relay": its number, switched as its front button's press does
    button_relay(r);
}

/* A tile's or a shortcut's relay to switch: not one whose front button leaves it alone ("relay": false, the web
   interface's "does nothing": its load must not be switched at the wall) -- its gestures may, as configured. */
int Engine::relay_to_switch(const cJSON *e) const {
  const int r = relay_of(e);
  if (r < 0)
    return -1;
  return cJSON_IsFalse(member(slot(member(config_, "home"), "relays", r), "relay")) ? -1 : r;
}

int Engine::relay_of(const cJSON *e) const {
  const cJSON *v = member(e, "relay");
  return cJSON_IsNumber(v) && v->valueint >= 1 && v->valueint <= relay_count() ? v->valueint - 1 : -1;
}

/* A relay switched (by its button, a tile, a shortcut, openHAB): the tiles of the button page shown that switch one
   drawn anew -- lit while it is on. */
void Engine::relay_tiles() {
  if (shown_ != "buttons" || confirm_ || current_ == "home")
    return;
  const cJSON *page = page_config(current_);
  if (!page || type_of(page) != PageType::Buttons || member(page, "group"))
    return;
  for (int i = 0; i < tiles_per_sheet(); i++)
    if (const cJSON *b = button_at(page, i); b && str(b, "action") == "relay") {
      batch_refresh([this, page, i] { draw_button(page, i); });
      button_rings(page, i);   // after the tile's picture is drawn, as a bound tile's (draw_buttons)
    }
}

void Engine::act_button(const cJSON *page, int index) {
  const cJSON *b = button_at(page, index);
  ESP_LOGD("s3_display", "ACT_BUTTON: index=%d button_at=%p", index, (void*)b);
  if (!b) {
    ESP_LOGD("s3_display", "ACT_BUTTON: button_at returned null!");
    return;
  }
  const std::string action = str(b, "action", member(b, "open") ? "open" : member(b, "item") ? "toggle" : "none");
  const std::string item = str(b, "item");
  const std::string open_target = str(b, "open");
  const bool has_command_cb = cb_.command != nullptr;
  ESP_LOGD("s3_display", "ACT_BUTTON: action=%s item=%s open=%s cb_command=%d", action.c_str(), item.c_str(), open_target.c_str(), has_command_cb);
  if (action == "open") {
    ESP_LOGD("s3_display", "ACT_BUTTON: opening %s", open_target.c_str());
    open(open_target);
  } else if (action == "toggle" && cb_.command && !item.empty()) {
    const std::string command = toggle_command(b);
    ESP_LOGD("s3_display", "ACT_BUTTON: toggle item=%s command=%s", item.c_str(), command.c_str());
    if (!ask_confirm(page, b, item, command))
      cb_.command(item, command);
  } else if (action == "command" && cb_.command && !item.empty()) {
    const std::string command = str(b, "command");
    ESP_LOGD("s3_display", "ACT_BUTTON: command item=%s command=%s", item.c_str(), command.c_str());
    if (!ask_confirm(page, b, item, command))
      cb_.command(item, command);
  } else if (const int r = relay_to_switch(b); action == "relay" && r >= 0) {
    // the relay switched as its front button's press does; asked first as a toggle ("Switch on?" while off)
    if (!ask_confirm(page, b, "", relays_[r] ? "OFF" : "ON", r))
      button_relay(r);
  } else {
    ESP_LOGD("s3_display", "ACT_BUTTON: no action taken (action=%s, cb_command=%d, item_empty=%d)", action.c_str(), has_command_cb, item.empty());
  } 
}

/* A relay with an item switches at once and tells openHAB (ON/OFF), so the
   light works whether or not openHAB answers; openHAB switching the item
   switches the relay back (on_state). A press while openHAB is unreachable is
   kept: when the item's state arrives after the reconnect, the panel sends its
   own instead of following the stale one. "relay": false only commands the
   item, and so does a relay with an item of its own ("relay": {"item"}), which
   no press switches: without an "item" that press does nothing. */
void Engine::hardware_button(int index) {
  // someone is at the panel (idle()) -- but a screen that is off stays off: the light switched at night
  // does not light the room with the display too; a touch wakes it
  if (!asleep_)
    touched_ms_ = now_ms_;
  const cJSON *r = slot(member(config_, "home"), "relays", index);
  // a button that opens a page ("open"): that page, the screen woken for it -- also at night, unlike a switch: one
  // presses it to look --; no relay switched by it (one with an item of its own follows that)
  if (const std::string id = str(r, "open"); !id.empty()) {
    button_opens(id);
    return;
  }
  const std::string item = str(r, "item");
  const bool switches = !r || relay_ref(r) == r;
  // without openHAB nothing is sent (it would only fail): an item alone stays as it is, a relay's state
  // goes to openHAB once it is connected again (relay_pending_, follow_relays)
  if (!switches) {
    if (!item.empty() && cb_.command && status_.openhab)
      cb_.command(item, toggle_command(r));
    return;
  }
  button_relay(index);
}

void Engine::button_opens(const std::string &id) {
  if (id == "next" || id == "previous") {
    step_row(id == "next");
    return;
  }
  if (id != "home" && !page_config(id))
    return;
  touched_ms_ = now_ms_;
  if (asleep_) {
    asleep_ = false;       // woken on that page, not the start page (screen_tick)
    open(id);
  } else if (fade_.phase == 1) {
    fade_.target = id;     // a swipe fading out: it lands there instead
  } else if (id != current_) {
    open(id);
  }
}

/* The button's relay switched: at once, its item (the button's, or one of its own) told. A relay that follows an
   item of its own ("relay": {"item"}) switches as that item does: the item is sent the command, the relay follows its
   state (follow_relays) -- without openHAB nothing happens. */
void Engine::button_relay(int index) {
  const cJSON *r = slot(member(config_, "home"), "relays", index);
  const cJSON *ref = relay_ref(r);
  if (ref && ref != r) {
    if (cb_.command && status_.openhab)
      cb_.command(str(ref, "item"), relays_[index] ? "OFF" : "ON");
    return;
  }
  if constexpr (board::HAS_CONNECTOR)   // none connected: nothing keeps it as its item is (follow_relays)
    if (index >= relay_count() && has_state(ref))
      relays_[index] = on(ref);
  relays_[index] = !relays_[index];
  if (cb_.relay)
    cb_.relay(index, relays_[index]);
  if (const std::string item = str(ref, "item"); !item.empty()) {
    relay_pending_[index] = !status_.openhab;
    if (cb_.command && status_.openhab)
      cb_.command(item, relays_[index] ? "ON" : "OFF");
  }
  if (home_shown())
    draw_relays();
  relay_tiles();
}

namespace {
const char *gesture_key(Gesture g) {
  return g == Gesture::Double ? "double" : g == Gesture::Triple ? "triple" : g == Gesture::Hold ? "hold" : nullptr;
}
}  // namespace

void Engine::hardware_gesture(int index, Gesture gesture) {
  const cJSON *r = slot(member(config_, "home"), "relays", index);
  // its "events" item hears every one, as Tasmota names them: a rule decides
  if (const std::string events = str(r, "events"); !events.empty() && cb_.command && status_.openhab)
    cb_.command(events, gesture_name(gesture));
  if (gesture == Gesture::Single) {
    hardware_button(index);
    return;
  }
  const char *key = gesture_key(gesture);
  const cJSON *act = key ? member(r, key) : nullptr;
  if (!cJSON_IsObject(act)) {
    // pressed twice or three times with nothing for it (waited for by "events" or a "triple"): each press what a
    // press does, as before
    for (int n = gesture == Gesture::Double ? 2 : gesture == Gesture::Triple ? 3 : 0; n > 0; n--)
      hardware_button(index);
    return;
  }
  if (!asleep_)
    touched_ms_ = now_ms_;
  if (const std::string id = str(act, "open"); !id.empty())
    button_opens(id);
  else if (const std::string item = str(act, "item"); !item.empty()) {
    if (cb_.command && status_.openhab)
      cb_.command(item, toggle_command(act));
  } else if (flag(act, "relay")) {
    button_relay(index);
  }
}

GestureWants Engine::button_wants(int index) const {
  const cJSON *r = slot(member(config_, "home"), "relays", index);
  GestureWants w;
  const bool events = !str(r, "events").empty();
  w.presses = events || cJSON_IsObject(member(r, "triple")) ? 3 : cJSON_IsObject(member(r, "double")) ? 2 : 1;
  w.hold = events || cJSON_IsObject(member(r, "hold"));
  return w;
}

void Engine::on_state(const std::string &item) {
  if (item == notify_item_)
    notify_state();
  if (item == open_item_)
    open_state();
  if (item == start_item_)
    start_state();
  if (item == play_item_)
    play_state();
  screen_item(item);
  follow_relays(&item);
  feed_state(item);
  weather_feed_state(item);
  // what draws anew may bind anew (a tile shown or hidden by "visible": its page drawn again): the draws taken first
  std::vector<std::function<void()>> draws;
  for (const auto &b : bindings_)
    if (b.item == item)
      draws.push_back(b.draw);
  for (const auto &d : draws)
    d();
}

// ---------------------------------------------------------- notifications --

/* The notification item changed: a new text shows, an empty one (or NULL)
   takes the one shown away. The state the item has when it is first seen is
   an old one: it shows nothing. */
void Engine::notify_state() {
  appoh::ItemState st;
  if (!cb_.state || !cb_.state(notify_item_, st))
    return;
  const std::string value = st.undefined() ? "" : st.state;
  const bool first = !notify_known_;
  notify_known_ = true;
  if (value == notify_last_ && !first)
    return;
  notify_last_ = value;
  if (first)
    return;
  const bool was_drawn = note_drawn_;
  if (value.empty()) {
    if (note_)
      close_note();
    return;
  }
  Note n;
  n.what = parse_notification(value);
  n.colour = n.what.level == "alert" ? color565("red") : n.what.level == "warning" ? color565("yellow")
                                                                                   : color565("blue");
  const int level = n.what.level == "alert" ? 2 : n.what.level == "warning" ? 1 : 0;
  n.keep = level >= wake_level_;
  note_ = n;
  // it sounds as it shows: on a screen that is on, or one it wakes -- not one waiting for a touch on a screen that is
  // off (at night, or idle at 0 %)
  if (!asleep_ || n.keep)
    sound(settings_.sound.notify[level], screen_.notify_volume);
  if (n.keep)
    touched_ms_ = now_ms_;  // wakes the screen (screen_tick)
  if (was_drawn) {        // another one: the page again, then the new card
    note_drawn_ = false;
    show_physical(shown_);
  } else {
    draw_note();
  }
}

// -------------------------------------------------------- page from item --

/* display.open_page's item changed: a page id opens that page as the start of the way back (the close cross goes
   to the start page), the screen woken; then the item goes back to NULL. An id the panel does not know stays (a
   rule sees nothing done); NULL or an empty state is the panel's own reset. */
void Engine::open_state() {
  appoh::ItemState st;
  if (!cb_.state || !cb_.state(open_item_, st))
    return;
  const std::string id = st.undefined() ? "" : st.state;
  const bool first = !open_known_;
  open_known_ = true;
  if (id.empty())
    return;
  if (first) {   // asked for while the panel was away: too late now, and in the way of the same id asked again
    if (cb_.update)
      cb_.update(open_item_, "NULL");
    return;
  }
  if (id[0] == '@' || (id != "home" && !page_config(id)))   // '@': the panel's own, no id of the configuration
    return;
  touched_ms_ = now_ms_;   // wakes the screen
  history_.clear();
  if (asleep_) {
    asleep_ = false;       // woken on that page, not the start page (screen_tick)
    open(id, false);
  } else if (fade_.phase == 1) {
    fade_.target = id;     // a swipe fading out: it lands there instead
  } else if (id != current_) {
    open(id, false);
  }
  if (cb_.update)
    cb_.update(open_item_, "NULL");
}

// ------------------------------------------------------- start from item --

/* The page display.start_page's item names: one of the swipe row's, so a swipe still reaches the others; "" for
   none (NULL, UNDEF, empty, an id not in the row). */
std::string Engine::start_state_id() const {
  appoh::ItemState st;
  if (start_item_.empty() || !cb_.state || !cb_.state(start_item_, st) || st.undefined())
    return "";
  return std::find(swipe_row_.begin(), swipe_row_.end(), st.state) != swipe_row_.end() ? st.state : "";
}

/* display.start_page's item changed: its page is the start page now (home_after, waking, the close cross), until
   it names none -- the row's first again. A panel on the start page before goes to the new one at once; one on
   another page later, as always. */
void Engine::start_state() {
  const std::string id = start_state_id();
  if (id == start_over_)
    return;
  const std::string before = start_page();
  start_over_ = id;
  const std::string now = start_page();
  if (before == now || !started_)
    return;
  if (current_ == before) {
    history_.clear();
    if (asleep_)
      current_ = now;          // woken there
    else if (fade_.phase == 1)
      fade_.target = now;      // a swipe fading out: it lands there instead
    else
      open(now, false);
  } else if (current_ == now && !asleep_) {
    history_.clear();
    show_current();            // the start page now: no close cross
  }
}

// ------------------------------------------------------------------ sound --

/* A tone of display.sound at a volume; "" and "none" play nothing, nor does a volume of 0. A melody of one's own
   (display.sound.melodies) goes to the buzzer as its RTTTL. */
void Engine::sound(const std::string &tone, int volume) {
  if (tone.empty() || tone == "none" || volume <= 0 || !cb_.sound)
    return;
  const auto own = settings_.sound.melodies.find(tone);
  cb_.sound(own != settings_.sound.melodies.end() ? own->second : tone, volume);
}

/* A touch that acts sounds as it is let go -- the release, which a swipe drops (on_event: a finger that came down
   on a tile and swiped is no touch of it). The keypad's keys sound as they are pressed (no swiping there; typing a
   code fast). Not the page's own touch ("touch": only that the panel is in use), nor a swipe. */
void Engine::touch_sound(const std::string &page, const std::string &component, const std::string &value) {
  if (component == "touch" || component == "swipe")
    return;
  const std::string key = page + "/" + component;
  if (value == "press") {
    if (page != "keypad")
      return;
    pressed_ = key;
  } else if (value != "release") {
    return;
  } else if (pressed_ == key) {
    pressed_.clear();   // sounded as it was pressed
    return;
  }
  sound(settings_.sound.touch, screen_.touch_volume);
}

/* display.sound.play's item changed: a tone's name, a melody of one's own or one in RTTTL (sound/Sound.h) plays it, at notification_volume or
   at the volume after it ("ding-dong|30"), then the item goes back to NULL. What the panel does not know stays (a rule sees nothing done);
   the state the item has when the panel starts was set while the panel was away: set to NULL, not played. */
void Engine::play_state() {
  appoh::ItemState st;
  if (!cb_.state || !cb_.state(play_item_, st))
    return;
  const std::string value = st.undefined() ? "" : st.state;
  const bool first = !play_known_;
  play_known_ = true;
  if (value.empty())
    return;
  if (!first) {
    const size_t bar = value.find('|');
    std::string tone = value.substr(0, bar);
    tone.erase(tone.find_last_not_of(' ') + 1);   // "ding-dong | 30" as "ding-dong|30" (strtol skips the blank after)
    int volume = screen_.notify_volume;
    if (bar != std::string::npos) {
      char *end = nullptr;
      const long v = std::strtol(value.c_str() + bar + 1, &end, 10);
      while (*end == ' ')
        end++;
      if (end == value.c_str() + bar + 1 || *end || v < 0 || v > 100)
        return;
      volume = static_cast<int>(v);
    }
    std::vector<sound::Note> notes;
    if (!settings_.sound.melodies.count(tone) && !sound::sound_notes(tone, notes))
      return;
    sound(tone, volume);
  }
  if (cb_.update)
    cb_.update(play_item_, "NULL");
}

/* The words of `text` in lines of at most `width` pixels in `font`; a word
   wider than that on a line of its own. */
std::vector<std::string> Engine::wrap(int font, const std::string &text, int width) const {
  std::vector<std::string> lines;
  size_t from = 0;
  while (from <= text.size()) {
    const size_t nl = text.find('\n', from);
    const std::string para = text.substr(from, nl == std::string::npos ? std::string::npos : nl - from);
    std::string line;
    size_t at = 0;
    while (at < para.size()) {
      const size_t sp = para.find(' ', at);
      const std::string word = para.substr(at, sp == std::string::npos ? std::string::npos : sp - at);
      at = sp == std::string::npos ? para.size() : sp + 1;
      if (word.empty())
        continue;
      const std::string longer = line.empty() ? word : line + " " + word;
      if (!line.empty() && text_width(font, longer) > width) {
        lines.push_back(line);
        line = word;
      } else {
        line = longer;
      }
    }
    lines.push_back(line);
    if (nl == std::string::npos)
      break;
    from = nl + 1;
  }
  return lines;
}

/* `text` in at most `width` pixels of `font`: what does not fit makes way
   for "..."; `cut` adds them in any case (more text follows). */
std::string Engine::shorten(int font, const std::string &text, int width, bool cut) const {
  if (!cut && text_width(font, text) <= width)
    return text;
  std::string t = text;
  while (!t.empty() && (text_width(font, t + "...") > width || t.back() == ' ')) {
    size_t k = t.size() - 1;  // the last character, a whole UTF-8 one
    while (k > 0 && (static_cast<unsigned char>(t[k]) & 0xC0) == 0x80)
      k--;
    t.erase(k);
  }
  return t + "...";
}

/* The card: rounded, framed in the level's colour -- wide on the left --
   which is the title's too, the text below; as high as it needs, near the
   top of the screen.
   Drawn once a page has settled, never on the boot or the black page. */
void Engine::draw_note() {
  if (!note_ || note_drawn_ || !started_ || asleep_ || status_.setup || !expected_.empty() || shown_.empty() ||
      shown_ == "boot" || shown_ == "blank")
    return;
  // in what of the screen shows (manifest "screen": the NSPanel EU's frame covers its rightmost 30 px)
  const int kW = std::min(400, display_size_.visible_w - 24), kX = (display_size_.visible_w - kW) / 2;
  const int kMaxH = std::min(296, display_size_.visible_h - 24);
  constexpr int kR = 12, kPad = 14, kTitleH = 44, kLineH = 28, kTop = 24;
  constexpr int kLeft = 14, kEdge = 2;  // the frame: on the left, elsewhere
  constexpr int kTitleFont = 4, kTextFont = 3, kCard = 8452, kText = 65535;
  const Note &n = *note_;
  const int kInX = kX + kLeft + 14;  // the texts' left edge
  const int inner = kX + kW - kEdge - 12 - kInX;
  const int title_h = n.what.title.empty() ? 0 : kTitleH;
  std::vector<std::string> lines = wrap(kTextFont, n.what.text, inner);
  const size_t room = static_cast<size_t>((kMaxH - 2 * kPad - title_h) / kLineH);
  const bool more = lines.size() > room;
  if (more)
    lines.resize(room);
  for (size_t i = 0; i < lines.size(); i++)  // a word too long for a line, the last line of a longer text
    lines[i] = shorten(kTextFont, lines[i], inner, more && i + 1 == lines.size());
  const int h = 2 * kPad + title_h + static_cast<int>(lines.size()) * kLineH;
  const int y = std::min(kTop, (display_size_.visible_h - h) / 2);
  const auto put = [this](const std::string &c) {
    if (link_)
      sink_.send(c);
  };
  rounded(kX, y, kW, h, kR, n.colour, true);   // past send(): the card is up while it is drawn anew
  rounded(kX + kLeft, y + kEdge, kW - kLeft - kEdge, h - 2 * kEdge, kR - kEdge, kCard, true);
  const auto xstr = [&](int yy, int hh, int font, int colour, const std::string &text) {
    put("xstr " + std::to_string(kInX) + "," + std::to_string(yy) + "," + std::to_string(inner) + "," +
        std::to_string(hh) + "," + std::to_string(font) + "," + std::to_string(colour) + ",0,0,1,3,\"" +
        nextion::quote(text) + "\"");
  };
  int at = y + kPad;
  if (title_h) {
    xstr(at, 40, kTitleFont, n.colour, shorten(kTitleFont, n.what.title, inner, false));
    at += title_h;
  }
  for (const auto &l : lines) {
    xstr(at, kLineH + 2, kTextFont, kText, l);
    at += kLineH;
  }
  put("tsw 255,0");  // the page's objects take no touch under the card
  put("sendxy=1");   // ... a touch anywhere is reported instead: it closes the card
  note_drawn_ = true;
}

/* A touch on the card (`dismissed`), or the item emptied: the page as it is now. Dismissed, the item goes to NULL:
   a rule sees the notification read (and may send the next one), and every panel showing it takes it away. Its
   echo (NULL) changes nothing here; the same text sent again after it shows again. */
void Engine::close_note(bool dismissed) {
  note_.reset();
  if (dismissed && !notify_item_.empty() && cb_.update)
    cb_.update(notify_item_, "NULL");
  if (!note_drawn_)
    return;
  note_drawn_ = false;
  if (link_)
    sink_.send("sendxy=0");
  if (!shown_.empty())
    show_physical(shown_);
}

/* Relays that follow an item switch even while another page is shown; those
   following `item`, or all with nullptr. An item that is NULL or UNDEF (openHAB
   restarting, before its persistence restores it) switches nothing: the relay
   stays as it is, and openHAB, once connected, is told its state -- once. */
void Engine::follow_relays(const std::string *item) {
  for (int i = 0; i < relay_count(); i++) {
    const cJSON *r = relay_ref(slot(member(config_, "home"), "relays", i));
    if (!r || (item && str(r, "item") != *item) || !has_state(r))
      continue;
    if (state_of(r).undefined()) {
      if (status_.openhab && !relay_told_[i] && cb_.command) {
        relay_told_[i] = true;
        relay_pending_[i] = false;
        cb_.command(str(r, "item"), relays_[i] ? "ON" : "OFF");
      }
      continue;
    }
    relay_told_[i] = false;
    const bool v = on(r);
    if (relay_pending_[i]) {
      relay_pending_[i] = false;
      if (v != relays_[i] && cb_.command)
        cb_.command(str(r, "item"), relays_[i] ? "ON" : "OFF");
    } else if (v != relays_[i]) {
      relays_[i] = v;
      if (cb_.relay)
        cb_.relay(i, v);
      relay_tiles();   // a relay's tile shows it (it has no item of its own to be bound to)
    }
  }
}

void Engine::redraw_states() {
  follow_relays(nullptr);
  for (const auto &b : bindings_)
    b.draw();
  if (const cJSON *page = feed_page())   // a feed's list is no binding: its state read again too
    feed_state(str(member(page, "feed"), "item"));
  std::vector<std::string> weather;   // nor are a weather feed's days
  for (const auto &[key, f] : weather_feeds_)
    weather.push_back(key.substr(0, key.find('|')));
  for (const std::string &item : weather)
    weather_feed_state(item);
}

void Engine::idle(int64_t now_ms) {
  now_ms_ = now_ms;
  meridiem_tick();
  cover_tick();
  thermo_tick();
  keypad_tick();
  if (slider_resync_ && !slider_held()) {   // the finger off the slider a while: it shows what the item says
    slider_resync_ = false;
    if (const cJSON *page = current_ == "home" ? nullptr : page_config(current_)) {
      if (shown_ == "light")
        light_refresh(page);
    }
  }
  if (start_at_ms_ && now_ms >= start_at_ms_) {   // the boot page has been there long enough (start())
    start_at_ms_ = 0;
    if (shown_ == "boot" && !status_.setup)
      show_current();
  }
  if (pending_ && now_ms - pending_->at >= release_wait_ms_) {   // no swipe came: the release counts
    const Pending p = *pending_;
    pending_.reset();
    act(p.page, p.component, p.value);
  } else if (draw_rest_until_ms_ - now_ms > kPressRestMs) {
    draw_rest_until_ms_ = now_ms;   // the clock went back (the host tests'): no rest from the future
  } else if (!pending_ && now_ms >= draw_rest_until_ms_ && (!logo_queue_.empty() || cover_job_)) {
    draw_next_logo();   // not while a touch waits: it comes first
    if (logo_queue_.empty()) {
      draw_art_step();
      draw_image_step();
    }
    draw_rest_until_ms_ = now_ms + kDrawRestMs;   // then a rest: the display can report a touch
  }
  fade_tick();
  confirm_tick();
  image_tick();
  feed_tick();
  weather_feed_tick();
  if (wheel_pending_ && now_ms - wheel_sent_ms_ >= kSlideMs)
    send_wheel(true);
  if (colour_after_on_ && now_ms >= colour_after_on_->until_ms)
    colour_after_on_.reset();   // the light did not come on: the colour is not sent later by surprise
  if (prefetch_at_ >= 0 && now_ms >= prefetch_at_) {
    prefetch_at_ = -1;
    prefetch_options();
  }
  if (touched_ms_ < 0)
    touched_ms_ = now_ms;
  // a player that plays stays (and the volume card over it): what plays is what one looks at
  const cJSON *shown_page = current_ == "home" ? nullptr : page_config(current_);
  const bool playing = shown_page && type_of(shown_page) == PageType::Media && media_playing(shown_page);
  // the time on another page counts from leaving the start page at the earliest (not from a notification either);
  // a keypad with "stay" never goes back (an alarm panel by the door)
  if (current_ == start_page() || asleep_ || note_ || playing || stays(shown_page))
    start_ms_ = now_ms;
  else if (settings_.home_after > 0 && started_ &&
           now_ms - std::max(touched_ms_, start_ms_) >= settings_.home_after * 1000LL) {
    start_ms_ = now_ms;
    open(start_page(), false);
  }
  screen_tick();
  // numbers from items go into the stored configuration once they settle
  if (!remember_.empty() && now_ms - remember_at_ >= 5000) {
    if (cb_.remember)
      for (const auto &[key, value] : remember_)
        cb_.remember(key, value);
    remember_.clear();
    const std::map<std::string, const std::string *> items = {{"brightness", &screen_.brightness_item},
                                                              {"idle_brightness", &screen_.idle_brightness_item},
                                                              {"idle_after", &screen_.idle_after_item},
                                                              {"touch_volume", &screen_.touch_volume_item},
                                                              {"notification_volume", &screen_.notify_volume_item}};
    if (cb_.command)
      for (const auto &[key, value] : command_)
        if (!items.at(key)->empty())
          cb_.command(*items.at(key), std::to_string(value));
    command_.clear();
  }
}

// ----------------------------------------------------------------- screen --

/* A page that stays once open (a keypad's "stay"): not left for the start page by itself. */
bool Engine::stays(const cJSON *page) const {
  return page && type_of(page) == PageType::Keypad && flag(page, "stay");
}

void Engine::show_current() {
  if (asleep_)
    show_physical("blank");
  else if (confirm_)   // a tile's question over its page
    show_physical("qr");
  else
    show_physical(current_ == "home" ? home_page() : template_of(page_config(current_)));
}

void Engine::set_level(int level) {
  level = std::clamp(level, 0, 100);
  if (level == level_)
    return;
  level_ = level;
  send("dim=" + std::to_string(level));
}

bool Engine::night_now() const {
  if (!screen_.night_item.empty()) {
    appoh::ItemState s;
    return cb_.state && cb_.state(screen_.night_item, s) && s.state == "ON";
  }
  if (screen_.night_from < 0 || now_ < 1000000000)  // no window, or no time yet
    return false;
  struct tm t;
  localtime_r(&now_, &t);
  return in_night(t.tm_hour * 60 + t.tm_min, screen_.night_from, screen_.night_to);
}

/* In use: the brightness; idle_after s without a touch: the idle one; at
   night, or idle at 0 %: off -- the black page, so the touch that wakes it
   presses nothing; it opens home. */
void Engine::screen_tick() {
  // nothing while the display is away (rewritten, restarting): a command in an
  // upload's data breaks it
  if (!started_ || shown_.empty())
    return;
  const ScreenSettings &s = screen_;
  // display.screen.wake's item ON (a motion sensor): as if touched all the while, at night too; idle_after counts
  // from when it goes off. A screen it wakes comes on as a touch wakes it (on the start page).
  appoh::ItemState w;
  const bool woken = !s.wake_item.empty() && cb_.state && cb_.state(s.wake_item, w) &&
                     (w.state == "ON" || w.state == "OPEN");
  if (woken != woken_) {
    woken_ = woken;
    touched_ms_ = now_ms_;
  }
  // a card that keeps the screen on (wake_and_keep_on): as if just touched until it is closed
  const int64_t quiet = (note_ && note_->keep) || woken ? 0 : now_ms_ - touched_ms_;
  const bool idle = s.idle_after > 0 && quiet >= s.idle_after * 1000LL;
  bool off = false;
  int level = s.brightness;
  if (night_now())
    off = quiet >= (s.idle_after > 0 ? s.idle_after : 60) * 1000LL;
  else if (idle) {
    level = s.idle_brightness;
    off = level <= 0;
  }
  if (off) {
    if (!asleep_) {
      drop_confirm();   // unanswered: the tile's page under the black one
      asleep_ = true;
      set_level(0);
      show_physical("blank");
    }
    return;
  }
  if (asleep_) {
    asleep_ = false;
    if (!stays(current_ == "home" ? nullptr : page_config(current_))) {   // woken on the start page
      current_ = start_page();
      history_.clear();
    }
    show_current();
  }
  set_level(level);
}

/* An item of display.screen changed in openHAB: the panel takes the number
   (openHAB wins) and keeps it in its configuration once it settles. */
void Engine::screen_item(const std::string &item) {
  appoh::ItemState st;
  if (item.empty() || !cb_.state || !cb_.state(item, st) || !st.has_numeric || st.undefined())
    return;
  const int v = static_cast<int>(st.numeric + 0.5);
  struct Key { const std::string &item; int &value, &stored; const char *name; int low, high; };
  for (const Key k : {Key{screen_.brightness_item, screen_.brightness, settings_.screen.brightness, "brightness", 1, 100},
                      Key{screen_.idle_brightness_item, screen_.idle_brightness, settings_.screen.idle_brightness,
                          "idle_brightness", 0, 100},
                      Key{screen_.idle_after_item, screen_.idle_after, settings_.screen.idle_after, "idle_after", 0, 3600},
                      Key{screen_.touch_volume_item, screen_.touch_volume, settings_.screen.touch_volume, "touch_volume",
                          0, 100},
                      Key{screen_.notify_volume_item, screen_.notify_volume, settings_.screen.notify_volume,
                          "notification_volume", 0, 100}}) {
    if (k.item != item)
      continue;
    k.value = std::clamp(v, k.low, k.high);
    if (k.value != k.stored) {
      k.stored = k.value;
      remember_[k.name] = k.value;
      remember_at_ = now_ms_;
    }
  }
}

/* A configuration: its screen numbers -- but where an item is linked, what
   openHAB says (and that is kept in the configuration too), unless the
   number was just changed here (the web interface): that goes to the item. */
void Engine::screen_config(const ScreenSettings &before) {
  ScreenSettings &stored = settings_.screen;
  screen_ = stored;
  struct Key { const std::string &item; int &value, &stored; int was; const std::string &was_item; const char *name; };
  for (const Key k : {Key{stored.brightness_item, screen_.brightness, stored.brightness, before.brightness,
                          before.brightness_item, "brightness"},
                      Key{stored.idle_brightness_item, screen_.idle_brightness, stored.idle_brightness,
                          before.idle_brightness, before.idle_brightness_item, "idle_brightness"},
                      Key{stored.idle_after_item, screen_.idle_after, stored.idle_after, before.idle_after,
                          before.idle_after_item, "idle_after"},
                      Key{stored.touch_volume_item, screen_.touch_volume, stored.touch_volume, before.touch_volume,
                          before.touch_volume_item, "touch_volume"},
                      Key{stored.notify_volume_item, screen_.notify_volume, stored.notify_volume, before.notify_volume,
                          before.notify_volume_item, "notification_volume"}}) {
    if (k.item.empty())
      continue;
    appoh::ItemState st;
    const bool known = cb_.state && cb_.state(k.item, st) && st.has_numeric && !st.undefined();
    const int item_value = known ? static_cast<int>(st.numeric + 0.5) : k.stored;
    // changed here with the same item linked before: the web interface's -- else openHAB wins
    if (screen_known_ && k.item == k.was_item && k.stored != k.was) {
      if (cb_.command && item_value != k.stored)
        cb_.command(k.item, std::to_string(k.stored));
    } else if (known && item_value != k.stored) {
      k.value = k.stored = item_value;
      remember_[k.name] = item_value;
      remember_at_ = now_ms_;
    }
  }
  screen_known_ = true;
}

void Engine::tick(time_t now) {
  const bool new_minute = now / 60 != now_ / 60;
  const bool new_second = now != now_;
  now_ = now;
  if (new_minute) {
    draw_clock();
    media_clock();
  }
  /* Rules by a date match by the time of day too ("from", "until") and by the day (after midnight): what shows an
     item holding a date drawn again each minute -- unchanged, nothing goes to the display. */
  if (new_minute && dated_rules_) {
    const std::vector<Binding> now_bound = bindings_;
    for (const auto &b : now_bound) {
      appoh::ItemState st;
      if (cb_.state && cb_.state(b.item, st) && state_epoch(st) >= 0)
        b.draw();
    }
  }
  // the info page follows uptime, memory and temperature while it is shown
  if (new_second && current_ != "home")
    if (const cJSON *page = page_config(current_); page && type_of(page) == PageType::System && shown_ == template_of(page))
      draw_system(page);
  if (new_second && shown_ == "netpage" && now % 5 == 0)   // the addresses change seldom
    draw_network_page();
}

}  // namespace appdisplay

