/*
   The pages whose places depend on how much is on them, as the NSPanel Pro lays them out (android EntitiesPage.kt,
   CoverPage.kt, ButtonsPage.kt tileGrid, QrPage.kt). tools/s3_places.py has them with all there is room for; from there
   each object is moved here, on the page shown only.
*/

#include "appdisplay/S3Renderer.h"

#include <algorithm>
#include <cmath>

namespace appdisplay::s3 {

namespace {
constexpr double S = 480.0 / 450.0;   // the design's pixels
constexpr double kMargin = 12 * S;

int px(double v) { return static_cast<int>(std::lround(v)); }

/* "row12_text": 12, and what follows the underscore; 0: not one of `kind`. */
int number_of(const std::string &name, const char *kind, std::string &part) {
  const std::string k = kind;
  if (!name.starts_with(k))
    return 0;
  const size_t end = name.find('_', k.size());
  const int n = std::atoi(name.c_str() + k.size());
  part = n > 0 && end != std::string::npos ? name.substr(end + 1) : "";
  return n;
}
}  // namespace

void S3Renderer::arrange(const std::string &page, int count, bool spread,
                         const std::function<void(const std::string &, const LayoutObject &)> &moved) {
  if (current_page_ != page)
    return;
  const double h = others_height_;
  const auto each = [&](const auto &place) {   // from where the page has it, every time
    for (auto &[key, obj] : visible_objects_) {
      const auto base = objects_.find(key);
      if (base == objects_.end())
        continue;
      LayoutObject to = base->second;
      place(to);
      obj.x = to.x, obj.y = to.y, obj.w = to.w, obj.h = to.h;
      if (to.f != base->second.f)
        obj.f = to.f;
      moved(page, obj);   // all of them: the engine may still have the places of the page before
    }
  };
  std::string part;

  if (page == "entities") {   // all on one sheet: further apart, up to 50 px
    const double top = 46 * S, base = 35 * S;
    const double step = !spread ? base : std::max(base, std::min((h - 30 * S - top) / std::max(1, count), 50 * S));
    each([&](LayoutObject &o) {
      if (const int row = number_of(o.name, "row", part))
        o.y += px(part == "line" ? row * (step - base) : (row - 0.5) * (step - base));
    });
  } else if (page == "entities_cards") {   // higher ones, their texts larger
    const double top = 44 * S, gap = 6 * S, base = 64 * S;
    const int lines = std::max(1, (count + 1) / 2);
    const double step = !spread ? base : std::max(base, std::min((h - 30 * S - top + gap) / lines, 90 * S));
    const bool big = step - gap >= 74 * S;
    each([&](LayoutObject &o) {
      const int card = number_of(o.name, "card", part);
      if (!card)
        return;
      const int line = (card - 1) / 2;
      if (part == "pic") {
        o.y = px(top + line * step);
        o.h = px(step - gap);
        return;
      }
      o.y += px(line * (step - base) + (step - base) / 2);
      if (big && part == "text")
        o.y -= 1, o.f = 1;
      if (big && part == "value")
        o.y += 2, o.f = 3;
    });
  } else if (page == "covers") {   // one sheet: all of it in the middle of the height
    const double row = 42 * S, step = 46 * h / 320 * 0.8 + 46 * S * 0.2;
    const double used = 64 * S + count * step - (step - row);
    const int down = !spread ? 0 : px(std::max(0.0, (h - 54 * S - used) / 2));
    each([&](LayoutObject &o) {
      if (o.name.starts_with("all") || o.name.starts_with("row") || o.name.starts_with("preset"))
        o.y += down;
    });
  } else if (page == "buttons") {   // a few stations: as large as they fit (count 0: a button page)
    const double gap = 14 * S, top0 = 46 * S, room = h - 34 * S - top0, least = (480 - 2 * kMargin - 3 * gap) / 4;
    double tile = least, across = gap, left = kMargin, top = 0;
    int cols = 4, rows = 3 * least + 2 * gap <= room ? 3 : 2;
    bool larger = false;
    for (int c = 3; spread && count > 0 && c <= 5; c++) {
      const int r = (count + c - 1) / c;
      if (r > 3)
        continue;
      const double t = std::min((480 - 2 * kMargin - (c - 1) * gap) / c, (room - (r - 1) * gap) / r);
      const int empty = r * c - count, best = rows * cols - count;
      if (t < tile - 0.5 || (t < tile + 0.5 && empty >= best))
        continue;
      larger = true;
      tile = t, cols = c, rows = r;
      across = std::min((480 - 2 * kMargin - c * t) / (c - 1), 2 * gap);
      left = (480 - c * t - (c - 1) * across) / 2;
      top = top0 + std::max(0.0, (room - (r * t + (r - 1) * gap)) / 2 - 8 * S);
    }
    const double s = std::max(S, tile / 96);
    each([&](LayoutObject &o) {
      const int n = number_of(o.name, "tile", part);
      if (!n || !larger || n > rows * cols)
        return;
      const int x = px(left + (n - 1) % cols * (tile + across)), y = px(top + (n - 1) / cols * (tile + gap)), t = px(tile);
      if (part == "pic" || part == "hs") {
        o.x = x - 2, o.y = y - 2, o.w = o.h = t + 4;
      } else if (part == "center") {
        o.x = x + (t - o.w) / 2, o.y = y + px(0.40 * tile - o.h / 2.0) - 1;
      } else if (part == "text") {
        o.x = x + 6, o.w = t - 12, o.y = y + px(tile - 17 * s - o.h / 2.0);
        o.f = tile >= 130 ? 2 : tile >= 112 ? 1 : 0;
      }
    });
  } else if (page == "boot" && count > 0) {   // the hotspot's code takes the right: the values under their labels
    each([&](LayoutObject &o) {
      const std::string name = o.name.substr(0, o.name.find('_'));
      const int k = name == "firmware" ? 0 : name == "device" ? 1 : name == "ip" ? 2 : -1;
      if (o.name == "status")
        o.y = 176;
      else if (k >= 0)
        o.x = 30, o.w = 216, o.y = 234 + 70 * k + (o.name == name + "_value" ? 25 : 0);
    });
  } else if (page == "qr" && count > 0) {   // the caption right under the code's card
    each([&](LayoutObject &o) {
      if (o.name == "caption1" || o.name == "caption2")
        o.y = px(count + 2 * S + (o.name == "caption2" ? 24 * S : 0));
    });
  }
  ++revision_;
}

}  // namespace appdisplay::s3
