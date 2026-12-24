/*
   Host test for the S3 asset package (components/app_display_s3/src/s3_assets.bin):
   the header, the .zi fonts and the compressed RGB565 pictures. Every picture
   id the S3 layout refers to must decode, as must every font it names.
*/

#include "appdisplay/S3Assets.h"

#include <cJSON.h>

#include <cstdio>
#include <fstream>
#include <set>
#include <sstream>
#include <string>
#include <vector>

extern "C" {
extern const uint8_t _binary_s3_assets_bin_start[] = {0};
extern const uint8_t _binary_s3_assets_bin_end[] = {0};
}

namespace {
int g_failures = 0;
#define CHECK(cond)                                                                   \
  do {                                                                                \
    if (!(cond)) {                                                                    \
      std::fprintf(stderr, "%s:%d: CHECK failed: %s\n", __FILE__, __LINE__, #cond); \
      g_failures++;                                                                   \
    }                                                                                 \
  } while (0)

std::vector<uint8_t> read_bytes(const char *path) {
  std::ifstream in(path, std::ios::binary);
  return std::vector<uint8_t>((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
}

std::string read_text(const char *path) {
  std::ifstream in(path, std::ios::binary);
  std::ostringstream out;
  out << in.rdbuf();
  return out.str();
}

void collect_pictures(const cJSON *node, std::set<int> &ids) {
  if (!node)
    return;
  if (node->type == cJSON_Object) {
    for (const cJSON *item = node->child; item; item = item->next) {
      if ((std::string(item->string ? item->string : "") == "pic" ||
           std::string(item->string ? item->string : "") == "pic2") &&
          cJSON_IsNumber(item))
        ids.insert(item->valueint);
      else
        collect_pictures(item, ids);
    }
  } else if (node->type == cJSON_Array) {
    for (const cJSON *item = node->child; item; item = item->next)
      collect_pictures(item, ids);
  }
}

}  // namespace

int main(int argc, char **argv) {
  const char *bin = argc > 1 ? argv[1] : "components/app_display_s3/src/s3_assets.bin";
  const char *layout = argc > 2 ? argv[2] : "www/layout-s3-4848s040.json";

  const std::vector<uint8_t> data = read_bytes(bin);
  CHECK(!data.empty());
  appdisplay::s3::Package package;
  CHECK(package.open(data.data(), data.size()));

  // Every font the design was built with decodes to glyphs with the layout's height.
  const std::string layout_json = read_text(layout);
  cJSON *doc = cJSON_Parse(layout_json.c_str());
  CHECK(doc != nullptr);
  if (!doc)
    return 1;

  const cJSON *fonts = cJSON_GetObjectItem(doc, "fonts");
  CHECK(cJSON_IsArray(fonts));
  const int font_count = cJSON_GetArraySize(fonts);
  CHECK(font_count == 15);
  for (int i = 0; i < font_count; i++) {
    const cJSON *entry = cJSON_GetArrayItem(fonts, i);
    const cJSON *height = cJSON_GetObjectItem(entry, "height");
    std::vector<uint8_t> raw;
    CHECK(package.font_data(i, raw));
    appdisplay::s3::Font font;
    CHECK(package.parse_font(std::move(raw), font));
    CHECK(font.height == cJSON_GetNumberValue(height));
    CHECK(font.glyph_count > 0);
    // The design's text fonts carry the whole of ASCII; the icon and the symbol
    // fonts do not ('A' is not one of their glyphs).
    const bool ascii = i <= 8 || i == 10;
    if (ascii) {
      CHECK(font.has_glyph(' '));
      CHECK(font.has_glyph('A'));
    }
    if (const appdisplay::s3::Glyph *g = font.ensure_glyph('A')) {
      CHECK(g->width > 0);
      CHECK(g->pixels.size() == static_cast<size_t>(g->left + g->width + g->right) * font.height);
    }
  }

  // A font the package does not have is refused rather than guessed.
  {
    std::vector<uint8_t> raw;
    CHECK(!package.font_data(99, raw));
  }

  // Every picture id the layout names resolves (65535 is Nextion's "no picture");
  // the shared record is decoded once per id but a wrong offset would fail the
  // zlib stream.
  std::set<int> ids;
  collect_pictures(doc, ids);
  ids.erase(65535);
  CHECK(ids.size() > 40);
  for (int id : ids) {
    appdisplay::s3::Picture picture;
    CHECK(package.picture(id, picture));
    if (picture.w > 0 && picture.h > 0) {
      CHECK(picture.rgb.size() == static_cast<size_t>(picture.w) * picture.h);
      CHECK(!picture.alpha || picture.a.size() == picture.rgb.size());
    }
  }
  std::printf("s3 assets: %zu font(s), %zu picture id(s) decoded\n", static_cast<size_t>(font_count), ids.size());

  // The full-screen background is the largest record (480x480), and an unknown
  // picture id is refused.
  appdisplay::s3::Picture background;
  CHECK(package.picture(48, background));
  CHECK(background.w == 480 && background.h == 480);
  CHECK(background.rgb.size() == 480u * 480u);
  {
    appdisplay::s3::Picture missing;
    CHECK(!package.picture(999999, missing));
  }
  cJSON_Delete(doc);

  if (g_failures) {
    std::fprintf(stderr, "s3 assets: %d check(s) failed\n", g_failures);
    return 1;
  }
  std::printf("s3 assets: all checks passed\n");
  return 0;
}
