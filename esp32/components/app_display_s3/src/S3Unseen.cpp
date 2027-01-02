#include "appdisplay/S3Unseen.h"

#include "appdisplay/DisplayS3Hardware.h"
#include "appdisplay/S3Weather.h"

#include <utility>

namespace appdisplay::s3 {
namespace {

constexpr int64_t kWeatherMs = 3000;   // so long for the first frame of a weather icon

}  // namespace

// Nothing done on a page nobody sees has an effect elsewhere, and it loads no photos: that takes the memory of the
// page on show.
Callbacks S3Unseen::only_asking(const Callbacks &all) {
  Callbacks cb;
  cb.state = all.state;
  cb.system = all.system;
  cb.category = all.category;
  cb.limits = all.limits;
  cb.label = [label = all.label](const std::string &item, std::string &out, int) { return label(item, out, -1); };
  cb.options = [options = all.options](const std::string &item, std::vector<appoh::Option> &out, bool) { return options(item, out, false); };
  cb.members = [members = all.members](const std::string &group, std::vector<appoh::Member> &out, bool) { return members(group, out, false); };
  cb.metadata = [metadata = all.metadata](const std::string &item, std::map<std::string, appoh::Metadata> &out, bool) { return metadata(item, out, false); };
  cb.command = cb.secret_command = cb.request = cb.update = cb.expect = [](const std::string &, const std::string &) {};
  cb.relay = [](int, bool) {};
  cb.sound = cb.remember = [](const std::string &, int) {};
  cb.restart = [] {};
  cb.cover = [this](const std::string &, int, int, int, Reveal, int fit_w, int) { no_photo_ |= fit_w > 0; };
  cb.picture = [this](int x, int y, const std::shared_ptr<Cover> &cover) {
    lvgl_.immediate_cover(static_cast<int16_t>(x), static_cast<int16_t>(y), cover);
  };
  cb.picture_waits = [](int, int, bool) {};
  return cb;
}

S3Unseen::S3Unseen(const Engine &on_show, const S3Renderer &like, const S3LVGLRenderer &seen, const Callbacks &callbacks, Look look,
                   lv_obj_t *screen, lv_obj_t *layer)
    : on_show_(on_show), renderer_(like), lvgl_(renderer_, screen, seen), sink_(&renderer_, &lvgl_, true), engine_(sink_, only_asking(callbacks)),
      buttons_(lvgl_, layer), look_(std::move(look)) {}

void S3Unseen::drain() {
  for (int guard = 0; guard < 8; ++guard) {
    std::vector<nextion::Message> messages;
    sink_.take_pending(messages);
    if (messages.empty())
      break;
    for (const auto &message : messages)
      engine_.on_message(message);
  }
}

void S3Unseen::draw() {
  no_photo_ = half_ = no_rows_ = false;
  group_ = engine_.group_of(page_);
  engine_.take_over(on_show_);
  engine_.show_unseen(page_);
  drain();
  engine_.finish_unseen();
  at_ = At::Drawn;
}

void S3Unseen::begin(const std::string &key, bool near, int64_t now_ms, time_t now) {
  if (key != page_)
    again_ = false;
  page_ = key;
  near_ = near;
  engine_.clock(now_ms);
  engine_.tick(now);
  std::vector<nextion::Message> before;   // of a configuration, drawn for nobody
  sink_.take_pending(before);
  draw();
  since_ = now_ms;
}

S3Unseen::Step S3Unseen::step(int64_t now_ms) {
  switch (at_) {
    case At::Drawn: {
      if (engine_.picture_key() != page_)   // it is gone from the configuration, or has fewer sheets
        return Step::Failed;
      if (no_rows_)
        return Step::Failed;
      if (no_photo_ && display_kept(page_))   // a camera's page: its old picture has the photo
        return Step::Failed;
      weather_missed();
      lvgl_.sync();
      no_icon_ = weather_missed();
      display_dots(page_, lvgl_.dots());
      display_background(lvgl_.background(), false);   // the same as of the page on show, but that may have none (the start)
      std::array<std::string, 2> states;
      const Engine::ScreenButtons what = look_(engine_, states);
      buttons_.show(what, false, states);   // those of the page before away: what has changed would fade
      buttons_.show(what, engine_.screen_buttons_here(what), states);
      at_ = At::Laid;
      return Step::More;
    }
    case At::Laid:
    case At::Waiting:
      if (!no_icon_)
        break;
      if (!display_kept(page_)) {   // rather one without the icon than none
        half_ = true;
        break;
      }
      if (again_)   // rather the old one than one without the icon
        return Step::Failed;
      if (weather_wanted() && now_ms - since_ < kWeatherMs) {
        at_ = At::Waiting;
        return Step::More;
      }
      again_ = true;
      draw();
      return Step::More;
    case At::Taken:
      break;
  }
  const Taken taken = display_keep_unseen(page_, engine_.row_has(page_), at_ == At::Laid, !near_);
  at_ = At::Taken;
  return taken == Taken::Part ? Step::More : taken == Taken::Whole ? Step::Kept : Step::Failed;
}

}  // namespace appdisplay::s3
