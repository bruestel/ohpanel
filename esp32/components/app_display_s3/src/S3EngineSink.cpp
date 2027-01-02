/*
   S3 Engine Sink implementation: translates Engine's Nextion commands to S3Renderer calls.
*/

#include "appdisplay/S3EngineSink.h"
#include "appdisplay/Icons.h"

#include "appdisplay/S3Renderer.h"
#include "appdisplay/S3Weather.h"
#include "appdisplay/DisplayS3Hardware.h"
#include "nextion/Protocol.h"

#include <esp_log.h>
#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <sstream>

namespace appdisplay::s3 {

S3EngineSink::S3EngineSink(S3Renderer *renderer, S3LVGLRenderer *lvgl_renderer, bool unseen)
    : renderer_(renderer), lvgl_renderer_(lvgl_renderer), unseen_(unseen) {}

void S3EngineSink::take_pending(std::vector<nextion::Message> &out) {
  out.swap(pending_);
}

void S3EngineSink::send(const std::string &command) {
  if (command.empty())
    return;
  execute_command(command);
}

void S3EngineSink::execute_command(const std::string &command) {
  // Simple command parser for Nextion protocol commands
  // Commands are of the form: "cmd arg1,arg2,arg3" or "obj.attr=value"

  if (command.rfind("page ", 0) == 0) {
    // page <id>
    int page_id = std::atoi(command.c_str() + 5);
    handle_page(page_id);
    return;
  }

  if (command.rfind("dim=", 0) == 0) {
    int level = std::atoi(command.c_str() + 4);
    handle_dim(level);
    return;
  }

  if (command == "ref_stop") {
    handle_ref_stop();
    return;
  }

  if (command == "ref_star") {
    handle_ref_star();
    return;
  }

  if (command.rfind("fill ", 0) == 0) {
    // fill x,y,w,h,colour
    const char *p = command.c_str() + 5;
    int x = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int y = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int w = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int h = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int colour = std::atoi(p);
    handle_fill(x, y, w, h, colour);
    return;
  }

  if (command.rfind("cir ", 0) == 0) {
    // cir x,y,r,colour
    const char *p = command.c_str() + 4;
    int x = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int y = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int r = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int colour = std::atoi(p);
    handle_cir(x, y, r, colour);
    return;
  }

  if (command.rfind("ring ", 0) == 0) {
    // ring cx,cy,r,share (of 10000, below 0: none),locked,gradient,curve (times 4),track,fill,knob
    int v[10] = {};
    const char *p = command.c_str() + 5;
    for (int &n : v) {
      char *end = nullptr;
      n = static_cast<int>(std::strtol(p, &end, 10));
      p = *end == ',' ? end + 1 : end;
    }
    if (lvgl_renderer_)
      lvgl_renderer_->immediate_ring({v[0], v[1], v[2], v[3] / 10000.f, v[4] != 0, v[5] != 0, v[6] / 4.f,
                                      static_cast<uint16_t>(v[7]), static_cast<uint16_t>(v[8]), static_cast<uint16_t>(v[9])});
    return;
  }

  if (command.rfind("cirs ", 0) == 0) {
    // cirs x,y,r,colour
    const char *p = command.c_str() + 5;
    int x = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int y = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int r = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int colour = std::atoi(p);
    handle_cirs(x, y, r, colour);
    return;
  }

  if (command.rfind("xpic ", 0) == 0) {
    // xpic x,y,w,h,src_x,src_y,pic_id
    const char *p = command.c_str() + 5;
    int x = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int y = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int w = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int h = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int src_x = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int src_y = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int pic_id = std::atoi(p);
    handle_xpic(x, y, w, h, src_x, src_y, pic_id);
    return;
  }

  if (command.rfind("picq ", 0) == 0) {
    // picq x,y,w,h,pic_id
    const char *p = command.c_str() + 5;
    int x = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int y = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int w = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int h = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int pic_id = std::atoi(p);
    handle_picq(x, y, w, h, pic_id);
    return;
  }

  if (command.rfind("xstr ", 0) == 0) {
    // xstr x,y,w,h,font,pco,bco,xcen,ycen,sta,"text"
    const char *p = command.c_str() + 5;
    int x = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int y = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int w = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int h = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int font = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int pco = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int bco = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int xcen = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int ycen = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int sta = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    // Parse quoted text
    std::string text;
    if (*p == '"') {
      p++;
      while (*p && *p != '"') {
        if (*p == '\\' && *(p + 1)) {
          p++;
          text += *p++;
        } else {
          text += *p++;
        }
      }
      if (*p == '"') p++;
    }
    handle_xstr(x, y, w, h, font, pco, bco, xcen, ycen, sta, text);
    return;
  }

  if (command.rfind("th_", 0) == 0) {
    // th_accent=..., th_text=..., etc.
    const char *eq = std::strchr(command.c_str(), '=');
    if (eq) {
      std::string var = command.substr(0, eq - command.c_str());
      int value = std::atoi(eq + 1);
      handle_th_vars(var, value);
    }
    return;
  }

  if (command.rfind("bg_pic=", 0) == 0) {
    int pic_id = std::atoi(command.c_str() + 7);
    handle_bg_pic(pic_id);
    return;
  }

  if (command.rfind("bg_close=", 0) == 0) {
    int pic_id = std::atoi(command.c_str() + 9);
    handle_bg_close(pic_id);
    return;
  }

  if (command.rfind("no_close=", 0) == 0) {
    bool on = std::atoi(command.c_str() + 9) != 0;
    handle_no_close(on);
    return;
  }

  if (command.rfind("busy_tm.en=", 0) == 0) {
    bool on = std::atoi(command.c_str() + 11) != 0;
    handle_busy_tm_en(on);
    return;
  }

  if (command.rfind("sendxy=", 0) == 0) {
    bool on = std::atoi(command.c_str() + 7) != 0;
    handle_sendxy(on);
    return;
  }

  if (command.rfind("tsw ", 0) == 0) {
    // tsw page,mode
    const char *p = command.c_str() + 4;
    int page = std::atoi(p);
    while (*p && *p != ',') p++;
    if (*p == ',') p++;
    int mode = std::atoi(p);
    handle_tsw(page, mode);
    return;
  }

  if (command.rfind("code.txt=", 0) == 0) {
    // code.txt="text"
    const char *p = command.c_str() + 9;
    std::string text;
    if (*p == '"') {
      p++;
      while (*p && *p != '"') {
        if (*p == '\\' && *(p + 1)) {
          p++;
          text += *p++;
        } else {
          text += *p++;
        }
      }
    }
    handle_code_txt(text);
    return;
  }

  if (command.rfind("ref ", 0) == 0) {
    handle_ref(command.substr(4));
    return;
  }

  // Check for obj.attr=value format
  const char *dot = std::strchr(command.c_str(), '.');
  const char *eq = std::strchr(command.c_str(), '=');
  if (dot && eq && dot < eq) {
    std::string obj = command.substr(0, dot - command.c_str());
    std::string attr = command.substr(dot - command.c_str() + 1, eq - dot - 1);
    std::string value = command.substr(eq - command.c_str() + 1);

    // Remove quotes if present
    if (value.size() >= 2 && value.front() == '"' && value.back() == '"') {
      value = value.substr(1, value.size() - 2);
      // Unescape
      std::string unescaped;
      for (size_t i = 0; i < value.size(); ++i) {
        if (value[i] == '\\' && i + 1 < value.size()) {
          unescaped += value[++i];
        } else {
          unescaped += value[i];
        }
      }
      value = unescaped;
      handle_txt(obj, value);
    } else {
      int ivalue = std::atoi(value.c_str());
      handle_num(obj, attr.c_str(), ivalue);
    }
    return;
  }

  if (command.rfind("vis ", 0) == 0) {
    // vis obj,0/1
    const char *p = command.c_str() + 4;
    const char *comma = std::strchr(p, ',');
    if (comma) {
      std::string obj(p, comma - p);
      bool visible = std::atoi(comma + 1) != 0;
      handle_vis(obj, visible);
    }
    return;
  }

  // Unknown command - log it
  ESP_LOGD("s3_sink", "Unhandled command: %s", command.c_str());
}

void S3EngineSink::handle_txt(const std::string &obj, const std::string &text) {
  if (!renderer_)
    return;
  const std::string &page = renderer_->current_page();
  if (page.empty())
    return;
  renderer_->set_text(page, obj, text);
}

void S3EngineSink::handle_num(const std::string &obj, const char *attr, int value) {
  if (!renderer_)
    return;
  if (std::strcmp(attr, "val") == 0 && renderer_->current_page() == "keypad")   // the keypad's variables
    if (int *known = obj == "places" ? &places_ : obj == "longest" ? &longest_ : obj == "phone" ? &phone_ : nullptr) {
      *known = value;
      if (known == &places_)   // eight of the larger icons are wider than the field
        renderer_->update_object("keypad_typed", "font", value > 7 || value == 0 ? 7 : 8);
      return;
    }
  const std::string &page = renderer_->current_page();
  if (page.empty())
    return;
  renderer_->update_object(page + "_" + obj, attr, value);
}

void S3EngineSink::handle_vis(const std::string &obj, bool visible) {
  if (!renderer_)
    return;
  if (obj == "255") {
    renderer_->set_all_visible(visible);
    return;
  }
  const std::string &page = renderer_->current_page();
  if (page.empty())
    return;
  renderer_->set_visible(page + "_" + obj, visible);
}

void S3EngineSink::handle_page(int page_id) {
  code_.clear();
  // The Engine sends page <id> to switch pages.
  if (!renderer_)
    return;

  const auto &manifest = renderer_->manifest();
  for (const auto &[name, page] : manifest.pages) {
    if (page.id == page_id) {
      if (!unseen_)
        ESP_LOGI("s3_sink", "Page id %d -> %s", page_id, name.c_str());
      if (lvgl_renderer_)
        lvgl_renderer_->clear_scene();
      renderer_->load_page(name, page);
      // A real Nextion reports the loaded page (component "currentpage");
      // Engine::on_page_loaded() then draws the page's dynamic content.
      nextion::Message msg;
      msg.kind = nextion::Message::Kind::Event;
      msg.name = "nspanelevent";
      msg.text = "{\"page\": \"" + name + "\", \"component\": \"currentpage\", \"value\": \"pagechange\"}";
      pending_.clear();   // of a page not on show any more: the Engine would take it for the one that is
      pending_.push_back(std::move(msg));
      return;
    }
  }
  ESP_LOGW("s3_sink", "Page id %d not found in manifest", page_id);
}

void S3EngineSink::handle_dim(int level) {
  // Brightness control - forward to hardware
  if (!renderer_ || unseen_)
    return;
  ESP_LOGI("s3_sink", "dim=%d", level);
  // The display hardware handles brightness
  appdisplay::s3::display_set_backlight(static_cast<uint8_t>(level));
  weather_dark(level <= 0);
}

void S3EngineSink::handle_ref_stop() {
  // Pause refreshing - for S3, we don't have a direct equivalent
  // but we could track this state
}

void S3EngineSink::handle_ref_star() {
  // Resume refreshing
}

void S3EngineSink::handle_fill(int x, int y, int w, int h, int colour) {
  if (!lvgl_renderer_)
    return;
  lvgl_renderer_->immediate_fill(x, y, w, h, static_cast<uint16_t>(colour));
}

void S3EngineSink::handle_cir(int x, int y, int r, int colour) {
  if (!lvgl_renderer_)
    return;
  lvgl_renderer_->immediate_cir(x, y, r, static_cast<uint16_t>(colour));
}

void S3EngineSink::handle_cirs(int x, int y, int r, int colour) {
  if (!lvgl_renderer_)
    return;
  lvgl_renderer_->immediate_cir(x, y, r, static_cast<uint16_t>(colour));
}

void S3EngineSink::handle_xpic(int x, int y, int w, int h, int src_x, int src_y, int pic_id) {
  if (!lvgl_renderer_)
    return;
  lvgl_renderer_->immediate_xpic(x, y, w, h, src_x, src_y, pic_id);
}

void S3EngineSink::handle_picq(int x, int y, int w, int h, int pic_id) {
  if (!lvgl_renderer_)
    return;
  lvgl_renderer_->immediate_picq(x, y, w, h, pic_id);
}

void S3EngineSink::handle_xstr(int x, int y, int w, int h, int font, int pco, int bco,
                               int xcen, int ycen, int sta, const std::string &text) {
  if (!lvgl_renderer_)
    return;
  lvgl_renderer_->immediate_xstr(x, y, w, h, font, pco, bco, xcen, ycen, sta, text);
}

void S3EngineSink::handle_th_vars(const std::string &var, int value) {
  // Theme variables - Engine sends these, we apply them to renderer
  if (!renderer_)
    return;

  renderer_->set_theme(var, value);   // taken by the pages as they load
}

void S3EngineSink::handle_bg_pic(int pic_id) {
  if (renderer_)
    renderer_->set_background(pic_id);
}

void S3EngineSink::handle_bg_close(int pic_id) {
  if (renderer_)
    renderer_->set_close_picture(pic_id);
}

void S3EngineSink::handle_no_close(bool on) {
  if (renderer_)
    renderer_->set_no_close(on);
}

void S3EngineSink::handle_busy_tm_en(bool on) {
  ESP_LOGD("s3_sink", "Busy indicator: %d", on);
}

void S3EngineSink::handle_sendxy(bool on) {
  ESP_LOGD("s3_sink", "Sendxy: %d", on);
  sendxy_on_ = on;
}

void S3EngineSink::handle_tsw(int page, int mode) {
  ESP_LOGD("s3_sink", "TSW page=%d mode=%d", page, mode);
}

void S3EngineSink::handle_code_txt(const std::string &text) { code_ = text; }

// What the display's own page does with a key (boards/nspanel/nextion/ohpanel_hmi.py keypad_page): the code is kept
// here until a button takes it.
void S3EngineSink::keypad_key(const std::string &area) {
  const auto add = [this](char c) {
    if (static_cast<int>(code_.size()) < longest_)
      code_ += c;
  };
  const int key = area.size() > 1 && area[0] == 'k' ? std::atoi(area.c_str() + 1) : 0;
  if (area == "back_hs" || (key == 10 && !phone_)) {
    if (!code_.empty())
      code_.pop_back();
  } else if (key >= 1 && key <= 9) {
    add(static_cast<char>('0' + key));
  } else if (key == 10) {
    add('*');
  } else if (key == 11) {
    add('0');
  } else if (key == 12 && phone_) {
    add('#');
  } else if (key == 12) {
    code_.clear();
  }
  keypad_places();
}

std::string S3EngineSink::keypad_take() {
  std::string code = std::move(code_);
  code_.clear();
  keypad_places();
  return code;
}

void S3EngineSink::keypad_places() {
  if (!renderer_ || renderer_->current_page() != "keypad")
    return;
  std::string dots;
  const int typed = static_cast<int>(code_.size());
  for (int k = 0; k < (places_ ? places_ : typed); k++)
    dots += icon_glyph(k < typed ? "ohpanel-code-typed" : "ohpanel-code-empty");
  handle_txt("typed", dots);
  handle_vis("message", false);
  handle_vis("typed", true);
}

void S3EngineSink::handle_ref(const std::string &obj) {
  if (renderer_ && lvgl_renderer_)
    lvgl_renderer_->raise(renderer_->current_page() + "_" + obj);
}

}  // namespace appdisplay::s3