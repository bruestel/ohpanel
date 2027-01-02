/*
   S3 Engine Sink: translates Engine's Nextion commands to S3Renderer calls.
   This bridges the command-driven Engine to the framebuffer renderer.
*/

#pragma once

#include "appdisplay/Engine.h"
#include "appdisplay/S3Renderer.h"
#include "appdisplay/S3LVGLRenderer.h"
#include "nextion/Protocol.h"

#include <string>
#include <vector>

namespace appdisplay::s3 {

class S3EngineSink : public appdisplay::Sink {
 public:
  S3EngineSink(S3Renderer *renderer, S3LVGLRenderer *lvgl_renderer, bool unseen = false);   // unseen: the screen's light is another's
  ~S3EngineSink() override = default;

  void send(const std::string &command) override;

  // Messages the sink has to feed back into Engine::on_message() after the
  // current Engine call returns (e.g. the page-loaded event for Engine's page).
  void take_pending(std::vector<nextion::Message> &out);

  // Whether sendxy=1 is active (confirmation screen reports raw touch points)
  bool sendxy_on() const { return sendxy_on_; }

  void keypad_key(const std::string &area);   // a key let go: its touch area ("k1_hs", "back_hs")
  std::string keypad_take();                  // a button let go: the code typed, gone with it

 private:
  S3Renderer *renderer_;
  S3LVGLRenderer *lvgl_renderer_;
  const bool unseen_;
  std::vector<nextion::Message> pending_;
  std::string code_;                          // typed on the keypad
  int places_ = 0, longest_ = 8, phone_ = 0;   // as the engine set them
  bool sendxy_on_ = false;  // sendxy=1 active: report raw touch points (confirmation screen)

  // Parse and execute a single Nextion command
  void execute_command(const std::string &command);

  // Command handlers
  void handle_txt(const std::string &obj, const std::string &text);
  void handle_num(const std::string &obj, const char *attr, int value);
  void handle_vis(const std::string &obj, bool visible);
  void handle_page(int page_id);
  void handle_dim(int level);
  void handle_ref_stop();
  void handle_ref_star();
  void handle_fill(int x, int y, int w, int h, int colour);
  void handle_cir(int x, int y, int r, int colour);
  void handle_cirs(int x, int y, int r, int colour);
  void handle_xpic(int x, int y, int w, int h, int src_x, int src_y, int pic_id);
  void handle_picq(int x, int y, int w, int h, int pic_id);
  void handle_xstr(int x, int y, int w, int h, int font, int pco, int bco,
                   int xcen, int ycen, int sta, const std::string &text);
  void handle_th_vars(const std::string &var, int value);
  void handle_bg_pic(int pic_id);
  void handle_bg_close(int pic_id);
  void handle_no_close(bool on);
  void handle_busy_tm_en(bool on);
  void handle_sendxy(bool on);
  void handle_tsw(int page, int mode);
  void handle_code_txt(const std::string &text);
  void keypad_places();
  void handle_ref(const std::string &obj);
};

}  // namespace appdisplay::s3