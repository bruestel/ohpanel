#pragma once

#include <algorithm>
#include <cstdint>
#include <string>
#include <vector>

namespace appdisplay {

/* What is playing as a picture (the media page's cover, item "art"), ready
   to draw: the display cannot take a picture at runtime, so the panel draws
   it as filled rectangles -- a few thousand for a photo, from the middle
   outwards. Made from the picture scaled down to `size` x `size` pixels,
   each drawn `scale` px large, inside a box with rounded corners. */
struct Cover {
  struct Rect {
    uint16_t x, y, w, h;   // display pixels, from the box's top left corner
    uint16_t colour;       // RGB565
  };
  int side = 0;          // the box: side x side display pixels (a cover; a picture: its longer side)
  int w = 0, h = 0;      // the box: w x h display pixels
  std::vector<Rect> rects;
  /* Instead of them (board::HAS_PICTURES): kStrip rows each, w pixels wide, RGB565 and behind it the alpha of them all. In
     parts, for after some days no block of a photo's 450 KB is left in one piece. */
  static constexpr int kStrip = 32;
  std::vector<std::vector<uint8_t>> strips;
  bool empty() const { return rects.empty() && strips.empty(); }
};

/* How a cover appears (display.cover_reveal): dissolving in, in a random
   order; from the middle outwards; blurred first (8 x 8, then 4 x 4 pixels
   averaged) and then sharp; wiped on from the top. */
enum class Reveal { Dissolve, Center, Sharpen, Wipe };
Reveal reveal_of(const std::string &name);   // unknown or empty: Dissolve

/* The rectangles of a picture of `size` x `size` RGB pixels (3 bytes each,
   row by row): each pixel `scale` px large, colours in 5 bits per channel
   (neighbours alike become one rectangle), corners rounded with `radius`
   display px (what lies outside is left out: the box's picture shows
   there). In the order `reveal` draws them. None (an empty Cover) when the
   memory left cannot hold them: on the panel the picture is refused. */
Cover cover_rects(const uint8_t *rgb, int size, int scale, int radius, Reveal reveal = Reveal::Center);
/* The same for a picture of w x h pixels (the image page's: as wide and high as it is, Engine::draw_image). */
Cover picture_rects(const uint8_t *rgb, int w, int h, int scale, int radius, Reveal reveal = Reveal::Center);

/* The picture as pixels, for a display that shows them: RGB strips (w x h in all, kStrip rows each) made Cover's where
   they lie, the corners rounded and smooth. */
Cover picture_pixels(std::vector<std::vector<uint8_t>> rgb, int w, int h, int radius);

/* A cover's address in an item: an http(s) address, a path on the openHAB
   server ("/...") or the picture itself ("data:image/...;base64,..."). */
bool cover_source(const std::string &text);

/* Bytes kept in parts of 16 KB: a picture of some hundred KB without a block that large in one piece (the PSRAM,
   2 MB, may have none although enough is free). */
struct Chunks {
  static constexpr size_t kPart = 16 * 1024;
  std::vector<std::string> parts;   // each full but the last
  size_t size = 0;
  void append(const char *data, size_t n);
  /* Up to n bytes from `at` into `out`; how many there were. */
  size_t read(size_t at, uint8_t *out, size_t n) const;
};

/* How large a decoder has to leave a picture: a square of `size` cut from it, or all of it fitted into w x h. */
struct Least {
  int w, h;
  bool square;
  Least(int size) : w(size), h(size), square(true) {}   // NOLINT: a size is one
  Least(int fit_w, int fit_h) : w(fit_w), h(fit_h), square(false) {}
  bool enough(int pw, int ph) const { return square ? pw >= w && ph >= h : pw >= w || ph >= h; }
};

/* A picture's bytes, read front to back: from memory, or as they download (CoverLoad.cpp). `at` never goes back --
   the bytes before it may be gone: none come for such a read --; fewer than `n` only at the end. `out` null: the bytes skipped. */
class ByteSource {
 public:
  virtual ~ByteSource() = default;
  virtual size_t read(size_t at, uint8_t *out, size_t n) = 0;
};

/* Chunks as a ByteSource. */
class ChunkSource : public ByteSource {
 public:
  explicit ChunkSource(const Chunks &c) : c_(c) {}
  size_t read(size_t at, uint8_t *out, size_t n) override {
    if (out)
      return c_.read(at, out, n);
    return at >= c_.size ? 0 : std::min(n, c_.size - at);
  }

 private:
  const Chunks &c_;
};

/* The bytes of a "data:...;base64,..." address; false for anything else. */
bool data_uri_bytes(const std::string &uri, Chunks &out);

/* The same as it comes, in parts (openHAB's REST answer for an Image item's state is such a text): feed() each
   part, finish() at the end; false once it is not such a text. The text itself is never held. */
class DataUriReader {
 public:
  bool feed(const char *data, size_t n, Chunks &out);
  bool finish(Chunks &out);   // the last bytes; false if there were none
 private:
  std::string head_;          // "data:image/jpeg;base64"
  bool in_body_ = false, bad_ = false, done_ = false;
  uint32_t acc_ = 0;
  int bits_ = 0;
  char run_[256];             // decoded bytes handed on in runs
  size_t in_run_ = 0;
};

/* What a picture is, from its first bytes: "" a JPEG, else a word for what it is ("a PNG", "a GIF", ...). */
std::string not_jpeg(const uint8_t *head, size_t n);

}  // namespace appdisplay
