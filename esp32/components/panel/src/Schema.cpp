/*
   Validation of the panel configuration.

   Hand-written rather than driven by a JSON Schema document: the rules that
   matter most -- a button opening a page that exists, a page id used once --
   cross-reference parts of the document, which a schema validator on a
   microcontroller would not check anyway.
*/

#include "panel/Schema.h"
#include "sound/Sound.h"

#include <cJSON.h>

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <initializer_list>
#include <tuple>
#include <map>
#include <set>

namespace panel {
namespace {

/* "HH:MM", 00:00 to 23:59: a time of day (the night's from and to, a date rule's). */
bool clock_time(const char *t) {
  int h, m;
  char rest;
  return t && std::strlen(t) == 5 && std::sscanf(t, "%d:%d%c", &h, &m, &rest) == 2 && h >= 0 && h <= 23 && m >= 0 &&
         m <= 59;
}

/* What the display offers per page type; more would have nowhere to go. */
constexpr int kMaxButtons = 12;   // the NSPanel shows the first 8, the ESP32-S3-4848S040 and the NSPanel Pro 12 (three rows)
constexpr int kMaxStatusIcons = 10;
constexpr int kMaxValueRows = 2;
constexpr int kMaxShortcuts = 12;   // three rows of four
constexpr int kMaxInfoLines = 2;
constexpr int kMaxRelays = 3;   // the third: the ESP32-S3-4848S040's, a panel without it leaves it out
constexpr int kMaxExtras = 6;   // the weather page's cards
constexpr int kMaxDays = 7;
constexpr int kMaxRows = 64;
constexpr int kMaxPages = 64;

const char *const kColors[] = {"white", "black", "red",  "green",      "blue",
                               "yellow", "brown", "grey", "light-grey", "dark-grey"};
// the theme's colours, wherever a colour goes -- not in the theme itself
const char *const kThemeColors[] = {"theme-accent", "theme-text", "theme-dim"};
const std::initializer_list<const char *> kPageTypes = {"buttons", "entities", "cover", "light", "media", "weather", "qr", "system",
                                  "media_favorites", "thermostat", "keypad", "image",
                                  "video", "spotify"};   // the NSPanel Pro's own: taken, left out here
/* The settings page is built in: always there, never configured; a page
   refers to it by this id like to any other. */
const char *const kSettingsId = "settings";
/* So is the info page; a page "info" (of type "system") only gives it a title. */
const char *const kInfoId = "info";

/* The page types that may be in the swipe row (besides home): those without gestures of their own across the page --
   a list's or the weather's sheets come before the next page (Engine::swipe); the thermostat's ring takes its own
   (a swipe there is none), the keypad's keys and buttons ignore a finger that moved (the display design). */
bool swipe_type(const std::string &t) {
  return t == "buttons" || t == "entities" || t == "weather" || t == "qr" || t == "system" || t == "thermostat" ||
         t == "keypad" || t == "image" || t == "video";
}

class Validator {
 public:
  explicit Validator(std::vector<Issue> &issues) : issues_(issues) {}

  void document(const cJSON *root) {
    if (!cJSON_IsObject(root)) {
      fail("", "the configuration must be a JSON object");
      return;
    }
    const cJSON *version = cJSON_GetObjectItem(root, "version");
    if (!cJSON_IsNumber(version) || version->valueint != kSchemaVersion || version->valuedouble != kSchemaVersion) {
      fail("version", "must be " + std::to_string(kSchemaVersion));
      return;  // the rest would be read against the wrong rules
    }
    allowed(root, "", {"version", "display", "home", "swipe", "pages"});
    if (const cJSON *d = cJSON_GetObjectItem(root, "display"))
      display(d, "display");

    /* Page ids first: everything else refers to them. */
    const cJSON *pages = cJSON_GetObjectItem(root, "pages");
    if (pages && !cJSON_IsArray(pages))
      fail("pages", "must be an array");
    int index = 0;
    for (const cJSON *p = cJSON_IsArray(pages) ? pages->child : nullptr; p; p = p->next, index++) {
      const cJSON *id = cJSON_GetObjectItem(p, "id");
      if (cJSON_IsString(id) && std::strcmp(id->valuestring, kSettingsId) == 0)
        fail(at("pages", index) + ".id", "\"settings\" is the panel's settings page, which is built in");
      else if (cJSON_IsString(id) && (std::strcmp(id->valuestring, "next") == 0 ||
                                      std::strcmp(id->valuestring, "previous") == 0))
        fail(at("pages", index) + ".id", "\"" + std::string(id->valuestring) +
                                             "\" is what a hardware button's \"open\" steps through the swipe row with");
      else if (cJSON_IsString(id) && std::strcmp(id->valuestring, kInfoId) == 0 &&
               !(cJSON_IsString(cJSON_GetObjectItem(p, "type")) &&
                 std::strcmp(cJSON_GetObjectItem(p, "type")->valuestring, "system") == 0))
        fail(at("pages", index) + ".id", "\"info\" is the panel's info page, which is built in (of type \"system\")");
      else if (cJSON_IsString(id) && !ids_.insert(id->valuestring).second)
        fail(at("pages", index) + ".id", "\"" + std::string(id->valuestring) + "\" is used by another page");
      else if (cJSON_IsString(id) && cJSON_IsString(cJSON_GetObjectItem(p, "type")))
        types_[id->valuestring] = cJSON_GetObjectItem(p, "type")->valuestring;
    }
    if (index > kMaxPages)
      fail("pages", "at most " + std::to_string(kMaxPages) + " pages");

    index = 0;
    for (const cJSON *p = cJSON_IsArray(pages) ? pages->child : nullptr; p; p = p->next, index++)
      page(p, at("pages", index));

    if (const cJSON *home_obj = cJSON_GetObjectItem(root, "home"))
      home(home_obj, "home");

    if (const cJSON *swipe = cJSON_GetObjectItem(root, "swipe")) {
      if (!cJSON_IsArray(swipe)) {
        fail("swipe", "must be an array of page ids");
      } else {
        // its first page is the start page (home unless the row begins with another one; home only if named)
        index = 0;
        std::set<std::string> seen;
        for (const cJSON *s = swipe->child; s; s = s->next, index++) {
          if (cJSON_IsString(s) && !seen.insert(s->valuestring).second)
            fail(at("swipe", index), "is in the swipe row twice");
          if (cJSON_IsString(s) && std::strcmp(s->valuestring, "home") == 0)
            continue;
          page_ref(s, at("swipe", index));
          // only these types (Engine::swipe_row skips others too); the rest open from a tile or a shortcut
          if (!cJSON_IsString(s))
            continue;
          const std::string id = s->valuestring;
          const std::string type = id == kInfoId ? "system" : id == kSettingsId ? "settings"
                                   : types_.count(id) ? types_[id] : "";
          if (!type.empty() && !swipe_type(type))
            fail(at("swipe", index), "only buttons, entities, weather, qr, image, video, thermostat, keypad and info pages can be in the swipe row; a page "
                                     "of type \"" + type + "\" opens from a tile or a shortcut");
        }
      }
    }
  }

 private:
  std::vector<Issue> &issues_;
  std::set<std::string> ids_;
  std::map<std::string, std::string> types_;   // page id -> type

  void fail(const std::string &path, const std::string &message) {
    if (issues_.size() < kMaxIssues)
      issues_.push_back({path, message});
  }

  static std::string at(const std::string &path, int index) { return path + "[" + std::to_string(index) + "]"; }
  static std::string member(const std::string &path, const char *name) {
    return path.empty() ? name : path + "." + name;
  }

  /* Unknown members are refused rather than ignored: a typo such as "itme"
     would otherwise silently do nothing, which is the hardest kind of mistake
     to find on a wall panel. */
  void allowed(const cJSON *obj, const std::string &path, std::initializer_list<const char *> names) {
    for (const cJSON *it = obj->child; it; it = it->next) {
      bool known = false;
      for (const char *n : names)
        known = known || (it->string && std::strcmp(it->string, n) == 0);
      if (!known)
        fail(member(path, it->string ? it->string : "?"), "unknown member");
    }
  }

  /* An object, or a report that it is not. */
  bool object(const cJSON *v, const std::string &path) {
    if (cJSON_IsObject(v))
      return true;
    fail(path, "must be an object");
    return false;
  }

  void string(const cJSON *obj, const char *name, const std::string &path, bool required, size_t max_len = 200) {
    const cJSON *v = cJSON_GetObjectItem(obj, name);
    if (!v) {
      if (required)
        fail(member(path, name), "is required");
      return;
    }
    if (!cJSON_IsString(v))
      fail(member(path, name), "must be a string");
    else if (std::strlen(v->valuestring) > max_len)
      fail(member(path, name), "longer than " + std::to_string(max_len) + " characters");
  }

  void boolean(const cJSON *obj, const char *name, const std::string &path) {
    const cJSON *v = cJSON_GetObjectItem(obj, name);
    if (v && !cJSON_IsBool(v))
      fail(member(path, name), "must be true or false");
  }

  void one_of(const cJSON *obj, const char *name, const std::string &path, std::initializer_list<const char *> values,
              bool required = false) {
    const cJSON *v = cJSON_GetObjectItem(obj, name);
    if (!v) {
      if (required)
        fail(member(path, name), "is required");
      return;
    }
    if (cJSON_IsString(v))
      for (const char *x : values)
        if (std::strcmp(v->valuestring, x) == 0)
          return;
    std::string list;
    for (const char *x : values)
      list += (list.empty() ? "" : ", ") + std::string(x);
    fail(member(path, name), "must be one of: " + list);
  }

  static bool valid_item_name(const char *s) {
    if (!*s)
      return false;
    for (; *s; s++)
      if (!((*s >= 'a' && *s <= 'z') || (*s >= 'A' && *s <= 'Z') || (*s >= '0' && *s <= '9') || *s == '_'))
        return false;
    return true;
  }

  static bool valid_slug(const char *s) {
    const size_t n = std::strlen(s);
    if (n == 0 || n > 24 || s[0] == '-' || s[n - 1] == '-')
      return false;
    for (; *s; s++)
      if (!((*s >= 'a' && *s <= 'z') || (*s >= '0' && *s <= '9') || *s == '-'))
        return false;
    return true;
  }

  void item_name(const cJSON *v, const std::string &path) {
    if (!cJSON_IsString(v) || !valid_item_name(v->valuestring))
      fail(path, "must be an openHAB item name (A-Z a-z 0-9 _)");
  }

  /* `name` holding {"item": "..."}; required unless said otherwise. A weather
     icon reference may also name its icon set ("codes"). */
  void item_ref(const cJSON *obj, const char *name, const std::string &path, bool required = false,
                bool weather = false) {
    const cJSON *v = cJSON_GetObjectItem(obj, name);
    if (!v || cJSON_IsNull(v)) {
      if (required)
        fail(member(path, name), "is required");
      return;
    }
    const std::string p = member(path, name);
    if (!object(v, p))
      return;
    if (weather)
      allowed(v, p, {"item", "codes"});
    else
      allowed(v, p, {"item", "format", "factor", "decimals"});
    decimals(v, p);
    item_name(cJSON_GetObjectItem(v, "item"), member(p, "item"));
    format(v, p);
    if (const cJSON *codes = cJSON_GetObjectItem(v, "codes"))
      if (!cJSON_IsString(codes) || !valid_slug(codes->valuestring))
        fail(member(p, "codes"), "must be an icon set id such as \"openweathermap\"");
  }

  /* display.screen: brightness, idle brightness and time, the night. */
  void screen_settings(const cJSON *s, const std::string &path) {
    if (!object(s, path))
      return;
    // the NSPanel Pro's own (docs/panel-config.schema.json, "x-nspanel-pro"): taken, so a configuration of one panel
    // goes to the other, and ignored here -- who drives the screen, the brightness by the light sensor, the proximity
    allowed(s, path, {"brightness", "idle_brightness", "idle_after", "night", "control", "auto_brightness",
                      "brightness_dark", "brightness_bright", "wake_on_approach", "wake"});
    one_of(s, "control", path, {"ohpanel", "ewelink"});
    boolean(s, "auto_brightness", path);
    boolean(s, "wake_on_approach", path);
    for (const char *k : {"brightness_dark", "brightness_bright"})
      if (const cJSON *v = cJSON_GetObjectItem(s, k);
          v && (!cJSON_IsNumber(v) || v->valuedouble != v->valueint || v->valueint < 1 || v->valueint > 100))
        fail(member(path, k), "must be 1 to 100 (%)");
    screen_number(s, "brightness", path, 1, 100, "1 to 100 (%)");
    screen_number(s, "idle_brightness", path, 0, 100, "0 (off) to 100 (%)");
    screen_number(s, "idle_after", path, 0, 3600, "0 (never) to 3600 (seconds)");
    // an item whose ON (OPEN) holds the screen on: a motion sensor's
    if (const cJSON *w = cJSON_GetObjectItem(s, "wake"); w && object(w, member(path, "wake"))) {
      allowed(w, member(path, "wake"), {"item"});
      item_name(cJSON_GetObjectItem(w, "item"), member(member(path, "wake"), "item"));
    }
    const cJSON *n = cJSON_GetObjectItem(s, "night");
    if (!n)
      return;
    const std::string p = member(path, "night");
    if (!object(n, p))
      return;
    allowed(n, p, {"from", "to", "item"});
    if (cJSON_GetObjectItem(n, "item")) {
      item_name(cJSON_GetObjectItem(n, "item"), member(p, "item"));
      if (cJSON_GetObjectItem(n, "from") || cJSON_GetObjectItem(n, "to"))
        fail(p, "either \"from\" and \"to\" or an \"item\", not both");
      return;
    }
    for (const char *k : {"from", "to"}) {
      const cJSON *t = cJSON_GetObjectItem(n, k);
      if (!cJSON_IsString(t) || !clock_time(t->valuestring))
        fail(member(p, k), "must be a time such as \"23:00\"");
    }
  }

  /* display.sound: the tones of a touch and of the notifications, their volumes, an item that plays one, the
     melodies of one's own that each of them may name. */
  void sound_settings(const cJSON *s, const std::string &path) {
    if (!object(s, path))
      return;
    allowed(s, path, {"touch", "touch_volume", "notifications", "notification_volume", "play", "melodies"});
    screen_number(s, "touch_volume", path, 0, 100, "0 (silent) to 100 (%)");
    screen_number(s, "notification_volume", path, 0, 100, "0 (silent) to 100 (%)");
    std::vector<std::string> own;   // the melodies' names, for the tones
    if (const cJSON *m = cJSON_GetObjectItem(s, "melodies")) {
      const std::string p = member(path, "melodies");
      if (object(m, p)) {
        if (cJSON_GetArraySize(m) > static_cast<int>(sound::kMaxOwnMelodies))
          fail(p, "at most " + std::to_string(sound::kMaxOwnMelodies) + " melodies");
        for (const cJSON *e = m->child; e; e = e->next) {
          const std::string name = e->string ? e->string : "", q = member(p, name.c_str());
          std::string error;
          std::vector<sound::Note> notes;
          if (!sound::melody_name(name, &error))
            fail(q, error);
          else if (!cJSON_IsString(e) || std::strlen(e->valuestring) > sound::kMaxMelodyText)
            fail(q, "must be a melody (RTTTL) of at most " + std::to_string(sound::kMaxMelodyText) + " characters");
          else if (!sound::melody_notes(e->valuestring, notes, &error))
            fail(q, "is no melody (RTTTL): " + error);
          else
            own.push_back(name);
        }
      }
    }
    tone(s, "touch", path, own);
    if (const cJSON *n = cJSON_GetObjectItem(s, "notifications")) {
      const std::string p = member(path, "notifications");
      if (object(n, p)) {
        allowed(n, p, {"info", "warning", "alert"});
        for (const char *level : {"info", "warning", "alert"})
          tone(n, level, p, own);
      }
    }
    if (const cJSON *pl = cJSON_GetObjectItem(s, "play")) {
      const std::string p = member(path, "play");
      if (object(pl, p)) {
        allowed(pl, p, {"item"});
        item_name(cJSON_GetObjectItem(pl, "item"), member(p, "item"));
      }
    }
  }

  /* A tone of the buzzer (sound/Sound.h), a melody of display.sound.melodies (`own`), or none. */
  void tone(const cJSON *obj, const char *name, const std::string &path, const std::vector<std::string> &own) {
    const cJSON *v = cJSON_GetObjectItem(obj, name);
    if (!v)
      return;
    std::vector<std::string> names = {"none"};
    for (const std::string &t : sound::tone_names())
      names.push_back(t);
    names.insert(names.end(), own.begin(), own.end());
    if (cJSON_IsString(v) && std::find(names.begin(), names.end(), v->valuestring) != names.end())
      return;
    std::string list;
    for (const std::string &x : names)
      list += (list.empty() ? "" : ", ") + x;
    fail(member(path, name), "must be one of: " + list);
  }

  /* A number of display.screen: the number, or {"value", "item"} -- the item
     (a Dimmer or Number) is kept in step with it. */
  void screen_number(const cJSON *s, const char *name, const std::string &path, int low, int high, const char *range) {
    const cJSON *v = cJSON_GetObjectItem(s, name);
    if (!v)
      return;
    const std::string p = member(path, name);
    if (cJSON_IsObject(v)) {
      allowed(v, p, {"value", "item"});
      item_name(cJSON_GetObjectItem(v, "item"), member(p, "item"));
      v = cJSON_GetObjectItem(v, "value");
      if (!v)
        return;
      if (!cJSON_IsNumber(v) || v->valuedouble != v->valueint || v->valueint < low || v->valueint > high)
        fail(member(p, "value"), std::string("must be ") + range);
      return;
    }
    if (!cJSON_IsNumber(v) || v->valuedouble != v->valueint || v->valueint < low || v->valueint > high)
      fail(p, std::string("must be ") + range + ", or {\"value\", \"item\"}");
  }

  /* "format": "date", "time", "datetime" or a pattern (format_pattern in
     app_display: %.1f, %d, %,.0f, %s, %unit%, %%); "factor": a number other
     than 0 that multiplies the state first. */
  void format(const cJSON *obj, const std::string &path) {
    if (const cJSON *f = cJSON_GetObjectItem(obj, "factor"))
      if (!cJSON_IsNumber(f) || f->valuedouble == 0)
        fail(member(path, "factor"), "must be a number other than 0, e.g. 0.001 (W -> kW)");
    const cJSON *v = cJSON_GetObjectItem(obj, "format");
    if (!v)
      return;
    const std::string p = member(path, "format");
    const char *s = cJSON_IsString(v) ? v->valuestring : nullptr;
    if (!s || !*s || std::strlen(s) > 48) {
      fail(p, "must be \"date\", \"time\", \"datetime\", a pattern or a text of up to 48 characters");
      return;
    }
    if (!std::strchr(s, '%'))
      return;  // "date", "time", "datetime" or a fixed text
    for (const char *c = s; (c = std::strchr(c, '%')); ) {
      if (c[1] == '%') { c += 2; continue; }
      if (std::strncmp(c, "%unit%", 6) == 0) { c += 6; continue; }
      const char *k = c + 1;
      if (*k == ',') k++;
      if (*k == '.') {
        k++;
        if (!std::isdigit(static_cast<unsigned char>(*k)) || *k > '6') {
          fail(p, "has a placeholder with more than 6 decimals or none after the \".\" -- e.g. %.1f");
          return;
        }
        k++;
      }
      if (*k != 'f' && *k != 'd' && *k != 's') {
        fail(p, std::string("has an unknown placeholder at \"") + std::string(c).substr(0, 6) +
                    "\" -- %.1f, %d, %,.0f, %s, %unit% or %% (a percent sign)");
        return;
      }
      c = k + 1;
    }
  }

  /* "decimals": how many a number shows, 0 to 3. */
  void decimals(const cJSON *obj, const std::string &path) {
    const cJSON *d = cJSON_GetObjectItem(obj, "decimals");
    if (d && (!cJSON_IsNumber(d) || d->valueint < 0 || d->valueint > 3 || d->valuedouble != d->valueint))
      fail(member(path, "decimals"), "must be 0, 1, 2 or 3");
  }

  /* A field of an info line: an item, a fixed text or (the left field) an
     icon; with a text colour, the left one also as a badge (bg). */
  void field(const cJSON *obj, const char *name, const std::string &path, bool may_icon = false) {
    const cJSON *v = cJSON_GetObjectItem(obj, name);
    if (!v || cJSON_IsNull(v))
      return;
    const std::string p = member(path, name);
    if (!object(v, p))
      return;
    if (may_icon)
      allowed(v, p, {"item", "format", "factor", "text", "icon", "color", "bg", "value_style"});
    else
      allowed(v, p, {"item", "format", "factor", "text", "color", "value_style"});
    rules(v, p);
    if (cJSON_GetObjectItem(v, "value_style") && !cJSON_GetObjectItem(v, "item") && !rules_own_items(v))
      fail(member(p, "value_style"), "needs an \"item\" (it follows the item's state), or one in each rule");
    const cJSON *item = cJSON_GetObjectItem(v, "item");
    const cJSON *text = cJSON_GetObjectItem(v, "text");
    const cJSON *glyph = cJSON_GetObjectItem(v, "icon");
    if ((item != nullptr) + (text != nullptr) + (glyph != nullptr) != 1)
      fail(p, may_icon ? "needs one of \"item\", \"text\" or \"icon\"" : "needs either \"item\" or \"text\"");
    if (glyph)
      icon(v, p);
    color(v, p);
    if (const cJSON *bg = cJSON_GetObjectItem(v, "bg"))
      color_value(bg, member(p, "bg"));
    if (item)
      item_name(item, member(p, "item"));
    if (text)
      string(v, "text", p, false, 64);
    format(v, p);
  }

  void display(const cJSON *d, const std::string &path) {
    if (!object(d, path))
      return;
    allowed(d, path, {"language", "date_format", "time_format", "background", "theme", "texts", "home_after", "screen",
                      "sound", "notifications", "open_page", "current_page", "start_page", "page_fade", "cover_reveal",
                      "weather_animation", "background_picture", "background_dim"});   // the last three: the NSPanel Pro's and the S3's, ignored by the NSPanel
    // "texts", words of one's own up to 0.28: taken from an older configuration, does nothing
    if (const cJSON *v = cJSON_GetObjectItem(d, "weather_animation");
        v && (!cJSON_IsNumber(v) || v->valuedouble != v->valueint || v->valueint < 0 || v->valueint > 100))
      fail(member(path, "weather_animation"), "must be 0 (still) to 100 (%)");
    if (const cJSON *v = cJSON_GetObjectItem(d, "background_dim");
        v && (!cJSON_IsNumber(v) || v->valuedouble != v->valueint || v->valueint < 0 || v->valueint > 90))
      fail(member(path, "background_dim"), "must be 0 to 90 (%)");
    // how the media page's cover appears (Cover.h)
    one_of(d, "cover_reveal", path, {"dissolve", "center", "sharpen", "wipe"});
    // a swipe to another page fades out and in, that many ms each way (0: not)
    if (const cJSON *f = cJSON_GetObjectItem(d, "page_fade"))
      if (!cJSON_IsNumber(f) || f->valueint < 0 || f->valueint > 1000)
        fail(member(path, "page_fade"), "must be 0 (off) to 1000 (ms)");
    // a String item whose new states show as notifications: "level|title|text"
    if (const cJSON *n = cJSON_GetObjectItem(d, "notifications")) {
      const std::string p = member(path, "notifications");
      if (object(n, p)) {
        allowed(n, p, {"item", "wake_and_keep_on"});
        item_name(cJSON_GetObjectItem(n, "item"), member(p, "item"));
        // the least level that wakes the screen and keeps it on until the card is closed
        one_of(n, "wake_and_keep_on", p, {"info", "warning", "alert", "never"});
      }
    }
    // an item whose state, a page id, opens that page; the panel sets it to NULL after
    if (const cJSON *o = cJSON_GetObjectItem(d, "open_page")) {
      const std::string p = member(path, "open_page");
      if (object(o, p)) {
        allowed(o, p, {"item"});
        item_name(cJSON_GetObjectItem(o, "item"), member(p, "item"));
      }
    }
    // an item whose state, a page id, is the start page while it names one
    if (const cJSON *o = cJSON_GetObjectItem(d, "start_page")) {
      const std::string p = member(path, "start_page");
      if (object(o, p)) {
        allowed(o, p, {"item"});
        item_name(cJSON_GetObjectItem(o, "item"), member(p, "item"));
      }
    }
    // an item the id of each page that opens is sent to, as a command
    if (const cJSON *o = cJSON_GetObjectItem(d, "current_page")) {
      const std::string p = member(path, "current_page");
      if (object(o, p)) {
        allowed(o, p, {"item"});
        item_name(cJSON_GetObjectItem(o, "item"), member(p, "item"));
      }
    }
    if (const cJSON *screen = cJSON_GetObjectItem(d, "screen"))
      screen_settings(screen, member(path, "screen"));
    if (const cJSON *sound = cJSON_GetObjectItem(d, "sound"))
      sound_settings(sound, member(path, "sound"));
    // back to home after that many seconds without a touch on another page; 0: never
    if (const cJSON *h = cJSON_GetObjectItem(d, "home_after"))
      if (!cJSON_IsNumber(h) || h->valuedouble != h->valueint || h->valueint < 0 || h->valueint > 3600)
        fail(member(path, "home_after"), "must be 0 (never) to 3600 (seconds)");
    if (const cJSON *theme = cJSON_GetObjectItem(d, "theme")) {
      const std::string p = member(path, "theme");
      if (object(theme, p)) {
        allowed(theme, p, {"accent", "text", "dim"});
        for (const char *k : {"accent", "text", "dim"})
          if (const cJSON *c = cJSON_GetObjectItem(theme, k))
            color_value(c, member(p, k), false);   // a theme colour of its own: no placeholder
      }
    }
    /* Which ids exist is decided by the display design (boards/nspanel/nextion/display-manifest.json); the display
       keeps its default background for one it does not know. */
    for (const char *k : {"background", "background_picture"})
      if (const cJSON *bg = cJSON_GetObjectItem(d, k); bg && (!cJSON_IsString(bg) || !valid_slug(bg->valuestring)))
        fail(member(path, k), "must be a background id such as \"aurora\"");
    // texts: begin
    one_of(d, "language", path, {"en", "de", "fr", "es", "it", "nl", "pt", "da", "sv", "nb", "fi", "bg", "cs", "el", "et", "ga", "hr", "hu", "lt", "lv", "mt", "pl", "ro", "sk", "sl", "uk"});
    // texts: end
    string(d, "date_format", path, false, 48);
    string(d, "time_format", path, false, 16);
  }

  void optional_item(const cJSON *obj, const std::string &path) {
    if (const cJSON *v = cJSON_GetObjectItem(obj, "item"))
      item_name(v, member(path, "item"));
  }

  static bool icon_name(const cJSON *v) {
    bool ok = cJSON_IsString(v) && *v->valuestring && std::strlen(v->valuestring) <= 64;
    for (const char *s = ok ? v->valuestring : ""; *s; s++)
      ok = ok && ((*s >= 'a' && *s <= 'z') || (*s >= '0' && *s <= '9') || *s == '-');
    return ok;
  }

  /* `animated`: a list of 2 to 8 icons shown in turn is allowed too, with an
     "interval" (ms). */
  /* "app": an Android package to start (the NSPanel Pro's; the ESP32 leaves it alone), e.g. "com.spotify.music";
     "relay": 1 to 3, the relay switched (the ESP32's, the NSPanel Pro Gen2's). Where one is given an "icon" may be left out (the app's
     own). */
  void app_or_relay(const cJSON *obj, const std::string &path) {
    if (const cJSON *v = cJSON_GetObjectItem(obj, "app")) {
      bool ok = cJSON_IsString(v) && std::strlen(v->valuestring) <= 128 && std::isalpha(static_cast<unsigned char>(v->valuestring[0]));
      int dots = 0;
      for (const char *c = ok ? v->valuestring : ""; *c && ok; c++) {
        if (*c == '.') {
          ok = c[1] && c[1] != '.';
          dots++;
        } else {
          ok = std::isalnum(static_cast<unsigned char>(*c)) || *c == '_';
        }
      }
      if (!ok || !dots)
        fail(member(path, "app"), "must be an Android package such as \"com.spotify.music\"");
    }
    if (const cJSON *v = cJSON_GetObjectItem(obj, "relay"); v && !(cJSON_IsNumber(v) && v->valueint >= 1 && v->valueint <= kMaxRelays && v->valuedouble == v->valueint))
      fail(member(path, "relay"), "must be 1 to 3 (the relay)");
  }

  void icon(const cJSON *obj, const std::string &path, bool required = false, bool animated = false) {
    const cJSON *v = cJSON_GetObjectItem(obj, "icon");
    if (!v) {
      if (required)
        fail(member(path, "icon"), "is required");
      return;
    }
    if (animated && cJSON_IsArray(v)) {
      const int n = cJSON_GetArraySize(v);
      bool ok = n >= 2 && n <= 8;
      for (const cJSON *e = v->child; e && ok; e = e->next)
        ok = icon_name(e);
      if (!ok)
        fail(member(path, "icon"), "must be an icon name, or a list of 2 to 8 shown in turn");
    } else if (!icon_name(v)) {
      fail(member(path, "icon"), "must be a Material Design Icons name such as \"desk-lamp\"");
    }
    if (const cJSON *iv = cJSON_GetObjectItem(obj, "interval")) {
      if (!animated)
        fail(member(path, "interval"), "is not allowed here");
      else if (!cJSON_IsNumber(iv) || iv->valueint < 200 || iv->valueint > 5000)
        fail(member(path, "interval"), "must be 200 to 5000 (ms)");
    }
  }

  void color_value(const cJSON *v, const std::string &path, bool theme = true) {
    if (cJSON_IsString(v)) {
      const char *s = v->valuestring;
      for (const char *c : kColors)
        if (std::strcmp(s, c) == 0)
          return;
      for (const char *c : kThemeColors)
        if (theme && std::strcmp(s, c) == 0)
          return;
      bool hex = s[0] == '#' && std::strlen(s) == 7;
      for (int i = 1; hex && i < 7; i++)
        hex = (s[i] >= '0' && s[i] <= '9') || (s[i] >= 'a' && s[i] <= 'f') || (s[i] >= 'A' && s[i] <= 'F');
      if (hex)
        return;
    }
    fail(path, theme ? "must be a palette color (white, black, red, green, blue, yellow, brown, grey, light-grey, "
                       "dark-grey), a theme color (theme-accent, theme-text, theme-dim) or #rrggbb"
                     : "must be a palette color (white, black, red, green, blue, yellow, brown, grey, light-grey, "
                       "dark-grey) or #rrggbb");
  }

  void color(const cJSON *obj, const std::string &path, const char *key = "color") {
    if (const cJSON *v = cJSON_GetObjectItem(obj, key))
      color_value(v, member(path, key));
  }

  void page_ref(const cJSON *v, const std::string &path) {
    if (!cJSON_IsString(v))
      fail(path, "must be a page id");
    else if (!ids_.count(v->valuestring) && std::strcmp(v->valuestring, kSettingsId) != 0 &&
             std::strcmp(v->valuestring, kInfoId) != 0)
      fail(path, "no page with id \"" + std::string(v->valuestring) + "\"");
  }

  /* A tile's "confirm" (or its button page's, for all its tiles): true (the standard question), false (none, where
     the page asks), or the question's own texts (Engine::draw_confirm; {label} and {to} in them). */
  void confirm_ref(const cJSON *obj, const std::string &path) {
    const cJSON *v = cJSON_GetObjectItem(obj, "confirm");
    if (!v || cJSON_IsBool(v))
      return;
    const std::string p = member(path, "confirm");
    if (!cJSON_IsObject(v)) {
      fail(p, "must be true, false or an object (\"title\", \"text\", \"icon\", \"yes\", \"no\" ...)");
      return;
    }
    allowed(v, p, {"title", "text", "icon", "icon_color", "yes", "no", "timeout"});
    string(v, "title", p, false, 64);
    string(v, "text", p, false, 200);
    icon(v, p);
    color(v, p, "icon_color");
    for (const char *k : {"yes", "no"})
      if (const cJSON *b = cJSON_GetObjectItem(v, k); b && object(b, member(p, k))) {
        if (std::strcmp(k, "yes") == 0)
          allowed(b, member(p, k), {"label", "color"});
        else
          allowed(b, member(p, k), {"label"});
        string(b, "label", member(p, k), false, 32);
        color(b, member(p, k));
      }
    if (const cJSON *t = cJSON_GetObjectItem(v, "timeout");
        t && (!cJSON_IsNumber(t) || t->valuedouble != t->valueint || t->valueint < 5 || t->valueint > 120))
      fail(member(p, "timeout"), "must be a whole number from 5 to 120 (seconds)");
  }

  void open(const cJSON *obj, const std::string &path) {
    if (const cJSON *v = cJSON_GetObjectItem(obj, "open"))
      page_ref(v, member(path, "open"));
  }

  /* `button`: a button's rules, which may also set "active" (the tile drawn active or not). */
  void rules(const cJSON *obj, const std::string &path, bool button = false, bool lock = false) {
    const cJSON *list = cJSON_GetObjectItem(obj, "value_style");
    if (!list)
      return;
    const std::string p = member(path, "value_style");
    if (!cJSON_IsArray(list)) {
      fail(p, "must be an array of rules");
      return;
    }
    int index = 0;
    for (const cJSON *r = list->child; r; r = r->next, index++) {
      const std::string rp = at(p, index);
      if (!object(r, rp))
        continue;
      if (lock)   // a thermostat's mode: whether its target may be set
        allowed(r, rp, {"below", "above", "at_most", "at_least", "equals", "locked"});
      else if (button)
        allowed(r, rp, {"below", "above", "at_most", "at_least", "equals", "within_days", "from", "until", "color",
                        "blink", "icon", "active", "layout", "item"});
      else
        allowed(r, rp, {"below", "above", "at_most", "at_least", "equals", "within_days", "from", "until", "color",
                        "blink", "icon", "icon_color", "format", "factor", "item"});
      // tested on another item's state instead of its own (the burner's, for the heating's icon)
      if (const cJSON *it = cJSON_GetObjectItem(r, "item"))
        item_name(it, member(rp, "item"));
      // what it sets: a colour, blinking (ms on and off), another icon or its colour, another format (with its
      // factor) -- a button: whether it is drawn active
      if (!cJSON_GetObjectItem(r, "color") && !cJSON_GetObjectItem(r, "blink") && !cJSON_GetObjectItem(r, "icon") &&
          !cJSON_GetObjectItem(r, "icon_color") && !cJSON_GetObjectItem(r, "format") && !cJSON_GetObjectItem(r, "active") &&
          !cJSON_GetObjectItem(r, "layout") && !cJSON_GetObjectItem(r, "locked"))
        fail(rp, lock ? "sets nothing: give \"locked\"" : button ? "sets nothing: give \"active\", \"layout\", \"color\", \"blink\" or \"icon\""
                        : "sets nothing: give \"color\", \"blink\", \"icon\", \"icon_color\" or \"format\"");
      boolean(r, "active", rp);
      boolean(r, "locked", rp);
      one_of(r, "layout", rp, {"corner", "center"});   // a button's icon place while it matches
      if (const cJSON *c = cJSON_GetObjectItem(r, "icon_color"))
        color_value(c, member(rp, "icon_color"));
      format(r, rp);
      if (cJSON_GetObjectItem(r, "factor") && !cJSON_GetObjectItem(r, "format"))
        fail(member(rp, "factor"), "goes with a \"format\" of the rule");
      if (const cJSON *b = cJSON_GetObjectItem(r, "blink"))
        if (!cJSON_IsNumber(b) || b->valuedouble != b->valueint || b->valueint < 200 || b->valueint > 2000)
          fail(member(rp, "blink"), "must be 200 to 2000 (ms)");
      if (cJSON_GetObjectItem(r, "icon"))
        icon(r, rp);
      int conditions = 0;
      for (const char *num : {"below", "above", "at_most", "at_least", "within_days"}) {
        if (const cJSON *v = cJSON_GetObjectItem(r, num)) {
          conditions++;
          // a threshold may be a group member's metadata ("@warn", entity pages with "metadata")
          const bool ref = num[0] != 'w' && cJSON_IsString(v) && v->valuestring[0] == '@' && v->valuestring[1];
          if (!cJSON_IsNumber(v) && !ref)
            fail(member(rp, num), num[0] == 'w' ? "must be a number" : "must be a number or \"@key\" (metadata)");
        }
      }
      // a date rule's times of day: the window's first day from, the date's own day until
      for (const char *t : {"from", "until"})
        if (const cJSON *v = cJSON_GetObjectItem(r, t)) {
          if (!cJSON_GetObjectItem(r, "within_days"))
            fail(member(rp, t), "goes with \"within_days\"");
          else if (!cJSON_IsString(v) || !clock_time(v->valuestring))
            fail(member(rp, t), "must be a time, \"HH:MM\"");
        }
      if (const cJSON *v = cJSON_GetObjectItem(r, "equals")) {
        conditions++;
        if (!cJSON_IsString(v))
          fail(member(rp, "equals"), "must be a string");
      }
      if (conditions > 1)
        fail(rp, "one condition per rule");
      if (conditions == 0 && r->next)
        fail(rp, "a rule without a condition always matches, so it must be the last one");
      if (const cJSON *c = cJSON_GetObjectItem(r, "color"))
        color_value(c, member(rp, "color"));
    }
  }

  /* An array with at most `max` entries, each an object or null. */
  template <typename Fn>
  void slots(const cJSON *obj, const char *name, const std::string &path, int max, Fn each) {
    const cJSON *list = cJSON_GetObjectItem(obj, name);
    if (!list)
      return;
    const std::string p = member(path, name);
    if (!cJSON_IsArray(list)) {
      fail(p, "must be an array");
      return;
    }
    if (cJSON_GetArraySize(list) > max)
      fail(p, "at most " + std::to_string(max) + " entries");
    int index = 0;
    for (const cJSON *e = list->child; e; e = e->next, index++) {
      if (cJSON_IsNull(e))
        continue;
      if (object(e, at(p, index)))
        each(e, at(p, index));
    }
  }

  /* A date `within_days` days at most (0 to 365) and the times of day "from" / "until" with it, of `v` at `p`; false
     (said so) if wrong. */
  bool within_days(const cJSON *v, const std::string &p) {
    const cJSON *d = cJSON_GetObjectItem(v, "within_days");
    if (!cJSON_IsNumber(d) || d->valuedouble != static_cast<double>(d->valueint) || d->valueint < 0 || d->valueint > 365) {
      fail(member(p, "within_days"), "must be a whole number of days, 0 to 365");
      return false;
    }
    for (const char *t : {"from", "until"})
      if (const cJSON *c = cJSON_GetObjectItem(v, t); c && !(cJSON_IsString(c) && clock_time(c->valuestring)))
        fail(member(p, t), "must be a time, \"HH:MM\"");
    return true;
  }

  /* "on": the state that counts as on, a list of them, a number beyond a limit ({"above": 7}) or a date near
     ({"within_days": 1, "from"?, "until"?}, as a rule's). */
  void on_states(const cJSON *e, const std::string &path) {
    const cJSON *v = cJSON_GetObjectItem(e, "on");
    if (!v)
      return;
    const std::string p = member(path, "on");
    if (cJSON_IsObject(v) && cJSON_GetObjectItem(v, "within_days")) {
      allowed(v, p, {"within_days", "from", "until"});
      within_days(v, p);
      return;
    }
    if (cJSON_IsObject(v)) {
      const int n = cJSON_GetArraySize(v);
      const cJSON *k = v->child;
      const bool known = k && (!std::strcmp(k->string, "above") || !std::strcmp(k->string, "below") ||
                               !std::strcmp(k->string, "at_least") || !std::strcmp(k->string, "at_most"));
      if (n != 1 || !known || !cJSON_IsNumber(k))
        fail(p, "must be one of \"above\", \"below\", \"at_least\" or \"at_most\" with a number, e.g. {\"above\": 7}, "
                "or a date near, {\"within_days\": 1}");
      return;
    }
    const auto ok = [](const cJSON *s) {
      return cJSON_IsString(s) && s->valuestring[0] && std::strlen(s->valuestring) <= 32;
    };
    if (cJSON_IsArray(v)) {
      const int n = cJSON_GetArraySize(v);
      bool all = n >= 1 && n <= 8;
      for (const cJSON *s = v->child; s && all; s = s->next)
        all = ok(s);
      if (!all)
        fail(p, "must be a state or a list of 1 to 8 states (up to 32 characters each)");
    } else if (!ok(v)) {
      fail(p, "must be a state (up to 32 characters), a list of them or a limit such as {\"above\": 7}");
    }
  }

  /* Every rule of `obj`'s value_style names an item of its own (it needs none then). */
  static bool rules_own_items(const cJSON *obj) {
    const cJSON *list = cJSON_GetObjectItem(obj, "value_style");
    if (!cJSON_IsArray(list) || !list->child)
      return false;
    for (const cJSON *r = list->child; r; r = r->next)
      if (!cJSON_IsString(cJSON_GetObjectItem(r, "item")))
        return false;
    return true;
  }

  /* "visible": shown only while another item is on, or its condition holds (a sitemap's visibility). */
  void visibility(const cJSON *obj, const std::string &path) {
    const cJSON *v = cJSON_GetObjectItem(obj, "visible");
    if (!v)
      return;
    const std::string p = member(path, "visible");
    if (!object(v, p))
      return;
    allowed(v, p, {"item", "equals", "above", "below", "at_most", "at_least", "within_days", "from", "until"});
    item_name(cJSON_GetObjectItem(v, "item"), member(p, "item"));
    int conditions = 0;
    for (const char *k : {"equals", "above", "below", "at_most", "at_least"})
      if (const cJSON *c = cJSON_GetObjectItem(v, k)) {
        conditions++;
        if (std::strcmp(k, "equals") == 0 ? !cJSON_IsString(c) : !cJSON_IsNumber(c))
          fail(member(p, k), std::strcmp(k, "equals") == 0 ? "must be a state (text)" : "must be a number");
      }
    if (cJSON_GetObjectItem(v, "within_days")) {
      conditions++;
      within_days(v, p);
    } else {
      for (const char *t : {"from", "until"})
        if (cJSON_GetObjectItem(v, t))
          fail(member(p, t), "goes with \"within_days\"");
    }
    if (conditions > 1)
      fail(p, "one condition at most (none: while the item is on)");
  }

  void indicator(const cJSON *e, const std::string &p, bool may_open) {
    if (may_open)
      allowed(e, p, {"item", "icon", "interval", "color", "show", "on", "open", "open_when_off", "blink",
                     "value_style", "visible", "app", "relay"});
    else
      allowed(e, p, {"item", "icon", "interval", "color", "show", "on", "blink", "value_style", "visible"});
    visibility(e, p);
    rules(e, p);
    optional_item(e, p);
    on_states(e, p);
    // a shortcut taps to a page, an app or a relay: one of them
    app_or_relay(e, p);
    if (!!cJSON_GetObjectItem(e, "open") + !!cJSON_GetObjectItem(e, "app") + !!cJSON_GetObjectItem(e, "relay") > 1)
      fail(p, "takes one of \"open\", \"app\" or \"relay\"");
    icon(e, p, !cJSON_GetObjectItem(e, "app"), true);
    // "blink": the icon on and off, ms each -- one icon (several are shown in turn already)
    if (const cJSON *b = cJSON_GetObjectItem(e, "blink")) {
      if (!cJSON_IsNumber(b) || b->valuedouble != b->valueint || b->valueint < 200 || b->valueint > 2000)
        fail(member(p, "blink"), "must be 200 to 2000 (ms)");
      else if (cJSON_IsArray(cJSON_GetObjectItem(e, "icon")))
        fail(member(p, "blink"), "only with one icon (several are shown in turn already)");
    }
    color(e, p);
    one_of(e, "show", p, {"always", "when_on"});
    open(e, p);
    boolean(e, "open_when_off", p);   // older: a shortcut opens whenever it is shown now, this does nothing
  }

  void home(const cJSON *h, const std::string &path) {
    if (!object(h, path))
      return;
    allowed(h, path,
            {"relays", "values", "indoor_temperature", "outdoor_temperature", "outdoor_high", "outdoor_low",
             "weather_icon", "weather_page", "clock_page", "weather_feed",
             "status_icons", "shortcuts", "info", "style", "relay_style", "relay_height", "relays_on"});
    // its look: the clock top right (default), or large across the width with the shortcuts in a row
    one_of(h, "style", path, {"normal", "clock"});
    // the NSPanel Pro's own (docs/panel-config.schema.json, "x-nspanel-pro"): how it shows the relays, which it has no
    // buttons for -- taken, and ignored here
    one_of(h, "relay_style", path,
           {"label", "pills", "tiles", "switches", "framed", "stacked", "gradient", "gradient_info", "glass", "fill", "outline", "round",
            "neon", "app_icon", "dock", "ring", "none"});
    one_of(h, "relay_height", path, {"high", "low"});   // their buttons high (default) or low
    one_of(h, "relays_on", path, {"home", "all"});   // where it shows them: home only (default) or every page
    slots(h, "relays", path, kMaxRelays, [&](const cJSON *e, const std::string &p) {
      allowed(e, p, {"label", "text", "item", "relay", "hidden", "open", "events", "double", "triple", "hold",
                     "icon", "info"});   // icon, info: the NSPanel Pro's own
      string(e, "label", p, false, 24);
      item_ref(e, "text", p);   // the label from an item's state, the fixed one while it has none
      item_ref(e, "info", p);   // a value beside on or off (relay_style gradient_info)
      icon(e, p);
      optional_item(e, p);
      boolean(e, "hidden", p);
      // a button that opens a page (or the next or previous one in the swipe row): nothing else -- its relay is left
      // alone or follows an item of its own
      if (const cJSON *v = cJSON_GetObjectItem(e, "open");
          !(cJSON_IsString(v) && (std::strcmp(v->valuestring, "next") == 0 || std::strcmp(v->valuestring, "previous") == 0)))
        open(e, p);
      if (cJSON_GetObjectItem(e, "open")) {
        if (cJSON_GetObjectItem(e, "item"))
          fail(member(p, "item"), "goes without \"open\": the button opens a page (an item for the relay: \"relay\": {\"item\"})");
        if (cJSON_IsTrue(cJSON_GetObjectItem(e, "relay")))
          fail(member(p, "relay"), "the button opens a page: it switches no relay (\"relay\": {\"item\"} gives the relay an item)");
        if (cJSON_IsTrue(cJSON_GetObjectItem(e, "hidden")))
          fail(member(p, "hidden"), "a button that opens a page shows its label");
      }
      // every press, double, triple press, hold and its end to an item, as a command (SINGLE ... CLEAR): for rules
      if (const cJSON *v = cJSON_GetObjectItem(e, "events"))
        item_name(v, member(p, "events"));
      // what a double or triple press and a hold do: one of what a press does -- switch the relay, toggle an item,
      // open a page (or step the swipe row)
      for (const char *g : {"double", "triple", "hold"}) {
        const cJSON *act = cJSON_GetObjectItem(e, g);
        const std::string gp = member(p, g);
        if (!act || !object(act, gp))
          continue;
        allowed(act, gp, {"relay", "item", "open", "app"});
        const int n = !!cJSON_GetObjectItem(act, "relay") + !!cJSON_GetObjectItem(act, "item") +
                      !!cJSON_GetObjectItem(act, "open") + !!cJSON_GetObjectItem(act, "app");
        if (n != 1) {
          fail(gp, "takes one of \"relay\": true, \"item\", \"open\" or \"app\"");
          continue;
        }
        if (cJSON_GetObjectItem(act, "app")) {   // (an app started: the NSPanel Pro's)
          app_or_relay(act, gp);
          continue;
        }
        if (const cJSON *v = cJSON_GetObjectItem(act, "relay"); v && !cJSON_IsTrue(v))
          fail(member(gp, "relay"), "must be true (the button's relay switched)");
        if (const cJSON *v = cJSON_GetObjectItem(act, "item"))
          item_name(v, member(gp, "item"));
        if (const cJSON *v = cJSON_GetObjectItem(act, "open");
            !(cJSON_IsString(v) && (std::strcmp(v->valuestring, "next") == 0 || std::strcmp(v->valuestring, "previous") == 0)))
          open(act, gp);
      }
      // true, false or an item of its own
      if (const cJSON *own = cJSON_GetObjectItem(e, "relay"); cJSON_IsObject(own)) {
        allowed(own, member(p, "relay"), {"item"});
        item_name(cJSON_GetObjectItem(own, "item"), member(member(p, "relay"), "item"));
      } else {
        boolean(e, "relay", p);
      }
    });
    item_ref(h, "indoor_temperature", path);  // older name of the first value row
    slots(h, "values", path, kMaxValueRows, [&](const cJSON *e, const std::string &p) {
      allowed(e, p, {"item", "icon", "color", "format", "factor", "decimals", "value_style"});
      item_name(cJSON_GetObjectItem(e, "item"), member(p, "item"));
      rules(e, p);
      decimals(e, p);
      icon(e, p);
      color(e, p);
      format(e, p);
    });
    item_ref(h, "outdoor_temperature", path);
    item_ref(h, "outdoor_high", path);  // today's, under it
    item_ref(h, "outdoor_low", path);
    item_ref(h, "weather_icon", path, false, true);
    item_ref(h, "weather_feed", path, false, true);   // today's icon, high and low (and the temperature now) from it
    if (const cJSON *v = cJSON_GetObjectItem(h, "weather_page"))
      page_ref(v, member(path, "weather_page"));
    if (const cJSON *v = cJSON_GetObjectItem(h, "clock_page"))   // a tap on the clock or the date
      page_ref(v, member(path, "clock_page"));
    slots(h, "status_icons", path, kMaxStatusIcons, [&](const cJSON *e, const std::string &p) { indicator(e, p, false); });
    slots(h, "shortcuts", path, kMaxShortcuts, [&](const cJSON *e, const std::string &p) { indicator(e, p, true); });
    slots(h, "info", path, kMaxInfoLines, [&](const cJSON *e, const std::string &p) {
      allowed(e, p, {"left", "main", "right"});
      field(e, "left", p, true);
      field(e, "main", p);
      field(e, "right", p);
    });
  }

  void button(const cJSON *b, const std::string &p) {
    allowed(b, p, {"label", "icon", "color", "item", "action", "command", "open", "value", "always_active", "layout",
                   "value_style", "confirm", "visible", "app", "relay"});
    confirm_ref(b, p);   // asked before it switches
    visibility(b, p);
    rules(b, p, true);   // active (or not), a colour, blinking, another icon -- by the item's state
    if (cJSON_GetObjectItem(b, "value_style") && !cJSON_GetObjectItem(b, "item") && !rules_own_items(b))
      fail(member(p, "value_style"), "needs an \"item\" (it follows the item's state), or one in each rule");
    one_of(b, "layout", p, {"corner", "center"});   // the icon top left with the small line, or in the middle alone
    string(b, "label", p, false, 32);
    // without an icon only a tile that starts its app (action "app"): it shows the app's own
    {
      const cJSON *act = cJSON_GetObjectItem(b, "action");
      const bool starts_app = cJSON_GetObjectItem(b, "app") && cJSON_IsString(act) && std::strcmp(act->valuestring, "app") == 0;
      icon(b, p, !starts_app);
    }
    color(b, p);
    optional_item(b, p);
    // "app": the NSPanel Pro's (an app started; the ESP32 does nothing); "relay": the relay switched
    one_of(b, "action", p, {"toggle", "command", "open", "none", "app", "relay"});
    app_or_relay(b, p);
    string(b, "command", p, false, 64);
    open(b, p);
    one_of(b, "value", p, {"on_off", "percent", "none"});
    boolean(b, "always_active", p);

    const cJSON *action = cJSON_GetObjectItem(b, "action");
    const char *a = cJSON_IsString(action) ? action->valuestring : "";
    const bool has_item = cJSON_GetObjectItem(b, "item") != nullptr;
    if ((std::strcmp(a, "toggle") == 0 || std::strcmp(a, "command") == 0) && !has_item)
      fail(member(p, "item"), std::string("is required for action \"") + a + "\"");
    if (std::strcmp(a, "command") == 0 && !cJSON_GetObjectItem(b, "command"))
      fail(member(p, "command"), "is required for action \"command\"");
    if (std::strcmp(a, "open") == 0 && !cJSON_GetObjectItem(b, "open"))
      fail(member(p, "open"), "is required for action \"open\"");
    if (std::strcmp(a, "app") == 0 && !cJSON_GetObjectItem(b, "app"))
      fail(member(p, "app"), "is required for action \"app\"");
    if (std::strcmp(a, "relay") == 0 && !cJSON_GetObjectItem(b, "relay"))
      fail(member(p, "relay"), "is required for action \"relay\"");
  }

  /* An entity page's "feed": the String item whose state is the list (JSON), whether the panel asks for it with
     the command "refresh" as the page opens ("ask", default true), every how many seconds while it shows
     ("refresh") and how long it waits for it ("timeout"). */
  void feed_settings(const cJSON *f, const std::string &p) {
    if (!object(f, p))
      return;
    allowed(f, p, {"item", "ask", "refresh", "timeout"});
    const cJSON *item = cJSON_GetObjectItem(f, "item");
    if (!item)
      fail(member(p, "item"), "is required");
    else
      item_name(item, member(p, "item"));
    boolean(f, "ask", p);
    const auto whole = [&](const char *key, int low, int high, const char *range) {
      const cJSON *v = cJSON_GetObjectItem(f, key);
      if (v && (!cJSON_IsNumber(v) || v->valuedouble != v->valueint || v->valueint < low || v->valueint > high))
        fail(member(p, key), std::string("must be ") + range);
    };
    whole("timeout", 2, 120, "2 to 120 (seconds)");
    if (const cJSON *r = cJSON_GetObjectItem(f, "refresh"); r && !(cJSON_IsNumber(r) && r->valueint == 0 && r->valuedouble == 0))
      whole("refresh", 10, 3600, "0 (only as the page opens) or 10 to 3600 (seconds)");
    if (const cJSON *r = cJSON_GetObjectItem(f, "refresh");
        cJSON_IsFalse(cJSON_GetObjectItem(f, "ask")) && r && !(cJSON_IsNumber(r) && r->valuedouble == 0))
      fail(member(p, "refresh"), "needs \"ask\": the panel asks for the list again");
    if (cJSON_IsFalse(cJSON_GetObjectItem(f, "ask")) && cJSON_GetObjectItem(f, "timeout"))
      fail(member(p, "timeout"), "needs \"ask\": the panel waits for an answer only when it asked");
  }

  /* A row's line badge ("badge"): one to three letters and digits (Engine::draw_entities: a bus line's "S12"). */
  void badge(const cJSON *obj, const std::string &path) {
    const cJSON *v = cJSON_GetObjectItem(obj, "badge");
    if (!v)
      return;
    const char *s = cJSON_GetStringValue(v);
    const size_t n = s ? std::strlen(s) : 0;
    bool ok = n >= 1 && n <= 3;
    for (size_t i = 0; ok && i < n; i++)
      ok = (s[i] >= 'A' && s[i] <= 'Z') || (s[i] >= 'a' && s[i] <= 'z') || (s[i] >= '0' && s[i] <= '9');
    if (!ok)
      fail(member(path, "badge"), "must be one to three letters (A-Z) and digits, e.g. a line's \"S12\"");
  }

  void row(const cJSON *r, const std::string &p) {
    allowed(r, p, {"item", "label", "icon", "badge", "color", "value_color", "value_style", "format", "factor", "wide",
                   "scroll"});
    badge(r, p);
    boolean(r, "scroll", p);   // a text too long for its field scrolls (else the page's "scroll" counts)
    color(r, p, "value_color");   // the value's colour without a rule (a rule's colour comes first)
    boolean(r, "wide", p);   // this row in the wide layout (a day's date over its lessons, say)
    const cJSON *item = cJSON_GetObjectItem(r, "item");
    if (!item)
      fail(member(p, "item"), "is required");
    else
      item_name(item, member(p, "item"));
    string(r, "label", p, false, 64);
    icon(r, p);
    color(r, p);
    rules(r, p);
    format(r, p);
  }

  void page(const cJSON *pg, const std::string &p) {
    if (!object(pg, p))
      return;
    const cJSON *id = cJSON_GetObjectItem(pg, "id");
    if (!cJSON_IsString(id) || !valid_slug(id->valuestring))
      fail(member(p, "id"), "must be 1-24 characters a-z 0-9 - (not starting or ending with -)");
    one_of(pg, "type", p, kPageTypes, true);
    const cJSON *type = cJSON_GetObjectItem(pg, "type");
    const std::string t = cJSON_IsString(type) ? type->valuestring : "";
    // the info page has a title of its own in the display language
    // a cover may leave it out: its item's metadata's label then
    string(pg, "title", p, t != "system" && !(t == "cover" && cJSON_GetObjectItem(pg, "item")), 64);

    if (t == "buttons") {
      allowed(pg, p, {"id", "type", "title", "buttons", "group", "metadata", "label", "icon", "color", "value_style",
                       "only_on", "confirm"});
      confirm_ref(pg, p);   // every tile asked before it switches (a tile's own "confirm" wins)
      slots(pg, "buttons", p, kMaxButtons, [&](const cJSON *b, const std::string &bp) { button(b, bp); });
      // a group's members as the tiles, as an entity page's rows
      if (const cJSON *group = cJSON_GetObjectItem(pg, "group")) {
        item_name(group, member(p, "group"));
        if (cJSON_GetObjectItem(pg, "buttons"))
          fail(p, "needs either \"buttons\" or \"group\"");
        icon(pg, p);
        color(pg, p);
        rules(pg, p, true);
        string(pg, "metadata", p, false, 64);
        string(pg, "label", p, false, 64);
        boolean(pg, "only_on", p);   // the members on as the page opens
      } else {
        for (const char *k : {"metadata", "label", "icon", "color", "value_style", "only_on"})
          if (cJSON_GetObjectItem(pg, k))
            fail(member(p, k), "goes with \"group\"");
      }
    } else if (t == "entities") {
      allowed(pg, p, {"id", "type", "title", "rows", "group", "feed", "icon", "color", "value_style", "format",
                       "factor", "wide", "style", "metadata", "label", "value_color", "scroll"});
      const bool has_rows = cJSON_GetObjectItem(pg, "rows") != nullptr;
      const cJSON *group = cJSON_GetObjectItem(pg, "group");
      const cJSON *feed = cJSON_GetObjectItem(pg, "feed");
      if (int(has_rows) + int(group != nullptr) + int(feed != nullptr) != 1)
        fail(p, "needs one of \"rows\", \"group\" or \"feed\"");
      if (group)
        item_name(group, member(p, "group"));
      if (feed) {
        feed_settings(feed, member(p, "feed"));
        for (const char *k : {"value_style", "format", "factor"})
          if (cJSON_GetObjectItem(pg, k))
            fail(member(p, k), "is not for \"feed\": its list gives each row's value as text");
      }
      slots(pg, "rows", p, kMaxRows, [&](const cJSON *r, const std::string &rp) { row(r, rp); });
      icon(pg, p);
      color(pg, p);
      color(pg, p, "value_color");
      rules(pg, p);
      format(pg, p);
      boolean(pg, "wide", p);
      boolean(pg, "scroll", p);   // texts too long for their fields scroll (the list and the rows)
      one_of(pg, "style", p, {"list", "cards", "rows"});
      string(pg, "metadata", p, false, 64);   // a namespace of the members' metadata
      string(pg, "label", p, false, 64);      // a template: {value}, {key} of that metadata, {label}
      if (!group && (cJSON_GetObjectItem(pg, "metadata") || cJSON_GetObjectItem(pg, "label")))
        fail(p, "\"metadata\" and \"label\" are for \"group\"");
      if (has_rows && (cJSON_GetObjectItem(pg, "icon") || cJSON_GetObjectItem(pg, "value_style")))
        fail(p, "\"icon\", \"color\", \"value_style\" and \"format\" on the page are for \"group\"; give them per row");
    } else if (t == "cover") {
      allowed(pg, p, {"id", "type", "title", "icon", "item", "group", "pair", "hide_slider", "commands", "live", "style",
                      "reverse", "presets", "moving", "metadata", "from"});
      one_of(pg, "from", p, {"left", "right"});   // a gate: the side it comes in from (default right)
      boolean(pg, "live", p);   // the position sent while the finger moves on the drawing (default: when let go)
      icon(pg, p);
      // one cover ("item"), a group's members as rows ("group", its own commands to all of them) or two side by side
      // ("pair": [{item, label?}, {item, label?}], the pills choosing what the buttons move)
      const cJSON *item = cJSON_GetObjectItem(pg, "item"), *group = cJSON_GetObjectItem(pg, "group");
      const cJSON *pair = cJSON_GetObjectItem(pg, "pair");
      if (!item && !group && !pair)
        fail(member(p, "item"), "is required (or \"group\" or \"pair\")");
      else if (pair && (item || group))
        fail(member(p, "pair"), "goes without \"item\" or \"group\"");
      else if (item && group)
        fail(member(p, "group"), "goes without \"item\"");
      if (pair) {
        const std::string pp = member(p, "pair");
        if (!cJSON_IsArray(pair) || cJSON_GetArraySize(pair) != 2) {
          fail(pp, "must be a list of two covers");
        } else {
          int k = 0;
          for (const cJSON *e = pair->child; e; e = e->next, k++) {
            const std::string ep = pp + "[" + std::to_string(k) + "]";
            if (!object(e, ep))
              continue;
            allowed(e, ep, {"item", "label"});
            if (const cJSON *ei = cJSON_GetObjectItem(e, "item"))
              item_name(ei, member(ep, "item"));
            else
              fail(member(ep, "item"), "is required");
            string(e, "label", ep, false, 16);
          }
        }
        for (const char *key : {"presets", "moving"})   // each cover's own, in its metadata
          if (cJSON_GetObjectItem(pg, key))
            fail(member(p, key), "goes without \"pair\" (give each cover's in its metadata)");
        if (cJSON_GetObjectItem(cJSON_GetObjectItem(pg, "commands"), "item"))
          fail(member(member(p, "commands"), "item"), "goes without \"pair\" (each cover's \"command_item\" in its metadata)");
      }
      if (item)
        item_name(item, member(p, "item"));
      if (group)
        item_name(group, member(p, "group"));
      one_of(pg, "style", p, {"shutter", "screen", "awning", "curtain", "garage", "gate"});
      boolean(pg, "reverse", p);   // the item's 0 is closed / extended
      string(pg, "metadata", p, false, 64);   // the namespace of the items' metadata (default "cover")
      item_ref(pg, "moving", p);   // UP / DOWN / STOP while it moves
      if (const cJSON *pr = cJSON_GetObjectItem(pg, "presets")) {
        const std::string pp = member(p, "presets");
        if (!cJSON_IsArray(pr) || cJSON_GetArraySize(pr) > 3) {
          fail(pp, "must be a list of up to 3 presets");
        } else {
          int k = 0;
          for (const cJSON *e = pr->child; e; e = e->next, k++) {
            const std::string ep = pp + "[" + std::to_string(k) + "]";
            if (!object(e, ep))
              continue;
            allowed(e, ep, {"label", "position"});
            string(e, "label", ep, true, 16);
            const cJSON *pos = cJSON_GetObjectItem(e, "position");
            if (!cJSON_IsNumber(pos) || pos->valuedouble < 0 || pos->valuedouble > 100)
              fail(member(ep, "position"), "must be a number 0 to 100");
          }
        }
      }
      boolean(pg, "hide_slider", p);
      if (const cJSON *c = cJSON_GetObjectItem(pg, "commands")) {
        const std::string cp = member(p, "commands");
        if (object(c, cp)) {
          allowed(c, cp, {"item", "stop", "open", "close"});
          if (const cJSON *ci = cJSON_GetObjectItem(c, "item"))   // up / stop / down to this item, not "item"
            item_name(ci, member(cp, "item"));
          string(c, "stop", cp, false, 32);
          string(c, "open", cp, false, 32);
          string(c, "close", cp, false, 32);
        }
      }
    } else if (t == "thermostat") {
      allowed(pg, p, {"id", "type", "title", "icon", "item", "current", "heating", "cooling", "mode", "modes", "min",
                      "max", "step", "unit", "style", "curve", "switch"});
      string(pg, "unit", p, false, 6);   // instead of the degree sign and the item's: "%" on a dehumidifier
      // the gradient along the ring: the share's power (below 1 red the sooner)
      if (const cJSON *c = cJSON_GetObjectItem(pg, "curve")) {
        const double v = cJSON_IsNumber(c) ? c->valuedouble : -1;
        if (v != 0.25 && v != 0.5 && v != 0.75 && v != 1 && v != 1.5 && v != 2)
          fail(member(p, "curve"), "must be 0.25, 0.5, 0.75, 1, 1.5 or 2");
      }
      icon(pg, p);
      // the target temperature (a Number, or Number:Temperature): what the ring and minus / plus set
      if (const cJSON *item = cJSON_GetObjectItem(pg, "item"))
        item_name(item, member(p, "item"));
      else
        fail(member(p, "item"), "is required (the target temperature)");
      item_ref(pg, "current", p);   // the temperature now
      item_ref(pg, "heating", p);   // ON / OPEN / above 0 while it heats
      item_ref(pg, "cooling", p);   // ... cools
      // a Switch item of its own as a pill in the ring's opening (on / off, boost, ...): its label and icon (default
      // on / off and "power"); "locked": off keeps the target
      if (const cJSON *sw = cJSON_GetObjectItem(pg, "switch"); sw && object(sw, member(p, "switch"))) {
        const std::string sp = member(p, "switch");
        allowed(sw, sp, {"item", "label", "icon", "locked"});
        item_name(cJSON_GetObjectItem(sw, "item"), member(sp, "item"));
        string(sw, "label", sp, false, 16);
        icon(sw, sp);
        boolean(sw, "locked", sp);
      }
      // its mode, chosen from "modes" (else the item's options in openHAB); its rules: in which the target is locked
      if (const cJSON *m = cJSON_GetObjectItem(pg, "mode"); cJSON_IsObject(m)) {
        allowed(m, member(p, "mode"), {"item", "value_style"});
        item_name(cJSON_GetObjectItem(m, "item"), member(member(p, "mode"), "item"));
        rules(m, member(p, "mode"), false, true);
      } else if (m) {
        fail(member(p, "mode"), "must be an object");
      }
      one_of(pg, "style", p, {"accent", "gradient"});   // the ring filled in the accent (default) or blue to red
      for (const char *k : {"min", "max", "step"})   // the target's (default: the item's in openHAB, else 5, 30, 0.5)
        if (const cJSON *v = cJSON_GetObjectItem(pg, k); v && (!cJSON_IsNumber(v) || v->valuedouble < -100 ||
                                                               v->valuedouble > 1000))
          fail(member(p, k), "must be a number (-100 .. 1000)");
      if (const cJSON *v = cJSON_GetObjectItem(pg, "step"); cJSON_IsNumber(v) && v->valuedouble <= 0)
        fail(member(p, "step"), "must be above 0");
      const cJSON *lo = cJSON_GetObjectItem(pg, "min"), *hi = cJSON_GetObjectItem(pg, "max");
      if (cJSON_IsNumber(lo) && cJSON_IsNumber(hi) && hi->valuedouble <= lo->valuedouble)
        fail(member(p, "max"), "must be above \"min\"");
      if (const cJSON *ms = cJSON_GetObjectItem(pg, "modes")) {
        const std::string mp = member(p, "modes");
        if (!cJSON_IsArray(ms) || cJSON_GetArraySize(ms) > 4) {
          fail(mp, "must be a list of up to 4 modes");
        } else {
          if (!cJSON_GetObjectItem(pg, "mode"))
            fail(mp, "goes with \"mode\" (the item they are sent to)");
          int k = 0;
          for (const cJSON *e = ms->child; e; e = e->next, k++) {
            const std::string ep = mp + "[" + std::to_string(k) + "]";
            if (!object(e, ep))
              continue;
            allowed(e, ep, {"label", "value"});
            string(e, "label", ep, false, 16);
            string(e, "value", ep, true, 32);
          }
        }
      }
    } else if (t == "keypad") {
      allowed(pg, p, {"id", "type", "title", "icon", "color", "text", "item", "state", "result", "length", "keys",
                      "buttons", "stay"});
      boolean(pg, "stay", p);   // no going back to the start page: neither after home_after nor on waking
      // the line over the code without a state: its words, icon and colour
      string(pg, "text", p, false, 32);
      icon(pg, p);
      color(pg, p);
      if (const cJSON *item = cJSON_GetObjectItem(pg, "item"))   // the buttons' item, unless one names its own
        item_name(item, member(p, "item"));
      // the state over the code: its item's, written and coloured by its rules (a text, an icon, blinking)
      if (const cJSON *s = cJSON_GetObjectItem(pg, "state")) {
        const std::string sp = member(p, "state");
        if (object(s, sp)) {
          allowed(s, sp, {"item", "format", "factor", "decimals", "icon", "color", "value_style"});
          item_name(cJSON_GetObjectItem(s, "item"), member(sp, "item"));
          decimals(s, sp);
          format(s, sp);
          icon(s, sp);
          color(s, sp);
          rules(s, sp);
        }
      }
      item_ref(pg, "result", p);   // a message after the code went: its new state, shown a while
      if (const cJSON *n = cJSON_GetObjectItem(pg, "length"); n && (!cJSON_IsNumber(n) || n->valuedouble < 1 ||
                                                                    n->valuedouble > 8 ||
                                                                    n->valuedouble != n->valueint))
        fail(member(p, "length"), "must be a whole number 1 to 8 (the code's places)");
      one_of(pg, "keys", p, {"digits", "phone"});   // the bottom row: backspace, 0, C -- or *, 0, #
      const cJSON *bs = cJSON_GetObjectItem(pg, "buttons");
      const std::string bp = member(p, "buttons");
      if (!cJSON_IsArray(bs) || cJSON_GetArraySize(bs) < 1 || cJSON_GetArraySize(bs) > 4) {
        fail(bp, "must be a list of 1 to 4 buttons");
      } else {
        int k = 0;
        for (const cJSON *e = bs->child; e; e = e->next, k++) {
          const std::string ep = bp + "[" + std::to_string(k) + "]";
          if (!object(e, ep))
            continue;
          allowed(e, ep, {"label", "icon", "action", "item", "on", "command", "code", "when", "show_when"});
          string(e, "label", ep, true, 16);
          icon(e, ep);
          // "toggle": switches its own item (ON / OFF), lit while that is on -- no code, no command
          one_of(e, "action", ep, {"send", "toggle"});
          const cJSON *action = cJSON_GetObjectItem(e, "action");
          const bool toggle = cJSON_IsString(action) && std::strcmp(action->valuestring, "toggle") == 0;
          if (const cJSON *item = cJSON_GetObjectItem(e, "item"))
            item_name(item, member(ep, "item"));
          else if (toggle)
            fail(member(ep, "item"), "is required (the item it toggles)");
          else if (!cJSON_GetObjectItem(pg, "item"))
            fail(member(ep, "item"), "is required (or the page's \"item\")");
          if (toggle) {
            for (const char *k : {"command", "code", "when"})
              if (cJSON_GetObjectItem(e, k))
                fail(member(ep, k), "goes with sending a code, not with \"toggle\"");
            on_states(e, ep);   // the states it counts as on, as an indicator's
          } else if (cJSON_GetObjectItem(e, "on")) {
            fail(member(ep, "on"), "goes with \"toggle\"");
          }
          string(e, "command", ep, false, 64);   // {code}: the code typed (default: the code alone)
          boolean(e, "code", ep);   // false: works without a code too
          string(e, "when", ep, false, 32);   // the state it is lit in
          // the states it shows in: one, or a list of them (else always)
          if (const cJSON *sw = cJSON_GetObjectItem(e, "show_when")) {
            bool ok = cJSON_IsString(sw) || (cJSON_IsArray(sw) && cJSON_GetArraySize(sw) >= 1);
            for (const cJSON *s = cJSON_IsArray(sw) ? sw->child : nullptr; s; s = s->next)
              ok = ok && cJSON_IsString(s);
            if (!ok)
              fail(member(ep, "show_when"), "must be a state, or a list of states");
            else if (!cJSON_GetObjectItem(pg, "state"))
              fail(member(ep, "show_when"), "goes with the page's \"state\" (the item whose state it is)");
          }
        }
      }
    } else if (t == "light") {
      allowed(pg, p, {"id", "type", "title", "icon", "brightness", "color", "color_temperature", "min", "max",
                      "reverse", "live", "unit", "switch"});
      item_ref(pg, "switch", p);   // what the icon switches (default: the brightness, with ON / OFF)
      // the colour temperature's unit (default: kelvin with an item in K, else percent) and its ends in it
      one_of(pg, "unit", p, {"kelvin", "mired", "percent"});
      boolean(pg, "live", p);   // false: the sliders sent only when let go
      boolean(pg, "reverse", p);   // a colour temperature in %: 0 is cold (the slider's top) instead of warm
      for (const char *k : {"min", "max"})   // the colour temperature slider's ends, in its unit
        if (const cJSON *v = cJSON_GetObjectItem(pg, k); v && (!cJSON_IsNumber(v) || v->valuedouble < 0 ||
                                                               v->valuedouble > 20000))
          fail(member(p, k), "must be a number of the colour temperature's unit (0 .. 20000)");
      icon(pg, p);
      item_ref(pg, "brightness", p, true);
      item_ref(pg, "color", p);
      item_ref(pg, "color_temperature", p);
    } else if (t == "media") {
      allowed(pg, p, {"id", "type", "title", "icon", "control", "mute", "volume", "track", "artist", "album", "art",
                      "favorites", "play", "uri", "live", "clock", "stop"});
      boolean(pg, "live", p);   // false: the volume sent only when the slider is let go
      boolean(pg, "clock", p);  // the time in the title's row
      icon(pg, p);
      item_ref(pg, "control", p, true);
      // art: what plays as a picture -- an item holding its address (or the picture as a data: address)
      // uri: what plays, as an address (Sonos: currenttrackuri) -- a favourite's name shows again by it
      // stop: a Switch the play button sends ON while something plays (Sonos, Kodi, Squeezebox: their stop channel)
      for (const char *n : {"mute", "volume", "track", "artist", "album", "art", "uri", "stop"})
        item_ref(pg, n, p);
      // the favourites page its star button opens, and the item a favourite's stream goes to
      if (const cJSON *f = cJSON_GetObjectItem(pg, "favorites")) {
        page_ref(f, member(p, "favorites"));
        if (!cJSON_GetObjectItem(pg, "play"))
          fail(member(p, "play"), "is required with \"favorites\": the item a favourite's stream goes to");
      }
      item_ref(pg, "play", p);
    } else if (t == "spotify") {
      allowed(pg, p, {"id", "type", "title", "icon", "account", "speaker"});
      string(pg, "account", p, false, 128);
      string(pg, "speaker", p, false, 64);
      icon(pg, p);
    } else if (t == "media_favorites") {
      // a station catalogue: an item whose options are "stream URI=key" (its "ohpanel" metadata gives
      // names, icons and logos); the player it plays on when not opened from one
      allowed(pg, p, {"id", "type", "title", "stations", "player"});
      const cJSON *st = cJSON_GetObjectItem(pg, "stations");
      const std::string sp = member(p, "stations");
      if (!st)
        fail(sp, "is required");
      else if (object(st, sp)) {
        allowed(st, sp, {"item"});
        item_name(cJSON_GetObjectItem(st, "item"), member(sp, "item"));
      }
      if (const cJSON *pl = cJSON_GetObjectItem(pg, "player"))
        page_ref(pl, member(p, "player"));
    } else if (t == "weather") {
      // the days of the forecast as sheets ("days"), or one day on the page itself (as before "days" came)
      const auto one_day = [&](const cJSON *d, const std::string &dp) {
        const cJSON *day = cJSON_GetObjectItem(d, "day");
        if (!cJSON_IsNumber(day) || day->valueint < 0 || day->valueint > 6 || day->valuedouble != day->valueint)
          fail(member(dp, "day"), "must be 0 (today) to 6");
        item_ref(d, "icon", dp, true, true);
        item_ref(d, "min", dp);
        item_ref(d, "max", dp);
        item_ref(d, "condition", dp);   // in words: "light rain"
        slots(d, "extras", dp, kMaxExtras, [&](const cJSON *e, const std::string &ep) {
          allowed(e, ep, {"icon", "item", "label", "color"});
          icon(e, ep, true);
          item_name(cJSON_GetObjectItem(e, "item"), member(ep, "item"));
          string(e, "label", ep, false, 16);
          color(e, ep);
        });
      };
      if (cJSON_GetObjectItem(pg, "feed")) {   // the days a rule writes to one item, as JSON
        allowed(pg, p, {"id", "type", "title", "feed"});
        item_ref(pg, "feed", p, true, true);
      } else if (const cJSON *days = cJSON_GetObjectItem(pg, "days")) {
        allowed(pg, p, {"id", "type", "title", "days"});
        const std::string dp = member(p, "days");
        if (!cJSON_IsArray(days) || cJSON_GetArraySize(days) < 1 || cJSON_GetArraySize(days) > kMaxDays) {
          fail(dp, "must be a list of 1 to 7 days");
        } else {
          int k = 0;
          for (const cJSON *d = days->child; d; d = d->next, k++) {
            const std::string kp = at(dp, k);
            if (!object(d, kp))
              continue;
            allowed(d, kp, {"title", "day", "icon", "min", "max", "condition", "extras"});
            string(d, "title", kp, false, 24);
            one_day(d, kp);
          }
        }
      } else {
        allowed(pg, p, {"id", "type", "title", "day", "icon", "min", "max", "condition", "extras"});
        one_day(pg, p);
      }
    } else if (t == "qr") {
      allowed(pg, p, {"id", "type", "title", "text", "caption", "color", "style", "ecc"});
      string(pg, "text", p, true, 200);  // what fits the card (Engine::draw_qr_code: up to version 10)
      // one line, or two as a list (caption1, caption2: txt_maxl 80 in the HMI)
      if (const cJSON *c = cJSON_GetObjectItem(pg, "caption"); cJSON_IsArray(c)) {
        if (cJSON_GetArraySize(c) > 2)
          fail(member(p, "caption"), "at most 2 lines");
        int k = 0;
        for (const cJSON *l = c->child; l; l = l->next, k++)
          if (!cJSON_IsString(l) || std::strlen(l->valuestring) > 80)
            fail(member(p, "caption") + "[" + std::to_string(k) + "]", "must be a text of up to 80 characters");
      } else {
        string(pg, "caption", p, false, 80);
      }
      color(pg, p);
      one_of(pg, "style", p, {"solid", "dots"});
      one_of(pg, "ecc", p, {"low", "medium", "quartile", "high"});
    } else if (t == "system") {
      allowed(pg, p, {"id", "type", "title"});
    } else if (t == "image" || t == "video") {
      const bool video = t == "video";
      // the picture: an item's (an Image item, or an address in a String) or a fixed address (Engine::draw_image)
      if (video) {
        allowed(pg, p, {"id", "type", "title", "icon", "item", "url", "user", "password", "fit", "sound",
                        "repeat", "keep_on", "tls_verify", "volume"});
        string(pg, "user", p, false, 64);
        string(pg, "password", p, false, 128);
        one_of(pg, "fit", p, {"whole", "fill"});
        for (const char *k : {"sound", "repeat", "keep_on", "tls_verify"})
          boolean(pg, k, p);
      } else {
        allowed(pg, p, {"id", "type", "title", "icon", "item", "url", "refresh", "pixel"});
      }
      icon(pg, p);
      const cJSON *item = cJSON_GetObjectItem(pg, "item"), *url = cJSON_GetObjectItem(pg, "url");
      if (!item && !url)
        fail(member(p, "item"), "is required (or \"url\")");
      else if (item && url)
        fail(member(p, "url"), "goes without \"item\"");
      if (item)
        item_name(item, member(p, "item"));
      if (url) {
        string(pg, "url", p, true, 400);
        const std::string u = cJSON_IsString(url) ? url->valuestring : "";
        if (cJSON_IsString(url) && u.rfind("http://", 0) != 0 && u.rfind("https://", 0) != 0 &&
            !(video && (u.rfind("rtsp://", 0) == 0 || u.rfind("rtsps://", 0) == 0)) && !(u.size() > 1 && u[0] == '/' && u[1] != '/'))
          fail(member(p, "url"), "must be an http(s) address or a path on the openHAB server (/...)");
      }
      for (const auto &[name, low, high] : {std::tuple{"refresh", 0, 86400}, std::tuple{"pixel", 2, 6}, std::tuple{"volume", 1, 100}})
        if (const cJSON *v = cJSON_GetObjectItem(pg, name);
            v && (!cJSON_IsNumber(v) || v->valuedouble != v->valueint || v->valueint < low || v->valueint > high))
          fail(member(p, name), "must be a whole number from " + std::to_string(low) + " to " + std::to_string(high));
    }
  }
};

}  // namespace

bool validate(const std::string &json, std::vector<Issue> &issues) {
  issues.clear();
  cJSON *root = cJSON_ParseWithLength(json.data(), json.size());
  if (!root) {
    issues.push_back({"", "not valid JSON"});
    return false;
  }
  Validator(issues).document(root);
  cJSON_Delete(root);
  return issues.empty();
}

}  // namespace panel
