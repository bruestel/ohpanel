/*
   The button pages and the entity pages (Engine::draw_buttons, draw_entities).
*/

#include "appdisplay/Engine.h"
#include "appdisplay/OhIcons.h"
#include "appdisplay/Cover.h"
#include "appdisplay/Icons.h"
#include "EngineDetail.h"

#include <qrcodegen.h>

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstring>

namespace appdisplay {
using namespace detail;

namespace {
/* A button's icon in the middle of its tile, large: a matching rule's "layout", else its own "center"; every other
   button has it top left, the name at the bottom (the same on every tile, with a state or without). */
bool centred(const cJSON *b, const RuleStyle &style) {
  if (!style.layout.empty())
    return style.layout == "center";
  return str(b, "layout") == "center";
}

/* The parts of a button's tile that show: the icon top left, the name and its state at the bottom left -- or,
   centred, the icon in the middle large, the name centred under it (boards/nspanel/nextion/ohpanel_hmi.py
   buttons_page; the bar of a value in % is drawn, Engine::draw_button). */
std::vector<std::string> button_parts(bool centred) {
  if (centred)
    return {"_hs", "_pic", "_center", "_text"};
  return {"_hs", "_pic", "_icon", "_name", "_value"};
}
}  // namespace

/* What tile i of a button page holds: its own button, or with a group the
   members of the sheet shown. */
const cJSON *Engine::button_raw(const cJSON *page, int i) {
  if (!member(page, "group"))
    return slot(page, "buttons", board::HAS_SCREEN_BUTTONS ? sheet_ * tiles_per_sheet() + i : i);
  const cJSON *row = cJSON_GetArrayItem(rows_of(page), sheet_ * rows_per_sheet(page) + i);
  return cJSON_IsObject(row) ? row : nullptr;
}

/* ... as it shows: none while its "visible" does not hold (an empty place, as a sitemap's visibility). */
const cJSON *Engine::button_at(const cJSON *page, int i) {
  const cJSON *b = button_raw(page, i);
  return b && visible(b) ? b : nullptr;
}

void Engine::draw_button(const cJSON *page, int i) {
  const cJSON *b = button_at(page, i);
  const std::string n = "tile" + std::to_string(i + 1);
  if (!b) {
    for (const char *part : {"_hs", "_pic", "_icon", "_name", "_value", "_bar", "_text", "_center"})
      vis(n + part, false);
    bar_[i] = false;
    ring_[i] = false;
    ring_forget("buttons", n + "_pic");   // its picture hidden: nothing to paint over (another sheet, another page)
    return;
  }
  // active: always, else as its rules say (value_style, "active"), else by its state (on); its icon's place likewise
  const RuleStyle style = style_of(b);
  const bool center = centred(b, style);
  // the other layout's fields hidden (arrays, not initializer lists in a ?:, whose arrays end with the expression)
  static const std::vector<const char *> kCornerParts = {"_icon", "_name", "_value"}, kCenterParts = {"_center", "_text"};
  for (const char *part : center ? kCornerParts : kCenterParts)
    vis(n + part, false);
  const std::string action = str(b, "action", member(b, "open") ? "open" : member(b, "item") ? "toggle" : "none");
  // the small line: its "value", else by the item -- a percentage (a dimmer, a cover) as such, a switch (or a
  // contact) on / off -- whatever the button does when tapped; without a state yet as its action suggests
  const std::string type = has_state(b) ? state_of(b).type : "";
  // a relay's tile ("action": "relay", no item of its own): lit while the relay is on, its line on / off
  const int relay = action == "relay" && !member(b, "item") ? relay_of(b) : -1;
  const std::string value = str(b, "value", relay >= 0                                    ? "on_off"
                                            : type == "Percent"                           ? "percent"
                                            : type == "OnOff" || type == "OpenClosed"     ? "on_off"
                                            : type.empty() && action == "toggle"          ? "on_off"
                                                                                          : "none");
  const bool active = flag(b, "always_active") ||
                      (style.active >= 0 ? style.active == 1 : relay >= 0 ? relays_[relay] : on(b));
  // the tile's colours as the background has them (Theme: white with grey text on the standard design's dark ones)
  const int bg = active ? theme_.tile_on : theme_.tile;
  const int fg = active ? theme_.tile_on_text : theme_.tile_dim;
  /* With a ring for "on" (theme_.ring) a tile that only opens a page has none: it is not on -- it looks lit on the
     dark backgrounds only to be seen as a button (forum #133). */
  ring_[i] = theme_.ring && active && (member(b, "item") || relay >= 0 || flag(b, "always_active") || style.active == 1);
  // the tile in this slot's variant for the background
  const int tile = picture("button" + std::to_string(i + 1), active ? "on" : "off");
  if (tile >= 0)
    num(n + "_pic", "pic", tile);
  const std::string icon = n + (center ? "_center" : "_icon");
  const std::string name = n + (center ? "_text" : "_name");
  for (const std::string &part : {icon, name, n + "_value"})
    num(part, "bco", bg);
  // the icon: a rule's colour, else the accent (or the button's colour) while active; a rule's icon, blinking;
  // the state softer than the name -- a rule's colour colours it too, and the bar
  num(icon, "pco", style.color >= 0 ? style.color : active ? color_of(b, "color", lit_icon(theme_.accent)) : theme_.dim);
  num(name, "pco", fg);
  num(n + "_value", "pco", style.color >= 0 ? style.color : active ? theme_.state_on : theme_.state);
  show_text(icon, style.icon.empty() ? glyph(b) : icon_glyph(style.icon.c_str()), style.blink);
  std::string v;
  int percent = -1;   // the bar's: a value in % shown as such
  if (value == "on_off") {
    v = active ? settings_.texts.on : settings_.texts.off;
  } else if (value == "percent") {   // a number, else (NULL, UNDEF, not known yet) "-"
    const bool known = has_state(b) && state_of(b).has_numeric && !state_of(b).undefined();
    if (known)
      percent = std::clamp(static_cast<int>(std::lround(state_of(b).numeric)), 0, 100);
    v = known ? std::to_string(percent) + " %" : settings_.texts.undefined;
  }
  txt(n + "_value", v);
  txt(name, str(b, "label"));
  // the bar (a progress bar in the design, hidden until shown): a track in the tile's tone, filled as far as the
  // value in the accent, or a rule's colour; none without a value in %
  bar_[i] = !center && percent >= 0;
  if (bar_[i]) {
    num(n + "_bar", "val", percent);
    num(n + "_bar", "pco", style.color >= 0 ? style.color : theme_.accent);
    num(n + "_bar", "bco", active ? theme_.track_on : theme_.track);
  } else {
    vis(n + "_bar", false);
  }
  // shown last: an object made visible draws at once, with what it has by then
  // (while the page is built, draw_buttons shows all buttons together)
  if (!building_buttons_) {
    for (const std::string &part : button_parts(center))
      vis(n + part, true);
    if (bar_[i])
      vis(n + "_bar", true);
  }
}

/* The page hides all its objects while it loads (vis 255,0). Showing them all
   again at once flashed every tile with the design's black default picture.
   So the title and the fixed parts come first, then the buttons are drawn
   hidden and shown together: with refreshing paused (ref_stop), the display
   draws them all in one go on ref_star. */
void Engine::draw_buttons(const cJSON *page) {
  txt("title", str(page, "title"));
  for (const char *obj : {"title", "close", "dots", "swipe"})
    vis(obj, true);
  if (member(page, "group")) {
    ask_group(page);
    if (const int sheets = sheets_of(page); !in_swipe_row())   // in the swipe row its dots instead (draw_dots)
      txt("dots", sheets > 1 ? sheet_dots(sheets, sheet_) : "");
  }
  if constexpr (board::HAS_SCREEN_BUTTONS)
    if (!member(page, "group") && !in_swipe_row()) {
      const int sheets = sheets_of(page);
      txt("dots", sheets > 1 ? sheet_dots(sheets, sheet_) : "");
    }
  if constexpr (board::HAS_SCREEN_BUTTONS)
    arrange("buttons", 0, false);
  building_buttons_ = true;
  for (int i = 0; i < tiles_per_sheet(); i++) {
    const cJSON *b = button_raw(page, i);
    tile_shown_[i] = b && visible(b);
    if (b && (member(b, "item") || member(b, "visible") || member(b, "value_style")))
      bind(b, [this, page, i, b] {
        if (!building_buttons_ && visible(b) != tile_shown_[i]) {   // shown or hidden ("visible"): the page anew
          redraw_rows(page);
          return;
        }
        // a state changed: the tile's picture and its fields' colours in one go -- drawn one by one, the fields
        // showed a moment in the old colour on the new tile
        if (building_buttons_)
          return draw_button(page, i);
        batch_refresh([this, page, i] { draw_button(page, i); });
        button_rings(page, i);   // after the tile's picture is drawn (batch_refresh ends with ref_star)
      });
    else
      draw_button(page, i);
  }
  building_buttons_ = false;
  send("ref_stop");
  for (int i = 0; i < tiles_per_sheet(); i++)
    if (const cJSON *b = button_at(page, i)) {
      const std::string n = "tile" + std::to_string(i + 1);
      for (const std::string &part : button_parts(centred(b, style_of(b))))
        vis(n + part, true);
      if (bar_[i])
        vis(n + "_bar", true);
    }
  send("ref_star");
  button_rings(page);
}

/* The rings round the tiles that are on (ring_, a background with a ring), all or tile `only`: drawn over the
   pictures the display has drawn by now -- each time a tile's state draws it anew (its picture anew: none left). */
void Engine::button_rings(const cJSON *page, int only) {
  if (!theme_.ring || shown_ != "buttons" || type_of(page) != PageType::Buttons)
    return;
  for (int i = only < 0 ? 0 : only; i < (only < 0 ? tiles_per_sheet() : only + 1); i++)
    if (button_at(page, i))   // an empty slot's ring is forgotten (draw_button), not painted over on the background
      ring_at("buttons", "tile" + std::to_string(i + 1) + "_pic", ring_[i], 20);   // the tiles' corners: 20 px
}

/* An entity page's style ("style": list, cards, rows): the cards hold eight a
   sheet, the list and the rows seven. A group's button page: its eight tiles. */
int Engine::rows_per_sheet(const cJSON *page) const {
  if constexpr (board::HAS_SCREEN_BUTTONS)
    return type_of(page) == PageType::Buttons ? tiles_per_sheet() : rows_fit(str(page, "style"));
  return type_of(page) == PageType::Buttons || str(page, "style") == "cards" ? 8 : 7;
}

/* An entity page's rows: its own, or its group's members (Callbacks::members)
   as rows with the page's icon, colour, rules and format -- made once they
   are known, kept until they change (on_options) or the configuration does.
   Null while not known. A group's button page has them as its tiles: those a
   tap can switch (Switch, Dimmer, Color), with "only_on" those that are on, or
   whose state is not known yet.

   With "metadata" (a namespace, e.g. "plant") each member's metadata there
   goes with its row ("meta": the value as "value", the config's keys; the
   rules' "@key"s), "label" a template of them ("{room} > {short_name}"),
   "hidden": true leaves the member out (shown without it), "icon" is its own
   instead of the page's, and "order" sorts -- those without after the others,
   by label as openHAB's list has them. */
const cJSON *Engine::rows_of(const cJSON *page) {
  if (member(page, "feed"))
    return feed_rows(page);   // the list an item holds (EngineFeed.cpp)
  const std::string group = str(page, "group");
  if (group.empty())
    return member(page, "rows");
  const std::string id = str(page, "id");
  if (const auto it = group_rows_.find(id); it != group_rows_.end())
    return it->second;
  std::vector<appoh::Member> members;
  if (!cb_.members || !cb_.members(group, members, false))
    return nullptr;
  const std::string ns = str(page, "metadata"), label = str(page, "label");
  static const appoh::Metadata kNone;
  const auto meta_of = [&](const appoh::Member &m) -> const appoh::Metadata & {
    const auto it = m.metadata.find(ns);
    return ns.empty() || it == m.metadata.end() ? kNone : it->second;
  };
  const auto order_of = [&](const appoh::Member &m) {
    const auto it = meta_of(m).config.find("order");
    char *end = nullptr;
    const double v = it == meta_of(m).config.end() ? 0 : std::strtod(it->second.c_str(), &end);
    return end && end != it->second.c_str() ? v : HUGE_VAL;
  };
  std::vector<const appoh::Member *> shown;
  const bool buttons = type_of(page) == PageType::Buttons;
  for (const appoh::Member &m : members) {
    if (buttons && !m.type.empty() && m.type != "Switch" && m.type != "Dimmer" && m.type != "Color")
      continue;
    const auto hidden = meta_of(m).config.find("hidden");
    if (hidden == meta_of(m).config.end() || hidden->second != "true")
      shown.push_back(&m);
  }
  std::stable_sort(shown.begin(), shown.end(),
                   [&](const appoh::Member *a, const appoh::Member *b) { return order_of(*a) < order_of(*b); });
  cJSON *rows = cJSON_CreateArray();
  for (const appoh::Member *mp : shown) {
    const appoh::Member &m = *mp;
    const appoh::Metadata &md = meta_of(m);
    cJSON *row = cJSON_CreateObject();
    cJSON_AddStringToObject(row, "item", m.name.c_str());
    if (flag(page, "only_on") && has_state(row) && !on(row)) {
      cJSON_Delete(row);
      continue;
    }
    // without metadata there: the item's label
    std::string text = &md == &kNone ? m.label : label.empty() ? (md.value.empty() ? m.label : md.value) : label;
    if (&md != &kNone && !label.empty()) {   // {value}, {key}: from the metadata; {label}: the item's
      for (size_t at = text.find('{'); at != std::string::npos; at = text.find('{', at)) {
        const size_t close = text.find('}', at);
        if (close == std::string::npos)
          break;
        const std::string key = text.substr(at + 1, close - at - 1);
        const auto c = md.config.find(key);
        const std::string with = key == "value" ? md.value : key == "label" ? m.label : c != md.config.end() ? c->second : "";
        text.replace(at, close - at + 1, with);
        at += with.size();
      }
    }
    cJSON_AddStringToObject(row, "label", text.c_str());
    if (!ns.empty()) {
      cJSON *meta = cJSON_AddObjectToObject(row, "meta");
      cJSON_AddStringToObject(meta, "value", md.value.c_str());
      for (const auto &[k, v] : md.config)
        cJSON_AddStringToObject(meta, k.c_str(), v.c_str());
    }
    for (const char *key : {"icon", "color", "value_color", "value_style", "format", "factor"})
      if (const cJSON *v = member(page, key))
        cJSON_AddItemToObject(row, key, cJSON_Duplicate(v, true));
    /* its icon: its metadata's, else its icon in openHAB (its category, by its state: OhIcons.h) where the table
       has it, else the page's */
    if (const auto own = md.config.find("icon"); own != md.config.end()) {
      cJSON_DeleteItemFromObject(row, "icon");
      cJSON_AddStringToObject(row, "icon", own->second.c_str());
    } else if (!m.category.empty() && !oh_icon(m.category, nullptr).empty()) {
      cJSON_DeleteItemFromObject(row, "icon");
      cJSON_AddStringToObject(row, "icon", "openhab");
    }
    if (!m.category.empty())
      cJSON_AddStringToObject(row, "category", m.category.c_str());
    if (const auto badge = md.config.find("badge"); badge != md.config.end() && !badge->second.empty())
      cJSON_AddStringToObject(row, "badge", badge->second.c_str());   // a line badge in the icon's place
    cJSON_AddItemToArray(rows, row);
  }
  group_rows_[id] = rows;
  return rows;
}

/* What openHAB has as members now, once as the page opens, in the background (on_options when it differs). */
void Engine::ask_group(const cJSON *page) {
  if (const std::string group = str(page, "group"); !group.empty() && !group_asked_ && cb_.members) {
    group_asked_ = true;
    std::vector<appoh::Member> ignored;
    cb_.members(group, ignored, true);
  }
}

/* A list page's rows changed (a group's members, a feed's list): the page shown drawn again, on the sheet it
   was on as far as there still is one. */
void Engine::redraw_rows(const cJSON *page) {
  const cJSON *rows = rows_of(page);
  const int count = cJSON_IsArray(rows) ? cJSON_GetArraySize(rows) : 0;
  const int last = board::HAS_SCREEN_BUTTONS ? sheets_of(page) - 1 : (count - 1) / rows_per_sheet(page);   // (there buttons of its own on several, too)
  sheet_ = std::min(sheet_, std::max(0, last));
  bindings_.clear();
  if (type_of(page) == PageType::Buttons)
    draw_buttons(page);
  else
    draw_entities(page, shown_);
  draw_dots();   // in the swipe row its sheets are dots of the row
}

void Engine::forget_group_rows() {
  for (auto &[id, rows] : group_rows_)
    cJSON_Delete(rows);
  group_rows_.clear();
}

namespace {
constexpr int kMaxBadgeChars = 3;
constexpr int kLabelAgeS = 60;   // a row's openHAB label asked for again as its page opens, when cached longer

/* A row's line badge ("badge": a bus line's "S12"): its pieces in the icon fonts (shared/design/own_icons.py
   BADGE) side by side -- the start, its letters and digits (at most three, others left out), the end --, one badge
   in the colour the icon field draws it in, which the field centres as it does an icon (test/host/badge_test.py
   measures it); "" without one. */
/* A row's badge as its pieces' names: its letters and digits, lower case, at most three, others left out. */
std::string badge_chars(const cJSON *row) {
  std::string chars;
  for (const char c : str(row, "badge")) {
    const char lower = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    if (chars.size() < kMaxBadgeChars && ((lower >= 'a' && lower <= 'z') || (lower >= '0' && lower <= '9')))
      chars += lower;
  }
  return chars;
}

std::string piece(const std::string &name) { return icon_glyph(("ohpanel-badge-" + name).c_str()); }

/* The badge in the icon field (a design without the badge field, before 0.27.0's). */
std::string badge_of(const cJSON *row) {
  const std::string chars = badge_chars(row);
  if (chars.empty())
    return {};
  std::string out = piece("start");
  for (const char c : chars)
    out += piece(std::string(1, c));
  return out + piece("end");
}
}  // namespace

/* How wide a badge of `chars` is in the badge font `font` (0: not known). */
int Engine::badge_width(const std::string &chars, int font) const {
  const auto f = badge_widths_.find(font);
  if (chars.empty() || f == badge_widths_.end())
    return 0;
  const auto w = [&f](const std::string &name) { const auto it = f->second.find(name); return it == f->second.end() ? 0 : it->second; };
  int width = w("start") + w("end");
  for (const char c : chars)
    width += w(std::string(1, c));
  return width;
}

/* A badge of `chars` in the badge font, `width` px wide: the band filled out on both sides of its characters with
   the filling pieces (8, 4, 3, 2 px: none of 1 px, the display's compiler hangs on one), so that every badge of a list
   is as wide as its widest -- a side short of 1 px gives it to the other; a badge 1 px narrower stays so. At most
   three pieces a side (the field's room: ohpanel_hmi.py BADGE_FIELD_BYTES) for up to 15 px. */
std::string Engine::badge_glyphs(const std::string &chars, int font, int width) const {
  const int pad = std::max(0, width - badge_width(chars, font));
  int left = pad / 2, right = pad - left;
  if (left == 1) {
    left = 0;
    right = right + 1;
  }
  if (right == 1) {
    right = 0;
    left = left ? left + 1 : 0;
  }
  const auto fill = [](int px) {
    std::string out;
    int eights = px / 8, rest = px % 8;
    if (rest == 1 && eights > 0) {   // 9: 4 + 3 + 2
      eights--;
      rest = 9;
    }
    for (int k = 0; k < eights; k++)
      out += piece("pad8");
    static const char *const kRest[] = {"", "", "2", "3", "4", "3 2", "4 2", "4 3", "", "4 3 2"};
    for (const char *p = kRest[rest]; *p; p++)
      if (*p != ' ')
        out += piece(std::string("pad") + *p);
    return out;
  };
  std::string out = piece("start") + fill(left);
  for (const char c : chars)
    out += piece(std::string(1, c));
  return out + fill(right) + piece("end");
}

/* What a row of an entity page is called: its own "label", else its item's label in openHAB as known
   (Callbacks::label), else -- not known yet, or none -- the item's name. */
std::string Engine::row_label(const cJSON *row) const {
  if (const cJSON *own = member(row, "label"); cJSON_IsString(own))
    return own->valuestring;
  const std::string item = str(row, "item");
  std::string label;
  if (!item.empty() && cb_.label && cb_.label(item, label, -1) && !label.empty())
    return label;
  return item;
}

/* The fixed rows of an entity page that show their item's label in openHAB: no label of their own, not wide (a
   wide row shows none). */
std::vector<const cJSON *> Engine::unlabelled_rows(const cJSON *page) const {
  std::vector<const cJSON *> out;
  if (type_of(page) != PageType::Entities || member(page, "group") || member(page, "feed") || flag(page, "wide"))
    return out;
  const cJSON *rows = member(page, "rows");
  for (const cJSON *r = cJSON_IsArray(rows) ? rows->child : nullptr; r; r = r->next)
    if (cJSON_IsObject(r) && !str(r, "item").empty() && !cJSON_IsString(member(r, "label")) && !flag(r, "wide"))
      out.push_back(r);
  return out;
}

/* The entity page in its style (boards/nspanel/nextion/ohpanel_hmi.py entities_pages()):
   a row is an icon with the label and the value, or with one wide field (the
   cards: the value without a label); the list draws a thin line between rows,
   the cards and the rows lie on their picture. Everything starts hidden: what
   a row has is shown.

   In the list and the rows a value that fits the narrow field (a percentage,
   watts) leaves the label more room: the long label and the narrow value
   show instead of the pair with the wide value column -- the display moves
   no objects, so a row has both and the value chooses, each time it changes. */
void Engine::draw_entities(const cJSON *page, const std::string &physical) {
  const bool cards = physical == "entities_cards", list = physical == "entities";
  const int per = rows_per_sheet(page);
  ask_group(page);
  if (member(page, "feed"))
    ask_feed(page);   // as the page opens: "Loading..." until the list comes
  const cJSON *all = rows_of(page);
  txt("title", title_of(page));   // a feed's own title, once its rows are built
  // fixed rows without a label of their own: their items' labels in openHAB, asked for again as the page opens
  // (all its rows, not only the sheet shown) when older than a minute
  if (!labels_asked_) {
    labels_asked_ = true;
    std::string label;
    for (const cJSON *r : unlabelled_rows(page))
      if (cb_.label)
        cb_.label(str(r, "item"), label, kLabelAgeS);
  }
  const int sheets = sheets_of(page);
  if constexpr (board::HAS_SCREEN_BUTTONS)
    arrange(physical, cJSON_GetArraySize(all), sheets == 1 && !member(page, "group") && !member(page, "feed"));
  // the sheets as dots at the bottom, the one shown full -- in the swipe row its dots instead (draw_dots), not these
  // first
  if (!in_swipe_row()) {
    txt("dots", sheets > 1 ? sheet_dots(sheets, sheet_) : "");
    vis("dots", sheets > 1);
  }
  /* the badges in a field of their own (a design since 0.27.0): its font, and the widest badge of the page (all its
     rows, not the sheet's: the badges keep their width from sheet to sheet) */
  int badge_font = -1, badge_w = 0;
  if (const auto pf = fit_.find(physical); pf != fit_.end())
    if (const auto bf = pf->second.find(cards ? "card1_badge" : "row1_badge"); bf != pf->second.end())
      badge_font = bf->second.font;
  if (badge_font >= 0)
    for (const cJSON *row = cJSON_IsArray(all) ? all->child : nullptr; row; row = row->next)
      badge_w = std::max(badge_w, badge_width(badge_chars(row), badge_font));
  for (int r = 0; r < per; r++) {
    const cJSON *at = cJSON_GetArrayItem(all, sheet_ * per + r);
    const cJSON *row = cJSON_IsObject(at) ? at : nullptr;
    const bool wide = flag(page, "wide") || flag(row, "wide");   // the page's layout, or this row's
    const std::string n = (cards ? "card" : "row") + std::to_string(r + 1);
    const std::string obj = wide && !cards ? n + "_wide" : n + "_value";
    // the label and value fields of a row in the list and the rows (boards/nspanel/nextion/ohpanel_hmi.py
    // entities_pages): the pair with the wide value column or the one with the narrow, the wide field -- and the
    // scrolling label over them
    static const std::vector<const char *> kFields = {"_text", "_longtext", "_textscr", "_value", "_shortval", "_wide"};
    if (!row) {
      static const std::vector<const char *> kCard = {"_pic", "_icon", "_text", "_value"};
      if (cards) {
        for (const char *part : kCard)
          vis(n + part, false);
        if (badge_font >= 0)
          vis(n + "_badge", false);
      } else {
        for (const char *part : kFields)
          vis(n + part, false);
        vis(n + "_icon", false);
        if (badge_font >= 0)
          vis(n + "_badge", false);
        vis(n + (list ? "_line" : "_pic"), false);
      }
      continue;
    }
    if (!list)
      if (const int pic = picture(cards ? n : "rowcard" + std::to_string(r + 1), "box"); pic >= 0)
        num(n + "_pic", "pic", pic);
    const std::string label = wide ? "" : row_label(row);
    if (!list)
      vis(n + "_pic", true);
    vis(n + "_icon", true);
    if (cards) {
      txt(n + "_text", label);
      vis(n + "_text", !wide);
      vis(obj, true);
    }
    if (list)   // between this row and the next
      vis(n + "_line", r + 1 < per && cJSON_IsObject(cJSON_GetArrayItem(all, sheet_ * per + r + 1)));
    // a label too long for its field scrolls -- where the row says so, else the page (not the cards)
    const bool scroll = !cards && (member(row, "scroll") ? flag(row, "scroll") : flag(page, "scroll"));
    bind(row, [this, row, page, n, obj, cards, wide, scroll, label, physical, badge_font, badge_w] {
      const RuleStyle style = style_of(row, member(page, "value_style"));
      const std::string v = value_of(row, page, &style);
      std::string field = obj, lab;
      if (!cards) {
        // the fields the value and the label fit -- the wide value column leaves the label less room
        if (wide) {
          field = n + "_wide";
        } else {
          const bool narrow = fits(physical, n + "_shortval", v);
          field = n + (narrow ? "_shortval" : "_value");
          const std::string base = n + (narrow ? "_longtext" : "_text");
          lab = scroll && !fits(physical, base, label) ? n + "_textscr" : base;   // one scrolling label for both
        }
        // the ones going hidden first (they would paint over the others), a scrolling one standing still
        for (const char *part : kFields) {
          const std::string o = n + part;
          if (o == field || o == lab)
            continue;
          vis(o, false);
          if (o.size() > 3 && o.compare(o.size() - 3, 3, "scr") == 0)
            num(o, "en", 0);
        }
        if (!lab.empty()) {
          const bool rolls = lab.compare(lab.size() - 3, 3, "scr") == 0;
          txt(lab, rolls ? label + "     " : label);   // a gap before it comes round again
          vis(lab, true);
          if (rolls)
            num(lab, "en", 1);
        }
        vis(field, true);
      }
      // a rule may show another icon or colour it (icon_color), colour the value and let it blink
      // a rule's icon, else the row's line badge (in its own field, larger: a design since 0.27.0), else its icon
      const int colour = style.icon_color >= 0 ? style.icon_color : color_of(row, "color", theme_.accent);
      const std::string chars = style.icon.empty() ? badge_chars(row) : "";
      if (!chars.empty() && badge_font >= 0) {
        vis(n + "_icon", false);
        txt(n + "_badge", badge_glyphs(chars, badge_font, badge_w));
        num(n + "_badge", "pco", colour);
        vis(n + "_badge", true);
      } else {
        if (badge_font >= 0)
          vis(n + "_badge", false);
        const std::string badge = badge_of(row);
        txt(n + "_icon", !style.icon.empty() ? icon_glyph(style.icon.c_str()) : !badge.empty() ? badge : glyph(row));
        num(n + "_icon", "pco", colour);
        vis(n + "_icon", true);
      }
      show_text(field, v, style.blink);
      num(field, "pco", style.color >= 0 ? style.color : color_of(row, "value_color", theme_.text));
    });
  }
}



}  // namespace appdisplay
