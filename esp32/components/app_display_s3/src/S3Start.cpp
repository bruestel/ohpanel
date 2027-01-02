#include "appdisplay/S3Start.h"

#include "appcfg/Config.h"
#include "appoh/OpenHab.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace appdisplay::s3 {
namespace {

constexpr int kScreen = 480;
constexpr int kLine = 196, kBar = 248, kBarW = 300, kBarH = 6, kMarks = 280, kWhy = 324, kWhat = 412, kWhere = 440;
constexpr int kText1 = 1, kText2 = 2, kText3 = 3;      // the design's fonts
constexpr int64_t kLookMs = 250, kStalledMs = 5000;   // openHAB not there for that long: why
constexpr int64_t kTurnMs = 2400;                      // of the logo's mark
// the mark in the logo's picture (gen_s3.py BOOT_LOGO: 420 x 90 at 30, 58; the logo 287 x 64 in its middle)
constexpr double kUnit = 90 / 64.0, kLogoX = 30 + (420 - 287 * kUnit) / 2, kLogoY = 58;
constexpr uint32_t kOrange = 0xE64A19, kPeach = 0xF3A486, kOk = 0x30D158, kErr = 0xFF453A;

/* The steps' names: the network, openHAB's items. Here and not in shared/texts, for the NSPanels have no room for them;
   the same as android BootTexts.kt STEPS. */
struct Names {
  char language[3];
  const char *network, *items;
};
constexpr Names kNames[] = {
    {"de", "Netzwerk", "Items"},
    {"fr", "Réseau", "Éléments"},
    {"es", "Red", "Elementos"},
    {"it", "Rete", "Elementi"},
    {"nl", "Netwerk", "Items"},
    {"pt", "Rede", "Itens"},
    {"da", "Netværk", "Elementer"},
    {"sv", "Nätverk", "Objekt"},
    {"nb", "Nettverk", "Elementer"},
    {"fi", "Verkko", "Kohteet"},
    {"bg", "Мрежа", "Елементи"},
    {"cs", "Síť", "Položky"},
    {"el", "Δίκτυο", "Στοιχεία"},
    {"et", "Võrk", "Elemendid"},
    {"ga", "Líonra", "Míreanna"},
    {"hr", "Mreža", "Stavke"},
    {"hu", "Hálózat", "Elemek"},
    {"lt", "Tinklas", "Elementai"},
    {"lv", "Tīkls", "Vienumi"},
    {"mt", "Netwerk", "Oġġetti"},
    {"pl", "Sieć", "Elementy"},
    {"ro", "Rețea", "Elemente"},
    {"sk", "Sieť", "Položky"},
    {"sl", "Omrežje", "Elementi"},
    {"uk", "Мережа", "Елементи"},
};

lv_obj_t *box(lv_obj_t *parent, double x, double y, double w, double h, uint32_t colour) {
  lv_obj_t *made = lv_obj_create(parent);
  lv_obj_remove_style_all(made);
  lv_obj_remove_flag(made, LV_OBJ_FLAG_SCROLLABLE);
  lv_obj_set_pos(made, std::lround(x), std::lround(y));
  lv_obj_set_size(made, std::lround(w), std::lround(h));
  lv_obj_set_style_radius(made, LV_RADIUS_CIRCLE, 0);
  lv_obj_set_style_bg_color(made, lv_color_hex(colour), 0);
  lv_obj_set_style_bg_opa(made, LV_OPA_COVER, 0);
  return made;
}

lv_obj_t *box_in_logo(lv_obj_t *parent, double x, double y, double w, double h, uint32_t colour) {
  return box(parent, kLogoX + x * kUnit, kLogoY + y * kUnit, w * kUnit, h * kUnit, colour);
}

void write(lv_obj_t *label, const std::string &text) {
  if (text != lv_label_get_text(label))
    lv_label_set_text(label, text.c_str());
}

void paint(lv_obj_t *label, uint32_t colour) {
  if (!lv_color_eq(lv_obj_get_style_text_color(label, LV_PART_MAIN), lv_color_hex(colour)))
    lv_obj_set_style_text_color(label, lv_color_hex(colour), 0);
}

int width_of(const lv_font_t *font, const std::string &text) {
  lv_point_t size{};
  lv_text_get_size(&size, text.c_str(), font, 0, 0, LV_COORD_MAX, LV_TEXT_FLAG_NONE);
  return size.x;
}

double ramp(double p, double from, double to) { return std::clamp((p - from) / (to - from), 0.0, 1.0); }

uint32_t rgb(int c) {
  const uint32_t r = c >> 11 & 31, g = c >> 5 & 63, b = c & 31;
  return (r << 3 | r >> 2) << 16 | (g << 2 | g >> 4) << 8 | (b << 3 | b >> 2);
}

}  // namespace

uint32_t S3Start::text() const { return rgb(text_); }
uint32_t S3Start::dim() const { return rgb(dim_); }

void S3Start::build() {
  root_ = lv_obj_create(layer_);
  lv_obj_remove_style_all(root_);
  lv_obj_remove_flag(root_, LV_OBJ_FLAG_SCROLLABLE);
  lv_obj_set_size(root_, kScreen, kScreen);

  // what of the mark moves, over the logo's own: its screen's lines, its buttons' bars
  lv_obj_set_style_radius(box_in_logo(root_, 13, 21, 24, 11, 0xFFFFFF), 0, 0);
  for (const double x : {14, 38})
    lv_obj_set_style_radius(box_in_logo(root_, x, 50.5, 12, 4, 0xFFFFFF), 0, 0);
  written_ = {box_in_logo(root_, 14, 22, 22, 3, kPeach), box_in_logo(root_, 14, 28, 17, 3, kPeach)};
  switched_ = {box_in_logo(root_, 15, 51.5, 10, 1.8, kOrange), box_in_logo(root_, 39, 51.5, 10, 1.8, kPeach)};

  const auto label = [&](int y, int font, uint32_t colour, int lines) {
    lv_obj_t *made = lv_label_create(root_);
    const lv_font_t *face = renderer_.text_font(font);
    lv_obj_set_style_text_font(made, face ? face : LV_FONT_DEFAULT, 0);
    lv_obj_set_style_text_color(made, lv_color_hex(colour), 0);
    lv_obj_set_style_text_align(made, LV_TEXT_ALIGN_CENTER, 0);
    lv_label_set_long_mode(made, LV_LABEL_LONG_DOT);
    lv_obj_set_pos(made, 16, y);
    lv_obj_set_size(made, kScreen - 32, lines * lv_font_get_line_height(lv_obj_get_style_text_font(made, LV_PART_MAIN)));
    lv_label_set_text(made, "");
    return made;
  };
  line_ = label(kLine, kText3, text(), 1);
  why_ = label(kWhy, kText1, kErr, 2);
  what_ = label(kWhat, kText1, dim(), 1);
  where_ = label(kWhere, kText1, dim(), 1);
  lv_obj_set_style_bg_opa(box(root_, (kScreen - kBarW) / 2, kBar, kBarW, kBarH, text()), LV_OPA_20, 0);
  bar_ = box(root_, (kScreen - kBarW) / 2, kBar, kBarH, kBarH, kOrange);

  const std::string names[] = {network_, "openHAB", items_};
  for (int i = 0; i < 3; i++) {
    Mark &m = marks_[i];
    m.step = Step::None;
    m.root = lv_obj_create(root_);
    lv_obj_remove_style_all(m.root);
    lv_obj_remove_flag(m.root, LV_OBJ_FLAG_SCROLLABLE);
    m.label = lv_label_create(m.root);
    const lv_font_t *face = renderer_.text_font(kText2);
    lv_obj_set_style_text_font(m.label, face ? face : LV_FONT_DEFAULT, 0);
    lv_label_set_text(m.label, names[i].c_str());
    lv_obj_set_pos(m.label, 20, 0);
  }
  place_marks();
}

// Beside one another in the middle.
void S3Start::place_marks() {
  constexpr int kGap = 28;
  int width = -kGap;
  for (Mark &m : marks_) {
    const lv_font_t *face = lv_obj_get_style_text_font(m.label, LV_PART_MAIN);
    lv_obj_set_size(m.root, 20 + width_of(face, lv_label_get_text(m.label)) + 1, lv_font_get_line_height(face));
    lv_obj_update_layout(m.root);
    width += lv_obj_get_width(m.root) + kGap;
  }
  int x = std::max(0, (kScreen - width) / 2);
  for (Mark &m : marks_) {
    lv_obj_set_pos(m.root, x, kMarks);
    x += lv_obj_get_width(m.root) + kGap;
  }
}

/* A step's sign and colour: a tick, a cross, a dot filled or not, a dash -- drawn, the design's fonts have none of them. */
void S3Start::set(Mark &m, Step step) {
  if (m.step == step)
    return;
  m.step = step;
  const uint32_t colour = step == Step::Done ? kOk : step == Step::Failed ? kErr : step == Step::Busy ? text() : dim();
  lv_obj_set_style_text_color(m.label, lv_color_hex(colour), 0);
  if (m.sign)
    lv_obj_delete(m.sign);
  m.sign = lv_obj_create(m.root);
  lv_obj_remove_style_all(m.sign);
  lv_obj_remove_flag(m.sign, LV_OBJ_FLAG_SCROLLABLE);
  lv_obj_set_size(m.sign, 14, 14);
  lv_obj_set_pos(m.sign, 0, (lv_font_get_line_height(lv_obj_get_style_text_font(m.label, LV_PART_MAIN)) - 14) / 2);
  const auto stroke = [&](const lv_point_precise_t *points, int count) {
    lv_obj_t *line = lv_line_create(m.sign);
    lv_line_set_points(line, points, count);
    lv_obj_set_style_line_width(line, 2, 0);
    lv_obj_set_style_line_rounded(line, true, 0);
    lv_obj_set_style_line_color(line, lv_color_hex(colour), 0);
  };
  static constexpr lv_point_precise_t kTick[] = {{1, 7}, {5, 11}, {12, 3}}, kDown[] = {{2, 2}, {11, 11}}, kUp[] = {{2, 11}, {11, 2}};
  switch (step) {
    case Step::Done: stroke(kTick, 3); break;
    case Step::Failed: stroke(kDown, 2); stroke(kUp, 2); break;
    case Step::Busy: box(m.sign, 2, 2, 10, 10, colour); break;
    case Step::Skipped: box(m.sign, 2, 6, 10, 2, colour); break;
    default: {
      lv_obj_t *ring = box(m.sign, 2, 2, 10, 10, colour);
      lv_obj_set_style_bg_opa(ring, LV_OPA_TRANSP, 0);
      lv_obj_set_style_border_width(ring, 2, 0);
      lv_obj_set_style_border_color(ring, lv_color_hex(colour), 0);
    }
  }
}

void S3Start::work(int64_t now) {
  const double p = static_cast<double>((now - since_) % kTurnMs) / kTurnMs;
  const lv_opa_t there = static_cast<lv_opa_t>(std::lround(255 * (1 - ramp(p, 0.85, 0.97))));
  const double wide[] = {22 * kUnit * ramp(p, 0.05, 0.35), 17 * kUnit * ramp(p, 0.35, 0.6)};
  for (int i = 0; i < 2; i++) {
    lv_obj_set_width(written_[i], std::lround(wide[i]));
    if (lv_obj_get_style_bg_opa(written_[i], LV_PART_MAIN) != there)
      lv_obj_set_style_bg_opa(written_[i], there, 0);
  }
  const auto on = static_cast<uint8_t>(std::lround(255 * (1 - ramp(p, 0.45, 0.55) + ramp(p, 0.9, 1))));
  const lv_color_t bars[] = {lv_color_mix(lv_color_hex(kOrange), lv_color_hex(kPeach), on),
                             lv_color_mix(lv_color_hex(kOrange), lv_color_hex(kPeach), 255 - on)};
  for (int i = 0; i < 2; i++)
    if (!lv_color_eq(lv_obj_get_style_bg_color(switched_[i], LV_PART_MAIN), bars[i]))
      lv_obj_set_style_bg_color(switched_[i], bars[i], 0);
}

// An IPv6 address behind what stands before it: too long, cut in its middle.
std::string S3Start::fitting(const std::string &address, const std::string &before) const {
  const lv_font_t *face = lv_obj_get_style_text_font(where_, LV_PART_MAIN);
  std::string text = before + address;
  const size_t last = address.rfind(':');
  for (size_t cut = last; width_of(face, text) > kScreen - 34 && cut != std::string::npos && cut > 0;) {
    cut = address.rfind(':', cut - 1);
    if (cut == std::string::npos)
      break;
    text = before + address.substr(0, cut) + ":…" + address.substr(last);
  }
  return text;
}

void S3Start::show(bool here, const PanelStatus &status, const Texts &t, const std::string &language, int text, int dim,
                   int64_t now) {
  if (root_ && (!here || language != language_ || text != text_ || dim != dim_)) {
    lv_obj_delete(root_);
    root_ = nullptr;
    marks_ = {};
  }
  if (!here) {
    since_ = 0;
    return;
  }
  if (!root_) {
    language_ = language;
    text_ = text;
    dim_ = dim;
    network_ = "Network", items_ = "Items";
    for (const Names &n : kNames)
      if (language == n.language)
        network_ = n.network, items_ = n.items;
    openhab_set_ = !appcfg::openhab().url.empty();
    if (!since_) {
      since_ = now;
      share_ = 0;
      waiting_ = 0;
    }
    looked_ = 0;
    build();
  }
  work(now);

  static appoh::Status oh;
  if (!looked_ || now - looked_ >= kLookMs) {
    looked_ = now;
    oh = appoh::status();
  }
  const bool net = status.wifi, loaded = oh.connected && oh.received * 10 >= oh.subscribed * 9;
  waiting_ = net && openhab_set_ && !oh.connected ? (waiting_ ? waiting_ : now) : 0;
  const bool failed = waiting_ && now - waiting_ > kStalledMs && !oh.last_error.empty();
  const Step steps[] = {net ? Step::Done : Step::Busy,
                        !openhab_set_ ? Step::Skipped : oh.connected ? Step::Done : !net ? Step::Waiting : failed ? Step::Failed : Step::Busy,
                        !openhab_set_ ? Step::Skipped : !oh.connected ? Step::Waiting : loaded ? Step::Done : Step::Busy};
  double share = 0;
  for (int i = 0; i < 3; i++) {
    set(marks_[i], steps[i]);
    share += steps[i] == Step::Done || steps[i] == Step::Skipped ? 1 : 0;
  }
  if (steps[2] == Step::Busy && oh.subscribed)
    share += static_cast<double>(oh.received) / oh.subscribed;
  share_ += (share / 3 - share_) * 0.25;
  lv_obj_set_width(bar_, std::max<int>(kBarH, std::lround(kBarW * share_)));

  const std::string dot = " · ";
  uint32_t colour = rgb(text);
  std::string line;
  if (!net) {
    line = network_ + dot + t.boot_connecting;
  } else if (!openhab_set_) {
    line = "openHAB" + dot + t.undefined;
    colour = rgb(dim);
  } else if (!oh.connected) {
    line = "openHAB" + dot + t.boot_connecting;
  } else if (!loaded) {
    line = items_ + dot + std::to_string(oh.received) + " / " + std::to_string(oh.subscribed);
  } else {
    line = "openHAB" + dot + t.boot_connected;
    colour = kOk;
  }
  write(line_, line);
  paint(line_, colour);
  write(why_, failed ? oh.last_error : "");
  write(what_, status.device + dot + status.version);
  if (status.ip.empty() && status.ipv6.empty())
    write(where_, t.undefined);
  else
    write(where_, status.ipv6.empty() ? status.ip : fitting(status.ipv6, status.ip.empty() ? "" : status.ip + dot));
}

}  // namespace appdisplay::s3
