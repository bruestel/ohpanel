/* S3 display backend for ESP32-S3-4848S040. */
#include "appdisplay/Display.h"
#include "appdisplay/CoverLoad.h"
#include "appdisplay/Engine.h"
#include "appdisplay/Format.h"
#include "appdisplay/Icons.h"
#include "appdisplay/Logo.h"
#include "appdisplay/S3Weather.h"
#include "appdisplay/S3Renderer.h"
#include "appdisplay/S3LVGLRenderer.h"
#include "appdisplay/S3Assets.h"
#include "appdisplay/DisplayS3Hardware.h"
#include "appdisplay/S3EngineSink.h"
#include "appdisplay/S3Buttons.h"
#include "appdisplay/S3Start.h"
#include "appdisplay/S3Update.h"
#include "appdisplay/S3Unseen.h"
#include "appdisplay/ButtonGesture.h"
#include "appoh/OpenHab.h"
#include "sound/Sound.h"
#include "nextion/Protocol.h"

#include <appfiles/Files.h>
#include <esp_log.h>
#include <esp_heap_caps.h>
#include <esp_timer.h>
#include <cJSON.h>
#include <lvgl.h>
#include <miniz.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include <freertos/task.h>
#include <algorithm>
#include <atomic>
#include <deque>
#include <cstdint>
#include <cstdlib>
#include <ctime>
#include <map>
#include <memory>
#include <string>
#include <utility>
#include <vector>

extern "C" {
extern const unsigned char display_manifest_json_z[], display_layout_json_z[];
extern const uint32_t display_manifest_json_z_size, display_manifest_json_size;
extern const uint32_t display_layout_json_z_size, display_layout_json_size;
extern const unsigned char weather_icons_json_z[];
extern const uint32_t weather_icons_json_z_size, weather_icons_json_size;
}

static std::unique_ptr<appdisplay::s3::S3Renderer> g_renderer;
static std::unique_ptr<appdisplay::s3::S3LVGLRenderer> g_lvgl_renderer;
static std::unique_ptr<appdisplay::s3::Package> g_assets;
static std::unique_ptr<appdisplay::Engine> g_engine;
static std::unique_ptr<appdisplay::s3::S3EngineSink> g_sink;
static std::unique_ptr<appdisplay::s3::S3Unseen> g_unseen;   // the other pages, for their pictures; null without the memory
static QueueHandle_t g_queue = nullptr;
static TaskHandle_t g_display_task_handle = nullptr;
static std::atomic<bool> g_states_lost{false};
static appdisplay::DisplaySettings g_settings;
static std::string g_language = "en";
static appdisplay::PanelStatus g_status;
static appdisplay::Hooks g_hooks;
static std::string g_design_version;

enum class JobKind : uint8_t { Config, Status, State, Start, Button, Relay, Options, Message, Cover, Memory };
struct Job {
    JobKind kind;
    std::string text;
    appdisplay::PanelStatus status;
    int index = 0;
    bool on = false;
    appdisplay::Gesture gesture = appdisplay::Gesture::Single;
    nextion::Message message;
    std::shared_ptr<appdisplay::Cover> cover;
};

// States only while there is room for the others besides: they are read from the cache again, but a lost start left the
// panel on its start page. The others wait for room, except for what the display's task tells itself.
static void post(Job *job) {
    constexpr UBaseType_t kKeepFree = 12;
    const bool state = job->kind == JobKind::State;
    const TickType_t wait = state || xTaskGetCurrentTaskHandle() == g_display_task_handle ? 0 : pdMS_TO_TICKS(3000);
    if (g_queue && !(state && uxQueueSpacesAvailable(g_queue) <= kKeepFree) && xQueueSend(g_queue, &job, wait) == pdPASS)
        return;
    if (state)
        g_states_lost = true;
    else
        ESP_LOGW("s3_display", "Queue full, dropping display job (kind %d)", static_cast<int>(job->kind));
    delete job;
}

static bool inflate_asset(const unsigned char *z, size_t z_size, size_t size, std::string &out) {
    out.assign(size, '\0');
    auto *inflator = static_cast<tinfl_decompressor *>(
        heap_caps_malloc(sizeof(tinfl_decompressor), MALLOC_CAP_DEFAULT));
    if (!inflator) {
        ESP_LOGE("s3_display", "Failed to allocate inflator");
        out.clear();
        return false;
    }
    size_t in_len = z_size, got = size;
    tinfl_init(inflator);
    const tinfl_status status = tinfl_decompress(
        inflator, z, &in_len, reinterpret_cast<uint8_t *>(out.data()),
        reinterpret_cast<uint8_t *>(out.data()), &got,
        TINFL_FLAG_PARSE_ZLIB_HEADER | TINFL_FLAG_COMPUTE_ADLER32 |
        TINFL_FLAG_USING_NON_WRAPPING_OUTPUT_BUF);
    heap_caps_free(inflator);
    if (status != TINFL_STATUS_DONE || got != size) {
        ESP_LOGE("s3_display", "Inflation failed status=%d got=%zu expected=%zu", status, got, size);
        out.clear();
        return false;
    }
    return true;
}

/* The items each page has asked for as it was drawn, as hashes: a change of one while another page is on show makes the
   page's kept picture an old one. */
static std::map<std::string, std::vector<size_t>> g_reads;
static bool g_reading = false;         // while a page is drawn: what else is asked for (what wakes the screen) is not on it
static std::string g_shown;            // the page on show (Engine::picture_key)
static bool g_shown_changed = false;   // ... not drawn yet
static std::string g_unseen_reads;     // the page drawn unseen, while it is
static bool g_unseen_changed = false;  // an item on it changed since it was begun

static void item_read(const std::string &item) {
    if (!g_engine || !g_reading)
        return;
    std::string page = g_unseen_reads.empty() ? g_engine->picture_key() : g_unseen_reads;
    if (page.empty() && (page = g_engine->going_to()).empty())
        return;
    std::vector<size_t> &items = g_reads[page];
    if (const size_t hash = std::hash<std::string>{}(item); std::find(items.begin(), items.end(), hash) == items.end())
        items.push_back(hash);
}

static void item_changed(const std::string &item) {
    const size_t hash = std::hash<std::string>{}(item);
    for (const auto &[page, items] : g_reads)
        if (std::find(items.begin(), items.end(), hash) != items.end()) {
            appdisplay::s3::display_stale(page);
            if (page == g_shown)
                g_shown_changed = true;
            if (g_unseen && page == g_unseen->page())
                g_unseen_changed = true;
        }
}

static void drain_sink_events() {
    if (!g_engine || !g_sink) return;
    const bool reading = std::exchange(g_reading, true);
    for (int guard = 0; guard < 8; ++guard) {
        std::vector<nextion::Message> msgs;
        g_sink->take_pending(msgs);
        if (msgs.empty()) break;
        for (const auto &msg : msgs) {
            ESP_LOGD("s3_sink", "Draining event to engine");
            g_engine->on_message(msg);
        }
    }
    g_reading = reading;
}

static std::string base_component(const std::string &page, const std::string &full) {
    const std::string prefix = page + "_";
    return full.rfind(prefix, 0) == 0 ? full.substr(prefix.size()) : full;
}

// The Engine consumes a JSON nspanelevent payload. The component field in
// the payload is the component name, not the numeric Nextion component ID.
static void send_touch_event(const std::string &page, const std::string &component,
                             const std::string &value) {
    if (!g_renderer) return;

    cJSON *json = cJSON_CreateObject();
    if (!json) return;
    cJSON_AddStringToObject(json, "page", page.c_str());
    cJSON_AddStringToObject(json, "component", component.c_str());
    cJSON_AddStringToObject(json, "value", value.c_str());
    char *encoded = cJSON_PrintUnformatted(json);
    if (encoded) {
        nextion::Message msg{};
        msg.kind = nextion::Message::Kind::Event;
        msg.name = "nspanelevent";
        msg.page = 0; // Page name is provided in JSON.
        msg.component = 0; // Component name is provided in JSON.
        msg.press = (value == "press");
        msg.text = encoded;
        cJSON_free(encoded);
        post(new Job{JobKind::Message, {}, {}, 0, false,
                     appdisplay::Gesture::Single, std::move(msg)});
        ESP_LOGD("s3_display", "TOUCH_EVENT page=%s component=%s", page.c_str(), component.c_str());
    }
    cJSON_Delete(json);
}

static std::atomic<int> g_updating{-1};       // appdisplay::updating, or a picture of one's own being saved
static std::atomic<bool> g_saving{false};     // it is the latter
static SemaphoreHandle_t g_update_shown = nullptr;
static std::deque<Job *> g_later;             // came meanwhile, for when it failed

// A firmware comes: its picture alone until the restart, or until it failed. Or a background is being saved.
static void show_update() {
    using namespace appdisplay::s3;
    for (int i = 0; i < 50 && !display_resting(); i++)
        vTaskDelay(pdMS_TO_TICKS(20));
    if (!display_framebuffer_lock()) {
        xSemaphoreGive(g_update_shown);
        return;
    }
    S3Update update(*g_lvgl_renderer, display_layer(), g_language, g_saving);
    display_draw_now();
    const bool still = display_still(update.kBarY), dark = !still && g_saving;
    if (dark)
        display_dark(true);
    xSemaphoreGive(g_update_shown);
    for (int shown = 0, percent; (percent = g_updating) >= 0;) {
        constexpr int kErasing = 35;   // its part of the time, in percent: before the first byte comes
        const int done = g_saving ? percent : (display_still_erased() * kErasing + percent * (100 - kErasing)) / 100;
        if (const int to = update.kBarW * done / 100; still && to > shown) {
            display_still_bar(shown, to, update.kBarColour);
            shown = to;
        }
        Job *job = nullptr;
        if (xQueueReceive(g_queue, &job, pdMS_TO_TICKS(100)) != pdPASS || !job)
            continue;
        if (job->kind == JobKind::State) {
            g_states_lost = true;
            delete job;
        } else {
            g_later.push_back(job);
        }
    }
    display_touch_drop();
    display_still_end();
    update.remove();
    if (dark)
        display_dark(false);
    display_framebuffer_unlock();
}

static void display_task(void *) {
    g_settings = appdisplay::display_settings(nullptr);
    lv_obj_t *screen = appdisplay::s3::display_screen();
    if (!screen) {
        ESP_LOGE("s3_display", "LVGL display screen is unavailable");
        vTaskDelete(nullptr);
        return;
    }
    g_lvgl_renderer = std::make_unique<appdisplay::s3::S3LVGLRenderer>(*g_renderer, screen);
    g_sink = std::make_unique<appdisplay::s3::S3EngineSink>(
        g_renderer.get(), g_lvgl_renderer.get());

    appdisplay::Callbacks cb;
    cb.state = [](const std::string &item, appoh::ItemState &out) { item_read(item); return appoh::state(item, out); };
    cb.command = [](const std::string &item, const std::string &command) { item_changed(item); appoh::send_command(item, command); };
    cb.request = [](const std::string &item, const std::string &command) { appoh::send_request(item, command); };
    cb.secret_command = [](const std::string &item, const std::string &command) { appoh::send_command(item, command, true); };
    cb.update = [](const std::string &item, const std::string &state) { appoh::send_state(item, state); };
    cb.relay = [](int index, bool on) {
        if (g_hooks.relay) g_hooks.relay(index, on);
    };
    cb.restart = [] {
        if (g_hooks.restart) g_hooks.restart();
    };
    cb.sound = [](const std::string &tone, int volume) {
        if (g_hooks.sound) g_hooks.sound(tone, volume);
    };
    cb.options = [](const std::string &item, std::vector<appoh::Option> &out, bool refresh) { item_read(item); return appoh::options(item, out, refresh); };
    cb.expect = [](const std::string &item, const std::string &state) { appoh::expect(item, state); item_changed(item); };   // what openHAB says then is no change any more
    cb.limits = [](const std::string &item, appoh::Limits &out) { return appoh::limits(item, out); };
    cb.members = [](const std::string &group, std::vector<appoh::Member> &out, bool refresh) {
        const bool known = appoh::members(group, out, refresh);
        item_read(group);
        if (!known && g_unseen && !g_unseen_reads.empty())
            g_unseen->not_known(group);
        for (const appoh::Member &m : out)
            item_read(m.name);
        return known;
    };
    cb.metadata = [](const std::string &item, std::map<std::string, appoh::Metadata> &out, bool refresh) { return appoh::metadata(item, out, refresh); };
    cb.remember = [](const std::string &key, int value) {
        if (g_hooks.remember) g_hooks.remember(key, value);
    };
    cb.label = [](const std::string &item, std::string &out, int max_age_s) { return appoh::label(item, out, max_age_s); };
    cb.category = [](const std::string &item, std::string &out) { return appoh::category(item, out); };
    cb.cover = [](const std::string &source, int size, int scale, int radius, appdisplay::Reveal reveal, int fit_w, int fit_h) {
        g_lvgl_renderer->trim_images(0);
        const size_t bytes = static_cast<size_t>(fit_w > 0 ? fit_w * fit_h : size * size) * 3;
        appdisplay::s3::display_make_room();
        // the new one and enough for the pages beside to stay (a progressive cover's decoder takes up to 700 KB more), else the one before goes
        if (heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < bytes + (fit_w > 0 ? 896 : 1408) * 1024) {
            g_engine->photo_before_done();
            g_lvgl_renderer->trim_images(0);
        }
        appdisplay::cover_load(source, size, scale, radius, reveal, fit_w, fit_h);
    };
    cb.picture = [](int x, int y, const std::shared_ptr<appdisplay::Cover> &cover) {
        g_lvgl_renderer->immediate_cover(static_cast<int16_t>(x), static_cast<int16_t>(y), cover);
    };
    cb.picture_waits = [](int x, int y, bool on) {
        g_lvgl_renderer->picture_waits(static_cast<int16_t>(x), static_cast<int16_t>(y),
                                       on ? static_cast<uint16_t>(g_engine->screen_buttons().text) : 0, on);
    };
    appdisplay::cover_begin([](const std::string &source, std::shared_ptr<appdisplay::Cover> cover) {
        Job *job = new Job{JobKind::Cover, source, {}};
        job->cover = std::move(cover);
        post(job);
    });
    cb.system = [] {
        appdisplay::SystemInfo i = g_hooks.system ? g_hooks.system() : appdisplay::SystemInfo{};
        appdisplay::DeviceInfo d;
        if (appdisplay::display_info(d)) {
            i.display_model = d.model;
            i.display_firmware = d.firmware;
        }
        const appdisplay::DesignCheck c = appdisplay::design_check();
        i.display_outdated = c.known && !c.current();
        i.display_design = c.known ? c.actual : "";
        return i;
    };
    g_engine = std::make_unique<appdisplay::Engine>(*g_sink, cb);
    g_engine->set_relay_count(appcfg::connector().relays);

    std::string manifest_json, weather_json;
    if (!inflate_asset(display_manifest_json_z, display_manifest_json_z_size,
                       display_manifest_json_size, manifest_json) ||
        !inflate_asset(weather_icons_json_z, weather_icons_json_z_size,
                       weather_icons_json_size, weather_json)) {
        ESP_LOGE("s3_display", "Failed to inflate Engine design assets");
    }
    if (!appdisplay::s3::display_framebuffer_lock()) {
        ESP_LOGE("s3_display", "Failed to lock the display for initial rendering");
        vTaskDelete(nullptr);
        return;
    }
    if (!g_engine->load_design(manifest_json.c_str(), weather_json.c_str())) {
        ESP_LOGE("s3_display", "Failed to load design into Engine");
    }
    ESP_LOGD("s3_display", "Engine design loaded (manifest=%zu weather=%zu)",
             manifest_json.size(), weather_json.size());
    g_engine->link_down();
    g_engine->link_up();
    drain_sink_events();
    g_lvgl_renderer->sync();
    appdisplay::s3::display_present();
    appdisplay::s3::display_framebuffer_unlock();

    // what is laid out anew: the page on show or the one drawn unseen
    appdisplay::s3::S3Renderer *onto = g_renderer.get();
    appdisplay::Engine *onto_engine = g_engine.get();
    const auto place = [&onto_engine](const std::string &page, const appdisplay::s3::LayoutObject &o) {   // told to the engine
        const bool tile = page == "buttons" && o.name.starts_with("tile");
        if (tile && o.name.ends_with("_center"))
            return;   // the engine's is where a logo goes (below), not the icon's
        onto_engine->place_box(page, o.name, o.x, o.y, o.w, o.h);
        if (tile && o.name.ends_with("_pic")) {   // a station's logo: over its name (android FavoritesPage.kt)
            const float t = o.w - 2 * o.inset, s = std::max(480.0f / 450, t / 96), h = t - 44 * s;
            onto_engine->place_box(page, o.name.substr(0, o.name.size() - 3) + "center", std::lround(o.x + o.inset + 6 * s),
                                std::lround(o.y + o.inset + 0.40f * t - h / 2), std::lround(t - 12 * s), std::lround(h));
        }
    };
    appdisplay::Engine::on_arrange([&](const std::string &page, int count, bool spread) {
        onto->arrange(page, count, spread, place);
    });

    const auto unseen = [&](const std::string &page, const auto &what) {
        onto = &g_unseen->renderer();
        onto_engine = &g_unseen->engine();
        const bool reading = std::exchange(g_reading, !page.empty());
        g_unseen_reads = page;
        what();
        g_unseen_reads.clear();
        g_reading = reading;
        onto = g_renderer.get();
        onto_engine = g_engine.get();
    };

    // the pages as high as home's relay buttons leave them, before a configuration is drawn
    int laid_home = 0, laid_others = 0;
    const auto lay_out = [&](const std::string &config) {
        int home = 0, others = 0;
        g_engine->rooms_of(config, home, others);
        if (home == laid_home && others == laid_others)
            return;
        laid_home = home, laid_others = others;
        const auto lay = [&] {
            int tiles = 8;
            onto->lay_out(home, others, [&](const std::string &page, const appdisplay::s3::LayoutObject &o) {
                place(page, o);
                if (page == "buttons" && o.name == "tile12_pic" && o.y + o.h + 20 <= 480 - others)
                    tiles = 12;   // the third row fits over the page dots
            });
            onto_engine->lay_out(others, tiles);
        };
        lay();
        if (g_unseen)
            unseen("", lay);
    };

    // the background picture of one's own (display.background_picture, "background_dim")
    const auto own_background = [&](const std::string &config) {
        cJSON *root = cJSON_ParseWithLength(config.data(), config.size());
        const cJSON *display = cJSON_GetObjectItem(root, "display");
        const char *id = cJSON_GetStringValue(cJSON_GetObjectItem(display, "background_picture"));
        const cJSON *dim = cJSON_GetObjectItem(display, "background_dim");
        for (auto *renderer : {g_renderer.get(), g_unseen ? &g_unseen->renderer() : nullptr})
            if (renderer)
                renderer->set_own_background(id ? id : "", cJSON_IsNumber(dim) ? dim->valueint : 0);
        const cJSON *moving = cJSON_GetObjectItem(display, "weather_animation");
        appdisplay::s3::weather_speed(cJSON_IsNumber(moving) ? moving->valueint : 15);
        const char *language = cJSON_GetStringValue(cJSON_GetObjectItem(display, "language"));   // the start's words
        g_language = language ? language : "en";
        g_settings = appdisplay::display_settings(display);
        cJSON_Delete(root);
    };

    appfiles::on_short([] { post(new Job{JobKind::Memory}); });
    appfiles::on_write([](int percent) {
        g_saving = true;
        appdisplay::updating(percent);
        if (percent < 0)
            g_saving = false;
    });

    // home's relay buttons on the screen, on the page itself drawn over them
    appdisplay::s3::S3Buttons buttons(*g_lvgl_renderer, appdisplay::s3::display_layer());
    appdisplay::s3::S3Start start(*g_lvgl_renderer, appdisplay::s3::display_layer());
    appdisplay::s3::S3Presses presses[appdisplay::Engine::ScreenButtons::kCount];
    struct { bool set = false, on = false, was = false; int64_t until = 0; } asked[appdisplay::Engine::ScreenButtons::kCount];
    int button = -1;           // the one the finger is on
    const auto pressed_as = [&](int index, appdisplay::Gesture gesture, int64_t now) {
        using appdisplay::Gesture;
        if (gesture == Gesture::None)
            return;
        const auto before = g_engine->screen_buttons().button[index];
        g_engine->hardware_gesture(index, gesture);
        // on or off at once, not only when openHAB says so
        if (gesture == Gesture::Single && before.toggles) {
            const bool shown_on = asked[index].set ? asked[index].on : before.on;
            asked[index] = {true, !shown_on, before.on, now + 3000};
        }
    };
    if (lv_obj_t *const on = appdisplay::s3::display_framebuffer_lock() ? appdisplay::s3::display_unseen(false) : nullptr) {
        g_unseen = std::make_unique<appdisplay::s3::S3Unseen>(
            *g_engine, *g_renderer, *g_lvgl_renderer, cb,
            [&](appdisplay::Engine &engine, std::array<std::string, 2> &states) {
                auto what = engine.screen_buttons();
                for (int i = 0; i < what.kCount; i++) {
                    if (asked[i].set)
                        what.button[i].on = asked[i].on;
                    states[i] = engine.on_off(what.button[i].on);
                }
                return what;
            },
            on, appdisplay::s3::display_unseen(true));
        g_unseen->engine().set_relay_count(appcfg::connector().relays);
        g_unseen->engine().load_design(manifest_json.c_str(), weather_json.c_str());
    }
    appdisplay::s3::display_framebuffer_unlock();
    manifest_json = weather_json = {};

    std::string buttons_on;   // the page last noted as showing them
    const auto draw_buttons = [&](int64_t now) {
        if (!g_engine->going_to().empty())
            return;   // the next page is on its way
        auto what = g_engine->screen_buttons();
        const bool here = g_engine->screen_buttons_here(what);
        if (here && !g_shown.empty() && buttons_on != g_shown) {   // they are in its picture too
            buttons_on = g_shown;
            g_reading = true;
            g_engine->screen_buttons();
            g_reading = false;
        }
        std::array<std::string, 2> states;
        for (int i = 0; i < what.kCount; i++) {
            auto &a = asked[i];
            if (a.set && (what.button[i].on == a.on || what.button[i].on != a.was || now > a.until))
                a.set = false;
            if (a.set)
                what.button[i].on = a.on;
            states[i] = g_engine->on_off(what.button[i].on);
        }
        appdisplay::s3::display_stand(here && what.everywhere ? what.room() : 0);
        buttons.show(what, here, states);
    };

    bool pressed_before = false;
    bool pressed_shown = false, press_due = false;   // a touch area shown as pressed; once its page is drawn
    appdisplay::s3::TouchEvent press_area;
    int64_t clean_from = 0;       // from when on the picture of the page has nothing pressed on it any more
    int64_t change_ms = 0;        // when the page on show was last drawn anew, in part or whole
    bool keep_due = false;        // since then its picture was not kept
    uint32_t drawn_revision = 0, animated = 0;   // the renderer's as last drawn; so much of it since only an icon's frames
    time_t minute = 0;
    int day = -1;
    const auto press_end = [&](int64_t now) {
        if (!pressed_shown)
            return;
        pressed_shown = press_due = false;
        g_lvgl_renderer->press_end();
        clean_from = now + 50;
    };
    int16_t down_x = 0, down_y = 0;
    int16_t last_x = 0, last_y = 0;
    int max_motion_x = 0, max_motion_y = 0;
    std::string down_component, down_page;
    int slide = 0;   // a swipe asked for a page: from where it comes, and until when it still counts as its
    int64_t slide_until = 0;
    std::string &shown = g_shown;   // the page on show, to keep its picture as it goes
    shown = g_engine->picture_key();
    bool pulling = false;      // the page moves with the finger: all else on the display rests
    bool pull_tried = false;   // once a touch
    int pull_far = 0;          // how far it was pulled at most, the finger to the right (+) or left (-)
    int64_t down_ms = 0;
    appdisplay::s3::S3Renderer::Drag drag;           // what follows the finger instead of the page: a slider, the wheel
    bool drag_sure = false;    // an upright slider: only once the finger moves along it or rests, across is a swipe
    bool drag_told = true;     // the engine knows where the finger is
    std::string pull_right, pull_left;               // the pages beside it
    std::string pull_none;                           // the one of them that cannot be drawn now: not again and again
    std::string swiped_from;                         // a page pulled in: touches wait until the engine is on it too,
    int64_t swiped_until = 0;                        // they are meant for it (at most so long)
    g_engine->release_wait(0);                       // what is told as a release here ended no swipe
    std::string dots_page;   // whose dots the renderer has
    int64_t touched_ms = 0;  // the last touch, or another page
    bool no_icon = false;   // at the last turn: a picture of the page lacks its weather icon
    int64_t weather_ms = 0;  // until when its weather icon was not there: the page on show is kept with it
    bool start_asked = false;
    uint32_t relays_on = g_engine->relays_on();
    /* The pages a swipe may bring from here are drawn unseen (S3Unseen), and again as soon as something on them changes:
       nobody at the panel, nothing else to do. One that changes all the time less and less often. */
    struct Drawn { int64_t at = 0; int pause = 0; };
    std::map<std::string, Drawn> drawn_unseen;
    int64_t looked_ms = 0;
    constexpr int UNSEEN_REST = 250, UNSEEN_LOOK = 200, UNSEEN_PAUSE = 2000, UNSEEN_NEAR = 10000, UNSEEN_FAR = 60000, UNSEEN_TURN = 150, UNSEEN_SOON = 50;
    constexpr size_t LINKS_FREE = 1400 * 1024;
    int64_t pressed_ms = -10000;   // a finger came down on press_area
    bool none_yet = false;   // there is no picture at all of the page being drawn
    bool near_unseen = false;   // the one found is a swipe away
    const auto next_unseen = [&](int64_t now) -> std::string {
        if (shown.empty() && start_asked)
            return "";   // something lies over the page
        const std::string from = shown.empty() ? g_engine->start_key() : shown;
        size_t near = 0, links = 0;
        const std::vector<std::string> pages = g_engine->around(from, near, links);
        // first those there is no picture of at all; while the panel starts they alone, its states come first
        for (size_t n = 0; n < (start_asked ? 2 : 1) * pages.size(); n++) {
            const size_t i = n % pages.size();
            if (appdisplay::s3::display_has(pages[i]) || (n < pages.size() && appdisplay::s3::display_kept(pages[i])))
                continue;
            // where the tiles lead: only with memory to spare, so that none pushes out another
            if (i >= links && heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < LINKS_FREE)
                continue;
            Drawn &d = drawn_unseen[pages[i]];
            if (d.at && now - d.at < std::min(d.pause, i < near ? UNSEEN_NEAR : UNSEEN_FAR))
                continue;
            d.pause = d.at && now - d.at < 2 * d.pause + 1000 ? std::min(d.pause * 2, UNSEEN_FAR) : i < links ? UNSEEN_PAUSE : UNSEEN_FAR;
            d.at = now;
            near_unseen = i < near;
            return pages[i];
        }
        return "";
    };
    constexpr int KEEP_REST = 300, DRAWN_MS = 60, WEATHER_REST = 100;
    constexpr int PULL_START = 16, PULL_BACK = 40;   // so far sideways it starts; so far back again: not wanted
    constexpr int FLICK = 50, FLICK_MS = 300;        // a short quick one brings the page too
    constexpr int TAP_TOLERANCE = 25;
    constexpr int DRAG_START = 8, DRAG_REST_MS = 200;
    constexpr int SWIPE_THRESHOLD = 100;

    const auto tell = [](const char *name, int value) {
        nextion::Message msg{};
        msg.kind = nextion::Message::Kind::Value;
        msg.name = name;
        msg.value = value;
        g_engine->on_message(msg);
    };

    for (;;) {
        if (g_updating >= 0)
            show_update();
        Job *job = nullptr;
        if (!g_later.empty()) {
            job = g_later.front();
            g_later.pop_front();
        } else   // while a page moves a short wait: as soon as it is in its place the page itself is drawn
            xQueueReceive(g_queue, &job, pdMS_TO_TICKS(appdisplay::s3::display_moving() || (g_unseen && !g_unseen->page().empty()) ? 5 : 50));
        if (!appdisplay::s3::display_framebuffer_lock()) {
            if (job && job->kind == JobKind::State)
                g_states_lost = true;
            delete job;
            continue;
        }
        if (job) {
            g_reading = true;
            switch (job->kind) {
                case JobKind::Memory:
                    g_engine->photo_before_done();
                    g_lvgl_renderer->trim_images(0);
                    appdisplay::s3::display_make_room();
                    break;
                case JobKind::Config:
                    lay_out(job->text);
                    own_background(job->text);
                    g_reads.clear();
                    buttons_on.clear();
                    drawn_unseen.clear();
                    g_engine->set_config(job->text);
                    if (g_unseen)
                        unseen("", [&] {
                            g_unseen->drop();
                            g_unseen->engine().set_config(job->text);
                            g_unseen->engine().start();
                        });
                    appdisplay::s3::display_forget();
                    appdisplay::s3::display_dots_forget();
                    break;
                case JobKind::Status:
                    if (const auto &to = job->status; to.wifi != g_status.wifi || to.openhab != g_status.openhab ||
                                                      to.ip != g_status.ip || to.ipv6 != g_status.ipv6) {
                        appdisplay::s3::display_stale("");   // home's icon, the panel's own pages
                        g_shown_changed = g_unseen_changed = true;
                    }
                    g_status = std::move(job->status);
                    g_engine->set_status(g_status);
                    if (g_unseen && g_unseen->engine().configured()) {
                        appdisplay::PanelStatus status = g_status;
                        status.setup = false;
                        g_unseen->engine().set_status(status);
                    }
                    break;
                case JobKind::State: item_changed(job->text); g_engine->on_state(job->text); break;
                case JobKind::Start: g_engine->start(); start_asked = true; break;
                case JobKind::Button: g_engine->hardware_gesture(job->index, job->gesture); break;
                case JobKind::Relay:
                    g_engine->set_relay(job->index, job->on);
                    break;
                case JobKind::Options:
                    item_changed(job->text);
                    g_engine->on_options(job->text);
                    for (auto &[page, drawn] : drawn_unseen)   // a group's page without its members: now it can be drawn
                        if (g_engine->group_of(page) == job->text)
                            drawn = {};
                    pull_none.clear();
                    break;
                case JobKind::Cover: g_engine->on_cover(job->text, std::move(job->cover)); g_shown_changed = true; break;
                case JobKind::Message: g_engine->on_message(job->message); break;
            }
            g_reading = false;
            delete job;
        }

        if (const uint32_t on = g_engine->relays_on(); on != relays_on) {   // switched here or there, by an item too
            relays_on = on;
            appdisplay::s3::display_stale("");
            g_shown_changed = g_unseen_changed = true;
        }

        const int64_t now_ms = esp_timer_get_time() / 1000;
        g_engine->clock(now_ms);
        const time_t now_s = time(nullptr);
        g_engine->tick(now_s);
        if (now_s / 60 != minute) {   // home's clock; at midnight what is due tomorrow
            minute = now_s / 60;
            tm t{};
            localtime_r(&now_s, &t);
            const char *page = t.tm_yday != day ? "" : "home#0";
            day = t.tm_yday;
            appdisplay::s3::display_stale(page);
            g_shown_changed |= !*page || shown == page;
            g_unseen_changed = true;
        }
        if (!appdisplay::s3::display_moving()) {
            const uint32_t before = g_renderer->revision();
            g_engine->animate(now_ms);
            animated += g_renderer->revision() - before;
        }
        g_engine->idle(now_ms);
        appdisplay::s3::display_log_late();

        // a page asked for: its last picture at once, the page itself takes some hundred milliseconds
        // -- without one a ring turns on the tile if it takes longer
        if (const std::string going = g_engine->going_to(); going.empty() || going == shown) {
            appdisplay::s3::display_busy("");
        } else if (!appdisplay::s3::display_jump(going, now_ms < slide_until ? slide : 0)) {
            const bool tapped = now_ms >= slide_until && now_ms - pressed_ms < 2000;
            appdisplay::s3::display_busy(going, tapped ? press_area.area_x + press_area.area_w / 2 : 240,
                                         tapped ? press_area.area_y + press_area.area_h / 2 : 240);
        }

        if (uxQueueMessagesWaiting(g_queue) == 0 && g_states_lost.exchange(false)) {
            ESP_LOGW("s3_display", "States arrived faster than the display queue; redrawing from the state cache");
            g_engine->redraw_states();
            appdisplay::s3::display_stale("");
            g_shown_changed = g_unseen_changed = true;
        }

        int16_t touch_x = 0, touch_y = 0;
        bool touch_pressed = false;
        int64_t touch_ms = 0;
        while (swiped_from.empty() &&
               appdisplay::s3::display_get_touch(&touch_x, &touch_y, &touch_pressed, &touch_ms)) {
            touched_ms = now_ms;
            // Driver reports (raw_y, 480-raw_x). Reverse the transform
            // to match the renderer's geometry (verified by hit-test logs).
            const int16_t hit_x = static_cast<int16_t>(480 - touch_y);
            const int16_t hit_y = touch_x;

            if (touch_pressed && !pressed_before && button < 0 && !g_sink->sendxy_on() && !g_engine->asleep()) {
                // not home's while the page after it still glides in
                button = g_engine->screen_buttons_here(g_engine->screen_buttons()) && g_engine->going_to().empty()
                             ? buttons.at(hit_x, hit_y) : -1;
                if (button >= 0) {
                    down_x = last_x = touch_x;
                    down_y = last_y = touch_y;
                    down_ms = touch_ms;
                    nextion::Message at{};   // someone is at the panel
                    at.kind = nextion::Message::Kind::Point;
                    at.x = hit_x;
                    at.y = hit_y;
                    at.press = true;
                    g_engine->on_message(at);
                    presses[button].down(touch_ms);
                    buttons.press(button, true);
                    continue;
                }
            }
            if (button >= 0) {
                auto &p = presses[button];
                if (!touch_pressed) {
                    if (!p.held())
                        g_engine->touch_tone();
                    clean_from = now_ms + 260;   // it springs back
                    pressed_as(button, p.up(touch_ms, g_engine->button_wants(button).presses > 1), now_ms);
                } else {
                    last_x = touch_x;
                    last_y = touch_y;
                    const int pull = std::abs(down_y - touch_y), across = std::abs(touch_x - down_x);
                    if (p.held() || (pull <= PULL_START && across <= TAP_TOLERANCE))
                        continue;
                    // the finger moves on: no press, but it may pull the page
                    p.cancel();
                    pressed_before = true;
                    max_motion_x = across;
                    max_motion_y = pull;
                    pull_tried = false;
                    drag = {};
                    down_component.clear();
                    down_page = g_renderer->current_page();
                    appdisplay::s3::display_touched();
                }
                buttons.press(button, false);
                button = -1;
                continue;
            }

            if (g_sink && g_sink->sendxy_on()) {
                // sendxy=1 active: report touch transitions as raw Point messages,
                // exactly as a Nextion display does. The confirmation screen relies
                // on these (Engine::confirm_touch) since its buttons are immediate
                // draws, not layout objects hit-testable here.
                if (touch_pressed && !pressed_before) {
                    nextion::Message msg{};
                    msg.kind = nextion::Message::Kind::Point;
                    msg.x = hit_x;
                    msg.y = hit_y;
                    msg.press = true;
                    post(new Job{JobKind::Message, {}, {}, 0, false,
                                 appdisplay::Gesture::Single, std::move(msg)});
                } else if (!touch_pressed && pressed_before) {
                    // Release may report stale/zero coordinates; use the last sample
                    // taken while the finger was pressed.
                    const int16_t release_x = static_cast<int16_t>(480 - last_y);
                    const int16_t release_y = last_x;
                    nextion::Message msg{};
                    msg.kind = nextion::Message::Kind::Point;
                    msg.x = release_x;
                    msg.y = release_y;
                    msg.press = false;
                    post(new Job{JobKind::Message, {}, {}, 0, false,
                                 appdisplay::Gesture::Single, std::move(msg)});
                }
                pressed_before = touch_pressed;
                if (touch_pressed) {
                    last_x = touch_x;
                    last_y = touch_y;
                }
            } else {
                if (touch_pressed && !pressed_before) {
                    pressed_before = true;
                    down_x = last_x = touch_x;
                    down_y = last_y = touch_y;
                    max_motion_x = max_motion_y = 0;
                    pull_tried = false;
                    down_ms = touch_ms;
                    appdisplay::s3::display_touched();
                    down_component.clear();
                    down_page = g_renderer->current_page();
                    // someone is at the panel: it wakes the dark or dimmed screen wherever the finger is
                    nextion::Message at{};
                    at.kind = nextion::Message::Kind::Point;
                    at.x = hit_x;
                    at.y = hit_y;
                    at.press = true;
                    g_engine->on_message(at);

                    drag = g_renderer->drag_at(hit_x, hit_y);
                    drag_sure = !drag.upright;
                    drag_told = false;
                    if (!drag.object.empty())
                        continue;

                    appdisplay::s3::TouchEvent ev{};
                    ev.type = appdisplay::s3::TouchEvent::Type::Press;
                    ev.x = hit_x;
                    ev.y = hit_y;
                    if (g_renderer->hit_test(hit_x, hit_y, ev)) {
                        down_component = base_component(down_page, ev.component);
                        g_renderer->handle_touch(ev);
                        press_area = ev;
                        pressed_shown = press_due = true;
                        pressed_ms = now_ms;
                        ESP_LOGD("s3_display", "TOUCH_DOWN renderer=(%d,%d) component=%s page=%s",
                                 hit_x, hit_y, down_component.c_str(), down_page.c_str());
                    } else {
                        ESP_LOGD("s3_display", "TOUCH_DOWN renderer=(%d,%d) NO HIT page=%s",
                                 hit_x, hit_y, down_page.c_str());
                    }
                } else if (touch_pressed && pressed_before) {
                    last_x = touch_x;
                    last_y = touch_y;
                    max_motion_x = std::max(max_motion_x, std::abs(static_cast<int>(touch_x) - down_x));
                    max_motion_y = std::max(max_motion_y, std::abs(static_cast<int>(touch_y) - down_y));
                    const int pull = down_y - touch_y, across = touch_x - down_x;   // dx and dy below
                    if (std::abs(pull) > PULL_START / 2 || std::abs(across) > TAP_TOLERANCE)
                        press_end(now_ms);   // no tap any more, or the page is about to move
                    if (!drag.object.empty()) {
                        drag_told = false;
                        if (!drag_sure && std::abs(pull) > PULL_START && std::abs(pull) > std::abs(across) * 3 / 2)
                            drag = {};
                        else if (std::abs(across) > DRAG_START)
                            drag_sure = true;
                        if (!drag.object.empty())
                            continue;
                    }
                    if (!pull_tried && std::abs(pull) > PULL_START && std::abs(pull) > std::abs(across) * 3 / 2) {
                        pull_tried = true;
                        pull_far = pull;
                        if (g_renderer->current_page() == down_page) {
                            pull_none.clear();
                            pull_right = g_engine->beside(true);
                            pull_left = g_engine->beside(false);
                            pulling = appdisplay::s3::display_follow(hit_x, pull_right, pull_left);
                            pull_tried = pulling || !appdisplay::s3::display_moving();   // the one before still glides
                        }
                    } else if (!pull_tried && std::abs(across) > TAP_TOLERANCE) {
                        pull_tried = true;   // up or down
                    }
                    if ((pull > 0) != (pull_far > 0) || std::abs(pull) > std::abs(pull_far))
                        pull_far = pull;
                } else if (!touch_pressed && pressed_before) {
                    press_end(now_ms);
                    // The coordinates returned on release may be stale/zero.
                    // Use the last sample obtained while the finger was pressed.
                    if (!drag.object.empty()) {
                        if (g_renderer->current_page() == down_page)
                            tell(drag.up, g_renderer->drag_to(drag, 480 - last_y, last_x));
                        drag = {};
                        pressed_before = false;
                        down_page.clear();
                        continue;
                    }
                    const int transformed_dx = static_cast<int>(last_x) - down_x;
                    const int transformed_dy = static_cast<int>(last_y) - down_y;
                    const int dx = -transformed_dy;
                    const int dy = transformed_dx;
                    bool swipe = (std::abs(dx) > SWIPE_THRESHOLD ||
                                  std::abs(dy) > SWIPE_THRESHOLD);
                    const bool pulled = pulling;
                    if (pulling) {
                        pulling = false;
                        swipe = (std::abs(dx) > SWIPE_THRESHOLD || (std::abs(dx) > FLICK && touch_ms - down_ms < FLICK_MS)) &&
                                std::abs(pull_far - dx) < PULL_BACK && !(dx > 0 ? pull_left : pull_right).empty() &&
                                g_renderer->current_page() == down_page;
                        appdisplay::s3::display_let_go(!swipe ? 0 : dx > 0 ? -1 : 1);
                    }
                    const bool tap = (max_motion_x <= TAP_TOLERANCE &&
                                      max_motion_y <= TAP_TOLERANCE);

                    if (g_renderer->current_page() != down_page) {
                        ESP_LOGD("s3_display", "TOUCH_CANCEL page changed from %s to %s",
                                 down_page.c_str(), g_renderer->current_page().c_str());
                    } else if (swipe) {
                        const char *direction = pulled || std::abs(dx) > std::abs(dy)
                            ? (dx > 0 ? "right" : "left")
                            : (dy > 0 ? "down" : "up");
                        ESP_LOGD("s3_display", "SWIPE dx=%d dy=%d direction=%s page=%s",
                                 dx, dy, direction, down_page.c_str());
                        if (pulled) {   // told while it glides on: drawn once it is in its place
                            swiped_from = g_engine->picture_key();
                            swiped_until = now_ms + 500;
                        }
                        send_touch_event(down_page, "swipe", direction);
                        // the page it brings slides in from where the finger came
                        slide = pulled || std::abs(dx) > std::abs(dy) ? (dx > 0 ? -1 : 1) : 0;
                        slide_until = now_ms + 1000;
                    } else if (tap && !pulled && !down_component.empty()) {
                        const int16_t release_x = static_cast<int16_t>(480 - last_y);
                        const int16_t release_y = last_x;
                        appdisplay::s3::TouchEvent ev{};
                        ev.type = appdisplay::s3::TouchEvent::Type::Release;
                        ev.x = release_x;
                        ev.y = release_y;
                        const bool found = g_renderer->hit_test(release_x, release_y, ev);
                        const std::string up_component = found
                            ? base_component(down_page, ev.component) : std::string{};
                        if (found && up_component == down_component) {
                            ESP_LOGD("s3_display", "BUTTON_CLICK component=%s renderer=(%d,%d)",
                                     down_component.c_str(), release_x, release_y);
                            g_renderer->handle_touch(ev);
                            if (down_page == "keypad" && down_component == "key")
                                g_sink->keypad_key(ev.name);
                            if (down_page == "keypad" && down_component.starts_with("button")) {
                                g_engine->touch_tone();
                                send_touch_event(down_page, down_component, g_sink->keypad_take());
                            } else
                                send_touch_event(down_page, down_component, "release");
                        } else {
                            ESP_LOGD("s3_display", "BUTTON_CANCEL down=%s up=%s",
                                     down_component.c_str(), up_component.c_str());
                        }
                    } else {
                        ESP_LOGD("s3_display", "GESTURE_CANCELLED dx=%d dy=%d component=%s",
                                 dx, dy, down_component.c_str());
                    }
                    pressed_before = false;
                    down_component.clear();
                    down_page.clear();
                }
            }
        }

        for (int i = 0; i < appdisplay::Engine::ScreenButtons::kCount; i++)
            if (const auto gesture = presses[i].wait(now_ms); gesture != appdisplay::Gesture::None) {
                if (gesture == appdisplay::Gesture::Hold)
                    g_engine->touch_tone();
                pressed_as(i, gesture, now_ms);
            }

        if (!drag.object.empty()) {   // once a turn, however many touches came
            if (!pressed_before || g_renderer->current_page() != down_page) {
                drag = {};   // another page: the finger does nothing on it
                g_engine->finger_lost();
            } else if (!drag_told && (drag_sure || now_ms - down_ms > DRAG_REST_MS)) {
                drag_sure = drag_told = true;
                tell(drag.moving, g_renderer->drag_to(drag, 480 - last_y, last_x));
            }
        }

        if (!pressed_before)   // the touch ended as another kind
            press_end(now_ms);
        if (pulling && !pressed_before) {   // the touch ended as another kind (a question over the page)
            pulling = false;
            appdisplay::s3::display_let_go(0);
        }

        const bool moving = appdisplay::s3::display_moving();
        drain_sink_events();
        if (!swiped_from.empty()) {   // the new page is loaded
            const std::string key = g_engine->picture_key();
            if ((!key.empty() && key != swiped_from) || now_ms > swiped_until)
                swiped_from.clear();
        }
        if (!moving) {
            const std::string key = g_engine->picture_key();
            const std::string going = g_engine->going_to();
            if (!key.empty())
                dots_page = key;
            const bool loaded = g_lvgl_renderer->sync();
            const bool changed = std::exchange(g_shown_changed, false);   // by now drawn, unless another page came first
            if (loaded || changed || g_renderer->revision() - drawn_revision != animated) {
                if (!loaded && !shown.empty())
                    appdisplay::s3::display_stale(shown);
            }
            if (loaded) {
                appdisplay::s3::display_background(g_lvgl_renderer->background());
                if (!shown.empty()) {
                    // it goes: kept as last drawn, unless something is pressed on it; what has just changed is not in it yet
                    const bool old = changed || no_icon || now_ms - change_ms < DRAWN_MS;
                    if ((!old && now_ms >= clean_from) || !appdisplay::s3::display_kept(shown))   // rather an old one than none
                        appdisplay::s3::display_keep(shown, g_engine->row_has(shown));
                    if (old || now_ms < clean_from)
                        appdisplay::s3::display_stale(shown);
                }
                appdisplay::s3::display_page(now_ms < slide_until ? slide : 0, key);
                slide = 0;
            }
            if (loaded || changed || g_renderer->revision() - drawn_revision != animated) {
                change_ms = now_ms;
                keep_due = true;
            }
            drawn_revision = g_renderer->revision();
            animated = 0;
            if (!dots_page.empty() && going.empty())   // their text comes after the page; a question hides them
                if (const auto dots = g_lvgl_renderer->dots(); appdisplay::s3::display_dots(dots_page, dots) && dots.count > 0)
                    for (const bool forward : {true, false}) {   // those beside it: a quick finger is there before their picture
                        const std::string next = g_engine->next_to(dots_page, forward);
                        if (next.empty())
                            continue;
                        auto its = dots;
                        g_engine->dots_of(next, its.count, its.lit);
                        if (next.substr(0, next.rfind('#')) != dots_page.substr(0, dots_page.rfind('#')))
                            its.top = 0;
                        appdisplay::s3::display_dots_ahead(next, its);
                    }
            if (std::string now = g_engine->picture_key(); now != shown) {
                shown = std::move(now);
                touched_ms = now_ms;
                looked_ms = 0;
                none_yet = true;   // perhaps: the finger may go on at once
            }
            if (keep_due && now_ms >= std::max(change_ms + KEEP_REST, clean_from) && now_ms - weather_ms > WEATHER_REST &&
                !pressed_before && button < 0 && appdisplay::s3::display_drawn()) {
                keep_due = false;
                if (!shown.empty() && !appdisplay::s3::display_has(shown))
                    appdisplay::s3::display_keep(shown, g_engine->row_has(shown));
            }
            if (press_due)
                press_due = !g_lvgl_renderer->press(press_area, static_cast<uint16_t>(g_engine->screen_buttons().text));
            g_lvgl_renderer->turn(now_ms);
            draw_buttons(now_ms);
            const bool boot = g_renderer->current_page() == "boot" && !g_status.hotspot;
            const auto look = boot ? g_engine->screen_buttons() : appdisplay::Engine::ScreenButtons{};
            start.show(boot, g_status, g_settings.texts, g_language, look.text, look.dim, now_ms);
            appdisplay::s3::display_present();
        }

        no_icon = appdisplay::s3::weather_waits();
        if (no_icon)
            weather_ms = now_ms;
        // the finger pulls in a page there is no picture of yet: it alone, now, and it appears as soon as it is done
        const std::string wanted = !pulling || !g_unseen || !g_unseen->engine().configured() ? ""
                                   : !pull_right.empty() && !appdisplay::s3::display_kept(pull_right) && pull_right != pull_none && pull_far < 0 ? pull_right
                                   : !pull_left.empty() && !appdisplay::s3::display_kept(pull_left) && pull_left != pull_none && pull_far > 0    ? pull_left
                                                                                                                      : "";
        if (!wanted.empty()) {
            using Step = appdisplay::s3::S3Unseen::Step;
            Step step = Step::More;
            unseen(wanted, [&] {
                if (g_unseen->page() != wanted)
                    g_unseen->begin(wanted, true, now_ms, now_s);
                else
                    step = g_unseen->step(now_ms);
            });
            if (step != Step::More) {
                if (step == Step::Kept)
                    appdisplay::s3::display_beside(wanted);
                else
                    pull_none = wanted;
                appdisplay::s3::display_stale(wanted);   // drawn in haste: again as soon as there is time
                g_unseen->drop();
            }
        } else if (g_unseen && g_unseen->engine().configured() && !moving && !pressed_before && button < 0 && now_ms - touched_ms > (none_yet ? UNSEEN_SOON : UNSEEN_REST) &&
            !g_engine->asleep() && !g_status.hotspot && appdisplay::s3::display_drawn() && !uxQueueMessagesWaiting(g_queue)) {
            using Step = appdisplay::s3::S3Unseen::Step;
            if (!g_unseen->page().empty()) {
                const std::string page = g_unseen->page();
                Step step = Step::More;
                unseen(page, [&] {
                    const int64_t until = now_ms + UNSEEN_TURN;   // a finger ends it at once
                    do
                        step = g_unseen->step(now_ms);
                    while (step == Step::More && esp_timer_get_time() / 1000 < until && !uxQueueMessagesWaiting(g_queue));
                });
                if (step != Step::More) {
                    const bool half = step == Step::Kept && g_unseen->half();
                    g_unseen->drop();
                    none_yet = step == Step::Kept && none_yet;   // perhaps the next one too
                    if (step == Step::Failed)
                        drawn_unseen[page].pause = UNSEEN_NEAR;
                    else if (g_unseen_changed || half)
                        appdisplay::s3::display_stale(page);
                    if (half)
                        drawn_unseen[page].pause = UNSEEN_REST;
                }
            } else if (now_ms - looked_ms > UNSEEN_LOOK) {
                if (const std::string page = next_unseen(now_ms); page.empty()) {
                    looked_ms = now_ms;
                    none_yet = false;
                } else {
                    g_unseen_changed = false;
                    none_yet = !appdisplay::s3::display_kept(page);
                    unseen(page, [&] { g_unseen->begin(page, near_unseen, now_ms, now_s); });
                }
            }
        }
        appdisplay::s3::display_framebuffer_unlock();
    }
}

bool appdisplay::tft_begin(size_t size, int baud, std::string *error) {
    (void)size; (void)baud; (void)error; return false;
}
bool appdisplay::tft_write(const uint8_t *data, size_t len, std::string *error) {
    (void)data; (void)len; (void)error; return false;
}
bool appdisplay::tft_end(std::string *error) { (void)error; return false; }
void appdisplay::tft_abort() {}
void appdisplay::send_raw(const std::string &command) { (void)command; }
void appdisplay::log_commands(bool on) { (void)on; }
bool appdisplay::logging_commands() { return false; }

bool appdisplay::display_info(DeviceInfo &out) {
    out = {};   // as Backend.h says
    return true;
}
void appdisplay::display_json(cJSON *out) {
    const appdisplay::s3::ScreenInfo s = appdisplay::s3::display_screen_info();
    cJSON_AddStringToObject(out, "model", DeviceInfo{}.model.c_str());
    cJSON_AddNumberToObject(out, "width", s.width);
    cJSON_AddNumberToObject(out, "height", s.height);
    cJSON_AddNumberToObject(out, "pixel_clock", s.pixel_clock_hz);
    cJSON_AddNumberToObject(out, "refresh", std::round(s.refresh_hz * 10) / 10);
    cJSON_AddBoolToObject(out, "touch", s.touch);
    char version[8];
    snprintf(version, sizeof(version), "%04X", s.touch_firmware & 0xFFFF);
    cJSON_AddStringToObject(out, "touch_firmware", s.touch_firmware ? version : "");
    cJSON_AddNumberToObject(out, "brightness", s.brightness);
    char lvgl[16];
    snprintf(lvgl, sizeof(lvgl), "%d.%d.%d", LVGL_VERSION_MAJOR, LVGL_VERSION_MINOR, LVGL_VERSION_PATCH);
    cJSON_AddStringToObject(out, "lvgl", lvgl);
}
const char *appdisplay::variant() {
    return "s3-4848s040";
}
appdisplay::DesignCheck appdisplay::design_check() {
    if (g_design_version.empty())
        return {false, "", ""};
    return {true, g_design_version, g_design_version};
}
void appdisplay::state_changed(const std::string &item) {
    post(new Job{JobKind::State, item, {}});
}
int appdisplay::link_baud() { return 0; }
void appdisplay::config_changed(const std::string &json) {
    post(new Job{JobKind::Config, json, {}});
}

bool appdisplay::begin(const Config &config, Hooks hooks) {
    (void)config;
    g_hooks = std::move(hooks);
    ESP_LOGI("s3_display", "Initializing S3 display backend...");
    if (!icons_begin())
        ESP_LOGE("s3_display", "Failed to load the embedded icon set");
    g_assets = std::make_unique<appdisplay::s3::Package>();
    if (!g_assets->load()) {
        ESP_LOGE("s3_display", "Failed to load s3_assets.bin");
        return false;
    }
    g_renderer = std::make_unique<appdisplay::s3::S3Renderer>(true);
    std::string manifest_json, layout_json;
    if (!inflate_asset(display_manifest_json_z, display_manifest_json_z_size,
                       display_manifest_json_size, manifest_json) ||
        !inflate_asset(display_layout_json_z, display_layout_json_z_size,
                       display_layout_json_size, layout_json)) {
        ESP_LOGE("s3_display", "Failed to inflate manifest or layout");
        return false;
    }
    g_design_version.clear();
    if (cJSON *manifest = cJSON_Parse(manifest_json.c_str())) {
        const cJSON *design = cJSON_GetObjectItem(manifest, "design");
        if (cJSON_IsString(design))
            g_design_version = design->valuestring;
        cJSON_Delete(manifest);
    }
    if (!g_renderer->init(
            reinterpret_cast<const uint8_t *>(manifest_json.data()), manifest_json.size(),
            reinterpret_cast<const uint8_t *>(layout_json.data()), layout_json.size(),
            std::move(g_assets))) {
        ESP_LOGE("s3_display", "Failed to initialize renderer");
        return false;
    }
    if (!appdisplay::s3::display_hardware_init()) {
        ESP_LOGE("s3_display", "Failed to initialize display hardware");
        return false;
    }
    g_update_shown = xSemaphoreCreateBinary();
    g_queue = xQueueCreate(48, sizeof(Job *));
    if (!g_queue) {
        ESP_LOGE("s3_display", "Failed to create display job queue");
        return false;
    }
    if (xTaskCreate(display_task, "s3_display_work", 24576, nullptr, 4,
                    &g_display_task_handle) != pdPASS) {
        ESP_LOGE("s3_display", "Failed to create display task");
        vQueueDelete(g_queue);
        g_queue = nullptr;
        return false;
    }
    // an empty job wakes the display task for a touch at once, not only at its next turn
    appdisplay::s3::display_on_touch([] {
        Job *wake = nullptr;
        xQueueSend(g_queue, &wake, 0);
    });
    ESP_LOGI("s3_display", "S3 display backend initialized successfully");
    return true;
}
void appdisplay::updating(int percent) {
    if (!g_update_shown)
        return;
    const bool first = g_updating.exchange(percent) < 0 && percent >= 0;
    if (first) {
        xSemaphoreTake(g_update_shown, 0);
        xSemaphoreTake(g_update_shown, pdMS_TO_TICKS(3000));
    }
}
void appdisplay::relay_state(int index, bool on) { post(new Job{JobKind::Relay, {}, {}, index, on}); }
appdisplay::GestureWants appdisplay::button_wants(int index) {
    (void)index; return {};
}
void appdisplay::hardware_button(int index, Gesture gesture) { (void)index; (void)gesture; }
void appdisplay::status(const PanelStatus &status) {
    post(new Job{JobKind::Status, {}, status});
}
void appdisplay::start() {
    if (!g_renderer) {
        ESP_LOGE("s3_display", "Renderer not initialized");
        return;
    }
    post(new Job{JobKind::Start, {}, {}});
}
