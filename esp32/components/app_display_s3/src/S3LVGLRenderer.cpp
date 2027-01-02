#include "appdisplay/S3LVGLRenderer.h"
#include "appdisplay/S3Weather.h"
#include "appdisplay/Icons.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <utility>

namespace appdisplay::s3 {
namespace {

lv_color_t to_lv_color(uint16_t rgb565) {
  const uint8_t r = static_cast<uint8_t>(((rgb565 >> 11) & 0x1F) * 255 / 31);
  const uint8_t g = static_cast<uint8_t>(((rgb565 >> 5) & 0x3F) * 255 / 63);
  const uint8_t b = static_cast<uint8_t>((rgb565 & 0x1F) * 255 / 31);
  return lv_color_make(r, g, b);
}

constexpr size_t kKeepBytes = 1536 * 1024;   // of pictures, for all pages
constexpr uint32_t kFadeMs = 300;            // a photo appears

void style_box(lv_obj_t *obj, uint16_t color, bool visible) {
  lv_obj_remove_style_all(obj);
  lv_obj_set_style_bg_color(obj, to_lv_color(color), 0);
  lv_obj_set_style_bg_opa(obj, visible ? LV_OPA_COVER : LV_OPA_TRANSP, 0);
  lv_obj_set_style_border_width(obj, 0, 0);
  lv_obj_set_style_pad_all(obj, 0, 0);
  lv_obj_set_style_radius(obj, 0, 0);
}

}  // namespace

S3LVGLRenderer::S3LVGLRenderer(S3Renderer &model, lv_obj_t *screen)
    : model_(model), screen_(screen) {}
S3LVGLRenderer::S3LVGLRenderer(S3Renderer &model, lv_obj_t *screen, const S3LVGLRenderer &seen)
    : model_(model), screen_(screen), shared_(seen.shared_), unseen_(true) {}

// Pictures stay for the next pages (the background is on nearly all), those not used for longest go first, but none
// that a page shows.
void S3LVGLRenderer::trim_images(size_t keep) {
  size_t bytes = 0;
  for (const auto &[key, image] : images_)
    bytes += image->data.size();
  while (bytes > keep) {
    auto oldest = images_.end();
    for (auto it = images_.begin(); it != images_.end(); ++it)
      if (it->second.use_count() == 1 && (oldest == images_.end() || it->second->page < oldest->second->page))
        oldest = it;
    if (oldest == images_.end())
      break;
    bytes -= oldest->second->data.size();
    images_.erase(oldest);
  }
  ++page_count_;
}

void S3LVGLRenderer::picture_waits(int16_t x, int16_t y, uint16_t colour, bool on) {
  constexpr int16_t kSide = 48;
  std::erase_if(immediate_ops_, [](const ImmediateOp &op) {
    if (op.kind != ImmediateOp::Kind::Wait)
      return false;
    for (lv_obj_t *object : op.objects)
      lv_obj_delete(object);
    return true;
  });
  if (!on)
    return;
  ImmediateOp op;
  op.kind = ImmediateOp::Kind::Wait;
  op.x = x - kSide / 2; op.y = y - kSide / 2; op.w = op.h = kSide;
  op.colour = colour;
  add_immediate(std::move(op));
}

void S3LVGLRenderer::turn(int64_t now_ms) {
  for (const ImmediateOp &op : immediate_ops_)
    if (op.kind == ImmediateOp::Kind::Wait)
      for (lv_obj_t *object : op.objects)
        lv_arc_set_rotation(object, static_cast<int32_t>(now_ms % 1200 * 360 / 1200));
}

void S3LVGLRenderer::drop_photos() {
  for (ImmediateOp &op : immediate_ops_) {
    if (op.kind != ImmediateOp::Kind::Cover)
      continue;
    for (lv_obj_t *object : op.objects)
      lv_obj_delete(object);
    std::erase(used_, op.held);
    images_.erase(op.text);
  }
  std::erase_if(immediate_ops_, [](const ImmediateOp &op) { return op.kind == ImmediateOp::Kind::Cover; });
}

void S3LVGLRenderer::clear_scene() {
  // what is on the screen stays until sync() has the next page: LVGL may draw before, while a page still glides
  rendered_page_.clear();
  object_groups_.clear();
  rendered_objects_.clear();
  immediate_ops_.clear();
  rendered_revision_ = UINT32_MAX;
}

S3LVGLRenderer::FontView *S3LVGLRenderer::font(int id) {
  auto it = fonts_.find(id);
  if (it != fonts_.end())
    return it->second.get();

  Font *source = model_.font_asset(id);
  if (!source || source->height <= 0)
    return nullptr;

  auto view = std::make_unique<FontView>();
  view->source = source;
  view->font.get_glyph_dsc = get_glyph_dsc;
  view->font.get_glyph_bitmap = get_glyph_bitmap;
  view->font.line_height = source->height;
  view->font.base_line = 0;
  view->font.kerning = LV_FONT_KERNING_NONE;
  view->font.user_data = view.get();
  FontView *result = view.get();
  fonts_.emplace(id, std::move(view));
  return result;
}

bool S3LVGLRenderer::get_glyph_dsc(const lv_font_t *font, lv_font_glyph_dsc_t *dsc,
                                    uint32_t letter, uint32_t letter_next) {
  (void)letter_next;
  auto *view = static_cast<FontView *>(font->user_data);
  if (!view || !view->source || letter > UINT16_MAX)
    return false;

  uint16_t code = static_cast<uint16_t>(letter);
  const Glyph *glyph = view->source->ensure_glyph(code);
  if (!glyph && code != '?') {
    code = '?';
    glyph = view->source->ensure_glyph(code);
  }
  if (!glyph)
    return false;

  *dsc = {};
  dsc->resolved_font = font;
  dsc->adv_w = glyph->width;
  dsc->box_w = static_cast<uint16_t>(glyph->left + glyph->width + glyph->right);
  dsc->box_h = static_cast<uint16_t>(view->source->height);
  dsc->ofs_x = -static_cast<int16_t>(glyph->left);
  dsc->ofs_y = 0;
  dsc->format = LV_FONT_GLYPH_FORMAT_A8;
  dsc->is_placeholder = false;
  dsc->gid.index = code;
  return true;
}

const void *S3LVGLRenderer::get_glyph_bitmap(lv_font_glyph_dsc_t *dsc,
                                              lv_draw_buf_t *draw_buf) {
  if (!draw_buf || !draw_buf->data)
    return nullptr;
  if (!dsc->resolved_font)
    return nullptr;
  auto *view = static_cast<FontView *>(dsc->resolved_font->user_data);
  if (!view || !view->source)
    return nullptr;
  const Glyph *glyph = view->source->ensure_glyph(static_cast<uint16_t>(dsc->gid.index));
  if (!glyph)
    return nullptr;

  const size_t width = static_cast<size_t>(dsc->box_w);
  const size_t height = static_cast<size_t>(dsc->box_h);
  const size_t stride = draw_buf->header.stride;
  const size_t bitmap_size = width * height;
  const size_t draw_buf_size = stride * height;
  if (stride < width || draw_buf->header.h < height ||
      draw_buf->data_size < draw_buf_size || glyph->pixels.size() < bitmap_size)
    return nullptr;

  std::fill(draw_buf->data, draw_buf->data + draw_buf_size, 0);
  for (size_t y = 0; y < height; ++y) {
    uint8_t *row = draw_buf->data + y * stride;
    const uint8_t *source = glyph->pixels.data() + y * width;
    std::transform(source, source + width, row,
                   [](uint8_t alpha) { return static_cast<uint8_t>(alpha * 255 / 7); });
  }
  // LVGL's software renderer casts this callback result back to lv_draw_buf_t*.
  return draw_buf;
}

S3LVGLRenderer::Image *S3LVGLRenderer::use(const std::string &key) {
  const auto it = images_.find(key);
  if (it == images_.end())
    return nullptr;
  it->second->page = page_count_;
  if (std::find(used_.begin(), used_.end(), it->second) == used_.end())
    used_.push_back(it->second);
  return it->second.get();
}

S3LVGLRenderer::Image *S3LVGLRenderer::store(const std::string &key, std::vector<uint8_t> data, int w, int h, bool alpha) {
  auto made = std::make_shared<Image>();
  made->data = std::move(data);
  made->descriptor.header.magic = LV_IMAGE_HEADER_MAGIC;
  made->descriptor.header.cf = alpha ? LV_COLOR_FORMAT_RGB565A8 : LV_COLOR_FORMAT_RGB565;
  made->descriptor.header.w = static_cast<uint16_t>(w);
  made->descriptor.header.h = static_cast<uint16_t>(h);
  made->descriptor.header.stride = static_cast<uint16_t>(w * sizeof(uint16_t));
  made->descriptor.data_size = static_cast<uint32_t>(made->data.size());
  made->descriptor.data = made->data.data();
  images_[key] = std::move(made);
  return use(key);
}

// A picture, or the piece of it from (src_x, src_y).
S3LVGLRenderer::Image *S3LVGLRenderer::image(int id, int src_x, int src_y,
                                             int width, int height) {
  if (id < 0)
    return nullptr;
  id = model_.shown_picture(id);
  const std::string whole_key = std::to_string(id);
  Image *whole = use(whole_key);
  if (!whole) {
    int w = 0, h = 0;
    bool alpha = false;
    std::vector<uint8_t> data;
    if (!model_.picture_bytes(id, w, h, alpha, data))
      return nullptr;
    whole = store(whole_key, std::move(data), w, h, alpha);
  }

  const int full_w = whole->descriptor.header.w, full_h = whole->descriptor.header.h;
  src_x = std::max(0, src_x);
  src_y = std::max(0, src_y);
  if (src_x >= full_w || src_y >= full_h)
    return nullptr;
  width = width > 0 ? std::min(width, full_w - src_x) : full_w - src_x;
  height = height > 0 ? std::min(height, full_h - src_y) : full_h - src_y;
  if (width == full_w && height == full_h)
    return whole;

  const std::string key = whole_key + ":" + std::to_string(src_x) + ":" + std::to_string(src_y) + ":" +
                          std::to_string(width) + ":" + std::to_string(height);
  if (Image *const piece = use(key))
    return piece;
  const bool alpha = whole->descriptor.header.cf == LV_COLOR_FORMAT_RGB565A8;
  const size_t row = static_cast<size_t>(width) * 2, rgb_bytes = row * height;
  std::vector<uint8_t> data(rgb_bytes + (alpha ? static_cast<size_t>(width) * height : 0));
  for (int y = 0; y < height; ++y) {
    const size_t src = static_cast<size_t>(src_y + y) * full_w + src_x;
    std::memcpy(data.data() + y * row, whole->data.data() + src * 2, row);
    if (alpha)
      std::memcpy(data.data() + rgb_bytes + static_cast<size_t>(y) * width,
                  whole->data.data() + static_cast<size_t>(full_w) * full_h * 2 + src, width);
  }
  return store(key, std::move(data), width, height, alpha);
}

lv_obj_t *S3LVGLRenderer::create_label(lv_obj_t *parent, int16_t x, int16_t y,
                                        int16_t w, int16_t h, int font_id,
                                        uint16_t colour, int16_t xcen, int16_t ycen,
                                        const std::string &text, int background_mode,
                                        uint16_t background) {
  if (background_mode == 1) {
    lv_obj_t *box = lv_obj_create(parent);
    style_box(box, background, true);
    lv_obj_set_pos(box, x, y);
    lv_obj_set_size(box, w, h);
  }
  lv_obj_t *label = lv_label_create(parent);
  style_box(label, background, false);
  // a text too wide for its field in the next smaller font, if it fits then (as the NSPanel Pro's fitEm)
  if (font_id >= 1 && font_id <= 3 && !fits(font_id, text, w) && fits(font_id - 1, text, w))
    font_id--;
  FontView *font_view = font(font_id);
  if (font_view)
    lv_obj_set_style_text_font(label, &font_view->font, 0);
  lv_obj_set_style_text_color(label, to_lv_color(colour), 0);
  lv_obj_set_style_text_align(label, xcen == 1 ? LV_TEXT_ALIGN_CENTER :
                                     xcen == 2 ? LV_TEXT_ALIGN_RIGHT : LV_TEXT_ALIGN_LEFT, 0);
  lv_label_set_long_mode(label, LV_LABEL_LONG_DOT);
  lv_label_set_text(label, text.c_str());
  const int line_height = font_view ? static_cast<int>(font_view->font.line_height) : 0;
  const int vertical_offset = ycen == 1 ? std::max(0, (h - line_height) / 2) :
                              ycen == 2 ? std::max(0, h - line_height) : 0;
  lv_obj_set_pos(label, x, static_cast<lv_coord_t>(y + vertical_offset));
  lv_obj_set_size(label, w, h);
  return label;
}

bool S3LVGLRenderer::fits(int font_id, const std::string &text, int width) {
  const FontView *view = font(font_id);
  if (!view)
    return false;
  lv_point_t size;
  lv_text_get_size(&size, text.c_str(), &view->font, 0, 0, LV_COORD_MAX, LV_TEXT_FLAG_NONE);
  return size.x <= width;
}

// The page dots, one a sheet, the one shown larger (EntitiesPage.kt SheetDots).
// How many dots a text of them is, and which is lit (-1: none).
int S3LVGLRenderer::dots_in(const std::string &text, int &lit) {
  static const std::string on = icon_glyph("circle-medium");
  int n = 0;
  lit = -1;
  for (size_t at = 0; !on.empty() && at + on.size() <= text.size(); at += on.size(), n++)   // three bytes each
    if (text.compare(at, on.size(), on) == 0)
      lit = n;
  return n;
}

Dots S3LVGLRenderer::dots() const {
  const auto it = model_.visible_objects().find(model_.current_page() + "_dots");
  Dots d;
  if (it == model_.visible_objects().end() || !it->second.visible)
    return d;
  const LayoutObject &o = it->second;
  d.count = dots_in(o.txt, d.lit);
  if (d.lit < 0)
    d.count = 0;
  d.cx = o.x + o.w / 2;
  d.cy = o.y + o.h / 2;
  d.colour = o.pco;
  const std::string &page = model_.current_page();
  if (page == "buttons" || page == "covers" || page.starts_with("entities"))   // not weather: the title is the day's
    d.top = 42;   // the title and the cross; what is below begins at 43
  if (page == "covers")   // the whole group and its presets too
    for (const char *name : {"covers_all_hs", "covers_preset1_hs"})
      if (const auto at = model_.visible_objects().find(name); at != model_.visible_objects().end() && at->second.visible)
        d.top = std::max(d.top, at->second.y + at->second.h + 2);
  return d;
}

void S3LVGLRenderer::create_picture(lv_obj_t *parent, int16_t x, int16_t y,
                                     int16_t w, int16_t h, int pic_id,
                                     int src_x, int src_y) {
  Image *source = image(pic_id, src_x, src_y, w, h);
  if (!source)
    return;
  lv_obj_t *img = lv_image_create(parent);
  lv_image_set_src(img, &source->descriptor);
  lv_obj_set_pos(img, x, y);
  lv_obj_set_size(img, source->descriptor.header.w, source->descriptor.header.h);
}

void S3LVGLRenderer::create_picture(lv_obj_t *parent, const LayoutObject &obj, int pic_id) {
  if (obj.radius < 0) {
    create_picture(parent, obj.x, obj.y, obj.w, obj.h, pic_id);
    if (model_.has_animation(pic_id)) {
      if (lv_obj_t *img = lv_obj_get_child(parent, -1); img && unseen_) {
        const int w = lv_obj_get_style_width(img, 0), h = lv_obj_get_style_height(img, 0);
        std::vector<uint8_t> frame;
        bool missing = false;
        if (weather_still(pic_id, w, h, model_.current_page() != "weather", frame, missing,
                          [&](std::vector<uint8_t> &json) { return model_.animation(pic_id, json); }))
        {
          if (const Image *const still = store("still", std::move(frame), w, h, true))
            lv_image_set_src(img, &still->descriptor);
        } else if (missing) {
          lv_obj_add_flag(img, LV_OBJ_FLAG_HIDDEN);   // it comes in a moment; the still one looks another way: it would jump
        }
      } else if (img)
        weather_show(img, pic_id, lv_obj_get_style_width(img, 0), lv_obj_get_style_height(img, 0), model_.current_page() != "weather",
                     [&](std::vector<uint8_t> &json) { return model_.animation(pic_id, json); });
    }
    return;
  }
  const Image *colour = image(pic_id, 0, 0, 1, 1);
  if (!colour)
    return;
  uint16_t rgb = 0;
  std::memcpy(&rgb, colour->data.data(), 2);
  lv_obj_t *box = lv_obj_create(parent);
  style_box(box, rgb, true);
  const int w = obj.w - 2 * obj.inset, h = obj.h - 2 * obj.inset;
  lv_obj_set_style_radius(box, std::min<int>(obj.radius, std::min(w, h) / 2), 0);
  if (colour->descriptor.header.cf == LV_COLOR_FORMAT_RGB565A8)
    lv_obj_set_style_bg_opa(box, colour->data[2], 0);
  lv_obj_set_pos(box, obj.x + obj.inset, obj.y + obj.inset);
  lv_obj_set_size(box, w, h);
}

void S3LVGLRenderer::create_object(lv_obj_t *parent, const LayoutObject &obj) {
  if (!obj.visible || obj.w <= 0 || obj.h <= 0)
    return;

  switch (obj.type) {
    case ObjectType::ValueText:
    case ObjectType::ScrollText:
      if (obj.name == "dots")
        return;   // dots()
      if (obj.sta == 2 && obj.pic >= 0)   // on a picture (home's badges)
        create_picture(parent, obj.x, obj.y, obj.w, obj.h, obj.pic);
      create_label(parent, obj.x, obj.y, obj.w, obj.h, obj.f, obj.pco,
                   obj.xc, obj.yc, obj.txt, obj.sta, obj.bco);
      break;

    case ObjectType::Picture:
      create_picture(parent, obj, obj.pic);
      break;

    case ObjectType::Button: {
      const int picture_id = obj.val != 0 && obj.pic2 >= 0 ? obj.pic2 : obj.pic;
      if (obj.sta == 1 && picture_id < 0) {
        lv_obj_t *box = lv_obj_create(parent);
        style_box(box, obj.bco, true);
        lv_obj_set_pos(box, obj.x, obj.y);
        lv_obj_set_size(box, obj.w, obj.h);
      }
      create_picture(parent, obj, picture_id);
      if (!obj.txt.empty())
        create_label(parent, obj.x, obj.y, obj.w, obj.h, obj.f, obj.pco,
                     obj.xc, obj.yc, obj.txt);
      break;
    }

    case ObjectType::Slider: {   // as the Nextion draws it: the track, the part up to the handle, the handle across
      const auto box = [parent](int x, int y, int w, int h, uint16_t colour) {
        lv_obj_t *made = lv_obj_create(parent);
        style_box(made, colour, true);
        lv_obj_set_pos(made, x, y);
        lv_obj_set_size(made, w, h);
      };
      const bool upright = obj.h > obj.w;
      const int handle = upright ? obj.hig : obj.wid, way = std::max(0, (upright ? obj.h : obj.w) - handle);
      const int range = std::max(1, obj.maxval - obj.minval);
      const int at = way * (std::clamp(obj.val, obj.minval, std::max(obj.minval, obj.maxval)) - obj.minval) / range;
      const int start = upright ? obj.y + way - at : obj.x + at;   // the handle's
      if (obj.sta == 2) {   // on a picture, the filled part too (the colour temperature)
        create_picture(parent, obj.x, obj.y, obj.w, obj.h, obj.pic);
      } else {
        box(obj.x, obj.y, obj.w, obj.h, obj.bco);
        if (upright)
          box(obj.x, start, obj.w, obj.y + obj.h - start, obj.bco1 ? obj.bco1 : 30927);
        else
          box(obj.x, obj.y, start - obj.x, obj.h, obj.bco1 ? obj.bco1 : 30927);
      }
      if (upright)
        box(obj.x, start, obj.w, handle, obj.pco);
      else
        box(start, obj.y, handle, obj.h, obj.pco);
      break;
    }

    case ObjectType::Progress: {
      lv_obj_t *bar = lv_bar_create(parent);
      const uint16_t track_colour = obj.bco ? obj.bco : 52857;
      const uint16_t indicator_colour = obj.bco1 ? obj.bco1 : 30927;
      lv_obj_remove_style_all(bar);
      lv_obj_set_style_bg_color(bar, to_lv_color(track_colour), LV_PART_MAIN);
      lv_obj_set_style_bg_opa(bar, LV_OPA_COVER, LV_PART_MAIN);
      lv_obj_set_style_bg_color(bar, to_lv_color(indicator_colour), LV_PART_INDICATOR);
      lv_obj_set_style_bg_opa(bar, LV_OPA_COVER, LV_PART_INDICATOR);
      lv_obj_set_style_radius(bar, 0, LV_PART_MAIN);
      lv_obj_set_style_radius(bar, 0, LV_PART_INDICATOR);
      lv_bar_set_range(bar, 0, 100);
      lv_bar_set_value(bar, std::clamp<int>(obj.val, 0, 100), LV_ANIM_OFF);
      lv_obj_set_pos(bar, obj.x, obj.y);
      lv_obj_set_size(bar, obj.w, obj.h);
      break;
    }

    case ObjectType::Hotspot:
      break;
  }
}

LayoutBox S3LVGLRenderer::box_of(const ImmediateOp &op) {
  if (op.kind == ImmediateOp::Kind::Circle)
    return {op.x - op.radius, op.y - op.radius, op.radius * 2 + 1, op.radius * 2 + 1};
  return {op.x, op.y, op.w, op.h};
}

// Whether nothing of `old` is to be seen once `op` is drawn.
bool S3LVGLRenderer::replaces(const ImmediateOp &op, const ImmediateOp &old) {
  using Kind = ImmediateOp::Kind;
  if (op.kind == Kind::Raise || old.kind == Kind::Raise)
    return op.kind == old.kind && op.text == old.text;
  if (op.kind == Kind::Ring)   // open in the middle: over the texts there
    return old.kind == Kind::Ring;
  const LayoutBox a = box_of(op), b = box_of(old);
  if (op.kind == Kind::Circle)
    return old.kind == Kind::Circle && old.x == op.x && old.y == op.y && old.radius <= op.radius;
  // a text without a background of its own: the new one for the old one in the same place (the clock)
  if (op.kind == Kind::Text && op.sta != 0 && op.sta != 1)
    return old.kind == Kind::Text && a.x == b.x && a.y == b.y && a.w == b.w && a.h == b.h;
  return b.x >= a.x && b.y >= a.y && b.x + b.w <= a.x + a.w && b.y + b.h <= a.y + a.h;
}

// A piece of one of the page's own pictures, put back where it is (the colour wheel under its old ring): with nothing
// drawn over it any more, the page shows it already.
bool S3LVGLRenderer::shown_by_page(const ImmediateOp &op) const {
  if (op.kind != ImmediateOp::Kind::Picture)
    return false;
  const LayoutBox a = box_of(op);
  for (const ImmediateOp &other : immediate_ops_) {
    const LayoutBox b = box_of(other);
    if (b.x < a.x + a.w && a.x < b.x + b.w && b.y < a.y + a.h && a.y < b.y + b.h)
      return false;
  }
  for (const auto &[key, obj] : model_.visible_objects())
    if (obj.type == ObjectType::Picture && obj.visible && obj.pic == op.pic_id &&
        obj.x == op.x - op.src_x && obj.y == op.y - op.src_y)
      return true;
  return false;
}

/* The engine draws over what it drew before, as on a Nextion, where only pixels are left of it. Here each drawing is
   an object: those the new one hides are deleted, or a page that stays open (the clock, each minute) piles them up. */
void S3LVGLRenderer::add_immediate(ImmediateOp op) {
  for (auto it = immediate_ops_.begin(); it != immediate_ops_.end();) {
    if (!replaces(op, *it)) {
      ++it;
      continue;
    }
    const bool under = it->kind == ImmediateOp::Kind::Cover && op.kind == it->kind && op.fade;
    for (lv_obj_t *object : it->objects) {
      if (!under) {
        lv_obj_delete(object);
        continue;
      }
      // the new photo fades in over the old one, which stays so long, and its pixels with it
      lv_obj_add_event_cb(object, [](lv_event_t *e) { delete static_cast<std::shared_ptr<Image> *>(lv_event_get_user_data(e)); },
                          LV_EVENT_DELETE, new std::shared_ptr<Image>(it->held));
      lv_obj_delete_delayed(object, kFadeMs + 50);
    }
    if (it->kind == ImmediateOp::Kind::Cover)
      if (const auto image = images_.find(it->text); image != images_.end()) {
        std::erase(used_, image->second);
        images_.erase(image);
      }
    it = immediate_ops_.erase(it);
  }
  if (shown_by_page(op))
    return;
  immediate_ops_.push_back(std::move(op));
  // before the page itself is there sync() draws them, after it
  if (rendered_page_ == model_.current_page())
    create_immediate(immediate_ops_.back());
}

void S3LVGLRenderer::create_immediate(ImmediateOp &op) {
  const uint32_t before = lv_obj_get_child_count(screen_);
  switch (op.kind) {
    case ImmediateOp::Kind::Raise:
      if (const auto group = object_groups_.find(op.text); group != object_groups_.end())
        lv_obj_move_foreground(group->second);
      break;
    case ImmediateOp::Kind::Fill: {
      lv_obj_t *box = lv_obj_create(screen_);
      style_box(box, op.colour, true);
      lv_obj_set_pos(box, op.x, op.y);
      lv_obj_set_size(box, op.w, op.h);
      break;
    }
    case ImmediateOp::Kind::Circle: {
      lv_obj_t *circle = lv_obj_create(screen_);
      style_box(circle, op.colour, true);
      lv_obj_set_style_radius(circle, LV_RADIUS_CIRCLE, 0);
      lv_obj_set_pos(circle, op.x - op.radius, op.y - op.radius);
      lv_obj_set_size(circle, op.radius * 2 + 1, op.radius * 2 + 1);
      break;
    }
    case ImmediateOp::Kind::Picture:
      create_picture(screen_, op.x, op.y, op.w, op.h, op.pic_id, op.src_x, op.src_y);
      break;
    case ImmediateOp::Kind::Ring:
    case ImmediateOp::Kind::Cover:
      if (const Image *const picture = use(op.text)) {
        const auto show = [&](const lv_image_dsc_t &part, int y) {
          lv_obj_t *img = lv_image_create(screen_);
          lv_image_set_src(img, &part);
          lv_obj_set_pos(img, op.x, y);
          if (op.fade)
            lv_obj_fade_in(img, kFadeMs, 0);
        };
        if (picture->strips.empty())
          show(picture->descriptor, op.y);
        for (size_t i = 0; i < picture->strips.size(); i++)
          show(picture->strips[i], op.y + static_cast<int>(i) * Cover::kStrip);
        op.fade = false;
      }
      break;
    case ImmediateOp::Kind::Wait: {
      lv_obj_t *arc = lv_arc_create(screen_);
      lv_obj_remove_flag(arc, LV_OBJ_FLAG_CLICKABLE);
      lv_obj_set_pos(arc, op.x, op.y);
      lv_obj_set_size(arc, op.w, op.h);
      lv_arc_set_bg_angles(arc, 0, 360);
      lv_arc_set_angles(arc, 0, 80);
      lv_obj_remove_style(arc, nullptr, LV_PART_KNOB);
      for (const auto part : {LV_PART_MAIN, LV_PART_INDICATOR}) {
        lv_obj_set_style_arc_width(arc, 4, part);
        lv_obj_set_style_arc_color(arc, to_lv_color(op.colour), part);
        lv_obj_set_style_arc_opa(arc, part == LV_PART_MAIN ? LV_OPA_20 : LV_OPA_COVER, part);
      }
      lv_obj_fade_in(arc, 200, 250);   // not for a picture that is there at once
      break;
    }
    case ImmediateOp::Kind::Text:
      if (op.sta == 0)
        create_picture(screen_, op.x, op.y, op.w, op.h, op.bco, op.x, op.y);
      create_label(screen_, op.x, op.y, op.w, op.h, op.font,
                   static_cast<uint16_t>(op.pco), op.xcen, op.ycen, op.text,
                   op.sta, static_cast<uint16_t>(op.bco));
      break;
  }
  op.objects.clear();
  for (uint32_t i = before; i < lv_obj_get_child_count(screen_); ++i)
    op.objects.push_back(lv_obj_get_child(screen_, static_cast<int32_t>(i)));
}

void S3LVGLRenderer::replay_immediate() {
  for (ImmediateOp &op : immediate_ops_)
    create_immediate(op);
}

bool S3LVGLRenderer::same_object(const LayoutObject &left, const LayoutObject &right) {
  return left.name == right.name && left.component == right.component &&
         left.type == right.type && left.x == right.x && left.y == right.y &&
         left.w == right.w && left.h == right.h && left.pco == right.pco &&
         left.bco == right.bco && left.pic == right.pic && left.pic2 == right.pic2 &&
         left.sta == right.sta && left.xc == right.xc && left.yc == right.yc &&
         left.wid == right.wid && left.hig == right.hig && left.txt == right.txt &&
         left.val == right.val && left.minval == right.minval && left.maxval == right.maxval && left.f == right.f && left.bco1 == right.bco1 &&
         left.visible == right.visible;
}

std::shared_ptr<const uint16_t> S3LVGLRenderer::background() {
  const PageLayout *layout = model_.current_layout();
  if (!layout || !layout->background)
    return nullptr;
  const Image *picture = image(model_.background_picture(*layout), 0, 0, 480, 480);
  if (!picture || picture->descriptor.header.cf != LV_COLOR_FORMAT_RGB565 || picture->descriptor.header.w != 480 ||
      picture->descriptor.header.h != 480)
    return nullptr;
  for (const auto &[key, held] : images_)
    if (held.get() == picture)
      return {held, reinterpret_cast<const uint16_t *>(picture->descriptor.data)};
  return nullptr;
}

bool S3LVGLRenderer::sync() {
  if (!screen_ || rendered_revision_ == model_.revision())
    return false;

  const bool page_changed = rendered_page_ != model_.current_page();
  if (page_changed) {   // all of it is drawn at the end: nothing to work out for each object as it is made
    lv_display_enable_invalidation(lv_obj_get_display(screen_), false);
    lv_obj_clean(screen_);
    used_.clear();
    std::erase_if(images_, [](const auto &image) { return image.second->cover && image.second.use_count() == 1; });   // the page's before
    trim_images(kKeepBytes);
    object_groups_.clear();
    rendered_objects_.clear();
    rendered_page_ = model_.current_page();
  }

  const PageLayout *layout = model_.current_layout();
  if (page_changed && layout && layout->background)
    create_picture(screen_, 0, 0, 480, 480, model_.background_picture(*layout));
  if (layout) {
    const auto &objects = model_.visible_objects();
    for (const std::string &key : layout->order) {
      const auto it = objects.find(key);
      if (it == objects.end() || it->second.type == ObjectType::Hotspot)
        continue;
      auto group = object_groups_.find(key);
      if (group == object_groups_.end()) {
        lv_obj_t *container = lv_obj_create(screen_);
        lv_obj_remove_style_all(container);
        lv_obj_set_style_bg_opa(container, LV_OPA_TRANSP, 0);
        lv_obj_set_pos(container, 0, 0);
        lv_obj_set_size(container, 480, 480);
        lv_obj_remove_flag(container, LV_OBJ_FLAG_SCROLLABLE);
        lv_obj_remove_flag(container, LV_OBJ_FLAG_CLICKABLE);
        group = object_groups_.emplace(key, container).first;
      }
      auto previous = rendered_objects_.find(key);
      if (previous == rendered_objects_.end() ||
          !same_object(previous->second, it->second)) {
        // not lv_obj_clean: it redraws the group's whole area, which is the screen
        while (lv_obj_t *old = lv_obj_get_child(group->second, 0))
          lv_obj_delete(old);
        create_object(group->second, it->second);
        rendered_objects_[key] = it->second;
      }
    }
  }
  if (page_changed) {
    replay_immediate();
    lv_display_enable_invalidation(lv_obj_get_display(screen_), true);
    lv_obj_invalidate(screen_);
  }
  rendered_revision_ = model_.revision();
  const bool loaded = rendered_loads_ != model_.loads();
  rendered_loads_ = model_.loads();
  return loaded;
}

bool S3LVGLRenderer::press(const TouchEvent &area, uint16_t light) {
  press_end();
  const PageLayout *layout = model_.current_layout();
  if (!layout || rendered_page_ != model_.current_page())
    return false;
  // a picture in the area (a tile, the cross in its corner): it is what is pressed
  LayoutBox at{area.area_x, area.area_y, area.area_w, area.area_h};
  for (const std::string &key : layout->order) {
    const auto it = rendered_objects_.find(key);
    if (it == rendered_objects_.end())
      continue;
    const LayoutObject &obj = it->second;
    if (!obj.visible || (obj.type != ObjectType::Picture && obj.type != ObjectType::Button) || obj.x < area.area_x ||
        obj.y < area.area_y || obj.x + obj.w > area.area_x + area.area_w || obj.y + obj.h > area.area_y + area.area_h)
      continue;
    if (obj.radius >= 0) {
      const auto group = object_groups_.find(key);
      lv_obj_t *box = group == object_groups_.end() ? nullptr : lv_obj_get_child(group->second, 0);
      if (!box)
        return true;
      const int w = obj.w - 2 * obj.inset, h = obj.h - 2 * obj.inset, by = std::max(2, std::min(w, h) * 3 / 100);
      lv_obj_set_pos(box, obj.x + obj.inset + by, obj.y + obj.inset + by);
      lv_obj_set_size(box, w - 2 * by, h - 2 * by);
      if (std::min(w, h) > 2 * obj.radius + 2 * by)   // a field near a corner still lies on it
        lv_obj_set_style_radius(box, std::max(0, obj.radius - 2 * by), 0);
      pressed_ = key;
      return true;
    }
    at = {obj.x, obj.y, obj.w, obj.h};
    break;
  }
  press_light_ = lv_obj_create(lv_display_get_layer_top(lv_obj_get_display(screen_)));
  style_box(press_light_, light, true);
  lv_obj_set_style_bg_opa(press_light_, 44, 0);
  lv_obj_set_style_radius(press_light_, LV_RADIUS_CIRCLE, 0);
  lv_obj_set_pos(press_light_, at.x, at.y);
  lv_obj_set_size(press_light_, at.w, at.h);
  return true;
}

void S3LVGLRenderer::press_end() {
  if (press_light_) {
    lv_obj_delete(press_light_);
    press_light_ = nullptr;
  }
  const auto it = pressed_.empty() ? rendered_objects_.end() : rendered_objects_.find(pressed_);
  const auto group = pressed_.empty() ? object_groups_.end() : object_groups_.find(pressed_);
  pressed_.clear();
  if (it == rendered_objects_.end() || group == object_groups_.end())   // another page
    return;
  const LayoutObject &obj = it->second;
  if (lv_obj_t *box = lv_obj_get_child(group->second, 0)) {
    lv_obj_set_pos(box, obj.x + obj.inset, obj.y + obj.inset);
    lv_obj_set_size(box, obj.w - 2 * obj.inset, obj.h - 2 * obj.inset);
    lv_obj_set_style_radius(box, std::min<int>(obj.radius, std::min(obj.w, obj.h) / 2 - obj.inset), 0);
  }
}

void S3LVGLRenderer::raise(const std::string &key) {
  ImmediateOp op;
  op.kind = ImmediateOp::Kind::Raise;
  op.text = key;
  add_immediate(std::move(op));
}

void S3LVGLRenderer::immediate_fill(int16_t x, int16_t y, int16_t w, int16_t h,
                                     uint16_t colour) {
  ImmediateOp op;
  op.kind = ImmediateOp::Kind::Fill;
  op.x = x; op.y = y; op.w = w; op.h = h; op.colour = colour;
  add_immediate(std::move(op));
}

/* The ring's picture, a square around it: each pixel by its distance from the arc, so that edges and ends are smooth. */
lv_area_t S3LVGLRenderer::draw_ring(const Ring &ring, int side, std::vector<uint8_t> &data, const Ring *from) {
  constexpr float kPi = 3.14159265f, kSweep = 1.5f * kPi;   // from the lower left, clockwise
  struct Rgb {
    float r, g, b;
  };
  const auto rgb = [](uint16_t c) {
    return Rgb{(c >> 11) * 255 / 31.f, (c >> 5 & 63) * 255 / 63.f, (c & 31) * 255 / 31.f};
  };
  const float scale = ring.r / 112.f, half = 7 * scale, knob = 11 * scale;   // as in the app
  const float middle = side / 2, reach = knob + 3 * scale + 1;
  const float inner = std::max(0.f, ring.r - reach), outer = ring.r + reach;
  const auto end_of = [&](float angle, float &x, float &y) {   // an angle from the ring's start
    x = ring.r * std::cos(0.75f * kPi + angle);
    y = ring.r * std::sin(0.75f * kPi + angle);
  };
  const float filled = kSweep * std::clamp(ring.share, 0.f, 1.f);
  float start_x, start_y, stop_x, stop_y, fill_x, fill_y;
  end_of(0, start_x, start_y);
  end_of(kSweep, stop_x, stop_y);
  end_of(filled, fill_x, fill_y);
  const auto distance = [](float x, float y, float to_x, float to_y) {
    return std::sqrt((x - to_x) * (x - to_x) + (y - to_y) * (y - to_y));
  };
  const Rgb track = rgb(ring.track), fill = rgb(ring.fill), knob_colour = rgb(ring.knob);
  Rgb blend[65];
  for (int i = 0; ring.gradient && i <= 64; ++i) {   // #00a0ff to #ff2828
    const float f = std::pow(i / 64.f, ring.curve);
    blend[i] = {255 * f, 160 - 120 * f, 255 - 215 * f};
  }

  const size_t pixels = static_cast<size_t>(side) * side;
  lv_area_t part{0, 0, side - 1, side - 1};
  if (from && from->share >= 0 && ring.share >= 0 && from->r == ring.r && from->locked == ring.locked &&
      from->gradient == ring.gradient && from->curve == ring.curve && from->track == ring.track && from->fill == ring.fill &&
      from->knob == ring.knob) {
    // it follows a finger: the square around the way from the end before to this one
    const float was = kSweep * std::clamp(from->share, 0.f, 1.f);
    float left = side, top = side, right = 0, bottom = 0;
    for (int i = 0; i <= 32; ++i) {
      float x, y;
      end_of(was + (filled - was) * i / 32, x, y);
      left = std::min(left, middle + x);
      right = std::max(right, middle + x);
      top = std::min(top, middle + y);
      bottom = std::max(bottom, middle + y);
    }
    const float room = reach + 2;   // the knob with its shadow, and the arc between two of these points
    part = {std::max<int32_t>(0, left - room), std::max<int32_t>(0, top - room),
            std::min<int32_t>(side - 1, right + room), std::min<int32_t>(side - 1, bottom + room)};
    for (int y = part.y1; y <= part.y2; ++y) {
      const size_t at = static_cast<size_t>(y) * side + part.x1, n = part.x2 - part.x1 + 1;
      std::memset(&data[at * 2], 0, n * 2);
      std::memset(&data[pixels * 2 + at], 0, n);
    }
  } else {
    data.assign(pixels * 3, 0);
  }
  for (int py = part.y1; py <= part.y2; ++py)
    for (int px = part.x1; px <= part.x2; ++px) {
      const float x = px - middle, y = py - middle, square = x * x + y * y;
      if (square < inner * inner || square > outer * outer)
        continue;
      Rgb c{0, 0, 0};
      float a = 0;
      const auto over = [&](const Rgb &top, float alpha) {
        if (alpha <= 0)
          return;
        const float sum = alpha + a * (1 - alpha), t = alpha / sum;
        c = {c.r + (top.r - c.r) * t, c.g + (top.g - c.g) * t, c.b + (top.b - c.b) * t};
        a = sum;
      };
      const auto cover = [](float radius, float d) { return std::clamp(radius + 0.5f - d, 0.f, 1.f); };
      const float beside = std::fabs(std::sqrt(square) - ring.r);
      float angle = std::atan2(y, x) - 0.75f * kPi;
      if (angle < 0)
        angle += 2 * kPi;
      const float ends = std::min(distance(x, y, start_x, start_y), distance(x, y, stop_x, stop_y));
      over(track, cover(half, angle <= kSweep ? beside : ends));
      if (ring.share >= 0) {
        const float round = std::min(distance(x, y, start_x, start_y), distance(x, y, fill_x, fill_y));
        const float part = angle <= kSweep ? angle / kSweep : angle < 1.75f * kPi ? 1.f : 0.f;   // below: the nearer end's
        over(ring.gradient ? blend[static_cast<int>(part * 64 + 0.5f)] : fill, cover(half, angle <= filled ? beside : round));
        if (!ring.locked) {
          over({0, 0, 0}, 0.28f * cover(knob + 1.5f * scale, distance(x, y, fill_x, fill_y + 1.5f * scale)));
          over(knob_colour, cover(knob, distance(x, y, fill_x, fill_y)));
        }
      }
      const size_t at = static_cast<size_t>(py) * side + px;
      const uint16_t v = static_cast<uint16_t>(static_cast<int>(c.r * 31 / 255 + 0.5f) << 11 |
                                               static_cast<int>(c.g * 63 / 255 + 0.5f) << 5 |
                                               static_cast<int>(c.b * 31 / 255 + 0.5f));
      std::memcpy(&data[at * 2], &v, 2);
      data[pixels * 2 + at] = static_cast<uint8_t>(a * 255 + 0.5f);
    }
  return part;
}

void S3LVGLRenderer::immediate_ring(const Ring &ring) {
  const int side = 2 * static_cast<int>(std::ceil(ring.r * (1 + 15 / 112.f) + 2));
  const auto x = static_cast<int16_t>(ring.cx - side / 2), y = static_cast<int16_t>(ring.cy - side / 2);
  for (ImmediateOp &op : immediate_ops_)   // it moves under a finger: the same picture drawn anew
    if (op.kind == ImmediateOp::Kind::Ring && op.w == side && op.x == x && op.y == y)
      if (const auto it = images_.find(op.text); it != images_.end()) {
        const lv_area_t part = draw_ring(ring, side, it->second->data, &it->second->ring);
        it->second->ring = ring;
        it->second->descriptor.data = it->second->data.data();
        for (lv_obj_t *object : op.objects) {
          lv_area_t at;
          lv_obj_get_coords(object, &at);
          at = {at.x1 + part.x1, at.y1 + part.y1, at.x1 + part.x2, at.y1 + part.y2};
          lv_obj_invalidate_area(object, &at);
        }
        return;
      }
  auto made = std::make_shared<Image>();
  draw_ring(ring, side, made->data);
  made->ring = ring;
  made->page = page_count_;
  auto &header = made->descriptor.header;
  header.magic = LV_IMAGE_HEADER_MAGIC;
  header.cf = LV_COLOR_FORMAT_RGB565A8;
  header.w = header.h = static_cast<uint16_t>(side);
  header.stride = static_cast<uint16_t>(side * 2);
  made->descriptor.data_size = static_cast<uint32_t>(made->data.size());
  made->descriptor.data = made->data.data();
  ImmediateOp op;
  op.kind = ImmediateOp::Kind::Ring;
  op.x = x; op.y = y; op.w = op.h = static_cast<int16_t>(side);
  op.text = "ring" + std::to_string(++ring_count_);   // its own: the page before may still show one
  op.held = images_[op.text] = std::move(made);
  add_immediate(std::move(op));
}

void S3LVGLRenderer::immediate_cover(int16_t x, int16_t y, const std::shared_ptr<Cover> &cover) {
  if (!cover || cover->strips.empty())
    return;
  auto made = std::make_shared<Image>();
  made->cover = cover;
  made->page = page_count_;
  for (const std::vector<uint8_t> &strip : cover->strips) {
    lv_image_dsc_t &d = made->strips.emplace_back();
    d.header.magic = LV_IMAGE_HEADER_MAGIC;
    d.header.cf = LV_COLOR_FORMAT_RGB565A8;
    d.header.w = static_cast<uint16_t>(cover->w);
    d.header.h = static_cast<uint16_t>(strip.size() / 3 / cover->w);
    d.header.stride = static_cast<uint16_t>(cover->w * 2);
    d.data_size = static_cast<uint32_t>(strip.size());
    d.data = strip.data();
  }
  ImmediateOp op;
  op.kind = ImmediateOp::Kind::Cover;
  op.x = x; op.y = y; op.w = static_cast<int16_t>(cover->w); op.h = static_cast<int16_t>(cover->h);
  op.text = "cover" + std::to_string(++ring_count_);
  op.fade = rendered_page_ == model_.current_page();
  op.held = images_[op.text] = std::move(made);
  add_immediate(std::move(op));
}

void S3LVGLRenderer::immediate_cir(int16_t x, int16_t y, int16_t r,
                                    uint16_t colour) {
  ImmediateOp op;
  op.kind = ImmediateOp::Kind::Circle;
  op.x = x; op.y = y; op.radius = r; op.colour = colour;
  add_immediate(std::move(op));
}

void S3LVGLRenderer::immediate_xpic(int16_t x, int16_t y, int16_t w, int16_t h,
                                     int16_t src_x, int16_t src_y, int pic_id) {
  ImmediateOp op;
  op.kind = ImmediateOp::Kind::Picture;
  op.x = x; op.y = y; op.w = w; op.h = h;
  op.src_x = src_x; op.src_y = src_y; op.pic_id = pic_id;
  add_immediate(std::move(op));
}

void S3LVGLRenderer::immediate_picq(int16_t x, int16_t y, int16_t w, int16_t h,
                                     int pic_id) {
  immediate_xpic(x, y, w, h, x, y, pic_id);
}

void S3LVGLRenderer::immediate_xstr(int16_t x, int16_t y, int16_t w, int16_t h,
                                     int16_t font_id, int pco, int bco,
                                     int16_t xcen, int16_t ycen, int16_t sta,
                                     const std::string &text) {
  ImmediateOp op;
  op.kind = ImmediateOp::Kind::Text;
  op.x = x; op.y = y; op.w = w; op.h = h;
  op.font = font_id; op.pco = pco; op.bco = bco;
  op.xcen = xcen; op.ycen = ycen; op.sta = sta; op.text = text;
  add_immediate(std::move(op));
}

}  // namespace appdisplay::s3
