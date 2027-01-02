/*
   ohpanel -- ESP-IDF firmware for the Sonoff NSPanel (EU).

   WiFi with a setup hotspot, web interface, firmware update, persistent
   settings, the panel configuration, the openHAB connection and the display.
*/

#include "abilities.h"
#include "board.h"
#include "buzzer.h"
#include "diagnostics.h"
#include "display_config.h"
#include "netwatch.h"
#include "logbuf.h"
#include "panel_config.h"
#include "recovery.h"
#include "temperature.h"
#include "humidity.h"

#include "appcfg/Config.h"
#include "appcfg/Memory.h"
#include "appdisplay/Display.h"
#include "appfiles/Files.h"
#include "appdisplay/Icons.h"
#include "sound/Sound.h"
#include "appnet/Net.h"
#include "appoh/OpenHab.h"
#include "appstore/Store.h"
#include "appweb/Web.h"

#include <esp_app_desc.h>
#include <esp_chip_info.h>
#include <esp_flash.h>
#include <esp_heap_caps.h>
#include <esp_idf_version.h>
#include <esp_log.h>
#include <esp_ota_ops.h>
#include <esp_timer.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>

#include <cJSON.h>

#include <atomic>
#include <cinttypes>
#include <cmath>
#include <cstring>
#include <map>
#include <mutex>

static const char *const TAG = "ohpanel";

/* Written from the network event task, read by the main loop. */
static std::atomic<appnet::State> g_net{appnet::State::Idle};

static void log_banner() {
  const esp_app_desc_t *app = esp_app_get_description();

  esp_chip_info_t chip;
  esp_chip_info(&chip);

  uint32_t flash_size = 0;
  esp_flash_get_size(nullptr, &flash_size);

  ESP_LOGI(TAG, "ohpanel %s (%s %s)", app->version, app->date, app->time);
  ESP_LOGI(TAG, "ESP-IDF %s, %d core(s), rev v%d.%d, %" PRIu32 " MB flash, %u KB PSRAM", IDF_VER, chip.cores,
           chip.revision / 100, chip.revision % 100, flash_size / (1024 * 1024),
           static_cast<unsigned>(heap_caps_get_total_size(MALLOC_CAP_SPIRAM) / 1024));
}

/* cJSON allocates one node per value. A 20 KB openHAB snapshot becomes a few
   thousand of them, which is internal RAM the WiFi stack needs more; PSRAM
   takes them when it is there. */
static void *json_malloc(size_t size) {
  return heap_caps_malloc_prefer(size, 2, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT, MALLOC_CAP_DEFAULT);
}

/* Saving or resetting the configuration changes which items the panel needs
   and what the display shows. */
static void apply_panel() {
  appoh::subscribe(panel_config::items(), panel_config::groups(), panel_config::namespaces());
  appdisplay::config_changed(panel_config::load());
}

static bool save_panel(const std::string &json, std::string *error) {
  if (!panel_config::save(json, error))
    return false;
  apply_panel();
  return true;
}

static bool reset_panel() {
  const bool ok = panel_config::reset();
  apply_panel();
  return ok;
}

/* Screen numbers the display keeps (its settings page, items of display.screen)
   go into the configuration in a task of their own: reading, validating,
   deflating and writing it overflowed the display task's stack, and the flash
   write would hold the page meanwhile (12 KB: about 8 KB in use). One task at a
   time; what comes while it runs, it takes too. */
static std::mutex g_remember_mx;
static std::map<std::string, int> g_remember;
static bool g_remembering = false;

static void remember_screen(const std::string &key, int value) {
  std::lock_guard<std::mutex> lock(g_remember_mx);
  g_remember[key] = value;
  if (g_remembering)
    return;
  g_remembering = true;
  const auto task = [](void *) {
    for (;;) {
      std::map<std::string, int> batch;
      {
        std::lock_guard<std::mutex> lock(g_remember_mx);
        if (g_remember.empty()) {
          g_remembering = false;
          break;
        }
        batch.swap(g_remember);
      }
      for (const auto &[k, v] : batch)
        panel_config::remember_screen(k, v);
    }
    vTaskDelete(nullptr);
  };
  if (xTaskCreate(task, "remember", 12288, nullptr, 3, nullptr) != pdPASS) {
    g_remembering = false;   // kept for the next change
    ESP_LOGW(TAG, "display.screen.%s not kept yet: no memory for its task", key.c_str());
  }
}

/* A tone of display.sound or a melody (RTTTL) on the buzzer (the display's touches and notifications, the play
   item, the web interface trying one); false, and why in `error`, for neither. */
static bool play_tone(const std::string &tone, int volume, std::string *error = nullptr) {
  std::vector<sound::Note> notes;
  if (!sound::sound_notes(tone, notes, error))
    return false;
  std::vector<buzzer::Note> out;
  out.reserve(notes.size());
  for (const sound::Note &n : notes)
    out.push_back({n.hz, n.ms, n.level});
  buzzer::play(out, volume);
  return true;
}

/* The web interface trying a tone: also a melody of one's own by its name (display.sound.melodies, as saved);
   "none" stops what plays. */
static bool try_tone(const std::string &tone, int volume, std::string *error) {
  if (tone == "none") {
    buzzer::stop();
    return true;
  }
  if (sound::tone_notes(tone) || !sound::melody_name(tone))
    return play_tone(tone, volume, error);
  cJSON *cfg = cJSON_Parse(panel_config::load().c_str());
  const cJSON *own = cJSON_GetObjectItem(
      cJSON_GetObjectItem(cJSON_GetObjectItem(cJSON_GetObjectItem(cfg, "display"), "sound"), "melodies"), tone.c_str());
  const std::string rtttl = cJSON_IsString(own) ? own->valuestring : "";
  cJSON_Delete(cfg);
  return play_tone(rtttl.empty() ? tone : rtttl, volume, error);
}

static void restart() {
  board::display_power(false);  // the display off first, so it does not freeze mid-page
  vTaskDelay(pdMS_TO_TICKS(100));
  esp_restart();
}

/* The panel's values for the display's info page. */
static appdisplay::SystemInfo system_info() {
  appdisplay::SystemInfo i;
  i.version = esp_app_get_description()->version;
  i.uptime_s = esp_timer_get_time() / 1000000;
  i.ip = appnet::ip();
  const appnet::Address a = appnet::address();
  i.prefix = a.prefix;
  i.gateway = a.gateway;
  i.gateway6 = appnet::ipv6_router();
  for (const std::string &d : {a.dns1, a.dns2, a.dns3})
    if (!d.empty())
      i.dns.push_back(d);
  for (const appnet::Address6 &x : appnet::ipv6())
    i.ipv6.emplace_back(x.kind, x.address);
  if (const auto ts = appnet::time_servers(); !ts.empty())
    i.time_server = ts.front().server;
  i.name = appcfg::device().name + ".local";
  i.rssi = appnet::rssi();
  i.ssid = appnet::state() == appnet::State::Connected ? appnet::ssid() : "";
  // openHAB's address without the scheme and the path: "http://openhab:8080/" -> "openhab:8080"
  std::string oh = appcfg::openhab().url;
  if (const size_t scheme = oh.find("://"); scheme != std::string::npos)
    oh.erase(0, scheme + 3);
  if (const size_t path = oh.find('/'); path != std::string::npos)
    oh.erase(path);
  i.openhab = oh;
  i.openhab_https = appcfg::openhab().url.rfind("https://", 0) == 0;
  i.heap_free = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
  i.heap_min = heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL);
  i.psram_free = heap_caps_get_free_size(MALLOC_CAP_SPIRAM);
  i.psram_total = heap_caps_get_total_size(MALLOC_CAP_SPIRAM);
  i.temperature = temperature::celsius();
  i.humidity = humidity::percent();
  return i;
}

/* The temperature and humidity sensors and the display, for GET /info. */
static void info_extra(cJSON *root) {
  const appcfg::Sensor s = appcfg::sensor();
  cJSON *t = cJSON_AddObjectToObject(root, "temperature");
  const double c = temperature::celsius(), raw = temperature::raw_celsius();
  if (!std::isnan(c)) {
    cJSON_AddNumberToObject(t, "celsius", std::round(c * 10) / 10);
    cJSON_AddNumberToObject(t, "raw", std::round(raw * 10) / 10);
  }
  cJSON_AddNumberToObject(t, "offset_tenths", s.offset_tenths);
  cJSON_AddStringToObject(t, "item", s.item.c_str());
  cJSON_AddBoolToObject(t, "available", temperature::available());

  if (const double chip = temperature::chip_celsius(); !std::isnan(chip))
    cJSON_AddNumberToObject(cJSON_GetObjectItem(root, "cpu"), "celsius", std::round(chip * 10) / 10);

  if constexpr (board::HAS_HUMIDITY) {
    cJSON *h = cJSON_AddObjectToObject(root, "humidity");
    const double hp = humidity::percent();
    if (!std::isnan(hp)) {
      cJSON_AddNumberToObject(h, "percent", std::round(hp * 10) / 10);
    }
    cJSON_AddNumberToObject(h, "offset_tenths", s.humidity_offset_tenths);
    cJSON_AddStringToObject(h, "item", s.humidity_item.c_str());
    cJSON_AddBoolToObject(h, "available", humidity::available());
    cJSON_AddBoolToObject(h, "bme280", s.bme280);
  }
  if constexpr (board::HAS_CONNECTOR) {
    const appcfg::Connector k = appcfg::connector();
    cJSON *o = cJSON_AddObjectToObject(root, "connector");
    cJSON_AddNumberToObject(o, "relays", k.relays);
    cJSON_AddBoolToObject(o, "active_low", k.active_low);
    cJSON_AddBoolToObject(o, "speaker", k.speaker);
  }

  // the panel variant (tools/variant.py) and the board as the release files name it: ohpanel-<board>-display-...
  const char *variant_str = appdisplay::variant();
  cJSON_AddStringToObject(root, "variant", variant_str);
  // as the release files name it: ohpanel-nspanel-<variant>-..., ohpanel-s3-4848s040-...
  const std::string name = board::NAME;
  cJSON_AddStringToObject(root, "board", (name == variant_str ? name : name + "-" + variant_str).c_str());
  cJSON *j = cJSON_AddObjectToObject(root, "display");
  const appdisplay::DesignCheck dc = appdisplay::design_check();
  cJSON_AddStringToObject(j, "design_expected", dc.expected.c_str());
  cJSON_AddNumberToObject(j, "link_baud", appdisplay::link_baud());
  cJSON_AddBoolToObject(j, "log_commands", appdisplay::logging_commands());  // until a restart
  if (dc.known) {
    cJSON_AddStringToObject(j, "design", dc.actual.c_str());
    cJSON_AddBoolToObject(j, "design_current", dc.current());
  }
  appdisplay::display_json(j);
}

/* A relay switched and its state kept for the next boot: its pin held at its level otherwise (gpio_hold_en), so a
   restart -- by hand, after an update, the watchdog -- leaves the relay as it
   is; only a power cut lets go (board::init, then the stored state). The
   level goes in first, then the hold is let go and taken again: no glitch. */
static appcfg::Connector g_connector;   // as it was at the start (board::HAS_CONNECTOR)

static void set_relay(int index, bool on) {
  if (board::HAS_CONNECTOR && index >= g_connector.relays)
    return;   // none connected
  if (board::HAS_RELAYS) {
    const gpio_num_t pin = index == 0                              ? board::PIN_RELAY1
                           : board::MAX_RELAYS > 2 && index == 2 ? board::PIN_RELAY3
                                                                 : board::PIN_RELAY2;
    gpio_set_level(pin, on != (board::HAS_CONNECTOR && g_connector.active_low) ? 1 : 0);
    gpio_hold_dis(pin);
    gpio_hold_en(pin);
  }
  if (appcfg::relay(index) != on)
    appcfg::set_relay(index, on);
}

/* The connector's lines at the start: a relay's gets its level first and is an output then (still held at it after a
   restart, set_relay), the others are let go -- what is wired to them is not known. */
static void begin_connector() {
  if constexpr (board::HAS_CONNECTOR) {
    g_connector = appcfg::connector();
    const gpio_num_t pins[] = {board::PIN_RELAY1, board::PIN_RELAY2, board::PIN_RELAY3};
    for (int i = 0; i < 3; i++) {
      const bool used = i < g_connector.relays;
      if (used)
        gpio_set_level(pins[i], appcfg::relay(i) != g_connector.active_low ? 1 : 0);
      gpio_config_t io = {};
      io.pin_bit_mask = 1ULL << pins[i];
      io.mode = used ? GPIO_MODE_OUTPUT : GPIO_MODE_DISABLE;
      gpio_config(&io);
      if (!used) {
        gpio_hold_dis(pins[i]);
        if (appcfg::relay(i))
          appcfg::set_relay(i, false);   // connected again some day, it starts switched off
      }
    }
  }
}

/* A restart in a moment, once (the hotspot ended by a press: see watch_buttons). */
static void restart_soon() {
  static esp_timer_handle_t timer = nullptr;
  if (timer)
    return;
  const esp_timer_create_args_t args = {
      .callback = [](void *) { restart(); },
      .arg = nullptr,
      .dispatch_method = ESP_TIMER_TASK,
      .name = "restart_soon",
      .skip_unhandled_events = true,
  };
  if (esp_timer_create(&args, &timer) == ESP_OK)
    esp_timer_start_once(timer, 1500000);
}

/* The front buttons: a press of one button alone acts (relay or item, see
   home.relays), and as the configuration wants, a double or triple press and a
   hold too (appdisplay::ButtonGesture); both together belong to the recovery
   hold, the right one held long opens the hotspot (recovery.cpp). */
struct ButtonWatch {
  gpio_num_t pin;
  appdisplay::ButtonGesture gesture;
};

static void watch_buttons(ButtonWatch (&b)[2], int64_t now) {
  for (int i = 0; i < 2; i++) {
    const appdisplay::Gesture g = b[i].gesture.step(board::key_pressed(b[i].pin), board::key_pressed(b[1 - i].pin), now,
                                                    appdisplay::button_wants(i));
    if (g == appdisplay::Gesture::None)
      continue;
    appdisplay::hardware_button(i, g);   // the relay (or item, or page), as configured
    // and in the hotspot a press ends it: the one opened by hand closes (the home network again), the one without a
    // network starts the panel afresh -- once the relay's new state is stored (restored after the restart)
    if (g == appdisplay::Gesture::Hold || g == appdisplay::Gesture::Clear)
      continue;   // a hold may be the way to the recovery's (both, or the right one 15 s)
    if (appnet::hotspot_by_hand())
      appnet::close_hotspot();
    else if (appnet::provisioning())
      restart_soon();
  }
}

/* The boot page's time: at least this long after the start, at most this long
   after joining the network (see the main loop). */
constexpr int64_t kBootPageMaxUs = 10 * 1000000LL;

extern "C" void app_main() {
  logbuf::begin();  // first: the web interface's log starts with the banner
  log_banner();
  // a line for every https request ("performing session handshake"): an open web page pushed the rest out of the log
  esp_log_level_set("esp_https_server", ESP_LOG_WARN);

  cJSON_Hooks hooks = {.malloc_fn = json_malloc, .free_fn = free};
  cJSON_InitHooks(&hooks);

  board::init();
  diagnostics::begin();
  recovery::begin();

  if (!appcfg::begin())
    ESP_LOGE(TAG, "Config storage unavailable -- settings will not persist");

  appcfg::apply_cpu_mhz();

  appstore::begin();
  if constexpr (board::HAS_FILES)
    appfiles::begin();   // before the display, which reads its background there

  begin_connector();

  /* The relays as they were before the restart (board::init switched them
     off for the few milliseconds until the settings could be read). */
  for (int i = 0; i < board::MAX_RELAYS; i++)
    set_relay(i, appcfg::relay(i));

  buzzer::begin();

  /* The timezone from the settings, before the display formats any time. */
  appnet::apply_clock();

  appdisplay::begin(
      board::display_config(),
      appdisplay::Hooks{
          .relay = set_relay,
          .restart = restart,
          .sound = [](const std::string &tone, int volume) { play_tone(tone, volume); },
          .system = system_info,
          .remember = remember_screen,
          .power_cycle =
              [] {
                board::display_power(false);
                vTaskDelay(pdMS_TO_TICKS(800));
                board::display_power(true);
                vTaskDelay(pdMS_TO_TICKS(1500));   // its boot, until it listens
              },
      });
  // after the display: on the ESP32-S3-4848S040 they share its touch's I2C bus
  temperature::begin();
  humidity::begin();
  for (int i = 0; i < board::MAX_RELAYS; i++)
    appdisplay::relay_state(i, appcfg::relay(i));

  // openHAB's answers carry the time: the clock from them while NTP has not set it (a network without internet)
  appoh::set_server_time_listener([](time_t t) { appnet::set_time_fallback(t, "openHAB"); });
  appoh::begin([](const std::string &item, const appoh::ItemState &) { appdisplay::state_changed(item); });
  apply_panel();

  appnet::on_address([] { appweb::addresses_changed(); });
  // the clock set: a stored server certificate that ran out while the panel was off issued anew at once
  appnet::on_clock_set([] { appweb::addresses_changed(); });   // a unique local (or a covered global) one: in the certificate
  appnet::begin([](appnet::State s) {
    g_net = s;
    appoh::on_network(s == appnet::State::Connected);
    if (s == appnet::State::Connected || s == appnet::State::ApMode)
      appweb::addresses_changed();   // the https certificate for the address it has now
  });

  appweb::begin(
      appweb::PanelApi{
          .load = panel_config::load,
          .save = save_panel,
          .reset = reset_panel,
      },
      appweb::DiagnosticsApi{
          .health_json = diagnostics::health_json,
          .coredump_size = diagnostics::coredump_size,
          .read_coredump = diagnostics::read_coredump,
          .erase_coredump = diagnostics::erase_coredump,
          .read_log = logbuf::read,
          .info_extra = info_extra,
      },
      appweb::DisplayApi{
          .tft_begin = appdisplay::tft_begin,
          .tft_write = appdisplay::tft_write,
          .tft_end = appdisplay::tft_end,
          .tft_abort = appdisplay::tft_abort,
          .command = appdisplay::send_raw,
          .log_commands = appdisplay::log_commands,
          .assets_info =
              [] {
                const appdisplay::AssetsInfo i = appdisplay::assets_info();
                return appweb::AssetsInfo{.version = i.version, .size = i.size, .icons = i.icons};
              },
          .assets_data = appdisplay::assets_data,
          .sound = try_tone,
      },
      appdisplay::updating);

  /* A freshly flashed image boots as PENDING_VERIFY. If it never marks itself
     valid -- because it panics, hangs, or cannot get on the network -- the
     bootloader falls back to the previous slot on the next restart. Confirming
     only after the network is actually up is the point: a firmware that builds
     and boots but cannot be reached is exactly as useless as one that crashes,
     and once the panel is in the wall there is no cable to fix it. */
  const esp_partition_t *running = esp_ota_get_running_partition();
  esp_ota_img_states_t ota_state = ESP_OTA_IMG_UNDEFINED;
  esp_ota_get_state_partition(running, &ota_state);
  bool awaiting_verify = (ota_state == ESP_OTA_IMG_PENDING_VERIFY);
  const int64_t verify_deadline = esp_timer_get_time() + 60000000;
  if (awaiting_verify)
    ESP_LOGW(TAG, "Running a new image on trial; confirming once the network is up");

  if (netwatch::restarts())
    ESP_LOGW(TAG, "Restarted by the network watch (%u in a row)", static_cast<unsigned>(netwatch::restarts()));

  int64_t next_stats = 0;
  int64_t next_stats_full = 0;
  std::string last_net, last_oh;   // the status lines last logged
  int64_t next_status = 0;
  int64_t next_dns = 0;
  bool display_started = false;
  int64_t joined_at = 0;  // when the network was joined, for the boot page's time
  ButtonWatch buttons[2] = {{board::PIN_KEY1}, {board::PIN_KEY2}};
  const esp_app_desc_t *app = esp_app_get_description();

  for (;;) {
    const int64_t now = esp_timer_get_time();

    diagnostics::feed();
    netwatch::tick(now, g_net == appnet::State::Connected);
    if (now >= next_dns) {   // DHCPv6's DNS servers behind the IPv4 ones (appnet::tick)
      next_dns = now + 5LL * 1000 * 1000;
      appnet::tick();
    }
    recovery::tick(now);
    watch_buttons(buttons, now);
    temperature::tick(now);
    humidity::tick(now);

    /* What the boot page and the home screen show about the panel; the
       display only redraws what changed. In hotspot mode the boot page stays,
       showing how to reach the setup page. Until home shows, a few times a
       second: it is to come as soon as it can be complete. */
    if (now > next_status) {
      next_status = now + (display_started ? 2000000 : 250000);
      appdisplay::PanelStatus st;
      st.version = app->version;
      st.device = appcfg::device().name;
      st.ip = appnet::ip();
      // the IPv6 address to show: a link-local one only when there is no other (an address all the same, on this net)
      for (const char *kind : {"global", "unique-local", "link-local"})
        for (const appnet::Address6 &x : appnet::ipv6())
          if (st.ipv6.empty() && std::strcmp(x.kind, kind) == 0)
            st.ipv6 = x.address;
      st.wifi = g_net == appnet::State::Connected;
      st.hotspot = appnet::provisioning();
      st.setup = appnet::hotspot_by_hand();
      st.hotspot_ssid = st.hotspot ? appnet::ssid() : "";
      const appoh::Status oh = appoh::status();
      st.openhab = oh.connected;
      appdisplay::status(st);
      /* Home once it can show (nearly) everything: joined, openHAB connected and
         nine in ten of the states there -- at most 10 s after joining, so a
         missing openHAB does not keep the boot page (home then shows what is
         missing). The display keeps the boot page a few seconds anyway, so it
         can be read (Engine::start). */
      if (st.wifi && !joined_at)
        joined_at = now;
      if (!st.wifi)
        joined_at = 0;
      // (the configuration read from NVS only until then: it competes with an upload for the flash)
      const auto states = [&oh] {
        return (oh.connected && oh.received * 10 >= oh.subscribed * 9) || appcfg::openhab().url.empty();
      };
      if (!display_started && joined_at && (now - joined_at >= kBootPageMaxUs || states())) {
        display_started = true;
        appdisplay::start();
      }
    }

    /* Either counts as proof that this image works. Joining a network is the
       usual one; being asked for a page is the one that matters when the
       device came up in setup mode, where there is no station to join and a
       person is standing in front of it typing credentials. */
    if (awaiting_verify && (g_net == appnet::State::Connected || appweb::has_served())) {
      awaiting_verify = false;
      esp_ota_mark_app_valid_cancel_rollback();
      ESP_LOGW(TAG, "New image confirmed, rollback cancelled");
    }
    if (awaiting_verify && now > verify_deadline) {
      ESP_LOGE(TAG, "New image was never reached at all -- rebooting to roll back");
      esp_ota_mark_app_invalid_rollback_and_reboot();
    }

    /* Checked every minute; the network and openHAB lines are logged when they change, all three every 15 minutes:
       the same lines every minute filled the web interface's log, an hour of it. */
    if (now > next_stats) {
      next_stats = now + 60000000;
      const bool full = now > next_stats_full;
      if (full)
        next_stats_full = now + 15 * 60000000LL;
      char line[200];
      snprintf(line, sizeof(line), "net: %s%s%s", appnet::to_string(g_net), appnet::ip().empty() ? "" : " ",
               appnet::ip().c_str());
      if (full || last_net != line) {
        ESP_LOGI(TAG, "%s", line);
        last_net = line;
      }
      const appoh::Status oh = appoh::status();
      snprintf(line, sizeof(line), "openHAB: %s, %u/%u items, %u reconnects%s%s",
               oh.connected ? "connected" : "not connected", static_cast<unsigned>(oh.received),
               static_cast<unsigned>(oh.subscribed), static_cast<unsigned>(oh.reconnects),
               oh.last_error.empty() ? "" : ", last error: ", oh.last_error.c_str());
      if (full || last_oh != line) {
        ESP_LOGI(TAG, "%s", line);
        last_oh = line;
      }
      if (full)
        ESP_LOGI(TAG, "health: heap %u (min %u), psram free %u (largest block %u), boot: %s",
                 static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_INTERNAL)),
                 static_cast<unsigned>(heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL)),
                 static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_SPIRAM)),
                 static_cast<unsigned>(appcfg::largest_block(MALLOC_CAP_SPIRAM)), diagnostics::boot_reason());
      diagnostics::check_stacks();
    }

    vTaskDelay(pdMS_TO_TICKS(20));
  }
}
