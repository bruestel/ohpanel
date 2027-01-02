#include "appdisplay/S3Assets.h"

#ifdef OHPANEL_HOST
#include <zlib.h>
#else
#include <miniz.h>
#endif

#include <algorithm>
#include <cstdlib>
#include <cstring>

namespace appdisplay::s3 {

namespace {

uint16_t u16(const uint8_t *p) { return static_cast<uint16_t>(p[0] | (p[1] << 8)); }
uint32_t u32(const uint8_t *p) {
  return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
         (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

}  // namespace

bool Package::inflate(const uint8_t *src, size_t src_size, size_t raw_size, std::vector<uint8_t> &out) {
  out.resize(raw_size);
#ifdef OHPANEL_HOST
  uLongf got = static_cast<uLongf>(raw_size);
  return uncompress(out.data(), &got, src, static_cast<uLong>(src_size)) == Z_OK && got == raw_size;
#else
  // *pOut_buf_size is the available output capacity on entry and the bytes
  // written on return; 0 here made every font and picture fail to inflate.
  size_t in_len = src_size, got = raw_size;
  auto *inflator = static_cast<tinfl_decompressor *>(std::malloc(sizeof(tinfl_decompressor)));
  if (!inflator)
    return false;
  tinfl_init(inflator);
  const tinfl_status st =
      tinfl_decompress(inflator, src, &in_len, out.data(), out.data(), &got,
                       TINFL_FLAG_PARSE_ZLIB_HEADER | TINFL_FLAG_USING_NON_WRAPPING_OUTPUT_BUF);
  std::free(inflator);
  return st == TINFL_STATUS_DONE && got == raw_size;
#endif
}

bool Font::read(uint32_t offset, uint32_t size, uint8_t *out) {
  constexpr size_t kBlocks = 24;   // of 8 KB; the glyph table of the largest icon font alone has nine
  if (!packed || offset > raw_size || size > raw_size - offset)
    return false;
  const uint32_t block_size = u32(packed), count = u32(packed + 4);
  while (size) {
    const uint32_t index = offset / block_size, within = offset % block_size;
    if (index >= count)
      return false;
    auto it = blocks.find(index);
    if (it == blocks.end()) {
      if (blocks.size() >= kBlocks)
        blocks.erase(std::min_element(blocks.begin(), blocks.end(),
                                      [](const auto &a, const auto &b) { return a.second.used < b.second.used; }));
      const uint32_t from = u32(packed + 8 + 4 * index), to = u32(packed + 12 + 4 * index);
      Block block;
      if (!Package::inflate(packed + from, to - from, std::min(block_size, raw_size - index * block_size), block.bytes))
        return false;
      it = blocks.emplace(index, std::move(block)).first;
    }
    it->second.used = ++uses;
    const uint32_t n = std::min(size, block_size - within);
    std::memcpy(out, it->second.bytes.data() + within, n);
    out += n;
    offset += n;
    size -= n;
  }
  return true;
}

namespace {

// Binary-search the sorted glyph table of a font. Returns false when absent or
// the entry lies outside the font data.
bool find_glyph_entry(Font &font, uint16_t code, uint8_t &width, uint8_t &left, uint8_t &right,
                      uint32_t &start, uint16_t &len) {
  uint32_t lo = 0, hi = font.glyph_count;
  while (lo < hi) {
    const uint32_t mid = lo + (hi - lo) / 2;
    uint8_t at[10];
    if (!font.read(font.table_offset + 10u * mid, sizeof(at), at))
      return false;
    const uint16_t c = u16(at);
    if (c == code) {
      width = at[2];
      left = at[3];
      right = at[4];
      const uint32_t off = static_cast<uint32_t>(at[5]) | (static_cast<uint32_t>(at[6]) << 8) |
                           (static_cast<uint32_t>(at[7]) << 16);
      len = u16(at + 8);
      const uint64_t s = static_cast<uint64_t>(font.table_offset) + off;
      if (s + len > font.raw_size || len == 0)
        return false;
      start = static_cast<uint32_t>(s);
      return true;
    }
    if (c < code)
      lo = mid + 1;
    else
      hi = mid;
  }
  return false;
}

}  // namespace

bool Font::has_glyph(uint16_t code) {
  uint8_t width = 0, left = 0, right = 0;
  uint32_t start = 0;
  uint16_t len = 0;
  return find_glyph_entry(*this, code, width, left, right, start, len);
}

const Glyph *Font::ensure_glyph(uint16_t code) {
  auto it = glyphs.find(code);
  if (it != glyphs.end())
    return &it->second;

  uint8_t width = 0, left = 0, right = 0;
  uint32_t start = 0;
  uint16_t len = 0;
  if (!find_glyph_entry(*this, code, width, left, right, start, len))
    return nullptr;

  Glyph g;
  g.width = width;
  g.left = left;
  g.right = right;
  std::vector<uint8_t> glyph(len);
  if (!read(start, len, glyph.data()))
    return nullptr;
  const bool alpha = glyph[0] == 3;
  const int bw = g.left + g.width + g.right;
  const size_t need = static_cast<size_t>(bw) * height;
  g.pixels.reserve(need);
  for (size_t k = 1; k < len; k++) {
    const uint8_t b = glyph[k];
    const uint8_t kind = b >> 5;
    const uint8_t n = b & 31;
    const auto add = [&](uint8_t v, int reps) {
      for (int r = 0; r < reps && g.pixels.size() < need; r++)
        g.pixels.push_back(v);
    };
    if (kind == 0)
      add(0, n);
    else if (kind == 1)
      add(7, n);
    else if (kind == 2 || kind == 3) {
      add(0, n);
      add(7, kind - 1);
    } else if (alpha && (kind == 4 || kind == 5)) {
      add(0, (b >> 3) & 7);
      add(b & 7, 1);
    } else if (alpha) {
      add((b >> 3) & 7, 1);
      add(b & 7, 1);
    } else if (kind == 4 || kind == 5) {
      add(0, n);
      add(7, kind - 1);
    } else {
      add(0, (b >> 3) & 7);
      add(7, b & 7);
    }
  }
  g.pixels.resize(need, 0);

  // Keep the cache bounded: a full icon font has thousands of glyphs, and the
  // cache is per font (several fonts stay resident at once).
  constexpr size_t kGlyphCacheBytes = 64 * 1024;
  if (!glyphs.empty() && cache_bytes + g.pixels.size() > kGlyphCacheBytes) {
    glyphs.clear();
    cache_bytes = 0;
  }
  cache_bytes += g.pixels.size();
  auto [ins, ok] = glyphs.emplace(code, std::move(g));
  (void)ok;
  return &ins->second;
}

bool Package::open(const uint8_t *data, size_t size) {
  if (!data || size < 32 || std::memcmp(data, "OHS3A3\0\0", 8) != 0)
    return false;
  data_ = data;
  size_ = size;
  n_fonts_ = u32(data + 16);
  n_records_ = u32(data + 20);
  n_ids_ = u32(data + 24);
  n_moving_ = u32(data + 28);
  const uint64_t need = 32ull + 16ull * n_fonts_ + 20ull * n_records_ + 8ull * n_ids_ + 16ull * n_moving_;
  return need <= size;
}

bool Package::font(int id, Font &out) {
  if (!data_)
    return false;
  for (uint32_t i = 0; i < n_fonts_; i++) {
    const uint8_t *e = data_ + 32 + 16ull * i;
    if (static_cast<int>(u16(e)) != id)
      continue;
    const uint32_t raw = u32(e + 4), comp = u32(e + 8), off = u32(e + 12);
    if (static_cast<uint64_t>(off) + comp > size_ || comp < 12 || u32(data_ + off) == 0 ||
        8 + 4 * (static_cast<uint64_t>(u32(data_ + off + 4)) + 1) > comp)
      return false;
    out = Font{};
    out.packed = data_ + off;
    out.raw_size = raw;
    uint8_t head[44];
    if (!out.read(0, sizeof(head), head) || head[0] != 0x04 || head[1] != 0xFF || head[2] != 0x00 || head[3] != 0x0A)
      return false;
    out.height = head[7];
    out.glyph_count = u32(&head[0x0C]);
    out.table_offset = 44u + head[0x11];
    return out.height > 0 && out.table_offset + 10ull * out.glyph_count <= raw;
  }
  return false;
}

bool Package::picture_bytes(int id, int &w, int &h, bool &alpha, std::vector<uint8_t> &bytes) {
  if (!data_)
    return false;
  uint32_t record = UINT32_MAX;
  const uint8_t *map = data_ + 32 + 16ull * n_fonts_ + 20ull * n_records_;
  for (uint32_t i = 0; i < n_ids_; i++) {
    if (u32(map + 8ull * i) == static_cast<uint32_t>(id)) {
      record = u32(map + 8ull * i + 4);
      break;
    }
  }
  if (record == UINT32_MAX || record >= n_records_)
    return false;
  const uint8_t *e = data_ + 32 + 16ull * n_fonts_ + 20ull * record;
  w = u16(e);
  h = u16(e + 2);
  alpha = (u16(e + 4) & 1) != 0;
  const uint32_t raw = u32(e + 8), comp = u32(e + 12), off = u32(e + 16);
  if (static_cast<uint64_t>(off) + comp > size_)
    return false;
  if (!inflate(data_ + off, comp, raw, bytes))
    return false;
  return bytes.size() >= static_cast<size_t>(w) * h * (alpha ? 3 : 2);
}

bool Package::has_animation(int id) const {
  size_t raw = 0, packed = 0;
  return animation_at(id, raw, packed) != nullptr;
}

const uint8_t *Package::animation_at(int id, size_t &raw, size_t &packed) const {
  if (!data_)
    return nullptr;
  const uint8_t *e = data_ + 32 + 16ull * n_fonts_ + 20ull * n_records_ + 8ull * n_ids_;
  for (uint32_t i = 0; i < n_moving_; i++, e += 16) {
    if (static_cast<int>(u32(e)) != id)
      continue;
    raw = u32(e + 4);
    packed = u32(e + 8);
    return static_cast<uint64_t>(u32(e + 12)) + packed <= size_ ? data_ + u32(e + 12) : nullptr;
  }
  return nullptr;
}

bool Package::animation(int id, std::vector<uint8_t> &out) const {
  size_t raw = 0, packed = 0;
  const uint8_t *const from = animation_at(id, raw, packed);
  return from && inflate(from, packed, raw, out);
}

bool Package::picture(int id, Picture &out) {
  int w = 0, h = 0;
  bool alpha = false;
  std::vector<uint8_t> bytes;
  if (!picture_bytes(id, w, h, alpha, bytes))
    return false;
  const size_t n = static_cast<size_t>(w) * h;
  out = Picture{};
  out.w = w;
  out.h = h;
  out.alpha = alpha;
  out.rgb.resize(n);
  std::memcpy(out.rgb.data(), bytes.data(), n * 2);
  if (out.alpha) {
    out.a.resize(n);
    std::memcpy(out.a.data(), bytes.data() + n * 2, n);
  }
  return true;
}

// Load the S3 asset package linked as a binary object.
extern "C" {
extern const uint8_t s3_assets_bin_start[] asm("_binary_s3_assets_bin_start");
extern const uint8_t s3_assets_bin_end[] asm("_binary_s3_assets_bin_end");
}

bool Package::load() {
  const uint8_t *data = s3_assets_bin_start;
  size_t size = static_cast<size_t>(s3_assets_bin_end - s3_assets_bin_start);
  return open(data, size);
}

}  // namespace appdisplay::s3
