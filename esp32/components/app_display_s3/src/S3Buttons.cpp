#include "appdisplay/S3Buttons.h"

#include <algorithm>
#include <cmath>
#include <utility>

namespace appdisplay::s3 {
namespace {

constexpr int kScreen = 480;
constexpr double kScale = 480.0 / 450.0;   // the looks are given in the design's pixels, as in HomePage.kt
constexpr int kAround = 12;                // room round a button for what glows
constexpr int kText0 = 0, kText1 = 1, kText2 = 2, kText3 = 3, kIcon24 = 7, kIcon32 = 8, kIcon48 = 9;   // the design's fonts

int px(double v) { return static_cast<int>(std::lround(v * kScale)); }

struct Ink {
  double r, g, b, a;
  Ink with(double alpha) const { return {r, g, b, alpha}; }
};
constexpr Ink kWhite{1, 1, 1, 1}, kBlack{0, 0, 0, 1};

Ink ink_of(int rgb565) {
  return {((rgb565 >> 11) & 31) / 31.0, ((rgb565 >> 5) & 63) / 63.0, (rgb565 & 31) / 31.0, 1};
}
Ink rgb(uint32_t c) { return {(c >> 16 & 255) / 255.0, (c >> 8 & 255) / 255.0, (c & 255) / 255.0, 1}; }
Ink mix(const Ink &a, const Ink &b, double t) {
  return {a.r + (b.r - a.r) * t, a.g + (b.g - a.g) * t, a.b + (b.b - a.b) * t, a.a + (b.a - a.a) * t};
}
lv_color_t colour(const Ink &c) {
  return lv_color_make(std::lround(c.r * 255), std::lround(c.g * 255), std::lround(c.b * 255));
}
lv_opa_t opacity(const Ink &c) { return static_cast<lv_opa_t>(std::lround(std::clamp(c.a, 0.0, 1.0) * 255)); }

// What is written on the accent: white, on a bright one the accent darkened.
Ink on_accent(const Ink &accent) {
  return 0.2126 * accent.r + 0.7152 * accent.g + 0.0722 * accent.b > 0.55 ? mix(accent, kBlack, 0.85) : kWhite;
}

// The gradient's second colour: the accent turned on round the colour wheel a little, a little darker.
Ink gradient_end(const Ink &accent) {
  const lv_color_t c = colour(accent);
  lv_color_hsv_t hsv = lv_color_rgb_to_hsv(c.red, c.green, c.blue);
  const lv_color_t end = lv_color_hsv_to_rgb((hsv.h + 35) % 360, hsv.s, static_cast<uint8_t>(hsv.v * 0.88));
  return {end.red / 255.0, end.green / 255.0, end.blue / 255.0, 1};
}

int width_of(const lv_font_t *font, const std::string &text) {
  lv_point_t size{};
  if (font && !text.empty())
    lv_text_get_size(&size, text.c_str(), font, 0, 0, LV_COORD_MAX, LV_TEXT_FLAG_NONE);
  return size.x;
}

lv_obj_t *box(lv_obj_t *parent, int x, int y, int w, int h, int radius) {
  lv_obj_t *made = lv_obj_create(parent);
  lv_obj_remove_style_all(made);
  lv_obj_remove_flag(made, LV_OBJ_FLAG_SCROLLABLE);
  lv_obj_set_pos(made, x, y);
  lv_obj_set_size(made, w, h);
  lv_obj_set_style_radius(made, radius, 0);
  return made;
}
void paint(lv_obj_t *obj, const Ink &c) {
  lv_obj_set_style_bg_color(obj, colour(c), 0);
  lv_obj_set_style_bg_opa(obj, opacity(c), 0);
}
void edge(lv_obj_t *obj, int width, const Ink &c) {
  lv_obj_set_style_border_width(obj, width, 0);
  lv_obj_set_style_border_color(obj, colour(c), 0);
  lv_obj_set_style_border_opa(obj, opacity(c), 0);
}
void write(lv_obj_t *obj, const Ink &c) {
  lv_obj_set_style_text_color(obj, colour(c), 0);
  lv_obj_set_style_text_opa(obj, opacity(c), 0);
}
void gradient(lv_obj_t *obj, const Ink &from, const Ink &to) {
  lv_obj_set_style_bg_opa(obj, LV_OPA_COVER, 0);
  lv_obj_set_style_bg_grad_dir(obj, LV_GRAD_DIR_HOR, 0);
  lv_obj_set_style_bg_color(obj, colour(from), 0);
  lv_obj_set_style_bg_grad_color(obj, colour(to), 0);
  lv_obj_set_style_bg_main_opa(obj, opacity(from), 0);
  lv_obj_set_style_bg_grad_opa(obj, opacity(to), 0);
}

}  // namespace

void S3Buttons::fade_to(void *button, int32_t fill) {
  auto *b = static_cast<Button *>(button);
  b->fill = fill;
  for (const auto &fade : b->fades)
    fade(fill / 256.0);
}

void S3Buttons::scale_to(void *object, int32_t scale) {
  lv_obj_set_style_transform_scale(static_cast<lv_obj_t *>(object), scale, 0);
}

void S3Buttons::show(const Engine::ScreenButtons &buttons, bool here, const std::array<std::string, 2> &states) {
  if (!here && !here_)
    return;
  const bool same_look = [&] {   // all but whether they are on
    Engine::ScreenButtons a = buttons, b = shown_;
    for (auto *all : {&a, &b})
      for (auto &one : all->button)
        one.on = false;
    return a == b;
  }();
  const Engine::ScreenButtons before = std::exchange(shown_, buttons);
  for (int i = 0; i < Engine::ScreenButtons::kCount; i++) {
    Button &b = button_[i];
    const bool wanted = here && buttons.button[i].shown;
    const bool was_on = before.button[i].on, is_on = buttons.button[i].on;
    if (wanted && b.root && same_look && states[i] == states_[i])
      continue;
    if (b.root) {
      lv_anim_delete(&b, fade_to);
      lv_anim_delete(b.root, scale_to);
      lv_obj_delete(b.root);
      b.root = nullptr;
      b.fades.clear();
    }
    if (!wanted)
      continue;
    const bool fades = here_ && same_look && was_on != is_on;   // the page has just come: as it is at once
    states_[i] = states[i];
    const int from = fades ? b.fill : is_on ? 256 : 0;
    build(i);
    fade_to(&b, from);
    if (fades) {
      lv_anim_t anim;
      lv_anim_init(&anim);
      lv_anim_set_var(&anim, &b);
      lv_anim_set_exec_cb(&anim, fade_to);
      lv_anim_set_values(&anim, from, is_on ? 256 : 0);
      lv_anim_set_duration(&anim, 220);
      lv_anim_set_path_cb(&anim, lv_anim_path_ease_in_out);
      lv_anim_start(&anim);
    }
  }
  states_ = states;
  here_ = here;
}

int S3Buttons::at(int x, int y) const {
  for (int i = 0; i < Engine::ScreenButtons::kCount; i++) {
    const Button &b = button_[i];
    const int top = b.y + (shown_.style == "label" ? px(15) : 0);   // over it home's lowest shortcuts
    if (b.root && x >= b.x && x < b.x + b.w && y >= top && y < b.y + b.h)
      return i;
  }
  return -1;
}

void S3Buttons::press(int index, bool down) {
  if (index < 0 || index >= Engine::ScreenButtons::kCount || !button_[index].root || shown_.style == "label" || shown_.style == "dock")
    return;
  lv_obj_t *root = button_[index].root;
  lv_anim_delete(root, scale_to);
  lv_anim_t anim;
  lv_anim_init(&anim);
  lv_anim_set_var(&anim, root);
  lv_anim_set_exec_cb(&anim, scale_to);
  lv_anim_set_values(&anim, lv_obj_get_style_transform_scale_x(root, 0), down ? 243 : 256);
  lv_anim_set_duration(&anim, down ? 90 : 220);
  lv_anim_set_path_cb(&anim, down ? lv_anim_path_ease_out : lv_anim_path_overshoot);
  lv_anim_start(&anim);
}

/* One button, all it consists of with its colours while off; what changes while it goes on goes into `fades`. The
   numbers are HomePage.kt's (RelayButton, Key, GradientCard, SoftButton, DockHalf), in the design's pixels. */
void S3Buttons::build(int index) {
  Button &b = button_[index];
  const Engine::ScreenButtons &all = shown_;
  const Engine::ScreenButton &what = all.button[index];
  const std::string &style = all.style, &state = states_[index];
  const bool low = all.low, right = index == 1, light = all.light;
  const Ink accent = ink_of(all.accent), text = ink_of(all.text), dim = ink_of(all.dim), tile = ink_of(all.tile),
            tile_text = ink_of(all.tile_text), tile_dim = ink_of(all.tile_dim), tile_on = ink_of(all.tile_on),
            tile_on_text = ink_of(all.tile_on_text), pill = ink_of(all.pill), track = ink_of(all.track);
  const Ink wash = light ? kBlack : kWhite;
  const Ink lit_icon = all.ring ? tile_on_text : accent;
  const auto fade = [&b](std::function<void(double)> f) { b.fades.push_back(std::move(f)); };

  if (style == "label") {
    b.w = px(140);
    b.h = px(48);
    b.x = px(right ? 348 : 107) - b.w / 2;
    b.y = kScreen - px(37) - px(14);
  } else {
    const int margin = px(12), gap = px(12);
    b.w = (kScreen - 2 * margin - gap) / 2;
    b.h = px(low ? 60 : 84);
    b.x = margin + index * (b.w + gap);
    b.y = kScreen - margin - b.h;
  }
  const bool dock = style == "dock", joined = dock && all.button[0].shown && all.button[1].shown;
  const int half_gap = joined ? px(12) / 2 : 0, w = b.w, h = b.h, mid = h / 2;
  const int o = dock ? 0 : kAround;   // where the button is in its object
  if (dock) {
    b.w += half_gap;
    b.x -= right ? half_gap : 0;
  }
  b.root = box(layer_, b.x - o, b.y - o, b.w + 2 * o, b.h + 2 * o, 0);
  lv_obj_set_style_transform_pivot_x(b.root, b.w / 2 + o, 0);
  lv_obj_set_style_transform_pivot_y(b.root, b.h / 2 + o, 0);
  lv_obj_t *const root = b.root;

  const auto part = [root, o](int x, int y, int pw, int ph, int radius) { return box(root, o + x, o + y, pw, ph, radius); };
  // a text at `x` with its middle on `y`; font down one size where it does not fit `room`, then cut
  enum { Left, Middle, Right };
  const auto label = [&](const std::string &s, int x, int y, int font, int room, int align = Left) {
    if (font > 0 && font <= kText3 && width_of(renderer_.text_font(font), s) > room)
      font--;
    const lv_font_t *f = renderer_.text_font(font);
    lv_obj_t *made = lv_label_create(root);
    lv_obj_remove_style_all(made);
    if (f)
      lv_obj_set_style_text_font(made, f, 0);
    lv_label_set_long_mode(made, LV_LABEL_LONG_DOT);
    lv_label_set_text(made, s.c_str());
    lv_obj_set_style_text_align(made, align == Middle ? LV_TEXT_ALIGN_CENTER : align == Right ? LV_TEXT_ALIGN_RIGHT : LV_TEXT_ALIGN_LEFT, 0);
    const int fh = f ? static_cast<int>(f->line_height) : 0;
    lv_obj_set_size(made, room, fh);
    lv_obj_set_pos(made, o + (align == Middle ? x - room / 2 : align == Right ? x - room : x), o + y - fh / 2);
    return made;
  };
  const auto icon = [&](int x, int y, int font) { return label(what.icon, x, y, font, 60, Middle); };
  // the icon and the label together in the middle: where they start, and how wide the label is
  const auto centred = [&](int cx, int before, int font, int room) {
    int tw = width_of(renderer_.text_font(font), what.label);
    if (tw > room)
      tw = std::min(width_of(renderer_.text_font(font - 1), what.label), room);
    return cx - (before + tw) / 2;
  };
  const Ink faint = tile.with(0.92);

  if (style == "label") {
    lv_obj_t *name = label(what.label, w / 2, px(14 + 10), kText1, px(120), Middle);
    write(name, right ? dim : text);
    lv_obj_t *bar = part((w - px(120)) / 2, px(14 + 24), px(120), 3, 0);
    fade([=](double f) { paint(bar, mix(tile, accent, f)); });
  } else if (style == "pills" || style == "tiles" || style == "switches") {
    const bool pills = style == "pills", tiles = style == "tiles";
    lv_obj_t *back = part(0, 0, w, h, pills ? LV_RADIUS_CIRCLE : px(14));
    const Ink on_back = pills ? accent : tiles ? tile_on : faint;
    const Ink on_ink = pills ? kWhite : tiles ? tile_on_text : tile_text;
    const Ink on_icon = pills ? kWhite : lit_icon;
    const bool ring = all.ring && !pills;
    fade([=](double f) {
      paint(back, mix(faint, on_back, f));
      edge(back, ring && f > 0 ? px(3) : 0, accent.with(f));
    });
    lv_obj_t *sign, *name;
    if (pills) {
      const int room = w - h - px(32), x0 = centred(w / 2, px(32), kText3, room);
      sign = icon(x0 + px(13), mid, kIcon32);
      name = label(what.label, x0 + px(32), mid, kText3, room);
    } else if (tiles) {
      const int left = px(low ? 54 : 62);
      sign = icon(px(low ? 28 : 32), mid, low ? kIcon32 : kIcon48);
      lv_obj_t *line = label(state, left, mid - px(low ? 10 : 12), low ? kText0 : kText1, w - left - px(2));
      name = label(what.label, left, mid + px(low ? 9 : 11), kText3, w - left - px(8));
      fade([=](double f) { write(line, mix(tile_text, on_ink, f).with(0.7)); });
    } else {
      const int sw = px(low ? 46 : 52), sh = px(low ? 26 : 30), sx = w - px(12) - sw, sy = (h - sh) / 2;
      sign = icon(px(26), mid, kIcon32);
      name = label(what.label, px(50), mid, kText3, w - px(50) - sw - px(16));
      lv_obj_t *way = part(sx, sy, sw, sh, LV_RADIUS_CIRCLE);
      const int k = sh - px(6), from = sx + px(3), to = sx + sw - px(3) - k;
      lv_obj_t *knob = part(from, sy + px(3), k, k, LV_RADIUS_CIRCLE);
      paint(knob, kWhite);
      fade([=](double f) {
        paint(way, mix(track, accent, f));
        lv_obj_set_x(knob, o + from + static_cast<int>(std::lround((to - from) * f)));
      });
    }
    fade([=](double f) {
      write(sign, mix(dim, on_icon, f));
      write(name, mix(tile_text, on_ink, f));
    });
  } else if (style == "framed" || style == "stacked") {
    const bool stacked = style == "stacked";
    lv_obj_t *wide = part(-px(2), px(2), w + px(4), h + px(4), px(6));
    lv_obj_t *under = part(0, px(3), w, h, px(5));
    fade([=](double f) {
      paint(wide, accent.with(0.25 * f));
      paint(under, accent.with(f));
    });
    const Ink on_edge = accent.with(0.6);
    lv_obj_t *key;
    int kx = 0, ky = 0, kw = w, kh = h;
    if (stacked) {
      key = part(0, 0, w, h, px(5));
    } else {
      paint(part(0, 0, w, h, px(5)), mix(tile, kBlack, light ? 0.12 : 0.4));
      kx = ky = px(5);
      kw = w - 2 * kx;
      kh = h - 2 * ky;
      key = part(kx, ky, kw, kh, px(2));
    }
    // over the glow the key is solid, else the accent would shine through it
    fade([=](double f) {
      paint(key, tile.with(0.92 + 0.08 * f));
      edge(key, stacked && f > 0 ? px(1.5) : 0, on_edge.with(0.6 * f));
    });
    lv_obj_t *sign, *name, *bar;
    if (stacked) {
      sign = icon(w / 2, mid - px(low ? 10 : 12), low ? kIcon24 : kIcon32);
      name = label(what.label, w / 2, mid + px(low ? 11 : 16), kText2, w - px(16), Middle);
      bar = part(px(20), h - px(low ? 7 : 9), w - px(40), px(3), 1);
    } else {
      const int room = kw - px(56), x0 = kx + centred(kw / 2, px(30), kText3, room), cy = ky + kh / 2 - px(3);
      sign = icon(x0 + px(11), cy, kIcon24);
      name = label(what.label, x0 + px(30), cy, kText3, room);
      bar = part(kx + kw / 2 - px(14), ky + kh - px(low ? 7 : 9), px(28), px(4), 1);
    }
    write(name, tile_text);
    fade([=](double f) {
      write(sign, mix(tile_dim, lit_icon, f));
      paint(bar, mix(track, accent, f));
    });
  } else if (style == "gradient" || style == "gradient_info") {
    paint(part(0, 0, w, h, px(14)), faint);
    lv_obj_t *lit = part(0, 0, w, h, px(14));
    const Ink end = gradient_end(accent), bright = kWhite.with(0.88);
    fade([=](double f) { gradient(lit, accent.with(f), end.with(f)); });
    lv_obj_t *name, *line;
    if (style == "gradient_info") {
      const int d = px(low ? 34 : 40), left = px(12) + d + px(10), room = w - left - px(8);
      lv_obj_t *disc = part(px(12), (h - d) / 2, d, d, LV_RADIUS_CIRCLE);
      lv_obj_t *sign = icon(px(12) + d / 2, mid, kIcon24);
      name = label(what.label, left, mid - px(low ? 8 : 9), kText2, room);
      line = label(what.info.empty() ? state : state + " · " + what.info, left, mid + px(low ? 11 : 13), kText0, room);
      fade([=](double f) {
        paint(disc, mix(rgb(0x3A3D40), kWhite.with(0.22), f));
        write(sign, mix(dim, kWhite, f));
      });
    } else {
      lv_obj_t *sign = icon(w - px(26), mid - px(4), kIcon48);   // twice as large as the largest of the fonts
      lv_obj_set_style_transform_pivot_x(sign, LV_PCT(50), 0);
      lv_obj_set_style_transform_pivot_y(sign, LV_PCT(50), 0);
      lv_obj_set_style_transform_scale(sign, low ? 437 : 546, 0);
      line = label(state, px(16), mid - px(low ? 10 : 12), kText0, w - px(60));
      name = label(what.label, px(16), mid + px(low ? 9 : 10), kText3, w - px(60));
      fade([=](double f) { write(sign, kWhite.with(0.06 + 0.16 * f)); });
    }
    fade([=](double f) {
      write(name, mix(tile_text, kWhite, f));
      write(line, mix(dim, bright, f));
    });
  } else if (style == "fill" || style == "outline" || style == "neon") {
    lv_obj_t *back, *sign, *name;
    const int small = low ? kIcon24 : kIcon32;
    if (style == "fill") {
      const Ink on_ink = on_accent(accent);
      paint(part(0, 0, w, h, px(16)), faint);
      back = part(0, 0, w, h, px(16));
      sign = icon(px(30), mid, small);
      name = label(what.label, px(54), mid, kText2, w - px(54) - px(12));
      fade([=](double f) {
        gradient(back, accent.with(f), accent.with(0.22 * f));
        write(sign, mix(dim, on_ink, f));
        write(name, mix(text, on_ink, f));
      });
    } else {
      const bool neon = style == "neon";
      const Ink solid = light ? accent : kWhite, base = light ? rgb(0xF6F6F6) : rgb(0x1C1F24);
      if (neon)
        for (const auto &[grow, strength] : {std::pair{px(6), 0.10}, std::pair{px(3), 0.22}}) {
          lv_obj_t *glow = part(-grow, -grow, w + 2 * grow, h + 2 * grow, px(14) + grow);
          fade([=, strength = strength](double f) { paint(glow, accent.with(strength * f)); });
        }
      back = part(0, 0, w, h, neon ? px(14) : px(16));
      const int room = w - px(64), x0 = centred(w / 2, px(36), kText2, room);
      sign = icon(x0 + px(13), mid, small);
      name = label(what.label, x0 + px(36), mid, kText2, room);
      const Ink on_name = neon ? text : light ? kWhite : tile_on_text, off_name = neon ? dim : text;
      const Ink on_sign = !neon && light ? kWhite : accent;
      fade([=](double f) {
        paint(back, neon ? mix(base, accent, 0.10 * f).with(1) : solid.with(f));
        edge(back, 2, neon ? mix(pill, accent, f) : mix(wash.with(0.3), solid, f));
        write(sign, mix(dim, on_sign, f));
        write(name, mix(off_name, on_name, f));
      });
    }
  } else if (style == "app_icon" || style == "ring") {
    const Ink on_ink = on_accent(accent);
    paint(part(0, 0, w, h, px(16)), faint);
    lv_obj_t *sign;
    if (style == "app_icon") {
      const int q = std::min(h - px(16), px(52)), left = px(10) + q + px(12), room = w - left - px(8);
      lv_obj_t *square = part(px(10), (h - q) / 2, q, q, q * 3 / 10);
      sign = icon(px(10) + q / 2, mid, low ? kIcon24 : kIcon32);
      write(label(what.label, left, mid - px(low ? 7 : 9), kText2, room), text);
      write(label(state, left, mid + px(low ? 11 : 13), kText0, room), dim);
      fade([=](double f) {
        paint(square, mix(pill, accent, f));
        write(sign, mix(text, on_ink, f));
      });
    } else {
      const int d = px(low ? 40 : 48), left = px(12) + d + px(12), dy = (h - d) / 2;
      lv_obj_t *glow = part(px(12) - px(4), dy - px(4), d + 2 * px(4), d + 2 * px(4), LV_RADIUS_CIRCLE);
      lv_obj_t *disc = part(px(12), dy, d, d, LV_RADIUS_CIRCLE);
      sign = icon(px(12) + d / 2, mid, kIcon24);
      write(label(what.label, left, mid, kText2, w - left - px(8)), text);
      fade([=](double f) {
        paint(glow, accent.with(0.25 * f));
        paint(disc, accent.with(f));
        edge(disc, 2, track.with(1 - f));
        write(sign, mix(dim, on_ink, f));
      });
    }
  } else if (style == "round") {
    const Ink on_ink = on_accent(accent);
    const int d = std::min(h - px(4), px(64)), dx = right ? w - d - px(2) : px(2), dy = (h - d) / 2;
    for (const auto &[grow, strength] : {std::pair{px(10), 0.12}, std::pair{px(5), 0.22}}) {
      lv_obj_t *glow = part(dx - grow, dy - grow, d + 2 * grow, d + 2 * grow, LV_RADIUS_CIRCLE);
      fade([=, strength = strength](double f) { paint(glow, accent.with(strength * f)); });
    }
    lv_obj_t *disc = part(dx, dy, d, d, LV_RADIUS_CIRCLE);
    lv_obj_t *sign = icon(dx + d / 2, mid, low ? kIcon24 : kIcon32);
    const int room = w - d - px(18), tx = right ? dx - px(12) : dx + d + px(12);
    write(label(what.label, tx, mid - px(low ? 7 : 9), kText2, room, right ? Right : Left), text);
    write(label(state, tx, mid + px(low ? 11 : 13), kText0, room, right ? Right : Left), dim);
    fade([=](double f) {
      paint(disc, mix(wash.with(0.1), accent, f));
      edge(disc, 1, wash.with(0.16 * (1 - f)));
      write(sign, mix(text, on_ink, f));
    });
  } else if (dock) {
    // one bar under both, each reaching to the middle of the gap: round at the outer end only
    const Ink bar = light ? kBlack.with(0.07) : rgb(0x12161E).with(0.72);
    lv_obj_t *clip = box(root, 0, 0, b.w, h, 0);
    const int past = joined ? px(22) + 1 : 0;   // the round corners of the inner end beyond what is seen of it
    paint(box(clip, right ? -past : 0, 0, b.w + past, h, px(22)), bar);
    const int cx = right ? half_gap : 0;
    if (joined && right)
      paint(box(clip, 0, (h - px(36)) / 2, 1, px(36), 0), wash.with(0.14));
    lv_obj_t *mark = box(clip, cx + w * 3 / 10, -px(3), w * 4 / 10, 2 * px(3), px(3));
    const int room = w - px(64), x0 = centred(cx + w / 2, px(36), kText2, room);
    lv_obj_t *sign = icon(x0 + px(13), mid + px(2), low ? kIcon24 : kIcon32);
    lv_obj_t *name = label(what.label, x0 + px(36), mid + px(2), kText2, room);
    fade([=](double f) {
      paint(mark, mix(track, accent, f));
      write(sign, mix(dim, accent, f));
      write(name, mix(dim, text, f));
    });
  } else {   // glass
    lv_obj_t *back = part(0, 0, w, h, px(18));
    lv_obj_t *sign = icon(px(30), mid, low ? kIcon24 : kIcon32);
    const int left = px(56), room = w - left - px(10);
    write(label(state, left, mid - px(low ? 9 : 11), kText0, room), dim);
    write(label(what.label, left, mid + px(low ? 9 : 10), kText2, room), text);
    fade([=](double f) {
      paint(back, mix(wash.with(light ? 0.06 : 0.08), accent.with(0.22), f));
      edge(back, 1, mix(wash.with(light ? 0.14 : 0.16), accent, f));
      write(sign, mix(dim, accent, f));
    });
  }
}

}  // namespace appdisplay::s3
