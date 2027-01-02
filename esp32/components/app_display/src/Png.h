/*
   A PNG cover decoded as it is read (CoverLoad.cpp): the chunks walked in the
   bytes, the image data inflated piece by piece, each row unfiltered and added
   to a grid `step` x `step` pixels a cell -- the picture is never whole in
   memory, a 600 x 600 Sonos station logo takes a few KB. Grey, RGB, palette (1
   to 8 bits), with alpha or a transparent colour, 8 or 16 bits; not interlaced.
   Transparent parts lie on `under`, the art box's colour.
*/

#pragma once

#include "appdisplay/Cover.h"

#include <cstdint>
#include <cstdlib>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace appdisplay {

/* A streaming zlib inflater: the ESP32's ROM (tinfl) on the device, zlib in the
   host tests. */
class Inflate {
 public:
  virtual ~Inflate() = default;
  /* `in` fed on; what comes out handed to `out` (false from it stops). 1: the
     stream is complete, 0: more input wanted, -1: broken. */
  virtual int feed(const uint8_t *in, size_t n, const std::function<bool(const uint8_t *, size_t)> &out) = 0;
  static std::unique_ptr<Inflate> make();   // null without memory
};

struct PngPicture {
  int w = 0, h = 0;              // the grid: the picture's size / step, rounded up
  struct Free {
    void operator()(uint8_t *p) const { std::free(p); }
  };
  /* Set: the grid's size, then its rows from the top go there (false: no memory), and `pixels` is only the row being made. */
  std::function<bool(int, int)> begin;
  std::function<void(int, const uint8_t *)> row;
  std::unique_ptr<uint8_t[], Free> pixels;   // w x h RGB, each cell's average; no vector: without memory it aborts
};

/* The PNG in `in` decoded onto a grid of cells `step` x `step` pixels, the
   largest step that leaves it `least` cells, or a larger one where the grid would take more than `room` bytes
   or no block of its size is free; "" when it was, else why not. */
std::string decode_png(ByteSource &in, Least least, const uint8_t under[3], PngPicture &out, size_t room = SIZE_MAX);
inline std::string decode_png(const Chunks &bytes, Least least, const uint8_t under[3], PngPicture &out,
                              size_t room = SIZE_MAX) {
  ChunkSource in(bytes);
  return decode_png(in, least, under, out, room);
}

}  // namespace appdisplay
