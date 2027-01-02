#include "appdisplay/Cover.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <deque>

#ifdef ESP_PLATFORM
#include <esp_heap_caps.h>
#endif

namespace appdisplay {

namespace {

/* A pixel in 5 bits per channel, as RGB565 (green's sixth bit repeats its
   top one: white stays white). */
uint16_t quantize(const uint8_t *p) {
  const unsigned r = p[0] >> 3, g = p[1] >> 3, b = p[2] >> 3;
  return static_cast<uint16_t>(r << 11 | (g << 1 | g >> 4) << 5 | b);
}

}  // namespace

Reveal reveal_of(const std::string &name) {
  if (name == "center") return Reveal::Center;
  if (name == "sharpen") return Reveal::Sharpen;
  if (name == "wipe") return Reveal::Wipe;
  return Reveal::Dissolve;
}

namespace {

/* The picture (w x h) with every block of block x block pixels in its average colour. */
std::vector<uint8_t> blocks(const uint8_t *rgb, int w, int h, int block) {
  std::vector<uint8_t> out(static_cast<size_t>(w) * h * 3);
  for (int by = 0; by < h; by += block)
    for (int bx = 0; bx < w; bx += block) {
      const int ey = std::min(h, by + block), ex = std::min(w, bx + block);
      uint32_t sum[3] = {0, 0, 0}, n = 0;
      for (int y = by; y < ey; y++)
        for (int x = bx; x < ex; x++, n++)
          for (int c = 0; c < 3; c++)
            sum[c] += rgb[(static_cast<size_t>(y) * w + x) * 3 + c];
      for (int y = by; y < ey; y++)
        for (int x = bx; x < ex; x++)
          for (int c = 0; c < 3; c++)
            out[(static_cast<size_t>(y) * w + x) * 3 + c] = static_cast<uint8_t>((sum[c] + n / 2) / n);
    }
  return out;
}

/* Room for a block of `bytes` and some to spare. Built without exceptions, the firmware aborts when an allocation
   fails: a picture whose rectangles the memory left cannot hold (a camera's snapshot, ten thousands of small ones,
   beside the picture shown) is refused instead. On the host: always. */
constexpr size_t kSpare = 32 * 1024;
bool room_for(size_t bytes) {
#ifdef ESP_PLATFORM
  return heap_caps_get_largest_free_block(MALLOC_CAP_8BIT) >= bytes + kSpare;
#else
  (void)bytes;
  return true;
#endif
}

/* The rectangles of one picture (w x h pixels), from the middle outwards; none and `ok` false when the memory left
   cannot hold them. Counted first, then made in one block of their size: no block copied as it grows. */
std::vector<Cover::Rect> rects_of(const uint8_t *rgb, int w, int h, int scale, int radius, bool &ok) {
  const int width = w * scale, height = h * scale;

  // runs of a colour along each row, a run below one of the same place and colour joining it
  struct Run {
    uint16_t x, y, w, h;
    uint16_t colour;
  };
  /* The runs in a deque: pieces of 512 bytes, not one block of hundreds of KB copied as it grows (a camera's
     snapshot has ten thousands). The runs of the row above and of this one, by x: two vectors, not a map: a map's
     nodes are 32 bytes, kept in internal RAM (only larger blocks go to PSRAM), and an 80 px cover's thousands of them
     took ~80 KB of it. */
  std::deque<Run> runs;
  std::vector<size_t> above, here;
  for (int y = 0; y < h; y++) {
    const uint8_t *row = rgb + static_cast<size_t>(y) * w * 3;
    size_t a = 0;
    here.clear();
    for (int x = 0; x < w;) {
      const uint16_t c = quantize(row + x * 3);
      int end = x + 1;
      while (end < w && quantize(row + end * 3) == c)
        end++;
      while (a < above.size() && runs[above[a]].x < x)
        a++;
      if (a < above.size() && runs[above[a]].x == x && runs[above[a]].w == end - x && runs[above[a]].colour == c) {
        runs[above[a]].h++;
        here.push_back(above[a]);
      } else {
        here.push_back(runs.size());
        runs.push_back({static_cast<uint16_t>(x), static_cast<uint16_t>(y), static_cast<uint16_t>(end - x), 1, c});
      }
      x = end;
    }
    above.swap(here);
  }

  // the corners: how far a display row near the top or bottom starts inside (a quarter circle)
  std::vector<int> inset(radius);
  for (int i = 0; i < radius; i++) {
    const double dy = radius - i - 0.5;
    inset[i] = radius - static_cast<int>(std::lround(std::sqrt(radius * radius - dy * dy)));
  }
  const auto inset_of = [&](int y) {
    if (y < radius) return inset[y];
    if (y >= height - radius) return inset[height - 1 - y];
    return 0;
  };
  // each rectangle of the runs to `add` (x, y, w, h, colour): once counted, once made
  const auto each = [&](auto &&add) {
    for (const Run &r : runs) {
      const int x0 = r.x * scale, x1 = (r.x + r.w) * scale, y0 = r.y * scale, y1 = (r.y + r.h) * scale;
      // clear of the corners' columns: whole
      if (x0 >= radius && x1 <= width - radius) {
        add(x0, y0, x1 - x0, y1 - y0, r.colour);
        continue;
      }
      // the rows of the corners cut to the circle, rows alike together; the rest whole
      for (int y = y0; y < y1;) {
        const int in = inset_of(y);
        int end = y + 1;
        while (end < y1 && inset_of(end) == in)
          end++;
        const int a = std::max(x0, in), b = std::min(x1, width - in);
        add(a, y, b - a, end - y, r.colour);
        y = end;
      }
    }
  };
  size_t count = 0;
  each([&count](int, int, int w, int h, uint16_t) {
    if (w > 0 && h > 0)
      count++;
  });
  std::vector<Cover::Rect> rects;
  if (!room_for(count * sizeof(Cover::Rect))) {
    ok = false;
    return rects;
  }
  rects.reserve(count);
  each([&rects](int x, int y, int w, int h, uint16_t c) {
    if (w > 0 && h > 0)
      rects.push_back({static_cast<uint16_t>(x), static_cast<uint16_t>(y), static_cast<uint16_t>(w),
                       static_cast<uint16_t>(h), c});
  });
  runs = {};   // its memory back before the sort's

  // from the middle outwards: the picture grows from its centre instead of being wiped on from the top
  const auto distance = [width, height](const Cover::Rect &r) {
    const int dx = 2 * r.x + r.w - width, dy = 2 * r.y + r.h - height;   // twice the offset of its centre
    return dx * dx + dy * dy;
  };
  /* std::sort, in place: stable_sort asks for a buffer of half the rectangles, and on the panel (no exceptions) a
     buffer it cannot have aborts, nothrow or not. Ties by their place: rectangles never share their top left
     corner, so the order is the same each time. */
  std::sort(rects.begin(), rects.end(), [&](const Cover::Rect &a, const Cover::Rect &b) {
    const int da = distance(a), db = distance(b);
    return da != db ? da < db : a.y != b.y ? a.y < b.y : a.x < b.x;
  });
  return rects;
}

}  // namespace

Cover cover_rects(const uint8_t *rgb, int size, int scale, int radius, Reveal reveal) {
  return picture_rects(rgb, size, size, scale, radius, reveal);
}

Cover picture_rects(const uint8_t *rgb, int w, int h, int scale, int radius, Reveal reveal) {
  Cover out;
  if (!rgb || w <= 0 || h <= 0 || scale <= 0)
    return out;
  out.w = w * scale;
  out.h = h * scale;
  out.side = std::max(out.w, out.h);
  radius = std::clamp(radius, 0, std::min(out.w, out.h) / 2);
  bool ok = true;   // false: too many rectangles for the memory left, the picture refused (no rectangles)
  if (reveal == Reveal::Sharpen)   // coarse blocks first, each pass over the one before
    for (const int block : {8, 4}) {
      if (!room_for(static_cast<size_t>(w) * h * 3))   // the coarse copy of the picture
        return Cover{};
      const std::vector<uint8_t> coarse = blocks(rgb, w, h, block);
      const std::vector<Cover::Rect> pass = rects_of(coarse.data(), w, h, scale, radius, ok);
      if (!ok || !room_for((out.rects.size() + pass.size()) * sizeof(Cover::Rect)))
        return Cover{};
      out.rects.reserve(out.rects.size() + pass.size());
      out.rects.insert(out.rects.end(), pass.begin(), pass.end());
    }
  std::vector<Cover::Rect> full = rects_of(rgb, w, h, scale, radius, ok);
  if (!ok)
    return Cover{};
  if (reveal == Reveal::Wipe) {   // row by row from the top, each row from the left
    std::sort(full.begin(), full.end(), [](const Cover::Rect &a, const Cover::Rect &b) {   // in place (rects_of)
      return a.y != b.y ? a.y < b.y : a.x < b.x;
    });
  } else if (reveal == Reveal::Dissolve) {   // in a random order (the same for the same picture)
    uint32_t seed = 2463534242u;
    for (size_t i = full.size(); i > 1; i--) {
      seed ^= seed << 13;
      seed ^= seed >> 17;
      seed ^= seed << 5;
      std::swap(full[i - 1], full[seed % i]);
    }
  }
  if (out.rects.empty()) {   // the picture's own block, not a copy of it
    out.rects = std::move(full);
  } else {
    if (!room_for((out.rects.size() + full.size()) * sizeof(Cover::Rect)))
      return Cover{};
    out.rects.reserve(out.rects.size() + full.size());
    out.rects.insert(out.rects.end(), full.begin(), full.end());
  }
  return out;
}

Cover picture_pixels(std::vector<std::vector<uint8_t>> strips, int w, int h, int radius) {
  Cover out;
  if (w <= 0 || h <= 0 || strips.size() != static_cast<size_t>((h + Cover::kStrip - 1) / Cover::kStrip))
    return out;
  out.w = w;
  out.h = h;
  out.side = std::max(w, h);
  radius = std::clamp(radius, 0, std::min(w, h) / 2);
  static constexpr uint8_t kBayer[4][4] = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};
  for (size_t n = 0; n < strips.size(); n++) {
    const int top = static_cast<int>(n) * Cover::kStrip, end = std::min(h, top + Cover::kStrip);
    strips[n].resize(static_cast<size_t>(w) * (end - top) * 3);
    // where it lies: a pixel's two bytes never reach those of one not read yet, the alpha comes when all are read
    const uint8_t *rgb = strips[n].data();
    uint8_t *to = strips[n].data();
    for (int y = top; y < end; y++)
      for (int x = 0; x < w; x++, rgb += 3) {
        const int d = kBayer[y & 3][x & 3];   // soft gradients without steps: dithered
        const unsigned r = std::min(255, rgb[0] + d / 2) >> 3, g = std::min(255, rgb[1] + d / 4) >> 2,
                       b = std::min(255, rgb[2] + d / 2) >> 3;
        const unsigned c = r << 11 | g << 5 | b;
        *to++ = static_cast<uint8_t>(c);
        *to++ = static_cast<uint8_t>(c >> 8);
      }
    for (int y = top; y < end; y++)
      for (int x = 0; x < w; x++) {
        const int dx = std::max({radius - x, x - (w - 1 - radius), 0}), dy = std::max({radius - y, y - (h - 1 - radius), 0});
        *to++ = dx && dy ? static_cast<uint8_t>(255 * std::clamp(radius + 0.5f - std::hypot(dx - 0.5f, dy - 0.5f), 0.f, 1.f) + 0.5f)
                         : 255;
      }
  }
  out.strips = std::move(strips);
  return out;
}

bool cover_source(const std::string &text) {
  return text.rfind("http://", 0) == 0 || text.rfind("https://", 0) == 0 ||
         (text.size() > 1 && text[0] == '/' && text[1] != '/') || text.rfind("data:image/", 0) == 0;
}

void Chunks::append(const char *data, size_t n) {
  while (n > 0) {
    if (parts.empty() || parts.back().size() == kPart) {
      parts.emplace_back();
      parts.back().reserve(kPart);
    }
    const size_t take = std::min(n, kPart - parts.back().size());
    parts.back().append(data, take);
    data += take;
    n -= take;
    size += take;
  }
}

size_t Chunks::read(size_t at, uint8_t *out, size_t n) const {
  size_t done = 0;
  while (done < n && at < size) {
    const std::string &part = parts[at / kPart];
    const size_t off = at % kPart, take = std::min(n - done, part.size() - off);
    std::memcpy(out + done, part.data() + off, take);
    done += take;
    at += take;
  }
  return done;
}

std::string not_jpeg(const uint8_t *head, size_t n) {
  const auto starts = [&](const char *magic, size_t len) { return n >= len && std::memcmp(head, magic, len) == 0; };
  if (starts("\xff\xd8\xff", 3))
    return "";
  if (starts("\x89PNG", 4))
    return "a PNG";
  if (starts("GIF8", 4))
    return "a GIF";
  if (starts("RIFF", 4) && n >= 12 && std::memcmp(head + 8, "WEBP", 4) == 0)
    return "a WebP";
  if (starts("<", 1))
    return "a web page";
  return "not a picture it knows";
}

bool DataUriReader::feed(const char *data, size_t n, Chunks &out) {
  for (size_t i = 0; i < n; i++) {
    const char c = data[i];
    if (bad_ || done_)
      return !bad_;
    if (!in_body_) {   // "data:<type>;base64," first
      if (c != ',') {
        if (head_.size() >= 256) {
          bad_ = true;
          return false;
        }
        head_ += c;
        continue;
      }
      if (head_.rfind("data:", 0) != 0 || head_.size() < 12 || head_.compare(head_.size() - 7, 7, ";base64") != 0) {
        bad_ = true;
        return false;
      }
      in_body_ = true;
      continue;
    }
    int v;
    if (c >= 'A' && c <= 'Z') v = c - 'A';
    else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
    else if (c >= '0' && c <= '9') v = c - '0' + 52;
    else if (c == '+' || c == '-') v = 62;
    else if (c == '/' || c == '_') v = 63;
    else if (c == '=') {
      done_ = true;
      continue;
    } else if (c == ' ' || c == '\n' || c == '\r' || c == '\t') continue;
    else {
      bad_ = true;
      return false;
    }
    acc_ = acc_ << 6 | static_cast<uint32_t>(v);
    bits_ += 6;
    if (bits_ >= 8) {
      bits_ -= 8;
      run_[in_run_++] = static_cast<char>(acc_ >> bits_ & 0xFF);
      if (in_run_ == sizeof(run_)) {
        out.append(run_, in_run_);
        in_run_ = 0;
      }
    }
  }
  return true;
}

bool DataUriReader::finish(Chunks &out) {
  out.append(run_, in_run_);
  in_run_ = 0;
  return in_body_ && !bad_ && out.size > 0;
}

bool data_uri_bytes(const std::string &uri, Chunks &out) {
  out = Chunks{};
  DataUriReader r;
  return r.feed(uri.data(), uri.size(), out) && r.finish(out);
}

}  // namespace appdisplay
