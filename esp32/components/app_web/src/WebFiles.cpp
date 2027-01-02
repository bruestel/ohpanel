/*
   The panel's own files (app_files): background pictures sent by the web interface.
     GET    /api/v1/files              what is stored and how much room is left
     GET    /api/v1/files?id=ID        a picture's pixels (RGB565, little endian); &step=4: every 4th of every 4th line
     POST   /api/v1/files              a picture of 480 x 480 as such pixels; answers its id
*/

#include "WebDetail.h"
#include "abilities.h"

#include <appfiles/Files.h>
#include <appstore/Store.h>
#include <esp_heap_caps.h>

#include <memory>

namespace appweb {
namespace detail {

using appfiles::Kind;

namespace {

esp_err_t refuse(httpd_req_t *req, const char *status, const std::string &why) {
  httpd_resp_set_status(req, status);
  cJSON *r = cJSON_CreateObject();
  cJSON_AddBoolToObject(r, "ok", false);
  cJSON_AddStringToObject(r, "error", why.c_str());
  return send_json(req, r);
}

void add_space(cJSON *r) {
  size_t total, free;
  appfiles::space(total, free);
  cJSON_AddNumberToObject(r, "total", total);
  cJSON_AddNumberToObject(r, "free", free);
}

/* The saved configuration's picture, empty if it has none; false: the configuration cannot be read at the moment. */
bool picture_in_use(std::string &out) {
  const std::string json = g_panel.load ? g_panel.load() : "{}";
  cJSON *root = cJSON_Parse(json.c_str());
  if (!root || (!cJSON_GetObjectItem(root, "display") && appstore::exists("panel") && appstore::load("panel").empty())) {
    cJSON_Delete(root);   // panel_config::load gives the default for one it cannot read
    return false;
  }
  const char *id = cJSON_GetStringValue(cJSON_GetObjectItem(cJSON_GetObjectItem(root, "display"), "background_picture"));
  out = id ? id : "";
  cJSON_Delete(root);
  return true;
}

/* `taken` until it has found the memory: the kept pages take all but 512 KB of it, some go when asked for it. */
template <typename Taken>
bool with_memory(Taken taken) {
  for (int i = 0; i < 20; i++) {
    if (taken())
      return true;
    if (i % 5 == 0)
      appfiles::ask_for_memory();
    vTaskDelay(pdMS_TO_TICKS(200));
  }
  return false;
}

}  // namespace

esp_err_t get_files(httpd_req_t *req) {
  if (!check_auth(req))
    return deny(req);
  const std::string id = query_param(req, "id");
  if (id.empty()) {
    cJSON *r = cJSON_CreateObject();
    cJSON_AddBoolToObject(r, "ready", appfiles::ready());
    add_space(r);
    cJSON *files = cJSON_AddArrayToObject(r, "files");
    for (const appfiles::File &f : appfiles::list()) {
      cJSON *o = cJSON_CreateObject();
      cJSON_AddStringToObject(o, "id", f.id.c_str());
      cJSON_AddStringToObject(o, "kind", "background");
      cJSON_AddNumberToObject(o, "size", f.size);
      cJSON_AddItemToArray(files, o);
    }
    return send_json(req, r);
  }
  appfiles::Pieces data;
  auto got = appfiles::Read::NoMemory;
  with_memory([&] { return (got = appfiles::read(Kind::Background, id, data)) != appfiles::Read::NoMemory; });
  if (got != appfiles::Read::Ok)
    return got == appfiles::Read::NoMemory ? refuse(req, "503 Service Unavailable", "not enough memory at the moment")
                                           : refuse(req, "404 Not Found", "no such picture");
  if (const int step = std::atoi(query_param(req, "step").c_str()); step > 1 && step <= 16) {
    size_t to = 0;   // moved up in the same pieces
    constexpr int side = appfiles::kBackgroundSide;
    constexpr size_t kPiece = appfiles::Pieces::kPiece;
    for (int y = 0; y < side; y += step)
      for (int x = 0; x < side; x += step) {
        const size_t from = static_cast<size_t>(y * side + x) * 2;
        std::memmove(data.parts[to / kPiece].get() + to % kPiece, data.parts[from / kPiece].get() + from % kPiece, 2);
        to += 2;
      }
    data.size = to;
    data.parts.erase(data.parts.begin() + static_cast<std::ptrdiff_t>((to + kPiece - 1) / kPiece), data.parts.end());
  }
  httpd_resp_set_type(req, "application/octet-stream");
  httpd_resp_set_hdr(req, "Cache-Control", "private, max-age=31536000, immutable");   // another picture has another id
  for (size_t i = 0; i < data.parts.size(); i++)
    if (httpd_resp_send_chunk(req, reinterpret_cast<const char *>(data.parts[i].get()), static_cast<ssize_t>(data.length(i))) != ESP_OK)
      return ESP_FAIL;
  return httpd_resp_send_chunk(req, nullptr, 0);
}

esp_err_t post_files(httpd_req_t *req) {
  std::string error;
  /* What is refused is taken all the same, or the connection breaks off before the answer is read. */
  const auto turn_down = [&](const char *status, const char *why) {
    if (req->content_len <= 2 * appfiles::kBackgroundBytes)
      stream_body(req, [](const uint8_t *, size_t, std::string *) { return true; }, &error);
    return refuse(req, status, why);
  };
  if (!appfiles::ready())
    return turn_down("501 Not Implemented", "this panel has no storage for files yet: flash it over USB once");
  if (req->content_len != appfiles::kBackgroundBytes)
    return turn_down("400 Bad Request", "not a picture of 480 x 480 in the display's format");
  appfiles::Pieces data;
  if (!with_memory([&] { return data.make(req->content_len); }))
    return turn_down("503 Service Unavailable", "not enough memory at the moment");
  size_t got = 0;
  if (!stream_body(req, [&](const uint8_t *part, size_t len, std::string *) {
        while (len > 0) {
          const size_t at = got % appfiles::Pieces::kPiece, take = std::min(len, appfiles::Pieces::kPiece - at);
          std::memcpy(data.parts[got / appfiles::Pieces::kPiece].get() + at, part, take);
          got += take;
          part += take;
          len -= take;
        }
        return true;
      }, &error))
    return refuse(req, "400 Bad Request", error);
  std::string in_use;
  if (!picture_in_use(in_use))   // storing one removes all others
    return refuse(req, "503 Service Unavailable", "the configuration cannot be read at the moment");
  const bool missing = !in_use.empty() && !appfiles::exists(Kind::Background, in_use);
  const std::string id = appfiles::add(Kind::Background, data, in_use, &error);
  if (id.empty())
    return refuse(req, appfiles::fits(got) ? "500 Internal Server Error" : "507 Insufficient Storage", error);
  if (missing && id == in_use && g_panel.save)   // the saved configuration's is back: applied anew, it shows
    g_panel.save(g_panel.load(), &error);
  cJSON *r = cJSON_CreateObject();
  cJSON_AddBoolToObject(r, "ok", true);
  cJSON_AddStringToObject(r, "id", id.c_str());
  add_space(r);
  return send_json(req, r);
}

}  // namespace detail
}  // namespace appweb
